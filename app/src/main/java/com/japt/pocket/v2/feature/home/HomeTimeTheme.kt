package com.japt.pocket.v2.feature.home

import androidx.compose.ui.graphics.Color
import com.japt.pocket.v2.core.time.CampusTime
import java.time.LocalTime
import kotlin.math.pow

/** 首页顶部横幅的两种时段主题；不再保留独立的傍晚/晚霞主题。 */
enum class HomeBannerPeriod { DAY, NIGHT }

/**
 * 顶部横幅使用的一整套颜色。
 *
 * 背景、星云与强调色只在清爽的晴空白昼和深蓝星夜之间直接过渡；[content]、[onAccent]
 * 与玻璃层颜色按混合后背景的对比度选取，保证昼夜交界处文字仍然清晰。这里不含任何
 * 太阳、月亮或晚霞专用色，避免已移除的装饰再次出现。
 */
data class HomeBannerPalette(
    val skyTop: Color,
    val skyMid: Color,
    val skyBottom: Color,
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
    val nightWeight: Float,
    val palette: HomeBannerPalette,
)

/**
 * 根据本地时间计算首页横幅主题。
 *
 * 画面只有晴空白昼与星夜两套主题：04:40–06:20 由星夜过渡到白昼，18:20–19:10 由白昼
 * 直接过渡到星夜，不再经过橙粉晚霞或大范围暮色光晕。过渡使用 smoothstep，起止处颜色的
 * 一阶变化为零，每分钟只推进很小一步，柔和但保持干净通透。
 */
object HomeTimeTheme {
    // 以当天分钟为单位的关键帧。
    private const val DAWN_START = 4 * 60 + 40f
    private const val DAWN_END = 6 * 60 + 20f
    private const val NIGHTFALL_START = 18 * 60 + 20f
    private const val NIGHTFALL_END = 19 * 60 + 10f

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
        star = Color.White,
        cloud = Color.White,
        cloudSecondary = Color.White,
        horizonGlow = Color(0xFFE8F8FF),
        accent = Color(0xFFE8F5FF),
        onAccent = darkInk,
        positive = Color(0xFF0B8B66),
        content = darkInk,
        glass = Color(0x66FFFFFF),
        glassStrong = Color(0xDBFFFFFF),
        glassBorder = Color(0x8CFFFFFF),
    )

    private val nightBase = HomeBannerPalette(
        skyTop = Color(0xFF070E28),
        skyMid = Color(0xFF121F45),
        skyBottom = Color(0xFF243763),
        star = Color(0xFFF2F6FF),
        cloud = Color(0xFF8EA4D8),
        cloudSecondary = Color(0xFFA8B7E8),
        horizonGlow = Color(0xFF6F8CD8),
        accent = Color(0xFFC7D7FF),
        onAccent = darkInk,
        positive = Color(0xFF7CE7B2),
        content = lightInk,
        glass = Color(0x2EFFFFFF),
        glassStrong = Color(0x73283F70),
        glassBorder = Color(0x3DFFFFFF),
    )

    fun resolve(time: LocalTime): HomeBannerVisual {
        val minute = time.toSecondOfDay() / 60f + time.nano / 60_000_000_000f
        val (day, night) = weightsAt(minute)
        val palette = blendPalette(dayBase, nightBase, day, night)

        val surface = blendColor(palette.skyTop, palette.skyMid, palette.skyBottom, 0.22f, 0.56f, 0.22f)
        val useLightInk = contrastRatio(lightInk, surface) > contrastRatio(darkInk, surface)
        val content = if (useLightInk) lightInk else darkInk
        val accentInk = if (contrastRatio(darkInk, palette.accent) >= contrastRatio(lightInk, palette.accent)) darkInk else lightInk
        val positive = blendColor(dayBase.positive, nightBase.positive, day, night)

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
            period = if (night > day) HomeBannerPeriod.NIGHT else HomeBannerPeriod.DAY,
            dayWeight = day,
            nightWeight = night,
            palette = finalPalette,
        )
    }

    /** 指定时刻（epoch millis）按校园时区解释的横幅视觉。 */
    fun at(epochMillis: Long): HomeBannerVisual = resolve(CampusTime.localTimeAt(epochMillis))

    /** 当前校园时间对应的横幅视觉。 */
    fun now(): HomeBannerVisual = resolve(CampusTime.localTime())

    private fun weightsAt(minute: Float): Pair<Float, Float> = when {
        minute < DAWN_START -> 0f to 1f
        minute < DAWN_END -> {
            val t = smoothStep((minute - DAWN_START) / (DAWN_END - DAWN_START))
            t to (1f - t)
        }
        minute < NIGHTFALL_START -> 1f to 0f
        minute < NIGHTFALL_END -> {
            val t = smoothStep((minute - NIGHTFALL_START) / (NIGHTFALL_END - NIGHTFALL_START))
            (1f - t) to t
        }
        else -> 0f to 1f
    }

    private fun smoothStep(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun blendPalette(
        day: HomeBannerPalette,
        night: HomeBannerPalette,
        wd: Float,
        wn: Float,
    ): HomeBannerPalette = HomeBannerPalette(
        skyTop = blendColor(day.skyTop, night.skyTop, wd, wn),
        skyMid = blendColor(day.skyMid, night.skyMid, wd, wn),
        skyBottom = blendColor(day.skyBottom, night.skyBottom, wd, wn),
        star = blendColor(day.star, night.star, wd, wn),
        cloud = blendColor(day.cloud, night.cloud, wd, wn),
        cloudSecondary = blendColor(day.cloudSecondary, night.cloudSecondary, wd, wn),
        horizonGlow = blendColor(day.horizonGlow, night.horizonGlow, wd, wn),
        accent = blendColor(day.accent, night.accent, wd, wn),
        onAccent = darkInk,
        positive = blendColor(day.positive, night.positive, wd, wn),
        content = darkInk,
        glass = day.glass,
        glassStrong = day.glassStrong,
        glassBorder = day.glassBorder,
    )

    private fun blendColor(a: Color, b: Color, wa: Float, wb: Float): Color = Color(
        red = a.red * wa + b.red * wb,
        green = a.green * wa + b.green * wb,
        blue = a.blue * wa + b.blue * wb,
        alpha = 1f,
    )

    private fun blendColor(a: Color, b: Color, c: Color, wa: Float, wb: Float, wc: Float): Color = Color(
        red = a.red * wa + b.red * wb + c.red * wc,
        green = a.green * wa + b.green * wb + c.green * wc,
        blue = a.blue * wa + b.blue * wb + c.blue * wc,
        alpha = 1f,
    )

    private fun whiteGlass(alphaHex: Int): Color = Color(1f, 1f, 1f, alpha = alphaHex / 255f)

    private fun inkGlass(alphaHex: Int): Color {
        val tinted = blendColor(Color.White, nightBase.skyMid, 0.70f, 0.30f)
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
