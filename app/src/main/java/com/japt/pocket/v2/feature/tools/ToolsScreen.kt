package com.japt.pocket.v2.feature.tools

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import com.japt.pocket.v2.core.designsystem.AppRadii
import android.widget.Toast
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
import androidx.compose.ui.platform.LocalContext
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
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.HyperPageHeader
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.hyperSpringPress
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.campuscode.CampusCodeRepository
import com.japt.pocket.v2.data.countdown.CountdownRepository
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.chat.ChatGateway
import com.japt.pocket.v2.core.navigation.AppDestination
import com.japt.pocket.v2.core.navigation.LocalBottomBarOverlayPadding
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ToolsUiState(
    val casConnected: Boolean = false,
    val zfConnected: Boolean = false,
    val upcomingCountdownCount: Int = 0,
    val chatEnabled: Boolean = false,
    val parcelModuleEnabled: Boolean = true,
    val campusCardModuleEnabled: Boolean = true,
)

@HiltViewModel
class ToolsViewModel @Inject constructor(
    private val authSession: AuthSessionController,
    countdownRepo: CountdownRepository,
    private val uiPrefsStore: UiPrefsStore,
    private val chatGateway: ChatGateway,
    private val campusCodeRepository: CampusCodeRepository,
) : ViewModel() {
    init {
        // 审批、撤销或拉黑都可能在别处发生；每次重建工具页时向服务端同步入口状态。
        // 权限本身仍由每个聊天请求在服务端复核，这里只负责不让入口与真实授权长期不一致。
        viewModelScope.launch {
            val account = authSession.accountInfo.value
            val studentId = account.casAccountHint?.takeIf { it.isNotBlank() }
                ?: account.zfAccountHint?.takeIf { it.isNotBlank() }
                ?: return@launch
            chatGateway.accessStatus(studentId)
        }
        viewModelScope.launch {
            campusCodeRepository.prewarmSessionIfConnected()
        }
    }

    val state: StateFlow<ToolsUiState> = combine(
        authSession.connectedKinds,
        countdownRepo.observeAll(),
        uiPrefsStore.flow,
        minuteTicker(),
    ) { kinds, countdowns, prefs, _ ->
        ToolsUiState(
            casConnected = AuthKind.CAS in kinds,
            zfConnected = AuthKind.ZF in kinds,
            upcomingCountdownCount = countdowns.count { !it.isPast },
            chatEnabled = prefs.chatEnabled,
            parcelModuleEnabled = prefs.parcelModuleEnabled,
            campusCardModuleEnabled = prefs.campusCardModuleEnabled,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ToolsUiState(),
    )
}

/** 让“即将到来”的倒计时数量在跨午夜后自动重算，而不是等下一次缓存写入。 */
private fun minuteTicker() = flow {
    while (true) {
        emit(Unit)
        delay(60_000)
    }
}

private data class ToolEntry(
    val title: String,
    val icon: MorphGlyph,
    val destination: AppDestination? = null,
    val badge: String? = null,
    val enabled: Boolean = true,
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
    val context = LocalContext.current
    val columns = toolGridColumns(LocalDensity.current.fontScale)

    LaunchedEffect(scrollToTopTick) {
        if (scrollToTopTick > 0) listState.animateScrollToItem(0)
    }

    val sections = remember(
        state.upcomingCountdownCount,
        state.chatEnabled,
        state.parcelModuleEnabled,
        state.campusCardModuleEnabled,
    ) {
        buildList {
            addAll(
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
                title = "校园卡与支付",
                entries = buildList {
                    if (state.campusCardModuleEnabled) {
                        add(ToolEntry("吉职码", AppIcons.QrCode, AppDestination.CampusCode))
                        add(ToolEntry("校园卡", AppIcons.AccountBalanceWallet, AppDestination.CampusCard))
                        add(ToolEntry("宿舍电费", AppIcons.Bolt, AppDestination.Electricity))
                    }
                    add(ToolEntry("闪开充电", AppIcons.Plug, AppDestination.Charging))
                },
            ),
            ToolSection(
                title = "宿舍与校园生活",
                entries = buildList {
                    if (state.parcelModuleEnabled) {
                        add(ToolEntry("取快递", AppIcons.Parcel, AppDestination.Parcel))
                    }
                    add(ToolEntry("趣智热水", AppIcons.Shower, AppDestination.QzxyWater))
                    add(ToolEntry("胖乖生活", AppIcons.LocalLaundry, AppDestination.QiekjLife))
                    add(ToolEntry("后勤报修", AppIcons.Build, AppDestination.Logistics(0)))
                    add(ToolEntry("失物二手", AppIcons.Storefront, AppDestination.Logistics(2)))
                    add(ToolEntry("图书馆", AppIcons.MenuBook, AppDestination.Library))
                    add(ToolEntry("校园指南", AppIcons.Explore, AppDestination.CampusGuide))
                },
            ),
            ToolSection(
                title = "交通",
                entries = listOf(
                    ToolEntry("火车票查询", AppIcons.TrainFront, AppDestination.TrainTickets),
                    ToolEntry("公交查询", AppIcons.BusFront, AppDestination.BusQuery),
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
                ),
            )
            if (state.chatEnabled) {
                add(
                    ToolSection(
                        title = "交流",
                        entries = listOf(
                            ToolEntry("聊天", AppIcons.Forum, AppDestination.Chat),
                        ),
                    ),
                )
            }
        }
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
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
                bottom = AppSpacing.PageBottom + LocalBottomBarOverlayPadding.current,
            ),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionGap),
        ) {
            item(key = "hyper_header") {
                HyperPageHeader(title = "工具")
            }
            sections.forEach { section ->
                item(key = "sec_${section.title}") {
                    Column(
                        modifier = Modifier.animateItem(),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap),
                    ) {
                        Text(
                            text = section.title,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Surface(
                            shadowElevation = AppElevation.Card,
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
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        rowEntries.forEach { entry ->
                                            ToolGridItem(
                                                entry = entry,
                                                onClick = {
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    val destination = entry.destination
                                                    if (entry.enabled && destination != null) {
                                                        onOpenDestination(destination)
                                                    } else {
                                                        Toast.makeText(
                                                            context,
                                                            "公交查询正在准备中，敬请期待",
                                                            Toast.LENGTH_SHORT,
                                                        ).show()
                                                    }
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
            .clip(RoundedCornerShape(AppRadii.Badge))
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(AppRadii.Nested))
                    .background(
                        if (entry.enabled) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                MorphIcon(
                    icon = entry.icon,
                    // 入口标题与角标由同一个可点击项朗读，图标不再重复提供名称。
                    contentDescription = null,
                    tint = if (entry.enabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f)
                    },
                    size = 22.dp,
                    active = false,
                    interactionSource = interaction,
                )
            }
            if (!entry.badge.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(AppRadii.Pill),
                    color = if (entry.enabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    contentColor = if (entry.enabled) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.offset(x = 5.dp, y = (-5).dp),
                ) {
                    Text(
                        text = entry.badge,
                        fontSize = if (entry.enabled) 10.sp else 9.sp,
                        lineHeight = if (entry.enabled) 12.sp else 11.sp,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        modifier = Modifier.padding(
                            horizontal = if (entry.enabled) 5.dp else 4.dp,
                            vertical = 1.dp,
                        ),
                    )
                }
            }
        }
        Text(
            text = entry.title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = if (entry.enabled) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
            },
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
