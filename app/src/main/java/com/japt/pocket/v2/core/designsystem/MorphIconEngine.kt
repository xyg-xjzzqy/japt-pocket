package com.japt.pocket.v2.core.designsystem

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin native port of the Morphicons SVG morphing math pipeline:
 * 1. Full SVG path & primitive parser -> normalized cubic-Bezier subpath segments
 * 2. Uniform arc-length resampling (48 samples per subpath)
 * 3. Globally optimal subpath pairing (Hungarian assignment) + nearest-anchor birth/collapse splitting
 * 4. Closed-form Orthogonal Procrustes 2D similarity alignment (emergent rotations without manual angles)
 * 5. Similarity-preserving polar/rotational interpolation + mid-flight geometry snapshots
 *
 * Zero Android framework imports so all geometry math is fast & 100% JVM unit-testable.
 */

sealed interface StrokeSpec {
    /** Whether closed subpaths in this spec should receive soft duotone accent fill when active. */
    val fillable: Boolean

    data class PathData(
        val d: String,
        override val fillable: Boolean = false,
    ) : StrokeSpec

    data class Line(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
    ) : StrokeSpec {
        override val fillable: Boolean get() = false
    }

    data class Circle(
        val cx: Float,
        val cy: Float,
        val r: Float,
        override val fillable: Boolean = false,
    ) : StrokeSpec

    data class Rect(
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val rx: Float = 0f,
        override val fillable: Boolean = false,
    ) : StrokeSpec

    data class Polyline(
        val coords: FloatArray,
        val closed: Boolean = false,
        override val fillable: Boolean = false,
    ) : StrokeSpec {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Polyline) return false
            return closed == other.closed && fillable == other.fillable && coords.contentEquals(other.coords)
        }

        override fun hashCode(): Int {
            var res = coords.contentHashCode()
            res = 31 * res + closed.hashCode()
            res = 31 * res + fillable.hashCode()
            return res
        }
    }

    data class Dot(
        val x: Float,
        val y: Float,
    ) : StrokeSpec {
        override val fillable: Boolean get() = false
    }
}

sealed interface PathSegment {
    data class LineTo(val x: Float, val y: Float) : PathSegment
    data class CubicTo(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val x3: Float,
        val y3: Float,
    ) : PathSegment
}

data class AnalyticalSubpath(
    val startX: Float,
    val startY: Float,
    val segments: List<PathSegment>,
    val closed: Boolean,
    val fillable: Boolean,
)

data class SampledSubpath(
    /** Interleaved [x0, y0, x1, y1, ..., x_{N-1}, y_{N-1}] in 24x24 viewBox space. */
    val points: FloatArray,
    val closed: Boolean,
    val fillable: Boolean,
    val centroidX: Float,
    val centroidY: Float,
    val length: Float,
    val alpha: Float = 1f,
) {
    val pointCount: Int get() = points.size / 2

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SampledSubpath) return false
        return closed == other.closed &&
            fillable == other.fillable &&
            centroidX == other.centroidX &&
            centroidY == other.centroidY &&
            length == other.length &&
            alpha == other.alpha &&
            points.contentEquals(other.points)
    }

    override fun hashCode(): Int {
        var result = points.contentHashCode()
        result = 31 * result + closed.hashCode()
        result = 31 * result + fillable.hashCode()
        result = 31 * result + centroidX.hashCode()
        result = 31 * result + centroidY.hashCode()
        result = 31 * result + length.hashCode()
        result = 31 * result + alpha.hashCode()
        return result
    }
}

class CompiledGlyph(
    val analytical: List<AnalyticalSubpath>,
    sampledProvider: () -> List<SampledSubpath>,
) {
    /** 仅当图标真正发生变形时才按需计算 48 点弧长重采样，静态图标零重采样开销。 */
    val sampled: List<SampledSubpath> by lazy(LazyThreadSafetyMode.PUBLICATION, sampledProvider)
}

enum class SubpathAlphaMode {
    SOLID,
    FADE_IN,
    FADE_OUT,
}

data class MatchedSubpathPair(
    /** Source points already centered around (fromCentroidX, fromCentroidY). */
    val fromLocal: FloatArray,
    /** Target points already aligned in orientation/phase & centered around (toCentroidX, toCentroidY). */
    val toLocal: FloatArray,
    val fromCentroidX: Float,
    val fromCentroidY: Float,
    val toCentroidX: Float,
    val toCentroidY: Float,
    /** Closed-form Orthogonal Procrustes optimal 2D rotation angle in radians [-pi, pi]. */
    val optimalAngleRad: Float,
    val closed: Boolean,
    val fillable: Boolean,
    val alphaMode: SubpathAlphaMode,
    val fromAlpha: Float = 1f,
    val toAlpha: Float = 1f,
)

data class MorphPlan(
    val pairs: List<MatchedSubpathPair>,
)

object MorphIconEngine {
    const val VIEWBOX_SIZE = 24f
    const val SAMPLE_COUNT = 48
    private const val CURVE_FLATTEN_STEPS = 20
    private const val KAPPA = 0.5522847498f
    private const val PLAN_CACHE_LIMIT = 256

    private val glyphPlanCache = ConcurrentHashMap<Pair<MorphGlyph, MorphGlyph>, MorphPlan>()

    /** Cached MorphPlan between two settled [MorphGlyph]s (avoids repeated Hungarian + Procrustes work). */
    fun planMorph(from: MorphGlyph, to: MorphGlyph): MorphPlan {
        val key = from to to
        glyphPlanCache[key]?.let { return it }
        val plan = planMorph(from.compiled.sampled, to.compiled.sampled)
        if (glyphPlanCache.size >= PLAN_CACHE_LIMIT) glyphPlanCache.clear()
        glyphPlanCache[key] = plan
        return plan
    }

