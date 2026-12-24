package com.japt.pocket.v2.feature.schedule

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.prefs.BlockBorder
import com.japt.pocket.v2.data.prefs.CourseColorMode
import com.japt.pocket.v2.data.prefs.CourseTextMode
import com.japt.pocket.v2.data.prefs.GridDensity
import com.japt.pocket.v2.data.prefs.ScheduleViewMode
import com.japt.pocket.v2.data.prefs.UiPrefs
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.data.schedule.ScheduleRepository
import com.japt.pocket.v2.data.zf.ZfSyncCoordinator
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.ScheduleDefaults
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.domain.schedule.TimeTable
import com.japt.pocket.v2.domain.schedule.TimeTableResolver
import com.japt.pocket.v2.domain.schedule.WeekCalculator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import javax.inject.Inject

data class ScheduleUiState(
    val semester: Semester? = null,
    val semesters: List<Semester> = emptyList(),
    val timeTables: List<TimeTable> = emptyList(),
    val activeTimeTable: TimeTable? = null,
    val courses: List<Course> = emptyList(),
    val selectedWeek: Int = 1,
    val currentWeek: Int = 1,
    val prefs: UiPrefs = UiPrefs(),
    val casConnected: Boolean = false,
    val zfConnected: Boolean = false,
    val syncing: Boolean = false,
    val message: String? = null,
    val requiresZfLogin: Boolean = false,
) {
    val preferredLoginKind: AuthKind
        get() = if (!casConnected && !zfConnected) AuthKind.CAS else AuthKind.ZF
}

private data class SyncState(
    val selectedWeekOverride: Int? = null,
    val syncing: Boolean = false,
    val message: String? = null,
    val requiresZfLogin: Boolean = false,
)

