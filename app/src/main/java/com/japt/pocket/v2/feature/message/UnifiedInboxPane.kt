package com.japt.pocket.v2.feature.message

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.navigation.AppDestination
import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.countdown.CampusCountdown
import com.japt.pocket.v2.data.countdown.CountdownRepository
import com.japt.pocket.v2.data.electricity.ElectricityRepository
import com.japt.pocket.v2.data.electricity.ElectricitySnapshot
import com.japt.pocket.v2.data.message.PortalMessageItem
import com.japt.pocket.v2.data.message.UnifiedTodoItem
import com.japt.pocket.v2.data.portal.PortalNotice
import com.japt.pocket.v2.data.portal.PortalRepository
import com.japt.pocket.v2.data.prefs.NotificationCategory
import com.japt.pocket.v2.data.prefs.NotificationPrefs
import com.japt.pocket.v2.data.prefs.NotificationPrefsStore
import com.japt.pocket.v2.data.prefs.NotificationQuietPolicy
import com.japt.pocket.v2.data.prefs.UiPrefs
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.data.widget.ParcelWidgetSnapshot
import com.japt.pocket.v2.data.widget.WidgetSnapshotStore
import com.japt.pocket.v2.domain.chat.ChatGateway
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class UnifiedFeedFilter(val labelZh: String) {
    ALL("全部"),
    NOTICE("教务通知"),
    APPROVAL("审批与待办"),
    EXAM("考试提醒"),
    PARCEL("快递"),
    CAMPUS("水电与报修"),
    CHAT("聊天"),
}

data class UnifiedFeedItem(
    val id: String,
    val filter: UnifiedFeedFilter,
    val categoryLabel: String,
    val icon: MorphGlyph,
    val title: String,
    val summary: String,
    val timeLabel: String = "",
    val urgent: Boolean = false,
    val pinned: Boolean = false,
    val destination: AppDestination? = null,
    val portalMessage: PortalMessageItem? = null,
    val todoItem: UnifiedTodoItem? = null,
)

data class UnifiedLocalSourcesState(
    val notices: List<PortalNotice> = emptyList(),
    val countdowns: List<CampusCountdown> = emptyList(),
    val electricity: ElectricitySnapshot? = null,
    val parcels: ParcelWidgetSnapshot = ParcelWidgetSnapshot(),
    val notificationPrefs: NotificationPrefs = NotificationPrefs(),
    val uiPrefs: UiPrefs = UiPrefs(),
    val chatSignedIn: Boolean = false,
)

@HiltViewModel
class UnifiedInboxViewModel @Inject constructor(
    portalRepository: PortalRepository,
    countdownRepository: CountdownRepository,
    electricityRepository: ElectricityRepository,
    private val widgetSnapshotStore: WidgetSnapshotStore,
    private val notificationPrefsStore: NotificationPrefsStore,
    uiPrefsStore: UiPrefsStore,
    private val chatGateway: ChatGateway,
) : ViewModel() {

    val localSources: StateFlow<UnifiedLocalSourcesState> = combine(
        portalRepository.observeOverview(),
        countdownRepository.observeAll(),
        electricityRepository.observeSnapshot(),
        notificationPrefsStore.flow,
        uiPrefsStore.flow,
    ) { overview, countdowns, electricity, notifPrefs, uiPrefs ->
        UnifiedLocalSourcesState(
            notices = overview?.value?.notices.orEmpty(),
            countdowns = countdowns,
            electricity = electricity,
            parcels = runCatching { widgetSnapshotStore.readParcels() }.getOrDefault(ParcelWidgetSnapshot()),
            notificationPrefs = notifPrefs,
            uiPrefs = uiPrefs,
            chatSignedIn = uiPrefs.chatEnabled && runCatching { chatGateway.currentSession() != null }.getOrDefault(false),
        )
    }.flowOn(Dispatchers.IO).stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = UnifiedLocalSourcesState(),
    )

    fun togglePin(itemId: String) {
        viewModelScope.launch {
            notificationPrefsStore.togglePinned(itemId)
        }
    }
}

