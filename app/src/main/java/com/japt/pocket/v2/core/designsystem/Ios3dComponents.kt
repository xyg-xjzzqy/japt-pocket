package com.japt.pocket.v2.core.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import com.kyant.capsule.ContinuousRoundedRectangle
import com.kyant.shapes.Capsule
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.core.defaultGlassColors
import io.github.neoruaa.glasmio.glass.GlassEmphasis
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.glass.LocalGlassBackdrop
import io.github.neoruaa.glasmio.glass.NavigationGlassMaterial
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.emptyBackdrop
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import kotlinx.coroutines.delay

/** 无障碍/实底模式：与 Glasmio `GlassAppearance.reduceTransparency` 同步。 */
val LocalReduceTransparency = staticCompositionLocalOf { false }

/**
 * 独立于根部 NavHost 采样层的页面级背板（仅记录纯色底板，避免与底部 GlasmioNavigationBar 形成循环采样），
 * 供首页、课表页及二级页上的 Apple 液态玻璃按钮安全采样。
 */
val LocalPageGlassBackdrop = compositionLocalOf<Backdrop?> { null }

private val PillCapsuleShape = Capsule()
private val EmptyGlassBackdrop: Backdrop = emptyBackdrop()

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

    // 严格遵守 Apple 极简配色：所有功能入口统一 Apple 蓝 #0071E3，仅灰态用于未登录/禁用状态。
    val resolvedTint = when {
        iconTint != Color.Unspecified && iconTint != Color.White -> iconTint
        startColor == Ios3dGradients.Slate.first -> scheme.onSurfaceVariant
        else -> scheme.primary
    }
    val tileBg = if (dark) Color(0xFF2C2C2E) else Color(0xFFF5F5F7)
    val tileBorder = if (dark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)

    // Contextual Depth：仅当显式传入交互源时才启用按压微放大，静态图标块零协程零 Animatable 分配。
    val iconModifier = if (interactionSource != null) {
        val reduceMotion = rememberReduceMotion()
        val pressed = interactionSource.collectIsPressedAsState().value
        val iconScale by animateFloatAsState(
            targetValue = if (pressed && !reduceMotion) 1.05f else 1f,
            animationSpec = AppMotion.appleSpec(durationMillis = 320),
            label = "apple_icon_depth_scale",
        )
        Modifier.graphicsLayer {
            scaleX = iconScale
            scaleY = iconScale
        }
    } else {
        Modifier
    }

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
            modifier = iconModifier,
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
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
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
    val shape = PillCapsuleShape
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

// ── Apple 液态玻璃胶囊 / 圆形按钮（基于官方 Glasmio GlassSurface / GlasmioIconButton，零外圈透明框） ──

/**
 * Apple 风格液态玻璃胶囊按钮：
 * 直接由 Glasmio 官方 [GlassSurface] 渲染真实光学折射与边缘高光，完全规避 Material 3
 * `Surface(onClick)` 48dp 外扩导致的小胶囊“透明外圈”问题。
 */
@Composable
fun AppleGlassPillButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 36.dp,
    horizontalPadding: Dp = 12.dp,
    backdrop: Backdrop? = null,
    darkOverlay: Boolean = false,
    contentColor: Color? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val explicitBackdrop = backdrop ?: LocalPageGlassBackdrop.current
    val resolvedBackdrop = explicitBackdrop ?: EmptyGlassBackdrop
    val canSample = explicitBackdrop != null && explicitBackdrop != EmptyGlassBackdrop && !LocalReduceTransparency.current
    val baseGlassColors = LocalGlassColors.current
    val accent = MaterialTheme.colorScheme.primary
    val effectiveColors = remember(baseGlassColors, darkOverlay, contentColor, accent) {
        when {
            darkOverlay -> defaultGlassColors(isDark = true, accent = accent).copy(
                content = contentColor ?: Color.White,
            )
            contentColor != null -> baseGlassColors.copy(content = contentColor)
            else -> baseGlassColors
        }
    }
    CompositionLocalProvider(LocalGlassColors provides effectiveColors) {
        GlassSurface(
            modifier = modifier.height(height),
            backdrop = resolvedBackdrop,
            navigationSurfaceColor = if (darkOverlay) Color.Black.copy(alpha = 0.26f) else null,
            shape = PillCapsuleShape,
            emphasis = GlassEmphasis.Regular,
            sampleBackdrop = canSample,
            onClick = onClick,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = horizontalPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                content = content,
            )
        }
    }
}

/**
 * Apple 风格液态玻璃圆形图标按钮（38dp / 40dp，用于首页、课表、我的、二级页顶栏）。
 */
