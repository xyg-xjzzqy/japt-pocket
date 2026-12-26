package com.japt.pocket.v2.core.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousRoundedRectangle
import com.kyant.shapes.Capsule
import io.github.neoruaa.glasmio.glass.NavigationGlassMaterial
import io.github.neoruaa.glasmio.icons.SfIcon

/** 无障碍/实底模式：与 Glasmio `GlassAppearance.reduceTransparency` 同步。 */
val LocalReduceTransparency = staticCompositionLocalOf { false }

/** 将用户选择的玻璃材质档位映射到 Glasmio 原生 `NavigationGlassMaterial`（供底部悬浮胶囊栏使用）。 */
@Composable
@ReadOnlyComposable
fun activeGlasmioMaterial(large: Boolean = false): NavigationGlassMaterial = when (LocalGlassMaterialMode.current) {
    GlassMaterialMode.CLEAR -> NavigationGlassMaterial.Clear
    GlassMaterialMode.REGULAR -> if (large) NavigationGlassMaterial.RegularLarge else NavigationGlassMaterial.RegularSmall
}

/**
 * Apple Style 极简图标块（严格遵守无渐变、黑白灰 + Apple 蓝克制规范）：
 * 纯平 Apple 灰底座（#F5F5F7 / 深色 #2C2C2E）+ 极细轮廓 + 克制单色 Apple SF Symbol（默认 Apple 蓝 #0071E3，
 * 仅在明确状态语义时使用 Apple 绿 #34C759 / Apple 红 #FF3B30 / 中性灰）。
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
    iconTint: Color = Color.Unspecified,
    contentDescription: String? = null,
    interactionSource: MutableInteractionSource? = null,
) {
    @Suppress("UNUSED_VARIABLE")
    val ignoredEndColor = endColor
    val shape = remember(cornerRadius) { ContinuousRoundedRectangle(cornerRadius) }
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f

    // 严格限制全页强调色在 Apple 蓝 / 语义绿 / 语义红 / 中性灰之内，杜绝彩虹花哨配色。
    val resolvedTint = when {
        iconTint != Color.Unspecified && iconTint != Color.White -> iconTint
        startColor == Ios3dGradients.Green.first -> scheme.tertiary
        startColor == Ios3dGradients.Red.first -> scheme.error
        startColor == Ios3dGradients.Slate.first -> scheme.onSurfaceVariant
        else -> scheme.primary
    }
    val tileBg = if (dark) Color(0xFF2C2C2E) else Color(0xFFF5F5F7)
    val tileBorder = if (dark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)

    // Contextual Depth：父级按下/交互时图标微放大 1.05x，赋予轻盈视差纵深感。
    val pressed = interactionSource?.collectIsPressedAsState()?.value == true
    val iconScale by animateFloatAsState(
        targetValue = if (pressed && !rememberReduceMotion()) 1.05f else 1f,
        animationSpec = AppMotion.appleSpec(durationMillis = 320),
        label = "apple_icon_depth_scale",
    )

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(tileBg)
            .border(width = 0.5.dp, color = tileBorder, shape = shape),
        contentAlignment = Alignment.Center,
    ) {
        SfIcon(
            systemName = systemName,
            contentDescription = contentDescription,
            size = iconSize,
            tint = resolvedTint,
            weight = FontWeight.Medium,
            modifier = Modifier.graphicsLayer {
                scaleX = iconScale
                scaleY = iconScale
            },
        )
    }
}

/**
 * Apple Style 微妙投影与极细轮廓（shadow-[0_4px_12px_rgba(0,0,0,0.08)]）：
 * 严禁重阴影、彩色光晕或渐变边框，仅用轻盈中性投影与 0.5dp 发丝边勾勒纯白卡片层次。
 */