    fun compile(specs: List<StrokeSpec>): CompiledGlyph {
        val analytical = ArrayList<AnalyticalSubpath>(specs.size * 2)
        for (spec in specs) {
            analytical.addAll(toAnalyticalSubpaths(spec))
        }
        if (analytical.isEmpty()) {
            analytical.add(
                AnalyticalSubpath(
                    startX = 12f,
                    startY = 12f,
                    segments = emptyList(),
                    closed = false,
                    fillable = false,
                ),
            )
        }
        return CompiledGlyph(
            analytical = analytical,
            sampledProvider = { analytical.map { resampleAnalytical(it, SAMPLE_COUNT) } },
        )
    }

    fun toAnalyticalSubpaths(spec: StrokeSpec): List<AnalyticalSubpath> = when (spec) {
        is StrokeSpec.PathData -> parseSvgPath(spec.d, spec.fillable)
        is StrokeSpec.Line -> listOf(
            AnalyticalSubpath(
                startX = spec.x1,
                startY = spec.y1,
                segments = listOf(PathSegment.LineTo(spec.x2, spec.y2)),
                closed = false,
                fillable = false,
            ),
        )
        is StrokeSpec.Dot -> listOf(
            AnalyticalSubpath(
                startX = spec.x,
                startY = spec.y,
                segments = emptyList(),
                closed = false,
                fillable = false,
            ),
        )
        is StrokeSpec.Circle -> {
            val k = spec.r * KAPPA
            val cx = spec.cx
            val cy = spec.cy
            val r = spec.r
            listOf(
                AnalyticalSubpath(
                    startX = cx,
                    startY = cy - r,
                    segments = listOf(
                        PathSegment.CubicTo(cx + k, cy - r, cx + r, cy - k, cx + r, cy),
                        PathSegment.CubicTo(cx + r, cy + k, cx + k, cy + r, cx, cy + r),
                        PathSegment.CubicTo(cx - k, cy + r, cx - r, cy + k, cx - r, cy),
                        PathSegment.CubicTo(cx - r, cy - k, cx - k, cy - r, cx, cy - r),
                    ),
                    closed = true,
                    fillable = spec.fillable,
                ),
            )
        }
        is StrokeSpec.Rect -> {
            val x = spec.x
            val y = spec.y
            val w = spec.width
            val h = spec.height
            val r = spec.rx.coerceIn(0f, min(w, h) / 2f)
            if (r <= 0.001f) {
                listOf(
                    AnalyticalSubpath(
                        startX = x,
                        startY = y,
                        segments = listOf(
                            PathSegment.LineTo(x + w, y),
                            PathSegment.LineTo(x + w, y + h),
                            PathSegment.LineTo(x, y + h),
                            PathSegment.LineTo(x, y),
                        ),
                        closed = true,
                        fillable = spec.fillable,
                    ),
                )
            } else {
                val k = r * KAPPA
                val segs = ArrayList<PathSegment>(8)
                segs.add(PathSegment.LineTo(x + w - r, y))
                segs.add(PathSegment.CubicTo(x + w - r + k, y, x + w, y + r - k, x + w, y + r))
                segs.add(PathSegment.LineTo(x + w, y + h - r))
                segs.add(PathSegment.CubicTo(x + w, y + h - r + k, x + w - r + k, y + h, x + w - r, y + h))
                segs.add(PathSegment.LineTo(x + r, y + h))
                segs.add(PathSegment.CubicTo(x + r - k, y + h, x, y + h - r + k, x, y + h - r))
                segs.add(PathSegment.LineTo(x, y + r))
                segs.add(PathSegment.CubicTo(x, y + r - k, x + r - k, y, x + r, y))
                listOf(
                    AnalyticalSubpath(
                        startX = x + r,
                        startY = y,
                        segments = segs,
                        closed = true,
                        fillable = spec.fillable,
                    ),
                )
            }
        }
        is StrokeSpec.Polyline -> {
            if (spec.coords.size < 2) {
                emptyList()
            } else {
                val sx = spec.coords[0]
                val sy = spec.coords[1]
                val segs = ArrayList<PathSegment>(spec.coords.size / 2)
                var i = 2
                while (i + 1 < spec.coords.size) {
                    segs.add(PathSegment.LineTo(spec.coords[i], spec.coords[i + 1]))
                    i += 2
                }
                if (spec.closed && (spec.coords[spec.coords.size - 2] != sx || spec.coords[spec.coords.size - 1] != sy)) {
                    segs.add(PathSegment.LineTo(sx, sy))
                }
                listOf(
                    AnalyticalSubpath(
                        startX = sx,
                        startY = sy,
                        segments = segs,
                        closed = spec.closed,
                        fillable = spec.fillable && spec.closed,
                    ),
                )
            }
        }
    }

