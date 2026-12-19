package com.japt.pocket.v2.feature.tools

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.HyperPageHeader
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
    val subtitle: String,
    val icon: ImageVector,
    val tint: Color,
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

    LaunchedEffect(scrollToTopTick) {
        if (scrollToTopTick > 0) listState.animateScrollToItem(0)
    }

    val sections = remember(state.upcomingCountdownCount) {
        listOf(
            ToolSection(
                title = "学业与教务",
                entries = listOf(
                    ToolEntry(
                        title = "成绩与绩点分析",
                        subtitle = "构成明细、学期走势图与 GPA 模拟算分",
                        icon = AppIcons.Grade,
                        tint = Color(0xFF2563EB),
                        destination = AppDestination.Grades,
                    ),
                    ToolEntry(
                        title = "空闲教室",
                        subtitle = "此刻可去自习推荐 · 25 栋楼宇精准查",
                        icon = AppIcons.MeetingRoom,
                        tint = Color(0xFF0D9488),
                        destination = AppDestination.FreeRoom,
                    ),
                    ToolEntry(
                        title = "考试与 DDL 倒计时",
                        subtitle = "四六级、期末考场座位与作业截止提醒",
                        icon = AppIcons.Timer,
                        tint = Color(0xFFEA580C),
                        destination = AppDestination.Countdown,
                        badge = state.upcomingCountdownCount.takeIf { it > 0 }?.let { "${it}项" },
                    ),
                    ToolEntry(
                        title = "校历、选课与学籍",
                        subtitle = "官方教学周历、本期选课清单与评教状态",
                        icon = AppIcons.CalendarMonthFilled,
                        tint = Color(0xFF7C3AED),
                        destination = AppDestination.Academic,
                    ),
                ),
            ),
            ToolSection(
                title = "宿舍生活",
                entries = listOf(
                    ToolEntry(
                        title = "宿舍电费",
                        subtitle = "完美校园免登录/直登双模式查电量与耗电曲线",
                        icon = AppIcons.Bolt,
                        tint = Color(0xFFF59E0B),
                        destination = AppDestination.Electricity,
                    ),
                    ToolEntry(
                        title = "趣智热水",
                        subtitle = "云端与蓝牙水表直连开关、8 位使用码与账单",
                        icon = AppIcons.Shower,
                        tint = Color(0xFF0EA5E9),
                        destination = AppDestination.QzxyWater,
                    ),
                    ToolEntry(
                        title = "胖乖生活",
                        subtitle = "饮水/淋浴/洗衣/吹风扫码启停、账单与签到",
                        icon = AppIcons.LocalLaundry,
                        tint = Color(0xFF2563EB),
                        destination = AppDestination.QiekjLife,
                    ),
                ),
            ),
            ToolSection(
                title = "校园生活与事务",
                entries = listOf(
                    ToolEntry(
                        title = "办事大厅与离校登记",
                        subtitle = "全校 BPM 在线流程办理、节假日离校填报与返校确认",
                        icon = AppIcons.HallService,
                        tint = Color(0xFF2563EB),
                        destination = AppDestination.ServiceHall,
                    ),
                    ToolEntry(
                        title = "消息与待办中心",
                        subtitle = "校内站内信、未读提醒、统一待办与审批轨迹",
                        icon = AppIcons.MarkEmailUnread,
                        tint = Color(0xFF0EA5E9),
                        destination = AppDestination.MessageCenter,
                    ),
                    ToolEntry(
                        title = "学生请假与审批",
                        subtitle = "原生语义表单填报、自动算天数与进度追踪",
                        icon = AppIcons.EventNote,
                        tint = Color(0xFF059669),
                        destination = AppDestination.Leave(0),
                    ),
                    ToolEntry(
                        title = "后勤报修与意见通",
                        subtitle = "宿舍水电宽带报修进度追踪、校园留言板互动",
                        icon = AppIcons.Build,
                        tint = Color(0xFFEA580C),
                        destination = AppDestination.Logistics(0),
                    ),
                    ToolEntry(
                        title = "失物招领与二手市场",
                        subtitle = "校园寻物招领启事发布、闲置跳蚤市场与留言",
                        icon = AppIcons.Storefront,
                        tint = Color(0xFFD97706),
                        destination = AppDestination.Logistics(2),
                    ),
                    ToolEntry(
                        title = "团委志愿服务",
                        subtitle = "志愿活动广场报名、参与记录与认证时长成绩单",
                        icon = AppIcons.VolunteerHeart,
                        tint = Color(0xFFE11D48),
                        destination = AppDestination.Volunteer,
                    ),
                    ToolEntry(
                        title = "一卡通与账单",
                        subtitle = "实时余额、消费趋势统计与干净流水明细",
                        icon = AppIcons.AccountBalanceWallet,
                        tint = Color(0xFF0284C7),
                        destination = AppDestination.CampusCard,
                    ),
                    ToolEntry(
                        title = "图书借阅与馆藏",
                        subtitle = "到期倒计时提醒、一键续借、馆藏检索与收藏",
                        icon = AppIcons.MenuBook,
                        tint = Color(0xFF9333EA),
                        destination = AppDestination.Library,
                    ),
                ),
            ),
            ToolSection(
                title = "校内资讯与服务",
                entries = listOf(
                    ToolEntry(
                        title = "通知公告",
                        subtitle = "10 大官网栏目原生图文表格阅读 + 全站搜索",
                        icon = AppIcons.Campaign,
                        tint = Color(0xFFD97706),
                        destination = AppDestination.Notice(),
                    ),
                    ToolEntry(
                        title = "校园指南",
                        subtitle = "作息铃声、常用电话、资助招聘与办事锦囊",
                        icon = AppIcons.Explore,
                        tint = Color(0xFF475569),
                        destination = AppDestination.CampusGuide,
                    ),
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
                HyperPageHeader(
                    title = "工具",
                    subtitle = "按学业与校园生活清爽归类",
                )
            }
            sections.forEach { section ->
                item(key = "sec_${section.title}") {
                    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                        Text(
                            text = section.title,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                section.entries.forEachIndexed { idx, entry ->
                                    if (idx > 0) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(start = 66.dp, end = 16.dp),
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                        )
                                    }
                                    ToolListRow(
                                        entry = entry,
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onOpenDestination(entry.destination)
                                        },
                                    )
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
private fun ToolListRow(
    entry: ToolEntry,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = entry.tint.copy(alpha = 0.12f),
            contentColor = entry.tint,
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(entry.icon, contentDescription = null, modifier = Modifier.size(21.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = entry.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!entry.badge.isNullOrBlank()) {
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = entry.tint.copy(alpha = 0.12f),
                contentColor = entry.tint,
            ) {
                Text(
                    text = entry.badge,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        Spacer(Modifier.width(4.dp))
        Icon(
            AppIcons.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(18.dp),
        )
    }
}
