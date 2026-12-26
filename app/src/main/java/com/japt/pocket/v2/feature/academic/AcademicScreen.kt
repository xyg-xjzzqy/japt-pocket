package com.japt.pocket.v2.feature.academic

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.ExpressiveSectionHeader
import com.japt.pocket.v2.core.designsystem.FreshnessBadge
import com.japt.pocket.v2.core.designsystem.SkeletonHeroCard
import com.japt.pocket.v2.core.designsystem.SkeletonListItems
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.zf.ZfAcademicStatusSnapshot
import com.japt.pocket.v2.data.zf.ZfCalendarInfo
import com.japt.pocket.v2.data.zf.ZfEnrolledCourse
import com.japt.pocket.v2.data.zf.ZfEnrolledCoursesSnapshot
import com.japt.pocket.v2.data.zf.ZfStudentProfile
import com.japt.pocket.v2.data.zf.ZfSyncCoordinator
import com.japt.pocket.v2.domain.auth.AuthKind
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject

data class AcademicUiState(
    val casConnected: Boolean = false,
    val zfConnected: Boolean = false,
    val calendar: ZfCalendarInfo? = null,
    val profile: ZfStudentProfile? = null,
    val enrolledCourses: List<ZfEnrolledCourse> = emptyList(),
    /** null=尚未成功同步过选课名单；非 null 且 courses 为空=教务明确返回的真实空课表。 */
    val enrolledSnapshot: ZfEnrolledCoursesSnapshot? = null,
    val status: ZfAcademicStatusSnapshot? = null,
    val updatedAtMillis: Long = 0L,
    val loading: Boolean = false,
    val error: String? = null,
    val requiresZfLogin: Boolean = false,
) {
    val preferredLoginKind: AuthKind
        get() = if (!casConnected && !zfConnected) AuthKind.CAS else AuthKind.ZF

    val hasAnyCachedData: Boolean
        get() = calendar != null || profile != null || enrolledSnapshot != null || enrolledCourses.isNotEmpty() || status != null
}

private data class AcademicLoadStatus(
    val loading: Boolean = false,
    val error: String? = null,
    val requiresZfLogin: Boolean = false,
)