@Composable
fun Modifier.ios3dSurfaceDepth(
    shape: Shape,
    elevation: Dp = 4.dp,
    glowColor: Color? = null,
): Modifier {
    @Suppress("UNUSED_VARIABLE")
    val ignoredGlow = glowColor
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val clampedElevation = elevation.coerceIn(0.dp, 5.dp)
    val shadowAlpha = if (dark) 0.30f else 0.08f
    val hairline = if (dark) {
        Color.White.copy(alpha = 0.10f)
    } else {
        Color.Black.copy(alpha = 0.05f)
    }
    return this
        .then(
            if (clampedElevation > 0.dp) {
                Modifier.shadow(
                    elevation = clampedElevation,
                    shape = shape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = shadowAlpha),
                    spotColor = Color.Black.copy(alpha = shadowAlpha),
                )
            } else {
                Modifier
            },
        )
        .clip(shape)
        .border(
            width = 0.5.dp,
            color = hairline,
            shape = shape,
        )
}

/**
 * Apple Style 纯白极简卡片容器（rounded-2xl + 微妙阴影 + active:scale-[0.98] 阻尼按压）。
 */
@Composable
fun Ios3dCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    elevation: Dp = 4.dp,
    containerColor: Color = Color.Unspecified,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    glowColor: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = remember(cornerRadius) { ContinuousRoundedRectangle(cornerRadius) }
    val resolvedFill = if (containerColor == Color.Unspecified) {
        MaterialTheme.colorScheme.surfaceContainerLowest
    } else {
        containerColor
    }

    if (onClick != null) {
        val interaction = remember { MutableInteractionSource() }
        Surface(
            onClick = onClick,
            modifier = modifier
                .hyperSpringPress(interaction, pressedScale = 0.98f, shape = shape)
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

/** Apple Style 胶囊状态徽标（rounded-full + 极简纯色底）。 */
@Composable
fun IosGlassPillBadge(
    text: String,
    modifier: Modifier = Modifier,
    systemName: String? = null,
    containerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.primary,
) {
    val shape = Capsule()
    Row(
        modifier = modifier
            .clip(shape)
            .background(containerColor)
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
                weight = FontWeight.Medium,
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = contentColor,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * Apple Style 课表卡片极简边框修饰符（纯平发丝描边，严禁渐变与浮夸高光）。
 */
fun Modifier.ios3dCourseBlockGloss(
    shape: Shape,
    topGloss: Color,
    rimBrush: Brush,
    isLive: Boolean,
    accentColor: Color = MiuixColors.Blue,
): Modifier {
    @Suppress("UNUSED_VARIABLE")
    val ignoredTopGloss = topGloss
    @Suppress("UNUSED_VARIABLE")
    val ignoredRimBrush = rimBrush
    return this.border(
        width = if (isLive) 1.5.dp else 0.5.dp,
        color = if (isLive) accentColor else Color.Black.copy(alpha = 0.06f),
        shape = shape,
    )
}

/**
 * 严格遵循 Apple Style 配色表（黑白灰 + Apple 蓝 #0071E3 + 语义绿 #34C759 / 语义红 #FF3B30）。
 * 保留字段名以向后兼容调用方，实际全部映射为纯色克制色板，杜绝渐变与多色杂乱。
 */
object Ios3dGradients {
    val Blue = MiuixColors.Blue to MiuixColors.Blue
    val Indigo = MiuixColors.Blue to MiuixColors.Blue
    val Cyan = MiuixColors.Blue to MiuixColors.Blue
    val Teal = MiuixColors.Blue to MiuixColors.Blue
    val Green = MiuixColors.Green to MiuixColors.Green
    val Orange = MiuixColors.Blue to MiuixColors.Blue
    val Amber = MiuixColors.Blue to MiuixColors.Blue
    val Pink = MiuixColors.Blue to MiuixColors.Blue
    val Red = MiuixColors.ErrorLight to MiuixColors.ErrorLight
    val Purple = MiuixColors.Blue to MiuixColors.Blue
    val Slate = MiuixColors.TextMutedLight to MiuixColors.TextMutedLight
}
