package com.japt.pocket.v2.feature.home

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * 首页顶部状态横幅的动态天空背景。
 *
 * 画面由两层构成：在晴空白昼与深蓝星夜之间直接过渡的天空渐变，以及用多层径向柔光
 * 绘制的体积云。夜间只保留星点与低亮度冷色云，不绘制太阳、月亮、晚霞或放射线；
 * 云和星体全部是柔边填色，没有勾线。
 * 所有装饰都画在内容之下，不拦截点击，也不参与无障碍语义。
 */
@Composable
internal fun HomeTimeBannerBackground(
    visual: HomeBannerVisual,
    modifier: Modifier = Modifier,
) {
    val palette = visual.palette
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        // 天空底色：对角线渐变让上方更深邃、右下更通透。
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(palette.skyTop, palette.skyMid, palette.skyBottom),
                start = Offset(0f, 0f),
                end = Offset(w * 0.28f, h),
            ),
            size = size,
        )

        // 先用大范围、低透明度的渐变叠出空气感，再放星体，最后让云层浮在前面。
        drawDayAtmosphere(palette, w, h, visual.dayWeight)
        drawNightAtmosphere(palette, w, h, visual.nightWeight, visual.minuteOfDay)

        drawDayClouds(palette, w, h, visual.dayWeight)
        drawNightClouds(palette, w, h, visual.nightWeight)
    }
}

// ── 大气层 ────────────────────────────────────────────────────────────────

private fun DrawScope.drawDayAtmosphere(
    palette: HomeBannerPalette,
    w: Float,
    h: Float,
    weight: Float,
) {
    if (weight <= 0.002f) return

    // 左下角一层很淡的晴空亮色，增加通透感，不描绘任何光源。
    val airyCenter = Offset(w * 0.06f, h * 1.08f)
    val airyRadius = max(w, h) * 0.88f
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                palette.horizonGlow.copy(alpha = 0.32f * weight),
                palette.horizonGlow.copy(alpha = 0.10f * weight),
                Color.Transparent,
            ),
            center = airyCenter,
            radius = airyRadius,
        ),
        radius = airyRadius,
        center = airyCenter,
    )

    // 左上方一层极淡的冷白光，让晴空看起来更通透而不是一块纯色。
    val airCenter = Offset(w * 0.20f, h * 0.02f)
    val airRadius = w * 0.62f
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.14f * weight),
                Color.White.copy(alpha = 0.04f * weight),
                Color.Transparent,
            ),
            center = airCenter,
            radius = airRadius,
        ),
        radius = airRadius,
        center = airCenter,
    )
}

private fun DrawScope.drawNightAtmosphere(
    palette: HomeBannerPalette,
    w: Float,
    h: Float,
    weight: Float,
    minuteOfDay: Float,
) {
    if (weight <= 0.002f) return
    val unit = h / 150f

    // 夜幕底部极淡的靛蓝辉光，避免深色显得死板。
    val veilCenter = Offset(w * 0.12f, h * 1.10f)
    val veilRadius = max(w, h) * 0.84f
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                palette.horizonGlow.copy(alpha = 0.22f * weight),
                palette.horizonGlow.copy(alpha = 0.06f * weight),
                Color.Transparent,
            ),
            center = veilCenter,
            radius = veilRadius,
        ),
        radius = veilRadius,
        center = veilCenter,
    )

    // 星星：柔边圆点与光晕，不用十字线。位置由固定种子决定，每分钟仅亮度轻微呼吸。
    val random = Random(0x5A17C0DE)
    repeat(46) { index ->
        val x = (0.035f + random.nextFloat() * 0.93f) * w
        val y = (0.045f + random.nextFloat() * 0.82f) * h
        val radius = unit * (0.42f + random.nextFloat() * 1.08f)
        val baseAlpha = 0.20f + random.nextFloat() * 0.52f
        val breath = 0.84f + 0.16f * sin(minuteOfDay * 0.55f + index * 1.37f)
        val alpha = (baseAlpha * breath * weight).coerceIn(0f, 1f)
        val center = Offset(x, y)

        if (index % 9 == 0) {
            val glowRadius = radius * 4.8f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        palette.star.copy(alpha = alpha * 0.42f),
                        palette.star.copy(alpha = alpha * 0.14f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = glowRadius,
                ),
                radius = glowRadius,
                center = center,
            )
        }
        drawCircle(color = palette.star.copy(alpha = alpha), radius = radius, center = center)
    }
}

// ── 云层 ──────────────────────────────────────────────────────────────────

