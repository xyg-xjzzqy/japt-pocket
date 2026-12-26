package com.japt.pocket.v2.feature.home

import com.japt.pocket.v2.core.designsystem.AppRadii
import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.ExpressiveSectionHeader
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.IconMicroBadge
import com.japt.pocket.v2.core.designsystem.LivePulseDot
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.liquidGlassOverlayRim
import com.japt.pocket.v2.core.designsystem.RelativeTime
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.hyperSpringPress
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.data.countdown.CampusCountdown
import com.japt.pocket.v2.data.electricity.ElectricitySnapshot
import com.japt.pocket.v2.data.portal.PortalNotice
import com.japt.pocket.v2.data.portal.PortalWeather
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.CourseSession
import com.japt.pocket.v2.domain.schedule.NextCourseResolver
import com.japt.pocket.v2.core.error.SyncFailureCategory
import com.japt.pocket.v2.core.navigation.AppDestination
import com.japt.pocket.v2.core.navigation.LocalBottomBarOverlayPadding
import com.japt.pocket.v2.core.time.CampusTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/**
 * 先消费错误再挂起展示：即使 snackbar 尚未消失时离开页面导致收集被取消，
 * 已展示过的错误也不会留在 UiState 中于下次进入时重播。
 */
internal suspend fun Flow<String?>.consumeAndShowGlobalErrors(
    consume: () -> Unit,
    show: suspend (String) -> Unit,
) {
    filterNotNull().collect { error ->
        consume()
        show(error)
    }
}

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
    val haptics = LocalHapticFeedback.current
    val reduceMotion = rememberReduceMotion()
    var inspectingWeather by remember { mutableStateOf<PortalWeather?>(null) }
    val todayKey = remember(state.clockTickMillis / 60_000L) {
        CampusTime.todayAt(state.clockTickMillis).toString()
    }
    val showClassFocusCard = HomeCourseEmptyCardPolicy.shouldShowCard(
        focus = state.courseFocus,
        prefsLoaded = state.courseEmptyCardPrefsLoaded,
        dismissedDate = state.courseEmptyCardDismissedDate,
        todayKey = todayKey,
    )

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
    LaunchedEffect(viewModel) {
        // 以稳定 key 持续观察错误，避免 consume 把 globalError 置空时取消仍在展示中的 snackbar。
        snapshotFlow { state.globalError }.consumeAndShowGlobalErrors(
            consume = viewModel::consumeGlobalError,
            show = { snackbar.showSnackbar(it) },
        )
    }
    BackHandler(enabled = state.editingHomeLayout) {
        viewModel.finishHomeLayoutEditing()
    }
    // 编辑态只是首页内的临时模式；切到其他底部页签时自动结束，回来看到的是真实首页而非残留编辑器。
    DisposableEffect(viewModel) {
        onDispose { viewModel.finishHomeLayoutEditing() }
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        AnimatedContent(
            targetState = state.editingHomeLayout,
            transitionSpec = {
                if (reduceMotion) {
                    fadeIn(snap()) togetherWith fadeOut(snap())
                } else {
                    (fadeIn(AppMotion.navFadeInSpec()) + scaleIn(AppMotion.panelSpec(), initialScale = 0.98f)) togetherWith
                        fadeOut(AppMotion.navFadeOutSpec())
                }
            },
            label = "home_layout_mode",
        ) { editing ->
        if (editing) {
            HomeLayoutEditorScreen(
                layout = state.homeLayout,
                onMove = viewModel::moveHomeSection,
                onToggleVisibility = viewModel::toggleHomeSectionVisibility,
                onReset = viewModel::resetHomeLayout,
                onDone = viewModel::finishHomeLayoutEditing,
                modifier = Modifier.padding(bottom = padding.calculateBottomPadding()),
            )
        } else {
        HyperPullToRefreshBox(
            onRefreshJob = {
                viewModel.syncClock()
                viewModel.refreshOverview()
            },
            enabled = state.casConnected || state.wanxiaoCardConnected || state.electricity?.config?.isConfigured == true,
            respectStatusBarInsets = true,
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = padding.calculateBottomPadding()),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding(),
                contentPadding = PaddingValues(
                    start = AppSpacing.ScreenHorizontal,
                    end = AppSpacing.ScreenHorizontal,
                    top = AppSpacing.PageTop,
                    bottom = AppSpacing.PageBottom + LocalBottomBarOverlayPadding.current,
                ),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionGap),
            ) {
                // 1. 轻盈顶栏：问候 + 日期 + 天气胶囊 + 消息待办铃铛
                item(key = "header") {
                    MinimalTodayHeader(
                        state = state,
                        onOpenMessages = { onOpenDestination(AppDestination.MessageCenter) },
                        onInspectWeather = { inspectingWeather = it },
                    )
                }

                val visibleSections = state.homeLayout.visibleOrder()
                if (visibleSections.isEmpty()) {
                    item(key = "layout_empty") {
                        PrecisionSurface(
                            shape = RoundedCornerShape(AppRadii.Hero),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = AppSpacing.CardPadding, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "首页卡片已全部收起",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(AppRadii.Fine))
                                        .clickable(onClick = viewModel::startHomeLayoutEditing)
                                        .padding(start = 10.dp, top = 6.dp, bottom = 6.dp),
                                    contentAlignment = Alignment.CenterEnd,
                                ) {
                                    Text(
                                        text = "重新编辑",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                }

                // 自定义顺序：顶栏固定，其余区块按用户布局排列，隐藏/无数据时不占位。
                visibleSections.forEach { section ->
                    when (section) {
                        HomeSection.HERO_STATUS -> if (state.authReady) {
                            item(key = section.key) {
                                Box(modifier = Modifier.animateItem()) {
                                    HomeHeroWidgetStack(
                                        state = state,
                                        onOpenAcademic = { onOpenDestination(AppDestination.Academic) },
                                        onOpenLogin = onOpenLogin,
                                        onOpenCampusCard = { onOpenDestination(AppDestination.CampusCard) },
                                        onOpenSchedule = onOpenSchedule,
                                    )
                                }
                            }
                        }

                        HomeSection.QUICK_ROW -> item(key = section.key) {
                            val quickBadges = remember(
                                state.upcomingCountdownsCount,
                                state.overview.todo?.total,
                                state.overview.mail?.unread,
                            ) {
                                buildMap {
                                    if (state.upcomingCountdownsCount > 0) {
                                        put(
                                            HomeQuickAction.COUNTDOWN,
                                            if (state.upcomingCountdownsCount > 9) "9+" else state.upcomingCountdownsCount.toString(),
                                        )
                                    }
                                    val msgCount = (state.overview.todo?.total ?: 0) + (state.overview.mail?.unread ?: 0)
                                    if (msgCount > 0) {
                                        put(
                                            HomeQuickAction.MESSAGE_CENTER,
                                            if (msgCount > 9) "9+" else msgCount.toString(),
                                        )
                                    }
                                }
                            }
                            val quickAlertDots = remember(state.electricity?.isLowBalance) {
                                buildSet {
                                    if (state.electricity?.isLowBalance == true) {
                                        add(HomeQuickAction.ELECTRICITY)
                                    }
                                }
                            }
                            Box(modifier = Modifier.animateItem()) {
                                MinimalQuickRow(
                                    items = state.quickActions,
                                    expanded = state.quickActionsExpanded,
                                    onExpandedChange = viewModel::setQuickActionsExpanded,
                                    onSelect = { dest ->
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onOpenDestination(dest)
                                    },
                                    onReplace = viewModel::replaceQuickAction,
                                    badges = quickBadges,
                                    alertDots = quickAlertDots,
                                )
                            }
                        }

                        // 只有“下一节”已提升到顶部堆叠且当前没有正在上的课时，才隐藏旧卡；
                        // 正在上课、未登录和空课表状态仍由下方 LiveClassHeroCard 完整承接。
                        HomeSection.CLASS_FOCUS -> if (
                            keepLegacyClassFocusCard(
                                focus = state.courseFocus,
                                authReady = state.authReady,
                                showByPolicy = showClassFocusCard,
                            )
                        ) {
                            item(key = section.key) {
                                Box(modifier = Modifier.animateItem()) {
                                    LiveClassHeroCard(
                                        focus = state.courseFocus,
                                        zfConnected = state.zfConnected,
                                        emptyCardDismissedForToday = state.courseEmptyCardDismissedDate == todayKey,
                                        onDismissEmptyCard = viewModel::dismissEmptyCourseCard,
                                        onOpenSchedule = onOpenSchedule,
                                        onOpenFreeRoom = { onOpenDestination(AppDestination.FreeRoom) },
                                        onOpenLogin = { onOpenLogin(if (!state.casConnected) AuthKind.CAS else AuthKind.ZF) },
                                    )
                                }
                            }
                        }

                        HomeSection.COUNTDOWN_STRIP -> state.nextCountdown?.let { nextCd ->
                            item(key = section.key) {
                                Box(modifier = Modifier.animateItem()) {
                                    CountdownHighlightStrip(
                                        countdown = nextCd,
                                        totalUpcoming = state.upcomingCountdownsCount,
                                        onClick = { onOpenDestination(AppDestination.Countdown) },
                                    )
                                }
                            }
                        }

                        HomeSection.METRICS_STRIP -> item(key = section.key) {
                            Box(modifier = Modifier.animateItem()) {
                                CampusMetricsStrip(
                                    balance = if (state.campusCardModuleEnabled) state.effectiveCardBalance else null,
                                    isWanxiaoBalance = state.campusCardModuleEnabled && state.wanxiaoCard != null,
                                    borrowed = state.overview.borrowedBooks,
                                    todayClassCount = state.courseFocus.totalTodayCount,
                                    remainingClassCount = state.courseFocus.remainingCount,
                                    updatedAtMillis = maxOf(state.overviewUpdatedAt, state.wanxiaoCardUpdatedAt),
                                    onOpenCard = {
                                        if (state.campusCardModuleEnabled) {
                                            onOpenDestination(AppDestination.CampusCard)
                                        } else {
                                            onOpenDestination(AppDestination.PrivacySecurity)
                                        }
                                    },
                                    onOpenLibrary = { onOpenDestination(AppDestination.Library) },
                                    onOpenSchedule = onOpenSchedule,
                                )
                            }
                        }

                        HomeSection.OVERVIEW_STALE_BANNER -> if (
                            state.isOffline ||
                            state.zfDegradedInfo != null ||
                            (state.overviewStale && !state.requiresCasLogin && (state.overview.hasAnyData || state.overviewFailures.isNotEmpty()))
                        ) {
                            item(key = section.key) {
                                // 仅使用门户本身最后一次「完整同步」时间戳，避免校园卡刚更新就误报“刚刚更新”。
                                val lastCompleteAt = state.overviewUpdatedAt
                                val zfDegraded = state.zfDegradedInfo
                                val syncCat = state.syncFailureCategory
                                val category = when {
                                    state.isOffline -> SyncFailureCategory.NETWORK
                                    syncCat != null -> syncCat
                                    zfDegraded != null -> zfDegraded.category
                                    else -> SyncFailureCategory.UNKNOWN
                                }
                                val isDark = androidx.compose.foundation.isSystemInDarkTheme()
                                val isSevere = category == SyncFailureCategory.SESSION_EXPIRED ||
                                    (!state.overview.hasAnyData && !state.isOffline)
                                val bannerContainer = when {
                                    isSevere -> MaterialTheme.colorScheme.errorContainer
                                    isDark -> Color(0xFF3A2510)
                                    else -> Color(0xFFFFF4E5)
                                }
                                val bannerContent = when {
                                    isSevere -> MaterialTheme.colorScheme.onErrorContainer
                                    isDark -> Color(0xFFFDBA74)
                                    else -> Color(0xFF9A3412)
                                }
                                val canRetryFailedOnly = state.overviewPartial &&
                                    state.overviewFailures.isNotEmpty() &&
                                    category != SyncFailureCategory.SESSION_EXPIRED &&
                                    !state.isOffline
                                PrecisionSurface(
                                    shape = RoundedCornerShape(AppRadii.Container),
                                    containerColor = bannerContainer,
                                    contentColor = bannerContent,
                                    hairlineColor = bannerContent.copy(alpha = 0.22f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .animateItem(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = AppSpacing.CardPadding, vertical = 12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            StatusPill(
                                                text = if (state.isOffline) "离线数据" else category.labelZh,
                                                containerColor = bannerContent.copy(alpha = 0.14f),
                                                contentColor = bannerContent,
                                            )
                                            Text(
                                                text = if (lastCompleteAt > 0L) {
                                                    "上次完整更新：${RelativeTime.formatAge(lastCompleteAt)}"
                                                } else {
                                                    "尚无完整更新"
                                                },
                                                fontSize = 11.sp,
                                                color = bannerContent.copy(alpha = 0.85f),
                                                modifier = Modifier.weight(1f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(AppRadii.Fine))
                                                    .clickable {
                                                        when {
                                                            category == SyncFailureCategory.SESSION_EXPIRED ->
                                                                onOpenLogin(AuthKind.CAS)
                                                            canRetryFailedOnly ->
                                                                viewModel.retryFailedOverviewSources()
                                                            else ->
                                                                viewModel.refreshOverview()
                                                        }
                                                    }
                                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                            ) {
                                                Text(
                                                    text = when {
                                                        category == SyncFailureCategory.SESSION_EXPIRED -> "去重登"
                                                        canRetryFailedOnly -> "仅重试失败项"
                                                        else -> "刷新"
                                                    },
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = bannerContent,
                                                )
                                            }
                                        }
                                        val headline = when {
                                            state.isOffline -> "当前处于离线状态，正在展示上次缓存快照"
                                            zfDegraded != null -> "教务接口暂不可用（${zfDegraded.labelZh}），本地课表与已缓存成绩仍可离线查看"
                                            !state.overview.hasAnyData -> "${category.labelZh}：${category.actionHint}"
                                            state.overviewPartial -> "部分数据未更新（${category.labelZh}），已保留上次内容"
                                            else -> "当前展示上次离线快照（${category.labelZh}）"
                                        }
                                        Text(
                                            text = headline,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            lineHeight = 16.sp,
                                        )
                                        if (state.overviewFailures.isNotEmpty()) {
                                            Text(
                                                text = "未更新模块：${state.overviewFailures.joinToString("、")}",
                                                fontSize = 11.sp,
                                                lineHeight = 15.sp,
                                                color = bannerContent.copy(alpha = 0.86f),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        HomeSection.ELECTRICITY_STRIP -> if (state.campusCardModuleEnabled) {
                            state.electricity?.takeIf { it.latest != null }?.let { elecSnap ->
                                item(key = section.key) {
                                    Box(modifier = Modifier.animateItem()) {
                                        DormElectricityHomeStrip(
                                            snapshot = elecSnap,
                                            onClick = { onOpenDestination(AppDestination.Electricity) },
                                        )
                                    }
                                }
                            }
                        }

                        HomeSection.TODAY_TIMELINE -> if (state.courseFocus.todaySessions.isNotEmpty()) {
                            item(key = section.key) {
                                Box(modifier = Modifier.animateItem()) {
                                    TodayTimelineCard(
                                        sessions = state.courseFocus.todaySessions,
                                        clockTickMillis = state.clockTickMillis,
                                        onOpenSchedule = onOpenSchedule,
                                    )
                                }
                            }
                        }

                        HomeSection.NOTICES -> {
                            val noticesList = state.overview.notices.orEmpty()
                            if (noticesList.isNotEmpty()) {
                                item(key = section.key) {
                                    Box(modifier = Modifier.animateItem()) {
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
                }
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
    onOpenMessages: () -> Unit,
    onInspectWeather: (PortalWeather) -> Unit,
) {
    val today = remember(state.clockTickMillis / 60_000L) {
        CampusTime.todayAt(state.clockTickMillis)
    }
    val weekNum = state.zfCalendar?.currentWeek()?.takeIf { it > 0 }
        ?: state.overview.academicCalendar?.week?.takeIf { it > 0 }
        ?: state.courseFocus.localWeek.takeIf { it > 0 }
    val dateLine = remember(today, weekNum) {
        val dateText = today.format(DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.SIMPLIFIED_CHINESE))
        if (weekNum != null) "第 $weekNum 周 · $dateText" else dateText
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = dateLine,
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = greetingOf(state.clockTickMillis),
                fontSize = 27.sp,
                lineHeight = 33.sp,
                letterSpacing = (-0.5).sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            state.overview.weather?.let { w ->
                WeatherMiniPill(weather = w, onClick = { onInspectWeather(w) })
            }
            val pendingCount = (state.overview.todo?.total ?: 0) + (state.overview.mail?.unread ?: 0)
            val bellInteraction = remember { MutableInteractionSource() }
            PrecisionSurface(
                onClick = onOpenMessages,
                shape = RoundedCornerShape(AppRadii.Pill),
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                interactionSource = bellInteraction,
            ) {
                Row(
                    modifier = Modifier
                        .height(34.dp)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    IconMicroBadge(
                        showDot = pendingCount > 0,
                        dotColor = MaterialTheme.colorScheme.error,
                        cutoutColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        MorphIcon(
                            icon = AppIcons.Notifications,
                            contentDescription = "消息与待办",
                            tint = if (pendingCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            size = 17.dp,
                            active = pendingCount > 0,
                            duotoneFillAlpha = 0.16f,
                            interactionSource = bellInteraction,
                        )
                    }
                    if (pendingCount > 0) {
                        Text(
                            text = if (pendingCount > 99) "99+" else pendingCount.toString(),
                            style = MaterialTheme.typography.labelMedium.tabular(),
                            fontWeight = FontWeight.SemiBold,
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
    val weatherInteraction = remember { MutableInteractionSource() }
    PrecisionSurface(
        onClick = onClick,
        shape = RoundedCornerShape(AppRadii.Pill),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        interactionSource = weatherInteraction,
    ) {
        Row(
            modifier = Modifier
                .height(34.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            MorphIcon(
                icon = weatherIconFor(weather.condition),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                size = 16.dp,
                active = true,
                duotoneFillAlpha = 0.16f,
            )
            Text(
                text = temp,
                style = MaterialTheme.typography.labelMedium.tabular(),
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/**
 * KernelSU 管理器 Miuix 风格顶部醒目状态 Hero 横幅：
 * 大圆角（20dp、无描边无阴影、留白充足），背景按本地时间在清爽晴空白昼与深蓝星夜之间
 * 平滑切换；状态图标、徽标与三端胶囊同步适配当前时段的前景对比度，登录过期等异常语义由
 * 警告图标与红色状态药丸保留。
 */
@Composable
internal fun CampusHeroStatusCard(
    state: HomeUiState,
    onOpenAcademic: () -> Unit,
    onOpenLogin: (AuthKind) -> Unit,
    onOpenCampusCard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val casOk = state.casConnected && !state.requiresCasLogin
    val zfOk = state.zfConnected
    val cardOk = state.wanxiaoCardConnected
    val connectedCount = listOf(casOk, zfOk, cardOk).count { it }
    val coreHealthy = casOk && zfOk

    // 与首页时钟同步，每分钟按新的校园时间重新解析；过渡区间颜色连续变化，不整点硬切。
    val banner = remember(state.clockTickMillis / 60_000L) { HomeTimeTheme.at(state.clockTickMillis) }
    val palette = banner.palette
    val contentColor = palette.content
    val badgeBg = when {
        state.requiresCasLogin -> MaterialTheme.colorScheme.error
        coreHealthy || connectedCount > 0 -> palette.accent
        else -> palette.glassStrong
    }
    val badgeTint = when {
        state.requiresCasLogin -> MaterialTheme.colorScheme.onError
        coreHealthy || connectedCount > 0 -> palette.onAccent
        else -> palette.content
    }
    val statusIcon = when {
        state.requiresCasLogin -> AppIcons.Warning
        coreHealthy -> AppIcons.CheckCircle
        connectedCount > 0 -> AppIcons.Shield
        else -> AppIcons.School
    }

    val prof = state.zfProfile
    val userName = prof?.name?.takeIf { it.isNotBlank() }
        ?: state.overview.profile?.displayName?.takeIf { it.isNotBlank() && it != "同学" }
    val studentId = prof?.studentId?.takeIf { it.isNotBlank() }
        ?: state.overview.profile?.userId?.takeIf { it.isNotBlank() }
    val weekNum = state.zfCalendar?.currentWeek()?.takeIf { it > 0 }
        ?: state.overview.academicCalendar?.week?.takeIf { it > 0 }
        ?: state.courseFocus.localWeek.takeIf { it > 0 }
    val totalWeeks = state.zfCalendar?.totalWeeks?.takeIf { it > 0 }
        ?: state.overview.academicCalendar?.totalWeeks?.takeIf { it > 0 }
        ?: state.courseFocus.totalWeeks

    val statusTitle = when {
        state.requiresCasLogin -> "登录已过期"
        coreHealthy -> userName ?: "账号已登录"
        connectedCount > 0 -> userName ?: "账号未完全登录"
        else -> "未登录校园账号"
    }

    val primaryLine = when {
        state.requiresCasLogin -> "点击重新登录统一认证"
        !casOk && !zfOk -> "点击登录校园门户与教务"
        !casOk -> "统一认证未登录，点击补齐"
        !zfOk -> "教务未登录，点击同步课表成绩"
        else -> buildList {
            studentId?.let(::add)
            prof?.college?.takeIf { it.isNotBlank() }?.let(::add)
        }.joinToString(" · ").ifBlank { "校园数据已就绪" }
    }
    val secondaryLine = if (coreHealthy) {
        buildList {
            prof?.major?.takeIf { it.isNotBlank() }?.let(::add)
            if (weekNum != null) add("第 $weekNum/$totalWeeks 周")
        }.joinToString(" · ")
    } else {
        if (weekNum != null) "第 $weekNum/$totalWeeks 周" else ""
    }

    val heroAction: () -> Unit = {
        when {
            state.requiresCasLogin || !casOk -> onOpenLogin(AuthKind.CAS)
            !zfOk -> onOpenLogin(AuthKind.ZF)
            else -> onOpenAcademic()
        }
    }

    val interaction = remember { MutableInteractionSource() }
    val heroShape = MaterialTheme.shapes.extraLarge
    Surface(
        onClick = heroAction,
        shape = heroShape,
        color = Color.Transparent,
        contentColor = contentColor,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        interactionSource = interaction,
        modifier = modifier
            .fillMaxWidth()
            .hyperSpringPress(interaction, shape = heroShape)
            .liquidGlassOverlayRim(shape = heroShape),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            HomeTimeBannerBackground(
                visual = banner,
                modifier = Modifier.matchParentSize(),
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .heightIn(min = HomeHeroCardMinHeight)
                    .padding(AppSpacing.HeroPadding),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = badgeBg,
                    contentColor = badgeTint,
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MorphIcon(
                            icon = statusIcon,
                            contentDescription = null,
                            size = 24.dp,
                            drawOnEnter = true,
                            interactionSource = interaction,
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = statusTitle,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = primaryLine,
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = contentColor.copy(alpha = 0.84f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (secondaryLine.isNotBlank()) {
                        Text(
                            text = secondaryLine,
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = contentColor.copy(alpha = 0.72f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                when {
                    state.requiresCasLogin -> StatusPill(
                        text = "需重登",
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.85f),
                        contentColor = MaterialTheme.colorScheme.error,
                        showDot = true,
                        dotColor = MaterialTheme.colorScheme.error,
                    )
                    coreHealthy -> StatusPill(
                        text = "正常",
                        containerColor = palette.glassStrong,
                        contentColor = palette.content,
                        showDot = true,
                        dotColor = palette.positive,
                    )
                    else -> MorphIcon(
                        icon = AppIcons.ChevronRight,
                        contentDescription = null,
                        tint = contentColor.copy(alpha = 0.6f),
                        size = 20.dp,
                    )
                }
            }

            // 底部三端状态圆润轻块（12dp 圆角、无描边、清晰状态圆点）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HeroServiceChip(
                    label = "统一认证",
                    connected = casOk,
                    onClick = { if (!casOk) onOpenLogin(AuthKind.CAS) else onOpenAcademic() },
                    palette = palette,
                    modifier = Modifier.weight(1f),
                )
                HeroServiceChip(
                    label = "教务",
                    connected = zfOk,
                    onClick = { if (!zfOk) onOpenLogin(AuthKind.ZF) else onOpenAcademic() },
                    palette = palette,
                    modifier = Modifier.weight(1f),
                )
                HeroServiceChip(
                    label = "校园卡",
                    connected = cardOk,
                    onClick = onOpenCampusCard,
                    palette = palette,
                    modifier = Modifier.weight(1f),
                )
            }
            }
        }
    }
}

@Composable
private fun HeroServiceChip(
    label: String,
    connected: Boolean,
    onClick: () -> Unit,
    palette: HomeBannerPalette,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(AppRadii.Control),
        color = palette.glass,
        contentColor = if (connected) palette.content else palette.content.copy(alpha = 0.74f),
        tonalElevation = 0.dp,
        // 这三个胶囊本身是半透明玻璃色；再叠投影会在胶囊下方透出一块暗色矩形。
        // 它们位于大卡片内部，靠玻璃底色和状态圆点表达层级即可，不再单独投影。
        shadowElevation = 0.dp,
        modifier = modifier.semantics {
            stateDescription = if (connected) "已连接" else "未连接"
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(
                        if (connected) palette.positive else palette.content.copy(alpha = 0.32f),
                    ),
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (connected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun LiveClassHeroCard(
    focus: HomeCourseFocus,
    zfConnected: Boolean,
    emptyCardDismissedForToday: Boolean,
    onDismissEmptyCard: () -> Unit,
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
    val now = remember(tick) { CampusTime.localTime() }
    val agenda = remember(focus.todaySessions, now) {
        NextCourseResolver.agendaOfDay(focus.todaySessions, now)
    }
    val ongoing = agenda.ongoing
    val next = agenda.next
    val featured = ongoing ?: next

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
        PrecisionSurface(
            onClick = onOpenSchedule,
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
            interactionSource = heroInteraction,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(AppSpacing.CardPadding),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(AppRadii.Pill))
                        .background(MaterialTheme.colorScheme.primary),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (ongoing != null) {
                            LivePulseDot(color = MaterialTheme.colorScheme.primary, size = 6.dp)
                        } else {
                            MorphIcon(
                                AppIcons.Schedule,
                                contentDescription = null,
                                size = 15.dp,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelMedium.tabular(),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "第 ${featured.sectionRangeLabel()} 节",
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Spacer(Modifier.height(6.dp))

                    Text(
                        text = featured.course.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Spacer(Modifier.height(4.dp))

                    val meta = listOf(
                        featured.timeRangeText(),
                        featured.course.room.ifBlank { "地点待定" },
                        featured.course.teacher,
                    ).filter { it.isNotBlank() }.joinToString(" · ")
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    if (ongoing != null && progress > 0f) {
                        Spacer(Modifier.height(10.dp))
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0.03f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(AppRadii.Pill)),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            strokeCap = StrokeCap.Round,
                        )
                    }
                }
            }
        }
    } else if (!emptyCardDismissedForToday) {
        // 今日无剩余课或未同步课表：可左右滑动收起，当天不再常驻首页。
        DismissibleEmptyCourseCard(
            focus = focus,
            zfConnected = zfConnected,
            onDismiss = onDismissEmptyCard,
            onOpenSchedule = onOpenSchedule,
            onOpenFreeRoom = onOpenFreeRoom,
            onOpenLogin = onOpenLogin,
        )
    }
}

@Composable
private fun DismissibleEmptyCourseCard(
    focus: HomeCourseFocus,
    zfConnected: Boolean,
    onDismiss: () -> Unit,
    onOpenSchedule: () -> Unit,
    onOpenFreeRoom: () -> Unit,
    onOpenLogin: () -> Unit,
) {
    val density = LocalDensity.current
    val maxTravelPx = with(density) { 420.dp.toPx() }
    val dragOffset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val reduceMotion = rememberReduceMotion()
    var dismissedLocally by remember { mutableStateOf(false) }
    if (dismissedLocally) return

    val emptyInteraction = remember { MutableInteractionSource() }
    val dragState = rememberDraggableState { delta ->
        scope.launch {
            val next = (dragOffset.value + delta).coerceIn(-maxTravelPx, maxTravelPx)
            dragOffset.snapTo(next)
        }
    }
    val dragModifier = Modifier
        .graphicsLayer {
            translationX = dragOffset.value
            val progress = (abs(dragOffset.value) / maxTravelPx).coerceIn(0f, 1f)
            alpha = 1f - progress * 0.85f
        }
        .draggable(
            state = dragState,
            orientation = Orientation.Horizontal,
            onDragStopped = { velocity ->
                val distanceThreshold = maxTravelPx * 0.24f
                val velocityThreshold = 900f
                val target = when {
                    dragOffset.value >= distanceThreshold ||
                        (velocity > velocityThreshold && dragOffset.value > 0f) -> maxTravelPx
                    dragOffset.value <= -distanceThreshold ||
                        (velocity < -velocityThreshold && dragOffset.value < 0f) -> -maxTravelPx
                    else -> 0f
                }
                if (target != 0f) {
                    dragOffset.animateTo(
                        targetValue = target,
                        animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec(),
                    )
                    dismissedLocally = true
                    onDismiss()
                } else {
                    dragOffset.animateTo(
                        targetValue = 0f,
                        animationSpec = if (reduceMotion) snap() else AppMotion.settleSpec(),
                    )
                }
            },
        )

    PrecisionSurface(
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .then(dragModifier)
            .hyperSpringPress(emptyInteraction)
            .clickable(
                interactionSource = emptyInteraction,
                indication = null,
                onClick = if (focus.hasAnyCourseInSemester) onOpenSchedule else onOpenLogin,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.CardPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when {
                        !focus.hasAnyCourseInSemester -> if (zfConnected) "同步你的本学期课表" else "连接教务查看今日课程"
                        focus.totalTodayCount > 0 -> "今日课程已全部结束"
                        else -> "今天没有安排课程"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(4.dp))
                val sub = when {
                    !focus.hasAnyCourseInSemester -> "登录教务后自动同步课表"
                    focus.tomorrowFirst != null ->
                        "明日首节：${focus.tomorrowFirst.course.name}（${focus.tomorrowFirst.timeRangeText().ifBlank { "第${focus.tomorrowFirst.sectionRangeLabel()}节" }}）"
                    else -> "明天也没有课程"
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
                shape = RoundedCornerShape(AppRadii.Control),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(AppRadii.Control))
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

@Composable
private fun CountdownHighlightStrip(
    countdown: CampusCountdown,
    totalUpcoming: Int,
    onClick: () -> Unit,
) {
    val days = countdown.daysRemaining() ?: 0L
    val urgent = days in 0L..7L
    val cdInteraction = remember { MutableInteractionSource() }
    PrecisionSurface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        interactionSource = cdInteraction,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AppSpacing.CardPadding, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MorphIcon(
                AppIcons.Timer,
                contentDescription = null,
                tint = if (urgent) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                size = 19.dp,
                active = true,
                duotoneFillAlpha = 0.16f,
                interactionSource = cdInteraction,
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
                shape = RoundedCornerShape(AppRadii.Badge),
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
    updatedAtMillis: Long,
    onOpenCard: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenSchedule: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap),
    ) {
        ExpressiveSectionHeader(
            title = "今日概览",
            trailingText = if (updatedAtMillis > 0L) RelativeTime.formatAge(updatedAtMillis) else null,
        )
        PrecisionSurface(
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MetricColumn(
                    icon = AppIcons.CreditCard,
                    label = if (isWanxiaoBalance) "校园卡余额" else "一卡通余额",
                    value = balance?.let { "¥%.2f".format(it) } ?: "—",
                    accent = MaterialTheme.colorScheme.primary,
                    onClick = onOpenCard,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .width(0.5.dp)
                        .height(32.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
                MetricColumn(
                    icon = AppIcons.MenuBook,
                    label = "在借图书",
                    value = borrowed?.let { "$it 本" } ?: "—",
                    accent = MaterialTheme.colorScheme.onSurface,
                    onClick = onOpenLibrary,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .width(0.5.dp)
                        .height(32.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
                MetricColumn(
                    icon = AppIcons.CalendarMonthFilled,
                    label = if (todayClassCount > 0) "今日剩余" else "今日课程",
                    value = if (todayClassCount > 0) "$remainingClassCount/$todayClassCount 节" else "0 节",
                    accent = MaterialTheme.colorScheme.onSurface,
                    onClick = onOpenSchedule,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun MetricColumn(
    icon: MorphGlyph,
    label: String,
    value: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colInteraction = remember { MutableInteractionSource() }
    val compactMetricLabel = LocalDensity.current.fontScale >= 1.4f
    Column(
        modifier = modifier
            .hyperSpringPress(colInteraction, pressedScale = 0.95f)
            .clip(RoundedCornerShape(AppRadii.Badge))
            .clickable(interactionSource = colInteraction, indication = null, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!compactMetricLabel) {
                MorphIcon(
                    icon = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                    size = 13.dp,
                    active = true,
                    duotoneFillAlpha = 0.16f,
                    interactionSource = colInteraction,
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.tabular(),
            fontWeight = FontWeight.Bold,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TodayTimelineCard(
    sessions: List<CourseSession>,
    clockTickMillis: Long,
    onOpenSchedule: () -> Unit,
) {
    val now = remember(clockTickMillis / 60_000L) { CampusTime.localTimeAt(clockTickMillis) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap),
    ) {
        ExpressiveSectionHeader(
            title = "今日日程",
            trailing = {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(AppRadii.Fine))
                        .clickable(onClick = onOpenSchedule)
                        .padding(start = 10.dp, top = 2.dp, bottom = 2.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Text(
                        text = "完整课表",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
        )
        PrecisionSurface(
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(horizontal = AppSpacing.CardPadding, vertical = 12.dp)) {
                sessions.forEachIndexed { idx, s ->
                    val finished = s.end?.isBefore(now) == true
                    val ongoing = s.start?.let { !now.isBefore(it) } == true && s.end?.isAfter(now) == true
                    if (idx > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 8.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(AppRadii.Badge))
                            .clickable(onClick = onOpenSchedule)
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        ongoing -> MaterialTheme.colorScheme.primary
                                        finished -> MaterialTheme.colorScheme.outlineVariant
                                        else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                                    },
                                ),
                        )
                        Column(modifier = Modifier.widthIn(min = 52.dp)) {
                            Text(
                                text = s.start?.toString()?.take(5) ?: "第${s.sections.firstOrNull() ?: 1}节",
                                style = MaterialTheme.typography.labelMedium.tabular(),
                                fontWeight = FontWeight.SemiBold,
                                color = if (finished) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                softWrap = false,
                            )
                            Text(
                                text = "${s.sectionRangeLabel()}节",
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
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
                            StatusPill(
                                text = "进行中",
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.primary,
                                showDot = true,
                            )
                        }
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
    PrecisionSurface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        containerColor = if (low) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = if (low) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
        hairlineColor = if (low) MaterialTheme.colorScheme.error.copy(alpha = 0.28f) else MaterialTheme.colorScheme.outlineVariant,
        interactionSource = interactionSource,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = AppSpacing.CardPadding, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            IconMicroBadge(
                showDot = low,
                dotColor = MaterialTheme.colorScheme.error,
                cutoutColor = if (low) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Surface(
                    shape = RoundedCornerShape(AppRadii.Badge),
                    color = if (low) MaterialTheme.colorScheme.error.copy(alpha = 0.14f) else MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(36.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MorphIcon(
                            icon = if (low) AppIcons.Warning else AppIcons.Bolt,
                            contentDescription = null,
                            tint = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            size = 18.dp,
                            active = true,
                            duotoneFillAlpha = 0.18f,
                            interactionSource = interactionSource,
                        )
                    }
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
                        if (low) append("电量偏低，记得及时充值")
                        else if (estDays != null) append("预计可用约 $estDays 天")
                        else append("实时电量")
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
            MorphIcon(
                AppIcons.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                size = 16.dp,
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
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap),
    ) {
        ExpressiveSectionHeader(
            title = "校内动态",
            trailing = {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(AppRadii.Fine))
                        .clickable(onClick = onOpenAll)
                        .padding(start = 10.dp, top = 2.dp, bottom = 2.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Text(
                        text = "全部公告",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
        )
        PrecisionSurface(
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(horizontal = AppSpacing.CardPadding, vertical = 12.dp)) {
                notices.forEachIndexed { idx, notice ->
                    if (idx > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 8.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(AppRadii.Fine))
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
                        MorphIcon(
                            AppIcons.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                            size = 16.dp,
                        )
                    }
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

private fun greetingOf(epochMillis: Long): String = when (CampusTime.localTimeAt(epochMillis).hour) {
    in 5..10 -> "早安"
    in 11..13 -> "午安"
    in 14..17 -> "下午好"
    in 18..22 -> "晚上好"
    else -> "夜深了"
}

private fun weatherIconFor(condition: String): MorphGlyph = when {
    condition.contains("雷") -> AppIcons.Thunderstorm
    condition.contains("雪") -> AppIcons.AcUnit
    condition.contains("雨") -> AppIcons.WaterDrop
    condition.contains("晴") -> AppIcons.Wind
    else -> AppIcons.Cloud
}
