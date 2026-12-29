package com.japt.pocket.v2.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.SyncFailureCategory
import com.japt.pocket.v2.core.error.SyncFailureInfo
import com.japt.pocket.v2.core.error.classifySyncFailure
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.countdown.CampusCountdown
import com.japt.pocket.v2.data.countdown.CountdownRepository
import com.japt.pocket.v2.data.electricity.ElectricityRepository
import com.japt.pocket.v2.data.electricity.ElectricitySnapshot
import com.japt.pocket.v2.data.portal.PortalOverviewSnapshot
import com.japt.pocket.v2.data.portal.PortalRepository
import com.japt.pocket.v2.data.prefs.HomeLayoutEditCoordinator
import com.japt.pocket.v2.data.prefs.NetworkStatusChecker
import com.japt.pocket.v2.data.prefs.SyncRefreshStrategy
import com.japt.pocket.v2.data.prefs.UiPrefs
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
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
    val syncFailureCategory: SyncFailureCategory? = null,
    val isOffline: Boolean = false,
    val zfDegradedInfo: SyncFailureInfo? = null,
    val syncRefreshStrategy: SyncRefreshStrategy = SyncRefreshStrategy.AUTO_SMART,
    val backgroundSyncEnabled: Boolean = true,
    val campusCardModuleEnabled: Boolean = true,
    val zfProfile: ZfStudentProfile? = null,
    val zfCalendar: ZfCalendarInfo? = null,
    val courseFocus: HomeCourseFocus = HomeCourseFocus(),
    val nextCountdown: CampusCountdown? = null,
    val upcomingCountdownsCount: Int = 0,
    /** 本地偏好是否已完成首次读取；未读完前不闪现已隐藏的空状态卡。 */
    val courseEmptyCardPrefsLoaded: Boolean = false,
    /** “今日无课”空状态卡最近一次被滑掉的本地日期（ISO yyyy-MM-dd）；仅当天隐藏，次日自动恢复。 */
    val courseEmptyCardDismissedDate: String? = null,
    /** 首页 Hero 下方两排快捷入口；始终为八个不重复的已知功能，收起时只展示第一排。 */
    val quickActions: List<HomeQuickAction> = HomeQuickActions.default,
    /** 是否展开第二排；默认收起，进入编辑模式时始终展开，退出后恢复该偏好。 */
    val quickActionsExpanded: Boolean = false,
    /** 首页卡片区块的完整顺序与隐藏项，修改后立即生效并异步落盘。 */
    val homeLayout: HomeLayout = HomeLayout(),
    /** 是否由“主题与导航”进入首页布局编辑模式。 */
    val editingHomeLayout: Boolean = false,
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
    val quickActions: List<HomeQuickAction>,
)

private data class HomeLayoutUiData(
    val layout: HomeLayout,
    val editing: Boolean,
    val quickActionsExpanded: Boolean,
    val syncRefreshStrategy: SyncRefreshStrategy,
    val backgroundSyncEnabled: Boolean,
    val campusCardModuleEnabled: Boolean,
)