@HiltViewModel
class ScheduleViewModel @Inject constructor(
    private val scheduleRepository: ScheduleRepository,
    private val uiPrefsStore: UiPrefsStore,
    private val zfSyncCoordinator: ZfSyncCoordinator,
    private val authSession: AuthSessionController,
    private val clock: Clock = Clock.system(CampusTime.ZONE),
) : ViewModel() {

    private val syncState = MutableStateFlow(SyncState())

    private val coreFlow = combine(
        scheduleRepository.activeSemester,
        scheduleRepository.semesters,
        scheduleRepository.timeTables,
        scheduleRepository.activeCourses,
    ) { active, allSemesters, tables, courses ->
        Quad(active, allSemesters, tables, courses)
    }

    val state: StateFlow<ScheduleUiState> = combine(
        coreFlow,
        uiPrefsStore.flow,
        authSession.connectedKinds,
        syncState,
    ) { (active, allSemesters, tables, courses), prefs, kinds, sync ->
        val today = CampusTime.today(clock)
        val curWeek = active?.let { WeekCalculator.currentWeek(it, today) } ?: 1
        val maxWeek = (active?.totalWeeks ?: 18).coerceAtLeast(1)
        val week = (sync.selectedWeekOverride ?: curWeek).coerceIn(1, maxWeek)
        ScheduleUiState(
            semester = active,
            semesters = allSemesters,
            timeTables = tables,
            activeTimeTable = TimeTableResolver.resolve(tables, today),
            courses = courses,
            selectedWeek = week,
            currentWeek = curWeek,
            prefs = prefs,
            casConnected = AuthKind.CAS in kinds,
            zfConnected = AuthKind.ZF in kinds,
            syncing = sync.syncing,
            message = sync.message,
            requiresZfLogin = sync.requiresZfLogin,
        )
    }.flowOn(Dispatchers.Default).stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ScheduleUiState(),
    )

    private var lastSyncedZfVersion: Long = Long.MIN_VALUE
    private var lastObservedZfAccountEpoch: Long = authSession.currentZfAccountEpoch()

    init {
        viewModelScope.launch {
            runCatching { scheduleRepository.ensureBootstrap() }
        }
        viewModelScope.launch {
            combine(
                authSession.connectedKinds,
                authSession.zfSessionVersion,
                authSession.zfAccountEpoch,
                scheduleRepository.activeCourses,
            ) { kinds, ver, epoch, courses ->
                ZfAutoSyncInput(
                    connected = AuthKind.ZF in kinds,
                    version = ver,
                    accountEpoch = epoch,
                    coursesEmpty = courses.isEmpty(),
                )
            }
                .distinctUntilChanged()
                .collect { input ->
                    val accountSwitched = input.accountEpoch != lastObservedZfAccountEpoch
                    lastObservedZfAccountEpoch = input.accountEpoch
                    if (!input.connected) {
                        lastSyncedZfVersion = input.version
                        return@collect
                    }
                    val newVersion = input.version != lastSyncedZfVersion
                    val shouldAutoSync = newVersion && (
                        syncState.value.requiresZfLogin || input.coursesEmpty
                    )
                    if (shouldAutoSync) {
                        lastSyncedZfVersion = input.version
                        syncState.update { it.copy(requiresZfLogin = false) }
                        syncFromZf()
                    } else if (newVersion && !accountSwitched) {
                        // 同一账号的静默续签/重连：已有课表时维持原行为，不主动覆盖。
                        lastSyncedZfVersion = input.version
                    }
                    // 换号后代次先变、Room 清空与版本广播可能分两次到达：
                    // 此时不记下版本，等 activeCourses 真正为空且新版本已到再自动同步。
                }
        }
    }

    fun selectWeek(week: Int) {
        val maxWeek = (state.value.semester?.totalWeeks ?: 18).coerceAtLeast(1)
        syncState.update { it.copy(selectedWeekOverride = week.coerceIn(1, maxWeek)) }
    }

    fun jumpToCurrentWeek() {
        syncState.update { it.copy(selectedWeekOverride = null) }
    }

    fun setViewMode(mode: ScheduleViewMode) {
        viewModelScope.launch { uiPrefsStore.setViewMode(mode) }
    }

    fun syncFromZf() {
        if (syncState.value.syncing) return
        viewModelScope.launch {
            syncState.update { it.copy(syncing = true, message = null, requiresZfLogin = false) }
            try {
                val res = zfSyncCoordinator.syncScheduleAndCalendar(
                    preferredSemester = state.value.semester,
                )
                if (res.courseCount == 0) {
                    val emptyMessage = if (res.emptyConfirmed) {
                        "教务本学期暂无课程（已保留原有课表）"
                    } else {
                        "教务接口未返回本学期课程，已保留原有课表，可稍后重试"
                    }
                    syncState.update {
                        it.copy(syncing = false, message = emptyMessage)
                    }
                } else {
                    val calHint = if (res.calendar != null) " · 已校准官方校历" else ""
                    syncState.update {
                        it.copy(
                            syncing = false,
                            selectedWeekOverride = null,
                            message = "已同步 ${res.courseCount} 门课程$calHint",
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                syncState.update { it.copy(syncing = false, message = e.toUserMessage(), requiresZfLogin = true) }
            } catch (e: Throwable) {
                syncState.update { it.copy(syncing = false, message = e.toUserMessage()) }
            }
        }
    }

    fun saveCourse(course: Course) {
        viewModelScope.launch {
            scheduleRepository.saveCourse(course)
            syncState.update { it.copy(message = "已保存「${course.name}」") }
        }
    }

    fun deleteCourse(id: Long) {
        viewModelScope.launch {
            scheduleRepository.deleteCourse(id)
            syncState.update { it.copy(message = "已删除课程") }
        }
    }

    fun setActiveSemester(id: Long) {
        viewModelScope.launch {
            scheduleRepository.setActiveSemester(id)
            syncState.update { it.copy(selectedWeekOverride = null) }
        }
    }

    fun saveSemester(semester: Semester) {
        if (semester.startDate.isNotBlank() && TimeTable.parseDate(semester.startDate) == null) {
            syncState.update { it.copy(message = "开学日期格式无效，请使用 yyyy-MM-dd（如 2026-09-01）") }
            return
        }
        viewModelScope.launch {
            scheduleRepository.saveSemester(semester)
            syncState.update { it.copy(message = "已保存学期设置") }
        }
    }

    fun addSummerTimeTable() {
        viewModelScope.launch {
            val year = CampusTime.today(clock).year
            val summer = ScheduleDefaults.summerTimeTable().copy(
                effectiveFrom = "$year-04-08",
                effectiveTo = "$year-09-30",
            )
            scheduleRepository.saveTimeTable(summer)
            syncState.update { it.copy(message = "已添加官方夏季作息（下午 14:30）") }
        }
    }

    fun saveTimeTable(table: TimeTable) {
        viewModelScope.launch { scheduleRepository.saveTimeTable(table) }
    }

    fun setShowWeekend(v: Boolean) { viewModelScope.launch { uiPrefsStore.setShowWeekend(v) } }
    fun setDensity(v: GridDensity) { viewModelScope.launch { uiPrefsStore.setDensity(v) } }
    fun setCourseTextMode(v: CourseTextMode) { viewModelScope.launch { uiPrefsStore.setCourseTextMode(v) } }
    fun setColorMode(v: CourseColorMode) { viewModelScope.launch { uiPrefsStore.setColorMode(v) } }
    fun setBlockBorder(v: BlockBorder) { viewModelScope.launch { uiPrefsStore.setBlockBorder(v) } }

    fun consumeMessage() = syncState.update { it.copy(message = null) }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)
    private data class ZfAutoSyncInput(
        val connected: Boolean,
        val version: Long,
        val accountEpoch: Long,
        val coursesEmpty: Boolean,
    )
}
