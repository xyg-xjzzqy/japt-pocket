package com.japt.pocket.v2.feature.schedule

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import com.japt.pocket.v2.core.designsystem.AppRadii
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.opaqueCardColor
import com.japt.pocket.v2.core.designsystem.copyPlainText
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperInlineAction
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ExpressiveSectionHeader
import com.japt.pocket.v2.core.designsystem.LivePulseDot
import com.japt.pocket.v2.core.designsystem.MorphCopyIconButton
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.navigation.LocalBottomBarOverlayPadding
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.hyperSpringPress
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.data.prefs.BlockBorder
import com.japt.pocket.v2.data.prefs.CourseColorMode
import com.japt.pocket.v2.data.prefs.CourseTextMode
import com.japt.pocket.v2.data.prefs.ScheduleViewMode
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.CoursePalette
import com.japt.pocket.v2.domain.schedule.CourseSession
import com.japt.pocket.v2.domain.schedule.GridLayout
import com.japt.pocket.v2.domain.schedule.NextCourseResolver
import com.japt.pocket.v2.domain.schedule.SessionExpander
import com.japt.pocket.v2.domain.schedule.TimeTable
import com.japt.pocket.v2.domain.schedule.WeekCalculator
import com.japt.pocket.v2.core.time.CampusTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalTime

private val WEEKDAY_LABELS = listOf("", "周一", "周二", "周三", "周四", "周五", "周六", "周日")
private val WEEKDAY_SHORT = listOf("", "一", "二", "三", "四", "五", "六", "日")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleScreen(
    onOpenLogin: (AuthKind) -> Unit,
    onOpenSettings: () -> Unit,
    jumpToCurrentWeekTick: Int = 0,
    viewModel: ScheduleViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var inspectingCourse by remember { mutableStateOf<Course?>(null) }
    var editingCourse by remember { mutableStateOf<Course?>(null) }
    var showCreateSheet by remember { mutableStateOf(false) }
    var showWeekPicker by remember { mutableStateOf(false) }
    var nowTick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val reduceMotion = rememberReduceMotion()

    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            nowTick = System.currentTimeMillis()
        }
    }

    fun pickWeek(week: Int) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        viewModel.selectWeek(week)
    }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(msg)
        viewModel.consumeMessage()
    }
    LaunchedEffect(jumpToCurrentWeekTick) {
        if (jumpToCurrentWeekTick > 0) viewModel.jumpToCurrentWeek()
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(bottom = padding.calculateBottomPadding()),
        ) {
            // 澎湃日历极净页头：左侧大号周次下拉 + 轻盈回本周胶囊，右侧圆角轻按钮组
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val weekBtnInteraction = remember { MutableInteractionSource() }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .hyperSpringPress(weekBtnInteraction, pressedScale = 0.97f)
                        .clip(RoundedCornerShape(AppRadii.Nested))
                        .clickable(
                            interactionSource = weekBtnInteraction,
                            indication = null,
                        ) { showWeekPicker = true }
                        .padding(vertical = 2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "第 ${state.selectedWeek} 周",
                            fontSize = 26.sp,
                            lineHeight = 32.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.4).sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        MorphIcon(
                            icon = if (showWeekPicker) AppIcons.ExpandLess else AppIcons.ExpandMore,
                            contentDescription = "选择周次",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            size = 22.dp,
                        )
                        AnimatedVisibility(
                            visible = state.selectedWeek != state.currentWeek,
                            enter = fadeIn(
                                animationSpec = if (reduceMotion) snap() else AppMotion.enterSpec(),
                            ) + scaleIn(
                                animationSpec = if (reduceMotion) snap() else AppMotion.enterSpec(),
                                initialScale = 0.88f,
                            ),
                            exit = fadeOut(
                                animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec(),
                            ) + scaleOut(
                                animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec(),
                                targetScale = 0.88f,
                            ),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(AppRadii.Pill),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                contentColor = MaterialTheme.colorScheme.primary,
                                // 不要换回 Surface(onClick)：它会强制 48dp 最小触控高度。
                                // 该胶囊只在非本周出现，会把整行撑高，让课表内容在切周时下移。
                                // 用普通 clickable 保留胶囊自身高度，保证本周/非本周课表顶部完全一致。
                                modifier = Modifier
                                    .clip(RoundedCornerShape(AppRadii.Pill))
                                    .clickable {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        viewModel.jumpToCurrentWeek()
                                    },
                            ) {
                                Text(
                                    text = "回本周",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                    state.semester?.label?.takeIf { it.isNotBlank() }?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state.syncing) {
                        PrecisionSurface(
                            shape = CircleShape,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            }
                        }
                    } else {
                        HyperHeaderIconButton(
                            icon = AppIcons.CloudDownload,
                            contentDescription = "同步教务课表",
                            onClick = {
                                if (state.zfConnected) viewModel.syncFromZf() else onOpenLogin(state.preferredLoginKind)
                            },
                        )
                    }
                    HyperHeaderIconButton(
                        icon = AppIcons.Add,
                        contentDescription = "手动添加课程",
                        onClick = { showCreateSheet = true },
                    )
                    HyperHeaderIconButton(
                        icon = AppIcons.Settings,
                        contentDescription = "课表设置",
                        onClick = onOpenSettings,
                    )
                }
            }

            // 次级轻控栏：左侧周日期范围提示 + 右侧澎湃悬浮药丸视图切换器
            val weekSpanLabel = remember(state.semester, state.selectedWeek, state.prefs.viewMode, nowTick / 60_000L) {
                if (state.prefs.viewMode == ScheduleViewMode.TODAY) {
                    val t = CampusTime.todayAt(nowTick)
                    "${t.monthValue}月${t.dayOfMonth}日 · 今日日程"
                } else {
                    val sem = state.semester
                    val dates = sem?.let { WeekCalculator.datesOfWeek(it, state.selectedWeek) }.orEmpty()
                    val first = dates.firstOrNull()
                    val last = dates.lastOrNull()
                    if (first != null && last != null) {
                        if (first.monthValue == last.monthValue) {
                            "${first.monthValue}月${first.dayOfMonth}日 – ${last.dayOfMonth}日"
                        } else {
                            "${first.monthValue}月${first.dayOfMonth}日 – ${last.monthValue}月${last.dayOfMonth}日"
                        }
                    } else {
                        "左右滑动切换周次"
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = weekSpanLabel,
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                HyperViewModePill(
                    selected = state.prefs.viewMode,
                    onSelect = { mode ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.setViewMode(mode)
                    },
                )
            }

            AnimatedVisibility(
                visible = state.requiresZfLogin,
                enter = expandVertically(if (reduceMotion) snap() else AppMotion.panelSpec()) +
                    fadeIn(if (reduceMotion) snap() else AppMotion.navFadeInSpec()),
                exit = shrinkVertically(if (reduceMotion) snap() else AppMotion.panelSpec(180)) +
                    fadeOut(if (reduceMotion) snap() else AppMotion.navFadeOutSpec()),
            ) {
                BentoCard(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "需连接教务以同步课表",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { onOpenLogin(state.preferredLoginKind) }) { Text("去连接") }
                    }
                }
            }

            val sem = state.semester
            if (sem == null || state.courses.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    EmptyStateCard(
                        icon = AppIcons.CalendarMonth,
                        title = "暂无本学期课表",
                        message = "登录教务同步，或点右上角「+」添加",
                        actionLabel = when {
                            state.zfConnected -> "同步课表"
                            !state.casConnected -> "登录校园账号"
                            else -> "连接教务"
                        },
                        onAction = {
                            if (state.zfConnected) viewModel.syncFromZf() else onOpenLogin(state.preferredLoginKind)
                        },
                    )
                }
            } else {
                val totalWeeks = sem.totalWeeks.coerceAtLeast(1)
                AnimatedContent(
                    targetState = state.prefs.viewMode,
                    transitionSpec = {
                        if (reduceMotion) {
                            fadeIn(snap()) togetherWith fadeOut(snap())
                        } else {
                            fadeIn(AppMotion.navFadeInSpec()) togetherWith fadeOut(AppMotion.navFadeOutSpec())
                        }
                    },
                    label = "schedule_view_mode",
                    modifier = Modifier.weight(1f),
                ) { viewMode ->
                if (viewMode == ScheduleViewMode.TODAY) {
                    TodayTimelineView(
                        state = state,
                        nowTick = nowTick,
                        onClickCourse = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            inspectingCourse = it
                        },
                    )
                } else {
                    val pagerState = rememberPagerState(
                        initialPage = (state.selectedWeek - 1).coerceIn(0, totalWeeks - 1),
                        pageCount = { totalWeeks },
                    )
                    // 双向同步：点按钮或选周次时让 Pager 按统一落位曲线切周；手指滑动 Pager 时同步 selectedWeek
                    LaunchedEffect(state.selectedWeek, totalWeeks, reduceMotion) {
                        val target = (state.selectedWeek - 1).coerceIn(0, totalWeeks - 1)
                        if (pagerState.currentPage != target) {
                            if (reduceMotion) {
                                pagerState.scrollToPage(target)
                            } else {
                                pagerState.animateScrollToPage(
                                    target,
                                    animationSpec = AppMotion.settleSpec(),
                                )
                            }
                        }
                    }
                    LaunchedEffect(pagerState) {
                        snapshotFlow { pagerState.settledPage }.collect { page ->
                            val week = page + 1
                            if (week != state.selectedWeek) {
                                viewModel.selectWeek(week)
                            }
                        }
                    }

                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                        beyondViewportPageCount = 0,
                        key = { page -> page + 1 },
                    ) { page ->
                        val pageWeek = page + 1
                        val pageState = remember(state, pageWeek) {
                            if (pageWeek == state.selectedWeek) state else state.copy(selectedWeek = pageWeek)
                        }
                        when (viewMode) {
                            ScheduleViewMode.GRID -> WeekGridView(
                                state = pageState,
                                nowTick = nowTick,
                                onClickCourse = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    inspectingCourse = it
                                },
                                onClickTimeAxis = onOpenSettings,
                            )
                            else -> GroupedListView(
                                state = pageState,
                                onClickCourse = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    inspectingCourse = it
                                },
                            )
                        }
                    }
                }
                }
            }
        }
    }

    if (showWeekPicker) {
        WeekPickerBottomSheet(
            totalWeeks = (state.semester?.totalWeeks ?: 18).coerceAtLeast(1),
            selectedWeek = state.selectedWeek,
            currentWeek = state.currentWeek,
            onPick = { w ->
                pickWeek(w)
                showWeekPicker = false
            },
            onDismiss = { showWeekPicker = false },
        )
    }

    inspectingCourse?.let { target ->
        CourseDetailBottomSheet(
            course = target,
            timeTable = state.activeTimeTable,
            onCopyRoom = { room ->
                context.copyPlainText("room", room)
                scope.launch { snackbar.showSnackbar("已复制教室：$room") }
            },
            onEdit = {
                inspectingCourse = null
                editingCourse = target
            },
            onDismiss = { inspectingCourse = null },
        )
    }

    if (showCreateSheet || editingCourse != null) {
        CourseEditSheet(
            initial = editingCourse,
            totalWeeks = state.semester?.totalWeeks ?: 18,
            onDismiss = {
                showCreateSheet = false
                editingCourse = null
            },
            onSave = { course ->
                viewModel.saveCourse(course)
                showCreateSheet = false
                editingCourse = null
            },
            onDelete = editingCourse?.takeIf { it.id > 0L }?.let { target ->
                {
                    viewModel.deleteCourse(target.id)
                    editingCourse = null
                }
            },
        )
    }
}

