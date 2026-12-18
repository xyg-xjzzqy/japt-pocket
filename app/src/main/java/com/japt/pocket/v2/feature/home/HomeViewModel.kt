package com.japt.pocket.v2.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.countdown.CampusCountdown
import com.japt.pocket.v2.data.countdown.CountdownRepository
import com.japt.pocket.v2.data.electricity.ElectricityRepository
import com.japt.pocket.v2.data.electricity.ElectricitySnapshot
import com.japt.pocket.v2.data.portal.PortalOverviewSnapshot
import com.japt.pocket.v2.data.portal.PortalRepository
import com.japt.pocket.v2.data.schedule.ScheduleRepository
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardRepository
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardSnapshot
import com.japt.pocket.v2.data.zf.ZfCalendarInfo
import com.japt.pocket.v2.data.zf.ZfStudentProfile
import com.japt.pocket.v2.data.zf.ZfSyncCoordinator
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.CourseSession
import com.japt.pocket.v2.domain.schedule.NextCourseResolver
import com.japt.pocket.v2.domain.schedule.SessionExpander
import com.japt.pocket.v2.domain.schedule.TimeTableResolver
import com.japt.pocket.v2.domain.schedule.WeekCalculator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import javax.inject.Inject

data class HomeCourseFocus(
    val ongoing: CourseSession? = null,
    val next: CourseSession? = null,
    val todaySessions: List<CourseSession> = emptyList(),
    val tomorrowFirst: CourseSession? = null,
    val tomorrowCount: Int = 0,
    val remainingCount: Int = 0,
    val totalTodayCount: Int = 0,
    val localWeek: Int = 0,
    val totalWeeks: Int = 18,
    val hasAnyCourseInSemester: Boolean = false,
)

data class HomeUiState(
    val authReady: Boolean = false,
    val connectedKinds: Set<AuthKind> = emptySet(),
    val overview: PortalOverviewSnapshot = PortalOverviewSnapshot(),
    val overviewUpdatedAt: Long = 0L,
    val zfProfile: ZfStudentProfile? = null,
    val zfCalendar: ZfCalendarInfo? = null,
    val courseFocus: HomeCourseFocus = HomeCourseFocus(),
    val nextCountdown: CampusCountdown? = null,
    val upcomingCountdownsCount: Int = 0,
    val electricity: ElectricitySnapshot? = null,
    val wanxiaoCard: WanxiaoCardSnapshot? = null,
    val wanxiaoCardUpdatedAt: Long = 0L,
    val wanxiaoCardConnected: Boolean = false,
    val clockTickMillis: Long = System.currentTimeMillis(),
    val refreshing: Boolean = false,
    val requiresCasLogin: Boolean = false,
    val globalError: String? = null,
) {
    val casConnected: Boolean get() = AuthKind.CAS in connectedKinds
    val zfConnected: Boolean get() = AuthKind.ZF in connectedKinds
    /** 首页校园卡指标优先展示完美校园实时总余额，未绑定完美校园时自动兜底智慧门户一卡通余额。 */
    val effectiveCardBalance: Double? get() = wanxiaoCard?.totalBalance ?: overview.cardBalance
}

private data class HomeExtraData(
    val zfProfile: ZfStudentProfile?,
    val zfCalendar: ZfCalendarInfo?,
    val nextCountdown: CampusCountdown?,
    val upcomingCountdownsCount: Int,
    val electricity: ElectricitySnapshot?,
    val wanxiaoCard: WanxiaoCardSnapshot?,
    val wanxiaoCardUpdatedAt: Long,
    val wanxiaoCardConnected: Boolean,
)

