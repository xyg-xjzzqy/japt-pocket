package com.japt.pocket.v2.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.countdown.CampusCountdown
import com.japt.pocket.v2.data.countdown.CountdownRepository
import com.japt.pocket.v2.data.electricity.ElectricityRepository
import com.japt.pocket.v2.data.electricity.ElectricitySnapshot
import com.japt.pocket.v2.data.portal.PortalOverviewSnapshot
import com.japt.pocket.v2.data.portal.PortalRepository
import com.japt.pocket.v2.data.prefs.UiPrefsStore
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
    /** 最近一次门户刷新是否含失败来源/旧数据；页面据此显示“数据可能不是最新”，不把旧值当新成功。 */
    val overviewStale: Boolean = false,
    /** 部分来源成功、部分来源失败（失败字段由同一账号上一次可信数据回填）。 */
    val overviewPartial: Boolean = false,
    /** 最近一次刷新失败的来源名称；与全局错误分离，便于持续提示而非一次性 toast。 */
    val overviewFailures: List<String> = emptyList(),
    val zfProfile: ZfStudentProfile? = null,
    val zfCalendar: ZfCalendarInfo? = null,
    val courseFocus: HomeCourseFocus = HomeCourseFocus(),
    val nextCountdown: CampusCountdown? = null,
    val upcomingCountdownsCount: Int = 0,
    /** 本地偏好是否已完成首次读取；未读完前不闪现已隐藏的空状态卡。 */
    val courseEmptyCardPrefsLoaded: Boolean = false,
    /** “今日无课”空状态卡最近一次被滑掉的本地日期（ISO yyyy-MM-dd）；仅当天隐藏，次日自动恢复。 */
    val courseEmptyCardDismissedDate: String? = null,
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

