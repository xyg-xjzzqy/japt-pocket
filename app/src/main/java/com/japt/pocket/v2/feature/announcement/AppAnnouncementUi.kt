package com.japt.pocket.v2.feature.announcement

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.Ios3dGradients
import com.japt.pocket.v2.core.designsystem.Ios3dIconTile
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.ios3dSurfaceDepth
import com.japt.pocket.v2.data.announcement.AppAnnouncement
import com.japt.pocket.v2.data.announcement.AppAnnouncementRepository
import com.japt.pocket.v2.data.announcement.selectPendingAnnouncementPopup
import com.japt.pocket.v2.data.announcement.selectPinnedAnnouncementBanner
import com.kyant.capsule.ContinuousRoundedRectangle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AnnouncementViewModel @Inject constructor(
    private val repository: AppAnnouncementRepository,
) : ViewModel() {

    val pendingPopup: StateFlow<AppAnnouncement?> = combine(
        repository.announcements,
        repository.acknowledgedKeys,
        ::selectPendingAnnouncementPopup,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    val pinnedBanner: StateFlow<AppAnnouncement?> = repository.announcements
        .map(::selectPinnedAnnouncementBanner)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    fun refreshIfNeeded(force: Boolean = false) {
        viewModelScope.launch { repository.refresh(force = force) }
    }

    fun acknowledge(announcement: AppAnnouncement) {
        repository.markPopupAcknowledged(announcement)
    }
}

/**
 * 根宿主公告弹窗：仅在用户已同意免责声明且首帧渲染完成后延迟挂载，零冷启动阻塞。
 */
@Composable
fun StartupAnnouncementHost(
    viewModel: AnnouncementViewModel = hiltViewModel(),
) {
    val pending by viewModel.pendingPopup.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        viewModel.refreshIfNeeded()
    }
    pending?.let { item ->
        AppAnnouncementDialog(
            announcement = item,
            onDismiss = { viewModel.acknowledge(item) },
        )
    }
}

/**
 * 首页顶部置顶公告轻横幅：仅当服务器下发了置顶上线公告时展示，无公告时零占位。
 */
@Composable
fun HomeAnnouncementBannerSlot(
    modifier: Modifier = Modifier,
    viewModel: AnnouncementViewModel = hiltViewModel(),
) {
    val pinned by viewModel.pinnedBanner.collectAsStateWithLifecycle()
    var inspecting by remember { mutableStateOf<AppAnnouncement?>(null) }

    val activePinned = pinned ?: return
    val scheme = MaterialTheme.colorScheme
    PrecisionSurface(
        onClick = { inspecting = activePinned },
        shape = MaterialTheme.shapes.large,
        containerColor = scheme.surfaceContainerLowest,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Ios3dIconTile(
                systemName = if (activePinned.isImportant) "exclamationmark.triangle.fill" else "megaphone.fill",
                startColor = Ios3dGradients.Blue.first,
                endColor = Ios3dGradients.Blue.second,
                size = 34.dp,
                iconSize = 17.dp,
                cornerRadius = 10.dp,
                iconTint = if (activePinned.isImportant) scheme.error else scheme.primary,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = if (activePinned.isImportant) "重要公告" else "公告",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (activePinned.isImportant) scheme.error else scheme.primary,
                    )
                    Text(
                        text = activePinned.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = activePinned.content.replace('\n', ' '),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            MorphIcon(
                icon = AppIcons.ChevronRight,
                contentDescription = "查看公告全文",
                tint = scheme.onSurfaceVariant,
                size = 18.dp,
            )
        }
    }

    inspecting?.let { item ->
        AppAnnouncementDialog(
            announcement = item,
            onDismiss = {
                inspecting = null
                viewModel.acknowledge(item)
            },
        )
    }
}

/** Apple 风格居中公告详情弹窗（纯白卡片 + 微妙阴影 + 全圆角操作胶囊）。 */
@Composable
fun AppAnnouncementDialog(
    announcement: AppAnnouncement,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val shape = remember { ContinuousRoundedRectangle(24.dp) }
    val safeUrl = remember(announcement.actionUrl) {
        announcement.actionUrl.trim().takeIf {
            it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .ios3dSurfaceDepth(shape = shape, elevation = 5.dp),
            shape = shape,
            color = scheme.surfaceContainerLowest,
            contentColor = scheme.onSurface,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(AppSpacing.HeroPadding),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Ios3dIconTile(
                        systemName = if (announcement.isImportant) "exclamationmark.triangle.fill" else "megaphone.fill",
                        startColor = Ios3dGradients.Blue.first,
                        endColor = Ios3dGradients.Blue.second,
                        size = 42.dp,
                        iconSize = 20.dp,
                        cornerRadius = 12.dp,
                        iconTint = if (announcement.isImportant) scheme.error else scheme.primary,
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        StatusPill(
                            text = if (announcement.isImportant) "重要公告" else "应用公告",
                            containerColor = if (announcement.isImportant) scheme.errorContainer else scheme.primaryContainer,
                            contentColor = if (announcement.isImportant) scheme.error else scheme.primary,
                        )
                        Text(
                            text = announcement.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = announcement.content,
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurface.copy(alpha = 0.88f),
                    )
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (safeUrl != null) {
                        HyperSecondaryButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)))
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(vertical = 12.dp),
                        ) {
                            Text(
                                text = announcement.actionLabel.ifBlank { "查看详情" },
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                    Button(
                        onClick = onDismiss,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = scheme.primary,
                            contentColor = Color.White,
                        ),
                        contentPadding = PaddingValues(vertical = 12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "我知道了",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}
