package com.japt.pocket.v2.feature.home

import androidx.compose.ui.graphics.Color
import java.time.LocalTime
import kotlin.math.pow

/** 首页顶部横幅的三种时段主题。 */
enum class HomeBannerPeriod { DAY, DUSK, NIGHT }

/**
 * 顶部横幅使用的一整套颜色。
 *
 * 背景、光晕、云朵与强调色随时段连续混合；[content]、[onAccent] 与玻璃层颜色则按混合后
 * 背景的对比度选取，保证在昼夜交界处文字仍然清晰。
 */
data class HomeBannerPalette(
    val skyTop: Color,
    val skyMid: Color,
    val skyBottom: Color,
    val orbCore: Color,
    val orbGlow: Color,
    val moon: Color,
    val moonGlow: Color,
    val star: Color,
    val cloud: Color,
    val cloudSecondary: Color,
    val horizonGlow: Color,
    val accent: Color,
    val onAccent: Color,
    val positive: Color,
    val content: Color,
    val glass: Color,
    val glassStrong: Color,
    val glassBorder: Color,
)

data class HomeBannerVisual(
    val minuteOfDay: Float,
    val period: HomeBannerPeriod,
    val dayWeight: Float,
    val duskWeight: Float,
    val nightWeight: Float,
    val palette: HomeBannerPalette,
)

/** 夜间月亮的位置与可见度；坐标为相对横幅宽高的比例。 */
internal data class HomeBannerMoonPlacement(
    val xFraction: Float,
    val yFraction: Float,
    val radiusFraction: Float,
    val alpha: Float,
)

/** 月亮只在夜晚权重大于零时柔和显现；白昼与黄昏不绘制任何太阳或月亮圆盘。 */
internal fun HomeBannerVisual.moonPlacement(): HomeBannerMoonPlacement? {
    if (nightWeight <= 0.002f) return null
    return HomeBannerMoonPlacement(
        xFraction = 0.845f,
        yFraction = 0.275f,
        radiusFraction = 0.132f,
        alpha = nightWeight.coerceIn(0f, 1f),
    )
}

/**
 * 根据本地时间计算首页横幅主题。
 *
 * 时段不是整点硬切：清晨 04:40–06:20 由星夜平滑过渡到白昼，16:20–17:10 由白昼沉入晚霞，
 * 18:20–19:30 再由晚霞过渡到星夜。过渡使用 smoothstep，起止处颜色的一阶变化为零，
 * 每分钟只推进很小一步，因此横幅会随本地时间自然呼吸而不是突然换色。
 */
object HomeTimeTheme {
    // 以当天分钟为单位的关键帧。
    private const val DAWN_START = 4 * 60 + 40f
    private const val DAWN_END = 6 * 60 + 20f
    private const val GOLDEN_START = 16 * 60 + 20f
    private const val GOLDEN_END = 17 * 60 + 10f
    private const val TWILIGHT_START = 18 * 60 + 20f
    private const val TWILIGHT_END = 19 * 60 + 30f

    private val darkInk = Color(0xFF071425)
    private val lightInk = Color.White
    private const val GLASS_LIGHT = 0x66
    private const val GLASS_STRONG_LIGHT = 0xDB
    private const val GLASS_DARK = 0x2E
    private const val GLASS_STRONG_DARK = 0x73

    private val dayBase = HomeBannerPalette(
        skyTop = Color(0xFF3FA9F5),
        skyMid = Color(0xFF7FD0FF),
        skyBottom = Color(0xFFE7F7FF),
        orbCore = Color(0xFFFFF3A6),
        orbGlow = Color(0xFFFFD45A),
        moon = Color(0xFFFFF3C4),
        moonGlow = Color(0xFFFFE9A8),
        star = Color(0xFFFFFFFF),
        cloud = Color(0xFFFFFFFF),
        cloudSecondary = Color(0xFFFFFFFF),
        horizonGlow = Color(0xFFFFF3C4),
        accent = Color(0xFFFFD45A),
        onAccent = darkInk,
        positive = Color(0xFF0B8B66),
        content = darkInk,
        glass = Color(0x66FFFFFF),
        glassStrong = Color(0xDBFFFFFF),
        glassBorder = Color(0x8CFFFFFF),
    )