    /**
     * Full SVG path parser supporting M/m, L/l, H/h, V/v, C/c, S/s, Q/q, T/t, A/a (with compact flags!), Z/z.
     * Splits multiple M commands into separate subpaths for clean independent morphing.
     */
    fun parseSvgPath(d: String, fillable: Boolean = false): List<AnalyticalSubpath> {
        val reader = SvgPathReader(d)
        val result = ArrayList<AnalyticalSubpath>()
        var curX = 0f
        var curY = 0f
        var startX = 0f
        var startY = 0f
        var lastCtrlX = 0f
        var lastCtrlY = 0f
        var prevCmd = ' '
        var activeSegments: ArrayList<PathSegment>? = null
        var activeStartX = 0f
        var activeStartY = 0f

        fun flush(closed: Boolean) {
            val segs = activeSegments ?: return
            result.add(
                AnalyticalSubpath(
                    startX = activeStartX,
                    startY = activeStartY,
                    segments = segs,
                    closed = closed,
                    fillable = fillable && closed,
                ),
            )
            activeSegments = null
        }

        while (reader.hasNext()) {
            val cmd = reader.nextCommand(prevCmd) ?: break
            when (cmd) {
                'M', 'm' -> {
                    flush(closed = false)
                    val x = reader.nextFloat()
                    val y = reader.nextFloat()
                    if (cmd == 'm') {
                        curX += x
                        curY += y
                    } else {
                        curX = x
                        curY = y
                    }
                    startX = curX
                    startY = curY
                    activeStartX = curX
                    activeStartY = curY
                    activeSegments = ArrayList()
                    lastCtrlX = curX
                    lastCtrlY = curY
                    prevCmd = cmd
                }
                'L', 'l' -> {
                    if (activeSegments == null) {
                        activeStartX = curX
                        activeStartY = curY
                        activeSegments = ArrayList()
                    }
                    val x = reader.nextFloat()
                    val y = reader.nextFloat()
                    if (cmd == 'l') {
                        curX += x
                        curY += y
                    } else {
                        curX = x
                        curY = y
                    }
                    activeSegments?.add(PathSegment.LineTo(curX, curY))
                    lastCtrlX = curX
                    lastCtrlY = curY
                    prevCmd = cmd
                }
                'H', 'h' -> {
                    if (activeSegments == null) {
                        activeStartX = curX
                        activeStartY = curY
                        activeSegments = ArrayList()
                    }
                    val x = reader.nextFloat()
                    curX = if (cmd == 'h') curX + x else x
                    activeSegments?.add(PathSegment.LineTo(curX, curY))
                    lastCtrlX = curX
                    lastCtrlY = curY
                    prevCmd = cmd
                }
                'V', 'v' -> {
                    if (activeSegments == null) {
                        activeStartX = curX
                        activeStartY = curY
                        activeSegments = ArrayList()
                    }
                    val y = reader.nextFloat()
                    curY = if (cmd == 'v') curY + y else y
                    activeSegments?.add(PathSegment.LineTo(curX, curY))
                    lastCtrlX = curX
                    lastCtrlY = curY
                    prevCmd = cmd
                }
                'C', 'c' -> {
                    if (activeSegments == null) {
                        activeStartX = curX
                        activeStartY = curY
                        activeSegments = ArrayList()
                    }
                    val rel = cmd == 'c'
                    val x1 = reader.nextFloat() + if (rel) curX else 0f
                    val y1 = reader.nextFloat() + if (rel) curY else 0f
                    val x2 = reader.nextFloat() + if (rel) curX else 0f
                    val y2 = reader.nextFloat() + if (rel) curY else 0f
                    val x = reader.nextFloat() + if (rel) curX else 0f
                    val y = reader.nextFloat() + if (rel) curY else 0f
                    activeSegments?.add(PathSegment.CubicTo(x1, y1, x2, y2, x, y))
                    lastCtrlX = x2
                    lastCtrlY = y2
                    curX = x
                    curY = y
                    prevCmd = cmd
                }
                'S', 's' -> {
                    if (activeSegments == null) {
                        activeStartX = curX
                        activeStartY = curY
                        activeSegments = ArrayList()
                    }
                    val rel = cmd == 's'
                    val x1 = if (prevCmd == 'C' || prevCmd == 'c' || prevCmd == 'S' || prevCmd == 's') {
                        2f * curX - lastCtrlX
                    } else {
                        curX
                    }
                    val y1 = if (prevCmd == 'C' || prevCmd == 'c' || prevCmd == 'S' || prevCmd == 's') {
                        2f * curY - lastCtrlY
                    } else {
                        curY
                    }
                    val x2 = reader.nextFloat() + if (rel) curX else 0f
                    val y2 = reader.nextFloat() + if (rel) curY else 0f
                    val x = reader.nextFloat() + if (rel) curX else 0f
                    val y = reader.nextFloat() + if (rel) curY else 0f
                    activeSegments?.add(PathSegment.CubicTo(x1, y1, x2, y2, x, y))
                    lastCtrlX = x2
                    lastCtrlY = y2
                    curX = x
                    curY = y
                    prevCmd = cmd
                }
                'Q', 'q' -> {
                    if (activeSegments == null) {
                        activeStartX = curX
                        activeStartY = curY
                        activeSegments = ArrayList()
                    }
                    val rel = cmd == 'q'
                    val qx = reader.nextFloat() + if (rel) curX else 0f
                    val qy = reader.nextFloat() + if (rel) curY else 0f
                    val x = reader.nextFloat() + if (rel) curX else 0f
                    val y = reader.nextFloat() + if (rel) curY else 0f
                    val c1x = curX + (2f / 3f) * (qx - curX)
                    val c1y = curY + (2f / 3f) * (qy - curY)
                    val c2x = x + (2f / 3f) * (qx - x)
                    val c2y = y + (2f / 3f) * (qy - y)
                    activeSegments?.add(PathSegment.CubicTo(c1x, c1y, c2x, c2y, x, y))
                    lastCtrlX = qx
                    lastCtrlY = qy
                    curX = x
                    curY = y
                    prevCmd = cmd
                }
                'T', 't' -> {
                    if (activeSegments == null) {
                        activeStartX = curX
                        activeStartY = curY
                        activeSegments = ArrayList()
                    }
                    val rel = cmd == 't'
                    val qx = if (prevCmd == 'Q' || prevCmd == 'q' || prevCmd == 'T' || prevCmd == 't') {
                        2f * curX - lastCtrlX
                    } else {
                        curX
                    }
                    val qy = if (prevCmd == 'Q' || prevCmd == 'q' || prevCmd == 'T' || prevCmd == 't') {
                        2f * curY - lastCtrlY
                    } else {
                        curY
                    }
                    val x = reader.nextFloat() + if (rel) curX else 0f
                    val y = reader.nextFloat() + if (rel) curY else 0f
                    val c1x = curX + (2f / 3f) * (qx - curX)
                    val c1y = curY + (2f / 3f) * (qy - curY)
                    val c2x = x + (2f / 3f) * (qx - x)
                    val c2y = y + (2f / 3f) * (qy - y)
                    activeSegments?.add(PathSegment.CubicTo(c1x, c1y, c2x, c2y, x, y))
                    lastCtrlX = qx
                    lastCtrlY = qy
                    curX = x
                    curY = y
                    prevCmd = cmd
                }
                'A', 'a' -> {
                    if (activeSegments == null) {
                        activeStartX = curX
                        activeStartY = curY
                        activeSegments = ArrayList()
                    }
                    val rel = cmd == 'a'
                    val rx = reader.nextFloat()
                    val ry = reader.nextFloat()
                    val xAxisRotation = reader.nextFloat()
                    val largeArc = reader.nextFlag()
                    val sweep = reader.nextFlag()
                    val x = reader.nextFloat() + if (rel) curX else 0f
                    val y = reader.nextFloat() + if (rel) curY else 0f
                    val arcSegs = arcToCubics(
                        x0 = curX,
                        y0 = curY,
                        rxIn = rx,
                        ryIn = ry,
                        angleDeg = xAxisRotation,
                        largeArc = largeArc,
                        sweep = sweep,
                        x1 = x,
                        y1 = y,
                    )
                    activeSegments?.addAll(arcSegs)
                    curX = x
                    curY = y
                    lastCtrlX = curX
                    lastCtrlY = curY
                    prevCmd = cmd
                }
                'Z', 'z' -> {
                    if (activeSegments != null) {
                        if (hypot((curX - startX).toDouble(), (curY - startY).toDouble()) > 1e-4) {
                            activeSegments?.add(PathSegment.LineTo(startX, startY))
                        }
                        flush(closed = true)
                    }
                    curX = startX
                    curY = startY
                    lastCtrlX = curX
                    lastCtrlY = curY
                    prevCmd = cmd
                }
                else -> break
            }
        }
        flush(closed = false)
        return result
    }

