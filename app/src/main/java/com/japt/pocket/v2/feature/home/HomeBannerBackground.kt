package com.japt.pocket.v2.feature.home

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * 首页顶部状态横幅的动态天空背景。
 *
 * 背景渐变与各时段元素按 [HomeBannerVisual] 的权重交叉淡入淡出：
 * 白昼是明亮太阳与淡云，黄昏是橙粉晚霞与层叠暖云，夜晚是柔和月光、星点与夜幕。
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

        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(palette.skyTop, palette.skyMid, palette.skyBottom),
                start = Offset(0f, 0f),
                end = Offset(w * 0.28f, h),
            ),
            size = size,
        )

        // 三个场景各自按权重叠加，因此过渡区间会同时保留两种天空元素并渐变透明度。
        drawDayScene(palette, w, h, visual.dayWeight)
        drawDuskScene(palette, w, h, visual.duskWeight)
        drawNightScene(palette, w, h, visual.nightWeight, visual.minuteOfDay)
    }
}

private fun DrawScope.drawDayScene(
    palette: HomeBannerPalette,
    w: Float,
    h: Float,
    weight: Float,
) {
    if (weight <= 0.002f) return
    val unit = h / 150f
    val centerX = w * 0.86f
    val centerY = h * 0.27f
    val radius = h * 0.155f

    // 清晨/午后斜照在云层上的暖光。
    val washCenter = Offset(w * 0.10f, h * 1.06f)
    val washRadius = max(w, h) * 0.82f
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(palette.horizonGlow.copy(alpha = 0.34f * weight), Color.Transparent),
            center = washCenter,
            radius = washRadius,
        ),
        radius = washRadius,
        center = washCenter,
    )

    // 太阳外晕：由暖金向外自然消散。
    val haloRadius = radius * 3.6f
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                palette.orbGlow.copy(alpha = 0.55f * weight),
                palette.orbGlow.copy(alpha = 0.20f * weight),
                Color.Transparent,
            ),
            center = Offset(centerX, centerY),
            radius = haloRadius,
        ),
        radius = haloRadius,
        center = Offset(centerX, centerY),
    )

    // 太阳光芒：长短交错的圆头细线，保持轻盈明亮。
    repeat(12) { index ->
        val angle = Math.toRadians((index * 30 + 12).toDouble())
        val dx = cos(angle).toFloat()
        val dy = sin(angle).toFloat()
        val inner = radius * 1.30f
        val outer = radius * if (index % 2 == 0) 1.72f else 1.54f
        drawLine(
            color = palette.orbGlow.copy(alpha = 0.68f * weight),
            start = Offset(centerX + dx * inner, centerY + dy * inner),
            end = Offset(centerX + dx * outer, centerY + dy * outer),
            strokeWidth = unit * 1.9f,
            cap = StrokeCap.Round,
        )
    }

    // 明亮而柔和的太阳本体，左上略偏的径向高光让圆盘更有体积感。
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                Color(0xFFFFFDE8).copy(alpha = weight),
                palette.orbCore.copy(alpha = weight),
                palette.orbGlow.copy(alpha = weight),
            ),
            center = Offset(centerX - radius * 0.28f, centerY - radius * 0.28f),
            radius = radius * 1.55f,
        ),
        radius = radius,
        center = Offset(centerX, centerY),
    )

    // 淡白云朵贴着底边，让画面更有晴空层次，同时避开主要文字区域。
    drawCloud(
        center = Offset(w * 0.11f, h * 0.80f),
        scale = unit * 1.08f,
        color = palette.cloud.copy(alpha = 0.82f * weight),
    )
    drawCloud(
        center = Offset(w * 0.57f, h * 0.92f),
        scale = unit * 0.76f,
        color = palette.cloud.copy(alpha = 0.58f * weight),
    )
}

private fun DrawScope.drawDuskScene(
    palette: HomeBannerPalette,
    w: Float,
    h: Float,
    weight: Float,
) {
    if (weight <= 0.002f) return
    val unit = h / 150f

    // 低垂的落日与晚霞光晕：橙粉从右侧地平线漫开。
    val sunX = w * 0.80f
    val sunY = h * 0.56f
    val sunRadius = h * 0.165f
    val glowRadius = h * 1.08f
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                palette.orbGlow.copy(alpha = 0.52f * weight),
                palette.orbGlow.copy(alpha = 0.20f * weight),
                Color.Transparent,
            ),
            center = Offset(sunX, sunY),
            radius = glowRadius,
        ),
        radius = glowRadius,
        center = Offset(sunX, sunY),
    )
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                Color(0xFFFFF3D6).copy(alpha = weight),
                palette.orbCore.copy(alpha = weight),
                palette.orbGlow.copy(alpha = 0.95f * weight),
            ),
            center = Offset(sunX - sunRadius * 0.25f, sunY - sunRadius * 0.25f),
            radius = sunRadius * 1.5f,
        ),
        radius = sunRadius,
        center = Offset(sunX, sunY),
    )

    // 晚霞云带：宽而柔的橙粉色云朵被落日染亮。
    drawCloud(
        center = Offset(w * 0.23f, h * 0.54f),
        scale = unit * 1.28f,
        color = palette.cloud.copy(alpha = 0.48f * weight),
        spread = 1.65f,
    )
    drawCloud(
        center = Offset(w * 0.76f, h * 0.73f),
        scale = unit * 1.22f,
        color = palette.cloudSecondary.copy(alpha = 0.56f * weight),
        spread = 1.55f,
    )
    drawCloud(
        center = Offset(w * 0.47f, h * 0.91f),
        scale = unit * 0.82f,
        color = palette.cloud.copy(alpha = 0.32f * weight),
        spread = 1.4f,
    )
}