/** 将多源通知、待办、考试、快递、水电低额、报修与聊天聚合成统一可直达列表，置顶项始终排在最前。 */
internal fun buildUnifiedFeed(
    local: UnifiedLocalSourcesState,
    centerState: MessageCenterUiState,
): List<UnifiedFeedItem> {
    val pinned = local.notificationPrefs.pinnedItemIds
    val prefs = local.notificationPrefs
    val out = ArrayList<UnifiedFeedItem>()

    // 1. 宿舍低电量预警（当余额 < 20 kWh 且开启水电模块/水电提醒）
    if (local.uiPrefs.campusCardModuleEnabled && prefs.isEnabled(NotificationCategory.CAMPUS_ALERT)) {
        val elec = local.electricity?.latest
        val threshold = local.notificationPrefs.lowElectricityThresholdKwh.toDouble()
        if (elec != null && elec.remainingKwh < threshold) {
            val roomName = elec.roomFullName.ifBlank { "已绑定宿舍" }
            val id = "elec_low_${elec.roomFullName.ifBlank { "dorm" }}"
            out += UnifiedFeedItem(
                id = id,
                filter = UnifiedFeedFilter.CAMPUS,
                categoryLabel = "低电量提醒",
                icon = AppIcons.Warning,
                title = "宿舍剩余电量 %.1f 度".format(elec.remainingKwh),
                summary = "$roomName · 建议及时充值，点击查看电费详情",
                timeLabel = elec.dateKey,
                urgent = elec.remainingKwh < 10.0,
                pinned = id in pinned,
                destination = AppDestination.Electricity,
            )
        }
    }

    // 2. 近期考试与重要倒计时（14 天内）
    if (prefs.isEnabled(NotificationCategory.EXAM)) {
        val today = CampusTime.today()
        local.countdowns
            .filter { !it.isPast && (it.daysRemaining(today) ?: Long.MAX_VALUE) <= 14L }
            .take(6)
            .forEach { cd ->
                val days = cd.daysRemaining(today) ?: 0L
                val id = "exam_${cd.id}"
                val dayText = when (days) {
                    0L -> "今天"
                    1L -> "明天"
                    else -> "${days} 天后"
                }
                val loc = cd.location.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                out += UnifiedFeedItem(
                    id = id,
                    filter = UnifiedFeedFilter.EXAM,
                    categoryLabel = cd.category.labelZh,
                    icon = AppIcons.Timer,
                    title = "${cd.title}（$dayText）",
                    summary = "${cd.date} ${cd.time}$loc".trim(),
                    timeLabel = dayText,
                    urgent = days <= 2L,
                    pinned = id in pinned || cd.pinned,
                    destination = AppDestination.Countdown,
                )
            }
    }

    // 3. 快递待取件
    if (local.uiPrefs.parcelModuleEnabled && prefs.isEnabled(NotificationCategory.PARCEL)) {
        val parcels = local.parcels
        if (parcels.waitingCount > 0 || parcels.items.isNotEmpty()) {
            val waiting = parcels.items.filter { !it.inTransit }.take(4)
            if (waiting.isNotEmpty()) {
                waiting.forEachIndexed { idx, p ->
                    val code = p.pickupCode?.takeIf { it.isNotBlank() } ?: "点击查看取件码"
                    val id = "parcel_${p.platformLabel}_${p.station}_$idx"
                    out += UnifiedFeedItem(
                        id = id,
                        filter = UnifiedFeedFilter.PARCEL,
                        categoryLabel = "快递待取",
                        icon = AppIcons.Parcel,
                        title = "${p.platformLabel} · 取件码 $code",
                        summary = p.station.ifBlank { "点击打开快递取件查看驿站位置" },
                        timeLabel = "待取件",
                        urgent = true,
                        pinned = id in pinned,
                        destination = AppDestination.Parcel,
                    )
                }
            } else if (parcels.transitCount > 0) {
                val id = "parcel_transit_summary"
                out += UnifiedFeedItem(
                    id = id,
                    filter = UnifiedFeedFilter.PARCEL,
                    categoryLabel = "快递在途",
                    icon = AppIcons.Parcel,
                    title = "${parcels.transitCount} 件快递正在派送或运输中",
                    summary = "点击查看各平台包裹物流进度",
                    timeLabel = "在途",
                    pinned = id in pinned,
                    destination = AppDestination.Parcel,
                )
            }
        }
    }

    // 4. 审批进度与统一待办
    if (prefs.isEnabled(NotificationCategory.APPROVAL)) {
        centerState.snapshot.todos.take(8).forEach { todo ->
            val id = "todo_${todo.id}"
            out += UnifiedFeedItem(
                id = id,
                filter = UnifiedFeedFilter.APPROVAL,
                categoryLabel = "待办",
                icon = AppIcons.EventNote,
                title = todo.title,
                summary = listOf(todo.sourceApp, todo.timeText).filter { it.isNotBlank() }.joinToString(" · ")
                    .ifBlank { "点击直达办理" },
                timeLabel = todo.timeText,
                urgent = !todo.isRead,
                pinned = id in pinned,
                todoItem = todo,
            )
        }
        centerState.affairs.take(6).forEach { affair ->
            val id = "affair_${affair.id}"
            out += UnifiedFeedItem(
                id = id,
                filter = UnifiedFeedFilter.APPROVAL,
                categoryLabel = "审批进度",
                icon = AppIcons.Description,
                title = affair.title,
                summary = listOf(affair.status, affair.currentNode, affair.timeText)
                    .filter { it.isNotBlank() }.joinToString(" · "),
                timeLabel = affair.timeText,
                urgent = affair.status.contains("审批中") || affair.status.contains("待"),
                pinned = id in pinned,
                destination = AppDestination.Leave(initialTab = 1),
            )
        }
    }

    // 5. 校内消息（报修/系统/教务推送）
    if (prefs.isEnabled(NotificationCategory.APPROVAL) || prefs.isEnabled(NotificationCategory.CAMPUS_ALERT)) {
        centerState.snapshot.messages.take(10).forEach { msg ->
            val isRepair = "报修" in msg.title || "后勤" in msg.typeName || "报修" in msg.content
            val id = "pmsg_${msg.id}"
            out += UnifiedFeedItem(
                id = id,
                filter = if (isRepair) UnifiedFeedFilter.CAMPUS else UnifiedFeedFilter.NOTICE,
                categoryLabel = if (isRepair) "报修消息" else msg.typeName.ifBlank { "校内消息" },
                icon = if (isRepair) AppIcons.Build else AppIcons.MarkEmailUnread,
                title = msg.title,
                summary = msg.content.ifBlank { msg.sender.ifBlank { "点击查看消息正文" } },
                timeLabel = msg.timeText,
                urgent = !msg.isRead,
                pinned = id in pinned,
                destination = if (isRepair) AppDestination.Logistics(initialTab = 0) else null,
                portalMessage = if (isRepair) null else msg,
            )
        }
    }

    // 6. 教务通知与校园公告
    if (prefs.isEnabled(NotificationCategory.CAMPUS_ALERT)) {
        local.notices.take(8).forEachIndexed { idx, notice ->
            val id = "notice_${notice.url.ifBlank { "${notice.title}_$idx" }}"
            out += UnifiedFeedItem(
                id = id,
                filter = UnifiedFeedFilter.NOTICE,
                categoryLabel = notice.column.ifBlank { "教务公告" },
                icon = AppIcons.Campaign,
                title = notice.title,
                summary = listOf(notice.publishedDate, "点击直达公告原文").filter { it.isNotBlank() }.joinToString(" · "),
                timeLabel = notice.publishedDate,
                pinned = id in pinned,
                destination = if (notice.url.isNotBlank()) {
                    AppDestination.NoticeDetail(url = notice.url, title = notice.title)
                } else {
                    AppDestination.Notice()
                },
            )
        }
    }

    // 7. 校园聊天与后勤报修直达入口（按模块与分类开关控制）
    if (local.uiPrefs.chatEnabled && prefs.isEnabled(NotificationCategory.CHAT)) {
        val id = "shortcut_chat"
        out += UnifiedFeedItem(
            id = id,
            filter = UnifiedFeedFilter.CHAT,
            categoryLabel = "校园聊天",
            icon = AppIcons.Forum,
            title = if (local.chatSignedIn) "校园聊天室已连接" else "前往校园聊天室",
            summary = "点击直达聊天会话，实时查看同学消息",
            pinned = id in pinned,
            destination = AppDestination.Chat,
        )
    }

    return out.sortedWith(
        compareByDescending<UnifiedFeedItem> { it.pinned }
            .thenByDescending { it.urgent },
    )
}