@Composable
fun AppleGlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    enabled: Boolean = true,
    backdrop: Backdrop? = null,
    darkOverlay: Boolean = false,
    contentColor: Color? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val explicitBackdrop = backdrop ?: LocalPageGlassBackdrop.current
    val resolvedBackdrop = explicitBackdrop ?: EmptyGlassBackdrop
    val canSample = explicitBackdrop != null && explicitBackdrop != EmptyGlassBackdrop && !LocalReduceTransparency.current
    val baseGlassColors = LocalGlassColors.current
    val accent = MaterialTheme.colorScheme.primary
    val effectiveColors = remember(baseGlassColors, darkOverlay, contentColor, accent) {
        when {
            darkOverlay -> defaultGlassColors(isDark = true, accent = accent).copy(
                content = contentColor ?: Color.White,
            )
            contentColor != null -> baseGlassColors.copy(content = contentColor)
            else -> baseGlassColors
        }
    }
    CompositionLocalProvider(LocalGlassColors provides effectiveColors) {
        GlasmioIconButton(
            onClick = onClick,
            modifier = modifier,
            backdrop = resolvedBackdrop,
            navigationSurfaceColor = if (darkOverlay) Color.Black.copy(alpha = 0.26f) else null,
            enabled = enabled,
            sampleBackdrop = canSample,
            size = size,
            content = content,
        )
    }
}

/** 二级页顶栏统一的 Apple 液态玻璃返回圆钮。 */
@Composable
fun AppleGlassBackButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String = "返回",
) {
    Box(
        modifier = modifier.padding(start = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        AppleGlassIconButton(
            onClick = onClick,
            size = 38.dp,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            SfIcon(
                systemName = "chevron.left",
                contentDescription = contentDescription,
                size = 16.dp,
                tint = MaterialTheme.colorScheme.onSurface,
                weight = FontWeight.SemiBold,
            )
        }
    }
}

// ── Apple 屏幕正中央液态玻璃小卡片 HUD（全局替代底部 Material Snackbar） ────────────────────

internal enum class AppleHudTone { SUCCESS, ERROR, INFO }

internal fun classifyAppleHudTone(message: String): AppleHudTone {
    val normalized = message.trim()
    val errorHints = listOf(
        "失败", "错误", "异常", "无法", "无效", "过期", "不允许", "超时",
        "未登录", "未绑定", "未找到", "未能", "未开启", "不可用", "不足", "取消失败", "出错",
    )
    if (errorHints.any { normalized.contains(it) }) return AppleHudTone.ERROR
    if (normalized.startsWith("正在") || normalized.startsWith("请")) return AppleHudTone.INFO
    val successHints = listOf(
        "已", "成功", "完成", "保存", "复制", "解绑", "清除", "开启", "关闭",
        "重置", "恢复", "删除", "移除", "刷新", "同步", "退出", "切换", "提交",
    )
    if (successHints.any { normalized.contains(it) }) return AppleHudTone.SUCCESS
    return AppleHudTone.INFO
}

/**
 * 底部表单统一安全内边距：合并导航栏与软键盘（`navigationBars union ime`），
 * 彻底消除 `.imePadding().navigationBarsPadding()` 在弹键盘时双重叠加底部留白的问题。
 */
@Composable
fun Modifier.sheetImeAndNavBarsPadding(): Modifier =
    this.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))

/**
 * 拦截底部弹层（ModalBottomSheet）内滚动列表滑到底部后残留的上滑越界增量（available.y < 0），
 * 阻止该增量透传给 ModalBottomSheet 的拖拽拉伸状态机引发“上下抽搐”，
 * 同时完整保留滚回顶部时的下拉关闭手势（available.y > 0）。
 */
@Composable
fun Modifier.consumeUpwardOverscroll(): Modifier {
    val connection = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset = if (available.y < 0f) Offset(0f, available.y) else Offset.Zero

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
                if (available.y < 0f) Velocity(0f, available.y) else Velocity.Zero
        }
    }
    return this.nestedScroll(connection)
}

/**
 * 全局居中提示总线：供非 Scaffold 作用域（如返回键退出、启动更新弹窗、工具函数复制提示等）直接触发
 * 屏幕正中央 Apple HUD，彻底取代系统底部 Toast。
 */
object AppCenterHudBus {
    private val _messages = MutableSharedFlow<String>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    internal val messages = _messages.asSharedFlow()

    fun show(message: String) {
        val clean = message.trim()
        if (clean.isNotEmpty()) {
            _messages.tryEmit(clean)
        }
    }
}

/** 挂载于根宿主（AppNavHost）的全局居中 HUD 接收器。 */
@Composable
fun GlobalCenterHudHost() {
    val hostState = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        AppCenterHudBus.messages.collect { msg ->
            hostState.currentSnackbarData?.dismiss()
            hostState.showSnackbar(msg, duration = SnackbarDuration.Short)
        }
    }
    AppleCenterHudHost(hostState)
}

