package com.japt.pocket.v2.core.designsystem

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Unified 24x24 Lucide-style rounded-stroke vector icon definition compatible with [MorphIcon].
 * Compiled geometry (analytical rest Path + 48-point resampled morph subpaths) is computed once lazily.
 */
@Immutable
class MorphGlyph(
    val name: String,
    val specs: List<StrokeSpec>,
    val strokeWidth: Float = 2.0f,
    val autoMirror: Boolean = false,
    /** When true, marks this glyph as an "active/selected" visual state that renders soft duotone interior fill. */
    val defaultActiveFill: Boolean = false,
) {
    val compiled: CompiledGlyph by lazy(LazyThreadSafetyMode.PUBLICATION) {
        MorphIconEngine.compile(specs)
    }

    internal val analyticalPaths: List<Pair<Path, AnalyticalSubpath>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        compiled.analytical.map { sub -> buildAnalyticalComposePath(sub) to sub }
    }

    internal val cachedStroke: Stroke by lazy(LazyThreadSafetyMode.PUBLICATION) {
        Stroke(
            width = strokeWidth,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MorphGlyph) return false
        return name == other.name &&
            defaultActiveFill == other.defaultActiveFill &&
            strokeWidth == other.strokeWidth &&
            autoMirror == other.autoMirror
    }

    override fun hashCode(): Int {
        var res = name.hashCode()
        res = 31 * res + defaultActiveFill.hashCode()
        res = 31 * res + strokeWidth.hashCode()
        res = 31 * res + autoMirror.hashCode()
        return res
    }

    override fun toString(): String = "MorphGlyph($name)"
}

private fun buildAnalyticalComposePath(sub: AnalyticalSubpath): Path {
    val path = Path()
    path.moveTo(sub.startX, sub.startY)
    if (sub.segments.isEmpty()) {
        // Tiny delta ensures Skia draws a crisp circular dot with StrokeCap.Round without culling.
        path.lineTo(sub.startX + 0.01f, sub.startY)
    } else {
        for (seg in sub.segments) {
            when (seg) {
                is PathSegment.LineTo -> path.lineTo(seg.x, seg.y)
                is PathSegment.CubicTo -> path.cubicTo(seg.x1, seg.y1, seg.x2, seg.y2, seg.x3, seg.y3)
            }
        }
        if (sub.closed) path.close()
    }
    return path
}

/**
 * 进程级减少动态效果状态：由 [JaptPocketTheme] 在根节点注册唯一一个 ContentObserver 向下分发，
 * 避免每个 [MorphIcon] 各自在主线程做 Settings.Global Binder IPC 与注册/注销监听。
 */
val LocalReduceMotion = staticCompositionLocalOf<Boolean?> { null }

/**
 * Checks Android system animator duration scale so accessibility "Remove animations" is respected cleanly.
 * Reads [LocalReduceMotion] in O(1) with zero IPC when inside [JaptPocketTheme], and falls back to a
 * local observer only in isolated previews/tests.
 */
@Composable
fun rememberReduceMotion(): Boolean {
    LocalReduceMotion.current?.let { return it }
    return observeReduceMotionSystemSetting()
}

@Composable
internal fun observeReduceMotionSystemSetting(): Boolean {
    val context = LocalContext.current
    val resolver = remember(context) { context.contentResolver }
    val scaleUri = remember { Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE) }
    var reduceMotion by remember(resolver) {
        mutableStateOf(isReduceMotionScale(readAnimatorDurationScale(resolver)))
    }
    DisposableEffect(resolver, scaleUri) {
        fun refresh() {
            reduceMotion = isReduceMotionScale(readAnimatorDurationScale(resolver))
        }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                refresh()
            }
        }
        resolver.registerContentObserver(scaleUri, false, observer)
        // 注册与首次读取之间可能刚好发生设置变更，补读一次避免漏掉通知。
        refresh()
        onDispose {
            resolver.unregisterContentObserver(observer)
        }
    }
    return reduceMotion
}

/** Android 的“移除动画”把动画程序时长缩放设为 0；其余比例仍保留动画。 */
internal fun isReduceMotionScale(animatorDurationScale: Float): Boolean = animatorDurationScale == 0f