    /** W3C SVG 1.1 F.6.5/F.6.6 elliptical arc to cubic Bézier conversion. */
    private fun arcToCubics(
        x0: Float,
        y0: Float,
        rxIn: Float,
        ryIn: Float,
        angleDeg: Float,
        largeArc: Boolean,
        sweep: Boolean,
        x1: Float,
        y1: Float,
    ): List<PathSegment> {
        if (abs(x0 - x1) < 1e-5f && abs(y0 - y1) < 1e-5f) return emptyList()
        var rx = abs(rxIn.toDouble())
        var ry = abs(ryIn.toDouble())
        if (rx < 1e-5 || ry < 1e-5) return listOf(PathSegment.LineTo(x1, y1))

        val phi = angleDeg.toDouble() * PI / 180.0
        val cosPhi = cos(phi)
        val sinPhi = sin(phi)

        val dx2 = (x0 - x1) / 2.0
        val dy2 = (y0 - y1) / 2.0
        val x1p = cosPhi * dx2 + sinPhi * dy2
        val y1p = -sinPhi * dx2 + cosPhi * dy2

        val lambda = (x1p * x1p) / (rx * rx) + (y1p * y1p) / (ry * ry)
        if (lambda > 1.0) {
            val scale = sqrt(lambda)
            rx *= scale
            ry *= scale
        }

        val rxSq = rx * rx
        val rySq = ry * ry
        val x1pSq = x1p * x1p
        val y1pSq = y1p * y1p

        val num = max(0.0, rxSq * rySq - rxSq * y1pSq - rySq * x1pSq)
        val den = rxSq * y1pSq + rySq * x1pSq
        val coef = (if (largeArc == sweep) -1.0 else 1.0) * if (den > 1e-12) sqrt(num / den) else 0.0
        val cxp = coef * (rx * y1p / ry)
        val cyp = coef * (-ry * x1p / rx)

        val cx = cosPhi * cxp - sinPhi * cyp + (x0 + x1) / 2.0
        val cy = sinPhi * cxp + cosPhi * cyp + (y0 + y1) / 2.0

        fun vecAngle(ux: Double, uy: Double, vx: Double, vy: Double): Double {
            val dot = ux * vx + uy * vy
            val len = sqrt((ux * ux + uy * uy) * (vx * vx + vy * vy))
            if (len < 1e-12) return 0.0
            val clamped = (dot / len).coerceIn(-1.0, 1.0)
            val sign = if (ux * vy - uy * vx < 0.0) -1.0 else 1.0
            return sign * acos(clamped)
        }

        val ux = (x1p - cxp) / rx
        val uy = (y1p - cyp) / ry
        val vx = (-x1p - cxp) / rx
        val vy = (-y1p - cyp) / ry

        val theta1 = vecAngle(1.0, 0.0, ux, uy)
        var dTheta = vecAngle(ux, uy, vx, vy)
        if (!sweep && dTheta > 0.0) dTheta -= 2.0 * PI
        if (sweep && dTheta < 0.0) dTheta += 2.0 * PI

        val segCount = max(1, ceil(abs(dTheta) / (PI / 2.0)).toInt())
        val step = dTheta / segCount
        val alpha = (4.0 / 3.0) * kotlin.math.tan(step / 4.0)

        val out = ArrayList<PathSegment>(segCount)
        var t = theta1
        for (i in 0 until segCount) {
            val tNext = t + step
            val cosT = cos(t)
            val sinT = sin(t)
            val cosN = cos(tNext)
            val sinN = sin(tNext)

            val p1x = cosT - alpha * sinT
            val p1y = sinT + alpha * cosT
            val p2x = cosN + alpha * sinN
            val p2y = sinN - alpha * cosN

            fun mapX(ex: Double, ey: Double): Float = (cx + rx * cosPhi * ex - ry * sinPhi * ey).toFloat()
            fun mapY(ex: Double, ey: Double): Float = (cy + rx * sinPhi * ex + ry * cosPhi * ey).toFloat()

            val endX = if (i == segCount - 1) x1 else mapX(cosN, sinN)
            val endY = if (i == segCount - 1) y1 else mapY(cosN, sinN)
            out.add(
                PathSegment.CubicTo(
                    x1 = mapX(p1x, p1y),
                    y1 = mapY(p1x, p1y),
                    x2 = mapX(p2x, p2y),
                    y2 = mapY(p2x, p2y),
                    x3 = endX,
                    y3 = endY,
                ),
            )
            t = tNext
        }
        return out
    }