@Composable
internal fun UnifiedInboxPane(
    centerState: MessageCenterUiState,
    onOpenDestination: (AppDestination) -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenPortalMessage: (PortalMessageItem) -> Unit,
    onOpenTodo: (UnifiedTodoItem) -> Unit,
    viewModel: UnifiedInboxViewModel = hiltViewModel(),
) {
    val local by viewModel.localSources.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(UnifiedFeedFilter.ALL) }

    val allItems = remember(local, centerState.snapshot, centerState.affairs) {
        buildUnifiedFeed(local, centerState)
    }
    val visibleItems = remember(allItems, filter) {
        if (filter == UnifiedFeedFilter.ALL) allItems else allItems.filter { it.filter == filter }
    }
    val now = CampusTime.now().toLocalTime()
    val quietNow = NotificationQuietPolicy.isQuietAt(
        nowMinutes = now.hour * 60 + now.minute,
        enabled = local.notificationPrefs.quietHoursEnabled,
        startMinutes = local.notificationPrefs.quietStartMinutes,
        endMinutes = local.notificationPrefs.quietEndMinutes,
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = AppSpacing.ScreenHorizontal,
            end = AppSpacing.ScreenHorizontal,
            top = 12.dp,
            bottom = 28.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "unified_status_bar") {
            BentoCard(
                onClick = onOpenNotificationSettings,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MorphIcon(
                        icon = AppIcons.Notifications,
                        contentDescription = null,
                        tint = if (quietNow) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                        size = 20.dp,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (quietNow) {
                                "免打扰时段生效中"
                            } else {
                                "统一提醒中心 · 共 ${allItems.size} 条动态"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        val quietHint = if (local.notificationPrefs.quietHoursEnabled) {
                            "免打扰 ${NotificationQuietPolicy.formatMinutes(local.notificationPrefs.quietStartMinutes)}–${NotificationQuietPolicy.formatMinutes(local.notificationPrefs.quietEndMinutes)}"
                        } else {
                            "管理分类开关、免打扰时段与厂商保活"
                        }
                        Text(
                            text = quietHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onOpenNotificationSettings) {
                        Text("设置")
                    }
                }
            }
        }

        item(key = "unified_filters") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                UnifiedFeedFilter.entries.forEach { tab ->
                    val count = if (tab == UnifiedFeedFilter.ALL) {
                        allItems.size
                    } else {
                        allItems.count { it.filter == tab }
                    }
                    FilterChip(
                        selected = filter == tab,
                        onClick = { filter = tab },
                        label = {
                            Text(if (count > 0 && tab != UnifiedFeedFilter.ALL) "${tab.labelZh} ($count)" else tab.labelZh)
                        },
                    )
                }
            }
        }

        if (visibleItems.isEmpty()) {
            item(key = "unified_empty") {
                Spacer(Modifier.height(16.dp))
                EmptyStateCard(
                    icon = AppIcons.Notifications,
                    title = "暂无该分类提醒",
                    message = "教务通知、审批待办、近期考试、快递取件、水电预警与聊天动态会统一聚合在这里",
                    actionLabel = "管理提醒分类",
                    onAction = onOpenNotificationSettings,
                )
            }
        } else {
            items(visibleItems, key = { it.id }) { item ->
                BentoCard(
                    onClick = {
                        when {
                            item.portalMessage != null -> onOpenPortalMessage(item.portalMessage)
                            item.todoItem != null -> onOpenTodo(item.todoItem)
                            item.destination != null -> onOpenDestination(item.destination)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MorphIcon(
                            icon = item.icon,
                            contentDescription = null,
                            tint = when {
                                item.urgent -> MaterialTheme.colorScheme.error
                                item.pinned -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            size = 20.dp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                StatusPill(
                                    text = item.categoryLabel,
                                    containerColor = if (item.urgent) {
                                        MaterialTheme.colorScheme.errorContainer
                                    } else {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    },
                                    contentColor = if (item.urgent) {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    },
                                )
                                if (item.pinned) {
                                    StatusPill(
                                        text = "置顶",
                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                }
                                if (item.timeLabel.isNotBlank()) {
                                    Text(
                                        text = item.timeLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (item.summary.isNotBlank()) {
                                Text(
                                    text = item.summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        IconButton(
                            onClick = { viewModel.togglePin(item.id) },
                            modifier = Modifier.size(32.dp),
                        ) {
                            MorphIcon(
                                icon = AppIcons.Star,
                                contentDescription = if (item.pinned) "取消置顶" else "置顶通知",
                                tint = if (item.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                size = 18.dp,
                                active = item.pinned,
                            )
                        }
                    }
                }
            }
        }
    }
}
