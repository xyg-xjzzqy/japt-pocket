package com.japt.pocket.v2.core.designsystem

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.delay

/**
 * 全应用统一的次要按钮：没有描边。静止时用不透明柔和底色和 1dp 投影与画布分层，
 * 按下/禁用回落到平面表面；保留调用方传入的颜色意图和内容内边距。
 */
@Composable
fun HyperSecondaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(AppRadii.Pill),
    containerColor: Color? = null,
    contentColor: Color? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val baseContainer = if (enabled) {
        containerColor ?: scheme.surfaceContainerLow
    } else {
        scheme.surfaceContainer
    }
    val container = if (enabled) {
        baseContainer.opaqueCardColor(scheme.surface)
    } else {
        scheme.surfaceContainer
    }
    val surfaceMod = if (enabled) {
        Modifier.ios3dSurfaceDepth(shape = shape, elevation = 3.dp)
    } else {
        Modifier
    }
    // 先在外部 modifier 之后居中分配与 Material 3 Button 完全一致的 48dp 最小触控框，
    // 再在内层 Surface 禁用二次外扩：既彻底消除 48dp 外圈双层套框，又保证与相邻 Button 严丝合缝同高对齐。
    val minTouchPx = with(LocalDensity.current) { 48.dp.roundToPx() }
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Surface(
            onClick = onClick,
            modifier = modifier
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    val width = maxOf(placeable.width, minTouchPx).coerceAtMost(constraints.maxWidth)
                    val height = maxOf(placeable.height, minTouchPx).coerceAtMost(constraints.maxHeight)
                    layout(width, height) {
                        placeable.placeRelative(
                            x = (width - placeable.width) / 2,
                            y = (height - placeable.height) / 2,
                        )
                    }
                }
                .let { if (enabled) it.hyperSpringPress(interactionSource, pressedScale = 0.96f, shape = shape) else it }
                .then(surfaceMod),
            enabled = enabled,
            shape = shape,
            color = container,
            contentColor = if (enabled) contentColor ?: scheme.primary else scheme.onSurface.copy(alpha = 0.38f),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            interactionSource = interactionSource,
        ) {
            ProvideTextStyle(value = MaterialTheme.typography.labelLarge) {
                Row(
                    modifier = Modifier
                        .defaultMinSize(
                            minWidth = ButtonDefaults.MinWidth,
                            minHeight = ButtonDefaults.MinHeight,
                        )
                        .padding(contentPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    content = content,
                )
            }
        }
    }
}

/**
 * 与状态胶囊同高的行内操作：用于标题、信息卡或有条件显隐的同一行。
 * 不套用 Material Button 的 48dp 最小触摸高度，避免可用、刷新中或状态变化时撑高整行。
 */
@Composable
fun HyperInlineAction(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(AppRadii.Pill),
    containerColor: Color? = null,
    contentColor: Color? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
    textStyle: TextStyle = MaterialTheme.typography.labelSmall,
    content: @Composable RowScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val baseColor = containerColor ?: if (enabled) scheme.primaryContainer else scheme.surfaceContainer
    Surface(
        modifier = modifier,
        shape = shape,
        color = baseColor,
        contentColor = if (enabled) {
            contentColor ?: scheme.onPrimaryContainer
        } else {
            scheme.onSurface.copy(alpha = 0.38f)
        },
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        ProvideTextStyle(value = textStyle) {
            Row(
                modifier = Modifier
                    .clickable(
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onClick,
                    )
                    .padding(contentPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                content = content,
            )
        }
    }
}

/**
 * Apple 极简圆润输入容器（供全站自定义紧凑输入与选择器复用）：
 * 未聚焦时柔灰无描边，聚焦时平滑切纯白底 + 1.5dp 苹果蓝边框，错误时切错误红边框；
 * 零外溢阴影，杜绝在圆角卡片或 animateContentSize 容器内出现阴影裁切。
 */
@Composable
fun HyperInputSurface(
    focused: Boolean,
    isError: Boolean = false,
    enabled: Boolean = true,
    shape: Shape = ContinuousRoundedRectangle(AppRadii.Control),
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val reduceMotion = rememberReduceMotion()
    val container by animateColorAsState(
        targetValue = when {
            isError -> scheme.errorContainer
            !enabled -> scheme.surfaceContainer
            focused -> scheme.surfaceContainerLowest
            else -> scheme.surfaceContainer
        },
        animationSpec = if (reduceMotion) snap() else AppMotion.appleSpec(220),
        label = "input_surface_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            isError -> scheme.error
            focused -> scheme.primary
            else -> Color.Transparent
        },
        animationSpec = if (reduceMotion) snap() else AppMotion.appleSpec(220),
        label = "input_surface_border",
    )
    val borderWidth by animateDpAsState(
        targetValue = if (focused || isError) 1.5.dp else 0.dp,
        animationSpec = if (reduceMotion) snap() else AppMotion.appleSpec(220),
        label = "input_surface_border_width",
    )
    val contentColor = when {
        isError -> scheme.onErrorContainer
        enabled -> scheme.onSurface
        else -> scheme.onSurface.copy(alpha = 0.38f)
    }
    Surface(
        modifier = modifier,
        shape = shape,
        color = container,
        contentColor = contentColor,
        border = if (borderWidth > 0.dp) androidx.compose.foundation.BorderStroke(borderWidth, borderColor) else null,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        content = content,
    )
}