    /** Flatten analytical cubic/line segments into a high-res polyline, then uniformly resample by arc length. */
    fun resampleAnalytical(subpath: AnalyticalSubpath, sampleCount: Int = SAMPLE_COUNT): SampledSubpath {
        val raw = ArrayList<Float>(64)
        var cx = subpath.startX
        var cy = subpath.startY
        raw.add(cx)
        raw.add(cy)

        for (seg in subpath.segments) {
            when (seg) {
                is PathSegment.LineTo -> {
                    if (abs(seg.x - cx) > 1e-5f || abs(seg.y - cy) > 1e-5f) {
                        raw.add(seg.x)
                        raw.add(seg.y)
                        cx = seg.x
                        cy = seg.y
                    }
                }
                is PathSegment.CubicTo -> {
                    val x0 = cx
                    val y0 = cy
                    for (step in 1..CURVE_FLATTEN_STEPS) {
                        val t = step.toFloat() / CURVE_FLATTEN_STEPS
                        val mt = 1f - t
                        val mt2 = mt * mt
                        val t2 = t * t
                        val px = mt2 * mt * x0 + 3f * mt2 * t * seg.x1 + 3f * mt * t2 * seg.x2 + t2 * t * seg.x3
                        val py = mt2 * mt * y0 + 3f * mt2 * t * seg.y1 + 3f * mt * t2 * seg.y2 + t2 * t * seg.y3
                        raw.add(px)
                        raw.add(py)
                    }
                    cx = seg.x3
                    cy = seg.y3
                }
            }
        }

        val rawCount = raw.size / 2
        val cumLen = FloatArray(rawCount)
        var totalLen = 0f
        for (i in 1 until rawCount) {
            val dx = raw[i * 2] - raw[(i - 1) * 2]
            val dy = raw[i * 2 + 1] - raw[(i - 1) * 2 + 1]
            totalLen += hypot(dx.toDouble(), dy.toDouble()).toFloat()
            cumLen[i] = totalLen
        }

        val points = FloatArray(sampleCount * 2)
        if (totalLen < 0.02f || rawCount < 2) {
            for (i in 0 until sampleCount) {
                points[i * 2] = subpath.startX
                points[i * 2 + 1] = subpath.startY
            }
            return SampledSubpath(
                points = points,
                closed = subpath.closed,
                fillable = subpath.fillable,
                centroidX = subpath.startX,
                centroidY = subpath.startY,
                length = 0f,
            )
        }

        val denom = if (subpath.closed) sampleCount.toFloat() else (sampleCount - 1).toFloat()
        var segIdx = 0
        for (i in 0 until sampleCount) {
            val targetDist = (i / denom) * totalLen
            while (segIdx < rawCount - 2 && cumLen[segIdx + 1] < targetDist) {
                segIdx++
            }
            val d0 = cumLen[segIdx]
            val d1 = cumLen[segIdx + 1]
            val localT = if (d1 - d0 > 1e-6f) ((targetDist - d0) / (d1 - d0)).coerceIn(0f, 1f) else 0f
            val x0 = raw[segIdx * 2]
            val y0 = raw[segIdx * 2 + 1]
            val x1 = raw[(segIdx + 1) * 2]
            val y1 = raw[(segIdx + 1) * 2 + 1]
            points[i * 2] = x0 + (x1 - x0) * localT
            points[i * 2 + 1] = y0 + (y1 - y0) * localT
        }

        return buildSampledSubpath(
            points = points,
            closed = subpath.closed,
            fillable = subpath.fillable,
            length = totalLen,
            alpha = 1f,
        )
    }

    /** Build a MorphPlan between two arbitrary SampledSubpath lists (including mid-flight snapshots!). */
    fun planMorph(
        fromList: List<SampledSubpath>,
        toList: List<SampledSubpath>,
    ): MorphPlan {
        if (fromList.isEmpty() || toList.isEmpty()) return MorphPlan(emptyList())

        val m = fromList.size
        val k = toList.size
        val pairs = ArrayList<MatchedSubpathPair>(max(m, k))

        if (m <= k) {
            // Pair each source subpath to an optimal distinct target subpath.
            val cost = Array(m) { i ->
                FloatArray(k) { j ->
                    pairAssignmentCost(fromList[i], toList[j], i, j)
                }
            }
            val assignment = solveMinAssignment(cost) // length m, values in 0 until k
            val matchedTargetIndices = HashSet<Int>(m * 2)
            for (i in 0 until m) {
                val j = assignment[i]
                matchedTargetIndices.add(j)
                pairs.add(
                    alignPair(
                        from = fromList[i],
                        to = toList[j],
                        alphaMode = SubpathAlphaMode.SOLID,
                    ),
                )
            }
            // Extra target subpaths split cleanly out of the nearest point on the nearest source subpath!
            for (j in 0 until k) {
                if (j !in matchedTargetIndices) {
                    val target = toList[j]
                    val anchor = findNearestPointOnSet(target.centroidX, target.centroidY, fromList)
                    val birth = collapsedSubpath(
                        x = anchor.first,
                        y = anchor.second,
                        sampleCount = target.pointCount,
                        closed = target.closed,
                        fillable = target.fillable,
                    )
                    pairs.add(
                        alignPair(
                            from = birth,
                            to = target,
                            alphaMode = SubpathAlphaMode.FADE_IN,
                            fromAlpha = 0f,
                            toAlpha = target.alpha,
                        ),
                    )
                }
            }
        } else {
            // More source subpaths than target subpaths: pair best K sources to K targets, collapse rest into nearest target stroke.
            val cost = Array(k) { j ->
                FloatArray(m) { i ->
                    pairAssignmentCost(fromList[i], toList[j], i, j)
                }
            }
            val assignment = solveMinAssignment(cost) // length k, values in 0 until m
            val matchedSourceIndices = HashSet<Int>(k * 2)
            for (j in 0 until k) {
                val i = assignment[j]
                matchedSourceIndices.add(i)
                pairs.add(
                    alignPair(
                        from = fromList[i],
                        to = toList[j],
                        alphaMode = SubpathAlphaMode.SOLID,
                    ),
                )
            }
            for (i in 0 until m) {
                if (i !in matchedSourceIndices) {
                    val source = fromList[i]
                    val anchor = findNearestPointOnSet(source.centroidX, source.centroidY, toList)
                    val collapse = collapsedSubpath(
                        x = anchor.first,
                        y = anchor.second,
                        sampleCount = source.pointCount,
                        closed = source.closed,
                        fillable = false,
                    )
                    pairs.add(
                        alignPair(
                            from = source,
                            to = collapse,
                            alphaMode = SubpathAlphaMode.FADE_OUT,
                            fromAlpha = source.alpha,
                            toAlpha = 0f,
                        ),
                    )
                }
            }
        }

        return MorphPlan(pairs)
    }

