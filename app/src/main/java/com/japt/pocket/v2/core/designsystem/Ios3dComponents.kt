package com.japt.pocket.v2.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousRoundedRectangle
import com.kyant.shapes.Capsule
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.NavigationGlassMaterial
import io.github.neoruaa.glasmio.icons.SfIcon

/** 无障碍/实底模式：开启后自动关闭玻璃透明与光学折射，与 Glasmio `GlassAppearance.reduceTransparency` 同步。 */
val LocalReduceTransparency = staticCompositionLocalOf { false }

/** 将用户选择的玻璃材质档位映射到 Glasmio 原生 `NavigationGlassMaterial`。 */
@Composable
@ReadOnlyComposable
fun activeGlasmioMaterial(large: Boolean = false): NavigationGlassMaterial = when (LocalGlassMaterialMode.current) {
    GlassMaterialMode.CLEAR -> NavigationGlassMaterial.Clear
    GlassMaterialMode.REGULAR -> if (large) NavigationGlassMaterial.RegularLarge else NavigationGlassMaterial.RegularSmall
}

/**
 * iOS 27 3D 立体光泽彩色圆角图标底座（内置纯正 Apple SF Symbols `SfIcon`）：
 * 连续超椭圆曲线 + 顶部柔光渐变 + 内倒角高光边 + 彩色环境投影，用于首页快捷入口、工具页、我的与设置页。
 */
@Composable
fun Ios3dIconTile(
    systemName: String,
    startColor: Color,
    endColor: Color,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    iconSize: Dp = 20.dp,
    cornerRadius: Dp = (size.value * 0.28f).dp,
    iconTint: Color = Color.White,
    contentDescription: String? = null,
) {
    val shape = remember(cornerRadius) { ContinuousRoundedRectangle(cornerRadius) }
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    Box(
        modifier = modifier
            .size(size)
            .shadow(
                elevation = if (dark) 8.dp else 7.dp,
                shape = shape,
                clip = false,
                ambientColor = startColor.copy(alpha = if (dark) 0.50f else 0.34f),
                spotColor = endColor.copy(alpha = if (dark) 0.62f else 0.44f),
            )
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(startColor, endColor),
                    start = Offset.Zero,
                    end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
                ),
            )
            .drawWithContent {
                // 顶部 3D 球面高光弧层，赋予立体玻璃按键光泽感
                val sheenH = this.size.height * 0.48f
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.38f),
                        0.65f to Color.White.copy(alpha = 0.08f),
                        1f to Color.Transparent,
                        startY = 0f,
                        endY = sheenH,
                    ),
                    size = Size(this.size.width, sheenH),
                )
                drawContent()
            }
            .border(
                width = 0.75.dp,
                brush = Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0.62f),
                    0.5f to Color.White.copy(alpha = 0.14f),
                    1f to Color.Black.copy(alpha = 0.16f),
                ),
                shape = shape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        SfIcon(
            systemName = systemName,
            contentDescription = contentDescription,
            size = iconSize,
            tint = iconTint,
            weight = FontWeight.SemiBold,
        )
    }
}

/**
 * 为任意 iOS 27 3D 卡片添加多层空间景深阴影 + 顶部物理高光斜切与微弱底边厚度。
 */
@Composable
fun Modifier.ios3dSurfaceDepth(
    shape: Shape,
    elevation: Dp = 10.dp,
    glowColor: Color? = null,
): Modifier {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val clear = LocalGlassMaterialMode.current == GlassMaterialMode.CLEAR && !LocalReduceTransparency.current
    val ambient = glowColor?.copy(alpha = if (dark) 0.34f else 0.20f)
        ?: Color.Black.copy(alpha = if (dark) 0.46f else 0.10f)
    val spot = glowColor?.copy(alpha = if (dark) 0.46f else 0.28f)
        ?: Color.Black.copy(alpha = if (dark) 0.56f else 0.14f)
    val topSpec = Color.White.copy(
        alpha = when {
            dark && clear -> 0.36f
            dark -> 0.24f
            clear -> 0.92f
            else -> 0.84f
        },
    )
    val bottomSpec = if (dark) {
        Color.White.copy(alpha = 0.08f)
    } else {
        Color.Black.copy(alpha = 0.055f)
    }
    val innerBevel = Color.White.copy(
        alpha = when {
            dark -> 0.08f
            clear -> 0.36f
            else -> 0.28f
        },
    )
    return this
        .then(
            if (elevation > 0.dp) {
                Modifier.shadow(
                    elevation = elevation,
                    shape = shape,
                    clip = false,
                    ambientColor = ambient,
                    spotColor = spot,
                )
            } else {
                Modifier
            },
        )
        .clip(shape)
        .drawWithContent {
            drawContent()
            // 顶部 3D 倒角微反光，增强玻璃厚度立体感
            val bevelH = minOf(size.height * 0.16f, 16.dp.toPx())
            if (bevelH > 1f) {
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to innerBevel,
                        1f to Color.Transparent,
                        startY = 0f,
                        endY = bevelH,
                    ),
                    size = Size(size.width, bevelH),
                )
            }
        }
        .border(
            width = 0.85.dp,
            brush = Brush.verticalGradient(
                0f to topSpec,
                0.38f to topSpec.copy(alpha = topSpec.alpha * 0.28f),
                0.82f to Color.Transparent,
                1f to bottomSpec,
            ),
            shape = shape,
        )
}

