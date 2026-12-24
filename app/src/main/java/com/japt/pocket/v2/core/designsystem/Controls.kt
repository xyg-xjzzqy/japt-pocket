package com.japt.pocket.v2.core.designsystem

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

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
    val container = if (enabled) {
        containerColor?.opaqueCardColor(scheme.surface) ?: scheme.surfaceContainerLow
    } else {
        scheme.surfaceContainer
    }
    Surface(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = shape,
        color = container,
        contentColor = if (enabled) contentColor ?: scheme.primary else scheme.onSurface.copy(alpha = 0.38f),
        tonalElevation = 0.dp,
        shadowElevation = if (enabled) AppElevation.Control else 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(contentPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            content = content,
        )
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
    shape: Shape = RoundedCornerShape(AppRadii.Control),
    textStyle: TextStyle = LocalTextStyle.current,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val container = when {
        isError -> scheme.errorContainer
        !enabled -> scheme.surfaceContainer
        focused -> scheme.primaryContainer
        else -> scheme.surfaceContainerLow
    }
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
    Surface(
        modifier = modifier,
        shape = shape,
        color = container,
        contentColor = content,
        tonalElevation = 0.dp,
        shadowElevation = when {
            !enabled -> 0.dp
            isError || focused -> AppElevation.ControlFocused
            else -> AppElevation.Control
        },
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