    /**
     * Evaluate a MorphPlan at progress [t] (spring value, may slightly overshoot [0, 1]) into concrete SampledSubpaths.
     * Uses similarity-preserving Procrustes polar rotation + centroid interpolation:
     *   p(t) = c(t) + (1 - t) * R(t * theta) * a_i + t * R((t - 1) * theta) * b_i
     * Rigid rotations (e.g. ChevronDown <-> ChevronUp 180deg, Plus <-> X 45deg) stay 100% distortion-free!
     */
    fun evaluate(plan: MorphPlan, t: Float): List<SampledSubpath> {
        val out = ArrayList<SampledSubpath>(plan.pairs.size)
        val clampedT = t.coerceIn(0f, 1f)
        for (pair in plan.pairs) {
            val alpha = when (pair.alphaMode) {
                SubpathAlphaMode.SOLID -> pair.fromAlpha + (pair.toAlpha - pair.fromAlpha) * clampedT
                SubpathAlphaMode.FADE_IN -> ((clampedT / 0.42f).coerceIn(0f, 1f)) * pair.toAlpha
                SubpathAlphaMode.FADE_OUT -> ((1f - (clampedT - 0.58f) / 0.42f).coerceIn(0f, 1f)) * pair.fromAlpha
            }
            val n = pair.fromLocal.size / 2
            val pts = FloatArray(n * 2)
            val cx = pair.fromCentroidX + (pair.toCentroidX - pair.fromCentroidX) * t
            val cy = pair.fromCentroidY + (pair.toCentroidY - pair.fromCentroidY) * t

            val angleA = t * pair.optimalAngleRad
            val angleB = (t - 1f) * pair.optimalAngleRad
            val cosA = cos(angleA.toDouble()).toFloat()
            val sinA = sin(angleA.toDouble()).toFloat()
            val cosB = cos(angleB.toDouble()).toFloat()
            val sinB = sin(angleB.toDouble()).toFloat()
            val wA = 1f - t
            val wB = t

            var minLen = 0f
            for (i in 0 until n) {
                val ax = pair.fromLocal[i * 2]
                val ay = pair.fromLocal[i * 2 + 1]
                val bx = pair.toLocal[i * 2]
                val by = pair.toLocal[i * 2 + 1]

                val rax = ax * cosA - ay * sinA
                val ray = ax * sinA + ay * cosA
                val rbx = bx * cosB - by * sinB
                val rby = bx * sinB + by * cosB

                val px = cx + wA * rax + wB * rbx
                val py = cy + wA * ray + wB * rby
                pts[i * 2] = px
                pts[i * 2 + 1] = py
                if (i > 0) {
                    val dx = px - pts[(i - 1) * 2]
                    val dy = py - pts[(i - 1) * 2 + 1]
                    minLen += sqrt(dx * dx + dy * dy)
                }
            }
            out.add(
                SampledSubpath(
                    points = pts,
                    closed = pair.closed,
                    fillable = pair.fillable,
                    centroidX = cx,
                    centroidY = cy,
                    length = minLen,
                    alpha = alpha,
                ),
            )
        }
        return out
    }

    /**
     * Zero-allocation frame evaluation into caller-owned [scratchPoints] for hot Compose draw loops.
     */
    internal inline fun evaluateInto(
        plan: MorphPlan,
        t: Float,
        scratchPoints: FloatArray,
        onSubpath: (
            points: FloatArray,
            pointCount: Int,
            closed: Boolean,
            fillable: Boolean,
            length: Float,
            alpha: Float,
        ) -> Unit,
    ) {
        val clampedT = t.coerceIn(0f, 1f)
        val wA = 1f - t
        val wB = t
        for (pair in plan.pairs) {
            val alpha = when (pair.alphaMode) {
                SubpathAlphaMode.SOLID -> pair.fromAlpha + (pair.toAlpha - pair.fromAlpha) * clampedT
                SubpathAlphaMode.FADE_IN -> ((clampedT / 0.42f).coerceIn(0f, 1f)) * pair.toAlpha
                SubpathAlphaMode.FADE_OUT -> ((1f - (clampedT - 0.58f) / 0.42f).coerceIn(0f, 1f)) * pair.fromAlpha
            }
            val n = pair.fromLocal.size / 2
            val pts = if (scratchPoints.size >= n * 2) scratchPoints else FloatArray(n * 2)
            val cx = pair.fromCentroidX + (pair.toCentroidX - pair.fromCentroidX) * t
            val cy = pair.fromCentroidY + (pair.toCentroidY - pair.fromCentroidY) * t

            val angleA = t * pair.optimalAngleRad
            val angleB = (t - 1f) * pair.optimalAngleRad
            val cosA = cos(angleA.toDouble()).toFloat()
            val sinA = sin(angleA.toDouble()).toFloat()
            val cosB = cos(angleB.toDouble()).toFloat()
            val sinB = sin(angleB.toDouble()).toFloat()

            var minLen = 0f
            var prevX = 0f
            var prevY = 0f
            for (i in 0 until n) {
                val ax = pair.fromLocal[i * 2]
                val ay = pair.fromLocal[i * 2 + 1]
                val bx = pair.toLocal[i * 2]
                val by = pair.toLocal[i * 2 + 1]

                val rax = ax * cosA - ay * sinA
                val ray = ax * sinA + ay * cosA
                val rbx = bx * cosB - by * sinB
                val rby = bx * sinB + by * cosB

                val px = cx + wA * rax + wB * rbx
                val py = cy + wA * ray + wB * rby
                pts[i * 2] = px
                pts[i * 2 + 1] = py
                if (i > 0) {
                    val dx = px - prevX
                    val dy = py - prevY
                    minLen += sqrt(dx * dx + dy * dy)
                }
                prevX = px
                prevY = py
            }
            onSubpath(pts, n, pair.closed, pair.fillable, minLen, alpha)
        }
    }

