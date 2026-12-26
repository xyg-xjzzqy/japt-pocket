package com.japt.pocket.v2.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.icons.GlasmioIconResolver
import io.github.neoruaa.glasmio.icons.MaterialGlasmioIconResolver
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 零磁盘 I/O、零协程延迟的极轻矢量图标解析器（替代 71.27 MB 全量 sfcompose 离线分片）：
 * 复用应用内置 24×24 圆角等宽矢量库 [AppIcons] 并补齐全部 Apple SF Symbols 语义名，
 * 首次解析后常驻内存缓存，首帧即刻同步绘制。
 */
object JaptAppleIconResolver : GlasmioIconResolver {

    private val cache = ConcurrentHashMap<String, ImageVector>()

    private val ChevronLeftGlyph = MorphGlyph(
        "ChevronLeft",
        listOf(StrokeSpec.PathData("M15 18l-6-6 6-6")),
    )
    private val SunGlyph = MorphGlyph(
        "Sun",
        listOf(
            StrokeSpec.Circle(12f, 12f, 4f),
            StrokeSpec.Line(12f, 2f, 12f, 4.5f),
            StrokeSpec.Line(12f, 19.5f, 12f, 22f),
            StrokeSpec.Line(4.93f, 4.93f, 6.7f, 6.7f),
            StrokeSpec.Line(17.3f, 17.3f, 19.07f, 19.07f),
            StrokeSpec.Line(2f, 12f, 4.5f, 12f),
            StrokeSpec.Line(19.5f, 12f, 22f, 12f),
            StrokeSpec.Line(4.93f, 19.07f, 6.7f, 17.3f),
            StrokeSpec.Line(17.3f, 6.7f, 19.07f, 4.93f),
        ),
    )
    private val CloudSunGlyph = MorphGlyph(
        "CloudSun",
        listOf(
            StrokeSpec.PathData("M12 2v2"),
            StrokeSpec.PathData("m4.93 4.93 1.41 1.41"),
            StrokeSpec.PathData("M20 12h2"),
            StrokeSpec.PathData("m19.07 4.93-1.41 1.41"),
            StrokeSpec.PathData("M15.947 12.65a4 4 0 0 0-5.925-4.128"),
            StrokeSpec.PathData("M13 22H7a5 5 0 1 1 4.9-6H13a3 3 0 0 1 0 6Z"),
        ),
    )
    private val CloudFogGlyph = MorphGlyph(
        "CloudFog",
        listOf(
            StrokeSpec.PathData("M4 14.899A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 2.5 8.242"),
            StrokeSpec.Line(7f, 19f, 17f, 19f),
            StrokeSpec.Line(9f, 22f, 15f, 22f),
        ),
    )
    private val ContrastGlyph = MorphGlyph(
        "Contrast",
        listOf(
            StrokeSpec.Circle(12f, 12f, 9.5f),
            StrokeSpec.PathData("M12 2.5v19a9.5 9.5 0 0 0 0-19Z", fillable = true),
        ),
    )
    private val MoonStarsGlyph = MorphGlyph(
        "MoonStars",
        listOf(
            StrokeSpec.PathData("M12 3a6 6 0 0 0 9 9 9 9 0 1 1-9-9Z"),
            StrokeSpec.Line(19f, 3f, 19f, 7f),
            StrokeSpec.Line(17f, 5f, 21f, 5f),
        ),
    )
    private val BarChartGlyph = MorphGlyph(
        "BarChart",
        listOf(
            StrokeSpec.Line(18f, 20f, 18f, 10f),
            StrokeSpec.Line(12f, 20f, 12f, 4f),
            StrokeSpec.Line(6f, 20f, 6f, 14f),
        ),
    )
    private val ProgressSpinner: ImageVector by lazy {
        ImageVector.Builder("ProgressIndicator", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.2f, strokeLineCap = StrokeCap.Round) {
                repeat(8) { spoke ->
                    val angle = spoke * PI / 4.0
                    val dx = cos(angle).toFloat()
                    val dy = sin(angle).toFloat()
                    moveTo(12f + 5.5f * dx, 12f + 5.5f * dy)
                    lineTo(12f + 9.25f * dx, 12f + 9.25f * dy)
                }
            }
        }.build()
    }

    override fun resolve(systemName: String): ImageVector {
        cache[systemName]?.let { return it }
        if (systemName == "progress.indicator") return ProgressSpinner
        val glyph = glyphFor(systemName)
        val vector = if (glyph != null) {
            glyphToImageVector(systemName, glyph)
        } else {
            MaterialGlasmioIconResolver.resolve(systemName)
        }
        cache[systemName] = vector
        return vector
    }

    internal fun glyphFor(systemName: String): MorphGlyph? = when (systemName) {
        // 底部导航栏 4 大核心图标
        "house", "house.fill" -> AppIcons.HomeFilled
        "clock", "clock.fill" -> AppIcons.Schedule
        "square.stack", "square.stack.fill" -> AppIcons.GridFilled
        "person", "person.fill" -> AppIcons.PersonFilled

        // 顶部栏与基础操作
        "chevron.left", "chevron.backward" -> ChevronLeftGlyph
        "chevron.right", "chevron.forward" -> AppIcons.ChevronRight
        "pencil" -> AppIcons.Edit
        "gearshape", "gearshape.fill" -> AppIcons.Settings
        "bell", "bell.fill", "bell.badge", "bell.badge.fill" -> AppIcons.Notifications
        "magnifyingglass" -> AppIcons.Search
        "xmark", "xmark.circle.fill" -> AppIcons.Close
        "plus", "plus.circle.fill" -> AppIcons.Add

        // HUD 与状态语义
        "checkmark", "checkmark.circle", "checkmark.circle.fill", "checkmark.seal.fill" -> AppIcons.CheckCircle
        "checkmark.shield.fill", "lock.shield.fill" -> AppIcons.Shield
        "exclamationmark.triangle.fill", "exclamationmark.circle.fill" -> AppIcons.Warning
        "info.circle", "info.circle.fill" -> AppIcons.Info

        // 天气胶囊
        "sun.max.fill", "sun.max" -> SunGlyph
        "cloud.sun.fill", "cloud.sun" -> CloudSunGlyph
        "cloud.fill", "cloud" -> AppIcons.Cloud
        "cloud.rain.fill" -> AppIcons.WaterDrop
        "cloud.bolt.rain.fill" -> AppIcons.Thunderstorm
        "cloud.fog.fill" -> CloudFogGlyph
        "snowflake" -> AppIcons.AcUnit

        // 学业、校园卡、生活、交通与服务
        "graduationcap", "graduationcap.fill" -> AppIcons.School
        "chart.bar.fill", "chart.bar" -> BarChartGlyph
        "building.2.fill", "building.2" -> AppIcons.MeetingRoom
        "timer" -> AppIcons.Timer
        "calendar" -> AppIcons.CalendarMonthFilled
        "qrcode" -> AppIcons.QrCode
        "creditcard", "creditcard.fill" -> AppIcons.CreditCard
        "bolt.fill", "bolt" -> AppIcons.Bolt
        "bolt.car.fill" -> AppIcons.Plug
        "shippingbox.fill" -> AppIcons.Parcel
        "drop.fill" -> AppIcons.Shower
        "water.waves" -> AppIcons.LocalLaundry
        "wrench.and.screwdriver.fill" -> AppIcons.Build
        "bag.fill" -> AppIcons.ShoppingBag
        "books.vertical.fill" -> AppIcons.MenuBook
        "safari.fill" -> AppIcons.Explore
        "tram.fill" -> AppIcons.TrainFront
        "bus.fill" -> AppIcons.BusFront
        "rectangle.grid.2x2.fill" -> AppIcons.HallService
        "doc.text.fill" -> AppIcons.EventNote
        "heart.fill" -> AppIcons.VolunteerHeart
        "megaphone.fill" -> AppIcons.Campaign
        "bubble.left.and.bubble.right.fill" -> AppIcons.Forum

        // 我的与设置页
        "person.crop.circle.fill", "person.crop.circle.badge.checkmark" -> AppIcons.AccountCircle
        "circle.lefthalf.filled" -> ContrastGlyph
        "sparkles" -> AppIcons.AutoAwesome
        "moon.stars.fill" -> MoonStarsGlyph
        else -> null
    }

    private fun glyphToImageVector(name: String, glyph: MorphGlyph): ImageVector {
        val strokeColor = SolidColor(Color.Black)
        val strokeWidth = glyph.strokeWidth
        return ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
            autoMirror = glyph.autoMirror,
        ).apply {
            glyph.specs.forEach { spec ->
                when (spec) {
                    is StrokeSpec.PathData -> {
                        val nodes = PathParser().parsePathString(spec.d).toNodes()
                        addPath(
                            pathData = nodes,
                            stroke = strokeColor,
                            strokeLineWidth = strokeWidth,
                            strokeLineCap = StrokeCap.Round,
                            strokeLineJoin = StrokeJoin.Round,
                        )
                    }
                    is StrokeSpec.Line -> {
                        path(
                            stroke = strokeColor,
                            strokeLineWidth = strokeWidth,
                            strokeLineCap = StrokeCap.Round,
                            strokeLineJoin = StrokeJoin.Round,
                        ) {
                            moveTo(spec.x1, spec.y1)
                            lineTo(spec.x2, spec.y2)
                        }
                    }
                    is StrokeSpec.Circle -> {
                        val r = spec.r
                        val cx = spec.cx
                        val cy = spec.cy
                        val d = "M ${cx - r} $cy a $r $r 0 1 0 ${r * 2f} 0 a $r $r 0 1 0 ${-r * 2f} 0"
                        addPath(
                            pathData = addPathNodes(d),
                            stroke = strokeColor,
                            strokeLineWidth = strokeWidth,
                            strokeLineCap = StrokeCap.Round,
                            strokeLineJoin = StrokeJoin.Round,
                        )
                    }
                    is StrokeSpec.Rect -> {
                        val x = spec.x
                        val y = spec.y
                        val w = spec.width
                        val h = spec.height
                        val rx = spec.rx.coerceIn(0f, minOf(w, h) / 2f)
                        val d = if (rx <= 0.01f) {
                            "M $x $y h $w v $h h ${-w} Z"
                        } else {
                            "M ${x + rx} $y h ${w - 2 * rx} a $rx $rx 0 0 1 $rx $rx v ${h - 2 * rx} a $rx $rx 0 0 1 ${-rx} $rx h ${-(w - 2 * rx)} a $rx $rx 0 0 1 ${-rx} ${-rx} v ${-(h - 2 * rx)} a $rx $rx 0 0 1 $rx ${-rx} Z"
                        }
                        addPath(
                            pathData = addPathNodes(d),
                            stroke = strokeColor,
                            strokeLineWidth = strokeWidth,
                            strokeLineCap = StrokeCap.Round,
                            strokeLineJoin = StrokeJoin.Round,
                        )
                    }
                    is StrokeSpec.Polyline -> {
                        if (spec.coords.size >= 4) {
                            path(
                                stroke = strokeColor,
                                strokeLineWidth = strokeWidth,
                                strokeLineCap = StrokeCap.Round,
                                strokeLineJoin = StrokeJoin.Round,
                            ) {
                                moveTo(spec.coords[0], spec.coords[1])
                                var idx = 2
                                while (idx + 1 < spec.coords.size) {
                                    lineTo(spec.coords[idx], spec.coords[idx + 1])
                                    idx += 2
                                }
                                if (spec.closed) close()
                            }
                        }
                    }
                    is StrokeSpec.Dot -> {
                        val r = 0.65f
                        val d = "M ${spec.x - r} ${spec.y} a $r $r 0 1 0 ${r * 2f} 0 a $r $r 0 1 0 ${-r * 2f} 0"
                        addPath(
                            pathData = addPathNodes(d),
                            fill = strokeColor,
                            stroke = strokeColor,
                            strokeLineWidth = 1f,
                        )
                    }
                }
            }
        }.build()
    }
}