private data class RefreshStatus(
    val refreshing: Boolean = false,
    val requiresCasLogin: Boolean = false,
    val globalError: String? = null,
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val authSession: AuthSessionController,
    private val portalRepository: PortalRepository,
    private val scheduleRepository: ScheduleRepository,
    private val zfSyncCoordinator: ZfSyncCoordinator,
    private val wanxiaoCardRepository: WanxiaoCardRepository,
    countdownRepository: CountdownRepository,
    private val electricityRepository: ElectricityRepository,
) : ViewModel() {

    private val refreshStatus = MutableStateFlow(RefreshStatus())
    private val clockTick = MutableStateFlow(System.currentTimeMillis())
    private var refreshJob: Job? = null
    private var healingJob: Job? = null
    private var lastAutoRefreshAt = 0L
    private var lastCasVersion: Long = Long.MIN_VALUE
    private var lastZfVersion: Long = Long.MIN_VALUE

    private val courseFocusFlow = combine(
        scheduleRepository.activeSemester,
        scheduleRepository.activeCourses,
        scheduleRepository.timeTables,
        clockTick,
    ) { semester, courses, tables, _ ->
        if (semester == null) {
            HomeCourseFocus()
        } else {
            val today = LocalDate.now()
            val tomorrow = today.plusDays(1)
            val now = LocalTime.now()
            val ttToday = TimeTableResolver.resolve(tables, today)
            val ttTomorrow = TimeTableResolver.resolve(tables, tomorrow)
            val todaySessions = SessionExpander.sessionsOn(courses, semester, today, ttToday)
            val tomorrowSessions = SessionExpander.sessionsOn(courses, semester, tomorrow, ttTomorrow)
            val agenda = NextCourseResolver.agendaOfDay(todaySessions, now)
            HomeCourseFocus(
                ongoing = agenda.ongoing,
                next = agenda.next,
                todaySessions = todaySessions,
                tomorrowFirst = tomorrowSessions.firstOrNull(),
                tomorrowCount = tomorrowSessions.size,
                remainingCount = agenda.upcoming.size + if (agenda.ongoing != null) 1 else 0,
                totalTodayCount = agenda.total,
                localWeek = WeekCalculator.weekOf(semester, today),
                totalWeeks = semester.totalWeeks,
                hasAnyCourseInSemester = courses.isNotEmpty(),
            )
        }
    }.flowOn(Dispatchers.Default)

    private val wanxiaoCardFlow = combine(
        wanxiaoCardRepository.observeSnapshot(),
        wanxiaoCardRepository.sessionConnected,
    ) { cached, connected ->
        Triple(cached?.value, cached?.updatedAtMillis ?: 0L, connected)
    }

    private val zfAndCountdownFlow = combine(
        zfSyncCoordinator.observeProfile(),
        zfSyncCoordinator.observeCalendar(),
        countdownRepository.observeAll(),
        electricityRepository.observeSnapshot(),
        wanxiaoCardFlow,
    ) { prof, cal, countdowns, elec, card ->
        val upcoming = countdowns.filterNot { it.isPast }
        HomeExtraData(
            zfProfile = prof?.value,
            zfCalendar = cal?.value,
            nextCountdown = upcoming.firstOrNull(),
            upcomingCountdownsCount = upcoming.size,
            electricity = elec,
            wanxiaoCard = card.first,
            wanxiaoCardUpdatedAt = card.second,
            wanxiaoCardConnected = card.third,
        )
    }

    val state: StateFlow<HomeUiState> = combine(
        authSession.accountInfo,
        portalRepository.observeOverview(),
        zfAndCountdownFlow,
        combine(courseFocusFlow, clockTick) { f, t -> f to t },
        refreshStatus,
    ) { account, cachedOverview, extra, (focus, tick), status ->
        HomeUiState(
            authReady = account.initialized,
            connectedKinds = account.connectedKinds,
            overview = cachedOverview?.value ?: PortalOverviewSnapshot(),
            overviewUpdatedAt = cachedOverview?.updatedAtMillis ?: 0L,
            zfProfile = extra.zfProfile,
            zfCalendar = extra.zfCalendar,
            courseFocus = focus,
            nextCountdown = extra.nextCountdown,
            upcomingCountdownsCount = extra.upcomingCountdownsCount,
            electricity = extra.electricity,
            wanxiaoCard = extra.wanxiaoCard,
            wanxiaoCardUpdatedAt = extra.wanxiaoCardUpdatedAt,
            wanxiaoCardConnected = extra.wanxiaoCardConnected,
            clockTickMillis = tick,
            refreshing = status.refreshing,
            requiresCasLogin = status.requiresCasLogin,
            globalError = status.globalError,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HomeUiState(),
    )

    init {
        viewModelScope.launch {
            runCatching { scheduleRepository.ensureBootstrap() }
        }
        viewModelScope.launch {
            while (true) {
                delay(60_000L)
                clockTick.value = System.currentTimeMillis()
            }
        }
        viewModelScope.launch {
            combine(
                authSession.connectedKinds,
                authSession.casSessionVersion,
            ) { kinds, ver -> (AuthKind.CAS in kinds) to ver }
                .distinctUntilChanged()
                .collect { (connected, ver) ->
                    val changed = lastCasVersion != Long.MIN_VALUE && ver != lastCasVersion
                    lastCasVersion = ver
                    if (changed) {
                        lastAutoRefreshAt = 0L
                        healingJob?.cancel()
                        if (connected) {
                            refreshOverview(silent = state.value.overview.hasAnyData)
                        } else {
                            refreshStatus.value = RefreshStatus()
                        }
                    }
                }
        }
        viewModelScope.launch {
            combine(
                authSession.connectedKinds,
                authSession.zfSessionVersion,
            ) { kinds, ver -> (AuthKind.ZF in kinds) to ver }
                .distinctUntilChanged()
                .collect { (zfConnected, ver) ->
                    val shouldRun = zfConnected && ver != lastZfVersion
                    lastZfVersion = ver
                    if (shouldRun) {
                        launch { zfSyncCoordinator.autoSyncIfEmpty() }
                    }
                }
        }
    }

    fun syncClock() {
        clockTick.value = System.currentTimeMillis()
    }

    fun consumeGlobalError() {
        refreshStatus.update { it.copy(globalError = null) }
    }

    fun ensureLoaded(maxAgeMs: Long = 5 * 60_000L) {
        val casOk = authSession.isConnected(AuthKind.CAS)
        val wanxiaoOk = wanxiaoCardRepository.hasLoginSession()
        val elecConfigured = state.value.electricity?.config?.isConfigured == true
        if (!casOk && !wanxiaoOk && !elecConfigured) return
        val now = System.currentTimeMillis()
        if (refreshJob?.isActive == true) return
        val overviewAge = if (casOk) now - state.value.overviewUpdatedAt else 0L
        val cardAge = if (wanxiaoOk) now - state.value.wanxiaoCardUpdatedAt else 0L
        val stale = lastAutoRefreshAt == 0L || overviewAge > maxAgeMs || cardAge > maxAgeMs
        if (stale) {
            lastAutoRefreshAt = now
            refreshOverview(silent = state.value.overview.hasAnyData || state.value.wanxiaoCard != null || state.value.electricity?.latest != null)
        }
    }

    fun refreshOverview() = refreshOverview(silent = false)

    private fun refreshOverview(silent: Boolean) {
        val casOk = authSession.isConnected(AuthKind.CAS)
        val wanxiaoOk = wanxiaoCardRepository.hasLoginSession()
        val elecConfigured = state.value.electricity?.config?.isConfigured == true
        if ((!casOk && !wanxiaoOk && !elecConfigured) || refreshJob?.isActive == true) return
        if (!silent) healingJob?.cancel()
        refreshJob = viewModelScope.launch {
            if (!silent) {
                refreshStatus.update {
                    it.copy(refreshing = true, requiresCasLogin = false, globalError = null)
                }
            }
            try {
                val wanxiaoJob = if (wanxiaoOk) {
                    launch { runCatching { wanxiaoCardRepository.refreshCard() } }
                } else {
                    null
                }
                val elecJob = if (elecConfigured) {
                    launch { runCatching { electricityRepository.refresh() } }
                } else {
                    null
                }
                if (casOk) {
                    val report = portalRepository.refreshOverview()
                    wanxiaoJob?.join()
                    elecJob?.join()
                    val hasData = report.snapshot.hasAnyData ||
                        state.value.overview.hasAnyData ||
                        state.value.wanxiaoCard != null
                    refreshStatus.value = RefreshStatus(
                        refreshing = false,
                        requiresCasLogin = report.requiresLogin,
                        globalError = if (report.succeededCount == 0 && !hasData && !report.requiresLogin) {
                            "校园门户暂时无法连接，下拉即可重试"
                        } else {
                            null
                        },
                    )
                    if (!silent && report.failures.isNotEmpty() && !report.requiresLogin && authSession.isConnected(AuthKind.CAS)) {
                        scheduleSilentHeal()
                    }
                } else {
                    wanxiaoJob?.join()
                    elecJob?.join()
                    refreshStatus.value = RefreshStatus(refreshing = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val hasData = state.value.overview.hasAnyData || state.value.wanxiaoCard != null
                refreshStatus.value = RefreshStatus(
                    refreshing = false,
                    globalError = if (!hasData && !silent) e.toUserMessage() else null,
                )
            }
        }
    }

    private fun scheduleSilentHeal() {
        healingJob?.cancel()
        healingJob = viewModelScope.launch {
            delay(SILENT_HEAL_DELAY_MS)
            if (authSession.isConnected(AuthKind.CAS) && refreshJob?.isActive != true) {
                refreshOverview(silent = true)
            }
        }
    }

    companion object {
        private const val SILENT_HEAL_DELAY_MS = 4_000L
    }
}