private fun readAnimatorDurationScale(resolver: android.content.ContentResolver): Float =
    runCatching {
        Settings.Global.getFloat(
            resolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
    }.getOrDefault(1f)

/**
 * Native Jetpack Compose Morphicons component:
 * - Automatically performs Procrustes 2D similarity + polar SVG path morphing with interruptible spring physics
 *   whenever [icon] changes!
 * - Renders razor-sharp analytical Bézier/arc paths at rest (zero allocation), and smooth quadratic-interpolated
 *   morphed strokes during transitions.
 * - Supports soft duotone active fill ([active]), initial stroke-draw entrance ([drawOnEnter]),
 *   tactile press bounce ([interactionSource]), and continuous rotation ([spinning]).
 */
@Composable
fun MorphIcon(
    icon: MorphGlyph,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    size: Dp = 24.dp,
    active: Boolean = icon.defaultActiveFill,
    duotoneFillAlpha: Float = 0.16f,
    drawOnEnter: Boolean = false,
    spinning: Boolean = false,
    interactionSource: InteractionSource? = null,
) {
    val reduceMotion = rememberReduceMotion()
    val layoutDirection = LocalLayoutDirection.current

    // 静态图标快速路径：仅当图标、色调或填充态真实发生变化后才按需分配 Animatable 与协程，
    // 消除列表中几十个静止图标的无效协程/Animatable 分配。
    var displayedGlyph by remember { mutableStateOf(icon) }
    var activePlan by remember { mutableStateOf<MorphPlan?>(null) }
    var morphEverTriggered by remember { mutableStateOf(false) }
    if (icon != displayedGlyph) morphEverTriggered = true
    val morphProgress = if (morphEverTriggered) {
        val anim = remember { Animatable(1f) }
        LaunchedEffect(icon, reduceMotion) {
            if (reduceMotion) {
                // 即使目标变化刚把 displayedGlyph 提前更新，也必须清掉中途被取消的 plan 并归位，
                // 否则移除动画开关会让图标永久停在半变形的中间帧。
                activePlan = null
                displayedGlyph = icon
                anim.snapTo(1f)
                return@LaunchedEffect
            }
            if (icon == displayedGlyph) return@LaunchedEffect
            // Snapshot current geometry (exact mid-flight state if interrupted, or cached settled glyph plan!).
            val prevPlan = activePlan
            activePlan = if (prevPlan != null && anim.value < 0.995f) {
                MorphIconEngine.planMorph(
                    MorphIconEngine.evaluate(prevPlan, anim.value),
                    icon.compiled.sampled,
                )
            } else {
                MorphIconEngine.planMorph(displayedGlyph, icon)
            }
            displayedGlyph = icon
            anim.snapTo(0f)
            anim.animateTo(
                targetValue = 1f,
                animationSpec = AppMotion.settleSpec(),
            )
            activePlan = null
        }
        anim
    } else {
        null
    }

    // Optional crisp stroke-draw entrance (e.g. Home Hero status icon on initial open).
    val enterDrawProgress = if (drawOnEnter) {
        val anim = remember { Animatable(if (!reduceMotion) 0f else 1f) }
        LaunchedEffect(reduceMotion) {
            if (!reduceMotion && anim.value < 1f) {
                anim.animateTo(
                    targetValue = 1f,
                    animationSpec = AppMotion.panelSpec(),
                )
            } else {
                anim.snapTo(1f)
            }
        }
        anim.value
    } else {
        1f
    }

    // Soft duotone fill alpha & crisp tint transition (lazy: zero Animatable on static icons).
    val initialTint = remember { tint }
    var tintEverChanged by remember { mutableStateOf(false) }
    if (tint != initialTint) tintEverChanged = true
    val animatedTint = if (tintEverChanged && !reduceMotion) {
        animateColorAsState(
            targetValue = tint,
            animationSpec = AppMotion.panelSpec(180),
            label = "morph_tint",
        ).value
    } else {
        tint
    }

    val targetFillAlpha = if (active) duotoneFillAlpha else 0f
    val initialFillAlpha = remember { targetFillAlpha }
    var fillEverChanged by remember { mutableStateOf(false) }
    if (targetFillAlpha != initialFillAlpha) fillEverChanged = true
    val animatedFillAlpha = if (fillEverChanged && !reduceMotion) {
        animateFloatAsState(
            targetValue = targetFillAlpha,
            animationSpec = AppMotion.panelSpec(180),
            label = "morph_duotone_alpha",
        ).value
    } else {
        targetFillAlpha
    }

    // Subtle press spring micro-bounce & micro-tilt only when interactive interactionSource is provided.
    val pressScale: Float
    val pressRotation: Float
    if (interactionSource != null) {
        val isPressed by interactionSource.collectIsPressedAsState()
        pressScale = animateFloatAsState(
            targetValue = if (isPressed && !reduceMotion) 0.88f else 1f,
            animationSpec = if (reduceMotion) {
                snap()
            } else if (isPressed) {
                AppMotion.feedbackSpec()
            } else {
                AppMotion.settleSpec()
            },
            label = "morph_press_scale",
        ).value
        pressRotation = animateFloatAsState(
            targetValue = if (isPressed && !reduceMotion) -4f else 0f,
            animationSpec = if (reduceMotion) {
                snap()
            } else if (isPressed) {
                AppMotion.feedbackSpec()
            } else {
                AppMotion.settleSpec()
            },
            label = "morph_press_rot",
        ).value
    } else {
        pressScale = 1f
        pressRotation = 0f
    }

    // Continuous spin when loading/refreshing.
    val spinAngle = if (spinning && !reduceMotion) {
        val inf = rememberInfiniteTransition(label = "morph_spin")
        val deg by inf.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 820, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "morph_spin_deg",
        )
        deg
    } else {
        0f
    }

    // Only allocate scratch Path / PathMeasure / points buffer when morphing or drawing-on-enter.
    val needsScratchPath = activePlan != null || enterDrawProgress < 0.999f
    val scratchPath = if (needsScratchPath) remember { Path() } else null
    val scratchPoints = if (activePlan != null) remember { FloatArray(MorphIconEngine.SAMPLE_COUNT * 2) } else null
    val pathMeasure = if (enterDrawProgress < 0.999f) remember { PathMeasure() } else null

    val semanticsModifier = if (contentDescription != null) {
        Modifier.semantics {
            this.contentDescription = contentDescription
            this.role = Role.Image
        }
    } else {
        Modifier
    }

    Canvas(
        modifier = modifier
            .size(size)
            .then(
                if (pressScale != 1f || pressRotation != 0f || spinAngle != 0f) {
                    Modifier.graphicsLayer {
                        scaleX = pressScale
                        scaleY = pressScale
                        rotationZ = pressRotation + spinAngle
                    }
                } else {
                    Modifier
                },
            )
            .then(semanticsModifier),
    ) {
        val scaleXFactor = this.size.width / MorphIconEngine.VIEWBOX_SIZE
        val scaleYFactor = this.size.height / MorphIconEngine.VIEWBOX_SIZE
        val uniformScale = minOf(scaleXFactor, scaleYFactor)
        val mirror = displayedGlyph.autoMirror && layoutDirection == LayoutDirection.Rtl

        val strokeStyle = displayedGlyph.cachedStroke

        withTransform({
            translate(
                left = (this@Canvas.size.width - MorphIconEngine.VIEWBOX_SIZE * uniformScale) / 2f,
                top = (this@Canvas.size.height - MorphIconEngine.VIEWBOX_SIZE * uniformScale) / 2f,
            )
            scale(scaleX = uniformScale, scaleY = uniformScale, pivot = androidx.compose.ui.geometry.Offset.Zero)
            if (mirror) {
                scale(
                    scaleX = -1f,
                    scaleY = 1f,
                    pivot = androidx.compose.ui.geometry.Offset(
                        MorphIconEngine.VIEWBOX_SIZE / 2f,
                        MorphIconEngine.VIEWBOX_SIZE / 2f,
                    ),
                )
            }
        }) {
            val plan = activePlan
            val progress = morphProgress?.value ?: 1f
            val drawTrim = enterDrawProgress

            if (plan != null && progress < 0.999f && scratchPath != null && scratchPoints != null) {
                // Active Procrustes + Polar morph frame (zero per-frame heap allocation).
                drawMorphedPlan(
                    plan = plan,
                    progress = progress,
                    tint = animatedTint,
                    fillAlpha = animatedFillAlpha,
                    strokeStyle = strokeStyle,
                    scratchPath = scratchPath,
                    scratchPoints = scratchPoints,
                )
            } else if (drawTrim < 0.999f && scratchPath != null && pathMeasure != null) {
                // Crisp staggered stroke-draw entrance on analytical paths.
                drawAnalyticalWithTrim(
                    glyph = displayedGlyph,
                    trim = drawTrim,
                    tint = animatedTint,
                    fillAlpha = animatedFillAlpha * drawTrim,
                    strokeStyle = strokeStyle,
                    scratchPath = scratchPath,
                    pathMeasure = pathMeasure,
                )
            } else {
                // Rest state: razor-sharp cached analytical Bézier/arc paths with zero per-frame allocations!
                drawAnalyticalAtRest(
                    glyph = displayedGlyph,
                    tint = animatedTint,
                    fillAlpha = animatedFillAlpha,
                    strokeStyle = strokeStyle,
                )
            }
        }
    }
}