    private val duskBase = HomeBannerPalette(
        skyTop = Color(0xFFB9A2F4),
        skyMid = Color(0xFFFF9FB0),
        skyBottom = Color(0xFFFFD2A0),
        orbCore = Color(0xFFFFE4A8),
        orbGlow = Color(0xFFFF8E6E),
        moon = Color(0xFFFFF0D0),
        moonGlow = Color(0xFFFFD9A8),
        star = Color(0xFFFFF4E6),
        cloud = Color(0xFFFFE3DC),
        cloudSecondary = Color(0xFFFFB39C),
        horizonGlow = Color(0xFFFFA36B),
        accent = Color(0xFFFFB38E),
        onAccent = darkInk,
        positive = Color(0xFF0C7C67),
        content = darkInk,
        glass = Color(0x66FFFFFF),
        glassStrong = Color(0xDBFFFFFF),
        glassBorder = Color(0x8CFFFFFF),
    )

    private val nightBase = HomeBannerPalette(
        skyTop = Color(0xFF070E28),
        skyMid = Color(0xFF121F45),
        skyBottom = Color(0xFF243763),
        orbCore = Color(0xFFFFF5CC),
        orbGlow = Color(0xFF9FB6FF),
        moon = Color(0xFFFFF0BE),
        moonGlow = Color(0xFFFFE08A),
        star = Color(0xFFF2F6FF),
        cloud = Color(0xFF8EA4D8),
        cloudSecondary = Color(0xFFA8B7E8),
        horizonGlow = Color(0xFF6F8CD8),
        accent = Color(0xFFC7D7FF),
        onAccent = darkInk,
        positive = Color(0xFF7CE7B2),
        content = lightInk,
        glass = Color(0x2EFFFFFF),
        glassStrong = Color(0x7334487A),
        glassBorder = Color(0x3DFFFFFF),
    )

    fun resolve(time: LocalTime): HomeBannerVisual {
        val minute = time.toSecondOfDay() / 60f + time.nano / 60_000_000_000f
        val (day, dusk, night) = weightsAt(minute)
        val palette = blendPalette(dayBase, duskBase, nightBase, day, dusk, night)

        val surface = blendColor(palette.skyTop, palette.skyMid, palette.skyBottom, 0.22f, 0.56f, 0.22f)
        val useLightInk = contrastRatio(lightInk, surface) > contrastRatio(darkInk, surface)
        val content = if (useLightInk) lightInk else darkInk
        val accentInk = if (contrastRatio(darkInk, palette.accent) >= contrastRatio(lightInk, palette.accent)) darkInk else lightInk
        val positive = blendColor(dayBase.positive, duskBase.positive, nightBase.positive, day, dusk, night)

        val finalPalette = palette.copy(
            content = content,
            onAccent = accentInk,
            positive = positive,
            glass = if (useLightInk) inkGlass(GLASS_DARK) else whiteGlass(GLASS_LIGHT),
            glassStrong = if (useLightInk) inkGlass(GLASS_STRONG_DARK) else whiteGlass(GLASS_STRONG_LIGHT),
            glassBorder = if (useLightInk) Color(0x3DFFFFFF) else Color(0x8CFFFFFF),
        )
        return HomeBannerVisual(
            minuteOfDay = minute,
            period = periodFor(day, dusk, night),
            dayWeight = day,
            duskWeight = dusk,
            nightWeight = night,
            palette = finalPalette,
        )
    }

    /** 当前本地时间对应的横幅视觉。 */
    fun now(): HomeBannerVisual = resolve(LocalTime.now())

    private fun weightsAt(minute: Float): Triple<Float, Float, Float> = when {
        minute < DAWN_START -> Triple(0f, 0f, 1f)
        minute < DAWN_END -> {
            val t = smoothStep((minute - DAWN_START) / (DAWN_END - DAWN_START))
            Triple(t, 0f, 1f - t)
        }
        minute < GOLDEN_START -> Triple(1f, 0f, 0f)
        minute < GOLDEN_END -> {
            val t = smoothStep((minute - GOLDEN_START) / (GOLDEN_END - GOLDEN_START))
            Triple(1f - t, t, 0f)
        }
        minute < TWILIGHT_START -> Triple(0f, 1f, 0f)
        minute < TWILIGHT_END -> {
            val t = smoothStep((minute - TWILIGHT_START) / (TWILIGHT_END - TWILIGHT_START))
            Triple(0f, 1f - t, t)
        }
        else -> Triple(0f, 0f, 1f)
    }