@HiltViewModel
class AcademicViewModel @Inject constructor(
    private val authSession: AuthSessionController,
    private val syncCoordinator: ZfSyncCoordinator,
) : ViewModel() {

    private val loadStatus = MutableStateFlow(AcademicLoadStatus())
    private var syncJob: Job? = null
    private var lastSyncedVersion: Long = Long.MIN_VALUE

    private val dataBundle = combine(
        syncCoordinator.observeCalendar(),
        syncCoordinator.observeProfile(),
        syncCoordinator.observeEnrolledCourses(),
        syncCoordinator.observeAcademicStatus(),
    ) { cal, prof, enrolled, st ->
        DataQuad(cal, prof, enrolled, st)
    }

    val state: StateFlow<AcademicUiState> = combine(
        authSession.connectedKinds,
        dataBundle,
        loadStatus,
    ) { kinds, bundle, st ->
        val latestAt = listOf(
            bundle.cal?.updatedAtMillis ?: 0L,
            bundle.prof?.updatedAtMillis ?: 0L,
            bundle.enrolled?.updatedAtMillis ?: 0L,
            bundle.status?.updatedAtMillis ?: 0L,
        ).maxOrNull() ?: 0L
        AcademicUiState(
            casConnected = AuthKind.CAS in kinds,
            zfConnected = AuthKind.ZF in kinds,
            calendar = bundle.cal?.value,
            profile = bundle.prof?.value,
            enrolledCourses = bundle.enrolled?.value?.courses.orEmpty(),
            enrolledSnapshot = bundle.enrolled?.value,
            status = bundle.status?.value,
            updatedAtMillis = latestAt,
            loading = st.loading,
            error = st.error,
            requiresZfLogin = st.requiresZfLogin,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AcademicUiState(
            casConnected = authSession.isConnected(AuthKind.CAS),
            zfConnected = authSession.isConnected(AuthKind.ZF),
        ),
    )

    init {
        viewModelScope.launch {
            combine(
                authSession.connectedKinds,
                authSession.zfSessionVersion,
            ) { kinds, ver -> (AuthKind.ZF in kinds) to ver }
                .distinctUntilChanged()
                .collect { (connected, ver) ->
                    if (connected && loadStatus.value.requiresZfLogin) {
                        loadStatus.update { it.copy(requiresZfLogin = false, error = null) }
                    }
                    // 只在已连接且会话版本变化时同步；未连接时不要把版本“消费”掉，避免重新登录后不自动刷新。
                    if (connected && ver != lastSyncedVersion) {
                        val isInitial = lastSyncedVersion == Long.MIN_VALUE
                        lastSyncedVersion = ver
                        if (isInitial) delay(220L)
                        refresh()
                    }
                }
        }
    }

    /** 返回本次真实同步 Job；教务未连接或已有同步在途时返回 null，不触发空转指示器。 */
    fun refresh(): Job? {
        if (!authSession.isConnected(AuthKind.ZF)) {
            loadStatus.value = AcademicLoadStatus(
                loading = false,
                error = "请先连接校园账号以同步官方校历、本学期选课与学籍档案。",
                requiresZfLogin = true,
            )
            return null
        }
        if (syncJob?.isActive == true) return null
        val job = viewModelScope.launch {
            loadStatus.value = AcademicLoadStatus(loading = true)
            try {
                syncCoordinator.refreshAcademicOnly()
                loadStatus.value = AcademicLoadStatus(loading = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                loadStatus.value = AcademicLoadStatus(
                    loading = false,
                    error = e.toUserMessage(),
                    requiresZfLogin = true,
                )
            } catch (e: Throwable) {
                loadStatus.value = AcademicLoadStatus(
                    loading = false,
                    error = e.toUserMessage(),
                )
            }
        }
        syncJob = job
        return job
    }

    private data class DataQuad<A, B, C, D>(val cal: A, val prof: B, val enrolled: C, val status: D)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AcademicScreen(
    onBack: () -> Unit,
    onOpenLogin: (AuthKind) -> Unit,
    viewModel: AcademicViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    val reduceMotion = rememberReduceMotion()

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        topBar = {
            TopAppBar(
                title = { Text("校历与学业") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        MorphIcon(AppIcons.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            PrimaryTabRow(selectedTabIndex = tabIndex) {
                listOf("官方校历", "本期选课", "学籍与状态").forEachIndexed { idx, label ->
                    Tab(
                        selected = tabIndex == idx,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            tabIndex = idx
                        },
                        text = { Text(label) },
                    )
                }
            }

            HyperPullToRefreshBox(
                onRefreshJob = { viewModel.refresh() },
                enabled = state.zfConnected,
                modifier = Modifier.weight(1f),
            ) {
                if (!state.zfConnected && !state.hasAnyCachedData) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                    ) {
                        item(key = "unauth") {
                            EmptyStateCard(
                                icon = AppIcons.CalendarMonth,
                                title = "登录校园账号",
                                message = "登录后可查看校历、选课、学籍信息和评教状态。",
                                actionLabel = if (!state.casConnected) "登录校园账号" else "登录教务系统",
                                onAction = { onOpenLogin(state.preferredLoginKind) },
                            )
                        }
                    }
                } else {
                    AnimatedContent(
                        targetState = tabIndex,
                        transitionSpec = {
                            fadeIn(
                                animationSpec = if (reduceMotion) snap<Float>() else AppMotion.enterSpec<Float>(),
                            ) togetherWith fadeOut(
                                animationSpec = if (reduceMotion) snap<Float>() else AppMotion.exitSpec<Float>(),
                            )
                        },
                        label = "academic_tab",
                    ) { activeTab ->
                        when (activeTab) {
                            0 -> CalendarTab(
                                state = state,
                                onOpenLogin = onOpenLogin,
                                onRefresh = { viewModel.refresh() },
                            )
                            1 -> EnrolledCoursesTab(
                                state = state,
                                onOpenLogin = onOpenLogin,
                                onRefresh = { viewModel.refresh() },
                            )
                            else -> ProfileAndStatusTab(
                                state = state,
                                onOpenLogin = onOpenLogin,
                                onRefresh = { viewModel.refresh() },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarTab(
    state: AcademicUiState,
    onOpenLogin: (AuthKind) -> Unit,
    onRefresh: () -> Unit,
) {
    var showAllWeeks by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (!state.error.isNullOrBlank()) {
            item(key = "cal_err") {
                AcademicErrorCard(state = state, onOpenLogin = onOpenLogin, onRefresh = onRefresh)
            }
        }

        val cal = state.calendar
        if (state.loading && cal == null) {
            item(key = "cal_skel_h") { SkeletonHeroCard() }
            item(key = "cal_skel_l") { SkeletonListItems(count = 4) }
        } else if (cal == null) {
            item(key = "cal_empty") {
                EmptyStateCard(
                    icon = AppIcons.CalendarMonth,
                    title = "暂未获取到校历",
                    message = "下拉刷新或点击下方按钮同步本学期教学周历。",
                    actionLabel = "同步校历",
                    onAction = onRefresh,
                )
            }
        } else {
            item(key = "calendar_hero") {
                CalendarHeroCard(calendar = cal, updatedAtMillis = state.updatedAtMillis)
            }
            item(key = "calendar_weeks_hdr") {
                ExpressiveSectionHeader(
                    title = "学期教学周历",
                    trailing = {
                        TextButton(onClick = { showAllWeeks = !showAllWeeks }) {
                            Text(if (showAllWeeks) "只看近期" else "全部 ${cal.totalWeeks} 周")
                            MorphIcon(
                                icon = if (showAllWeeks) AppIcons.ExpandLess else AppIcons.ExpandMore,
                                contentDescription = null,
                                size = 18.dp,
                            )
                        }
                    },
                )
            }
            item(key = "calendar_weeks_list") {
                SemesterWeeksCard(calendar = cal, showAll = showAllWeeks)
            }
        }
        item(key = "cal_pad") { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun EnrolledCoursesTab(
    state: AcademicUiState,
    onOpenLogin: (AuthKind) -> Unit,
    onRefresh: () -> Unit,
) {
    var selectedCategory by rememberSaveable { mutableStateOf("") }
    val categories = remember(state.enrolledCourses) {
        state.enrolledCourses.map { it.category }.filter { it.isNotBlank() }.distinct()
    }
    val visibleCourses = remember(state.enrolledCourses, selectedCategory) {
        if (selectedCategory.isBlank()) state.enrolledCourses else state.enrolledCourses.filter { it.category == selectedCategory }
    }
    val totalCredits = remember(visibleCourses) {
        Math.round(visibleCourses.sumOf { it.creditValue } * 10.0) / 10.0
    }
    val reduceMotion = rememberReduceMotion()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!state.error.isNullOrBlank()) {
            item(key = "enr_err") {
                AcademicErrorCard(state = state, onOpenLogin = onOpenLogin, onRefresh = onRefresh)
            }
        }

        if (state.loading && state.enrolledCourses.isEmpty()) {
            item(key = "enr_skel") { SkeletonListItems(count = 5) }
        } else if (state.enrolledCourses.isEmpty()) {
            item(key = "enr_empty") {
                val syncedEmpty = state.enrolledSnapshot != null
                EmptyStateCard(
                    icon = AppIcons.MenuBook,
                    title = if (syncedEmpty) "暂无本学期选课记录" else "尚未同步选课名单",
                    message = if (syncedEmpty) {
                        "教务已明确返回空课表；可下拉刷新重试或稍后再查看。"
                    } else {
                        "当前没有可用的选课缓存，下拉刷新或点击下方按钮同步已选课程与学分。"
                    },
                    actionLabel = "同步选课",
                    onAction = onRefresh,
                )
            }
        } else {
            item(key = "enr_summary") {
                BentoCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "本学期已选 ${visibleCourses.size} 门课程",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "共 ${totalCredits} 学分",
                                style = MaterialTheme.typography.bodySmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        FreshnessBadge(updatedAtMillis = state.updatedAtMillis)
                    }
                }
            }

            if (categories.size > 1) {
                item(key = "enr_cats") {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = selectedCategory.isBlank(),
                            onClick = { selectedCategory = "" },
                            label = { Text("全部 (${state.enrolledCourses.size})") },
                        )
                        categories.forEach { cat ->
                            FilterChip(
                                selected = selectedCategory == cat,
                                onClick = { selectedCategory = if (selectedCategory == cat) "" else cat },
                                label = { Text(cat) },
                            )
                        }
                    }
                }
            }

            itemsIndexed(
                items = visibleCourses,
                key = { idx, c -> "${idx}_${c.courseCode}_${c.courseName}" },
            ) { _, course ->
                // 选课条目：入场常规 300ms，排序/移位落位使用 AppMotion.settleSpec；系统“移除动画”时全部关闭。
                val itemMotion = if (reduceMotion) {
                    Modifier
                } else {
                    Modifier.animateItem(
                        fadeInSpec = AppMotion.enterSpec<Float>(),
                        placementSpec = AppMotion.settleSpec<IntOffset>(),
                        fadeOutSpec = AppMotion.exitSpec<Float>(),
                    )
                }
                BentoCard(modifier = Modifier.fillMaxWidth().then(itemMotion)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = course.courseName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            val sub = listOf(course.teacher, course.college, course.courseCode)
                                .filter { it.isNotBlank() }
                                .joinToString(" · ")
                            if (sub.isNotBlank()) {
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = sub,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (course.credit.isNotBlank()) {
                            StatusPill(
                                text = "${course.credit} 学分",
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }

                    if (course.category.isNotBlank() || course.isRetake) {
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (course.category.isNotBlank()) {
                                StatusPill(
                                    text = course.category,
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (course.isRetake) {
                                StatusPill(
                                    text = "重修",
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        }
                    }

                    if (course.scheduleText.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = formatCourseScheduleText(course.scheduleText),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (course.locationText.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "地点：${course.locationText}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }

        item(key = "enr_pad") { Spacer(Modifier.height(16.dp)) }
    }
}

/**
 * 仅给“星期X”内部加 U+2060 WORD JOINER，避免换行把“星期五”拆成“星 / 期五”。
 * 不删改任何可见文字、节次、周次或分隔符；周末的“六/日/天”同样处理。
 */
internal fun formatCourseScheduleText(raw: String): String {
    if (raw.isEmpty() || raw.indexOf('星') < 0) return raw
    val out = StringBuilder(raw.length + 8)
    for (i in raw.indices) {
        val c = raw[i]
        out.append(c)
        if (i == raw.lastIndex) continue
        val next = raw[i + 1]
        if (c == '星' && next == '期' && i + 2 <= raw.lastIndex && raw[i + 2] in "一二三四五六日天") {
            out.append('\u2060')
        } else if (c == '期' && next in "一二三四五六日天") {
            out.append('\u2060')
        }
    }
    return out.toString()
}

@Composable
private fun ProfileAndStatusTab(
    state: AcademicUiState,
    onOpenLogin: (AuthKind) -> Unit,
    onRefresh: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (!state.error.isNullOrBlank()) {
            item(key = "prof_err") {
                AcademicErrorCard(state = state, onOpenLogin = onOpenLogin, onRefresh = onRefresh)
            }
        }

        if (state.loading && state.profile == null && state.status == null) {
            item(key = "prof_skel") { SkeletonListItems(count = 4) }
        } else {
            state.profile?.takeIf { it.hasAcademicInfo }?.let { prof ->
                item(key = "profile_hdr") { ExpressiveSectionHeader(title = "个人学籍档案") }
                item(key = "profile_card") { AcademicProfileCard(profile = prof) }
            }

            item(key = "status_hdr") { ExpressiveSectionHeader(title = "教务实时状态") }
            item(key = "status_grid") {
                val st = state.status
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    BentoCard(
                        modifier = Modifier.weight(1f),
                        containerColor = if ((st?.warningCount ?: 0) > 0) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                    ) {
                        MorphIcon(
                            icon = if ((st?.warningCount ?: 0) > 0) AppIcons.Warning else AppIcons.CheckCircle,
                            contentDescription = null,
                            tint = if ((st?.warningCount ?: 0) > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            size = 22.dp,
                            active = true,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("学业预警", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = when {
                                st == null || !st.warningChecked -> "下拉刷新核查"
                                st.warningCount == 0 -> "状态正常，无预警"
                                else -> "发现 ${st.warningCount} 条预警"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    BentoCard(
                        modifier = Modifier.weight(1f),
                        containerColor = if ((st?.evalPendingCount ?: 0) > 0) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                    ) {
                        MorphIcon(
                            icon = AppIcons.RateReview,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            size = 22.dp,
                            active = (st?.evalPendingCount ?: 0) > 0,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("学生评教", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = when {
                                st == null || !st.evalChecked -> "下拉刷新核查"
                                st.evalPendingCount == 0 -> "当前无待评教任务"
                                else -> "有 ${st.evalPendingCount} 门待评教"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            val warnings = state.status?.warnings.orEmpty()
            if (warnings.isNotEmpty()) {
                item(key = "warn_list") {
                    BentoCard(
                        modifier = Modifier.fillMaxWidth(),
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ) {
                        Text("学业预警详情", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        warnings.forEach { w ->
                            Text("• $w", style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(4.dp))
                        }
                    }
                }
            }
        }

        item(key = "prof_pad") { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun AcademicErrorCard(
    state: AcademicUiState,
    onOpenLogin: (AuthKind) -> Unit,
    onRefresh: () -> Unit,
) {
    ErrorStateCard(
        title = if (state.requiresZfLogin) "教务会话需要重新连接" else "同步未完成",
        message = state.error.orEmpty(),
        primaryLabel = if (state.requiresZfLogin) "重新连接" else "重试",
        onPrimary = {
            if (state.requiresZfLogin) onOpenLogin(state.preferredLoginKind) else onRefresh()
        },
    )
}

@Composable
private fun CalendarHeroCard(
    calendar: ZfCalendarInfo,
    updatedAtMillis: Long,
) {
    val today = remember { LocalDate.now() }
    val curWeek = remember(calendar, today) { calendar.currentWeek(today) }
    val daysLeft = remember(calendar, today) { calendar.daysUntilEnd(today) }
    val progress = (curWeek.toFloat() / calendar.totalWeeks.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)

    PrecisionSurface(
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(AppRadii.Control),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MorphIcon(AppIcons.CalendarMonth, contentDescription = null, size = 18.dp, active = true)
                    }
                }
                Spacer(Modifier.width(10.dp))
                // 更新时间单独放在标题下一行，避免挤占学期标题导致“期”字孤行。
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = calendar.termLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    FreshnessBadge(updatedAtMillis = updatedAtMillis)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row {
                Text(
                    text = "第 $curWeek 周",
                    style = MaterialTheme.typography.displaySmall.tabular(),
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.alignByBaseline(),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "/ 共 ${calendar.totalWeeks} 周",
                    style = MaterialTheme.typography.titleMedium.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.alignByBaseline(),
                )
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(AppRadii.Pill)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.primaryContainer,
                strokeCap = StrokeCap.Round,
            )
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = buildString {
                        append("开学 ${calendar.startDate}")
                        if (calendar.endDate.isNotBlank()) append(" · 结课 ${calendar.endDate}")
                    },
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                daysLeft?.let { d ->
                    StatusPill(
                        text = when {
                            d > 0 -> "距结课 ${d} 天"
                            d == 0L -> "今日结课"
                            else -> "本学期已结课"
                        },
                        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun SemesterWeeksCard(
    calendar: ZfCalendarInfo,
    showAll: Boolean,
) {
    val today = remember { LocalDate.now() }
    val curWeek = remember(calendar, today) { calendar.currentWeek(today) }
    val fmt = remember { DateTimeFormatter.ofPattern("MM/dd") }
    val classDateSet = remember(calendar.classDates) { calendar.classDates.toSet() }
    val weeks = remember(calendar.totalWeeks, curWeek, showAll) {
        val total = calendar.totalWeeks.coerceAtLeast(1)
        if (showAll) {
            (1..total).toList()
        } else {
            val lo = (curWeek - 1).coerceAtLeast(1)
            val hi = (curWeek + 3).coerceAtMost(total)
            (lo..hi).toList()
        }
    }

    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            weeks.forEach { week ->
                val range = calendar.weekDateRange(week)
                val isCurrent = week == curWeek
                val classDaysInWeek = if (range != null && classDateSet.isNotEmpty()) {
                    (0L..6L).count { offset -> range.first.plusDays(offset).toString() in classDateSet }
                } else {
                    0
                }
                Surface(
                    shape = RoundedCornerShape(AppRadii.Nested),
                    color = if (isCurrent) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f)
                    },
                    contentColor = if (isCurrent) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "第 $week 周",
                            style = MaterialTheme.typography.titleSmall.tabular(),
                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                            modifier = Modifier.width(68.dp),
                        )
                        Text(
                            text = range?.let { "${it.first.format(fmt)} – ${it.second.format(fmt)}" } ?: "—",
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            modifier = Modifier.weight(1f),
                        )
                        if (isCurrent) {
                            StatusPill(
                                text = "本周",
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else if (classDaysInWeek > 0) {
                            Text(
                                text = "${classDaysInWeek} 天有课",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AcademicProfileCard(profile: ZfStudentProfile) {
    val items = remember(profile) {
        listOf(
            "学院" to profile.college,
            "专业" to profile.major,
            "班级" to profile.className,
            "年级" to profile.grade.takeIf { it.isNotBlank() }?.let { "${it}级" }.orEmpty(),
            "学历层次" to profile.educationLevel,
            "学制" to profile.studyYears.takeIf { it.isNotBlank() }?.let { "${it}年" }.orEmpty(),
            "学籍状态" to profile.status,
            "入学日期" to profile.enrollmentDate,
        ).filter { it.second.isNotBlank() }
    }

    BentoCard(
        modifier = Modifier.fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MorphIcon(
                AppIcons.School,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                size = 20.dp,
                active = true,
            )
            Text(
                text = listOf(profile.name, profile.studentId)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                    .ifBlank { "在校学生" },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            if (profile.status.isNotBlank()) {
                StatusPill(
                    text = profile.status,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
        if (items.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        pair.forEach { (label, value) ->
                            Surface(
                                shape = RoundedCornerShape(AppRadii.Nested),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f),
                                modifier = Modifier.weight(1f),
                            ) {
                                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = value,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
