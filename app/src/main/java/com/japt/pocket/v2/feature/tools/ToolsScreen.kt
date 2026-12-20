package com.japt.pocket.v2.feature.tools

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.HyperPageHeader
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.hyperSpringPress
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.countdown.CountdownRepository
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.feature.navigation.AppDestination
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class ToolsUiState(
    val casConnected: Boolean = false,
    val zfConnected: Boolean = false,
    val upcomingCountdownCount: Int = 0,
)

@HiltViewModel
class ToolsViewModel @Inject constructor(
    authSession: AuthSessionController,
    countdownRepo: CountdownRepository,
) : ViewModel() {
    val state: StateFlow<ToolsUiState> = combine(
        authSession.connectedKinds,
        countdownRepo.observeAll(),
    ) { kinds, countdowns ->
        ToolsUiState(
            casConnected = AuthKind.CAS in kinds,
            zfConnected = AuthKind.ZF in kinds,
            upcomingCountdownCount = countdowns.count { !it.isPast },
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ToolsUiState(),
    )
}

private data class ToolEntry(
    val title: String,
    val icon: MorphGlyph,
    val destination: AppDestination,
    val badge: String? = null,
)

private data class ToolSection(
    val title: String,
    val entries: List<ToolEntry>,
)

@Composable
fun ToolsScreen(
    onOpenDestination: (AppDestination) -> Unit,
    scrollToTopTick: Int = 0,
    viewModel: ToolsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val haptics = LocalHapticFeedback.current
    val columns = toolGridColumns(LocalDensity.current.fontScale)

    LaunchedEffect(scrollToTopTick) {
        if (scrollToTopTick > 0) listState.animateScrollToItem(0)
    }

    val sections = remember(state.upcomingCountdownCount) {
        listOf(
            ToolSection(
                title = "学业",
                entries = listOf(
                    ToolEntry("成绩查询", AppIcons.Grade, AppDestination.Grades),
                    ToolEntry("空教室", AppIcons.MeetingRoom, AppDestination.FreeRoom),
                    ToolEntry(
                        title = "倒计时",
                        icon = AppIcons.Timer,
                        destination = AppDestination.Countdown,
                        badge = state.upcomingCountdownCount.takeIf { it > 0 }?.let { if (it > 9) "9+" else it.toString() },
                    ),
                    ToolEntry("校历选课", AppIcons.CalendarMonthFilled, AppDestination.Academic),
                ),
            ),
            ToolSection(
                title = "生活",
                entries = listOf(
                    ToolEntry("宿舍电费", AppIcons.Bolt, AppDestination.Electricity),
                    ToolEntry("趣智热水", AppIcons.Shower, AppDestination.QzxyWater),
                    ToolEntry("胖乖生活", AppIcons.LocalLaundry, AppDestination.QiekjLife),
                    ToolEntry("校园卡", AppIcons.AccountBalanceWallet, AppDestination.CampusCard),
                    ToolEntry("后勤报修", AppIcons.Build, AppDestination.Logistics(0)),
                    ToolEntry("失物二手", AppIcons.Storefront, AppDestination.Logistics(2)),
                    ToolEntry("图书馆", AppIcons.MenuBook, AppDestination.Library),
                    ToolEntry("校园指南", AppIcons.Explore, AppDestination.CampusGuide),
                ),
            ),
            ToolSection(
                title = "校园服务",
                entries = listOf(
                    ToolEntry("办事大厅", AppIcons.HallService, AppDestination.ServiceHall),
                    ToolEntry("学生请假", AppIcons.EventNote, AppDestination.Leave(0)),
                    ToolEntry("消息待办", AppIcons.MarkEmailUnread, AppDestination.MessageCenter),
                    ToolEntry("志愿服务", AppIcons.VolunteerHeart, AppDestination.Volunteer),
                    ToolEntry("通知公告", AppIcons.Campaign, AppDestination.Notice()),
                ),
            ),
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(bottom = padding.calculateBottomPadding()),
            contentPadding = PaddingValues(
                start = AppSpacing.ScreenHorizontal,
                end = AppSpacing.ScreenHorizontal,
                top = AppSpacing.PageTop,
                bottom = AppSpacing.PageBottom,
            ),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionGap),
        ) {
            item(key = "hyper_header") {
                HyperPageHeader(title = "工具")
            }
            sections.forEach { section ->
                item(key = "sec_${section.title}") {
                    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                        Text(
                            text = section.title,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                section.entries.chunked(columns).forEach { rowEntries ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        rowEntries.forEach { entry ->
                                            ToolGridItem(
                                                entry = entry,
                                                onClick = {
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    onOpenDestination(entry.destination)
                                                },
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                        repeat(columns - rowEntries.size) {
                                            Spacer(modifier = Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 四列布局在系统大字体下会把“成绩查询”“校历选课”等四字入口省略成三字加“…”。
 * 按字体缩放主动减少列数，让标签完整显示；默认字号仍保持原来的四列视觉。
 */
internal fun toolGridColumns(fontScale: Float): Int = when {
    fontScale >= 2.0f -> 2
    fontScale >= 1.35f -> 3
    else -> 4
}

@Composable
private fun ToolGridItem(
    entry: ToolEntry,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = modifier
            .hyperSpringPress(interaction)
            .clip(RoundedCornerShape(10.dp))
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MorphIcon(
                    icon = entry.icon,
                    contentDescription = entry.title,
                    tint = MaterialTheme.colorScheme.primary,
                    size = 22.dp,
                    active = false,
                    interactionSource = interaction,
                )
            }
            if (!entry.badge.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.offset(x = 5.dp, y = (-5).dp),
                ) {
                    Text(
                        text = entry.badge,
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
        }
        Text(
            text = entry.title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