/**
 * iOS 27 3D 立体卡片容器（连续超椭圆 + 立体阴影 + 半透明玻璃光泽面 + 物理弹性按压）。
 */
@Composable
fun Ios3dCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 24.dp,
    elevation: Dp = 10.dp,
    containerColor: Color = Color.Unspecified,
    contentColor: Color = GlasmioTheme.colors.content,
    glowColor: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = remember(cornerRadius) { ContinuousRoundedRectangle(cornerRadius) }
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val reduceTransparency = LocalReduceTransparency.current
    val clear = LocalGlassMaterialMode.current == GlassMaterialMode.CLEAR && !reduceTransparency
    val baseFill = if (containerColor == Color.Unspecified) {
        GlasmioTheme.colors.elevatedBackground
    } else {
        containerColor
    }
    val resolvedFill = when {
        reduceTransparency -> baseFill.copy(alpha = 1f)
        clear -> baseFill.copy(alpha = if (dark) 0.56f else 0.64f)
        else -> baseFill.copy(alpha = if (dark) 0.78f else 0.86f)
    }

    if (onClick != null) {
        val interaction = remember { MutableInteractionSource() }
        Surface(
            onClick = onClick,
            modifier = modifier
                .hyperSpringPress(interaction, pressedScale = 0.975f, shape = shape)
                .ios3dSurfaceDepth(shape = shape, elevation = elevation, glowColor = glowColor),
            shape = shape,
            color = resolvedFill,
            contentColor = contentColor,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            interactionSource = interaction,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(AppSpacing.CardPadding),
                content = content,
            )
        }
    } else {
        Surface(
            modifier = modifier.ios3dSurfaceDepth(shape = shape, elevation = elevation, glowColor = glowColor),
            shape = shape,
            color = resolvedFill,
            contentColor = contentColor,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(AppSpacing.CardPadding),
                content = content,
            )
        }
    }
}

/** 胶囊状态徽标（支持 SF Symbol + 半透明活力底色）。 */
@Composable
fun IosGlassPillBadge(
    text: String,
    modifier: Modifier = Modifier,
    systemName: String? = null,
    containerColor: Color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
    contentColor: Color = MaterialTheme.colorScheme.primary,
) {
    val shape = Capsule()
    Row(
        modifier = modifier
            .clip(shape)
            .background(containerColor)
            .border(0.6.dp, contentColor.copy(alpha = 0.22f), shape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (systemName != null) {
            SfIcon(
                systemName = systemName,
                contentDescription = null,
                size = 13.dp,
                tint = contentColor,
                weight = FontWeight.SemiBold,
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * 3D 磨砂亚克力课程块光泽与顶部倒角高光修饰符（集中在 core.designsystem 以遵循设计契约）。
 */
fun Modifier.ios3dCourseBlockGloss(
    shape: Shape,
    topGloss: Color,
    rimBrush: Brush,
    isLive: Boolean,
): Modifier = this
    .background(
        Brush.verticalGradient(
            0f to topGloss,
            0.45f to Color.Transparent,
        ),
    )
    .border(
        width = if (isLive) 1.35.dp else 0.75.dp,
        brush = rimBrush,
        shape = shape,
    )

/** 常用 3D 图标渐变色板（贴近 iOS 原生应用图标质感）。 */
object Ios3dGradients {
    val Blue = Color(0xFF38A3FF) to Color(0xFF0066FF)
    val Indigo = Color(0xFF6366F1) to Color(0xFF4338CA)
    val Cyan = Color(0xFF22D3EE) to Color(0xFF0284C7)
    val Teal = Color(0xFF2DD4BF) to Color(0xFF0D9488)
    val Green = Color(0xFF34D399) to Color(0xFF16A34A)
    val Orange = Color(0xFFFB923C) to Color(0xFFEA580C)
    val Amber = Color(0xFFFBBF24) to Color(0xFFD97706)
    val Pink = Color(0xFFF472B6) to Color(0xFFDB2777)
    val Red = Color(0xFFF87171) to Color(0xFFDC2626)
    val Purple = Color(0xFFA78BFA) to Color(0xFF7C3AED)
    val Slate = Color(0xFF64748B) to Color(0xFF334155)
}
