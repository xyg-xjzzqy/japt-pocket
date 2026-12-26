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
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.HyperPageHeader
import com.japt.pocket.v2.core.designsystem.IconMicroBadge
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.hyperSpringPress
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.campuscode.CampusCodeRepository
import com.japt.pocket.v2.data.countdown.CountdownRepository
import com.japt.pocket.v2.data.electricity.ElectricityRepository
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardRepository
import com.japt.pocket.v2.data.widget.WidgetSnapshotStore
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
    val cardConnected: Boolean = false,
    val cardBalance: Double? = null,
    val electricityKwh: Double? = null,
    val electricityLow: Boolean = false,
    val waitingParcelCount: Int = 0,
)

@HiltViewModel
class ToolsViewModel @Inject constructor(
    private val authSession: AuthSessionController,
    countdownRepo: CountdownRepository,
    private val uiPrefsStore: UiPrefsStore,
    private val chatGateway: ChatGateway,
    private val campusCodeRepository: CampusCodeRepository,
    wanxiaoCardRepository: WanxiaoCardRepository,
    electricityRepository: ElectricityRepository,
    private val widgetSnapshotStore: WidgetSnapshotStore,
) : ViewModel() {
    init {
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

    private val coreLiveState = combine(
        wanxiaoCardRepository.sessionConnected,
        wanxiaoCardRepository.observeSnapshot(),
        electricityRepository.observeSnapshot(),
        minuteTicker(),
    ) { wxConnected, wxSnap, elecSnap, _ ->
        val parcelSnap = runCatching { widgetSnapshotStore.readParcels() }.getOrNull()
        ToolsLiveSignals(
            cardConnected = wxConnected,
            cardBalance = wxSnap?.value?.totalBalance,
            electricityKwh = elecSnap?.latest?.remainingKwh,
            electricityLow = elecSnap?.isLowBalance == true,
            waitingParcelCount = parcelSnap?.waitingCount ?: 0,
        )
    }

    val state: StateFlow<ToolsUiState> = combine(
        authSession.connectedKinds,
        countdownRepo.observeAll(),
        uiPrefsStore.flow,
        coreLiveState,
    ) { kinds, countdowns, prefs, live ->
        ToolsUiState(
            casConnected = AuthKind.CAS in kinds,
            zfConnected = AuthKind.ZF in kinds,
            upcomingCountdownCount = countdowns.count { !it.isPast },
            chatEnabled = prefs.chatEnabled,
            parcelModuleEnabled = prefs.parcelModuleEnabled,
            campusCardModuleEnabled = prefs.campusCardModuleEnabled,
            cardConnected = live.cardConnected,
            cardBalance = live.cardBalance,
            electricityKwh = live.electricityKwh,
            electricityLow = live.electricityLow,
            waitingParcelCount = live.waitingParcelCount,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ToolsUiState(),
    )
}

private data class ToolsLiveSignals(
    val cardConnected: Boolean = false,
    val cardBalance: Double? = null,
    val electricityKwh: Double? = null,
    val electricityLow: Boolean = false,
    val waitingParcelCount: Int = 0,
)

/** 让“即将到来”的倒计时数量与快递快照在跨分钟后自动重算，而不是等下一次缓存写入。 */
private fun minuteTicker() = flow {
    while (true) {
        emit(Unit)
        delay(60_000)
    }
}

private data class ToolFeatureCardItem(
    val title: String,
    val summary: String,
    val icon: MorphGlyph,
    val destination: AppDestination,
    val badgeText: String? = null,
    val showLiveDot: Boolean = false,
    val isAlert: Boolean = false,
)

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

    val featuredCards = remember(
        state.campusCardModuleEnabled,
        state.parcelModuleEnabled,
        state.cardConnected,
        state.cardBalance,
        state.electricityKwh,
        state.electricityLow,
        state.waitingParcelCount,
    ) {
        buildList {
            if (state.campusCardModuleEnabled) {
                add(
                    ToolFeatureCardItem(
                        title = "吉职码",
                        summary = if (state.cardConnected) "会话就绪 · 点此刷码" else "绑定完美校园即可刷码",
                        icon = AppIcons.QrCode,
                        destination = AppDestination.CampusCode,
                        showLiveDot = state.cardConnected,
                    ),
                )
                add(
                    ToolFeatureCardItem(
                        title = "校园卡",
                        summary = state.cardBalance?.let { "余额 ¥%.2f".format(it) }
                            ?: if (state.cardConnected) "查看余额与账单" else "点击绑定校园卡",
                        icon = AppIcons.AccountBalanceWallet,
                        destination = AppDestination.CampusCard,
                        showLiveDot = state.cardConnected,
                    ),
                )
                add(
                    ToolFeatureCardItem(
                        title = "宿舍电费",
                        summary = state.electricityKwh?.let { "剩余 %.1f 度".format(it) } ?: "配置寝室查电费",
                        icon = AppIcons.Bolt,
                        destination = AppDestination.Electricity,
                        showLiveDot = state.electricityLow,
                        isAlert = state.electricityLow,
                    ),
                )
            }
            if (state.parcelModuleEnabled) {
                add(
                    ToolFeatureCardItem(
                        title = "取快递",
                        summary = if (state.waitingParcelCount > 0) "${state.waitingParcelCount} 件待取包裹" else "四平台包裹与取件码",
                        icon = AppIcons.Parcel,
                        destination = AppDestination.Parcel,
                        badgeText = state.waitingParcelCount.takeIf { it > 0 }?.let { if (it > 9) "9+" else it.toString() },
                    ),
                )
            }
        }
    }

    val sections = remember(
        state.upcomingCountdownCount,
        state.chatEnabled,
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
                        title = "宿舍与校园生活",
                        entries = listOf(
                            ToolEntry("趣智热水", AppIcons.Shower, AppDestination.QzxyWater),
                            ToolEntry("胖乖生活", AppIcons.LocalLaundry, AppDestination.QiekjLife),
                            ToolEntry("闪开充电", AppIcons.Plug, AppDestination.Charging),
                            ToolEntry("后勤报修", AppIcons.Build, AppDestination.Logistics(0)),
                            ToolEntry("失物二手", AppIcons.Storefront, AppDestination.Logistics(2)),
                            ToolEntry("图书馆", AppIcons.MenuBook, AppDestination.Library),
                            ToolEntry("校园指南", AppIcons.Explore, AppDestination.CampusGuide),
                        ),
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

            if (featuredCards.isNotEmpty()) {
                item(key = "sec_featured") {
                    Column(
                        modifier = Modifier.animateItem(),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap),
                    ) {
                        Text(
                            text = "高频常用",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            featuredCards.chunked(2).forEach { rowItems ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    rowItems.forEach { card ->
                                        ToolFeaturedCard(
                                            item = card,
                                            onClick = {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                onOpenDestination(card.destination)
                                            },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    if (rowItems.size == 1) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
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
                        PrecisionSurface(
                            shape = MaterialTheme.shapes.large,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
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
                                                            "功能正在准备中，敬请期待",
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

@Composable
private fun ToolFeaturedCard(
    item: ToolFeatureCardItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val iconTint = if (item.isAlert) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val iconBg = if (item.isAlert) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.82f)
    }
    PrecisionSurface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        hairlineColor = if (item.isAlert) {
            MaterialTheme.colorScheme.error.copy(alpha = 0.30f)
        } else {
            MaterialTheme.colorScheme.outlineVariant
        },
        interactionSource = interaction,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconMicroBadge(
                    badgeText = item.badgeText,
                    badgeColor = MaterialTheme.colorScheme.primary,
                    showDot = item.showLiveDot,
                    dotColor = if (item.isAlert) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                    cutoutColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(AppRadii.Control))
                            .background(iconBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        MorphIcon(
                            icon = item.icon,
                            contentDescription = null,
                            tint = iconTint,
                            size = 20.dp,
                            active = true,
                            duotoneFillAlpha = 0.16f,
                            interactionSource = interaction,
                        )
                    }
                }
                MorphIcon(
                    icon = AppIcons.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                    size = 16.dp,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = item.summary,
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = if (item.isAlert) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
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
        IconMicroBadge(
            badgeText = entry.badge,
            badgeColor = if (entry.enabled) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surfaceContainerHighest
            },
            badgeContentColor = if (entry.enabled) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            cutoutColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(AppRadii.Nested))
                    .background(
                        if (entry.enabled) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.78f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                MorphIcon(
                    icon = entry.icon,
                    contentDescription = null,
                    tint = if (entry.enabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f)
                    },
                    size = 21.dp,
                    active = entry.enabled,
                    duotoneFillAlpha = 0.16f,
                    interactionSource = interaction,
                )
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