@Composable
private fun HyperHeaderIconButton(
    icon: MorphGlyph,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    PrecisionSurface(
        onClick = onClick,
        shape = CircleShape,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        interactionSource = interactionSource,
        modifier = Modifier.size(36.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            MorphIcon(
                icon = icon,
                contentDescription = contentDescription,
                size = 19.dp,
                active = true,
                interactionSource = interactionSource,
            )
        }
    }
}

@Composable
private fun HyperViewModePill(
    selected: ScheduleViewMode,
    onSelect: (ScheduleViewMode) -> Unit,
) {
    val modes = ScheduleViewMode.entries
    val selectedIndex = modes.indexOf(selected).coerceAtLeast(0)
    val reduceMotion = rememberReduceMotion()
    val segmentWidth = 56.dp
    val segmentHeight = 30.dp
    val indicatorOffset by animateDpAsState(
        targetValue = segmentWidth * selectedIndex.toFloat(),
        animationSpec = if (reduceMotion) snap() else AppMotion.settleSpec(),
        label = "view_pill_indicator",
    )
    val pillShape = RoundedCornerShape(AppRadii.Pill)
    PrecisionSurface(
        shape = pillShape,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
    ) {
        // 三段共用固定尺寸的轨道和单个滑块：选中态只移动/变色，
        // 不会因字重变化或各段 Surface 的最小交互尺寸而让胶囊跳动、被撑高。
        Box(
            modifier = Modifier
                .padding(3.dp)
                .height(segmentHeight),
        ) {
            Box(
                modifier = Modifier
                    .offset(x = indicatorOffset)
                    .width(segmentWidth)
                    .height(segmentHeight)
                    .clip(pillShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                modes.forEach { mode ->
                    val active = selected == mode
                    val fg by animateColorAsState(
                        targetValue = if (active) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        animationSpec = if (reduceMotion) snap() else AppMotion.feedbackSpec(),
                        label = "view_pill_fg",
                    )
                    Box(
                        modifier = Modifier
                            .width(segmentWidth)
                            .height(segmentHeight)
                            .clip(pillShape)
                            .selectable(
                                selected = active,
                                onClick = { if (!active) onSelect(mode) },
                                role = Role.Tab,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = mode.labelZh,
                            color = fg,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WeekGridView(
    state: ScheduleUiState,
    nowTick: Long,
    onClickCourse: (Course) -> Unit,
    onClickTimeAxis: () -> Unit,
) {
    val sem = state.semester ?: return
    val tt = state.activeTimeTable
    val sessions = remember(state.courses, sem, state.selectedWeek, tt) {
        SessionExpander.sessionsInWeek(state.courses, sem, state.selectedWeek, tt)
    }
    val unplaced = remember(state.courses) { SessionExpander.unplaced(state.courses) }
    val blocks = remember(sessions) { GridLayout.layout(sessions) }
    val rows = remember(sessions, tt) { GridLayout.rowCount(sessions, tt?.maxIndex ?: 10) }
    val visibleDays = state.prefs.visibleDays
    val dates = remember(sem, state.selectedWeek) { WeekCalculator.datesOfWeek(sem, state.selectedWeek) }
    val today = remember(nowTick) { CampusTime.todayAt(nowTick) }
    val nowTime = remember(nowTick) { CampusTime.localTimeAt(nowTick) }
    val rowHeight = state.prefs.cellHeightDp.dp
    val timeAxisWidth = 38.dp
    val todayColIdx = remember(dates, visibleDays, today) {
        visibleDays.indexOfFirst { d -> dates.getOrNull(d - 1) == today }
    }
    val nowLineY = remember(tt, nowTime, rows, rowHeight) {
        computeNowLineOffsetDp(tt, nowTime, rows, rowHeight)
    }
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val headerMonth = dates.firstOrNull()?.monthValue

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        // 原生精工白底细线大圆角课表画布卡片
        PrecisionSurface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                // 澎湃日历星期头：极简周几 + 今日蓝色圆形胶囊高亮
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 6.dp, end = 6.dp, top = 10.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier.width(timeAxisWidth),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (headerMonth != null) {
                            Text(
                                text = "${headerMonth}月",
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    visibleDays.forEach { day ->
                        val date = dates.getOrNull(day - 1)
                        val isToday = date == today
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = WEEKDAY_SHORT.getOrElse(day) { "" },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                                color = if (isToday) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (date != null) {
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(if (isToday) MaterialTheme.colorScheme.primary else Color.Transparent),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "${date.dayOfMonth}",
                                        style = MaterialTheme.typography.labelMedium.tabular(),
                                        fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isToday) {
                                            MaterialTheme.colorScheme.onPrimary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f),
                )

                // 时间轴 + 柔彩左色条课程画布
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 6.dp, end = 6.dp, top = 4.dp),
                ) {
                    // 左侧可点击作息时间轴
                    Column(
                        modifier = Modifier
                            .width(timeAxisWidth)
                            .clickable(onClick = onClickTimeAxis),
                    ) {
                        for (slotIdx in 1..rows) {
                            val slot = tt?.slot(slotIdx)
                            Column(
                                modifier = Modifier
                                    .height(rowHeight)
                                    .fillMaxWidth(),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = "$slotIdx",
                                    style = MaterialTheme.typography.labelMedium.tabular(),
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                                )
                                slot?.start?.takeIf { it.isNotBlank() }?.let { startText ->
                                    Text(
                                        text = startText,
                                        style = MaterialTheme.typography.labelSmall.tabular(),
                                        fontSize = 8.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                    )
                                }
                            }
                        }
                    }

                    // 课程画布
                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .height(rowHeight * rows),
                    ) {
                        val colWidth = maxWidth / visibleDays.size
                        val spacing = state.prefs.gridSpacing.dp

                        // 今日列极轻雾蓝呼吸底纹
                        if (todayColIdx >= 0) {
                            Box(
                                modifier = Modifier
                                    .offset(x = colWidth * todayColIdx)
                                    .width(colWidth)
                                    .height(rowHeight * rows)
                                    .clip(RoundedCornerShape(AppRadii.Control))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.08f else 0.04f)),
                            )
                        }

                        // 极淡无存在感节次网格横线
                        for (r in 1 until rows) {
                            HorizontalDivider(
                                modifier = Modifier
                                    .offset(y = rowHeight * r)
                                    .fillMaxWidth(),
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.16f),
                            )
                        }

                        blocks.forEach { block ->
                            val dayColIdx = visibleDays.indexOf(block.day)
                            if (dayColIdx < 0) return@forEach
                            val subWidth = colWidth / block.columnCount
                            val x = colWidth * dayColIdx + subWidth * block.column
                            val y = rowHeight * (block.rowStart - 1)
                            val h = rowHeight * block.rowSpan

                            val accent = if (state.prefs.colorMode == CourseColorMode.COLORFUL) {
                                Color(CoursePalette.colorArgbFor(block.session.course))
                            } else {
                                MaterialTheme.colorScheme.primary
                            }
                            val fillAlpha = (if (isDark) 0.26f else 0.18f) *
                                state.prefs.blockAlpha.coerceIn(0.45f, 1.0f)
                            val bgColor = accent.copy(alpha = fillAlpha)
                                .opaqueCardColor(MaterialTheme.colorScheme.surface)
                            val titleColor = if (isDark) {
                                lerp(accent, Color.White, 0.72f)
                            } else {
                                lerp(accent, Color(0xFF0F172A), 0.52f)
                            }
                            val roomColor = if (isDark) {
                                lerp(accent, Color.White, 0.54f).copy(alpha = 0.88f)
                            } else {
                                lerp(accent, Color(0xFF334155), 0.42f).copy(alpha = 0.86f)
                            }

                            val isLive = state.prefs.liveOutlineEnabled &&
                                block.session.date == today &&
                                NextCourseResolver.isOngoing(block.session, nowTime)
                            val cornerDp = state.prefs.gridRoundness.coerceAtLeast(8).dp
                            val blockInteraction = remember { MutableInteractionSource() }
                            val blockBorderColor = accent.copy(
                                alpha = when {
                                    isLive -> 0.78f
                                    isDark -> 0.34f
                                    else -> 0.24f
                                },
                            )
                            val blockAccentBarColor = accent.copy(alpha = if (isLive) 0.96f else 0.78f)

                            Surface(
                                modifier = Modifier
                                    .offset(x = x, y = y)
                                    .width(subWidth)
                                    .height(h)
                                    .padding(spacing / 2)
                                    .hyperSpringPress(blockInteraction, pressedScale = 0.96f),
                                shape = RoundedCornerShape(cornerDp),
                                color = bgColor,
                                contentColor = titleColor,
                                tonalElevation = 0.dp,
                                shadowElevation = 0.dp,
                                interactionSource = blockInteraction,
                                onClick = { onClickCourse(block.session.course) },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .drawWithContent {
                                            drawContent()
                                            val strokePx = (if (isLive) 1.25.dp else 0.65.dp).toPx()
                                            val radiusPx = cornerDp.toPx()
                                            drawRoundRect(
                                                color = blockBorderColor,
                                                cornerRadius = CornerRadius(radiusPx, radiusPx),
                                                style = Stroke(width = strokePx),
                                            )
                                            val barWidth = 2.5.dp.toPx()
                                            val insetV = 5.dp.toPx()
                                            if (size.height > insetV * 2 + 4f) {
                                                drawRoundRect(
                                                    color = blockAccentBarColor,
                                                    topLeft = androidx.compose.ui.geometry.Offset(0f, insetV),
                                                    size = androidx.compose.ui.geometry.Size(
                                                        barWidth,
                                                        size.height - insetV * 2,
                                                    ),
                                                    cornerRadius = CornerRadius(barWidth, barWidth),
                                                )
                                            }
                                        },
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(start = 6.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
                                        verticalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = block.session.course.name,
                                            fontSize = state.prefs.courseFontSp.sp,
                                            lineHeight = (state.prefs.courseFontSp + 3f).sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = titleColor,
                                            maxLines = if (block.rowSpan >= 2) 3 else 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (state.prefs.courseTextMode == CourseTextMode.NAME_ROOM &&
                                            block.session.course.room.isNotBlank()
                                        ) {
                                            Text(
                                                text = block.session.course.room,
                                                fontSize = state.prefs.roomFontSp.sp,
                                                lineHeight = (state.prefs.roomFontSp + 2.5f).sp,
                                                color = roomColor,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // 今日实时时间指示线（柔和主题蓝/珊瑚红圆点）
                        if (todayColIdx >= 0 && nowLineY != null) {
                            val lineColor = MaterialTheme.colorScheme.primary
                            Box(
                                modifier = Modifier
                                    .offset(x = colWidth * todayColIdx, y = (nowLineY - 4.dp).coerceAtLeast(0.dp))
                                    .width(colWidth)
                                    .height(8.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(1.5.dp)
                                        .background(lineColor.copy(alpha = 0.85f)),
                                )
                                Box(
                                    modifier = Modifier
                                        .size(6.5.dp)
                                        .clip(CircleShape)
                                        .background(lineColor),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 集中实训 / 时间待定分区
        if (unplaced.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Column(
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ExpressiveSectionHeader(title = "集中实训 / 时间待定（${unplaced.size}）")
                unplaced.forEach { course ->
                    BentoCard(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onClickCourse(course) },
                    ) {
                        Text(course.name, style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(4.dp))
                        val meta = listOfNotNull(
                            course.weeks.takeIf { it.isNotEmpty() }?.let { "第 ${it.sorted().joinToString(",")} 周" },
                            course.teacher.takeIf { it.isNotBlank() },
                            course.room.takeIf { it.isNotBlank() },
                        ).joinToString(" · ")
                        Text(
                            meta.ifBlank { "时间待定" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        // 悬浮底栏会盖在页面之上，给末尾多留一段可滚动空间，最后一行课程才能完整露出。
        Spacer(Modifier.height(24.dp + LocalBottomBarOverlayPadding.current))
    }
}

@Composable
private fun TodayTimelineView(
    state: ScheduleUiState,
    nowTick: Long,
    onClickCourse: (Course) -> Unit,
) {
    val sem = state.semester ?: return
    val today = remember(nowTick) { CampusTime.todayAt(nowTick) }
    val now = remember(nowTick) { CampusTime.localTimeAt(nowTick) }
    val sessions = remember(state.courses, sem, state.activeTimeTable, today) {
        SessionExpander.sessionsOn(state.courses, sem, today, state.activeTimeTable)
    }
    val agenda = remember(sessions, now) { NextCourseResolver.agendaOfDay(sessions, now) }

    if (sessions.isEmpty()) {
        Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
            EmptyStateCard(
                icon = AppIcons.CalendarMonth,
                title = "今日无课",
                message = "今天没有排定的课程安排。",
            )
        }
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 16.dp,
            bottom = 16.dp + LocalBottomBarOverlayPadding.current,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        agenda.ongoing?.let { live ->
            item { ExpressiveSectionHeader(title = "正在进行") }
            item { SessionCard(live, highlight = true, now = now, onClick = { onClickCourse(live.course) }) }
        }
        if (agenda.upcoming.isNotEmpty()) {
            item(key = "hdr_up") { ExpressiveSectionHeader(title = "待上课程（${agenda.upcoming.size}）") }
            itemsIndexed(agenda.upcoming, key = { idx, s -> "up_${idx}_${s.course.id}_${s.sections.firstOrNull()}" }) { _, s ->
                SessionCard(s, highlight = false, now = now, onClick = { onClickCourse(s.course) })
            }
        }
        if (agenda.finished.isNotEmpty()) {
            item(key = "hdr_fin") { ExpressiveSectionHeader(title = "已结束（${agenda.finished.size}）") }
            itemsIndexed(agenda.finished, key = { idx, s -> "fin_${idx}_${s.course.id}_${s.sections.firstOrNull()}" }) { _, s ->
                SessionCard(s, highlight = false, now = now, onClick = { onClickCourse(s.course) })
            }
        }
    }
}

@Composable
private fun SessionCard(
    session: CourseSession,
    highlight: Boolean,
    now: LocalTime? = null,
    onClick: () -> Unit,
) {
    val accent = remember(session.course) { Color(CoursePalette.colorArgbFor(session.course)) }
    val progress = if (highlight && now != null && session.start != null && session.end != null) {
        val total = Duration.between(session.start, session.end).toMinutes().coerceAtLeast(1L)
        val elapsed = Duration.between(session.start, now).toMinutes().coerceIn(0L, total)
        elapsed.toFloat() / total.toFloat()
    } else {
        null
    }
    BentoCard(
        modifier = Modifier.fillMaxWidth(),
        containerColor = if (highlight) {
            accent.copy(alpha = 0.12f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        contentColor = MaterialTheme.colorScheme.onSurface,
        elevation = if (highlight) AppElevation.ControlFocused else AppElevation.Card,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(AppRadii.Pill))
                    .background(accent),
            )
            Spacer(Modifier.width(12.dp))
            if (highlight) {
                LivePulseDot(color = accent)
                Spacer(Modifier.width(6.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    session.course.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    listOf(session.course.room, session.course.teacher).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(10.dp))
            val timeLabel = listOfNotNull(
                session.start?.toString()?.take(5),
                session.end?.toString()?.take(5),
            ).joinToString("-").ifBlank { "第 ${session.sections.joinToString("-")} 节" }
            StatusPill(
                text = timeLabel,
                containerColor = accent.copy(alpha = 0.12f),
                contentColor = accent,
            )
        }
        if (progress != null) {
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(AppRadii.Pill)),
                color = accent,
                strokeCap = StrokeCap.Round,
                trackColor = accent.copy(alpha = 0.18f),
            )
        }
    }
}

@Composable
private fun GroupedListView(
    state: ScheduleUiState,
    onClickCourse: (Course) -> Unit,
) {
    val sem = state.semester ?: return
    val sessions = remember(state.courses, sem, state.selectedWeek, state.activeTimeTable) {
        SessionExpander.sessionsInWeek(state.courses, sem, state.selectedWeek, state.activeTimeTable)
    }
    val byDay = remember(sessions) { sessions.groupBy { it.day }.toSortedMap() }

    if (byDay.isEmpty()) {
        Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
            EmptyStateCard(
                icon = AppIcons.CalendarMonth,
                title = "第 ${state.selectedWeek} 周无排课",
                message = "切换周次或点右上角「+」添加课程。",
            )
        }
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 16.dp,
            bottom = 16.dp + LocalBottomBarOverlayPadding.current,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        byDay.forEach { (day, list) ->
            item(key = "hdr_$day") {
                ExpressiveSectionHeader(title = WEEKDAY_LABELS.getOrElse(day) { "周$day" })
            }
            itemsIndexed(list, key = { idx, s -> "${idx}_${s.course.id}_${s.day}_${s.sections.firstOrNull()}" }) { _, s ->
                SessionCard(s, highlight = false, onClick = { onClickCourse(s.course) })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WeekPickerBottomSheet(
    totalWeeks: Int,
    selectedWeek: Int,
    currentWeek: Int,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("快速切换周次", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (selectedWeek != currentWeek) {
                    HyperInlineAction(
                        onClick = { onPick(currentWeek) },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.primary,
                    ) {
                        Text("回到本周（第${currentWeek}周）")
                    }
                }
            }
            val rows = (1..totalWeeks).chunked(5)
            rows.forEach { rowWeeks ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    rowWeeks.forEach { w ->
                        val isSelected = w == selectedWeek
                        val isCurrent = w == currentWeek
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(AppRadii.Nested),
                            color = when {
                                isSelected -> MaterialTheme.colorScheme.primary
                                isCurrent -> MaterialTheme.colorScheme.primaryContainer
                                else -> MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            contentColor = when {
                                isSelected -> MaterialTheme.colorScheme.onPrimary
                                isCurrent -> MaterialTheme.colorScheme.onPrimaryContainer
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                            onClick = { onPick(w) },
                        ) {
                            Column(
                                modifier = Modifier.padding(vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = "$w",
                                    style = MaterialTheme.typography.titleSmall.tabular(),
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = if (isCurrent) "本周" else "周",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                    repeat(5 - rowWeeks.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CourseDetailBottomSheet(
    course: Course,
    timeTable: TimeTable?,
    onCopyRoom: (String) -> Unit,
    onEdit: () -> Unit,
    onDismiss: () -> Unit,
) {
    val swatchColor = remember(course) { Color(CoursePalette.colorArgbFor(course)) }
    val secRange = remember(course.sections) {
        val sorted = course.sections.sorted()
        when {
            sorted.isEmpty() -> "时间待定"
            sorted.size == 1 -> "第 ${sorted.first()} 节"
            else -> "第 ${sorted.first()}-${sorted.last()} 节"
        }
    }
    val clockRange = remember(course.sections, timeTable) {
        val sorted = course.sections.sorted()
        val start = sorted.firstOrNull()?.let { timeTable?.slot(it)?.start }?.takeIf { it.isNotBlank() }
        val end = sorted.lastOrNull()?.let { timeTable?.slot(it)?.end }?.takeIf { it.isNotBlank() }
        listOfNotNull(start, end).joinToString(" - ")
    }
    val dayText = WEEKDAY_LABELS.getOrElse(course.day) { "" }
    val weeksText = remember(course.weeks) { formatWeekRanges(course.weeks) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(swatchColor),
                )
                Text(
                    text = course.name,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                if (course.credit > 0f) {
                    StatusPill(
                        text = "${"%.1f".format(course.credit).removeSuffix(".0")} 学分",
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }

            BentoCard(
                modifier = Modifier.fillMaxWidth(),
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CourseDetailInfoRow(
                        icon = AppIcons.Schedule,
                        label = "上课时间",
                        value = listOf(dayText, secRange, clockRange).filter { it.isNotBlank() }.joinToString(" · "),
                    )
                    if (course.room.isNotBlank() || course.campus.isNotBlank()) {
                        val place = listOf(course.campus, course.room).filter { it.isNotBlank() }.joinToString(" ")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(modifier = Modifier.weight(1f)) {
                                CourseDetailInfoRow(
                                    icon = AppIcons.LocationOn,
                                    label = "上课地点",
                                    value = place,
                                )
                            }
                            if (course.room.isNotBlank()) {
                                MorphCopyIconButton(
                                    onCopy = { onCopyRoom(course.room) },
                                    contentDescription = "复制教室",
                                    iconSize = 18.dp,
                                )
                            }
                        }
                    }
                    if (course.teacher.isNotBlank()) {
                        CourseDetailInfoRow(
                            icon = AppIcons.PersonOutline,
                            label = "授课教师",
                            value = course.teacher,
                        )
                    }
                    if (weeksText.isNotBlank()) {
                        CourseDetailInfoRow(
                            icon = AppIcons.CalendarMonth,
                            label = "上课周次",
                            value = weeksText,
                        )
                    }
                    if (course.note.isNotBlank()) {
                        HorizontalDivider()
                        Text(
                            course.note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(onClick = onEdit, modifier = Modifier.weight(1f)) {
                    MorphIcon(AppIcons.Edit, contentDescription = null, size = 18.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("编辑课程")
                }
                HyperSecondaryButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                    Text("关闭")
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun CourseDetailInfoRow(
    icon: MorphGlyph,
    label: String,
    value: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MorphIcon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            size = 18.dp,
        )
        Column {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                value.ifBlank { "—" },
                style = MaterialTheme.typography.bodyMedium.tabular(),
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

private fun formatWeekRanges(weeks: Set<Int>): String {
    val sorted = weeks.sorted()
    if (sorted.isEmpty()) return ""
    val ranges = mutableListOf<String>()
    var start = sorted.first()
    var prev = start
    for (i in 1 until sorted.size) {
        val cur = sorted[i]
        if (cur == prev + 1) {
            prev = cur
        } else {
            ranges += if (start == prev) "$start" else "$start-$prev"
            start = cur
            prev = cur
        }
    }
    ranges += if (start == prev) "$start" else "$start-$prev"
    return "第 ${ranges.joinToString("、")} 周"
}

private fun computeNowLineOffsetDp(
    tt: TimeTable?,
    now: LocalTime,
    rows: Int,
    rowHeight: Dp,
): Dp? {
    if (tt == null || !tt.hasTimes) return null
    val slots = (1..rows).mapNotNull { idx ->
        val s = tt.slot(idx) ?: return@mapNotNull null
        val st = s.startTime ?: return@mapNotNull null
        val en = s.endTime ?: st.plusMinutes(45)
        Triple(idx, st, en)
    }
    if (slots.isEmpty()) return null
    if (now.isBefore(slots.first().second) || now.isAfter(slots.last().third)) return null

    for (i in slots.indices) {
        val (idx, st, en) = slots[i]
        if (!now.isBefore(st) && !now.isAfter(en)) {
            val total = Duration.between(st, en).toMinutes().coerceAtLeast(1L)
            val elapsed = Duration.between(st, now).toMinutes().coerceIn(0L, total)
            val frac = elapsed.toFloat() / total.toFloat()
            return rowHeight * (idx - 1 + frac)
        }
        val next = slots.getOrNull(i + 1) ?: continue
        if (now.isAfter(en) && now.isBefore(next.second)) {
            return rowHeight * idx
        }
    }
    return null
}
