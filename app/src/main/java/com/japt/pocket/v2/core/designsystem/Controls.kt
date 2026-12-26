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
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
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
    shape: Shape = RoundedCornerShape(AppRadii.Control),
    containerColor: Color? = null,
    contentColor: Color? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val glass = isLiquidGlass && !LocalReduceTransparency.current
    val interactionSource = remember { MutableInteractionSource() }
    val baseContainer = if (enabled) {
        containerColor ?: scheme.surfaceContainerLow
    } else {
        scheme.surfaceContainer
    }
    val container = when {
        glass && enabled -> Color.Transparent
        enabled -> baseContainer.opaqueCardColor(scheme.surface)
        else -> scheme.surfaceContainer
    }
    val glassModifier = if (glass && enabled) {
        Modifier
            .ios3dSurfaceDepth(shape = shape, elevation = 6.dp)
            .liquidGlassSurface(
                shape = shape,
                containerColor = baseContainer,
                spec = LiquidGlassPresets.GlassControl,
            )
    } else if (enabled) {
        Modifier.ios3dSurfaceDepth(shape = shape, elevation = 5.dp)
    } else {
        Modifier
    }
    Surface(
        onClick = onClick,
        modifier = modifier
            .let { if (enabled) it.hyperSpringPress(interactionSource, shape = shape) else it }
            .then(glassModifier),
        enabled = enabled,
        shape = shape,
        color = container,
        contentColor = if (enabled) contentColor ?: scheme.primary else scheme.onSurface.copy(alpha = 0.38f),
        tonalElevation = 0.dp,
        shadowElevation = if (enabled && !glass) AppElevation.Control else 0.dp,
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
    val glass = isLiquidGlass && !LocalReduceTransparency.current
    val baseColor = containerColor ?: if (enabled) scheme.primaryContainer else scheme.surfaceContainer
    Surface(
        modifier = modifier.then(
            if (glass && enabled) {
                Modifier.liquidGlassSurface(
                    shape = shape,
                    containerColor = baseColor,
                    spec = LiquidGlassPresets.GlassControl,
                )
            } else {
                Modifier
            },
        ),
        shape = shape,
        color = if (glass && enabled) Color.Transparent else baseColor,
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
 * 全应用统一的输入控件：无描边、无底部指示线，使用柔和表面和浮起阴影。
 * 聚焦时以 primaryContainer 着色并提高投影，错误时切换 errorContainer；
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
    shape: Shape = ContinuousRoundedRectangle(14.dp),
    textStyle: TextStyle = LocalTextStyle.current,
) {
    val scheme = MaterialTheme.colorScheme
    val reduceMotion = rememberReduceMotion()
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val targetContainer = when {
        isError -> scheme.errorContainer
        !enabled -> scheme.surfaceContainer
        focused -> scheme.primaryContainer
        else -> scheme.surfaceContainerLow
    }
    val container by animateColorAsState(
        targetValue = targetContainer,
        animationSpec = if (reduceMotion) snap() else AppMotion.panelSpec(160),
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
    val glass = isLiquidGlass && !LocalReduceTransparency.current
    val elevation by animateDpAsState(
        targetValue = when {
            glass -> 0.dp
            !enabled -> 0.dp
            focused -> AppElevation.ControlFocused
            else -> AppElevation.Control
        },
        animationSpec = if (reduceMotion) snap() else AppMotion.panelSpec(160),
        label = "field_elevation",
    )
    val targetBorderColor = when {
        isError -> scheme.error
        focused -> scheme.primary
        else -> scheme.outlineVariant
    }
    val borderColor by animateColorAsState(
        targetValue = targetBorderColor,
        animationSpec = if (reduceMotion) snap() else AppMotion.panelSpec(160),
        label = "field_border",
    )
    val glassModifier = if (glass) {
        Modifier.liquidGlassInput(
            shape = shape,
            containerColor = container,
            focused = focused,
            isError = isError,
            accentBorderColor = borderColor,
            spec = LiquidGlassPresets.GlassInput,
        )
    } else {
        Modifier
    }
    Surface(
        modifier = modifier.then(glassModifier),
        shape = shape,
        color = if (glass) Color.Transparent else container,
        contentColor = content,
        tonalElevation = 0.dp,
        shadowElevation = elevation,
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