private fun DrawScope.drawAnalyticalAtRest(
    glyph: MorphGlyph,
    tint: Color,
    fillAlpha: Float,
    strokeStyle: Stroke,
) {
    val paths = glyph.analyticalPaths
    if (fillAlpha > 0.004f) {
        val fillColor = tint.copy(alpha = (tint.alpha * fillAlpha).coerceIn(0f, 1f))
        for ((path, sub) in paths) {
            if (sub.closed && sub.fillable) {
                drawPath(path = path, color = fillColor, style = Fill)
            }
        }
    }
    for ((path, _) in paths) {
        drawPath(path = path, color = tint, style = strokeStyle)
    }
}

private fun DrawScope.drawAnalyticalWithTrim(
    glyph: MorphGlyph,
    trim: Float,
    tint: Color,
    fillAlpha: Float,
    strokeStyle: Stroke,
    scratchPath: Path,
    pathMeasure: PathMeasure,
) {
    val paths = glyph.analyticalPaths
    if (fillAlpha > 0.004f) {
        val fillColor = tint.copy(alpha = (tint.alpha * fillAlpha).coerceIn(0f, 1f))
        for ((path, sub) in paths) {
            if (sub.closed && sub.fillable) {
                drawPath(path = path, color = fillColor, style = Fill)
            }
        }
    }
    val total = paths.size.coerceAtLeast(1)
    for (idx in paths.indices) {
        val (path, _) = paths[idx]
        // Gentle stagger across strokes so multi-stroke icons sketch smoothly.
        val staggerStart = (idx.toFloat() / total) * 0.28f
        val localTrim = ((trim - staggerStart) / (1f - staggerStart)).coerceIn(0f, 1f)
        if (localTrim <= 0.001f) continue
        if (localTrim >= 0.999f) {
            drawPath(path = path, color = tint, style = strokeStyle)
        } else {
            pathMeasure.setPath(path, forceClosed = false)
            scratchPath.reset()
            pathMeasure.getSegment(
                startDistance = 0f,
                stopDistance = pathMeasure.length * localTrim,
                destination = scratchPath,
                startWithMoveTo = true,
            )
            drawPath(path = scratchPath, color = tint, style = strokeStyle)
        }
    }
}