private data class HomePresentationUiData(
    val course: HomeCourseUiData,
    val layout: HomeLayoutUiData,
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
    private val homeLayoutEditCoordinator: HomeLayoutEditCoordinator,
    private val networkStatusChecker: NetworkStatusChecker,
    private val clock: Clock = Clock.system(CampusTime.ZONE),
) : ViewModel() {

    private val refreshStatus = MutableStateFlow(HomeRefreshStatus())
    private val clockTick = MutableStateFlow(clock.millis())
    /** 滑动后的即时隐藏值；持久化写入是异步的，先覆盖旧偏好避免卡片回弹。 */
    private val dismissedCourseEmptyDateOverride = MutableStateFlow<String?>(null)
    /** 替换快捷入口后的即时值；写入失败时回落为本地已保存的配置。 */
    private val quickActionsOverride = MutableStateFlow<List<HomeQuickAction>?>(null)
    private val quickActionsSaveMutex = Mutex()
    /** 展开状态切换后的即时值，避免等待 DataStore 落盘造成按钮回弹。 */
    private val quickActionsExpandedOverride = MutableStateFlow<Boolean?>(null)
    private val quickActionsExpandedSaveMutex = Mutex()
    /** 拖动/显隐后的即时布局；先覆盖旧偏好避免回弹，持久化失败时再回落。 */
    private val homeLayoutOverride = MutableStateFlow<HomeLayout?>(null)
    private val homeLayoutSaveMutex = Mutex()
    private var refreshJob: Job? = null
    private var healingJob: Job? = null
    /** 每次重开刷新或退出/换号都会递增；旧协程的迟到结果/异常/finally 一律不得再写状态。 */
    private var refreshGeneration = 0L
    private var lastAutoRefreshAt = 0L
    private var lastCasVersion: Long = Long.MIN_VALUE
    private var lastCasAccountEpoch: Long? = null
    private var lastZfVersion: Long = Long.MIN_VALUE

    private data class DailySessionsCache(
        val today: java.time.LocalDate? = null,
        val todaySessions: List<CourseSession> = emptyList(),
        val tomorrowSessions: List<CourseSession> = emptyList(),
        val localWeek: Int = 0,
        val totalWeeks: Int = 18,
        val hasAnyCourseInSemester: Boolean = false,
    )

    private val currentDayFlow = clockTick
        .map { CampusTime.todayAt(it) }
        .distinctUntilChanged()

    /** 仅当学期、课表、作息或自然日变化时重算今日/明日课表；每分钟时钟推进不再重复展开全学期课程。 */
    private val dailySessionsFlow = combine(
        scheduleRepository.activeSemester,
        scheduleRepository.activeCourses,
        scheduleRepository.timeTables,
        currentDayFlow,
    ) { semester, courses, tables, today ->
        if (semester == null) {
            DailySessionsCache()
        } else {
            val tomorrow = today.plusDays(1)
            val ttToday = TimeTableResolver.resolve(tables, today)
            val ttTomorrow = TimeTableResolver.resolve(tables, tomorrow)
            DailySessionsCache(
                today = today,
                todaySessions = SessionExpander.sessionsOn(courses, semester, today, ttToday),
                tomorrowSessions = SessionExpander.sessionsOn(courses, semester, tomorrow, ttTomorrow),
                localWeek = WeekCalculator.weekOf(semester, today),
                totalWeeks = semester.totalWeeks,
                hasAnyCourseInSemester = courses.isNotEmpty(),
            )
        }
    }.flowOn(Dispatchers.Default)

    private val courseFocusFlow = combine(
        dailySessionsFlow,
        clockTick,
    ) { daily, tickMillis ->
        if (daily.today == null) {
            HomeCourseFocus()
        } else {
            val now = CampusTime.localTimeAt(tickMillis)
            val agenda = NextCourseResolver.agendaOfDay(daily.todaySessions, now)
            HomeCourseFocus(
                ongoing = agenda.ongoing,
                next = agenda.next,
                todaySessions = daily.todaySessions,
                tomorrowFirst = daily.tomorrowSessions.firstOrNull(),
                tomorrowCount = daily.tomorrowSessions.size,
                remainingCount = agenda.upcoming.size + if (agenda.ongoing != null) 1 else 0,
                totalTodayCount = agenda.total,
                localWeek = daily.localWeek,
                totalWeeks = daily.totalWeeks,
                hasAnyCourseInSemester = daily.hasAnyCourseInSemester,
            )
        }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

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

    /** 仅提取首页真正关心的偏好子集并去重，合并单一 uiPrefsStore.flow 订阅，避免无关设置变更触发重复解码。 */
    private data class HomeRelevantPrefs(
        val dismissedDate: String?,
        val quickActionIds: String?,
        val quickActionsExpanded: Boolean,
        val layoutOrder: String?,
        val layoutHidden: String?,
        val syncRefreshStrategy: SyncRefreshStrategy,
        val backgroundSyncEnabled: Boolean,
        val campusCardModuleEnabled: Boolean,
    )

    private val homeRelevantPrefsFlow = uiPrefsStore.flow
        .map { p ->
            HomeRelevantPrefs(
                dismissedDate = p.homeCourseEmptyDismissedDate,
                quickActionIds = p.homeQuickActionIds,
                quickActionsExpanded = p.homeQuickActionsExpanded,
                layoutOrder = p.homeLayoutOrder,
                layoutHidden = p.homeLayoutHidden,
                syncRefreshStrategy = p.syncRefreshStrategy,
                backgroundSyncEnabled = p.backgroundSyncEnabled,
                campusCardModuleEnabled = p.campusCardModuleEnabled,
            )
        }
        .distinctUntilChanged()

    private val homeOverridesFlow = combine(
        dismissedCourseEmptyDateOverride,
        quickActionsOverride,
        homeLayoutOverride,
        homeLayoutEditCoordinator.editing,
        quickActionsExpandedOverride,
    ) { dismissed, quick, layout, editing, expanded ->
        HomeUiOverrides(dismissed, quick, layout, editing, expanded)
    }

    private data class HomeUiOverrides(
        val dismissedDate: String?,
        val quickActions: List<HomeQuickAction>?,
        val layout: HomeLayout?,
        val editing: Boolean,
        val quickActionsExpanded: Boolean?,
    )

    private val presentationUiFlow = combine(
        courseFocusFlow,
        clockTick,
        homeRelevantPrefsFlow,
        homeOverridesFlow,
    ) { focus, tick, prefs, overrides ->
        val courseUi = HomeCourseUiData(
            focus = focus,
            clockTickMillis = tick,
            dismissedDate = overrides.dismissedDate ?: prefs.dismissedDate,
            quickActions = overrides.quickActions ?: HomeQuickActions.decode(prefs.quickActionIds),
        )
        val layoutUi = HomeLayoutUiData(
            layout = overrides.layout ?: HomeLayout.decode(prefs.layoutOrder, prefs.layoutHidden),
            editing = overrides.editing,
            quickActionsExpanded = overrides.quickActionsExpanded ?: prefs.quickActionsExpanded,
            syncRefreshStrategy = prefs.syncRefreshStrategy,
            backgroundSyncEnabled = prefs.backgroundSyncEnabled,
            campusCardModuleEnabled = prefs.campusCardModuleEnabled,
        )
        HomePresentationUiData(courseUi, layoutUi)
    }

    val state: StateFlow<HomeUiState> = combine(
        authSession.accountInfo,
        portalRepository.observeOverview(),
        zfAndCountdownFlow,
        presentationUiFlow,
        refreshStatus,
    ) { account, cachedOverview, extra, presentation, status ->
        val courseUi = presentation.course
        val layoutUi = presentation.layout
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
            syncFailureCategory = status.failureCategory,
            isOffline = status.isOffline,
            zfDegradedInfo = status.zfDegradedInfo,
            syncRefreshStrategy = layoutUi.syncRefreshStrategy,
            backgroundSyncEnabled = layoutUi.backgroundSyncEnabled,
            campusCardModuleEnabled = layoutUi.campusCardModuleEnabled,
            zfProfile = extra.zfProfile,
            zfCalendar = extra.zfCalendar,
            courseFocus = courseUi.focus,
            nextCountdown = extra.nextCountdown,
            upcomingCountdownsCount = extra.upcomingCountdownsCount,
            courseEmptyCardPrefsLoaded = true,
            courseEmptyCardDismissedDate = courseUi.dismissedDate,
            quickActions = courseUi.quickActions,
            quickActionsExpanded = layoutUi.quickActionsExpanded,
            homeLayout = layoutUi.layout,
            editingHomeLayout = layoutUi.editing,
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
            // 完美校园会话改为在 IO 上恢复；恢复完成或新登录后，再按既有新鲜度策略加载首页卡片。
            wanxiaoCardRepository.sessionConnected
                .collect { connected -> if (connected) ensureLoaded() }
        }
        viewModelScope.launch {
            while (true) {
                delay(60_000L)
                clockTick.value = clock.millis()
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
                        launch {
                            runCatching { zfSyncCoordinator.autoSyncIfEmpty() }
                                .onSuccess {
                                    refreshStatus.update { it.copy(zfDegradedInfo = null) }
                                }
                                .onFailure { err ->
                                    if (err is CancellationException) throw err
                                    refreshStatus.update { it.copy(zfDegradedInfo = err.classifySyncFailure()) }
                                }
                        }
                    }
                }
        }
    }

    fun syncClock() {
        clockTick.value = clock.millis()
    }

    fun consumeGlobalError() {
        refreshStatus.update { it.copy(globalError = null) }
    }

    /** 用户把“今日无课”空状态卡滑出屏幕后调用；仅记住当天，次日自动重新展示。 */
    fun dismissEmptyCourseCard() {
        val today = CampusTime.today(clock).toString()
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

    /** 将首页第 [index] 个快捷入口替换为 [action]；已存在于其他位置时两者互换。 */
    fun replaceQuickAction(index: Int, action: HomeQuickAction) {
        // 连续编辑时优先基于尚未合流到 UI state 的即时值，避免第二次替换覆盖第一次。
        val current = quickActionsOverride.value ?: state.value.quickActions
        val updated = HomeQuickActions.replace(current, index, action)
        if (updated == current) return
        quickActionsOverride.value = updated
        viewModelScope.launch {
            quickActionsSaveMutex.withLock {
                // 连续替换时总是落盘锁定瞬间的最新布局，避免较早的写入覆盖较新的选择。
                val latest = quickActionsOverride.value ?: return@withLock
                try {
                    uiPrefsStore.setHomeQuickActionIds(HomeQuickActions.encode(latest))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // 本次写入失败时恢复为持久化值，避免界面展示未真正保存的布局。
                    if (quickActionsOverride.value == latest) quickActionsOverride.value = null
                }
            }
        }
    }

    /** 展开或收起首页快捷入口第二排；只改变展示状态，不影响已保存的八个入口。 */
    fun setQuickActionsExpanded(expanded: Boolean) {
        val current = quickActionsExpandedOverride.value ?: state.value.quickActionsExpanded
        if (current == expanded) return
        quickActionsExpandedOverride.value = expanded
        viewModelScope.launch {
            quickActionsExpandedSaveMutex.withLock {
                val latest = quickActionsExpandedOverride.value ?: return@withLock
                try {
                    uiPrefsStore.setHomeQuickActionsExpanded(latest)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // 写入失败时回落到已保存状态，不在界面保留无法持久化的假状态。
                    if (quickActionsExpandedOverride.value == latest) {
                        quickActionsExpandedOverride.value = null
                    }
                }
            }
        }
    }

    fun startHomeLayoutEditing() {
        homeLayoutEditCoordinator.begin()
    }

    fun finishHomeLayoutEditing() {
        homeLayoutEditCoordinator.finish()
    }

    fun moveHomeSection(section: HomeSection, toIndex: Int) {
        updateHomeLayout { it.move(section, toIndex) }
    }

    fun toggleHomeSectionVisibility(section: HomeSection) {
        updateHomeLayout { it.toggleHidden(section) }
    }

    fun resetHomeLayout() {
        updateHomeLayout { HomeLayout() }
    }

    private fun updateHomeLayout(transform: (HomeLayout) -> HomeLayout) {
        val current = homeLayoutOverride.value ?: state.value.homeLayout
        val updated = transform(current).normalized()
        if (updated == current) return
        homeLayoutOverride.value = updated
        viewModelScope.launch {
            homeLayoutSaveMutex.withLock {
                // 连续拖动/显隐时总是落盘锁定瞬间的最新布局，避免旧写入覆盖新顺序。
                val latest = homeLayoutOverride.value ?: return@withLock
                try {
                    uiPrefsStore.setHomeLayoutConfig(latest.encodeOrder(), latest.encodeHidden())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // 写入失败时回到持久化值，避免界面展示并未真正保存的布局。
                    if (homeLayoutOverride.value == latest) homeLayoutOverride.value = null
                }
            }
        }
    }

    fun ensureLoaded(maxAgeMs: Long = 5 * 60_000L) {
        val current = state.value
        val casOk = authSession.isConnected(AuthKind.CAS)
        val wanxiaoOk = wanxiaoCardRepository.hasLoginSession()
        val elecConfigured = current.electricity?.config?.isConfigured == true
        if (!casOk && !wanxiaoOk && !elecConfigured) return
        if (!networkStatusChecker.isOnline()) {
            refreshStatus.update {
                it.copy(
                    isOffline = true,
                    overviewStale = true,
                    failureCategory = SyncFailureCategory.NETWORK,
                )
            }
            return
        }
        if (current.isOffline) {
            refreshStatus.update { it.copy(isOffline = false) }
        }
        if (!networkStatusChecker.shouldAllowAutoRefresh(current.syncRefreshStrategy, current.backgroundSyncEnabled)) {
            return
        }
        val now = clock.millis()
        if (refreshJob?.isActive == true) return
        val overviewAge = if (casOk) now - current.overviewUpdatedAt else 0L
        val cardAge = if (wanxiaoOk) now - current.wanxiaoCardUpdatedAt else 0L
        // 电费快照自带抓取成功时间；缺失时间戳的旧缓存无法证明新鲜，按过期处理。
        val electricityUpdatedAt = current.electricity?.updatedAtMillis ?: 0L
        val electricityStale = elecConfigured &&
            (electricityUpdatedAt <= 0L || now - electricityUpdatedAt > maxAgeMs)
        val stale = lastAutoRefreshAt == 0L || overviewAge > maxAgeMs || cardAge > maxAgeMs || electricityStale
        if (stale) {
            lastAutoRefreshAt = now
            refreshOverview(silent = current.overview.hasAnyData || current.wanxiaoCard != null || current.electricity?.latest != null)
        }
    }

    /**
     * 用户主动刷新：返回本次真实刷新 Job；未登录任何来源或已有刷新在途时返回 null。
     * 下拉指示器只跟随返回的 Job，不再用 UiState.refreshing 猜测手动刷新的生命周期。
     */
    fun refreshOverview(): Job? = refreshOverview(silent = false, onlyPortalSources = null)

    /** 仅重试上次部分失败的门户子源（如「团学动态」），避免整页重拉已成功数据。 */
    fun retryFailedOverviewSources(): Job? {
        val failed = state.value.overviewFailures
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        return if (failed.isNotEmpty() && state.value.overviewPartial) {
            refreshOverview(silent = false, onlyPortalSources = failed)
        } else {
            refreshOverview(silent = false, onlyPortalSources = null)
        }
    }

    private fun refreshOverview(
        silent: Boolean,
        onlyPortalSources: Set<String>? = null,
    ): Job? {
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
                val retryPartialOnly = !onlyPortalSources.isNullOrEmpty()
                val wanxiaoJob = if (wanxiaoOk && !retryPartialOnly) {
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
                val elecJob = if (elecConfigured && !retryPartialOnly) {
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
                    val report = portalRepository.refreshOverview(onlySources = onlyPortalSources)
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
                val classified = e.classifySyncFailure()
                if (e is AppError.ReLoginRequired) {
                    authSession.recordSessionAlert("统一身份认证会话已失效，请重新登录")
                }
                refreshStatus.update { current ->
                    HomeRefreshPolicy.statusAfterThrowable(
                        current = current,
                        message = e.toUserMessage(),
                        hasAnyVisibleData = hasData,
                        silent = silent,
                        requiresLogin = e is AppError.ReLoginRequired,
                        failureCategory = classified.category,
                    ).copy(isOffline = !networkStatusChecker.isOnline())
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