    /**
     * Aligns target subpath orientation & closed-loop phase to source subpath, then computes
     * closed-form Orthogonal Procrustes rotation angle theta*.
     */
    internal fun alignPair(
        from: SampledSubpath,
        to: SampledSubpath,
        alphaMode: SubpathAlphaMode,
        fromAlpha: Float = from.alpha,
        toAlpha: Float = to.alpha,
    ): MatchedSubpathPair {
        val n = from.pointCount
        val fromLocal = FloatArray(n * 2)
        var rFromSq = 0f
        for (i in 0 until n) {
            val dx = from.points[i * 2] - from.centroidX
            val dy = from.points[i * 2 + 1] - from.centroidY
            fromLocal[i * 2] = dx
            fromLocal[i * 2 + 1] = dy
            rFromSq += dx * dx + dy * dy
        }

        val toLocalBase = FloatArray(n * 2)
        var rToSq = 0f
        for (i in 0 until n) {
            val dx = to.points[i * 2] - to.centroidX
            val dy = to.points[i * 2 + 1] - to.centroidY
            toLocalBase[i * 2] = dx
            toLocalBase[i * 2 + 1] = dy
            rToSq += dx * dx + dy * dy
        }

        // Degenerate dot/birth/collapse subpath: no rotation needed.
        if (rFromSq < 1e-4f || rToSq < 1e-4f) {
            return MatchedSubpathPair(
                fromLocal = fromLocal,
                toLocal = toLocalBase,
                fromCentroidX = from.centroidX,
                fromCentroidY = from.centroidY,
                toCentroidX = to.centroidX,
                toCentroidY = to.centroidY,
                optimalAngleRad = 0f,
                closed = if (alphaMode == SubpathAlphaMode.FADE_OUT) from.closed else to.closed,
                fillable = if (alphaMode == SubpathAlphaMode.FADE_OUT) from.fillable else to.fillable,
                alphaMode = alphaMode,
                fromAlpha = fromAlpha,
                toAlpha = toAlpha,
            )
        }

        var bestCost = Float.POSITIVE_INFINITY
        var bestAngle = 0f
        var bestReverse = false
        var bestShift = 0

        fun testCandidate(reverse: Boolean, shift: Int) {
            var cross = 0.0
            var dot = 0.0
            for (i in 0 until n) {
                val ax = fromLocal[i * 2].toDouble()
                val ay = fromLocal[i * 2 + 1].toDouble()
                val rawIdx = if (reverse) (n - 1 - i + shift) % n else (i + shift) % n
                val idx = if (rawIdx < 0) rawIdx + n else rawIdx
                val bx = toLocalBase[idx * 2].toDouble()
                val by = toLocalBase[idx * 2 + 1].toDouble()
                cross += ax * by - ay * bx
                dot += ax * bx + ay * by
            }
            val theta = atan2(cross, dot).toFloat()
            val cosT = cos(theta.toDouble()).toFloat()
            val sinT = sin(theta.toDouble()).toFloat()
            var residualSq = 0f
            for (i in 0 until n) {
                val ax = fromLocal[i * 2]
                val ay = fromLocal[i * 2 + 1]
                val rx = ax * cosT - ay * sinT
                val ry = ax * sinT + ay * cosT
                val rawIdx = if (reverse) (n - 1 - i + shift) % n else (i + shift) % n
                val idx = if (rawIdx < 0) rawIdx + n else rawIdx
                val dx = rx - toLocalBase[idx * 2]
                val dy = ry - toLocalBase[idx * 2 + 1]
                residualSq += dx * dx + dy * dy
            }
            // Mild angle penalty breaks exact-symmetry ties (e.g. identical straight line stays at 0deg instead of 180deg),
            // while still letting genuine rigid rotations (ChevronDown -> ChevronUp 180deg) win overwhelmingly!
            val cost = residualSq / n + 0.04f * abs(theta)
            if (cost < bestCost) {
                bestCost = cost
                bestAngle = theta
                bestReverse = reverse
                bestShift = shift
            }
        }

        if (from.closed && to.closed) {
            // Coarse scan every 4 vertices + fine refine around winner.
            for (rev in booleanArrayOf(false, true)) {
                var s = 0
                while (s < n) {
                    testCandidate(rev, s)
                    s += 4
                }
            }
            val coarseShift = bestShift
            val coarseRev = bestReverse
            for (delta in -3..3) {
                testCandidate(coarseRev, ((coarseShift + delta) % n + n) % n)
            }
        } else {
            testCandidate(reverse = false, shift = 0)
            testCandidate(reverse = true, shift = 0)
        }

        val alignedToLocal = FloatArray(n * 2)
        for (i in 0 until n) {
            val rawIdx = if (bestReverse) (n - 1 - i + bestShift) % n else (i + bestShift) % n
            val idx = if (rawIdx < 0) rawIdx + n else rawIdx
            alignedToLocal[i * 2] = toLocalBase[idx * 2]
            alignedToLocal[i * 2 + 1] = toLocalBase[idx * 2 + 1]
        }

        return MatchedSubpathPair(
            fromLocal = fromLocal,
            toLocal = alignedToLocal,
            fromCentroidX = from.centroidX,
            fromCentroidY = from.centroidY,
            toCentroidX = to.centroidX,
            toCentroidY = to.centroidY,
            optimalAngleRad = bestAngle,
            closed = to.closed,
            fillable = to.fillable,
            alphaMode = alphaMode,
            fromAlpha = fromAlpha,
            toAlpha = toAlpha,
        )
    }