private fun DrawScope.drawDayClouds(
    palette: HomeBannerPalette,
    w: Float,
    h: Float,
    weight: Float,
) {
    if (weight <= 0.002f) return
    val unit = h / 150f
    val shade = Color(0xFFB9E7FF)

    // 贴近底边的蓬松积云，像刚被风推过来。
    drawCloud(
        center = Offset(w * 0.11f, h * 0.82f),
        scale = unit * 1.02f,
        highlight = Color.White,
        core = palette.cloud,
        shade = shade,
        opacity = weight * 0.96f,
        spread = 1.22f,
    )
    drawCloud(
        center = Offset(w * 0.58f, h * 0.94f),
        scale = unit * 0.76f,
        highlight = Color.White,
        core = palette.cloud,
        shade = shade,
        opacity = weight * 0.70f,
        spread = 1.16f,
    )
    // 右上角一缕很薄的高云，为主要内容留出干净的文字背景。
    drawCloud(
        center = Offset(w * 0.76f, h * 0.10f),
        scale = unit * 0.43f,
        highlight = Color.White,
        core = palette.cloud,
        shade = shade,
        opacity = weight * 0.30f,
        spread = 1.42f,
    )
}

private fun DrawScope.drawNightClouds(
    palette: HomeBannerPalette,
    w: Float,
    h: Float,
    weight: Float,
) {
    if (weight <= 0.002f) return
    val unit = h / 150f
    val shade = Color(0xFF33477A)

    // 夜间薄云只留下克制的冷色轮廓，亮度很低，不抢文字。
    drawCloud(
        center = Offset(w * 0.20f, h * 0.87f),
        scale = unit * 1.06f,
        highlight = palette.cloudSecondary,
        core = palette.cloud,
        shade = shade,
        opacity = weight * 0.25f,
        spread = 1.55f,
    )
    drawCloud(
        center = Offset(w * 0.74f, h * 0.95f),
        scale = unit * 0.80f,
        highlight = palette.cloudSecondary,
        core = palette.cloud,
        shade = shade,
        opacity = weight * 0.18f,
        spread = 1.45f,
    )
    // 一缕几乎透明的远云横过高处，让夜空更有层次，但不遮挡内容。
    drawCloud(
        center = Offset(w * 0.81f, h * 0.36f),
        scale = unit * 0.46f,
        highlight = palette.cloudSecondary,
        core = palette.cloud,
        shade = shade,
        opacity = weight * 0.12f,
        spread = 1.35f,
    )
}

private data class CloudPuff(
    val x: Float,
    val y: Float,
    val radius: Float,
    val density: Float,
)

// 从下缘到顶部依次堆叠：两侧先铺底，中间和上方的团块更明亮、更饱满。
private val cloudPuffs = listOf(
    CloudPuff(-32f, 5f, 16f, 0.68f),
    CloudPuff(31f, 6f, 15f, 0.66f),
    CloudPuff(-18f, 3f, 20f, 0.82f),
    CloudPuff(16f, 3f, 20f, 0.82f),
    CloudPuff(-2f, -6f, 24f, 0.96f),
    CloudPuff(-20f, -10f, 16f, 0.80f),
    CloudPuff(16f, -12f, 17f, 0.86f),
    CloudPuff(-39f, 8f, 11f, 0.52f),
    CloudPuff(39f, 8f, 11f, 0.50f),
)

/**
 * 一朵立体的柔边积云：由多个径向渐变团块融合而成，每个团块从受光侧的高光逐渐过渡到
 * 背光侧的阴影色并以全透明收尾。没有描边、没有硬切边，重叠处自然累积成棉絮般的厚度。
 */
private fun DrawScope.drawCloud(
    center: Offset,
    scale: Float,
    highlight: Color,
    core: Color,
    shade: Color,
    opacity: Float,
    spread: Float = 1f,
) {
    if (opacity <= 0.004f) return
    for (puff in cloudPuffs) {
        val puffCenter = Offset(
            center.x + puff.x * spread * scale,
            center.y + puff.y * scale,
        )
        drawCloudPuff(
            center = puffCenter,
            radius = puff.radius * scale,
            highlight = highlight,
            core = core,
            shade = shade,
            strength = (opacity * puff.density).coerceIn(0f, 1f),
        )
    }
}

private fun DrawScope.drawCloudPuff(
    center: Offset,
    radius: Float,
    highlight: Color,
    core: Color,
    shade: Color,
    strength: Float,
) {
    if (strength <= 0.004f) return
    val bodyRadius = radius * 1.20f
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                core.copy(alpha = (0.78f * strength).coerceIn(0f, 1f)),
                core.copy(alpha = (0.68f * strength).coerceIn(0f, 1f)),
                shade.copy(alpha = (0.34f * strength).coerceIn(0f, 1f)),
                shade.copy(alpha = 0f),
            ),
            center = center,
            radius = bodyRadius,
        ),
        radius = bodyRadius,
        center = center,
    )

    // 受光面在团块的右上侧，暗部留在左下方，保持云朵柔和体积感。
    val lightCenter = Offset(center.x + radius * 0.20f, center.y - radius * 0.24f)
    val lightRadius = radius * 0.86f
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                highlight.copy(alpha = (0.62f * strength).coerceIn(0f, 1f)),
                highlight.copy(alpha = (0.20f * strength).coerceIn(0f, 1f)),
                highlight.copy(alpha = 0f),
            ),
            center = lightCenter,
            radius = lightRadius,
        ),
        radius = lightRadius,
        center = lightCenter,
    )
}