/**
 * 全应用统一的输入控件：未聚焦柔灰无描边，聚焦切换纯白底 + 1.5dp 苹果蓝边框。
 * 浮动标签、占位符、辅助文案和键盘语义仍由 Material 3 完整提供。
 */
@Composable
fun HyperTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    shape: Shape = ContinuousRoundedRectangle(12.dp),
    textStyle: TextStyle = LocalTextStyle.current,
) {
    val scheme = MaterialTheme.colorScheme
    val reduceMotion = rememberReduceMotion()
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val targetContainer = when {
        isError -> scheme.errorContainer
        !enabled -> scheme.surfaceContainer
        focused -> scheme.surfaceContainerLowest
        else -> scheme.surfaceContainer
    }
    val container by animateColorAsState(
        targetValue = targetContainer,
        animationSpec = if (reduceMotion) snap() else AppMotion.appleSpec(220),
        label = "field_container",
    )
    val content = when {
        isError -> scheme.onErrorContainer
        enabled -> scheme.onSurface
        else -> scheme.onSurface.copy(alpha = 0.38f)
    }
    val transparent = Color.Transparent
    val colors = TextFieldDefaults.colors(
        focusedContainerColor = transparent,
        unfocusedContainerColor = transparent,
        disabledContainerColor = transparent,
        errorContainerColor = transparent,
        focusedIndicatorColor = transparent,
        unfocusedIndicatorColor = transparent,
        disabledIndicatorColor = transparent,
        errorIndicatorColor = transparent,
        focusedTextColor = scheme.onSurface,
        unfocusedTextColor = scheme.onSurface,
        disabledTextColor = scheme.onSurface.copy(alpha = 0.38f),
        errorTextColor = scheme.onErrorContainer,
        cursorColor = scheme.primary,
        errorCursorColor = scheme.error,
    )
    val targetBorderColor = when {
        isError -> scheme.error
        focused -> scheme.primary
        else -> Color.Transparent
    }
    val borderColor by animateColorAsState(
        targetValue = targetBorderColor,
        animationSpec = if (reduceMotion) snap() else AppMotion.appleSpec(220),
        label = "field_border",
    )
    val borderWidth by animateDpAsState(
        targetValue = if (focused || isError) 1.5.dp else 0.dp,
        animationSpec = if (reduceMotion) snap() else AppMotion.appleSpec(220),
        label = "field_border_width",
    )
    // Apple 极简聚焦态：未聚焦柔灰无边框，聚焦时平滑切纯白底 + 1.5dp 苹果蓝边框，无易被裁切的外溢阴影。
    Surface(
        modifier = modifier,
        shape = shape,
        color = container,
        contentColor = content,
        border = if (borderWidth > 0.dp) androidx.compose.foundation.BorderStroke(borderWidth, borderColor) else null,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        TextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            readOnly = readOnly,
            textStyle = textStyle.tabular(),
            label = label,
            placeholder = placeholder,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
            supportingText = supportingText,
            isError = isError,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            singleLine = singleLine,
            maxLines = maxLines,
            minLines = minLines,
            interactionSource = interaction,
            shape = shape,
            colors = colors,
        )
    }
}

/** 统一剪贴板写入入口，消除各业务页重复获取 ClipboardManager 的样板代码。 */
fun Context.copyPlainText(label: String, text: String): Boolean {
    val cm = getSystemService(ClipboardManager::class.java) ?: return false
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    return true
}

/** 统一短信/倒计时秒数驱动，供各登录/验证表单复用。 */
@Composable
fun rememberDeadlineCountdownSeconds(
    deadlineMillis: Long,
    remainingSeconds: (deadline: Long, now: Long) -> Int,
): Int {
    var seconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(deadlineMillis) {
        while (true) {
            val remain = remainingSeconds(deadlineMillis, System.currentTimeMillis())
            seconds = remain
            if (remain <= 0) break
            delay(250L)
        }
    }
    return seconds
}