    private fun pairAssignmentCost(
        a: SampledSubpath,
        b: SampledSubpath,
        idxA: Int,
        idxB: Int,
    ): Float {
        val dx = a.centroidX - b.centroidX
        val dy = a.centroidY - b.centroidY
        val dist = sqrt(dx * dx + dy * dy)
        val lenDiff = abs(a.length - b.length)
        val closedPenalty = if (a.closed != b.closed) 2.2f else 0f
        // Tiny deterministic index tie-breaker keeps concentric symmetric strokes (e.g. Plus -> Close) spinning in unison!
        val orderBias = 0.001f * abs(idxA - idxB)
        return dist * 1.4f + lenDiff * 0.45f + closedPenalty + orderBias
    }

    /**
     * Exact O(rows^2 * cols) Hungarian algorithm for rectangular cost matrix (rows <= cols).
     * Returns an IntArray of length [rows] mapping each row to a distinct column in 0 until cols.
     */
    internal fun solveMinAssignment(cost: Array<FloatArray>): IntArray {
        val rows = cost.size
        if (rows == 0) return IntArray(0)
        val cols = cost[0].size
        val u = FloatArray(rows + 1)
        val v = FloatArray(cols + 1)
        val p = IntArray(cols + 1)
        val way = IntArray(cols + 1)

        for (i in 1..rows) {
            p[0] = i
            var j0 = 0
            val minv = FloatArray(cols + 1) { Float.POSITIVE_INFINITY }
            val used = BooleanArray(cols + 1)
            do {
                used[j0] = true
                val i0 = p[j0]
                var delta = Float.POSITIVE_INFINITY
                var j1 = 0
                for (j in 1..cols) {
                    if (!used[j]) {
                        val cur = cost[i0 - 1][j - 1] - u[i0] - v[j]
                        if (cur < minv[j]) {
                            minv[j] = cur
                            way[j] = j0
                        }
                        if (minv[j] < delta) {
                            delta = minv[j]
                            j1 = j
                        }
                    }
                }
                for (j in 0..cols) {
                    if (used[j]) {
                        u[p[j]] += delta
                        v[j] -= delta
                    } else {
                        minv[j] -= delta
                    }
                }
                j0 = j1
            } while (p[j0] != 0)
            do {
                val j1 = way[j0]
                p[j0] = p[j1]
                j0 = j1
            } while (j0 != 0)
        }

        val result = IntArray(rows)
        for (j in 1..cols) {
            if (p[j] > 0) {
                result[p[j] - 1] = j - 1
            }
        }
        return result
    }

    private fun findNearestPointOnSet(
        tx: Float,
        ty: Float,
        candidates: List<SampledSubpath>,
    ): Pair<Float, Float> {
        var bestDistSq = Float.POSITIVE_INFINITY
        var bestX = tx
        var bestY = ty
        for (sp in candidates) {
            val n = sp.pointCount
            for (i in 0 until n) {
                val px = sp.points[i * 2]
                val py = sp.points[i * 2 + 1]
                val dx = px - tx
                val dy = py - ty
                val dSq = dx * dx + dy * dy
                if (dSq < bestDistSq) {
                    bestDistSq = dSq
                    bestX = px
                    bestY = py
                }
            }
        }
        return bestX to bestY
    }

    private fun collapsedSubpath(
        x: Float,
        y: Float,
        sampleCount: Int,
        closed: Boolean,
        fillable: Boolean,
    ): SampledSubpath {
        val pts = FloatArray(sampleCount * 2)
        for (i in 0 until sampleCount) {
            pts[i * 2] = x
            pts[i * 2 + 1] = y
        }
        return SampledSubpath(
            points = pts,
            closed = closed,
            fillable = fillable,
            centroidX = x,
            centroidY = y,
            length = 0f,
            alpha = 0f,
        )
    }

    private fun buildSampledSubpath(
        points: FloatArray,
        closed: Boolean,
        fillable: Boolean,
        length: Float,
        alpha: Float,
    ): SampledSubpath {
        val n = points.size / 2
        var sx = 0f
        var sy = 0f
        for (i in 0 until n) {
            sx += points[i * 2]
            sy += points[i * 2 + 1]
        }
        return SampledSubpath(
            points = points,
            closed = closed,
            fillable = fillable,
            centroidX = if (n > 0) sx / n else 12f,
            centroidY = if (n > 0) sy / n else 12f,
            length = length,
            alpha = alpha,
        )
    }

    private class SvgPathReader(private val s: String) {
        private var pos = 0
        private val len = s.length

        fun hasNext(): Boolean {
            skipSeparators()
            return pos < len
        }

        fun nextCommand(prevCmd: Char): Char? {
            skipSeparators()
            if (pos >= len) return null
            val ch = s[pos]
            return if (ch.isLetter()) {
                pos++
                ch
            } else {
                // Implicit repeat command per SVG spec: after M -> L, after m -> l.
                when (prevCmd) {
                    'M' -> 'L'
                    'm' -> 'l'
                    ' ' -> null
                    else -> prevCmd
                }
            }
        }

        fun nextFlag(): Boolean {
            skipSeparators()
            if (pos >= len) return false
            val ch = s[pos++]
            return ch == '1'
        }

        fun nextFloat(): Float {
            skipSeparators()
            if (pos >= len) return 0f
            val start = pos
            if (s[pos] == '+' || s[pos] == '-') pos++
            var seenDot = false
            while (pos < len) {
                val ch = s[pos]
                if (ch in '0'..'9') {
                    pos++
                } else if (ch == '.' && !seenDot) {
                    seenDot = true
                    pos++
                } else {
                    break
                }
            }
            if (pos < len && (s[pos] == 'e' || s[pos] == 'E')) {
                val expStart = pos
                pos++
                if (pos < len && (s[pos] == '+' || s[pos] == '-')) pos++
                val digitsStart = pos
                while (pos < len && s[pos] in '0'..'9') pos++
                if (pos == digitsStart) pos = expStart
            }
            if (pos == start) return 0f
            return s.substring(start, pos).toFloatOrNull() ?: 0f
        }

        private fun skipSeparators() {
            while (pos < len) {
                val ch = s[pos]
                if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == ',') {
                    pos++
                } else {
                    break
                }
            }
        }
    }
}