/**
 * 纯几何居中坐标计算：忽略 Scaffold.snackbarHost 等位于屏幕底部的父锚点，
 * 始终在当前窗口可见区域（软键盘弹出时自动扣除键盘高度）的几何正中央显示 HUD。
 */
internal fun computeScreenCenterPopupOffset(
    windowWidth: Int,
    windowHeight: Int,
    popupWidth: Int,
    popupHeight: Int,
    imeBottomPx: Int = 0,
): IntOffset {
    val visibleHeight = (windowHeight - imeBottomPx.coerceAtLeast(0)).coerceAtLeast(popupHeight)
    val x = ((windowWidth - popupWidth) / 2).coerceAtLeast(0)
    val y = ((visibleHeight - popupHeight) / 2).coerceAtLeast(0)
    return IntOffset(x, y)
}

private class ScreenCenterPopupPositionProvider(
    private val imeBottomPx: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = computeScreenCenterPopupOffset(
        windowWidth = windowSize.width,
        windowHeight = windowSize.height,
        popupWidth = popupContentSize.width,
        popupHeight = popupContentSize.height,
        imeBottomPx = imeBottomPx,
    )
}

/**
 * 屏幕正中央 Apple 液态玻璃提示 HUD：
 * 传入原 [SnackbarHostState] 即可零侵入替换全应用所有底部 Snackbar。
 * 通过自定义 [ScreenCenterPopupPositionProvider] 直接按窗口可见区域正中央定位
 * （彻底修复此前受 Scaffold.snackbarHost 底部锚点拖累而落到屏幕底端的问题），不拦截外部点击。
 */
@Composable
fun AppleCenterHudHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    @Suppress("UNUSED_VARIABLE")
    val ignoredModifier = modifier
    val data = hostState.currentSnackbarData ?: return

    // 无操作按钮的提示自动丝滑收起（短提示 1.8 秒，长提示 2.6 秒），贴合 iOS 居中 HUD 节奏。
    LaunchedEffect(data) {
        if (data.visuals.actionLabel == null) {
            val holdMs = when (data.visuals.duration) {
                SnackbarDuration.Short -> 1800L
                SnackbarDuration.Long -> 2600L
                SnackbarDuration.Indefinite -> return@LaunchedEffect
            }
            delay(holdMs)
            data.dismiss()
        }
    }

    val message = data.visuals.message
    val actionLabel = data.visuals.actionLabel
    val tone = remember(message) { classifyAppleHudTone(message) }
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val reduceMotion = rememberReduceMotion()
    val density = LocalDensity.current
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val positionProvider = remember(imeBottomPx) { ScreenCenterPopupPositionProvider(imeBottomPx) }

    val iconName = when (tone) {
        AppleHudTone.SUCCESS -> "checkmark.circle.fill"
        AppleHudTone.ERROR -> "exclamationmark.triangle.fill"
        AppleHudTone.INFO -> "info.circle.fill"
    }
    val iconTint = when (tone) {
        AppleHudTone.SUCCESS -> scheme.tertiary
        AppleHudTone.ERROR -> scheme.error
        AppleHudTone.INFO -> scheme.primary
    }

    val appeared = remember(data) { androidx.compose.runtime.mutableStateOf(reduceMotion) }
    LaunchedEffect(data) { appeared.value = true }
    val scale by animateFloatAsState(
        targetValue = if (appeared.value) 1f else 0.90f,
        animationSpec = AppMotion.appleSpec(durationMillis = 280),
        label = "apple_hud_scale",
    )
    val alpha by animateFloatAsState(
        targetValue = if (appeared.value) 1f else 0f,
        animationSpec = AppMotion.appleSpec(durationMillis = 240),
        label = "apple_hud_alpha",
    )

    val hudShape = remember { ContinuousRoundedRectangle(24.dp) }
    val hudFill = if (dark) Color(0xEB222226) else Color(0xF0FFFFFF)
    val hudBorder = if (dark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.06f)

    Popup(
        popupPositionProvider = positionProvider,
        properties = PopupProperties(
            focusable = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            clippingEnabled = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .padding(horizontal = 32.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    this.alpha = alpha
                }
                .shadow(
                    elevation = 10.dp,
                    shape = hudShape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = if (dark) 0.42f else 0.12f),
                    spotColor = Color.Black.copy(alpha = if (dark) 0.48f else 0.14f),
                )
                .clip(hudShape)
                .background(hudFill)
                .border(0.75.dp, hudBorder, hudShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { data.dismiss() },
                )
                .widthIn(min = 156.dp, max = 264.dp)
                .padding(horizontal = 24.dp, vertical = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SfIcon(
                    systemName = iconName,
                    contentDescription = null,
                    size = 32.dp,
                    tint = iconTint,
                    weight = FontWeight.Medium,
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!actionLabel.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Button(
                        onClick = { data.performAction() },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = scheme.primary,
                            contentColor = Color.White,
                        ),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = actionLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