private fun DrawScope.drawMorphedPlan(
    plan: MorphPlan,
    progress: Float,
    tint: Color,
    fillAlpha: Float,
    strokeStyle: Stroke,
    scratchPath: Path,
    scratchPoints: FloatArray,
) {
    MorphIconEngine.evaluateInto(plan, progress, scratchPoints) { points, n, closed, fillable, length, rawAlpha ->
        val a = rawAlpha.coerceIn(0f, 1f)
        if (a <= 0.01f || n == 0) return@evaluateInto

        scratchPath.reset()
        if (length < 0.03f) {
            val x = points[0]
            val y = points[1]
            scratchPath.moveTo(x, y)
            scratchPath.lineTo(x + 0.01f, y)
        } else {
            scratchPath.moveTo(points[0], points[1])
            for (i in 1 until n - 1) {
                val x = points[i * 2]
                val y = points[i * 2 + 1]
                val nx = points[(i + 1) * 2]
                val ny = points[(i + 1) * 2 + 1]
                scratchPath.quadraticTo(x, y, (x + nx) * 0.5f, (y + ny) * 0.5f)
            }
            val lastX = points[(n - 1) * 2]
            val lastY = points[(n - 1) * 2 + 1]
            scratchPath.lineTo(lastX, lastY)
            if (closed) {
                scratchPath.close()
            }
        }

        if (closed && fillable && fillAlpha > 0.004f) {
            drawPath(
                path = scratchPath,
                color = tint.copy(alpha = (tint.alpha * fillAlpha * a).coerceIn(0f, 1f)),
                style = Fill,
            )
        }
        drawPath(
            path = scratchPath,
            color = tint.copy(alpha = (tint.alpha * a).coerceIn(0f, 1f)),
            style = strokeStyle,
        )
    }
}

/**
 * Reusable Morphicons Copy -> Check confirmation button:
 * Clicking smoothly morphs Copy into a crisp Checkmark (with positive feedback) for 1.6s,
 * then morphs smoothly back to Copy.
 */
@Composable
fun MorphCopyIconButton(
    onCopy: () -> Unit,
    contentDescription: String = "复制",
    modifier: Modifier = Modifier,
    iconSize: Dp = 18.dp,
    tint: Color = LocalContentColor.current,
    copiedTint: Color = MiuixColors.Green,
) {
    var copied by remember { mutableStateOf(false) }
    var resetJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    IconButton(
        onClick = {
            onCopy()
            copied = true
            resetJob?.cancel()
            resetJob = scope.launch {
                delay(1600L)
                copied = false
            }
        },
        modifier = modifier,
    ) {
        MorphIcon(
            icon = if (copied) AppIcons.Check else AppIcons.ContentCopy,
            contentDescription = contentDescription,
            size = iconSize,
            tint = if (copied) copiedTint else tint,
        )
    }
}

/**
 * Stateful helper for inline buttons (TextButton / FilledTonalButton / AssistChip) that want
 * a Copy -> Check morph without wrapping an IconButton.
 */
@Composable
fun rememberCopyMorphTrigger(): Pair<Boolean, () -> Unit> {
    var copied by remember { mutableStateOf(false) }
    var resetJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val trigger: () -> Unit = {
        copied = true
        resetJob?.cancel()
        resetJob = scope.launch {
            delay(1600L)
            copied = false
        }
    }
    return copied to trigger
}