private data class HomeCourseUiData(
    val focus: HomeCourseFocus,
    val clockTickMillis: Long,
    val dismissedDate: String?,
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
    private val uiPrefsStore: UiPrefsStore,
) : ViewModel() {

    private val refreshStatus = MutableStateFlow(HomeRefreshStatus())
    private val clockTick = MutableStateFlow(System.currentTimeMillis())
    /** 滑动后的即时隐藏值；持久化写入是异步的，先覆盖旧偏好避免卡片回弹。 */
    private val dismissedCourseEmptyDateOverride = MutableStateFlow<String?>(null)
    private var refreshJob: Job? = null
    private var healingJob: Job? = null
    /** 每次重开刷新或退出/换号都会递增；旧协程的迟到结果/异常/finally 一律不得再写状态。 */
    private var refreshGeneration = 0L
    private var lastAutoRefreshAt = 0L
    private var lastCasVersion: Long = Long.MIN_VALUE
    private var lastCasAccountEpoch: Long? = null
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

    private val courseUiFlow = combine(
        courseFocusFlow,
        clockTick,
        uiPrefsStore.flow,
        dismissedCourseEmptyDateOverride,
    ) { focus, tick, prefs, dismissedOverride ->
        HomeCourseUiData(
            focus = focus,
            clockTickMillis = tick,
            dismissedDate = dismissedOverride ?: prefs.homeCourseEmptyDismissedDate,
        )
    }

    val state: StateFlow<HomeUiState> = combine(
        authSession.accountInfo,
        portalRepository.observeOverview(),
        zfAndCountdownFlow,
        courseUiFlow,
        refreshStatus,
    ) { account, cachedOverview, extra, courseUi, status ->
        HomeUiState(
            authReady = account.initialized,
            connectedKinds = account.connectedKinds,
            overview = status.overviewOverride ?: cachedOverview?.value ?: PortalOverviewSnapshot(),
            overviewUpdatedAt = if (status.overviewOverride != null) {
                status.overviewOverrideAt
            } else {
                cachedOverview?.updatedAtMillis ?: 0L
            },
            overviewStale = status.overviewStale,
            overviewPartial = status.overviewPartial,
            overviewFailures = status.overviewFailures,
            zfProfile = extra.zfProfile,
            zfCalendar = extra.zfCalendar,
            courseFocus = courseUi.focus,
            nextCountdown = extra.nextCountdown,
            upcomingCountdownsCount = extra.upcomingCountdownsCount,
            courseEmptyCardPrefsLoaded = true,
            courseEmptyCardDismissedDate = courseUi.dismissedDate,
            electricity = extra.electricity,
            wanxiaoCard = extra.wanxiaoCard,
            wanxiaoCardUpdatedAt = extra.wanxiaoCardUpdatedAt,
            wanxiaoCardConnected = extra.wanxiaoCardConnected,
            clockTickMillis = courseUi.clockTickMillis,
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
                authSession.casAccountEpoch,
            ) { kinds, ver, epoch -> Triple(AuthKind.CAS in kinds, ver, epoch) }
                .distinctUntilChanged()
                .collect { (connected, ver, epoch) ->
                    val change = HomeRefreshPolicy.classifyCasChange(
                        previousVersion = lastCasVersion,
                        newVersion = ver,
                        previousEpoch = lastCasAccountEpoch,
                        newEpoch = epoch,
                    )
                    lastCasVersion = ver
                    lastCasAccountEpoch = epoch
                    if (change == CasSessionChange.None) return@collect

                    // 退出/换号/重登：先作废旧代次并取消在途刷新，旧 job 的迟到结果与 finally 均无法再写状态。
                    lastAutoRefreshAt = 0L
                    healingJob?.cancel()
                    healingJob = null
                    refreshJob?.cancel()
                    refreshJob = null
                    refreshGeneration += 1L
                    refreshStatus.value = HomeRefreshStatus()
                    if (connected) {
                        val hasCached = state.value.overview.hasAnyData && change != CasSessionChange.AccountChanged
                        refreshOverview(silent = HomeRefreshPolicy.silentOnRestart(change, hasCached))
                    }
                    // 教务同步使用独立的协程与版本门闩，不随门户取消/重启而阻塞。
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

    /** 用户把“今日无课”空状态卡滑出屏幕后调用；仅记住当天，次日自动重新展示。 */
    fun dismissEmptyCourseCard() {
        val today = LocalDate.now().toString()
        dismissedCourseEmptyDateOverride.value = today
        viewModelScope.launch {
            try {
                uiPrefsStore.setHomeCourseEmptyDismissedDate(today)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // 持久化失败仍保留本次进程内的即时隐藏，不影响首页其他功能。
            }
        }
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

    /**
     * 用户主动刷新：返回本次真实刷新 Job；未登录任何来源或已有刷新在途时返回 null。
     * 下拉指示器只跟随返回的 Job，不再用 UiState.refreshing 猜测手动刷新的生命周期。
     */
    fun refreshOverview(): Job? = refreshOverview(silent = false)

    private fun refreshOverview(silent: Boolean): Job? {
        val casOk = authSession.isConnected(AuthKind.CAS)
        val wanxiaoOk = wanxiaoCardRepository.hasLoginSession()
        val elecConfigured = state.value.electricity?.config?.isConfigured == true
        if ((!casOk && !wanxiaoOk && !elecConfigured) || refreshJob?.isActive == true) return null
        if (!silent) healingJob?.cancel()
        val generation = ++refreshGeneration
        val casEpoch = authSession.currentCasAccountEpoch()
        fun isCurrent(): Boolean = HomeRefreshPolicy.canPublish(
            capturedGeneration = generation,
            currentGeneration = refreshGeneration,
            capturedEpoch = casEpoch,
            currentEpoch = authSession.currentCasAccountEpoch(),
        )
        val job = viewModelScope.launch {
            if (!silent) {
                refreshStatus.update {
                    it.copy(refreshing = true, requiresCasLogin = false, globalError = null)
                }
            }
            try {
                val wanxiaoJob = if (wanxiaoOk) {
                    launch {
                        try {
                            wanxiaoCardRepository.refreshCard()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            // 完美校园失败不影响门户/教务刷新；其自身状态由仓库与缓存 Flow 负责。
                        }
                    }
                } else {
                    null
                }
                val elecJob = if (elecConfigured) {
                    launch {
                        try {
                            electricityRepository.refresh()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            // 电费失败不影响门户刷新。
                        }
                    }
                } else {
                    null
                }
                if (casOk) {
                    val report = portalRepository.refreshOverview()
                    if (!isCurrent()) return@launch
                    wanxiaoJob?.join()
                    elecJob?.join()
                    if (!isCurrent()) return@launch
                    val hasData = report.snapshot.hasAnyData ||
                        state.value.overview.hasAnyData ||
                        state.value.wanxiaoCard != null
                    val outcome = HomeRefreshPolicy.outcomeForReport(report, hasData, silent)
                    refreshStatus.update { current ->
                        HomeRefreshPolicy.statusAfterReport(current, report, outcome)
                    }
                    if (outcome.canHeal && authSession.isConnected(AuthKind.CAS) && isCurrent()) {
                        scheduleSilentHeal(generation, casEpoch)
                    }
                } else {
                    wanxiaoJob?.join()
                    elecJob?.join()
                    if (!isCurrent()) return@launch
                    refreshStatus.update {
                        it.copy(refreshing = false, requiresCasLogin = false, globalError = null)
                    }
                }
            } catch (e: CancellationException) {
                // 仅当仍是同一代次、同一账号的当前请求（例如被外部更新的门户请求取代）时收尾；
                // 账号切换/退出后的旧 job 过不了 isCurrent，绝不写 refreshing=false 或碰新账号状态。
                if (isCurrent()) {
                    refreshStatus.update { it.copy(refreshing = false) }
                }
                throw e
            } catch (e: Throwable) {
                if (!isCurrent()) return@launch
                val hasData = state.value.overview.hasAnyData || state.value.wanxiaoCard != null
                refreshStatus.update { current ->
                    HomeRefreshPolicy.statusAfterThrowable(
                        current = current,
                        message = e.toUserMessage(),
                        hasAnyVisibleData = hasData,
                        silent = silent,
                        requiresLogin = e is AppError.ReLoginRequired,
                    )
                }
            }
        }
        refreshJob = job
        return job
    }

    private fun scheduleSilentHeal(generation: Long, casEpoch: Long) {
        healingJob?.cancel()
        healingJob = viewModelScope.launch {
            delay(SILENT_HEAL_DELAY_MS)
            val stillCurrent = HomeRefreshPolicy.canPublish(
                capturedGeneration = generation,
                currentGeneration = refreshGeneration,
                capturedEpoch = casEpoch,
                currentEpoch = authSession.currentCasAccountEpoch(),
            )
            if (stillCurrent && authSession.isConnected(AuthKind.CAS) && refreshJob?.isActive != true) {
                refreshOverview(silent = true)
            }
        }
    }

    companion object {
        private const val SILENT_HEAL_DELAY_MS = 4_000L
    }
}
