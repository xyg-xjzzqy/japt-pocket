package com.japt.pocket.v2.feature.home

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.LivePulseDot
import com.japt.pocket.v2.core.designsystem.hyperSpringPress
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.data.countdown.CampusCountdown
import com.japt.pocket.v2.data.electricity.ElectricitySnapshot
import com.japt.pocket.v2.data.portal.PortalNotice
import com.japt.pocket.v2.data.portal.PortalWeather
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.CourseSession
import com.japt.pocket.v2.domain.schedule.NextCourseResolver
import com.japt.pocket.v2.feature.navigation.AppDestination
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun HomeScreen(
    onOpenSchedule: () -> Unit,
    onOpenTools: () -> Unit,
    onOpenLogin: (AuthKind) -> Unit,
    onOpenDestination: (AppDestination) -> Unit,
    scrollToTopTick: Int = 0,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    var inspectingWeather by remember { mutableStateOf<PortalWeather?>(null) }

    LifecycleResumeEffect(state.casConnected, state.wanxiaoCardConnected, state.electricity?.config?.isConfigured) {
        viewModel.syncClock()
        if (state.casConnected || state.wanxiaoCardConnected || state.electricity?.config?.isConfigured == true) {
            viewModel.ensureLoaded()
        }
        onPauseOrDispose { }
    }
    LaunchedEffect(scrollToTopTick) {
        if (scrollToTopTick > 0) listState.animateScrollToItem(0)
    }
    LaunchedEffect(state.globalError) {
        val err = state.globalError ?: return@LaunchedEffect
        snackbar.showSnackbar(err)
        viewModel.consumeGlobalError()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        HyperPullToRefreshBox(
            loading = state.refreshing,
            onRefresh = {
                viewModel.syncClock()
                if (state.casConnected || state.wanxiaoCardConnected || state.electricity?.config?.isConfigured == true) {
                    viewModel.refreshOverview()
                } else {
                    scope.launch { snackbar.showSnackbar("请先连接校园账号后再刷新同步") }
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = padding.calculateBottomPadding()),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 1. 轻盈顶栏：日期 + 教学周 + 极简天气 + 消息待办铃铛（支持页面下拉刷新）
                item(key = "header") {
                    MinimalTodayHeader(
                        state = state,
                        onOpenAcademic = { onOpenDestination(AppDestination.Academic) },
                        onOpenMessages = { onOpenDestination(AppDestination.MessageCenter) },
                        onInspectWeather = { inspectingWeather = it },
                    )
                }

                // 2. 极简未连接单行提示条（等待本地密钥就绪后再显示，避免冷启动首帧闪跳）
                if (state.authReady && (!state.casConnected || !state.zfConnected || state.requiresCasLogin)) {
                    item(key = "auth_banner") {
                        MinimalAuthBar(
                            casConnected = state.casConnected && !state.requiresCasLogin,
                            zfConnected = state.zfConnected,
                            requiresRelogin = state.requiresCasLogin,
                            onOpenLogin = onOpenLogin,
                        )
                    }
                }

                // 3. 主视觉重心：实时课表动态焦点胶囊（内部局部计时，不触发整页重组）
                item(key = "class_focus") {
                    LiveClassHeroCard(
                        focus = state.courseFocus,
                        zfConnected = state.zfConnected,
                        onOpenSchedule = onOpenSchedule,
                        onOpenFreeRoom = { onOpenDestination(AppDestination.FreeRoom) },
                        onOpenLogin = { onOpenLogin(if (!state.casConnected) AuthKind.CAS else AuthKind.ZF) },
                    )
                }

                // 4. 临近考试 / DDL 提醒条（有倒计时时自动置顶提醒）
                state.nextCountdown?.let { nextCd ->
                    item(key = "countdown_strip") {
                        CountdownHighlightStrip(
                            countdown = nextCd,
                            totalUpcoming = state.upcomingCountdownsCount,
                            onClick = { onOpenDestination(AppDestination.Countdown) },
                        )
                    }
                }

                // 5. 三栏紧凑指标带（单卡细竖线隔开：校园卡 / 借阅 / 今日课时）
                item(key = "metrics_strip") {
                    CampusMetricsStrip(
                        balance = state.effectiveCardBalance,
                        isWanxiaoBalance = state.wanxiaoCard != null,
                        borrowed = state.overview.borrowedBooks,
                        todayClassCount = state.courseFocus.totalTodayCount,
                        remainingClassCount = state.courseFocus.remainingCount,
                        onOpenCard = { onOpenDestination(AppDestination.CampusCard) },
                        onOpenLibrary = { onOpenDestination(AppDestination.Library) },
                        onOpenSchedule = onOpenSchedule,
                    )
                }

                // 5.5 宿舍剩余电量迷你条（仅在用户已绑定宿舍并有读数时低压展示，未绑定完全隐藏）
                state.electricity?.takeIf { it.latest != null }?.let { elecSnap ->
                    item(key = "electricity_strip") {
                        DormElectricityHomeStrip(
                            snapshot = elecSnap,
                            onClick = { onOpenDestination(AppDestination.Electricity) },
                        )
                    }
                }

                // 6. 极简 4 快捷图标行（与上方指标带完全零重复）
                item(key = "quick_row") {
                    MinimalQuickRow(
                        onSelect = { dest ->
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onOpenDestination(dest)
                        },
                    )
                }

                // 7. 今日课程简洁时间轴（有课时才展示，避免无用空卡片）
                if (state.courseFocus.todaySessions.isNotEmpty()) {
                    item(key = "today_timeline") {
                        TodayTimelineCard(
                            sessions = state.courseFocus.todaySessions,
                            clockTickMillis = state.clockTickMillis,
                            onOpenSchedule = onOpenSchedule,
                        )
                    }
                }

                // 8. 最新校园动态（简洁细线列表）
                val noticesList = state.overview.notices.orEmpty()
                if (noticesList.isNotEmpty()) {
                    item(key = "notices") {
                        MinimalNoticesCard(
                            notices = noticesList.take(4),
                            onOpenNotice = { notice ->
                                if (notice.url.startsWith("http://", true) || notice.url.startsWith("https://", true)) {
                                    onOpenDestination(AppDestination.NoticeDetail(notice.url, notice.title))
                                } else {
                                    onOpenDestination(AppDestination.Notice())
                                }
                            },
                            onOpenAll = { onOpenDestination(AppDestination.Notice()) },
                        )
                    }
                }
            }
        }
    }

    inspectingWeather?.let { w ->
        AlertDialog(
            onDismissRequest = { inspectingWeather = null },
            title = { Text("校园今日天气") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val tempLine = listOfNotNull(
                        w.condition.takeIf { it.isNotBlank() },
                        w.temperature?.let { "当前 ${it.toInt()}°C" },
                    ).joinToString(" · ")
                    if (tempLine.isNotBlank()) {
                        Text(tempLine, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                    if (w.minTemperature != null && w.maxTemperature != null) {
                        Text(
                            text = "气温范围：${w.minTemperature.toInt()}°C ~ ${w.maxTemperature.toInt()}°C",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val windLine = listOf(w.wind, w.windLevel).filter { it.isNotBlank() }.joinToString(" ")
                    if (windLine.isNotBlank()) {
                        Text(
                            text = "风力风向：$windLine",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { inspectingWeather = null }) { Text("知道了") }
            },
        )
    }
}

@Composable
private fun MinimalTodayHeader(
    state: HomeUiState,
    onOpenAcademic: () -> Unit,
    onOpenMessages: () -> Unit,
    onInspectWeather: (PortalWeather) -> Unit,
) {
    val today = remember(state.clockTickMillis / 60_000L) { LocalDate.now() }
    val dateText = remember(today) {
        today.format(DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.SIMPLIFIED_CHINESE))
    }
    val weekNum = state.zfCalendar?.currentWeek()?.takeIf { it > 0 }
        ?: state.overview.academicCalendar?.week?.takeIf { it > 0 }
        ?: state.courseFocus.localWeek.takeIf { it > 0 }
    val totalWeeks = state.zfCalendar?.totalWeeks?.takeIf { it > 0 }
        ?: state.overview.academicCalendar?.totalWeeks?.takeIf { it > 0 }
        ?: state.courseFocus.totalWeeks
    val userName = state.zfProfile?.name?.takeIf { it.isNotBlank() }
        ?: state.overview.profile?.displayName?.takeIf { it.isNotBlank() && it != "同学" }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (userName != null) "${greetingOfNow()}，$userName" else greetingOfNow(),
                    fontSize = 27.sp,
                    lineHeight = 33.sp,
                    letterSpacing = (-0.4).sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = dateText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (weekNum != null) {
                    Text(
                        text = "·",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "第 $weekNum/$totalWeeks 周",
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onOpenAcademic)
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            state.overview.weather?.let { w ->
                WeatherMiniPill(weather = w, onClick = { onInspectWeather(w) })
            }
            val pendingCount = (state.overview.todo?.total ?: 0) + (state.overview.mail?.unread ?: 0)
            Surface(
                onClick = onOpenMessages,
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Notifications,
                        contentDescription = "消息与待办",
                        tint = if (pendingCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(17.dp),
                    )
                    if (pendingCount > 0) {
                        Text(
                            text = if (pendingCount > 99) "99+" else pendingCount.toString(),
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WeatherMiniPill(
    weather: PortalWeather,
    onClick: () -> Unit,
) {
    val temp = weather.temperature?.let { "${it.toInt()}°" } ?: weather.condition.take(2)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = weatherIconFor(weather.condition),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = temp,
                style = MaterialTheme.typography.labelMedium.tabular(),
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun MinimalAuthBar(
    casConnected: Boolean,
    zfConnected: Boolean,
    requiresRelogin: Boolean,
    onOpenLogin: (AuthKind) -> Unit,
) {
    val target = if (!casConnected) AuthKind.CAS else AuthKind.ZF
    val text = when {
        requiresRelogin -> "统一认证需要输入验证码续签，账密已自动预填"
        !casConnected && !zfConnected -> "一键连接校园账号，开启课表、成绩与一卡通自动保活"
        !casConnected -> "连接统一认证，解锁一卡通、图书馆与学生请假"
        else -> "连接正方教务，解锁课表、成绩与空教室"
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (requiresRelogin) {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f)
        } else {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
        },
        contentColor = if (requiresRelogin) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onPrimaryContainer
        },
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { onOpenLogin(target) },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (requiresRelogin) "去续签" else "去连接",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun LiveClassHeroCard(
    focus: HomeCourseFocus,
    zfConnected: Boolean,
    onOpenSchedule: () -> Unit,
    onOpenFreeRoom: () -> Unit,
    onOpenLogin: () -> Unit,
) {
    // 局部 30 秒刷新，仅重绘这一张焦点卡，绝不重绘整个首页
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(focus.todaySessions) {
        if (focus.todaySessions.isEmpty()) return@LaunchedEffect
        while (true) {
            delay(30_000L)
            tick++
        }
    }
    val now = remember(tick) { LocalTime.now() }
    val agenda = remember(focus.todaySessions, now) {
        NextCourseResolver.agendaOfDay(focus.todaySessions, now)
    }
    val ongoing = agenda.ongoing
    val next = agenda.next
    val featured = ongoing ?: next

    val primaryBg = Brush.linearGradient(
        colors = listOf(
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.84f),
        ),
    )

    if (featured != null) {
        val progress = remember(ongoing, now) {
            if (ongoing == null) {
                0f
            } else {
                val start = ongoing.start
                val end = ongoing.end
                if (start != null && end != null && end.isAfter(start)) {
                    val total = Duration.between(start, end).toMinutes().coerceAtLeast(1)
                    val elapsed = Duration.between(start, now).toMinutes().coerceIn(0, total)
                    elapsed.toFloat() / total.toFloat()
                } else {
                    0f
                }
            }
        }
        val statusLabel = remember(ongoing, next, now) {
            when {
                ongoing != null -> {
                    val left = ongoing.end?.let { Duration.between(now, it).toMinutes().coerceAtLeast(1) }
                    if (left != null) "正在上课 · 剩余 ${left} 分钟" else "正在上课"
                }
                next != null -> {
                    val mins = next.start?.let { Duration.between(now, it).toMinutes() }
                    when {
                        mins == null -> "下一节课"
                        mins <= 0 -> "即将上课"
                        mins < 60 -> "${mins} 分钟后上课"
                        else -> "${mins / 60} 小时 ${mins % 60} 分钟后"
                    }
                }
                else -> ""
            }
        }

        val heroInteraction = remember { MutableInteractionSource() }
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .fillMaxWidth()
                .hyperSpringPress(heroInteraction)
                .clip(MaterialTheme.shapes.extraLarge)
                .clickable(interactionSource = heroInteraction, indication = null, onClick = onOpenSchedule),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(primaryBg)
                    .padding(horizontal = 20.dp, vertical = 18.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (ongoing != null) {
                        LivePulseDot(color = MaterialTheme.colorScheme.onPrimary, size = 7.dp)
                    } else {
                        Icon(
                            AppIcons.Schedule,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.88f),
                        )
                    }
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelLarge.tabular(),
                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.92f),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "第 ${featured.sectionRangeLabel()} 节",
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.82f),
                    )
                }

                Spacer(Modifier.height(10.dp))

                Text(
                    text = featured.course.name,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                Spacer(Modifier.height(6.dp))

                val meta = listOf(
                    featured.timeRangeText(),
                    featured.course.room.ifBlank { "地点待定" },
                    featured.course.teacher,
                ).filter { it.isNotBlank() }.joinToString(" · ")
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodyMedium.tabular(),
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.88f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                if (ongoing != null && progress > 0f) {
                    Spacer(Modifier.height(14.dp))
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0.03f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(999.dp)),
                        color = MaterialTheme.colorScheme.onPrimary,
                        trackColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.25f),
                        strokeCap = StrokeCap.Round,
                    )
                }
            }
        }
    } else {
        // 今日无剩余课或未同步课表：澎湃无描边纯白大圆角卡
        val emptyInteraction = remember { MutableInteractionSource() }
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .fillMaxWidth()
                .hyperSpringPress(emptyInteraction)
                .clip(MaterialTheme.shapes.extraLarge)
                .clickable(
                    interactionSource = emptyInteraction,
                    indication = null,
                    onClick = if (focus.hasAnyCourseInSemester) onOpenSchedule else onOpenLogin,
                ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            !focus.hasAnyCourseInSemester -> if (zfConnected) "同步你的本学期课表" else "连接账号查看今日课程"
                            focus.totalTodayCount > 0 -> "今日课程已全部结束"
                            else -> "今天没有安排课程"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(4.dp))
                    val sub = when {
                        !focus.hasAnyCourseInSemester -> "连接正方教务后自动同步课表与官方校历"
                        focus.tomorrowFirst != null ->
                            "明日首节：${focus.tomorrowFirst.course.name}（${focus.tomorrowFirst.timeRangeText().ifBlank { "第${focus.tomorrowFirst.sectionRangeLabel()}节" }}）"
                        else -> "明日也暂无课程，去查一间安静的空教室自习吧"
                    }
                    Text(
                        text = sub,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = if (focus.hasAnyCourseInSemester) onOpenFreeRoom else onOpenLogin),
                ) {
                    Text(
                        text = if (focus.hasAnyCourseInSemester) "找自习室" else "去同步",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CountdownHighlightStrip(
    countdown: CampusCountdown,
    totalUpcoming: Int,
    onClick: () -> Unit,
) {
    val days = countdown.daysRemaining() ?: 0L
    val urgent = days in 0L..7L
    val cdInteraction = remember { MutableInteractionSource() }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .hyperSpringPress(cdInteraction)
            .clip(MaterialTheme.shapes.large)
            .clickable(interactionSource = cdInteraction, indication = null, onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                AppIcons.Timer,
                contentDescription = null,
                tint = if (urgent) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = countdown.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOf(countdown.date, countdown.time, countdown.location)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (urgent) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                contentColor = if (urgent) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                Text(
                    text = if (days == 0L) "就是今天" else "剩 $days 天",
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
            if (totalUpcoming > 1) {
                Text(
                    text = "+${totalUpcoming - 1}",
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CampusMetricsStrip(
    balance: Double?,
    isWanxiaoBalance: Boolean,
    borrowed: Int?,
    todayClassCount: Int,
    remainingClassCount: Int,
    onOpenCard: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenSchedule: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MetricColumn(
                label = if (isWanxiaoBalance) "校园卡余额" else "一卡通余额",
                value = balance?.let { "¥%.2f".format(it) } ?: "—",
                accent = MaterialTheme.colorScheme.primary,
                onClick = onOpenCard,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .width(0.75.dp)
                    .height(28.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
            )
            MetricColumn(
                label = "在借图书",
                value = borrowed?.let { "$it 本" } ?: "—",
                accent = MaterialTheme.colorScheme.onSurface,
                onClick = onOpenLibrary,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .width(0.75.dp)
                    .height(28.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
            )
            MetricColumn(
                label = if (todayClassCount > 0) "今日剩余" else "今日课程",
                value = if (todayClassCount > 0) "$remainingClassCount/$todayClassCount 节" else "0 节",
                accent = MaterialTheme.colorScheme.onSurface,
                onClick = onOpenSchedule,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun MetricColumn(
    label: String,
    value: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.tabular(),
            fontWeight = FontWeight.Bold,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

private data class QuickShortcut(
    val label: String,
    val icon: ImageVector,
    val tint: Color,
    val destination: AppDestination,
)

@Composable
private fun MinimalQuickRow(
    onSelect: (AppDestination) -> Unit,
) {
    val items = remember {
        listOf(
            QuickShortcut("空教室", AppIcons.MeetingRoom, Color(0xFF0D9488), AppDestination.FreeRoom),
            QuickShortcut("查成绩", AppIcons.Grade, Color(0xFF2563EB), AppDestination.Grades),
            QuickShortcut("请假", AppIcons.EventNote, Color(0xFF059669), AppDestination.Leave(0)),
            QuickShortcut("倒计时", AppIcons.Timer, Color(0xFFEA580C), AppDestination.Countdown),
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items.forEach { item ->
            val tileInteraction = remember { MutableInteractionSource() }
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .weight(1f)
                    .hyperSpringPress(tileInteraction, pressedScale = 0.96f)
                    .clip(MaterialTheme.shapes.large)
                    .clickable(interactionSource = tileInteraction, indication = null) { onSelect(item.destination) },
            ) {
                Column(
                    modifier = Modifier.padding(vertical = 12.dp, horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(item.tint.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            item.icon,
                            contentDescription = item.label,
                            tint = item.tint,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun TodayTimelineCard(
    sessions: List<CourseSession>,
    clockTickMillis: Long,
    onOpenSchedule: () -> Unit,
) {
    val now = remember(clockTickMillis / 60_000L) { LocalTime.now() }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "今日日程",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onOpenSchedule,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text("完整课表", style = MaterialTheme.typography.labelMedium)
                }
            }
            Spacer(Modifier.height(6.dp))
            sessions.forEachIndexed { idx, s ->
                val finished = s.end?.isBefore(now) == true
                val ongoing = s.start?.let { !now.isBefore(it) } == true && s.end?.isAfter(now) == true
                if (idx > 0) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenSchedule)
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    ongoing -> MaterialTheme.colorScheme.primary
                                    finished -> MaterialTheme.colorScheme.outlineVariant
                                    else -> MaterialTheme.colorScheme.secondary
                                },
                            ),
                    )
                    Column(modifier = Modifier.width(52.dp)) {
                        Text(
                            text = s.start?.toString()?.take(5) ?: "第${s.sections.firstOrNull() ?: 1}节",
                            style = MaterialTheme.typography.labelMedium.tabular(),
                            fontWeight = FontWeight.SemiBold,
                            color = if (finished) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "${s.sectionRangeLabel()}节",
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = s.course.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (ongoing) FontWeight.Bold else FontWeight.Medium,
                            color = if (finished) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val info = listOf(s.course.room, s.course.teacher).filter { it.isNotBlank() }.joinToString(" · ")
                        if (info.isNotBlank()) {
                            Text(
                                text = info,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (ongoing) {
                        Text(
                            text = "进行中",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DormElectricityHomeStrip(
    snapshot: ElectricitySnapshot,
    onClick: () -> Unit,
) {
    val latest = snapshot.latest ?: return
    val low = snapshot.isLowBalance
    val estDays = snapshot.estimatedDaysLeft()
    val interactionSource = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = if (low) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = if (low) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
        interactionSource = interactionSource,
        modifier = Modifier
            .fillMaxWidth()
            .hyperSpringPress(interactionSource),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (low) MaterialTheme.colorScheme.error.copy(alpha = 0.16f) else MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                modifier = Modifier.size(34.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = AppIcons.Bolt,
                        contentDescription = null,
                        tint = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = latest.roomFullName.ifBlank { snapshot.config.roomDisplayName.ifBlank { "宿舍电量" } },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = buildString {
                        if (low) append("电量偏低，请及时充值")
                        else if (estDays != null) append("预计还可稳用约 $estDays 天")
                        else append("完美校园实时抄表")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = "${"%.1f".format(latest.remainingKwh)} 度",
                style = MaterialTheme.typography.titleMedium.tabular(),
                fontWeight = FontWeight.Bold,
                color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
            Icon(
                AppIcons.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun MinimalNoticesCard(
    notices: List<PortalNotice>,
    onOpenNotice: (PortalNotice) -> Unit,
    onOpenAll: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "校内动态",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onOpenAll,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text("全部公告", style = MaterialTheme.typography.labelMedium)
                }
            }
            notices.forEachIndexed { idx, notice ->
                if (idx > 0) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onOpenNotice(notice) }
                        .padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = notice.title,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val meta = listOf(notice.column, notice.publishedDate)
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                        if (meta.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Icon(
                        AppIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

private fun CourseSession.sectionRangeLabel(): String {
    val sorted = sections.sorted()
    return when {
        sorted.isEmpty() -> "?"
        sorted.size == 1 -> "${sorted.first()}"
        else -> "${sorted.first()}-${sorted.last()}"
    }
}

private fun CourseSession.timeRangeText(): String {
    val s = start?.toString()?.take(5).orEmpty()
    val e = end?.toString()?.take(5).orEmpty()
    return listOf(s, e).filter { it.isNotBlank() }.joinToString("-")
}

private fun greetingOfNow(): String = when (LocalTime.now().hour) {
    in 5..10 -> "早安"
    in 11..13 -> "午安"
    in 14..17 -> "下午好"
    in 18..22 -> "晚上好"
    else -> "夜深了"
}

private fun weatherIconFor(condition: String): ImageVector = when {
    condition.contains("雷") -> AppIcons.Thunderstorm
    condition.contains("雪") -> AppIcons.AcUnit
    condition.contains("雨") -> AppIcons.WaterDrop
    condition.contains("晴") -> if (LocalTime.now().hour in 6..18) AppIcons.WbSunny else AppIcons.NightsStay
    else -> AppIcons.Cloud
}