private fun DrawScope.drawNightScene(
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
            colors = listOf(palette.horizonGlow.copy(alpha = 0.22f * weight), Color.Transparent),
            center = veilCenter,
            radius = veilRadius,
        ),
        radius = veilRadius,
        center = veilCenter,
    )

    // 星点先画，随后月亮覆盖其上的星点，形成自然遮挡。
    val random = Random(0x5A17C0DE)
    repeat(46) { index ->
        val x = (0.035f + random.nextFloat() * 0.93f) * w
        val y = (0.06f + random.nextFloat() * 0.86f) * h
        val radius = unit * (0.55f + random.nextFloat() * 1.15f)
        val baseAlpha = 0.18f + random.nextFloat() * 0.48f
        // 亮度随本地分钟轻微呼吸，同一颗星的位置始终稳定。
        val breath = 0.84f + 0.16f * sin(minuteOfDay * 0.55f + index * 1.37f)
        val alpha = (baseAlpha * breath * weight).coerceIn(0f, 1f)
        val center = Offset(x, y)
        drawCircle(color = palette.star.copy(alpha = alpha), radius = radius, center = center)

        // 少数稍亮的星带一圈很淡的十字星芒，保持“柔和”而不刺眼。
        if (index % 11 == 0) {
            val ray = radius * 2.8f
            val rayColor = palette.star.copy(alpha = alpha * 0.42f)
            drawLine(rayColor, Offset(x - ray, y), Offset(x + ray, y), strokeWidth = unit * 0.55f, cap = StrokeCap.Round)
            drawLine(rayColor, Offset(x, y - ray), Offset(x, y + ray), strokeWidth = unit * 0.55f, cap = StrokeCap.Round)
        }
    }

    val moonX = w * 0.855f
    val moonY = h * 0.27f
    val moonRadius = h * 0.155f

    // 月亮柔光晕。
    val haloRadius = moonRadius * 3.25f
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                palette.moonGlow.copy(alpha = 0.30f * weight),
                palette.moonGlow.copy(alpha = 0.10f * weight),
                Color.Transparent,
            ),
            center = Offset(moonX, moonY),
            radius = haloRadius,
        ),
        radius = haloRadius,
        center = Offset(moonX, moonY),
    )

    // 柔和满月：淡奶油色月面，带少量低对比月海纹理。
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                Color(0xFFFFFBE6).copy(alpha = weight),
                palette.moon.copy(alpha = weight),
                palette.moon.copy(alpha = weight),
            ),
            center = Offset(moonX - moonRadius * 0.28f, moonY - moonRadius * 0.30f),
            radius = moonRadius * 1.65f,
        ),
        radius = moonRadius,
        center = Offset(moonX, moonY),
    )
    drawCircle(
        color = palette.moonGlow.copy(alpha = 0.24f * weight),
        radius = moonRadius * 0.21f,
        center = Offset(moonX + moonRadius * 0.24f, moonY - moonRadius * 0.10f),
    )
    drawCircle(
        color = palette.moonGlow.copy(alpha = 0.18f * weight),
        radius = moonRadius * 0.13f,
        center = Offset(moonX - moonRadius * 0.20f, moonY + moonRadius * 0.30f),
    )
    drawCircle(
        color = palette.moonGlow.copy(alpha = 0.14f * weight),
        radius = moonRadius * 0.09f,
        center = Offset(moonX + moonRadius * 0.10f, moonY + moonRadius * 0.40f),
    )

    // 贴近底部的一缕薄云，几乎融进夜色。
    drawCloud(
        center = Offset(w * 0.26f, h * 0.87f),
        scale = unit * 1.20f,
        color = palette.cloud.copy(alpha = 0.12f * weight),
        spread = 1.55f,
    )
    drawCloud(
        center = Offset(w * 0.72f, h * 0.93f),
        scale = unit * 0.92f,
        color = palette.cloudSecondary.copy(alpha = 0.09f * weight),
        spread = 1.45f,
    )
}

/**
 * 用若干个彼此重叠的椭圆合成一朵轻软的云；整朵云只填充一次 Path，
 * 所以半透明颜色不会在椭圆交叠处出现生硬的叠色接缝。
 */
private fun DrawScope.drawCloud(
    center: Offset,
    scale: Float,
    color: Color,
    spread: Float = 1f,
) {
    if (color.alpha <= 0.004f) return
    val path = Path()
    val cx = center.x
    val cy = center.y
    fun oval(left: Float, top: Float, right: Float, bottom: Float) {
        path.addOval(Rect(cx + left * scale, cy + top * scale, cx + right * scale, cy + bottom * scale))
    }
    oval(-38f * spread, -4f, 38f * spread, 12f)
    oval(-32f * spread, -12f, -2f, 8f)
    oval(-14f * spread, -23f, 14f * spread, 5f)
    oval(2f * spread, -15f, 30f * spread, 7f)
    oval(14f * spread, -8f, 36f * spread, 10f)
    drawPath(path = path, color = color)
}
