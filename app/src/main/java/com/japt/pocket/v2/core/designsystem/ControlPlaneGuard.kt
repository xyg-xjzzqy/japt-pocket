package com.japt.pocket.v2.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Apple 极简风格模块熔断护栏页（纯 UI 原语，零上层领域/数据依赖）。
 *
 * 当模块在云端总控台处于 `fallback_only` 或 `disabled`，或客户端版本号低于最低支持版本时展示，
 * 给出明确状态标识、维护原因以及一键跳转官方小程序/官网兜底按钮。
 */
@Composable
fun ControlPlaneGuardScreen(
    moduleTitle: String,
    statusBadge: String,
    isDisabled: Boolean,
    notice: String,
    fallbackLabel: String?,
    onFallbackClick: (() -> Unit)?,
    onRetryClick: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val accent = if (isDisabled) scheme.error else scheme.primary
    val iconName = if (isDisabled) "nosign" else "arrow.up.right.square.fill"

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(appScaffoldContainerColor())
            .statusBarsPadding()
            .padding(horizontal = AppSpacing.ScreenHorizontal),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppleGlassBackButton(onClick = onBack)
            Text(
                text = moduleTitle,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            PrecisionSurface(
                shape = MaterialTheme.shapes.extraLarge,
                containerColor = scheme.surfaceContainerLowest,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 460.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Ios3dIconTile(
                        systemName = iconName,
                        startColor = Ios3dGradients.Blue.first,
                        endColor = Ios3dGradients.Blue.second,
                        size = 56.dp,
                        iconSize = 26.dp,
                        cornerRadius = 16.dp,
                        iconTint = accent,
                    )
                    Spacer(Modifier.height(16.dp))
                    StatusPill(
                        text = statusBadge,
                        containerColor = accent.copy(alpha = 0.12f),
                        contentColor = accent,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = if (isDisabled) "${moduleTitle}暂停服务" else "请使用官方入口",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(24.dp))

                    if (!fallbackLabel.isNullOrBlank() && onFallbackClick != null) {
                        Button(
                            onClick = onFallbackClick,
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = scheme.primary,
                                contentColor = Color.White,
                            ),
                            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 13.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = fallbackLabel,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        HyperSecondaryButton(
                            onClick = onRetryClick,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("重新检查")
                        }
                        HyperSecondaryButton(
                            onClick = onBack,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("返回")
                        }
                    }
                }
            }
        }
    }
}

/**
 * Apple 极简非阻塞状态横幅：用于模块 `degraded` 提示或首页 `globalNotice`。
 */
@Composable
fun ControlPlaneDegradedBanner(
    badgeLabel: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
) {
    if (message.isBlank()) return
    val scheme = MaterialTheme.colorScheme
    val warnTint = Color(0xFFB25E09)

    PrecisionSurface(
        onClick = onActionClick,
        shape = MaterialTheme.shapes.large,
        containerColor = scheme.surfaceContainerLowest,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Ios3dIconTile(
                systemName = "exclamationmark.triangle.fill",
                startColor = Ios3dGradients.Amber.first,
                endColor = Ios3dGradients.Amber.second,
                size = 32.dp,
                iconSize = 16.dp,
                cornerRadius = 10.dp,
                iconTint = warnTint,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = badgeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = warnTint,
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!actionLabel.isNullOrBlank() && onActionClick != null) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = scheme.primary,
                    maxLines = 1,
                )
            }
        }
    }
}