    private fun periodFor(day: Float, dusk: Float, night: Float): HomeBannerPeriod = when {
        night > day && night >= dusk -> HomeBannerPeriod.NIGHT
        day >= dusk -> HomeBannerPeriod.DAY
        else -> HomeBannerPeriod.DUSK
    }

    private fun smoothStep(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun blendPalette(
        day: HomeBannerPalette,
        dusk: HomeBannerPalette,
        night: HomeBannerPalette,
        wd: Float,
        wk: Float,
        wn: Float,
    ): HomeBannerPalette = HomeBannerPalette(
        skyTop = blend3(day.skyTop, dusk.skyTop, night.skyTop, wd, wk, wn),
        skyMid = blend3(day.skyMid, dusk.skyMid, night.skyMid, wd, wk, wn),
        skyBottom = blend3(day.skyBottom, dusk.skyBottom, night.skyBottom, wd, wk, wn),
        orbCore = blend3(day.orbCore, dusk.orbCore, night.orbCore, wd, wk, wn),
        orbGlow = blend3(day.orbGlow, dusk.orbGlow, night.orbGlow, wd, wk, wn),
        moon = blend3(day.moon, dusk.moon, night.moon, wd, wk, wn),
        moonGlow = blend3(day.moonGlow, dusk.moonGlow, night.moonGlow, wd, wk, wn),
        star = blend3(day.star, dusk.star, night.star, wd, wk, wn),
        cloud = blend3(day.cloud, dusk.cloud, night.cloud, wd, wk, wn),
        cloudSecondary = blend3(day.cloudSecondary, dusk.cloudSecondary, night.cloudSecondary, wd, wk, wn),
        horizonGlow = blend3(day.horizonGlow, dusk.horizonGlow, night.horizonGlow, wd, wk, wn),
        accent = blend3(day.accent, dusk.accent, night.accent, wd, wk, wn),
        onAccent = darkInk,
        positive = blend3(day.positive, dusk.positive, night.positive, wd, wk, wn),
        content = darkInk,
        glass = day.glass,
        glassStrong = day.glassStrong,
        glassBorder = day.glassBorder,
    )

    private fun blend3(a: Color, b: Color, c: Color, wa: Float, wb: Float, wc: Float): Color = Color(
        red = a.red * wa + b.red * wb + c.red * wc,
        green = a.green * wa + b.green * wb + c.green * wc,
        blue = a.blue * wa + b.blue * wb + c.blue * wc,
        alpha = 1f,
    )

    private fun blendColor(a: Color, b: Color, c: Color, wa: Float, wb: Float, wc: Float): Color = blend3(a, b, c, wa, wb, wc)

    private fun whiteGlass(alphaHex: Int): Color = Color(1f, 1f, 1f, alpha = alphaHex / 255f)

    private fun inkGlass(alphaHex: Int): Color {
        val tinted = blendColor(Color.White, nightBase.skyMid, Color(0xFF0B1633), 0.55f, 0.30f, 0.15f)
        return Color(tinted.red, tinted.green, tinted.blue, alpha = alphaHex / 255f)
    }

    /** WCAG 相对亮度对比度，供文字/玻璃层可读性选择与回归测试使用。 */
    fun contrastRatio(foreground: Color, background: Color): Float {
        val a = relativeLuminance(foreground)
        val b = relativeLuminance(background)
        val lighter = maxOf(a, b)
        val darker = minOf(a, b)
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    private fun relativeLuminance(color: Color): Float {
        fun channel(value: Float): Float = if (value <= 0.04045f) value / 12.92f else ((value + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
        return 0.2126f * channel(color.red) + 0.7152f * channel(color.green) + 0.0722f * channel(color.blue)
    }
}
