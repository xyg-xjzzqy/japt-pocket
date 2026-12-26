package com.japt.pocket.v2.feature.room

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandIn
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkOut
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.japt.pocket.v2.core.designsystem.HyperInlineAction
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.ExpressiveSectionHeader
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.SkeletonListItems
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.schedule.ScheduleRepository
import com.japt.pocket.v2.data.zf.FreeRoomRepository
import com.japt.pocket.v2.data.zf.RoomEntry
import com.japt.pocket.v2.data.zf.ZfClassroomBookingContext
import com.japt.pocket.v2.data.zf.ZfClassroomBookingRequest
import com.japt.pocket.v2.data.zf.ZfGradeParser
import com.japt.pocket.v2.data.zf.ZfRoomFilterOptions
import com.japt.pocket.v2.data.zf.ZfRoomOption
import com.japt.pocket.v2.data.zf.ZfRoomParser
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.domain.schedule.WeekCalculator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import javax.inject.Inject

private fun defaultSectionsForNow(now: LocalTime = CampusTime.localTime()): Set<Int> {
    val mins = now.hour * 60 + now.minute
    return when {
        mins < 10 * 60 -> setOf(1, 2)
        mins < 12 * 60 + 20 -> setOf(3, 4)
        mins < 15 * 60 + 45 -> setOf(5, 6)
        mins < 18 * 60 -> setOf(7, 8)
        else -> setOf(9, 10)
    }
}

/** 只把真正连续的节次折叠为区间；第 1、3 节不能显示成“第1-3节”。 */
internal fun formatRoomSections(sections: Set<Int>): String {
    val sorted = sections.filter { it > 0 }.distinct().sorted()
    return when {
        sorted.isEmpty() -> "全天"
        sorted.size == 1 -> "第${sorted.first()}节"
        sorted.last() - sorted.first() == sorted.lastIndex -> "第${sorted.first()}-${sorted.last()}节"
        else -> "第${sorted.joinToString("、")}节"
    }
}

/** 打开预约弹窗时冻结的请求上下文；后续周次/节次/校区控件变化不能改写已展示的预约。 */
data class ClassroomBookingSnapshot(
    val context: ZfClassroomBookingContext,
    val roomId: String,
    val campusCode: String,
    val week: Int,
    val dayOfWeek: Int,
    val sections: List<Int>,
    /** 打开预约弹窗时绑定的教务账号代次；提交前必须仍与该代次一致。 */
    val ownerEpoch: Long = 0L,
)

data class RoomUiState(
    val casConnected: Boolean = false,
    val zfConnected: Boolean = false,
    val week: Int = 1,
    val maxWeek: Int = 18,
    val dayOfWeek: Int = CampusTime.today().dayOfWeek.value,
    val selectedSections: Set<Int> = defaultSectionsForNow(),
    val campuses: List<ZfRoomOption> = ZfRoomFilterOptions.DEFAULT_CAMPUSES,
    val buildings: List<ZfRoomOption> = ZfRoomFilterOptions.DEFAULT_BUILDINGS,
    val selectedCampusCode: String = "",
    val selectedBuildingCode: String = "",
    val rooms: List<RoomEntry> = emptyList(),
    val loading: Boolean = false,
    val queried: Boolean = false,
    val error: String? = null,
    val requiresZfLogin: Boolean = false,
    val bookingRoom: RoomEntry? = null,
    val bookingContext: ZfClassroomBookingContext? = null,
    val bookingSnapshot: ClassroomBookingSnapshot? = null,
    val bookingLoading: Boolean = false,
    val bookingSubmitting: Boolean = false,
    val bookingError: String? = null,
    val bookingSuccess: String? = null,
    /** 请求已发出但无法确认学校是否受理；此时不允许再次提交同一申请。 */
    val bookingOutcomeUnknown: Boolean = false,
) {
    val preferredLoginKind: AuthKind
        get() = if (!casConnected && !zfConnected) AuthKind.CAS else AuthKind.ZF
}

@HiltViewModel
class RoomViewModel @Inject constructor(
    private val freeRoomRepository: FreeRoomRepository,
    private val scheduleRepository: ScheduleRepository,
    private val authSession: AuthSessionController,
) : ViewModel() {

    private val _state = MutableStateFlow(
        RoomUiState(
            casConnected = authSession.isConnected(AuthKind.CAS),
            zfConnected = authSession.isConnected(AuthKind.ZF),
        ),
    )
    val state: StateFlow<RoomUiState> = _state.asStateFlow()
    private var lastAutoVersion: Long = Long.MIN_VALUE
    private var lastZfAccountEpoch: Long = authSession.zfAccountEpoch.value
    private var liveTermCache: Pair<String, String>? = null
    private var optionsLoaded = false
    private var optionsJob: Job? = null
    private var queryJob: Job? = null
    private var bookingOpenJob: Job? = null
    private var bookingSubmitJob: Job? = null
    /** 每次查询递增；只有最新一次查询的结果/错误可以落盘到 UI 状态，避免旧响应覆盖新条件。 */
    private var queryGeneration: Long = 0L
    private var bookingGeneration: Long = 0L

    init {
        // 教学周上限与当前周始终跟随当前 active 学期；用户在教室内手选的周次只做范围收敛，不因同一学期元数据刷新被重置。
        viewModelScope.launch {
            var lastSemesterId: Long? = null
            scheduleRepository.activeSemester.filterNotNull().distinctUntilChanged().collect { sem ->
                val cap = sem.totalWeeks.coerceIn(1, 30)
                val switchingSemester = lastSemesterId != sem.id
                lastSemesterId = sem.id
                _state.update { cur ->
                    val week = if (switchingSemester) WeekCalculator.currentWeek(sem) else cur.week
                    cur.copy(maxWeek = cap, week = week.coerceIn(1, cap))
                }
            }
        }
        viewModelScope.launch {
            if (authSession.isConnected(AuthKind.ZF)) {
                delay(220L)
                loadServerOptionsIfNeeded()
                if (!_state.value.queried) query()
            }
        }
        viewModelScope.launch {
            combine(
                authSession.connectedKinds,
                authSession.zfSessionVersion,
                authSession.zfAccountEpoch,
            ) { kinds, ver, epoch -> RoomSessionSignal(AuthKind.CAS in kinds, AuthKind.ZF in kinds, ver, epoch) }
                .distinctUntilChanged()
                .collect { signal ->
                    val (casConn, connected, ver, epoch) = signal
                    if (epoch != lastZfAccountEpoch) {
                        lastZfAccountEpoch = epoch
                        lastAutoVersion = ver
                        queryJob?.cancel()
                        queryJob = null
                        queryGeneration++
                        bookingGeneration++
                        bookingOpenJob?.cancel()
                        bookingOpenJob = null
                        bookingSubmitJob?.cancel()
                        bookingSubmitJob = null
                        optionsJob?.cancel()
                        optionsJob = null
                        optionsLoaded = false
                        liveTermCache = null
                        // 校区/楼宇代码与查询结果均属于旧账号，不能继续用作新账号的筛选条件。
                        _state.update {
                            RoomUiState(
                                casConnected = casConn,
                                zfConnected = connected,
                                week = it.week,
                                maxWeek = it.maxWeek,
                                dayOfWeek = it.dayOfWeek,
                                selectedSections = it.selectedSections,
                            )
                        }
                        if (connected) {
                            loadServerOptionsIfNeeded()
                            query(cancelPrevious = true)
                        }
                        return@collect
                    }
                    val shouldRetryAfterLogin = connected && (_state.value.requiresZfLogin || (ver != lastAutoVersion && lastAutoVersion != Long.MIN_VALUE))
                    lastAutoVersion = ver
                    _state.update {
                        it.copy(
                            casConnected = casConn,
                            zfConnected = connected,
                            requiresZfLogin = if (connected) false else it.requiresZfLogin,
                            error = if (connected && it.requiresZfLogin) null else it.error,
                        )
                    }
                    if (shouldRetryAfterLogin) {
                        loadServerOptionsIfNeeded()
                        query()
                    }
                }
        }
    }

    private fun loadServerOptionsIfNeeded() {
        if (optionsLoaded || optionsJob?.isActive == true) return
        val epoch = authSession.zfAccountEpoch.value
        optionsJob = viewModelScope.launch {
            runCatching { freeRoomRepository.fetchFilterOptions() }.onSuccess { opts ->
                if (epoch != authSession.zfAccountEpoch.value) return@onSuccess
                optionsLoaded = true
                _state.update { it.copy(campuses = opts.campuses, buildings = opts.buildings) }
            }
            runCatching { freeRoomRepository.fetchActiveTerm() }.onSuccess { term ->
                if (term != null && epoch == authSession.zfAccountEpoch.value) liveTermCache = term
            }
        }
    }

    fun setWeek(week: Int) = _state.update { it.copy(week = week.coerceIn(1, it.maxWeek.coerceAtLeast(1))) }
    fun setDay(day: Int) = _state.update { it.copy(dayOfWeek = day.coerceIn(1, 7)) }
    fun setCampus(code: String) {
        if (_state.value.selectedCampusCode == code) return
        _state.update { it.copy(selectedCampusCode = code) }
        if (authSession.isConnected(AuthKind.ZF)) query(cancelPrevious = true)
    }
    fun setBuilding(code: String) {
        if (_state.value.selectedBuildingCode == code) return
        _state.update { it.copy(selectedBuildingCode = code) }
        if (authSession.isConnected(AuthKind.ZF)) query(cancelPrevious = true)
    }
    fun applyQuickPreset(sections: Set<Int>, resetToToday: Boolean = false) {
        _state.update { cur ->
            cur.copy(
                dayOfWeek = if (resetToToday) CampusTime.today().dayOfWeek.value else cur.dayOfWeek,
                selectedSections = sections,
            )
        }
        if (authSession.isConnected(AuthKind.ZF)) query(cancelPrevious = true)
    }
    fun toggleSection(section: Int) = _state.update { cur ->
        val next = if (section in cur.selectedSections) {
            (cur.selectedSections - section).ifEmpty { setOf(section) }
        } else {
            cur.selectedSections + section
        }
        cur.copy(selectedSections = next)
    }

    /**
     * @param keepExisting 用户下拉刷新时保留已有结果直到新结果/错误到达；筛选条件变化仍立即清空旧结果。
     * @return 本次真实查询 Job；未登录、已有查询在途且未要求取消时返回 null。
     */
    fun query(cancelPrevious: Boolean = false, keepExisting: Boolean = false): Job? {
        if (!authSession.isConnected(AuthKind.ZF)) return null
        if (cancelPrevious) {
            queryJob?.cancel()
        } else if (queryJob?.isActive == true) {
            return null
        }
        val cur = _state.value
        val requestEpoch = authSession.zfAccountEpoch.value
        val generation = ++queryGeneration
        val job = viewModelScope.launch {
            // 条件变化时清掉上一次结果；手动下拉沿用同一筛选条件，保留内容避免列表塌缩/跳回。
            _state.update {
                it.copy(
                    loading = true,
                    error = null,
                    requiresZfLogin = false,
                    rooms = if (keepExisting) it.rooms else emptyList(),
                    queried = if (keepExisting) it.queried else false,
                )
            }
            try {
                if (generation != queryGeneration || requestEpoch != authSession.zfAccountEpoch.value) return@launch
                val sem = scheduleRepository.activeSemester.firstOrNull()
                val live = liveTermCache ?: runCatching { freeRoomRepository.fetchActiveTerm() }.getOrNull()?.also {
                    if (generation == queryGeneration && requestEpoch == authSession.zfAccountEpoch.value) liveTermCache = it
                }
                val liveXnm = live?.first?.trim()?.substringBefore('-')?.takeIf { it.length == 4 && it.all(Char::isDigit) }
                val liveXqm = live?.second?.trim()?.let { ZfGradeParser.normalizeXqm(it) ?: it }
                    ?.takeIf { it in setOf("3", "12", "16") }
                val xnm = liveXnm
                    ?: sem?.name?.trim()?.substringBefore('-')?.takeIf { it.length == 4 && it.all(Char::isDigit) }
                    ?: CampusTime.today().let { if (it.monthValue >= 9) it.year else it.year - 1 }.toString()
                val xqm = liveXqm
                    ?: Semester.xqmBitFromTerm(sem?.term ?: 1).toString()
                val parsed = freeRoomRepository.queryFreeRooms(
                    xnm = xnm,
                    xqm = xqm,
                    week = cur.week,
                    dayOfWeek = cur.dayOfWeek,
                    sections = cur.selectedSections.sorted(),
                    buildingCode = cur.selectedBuildingCode,
                    campusCode = cur.selectedCampusCode,
                )
                if (generation != queryGeneration || requestEpoch != authSession.zfAccountEpoch.value) return@launch
                _state.update { it.copy(loading = false, queried = true, rooms = parsed, error = null, requiresZfLogin = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                if (generation != queryGeneration || requestEpoch != authSession.zfAccountEpoch.value) return@launch
                _state.update {
                    it.copy(
                        loading = false,
                        error = e.toUserMessage(),
                        requiresZfLogin = true,
                        rooms = if (keepExisting) it.rooms else emptyList(),
                        queried = if (keepExisting) it.queried else false,
                    )
                }
            } catch (e: Throwable) {
                if (generation != queryGeneration || requestEpoch != authSession.zfAccountEpoch.value) return@launch
                _state.update {
                    it.copy(
                        loading = false,
                        error = e.toUserMessage(),
                        rooms = if (keepExisting) it.rooms else emptyList(),
                        queried = if (keepExisting) it.queried else false,
                    )
                }
            }
        }
        queryJob = job
        return job
    }

    fun openBooking(room: RoomEntry) {
        val cur = _state.value
        val openedEpoch = authSession.zfAccountEpoch.value
        bookingSubmitJob?.cancel()
        bookingSubmitJob = null
        if (room.id.isBlank()) {
            bookingGeneration++
            _state.update {
                it.copy(
                    bookingRoom = room,
                    bookingContext = null,
                    bookingSnapshot = null,
                    bookingLoading = false,
                    bookingSubmitting = false,
                    bookingError = "该教室缺少学校房间标识，请重新查询后再试",
                    bookingSuccess = null,
                    bookingOutcomeUnknown = false,
                )
            }
            return
        }
        val generation = ++bookingGeneration
        _state.update {
            it.copy(
                bookingRoom = room,
                bookingContext = null,
                bookingSnapshot = null,
                bookingLoading = true,
                bookingSubmitting = false,
                bookingError = null,
                bookingSuccess = null,
                bookingOutcomeUnknown = false,
            )
        }
        bookingOpenJob = viewModelScope.launch {
            try {
                val context = freeRoomRepository.fetchBookingContext()
                if (generation != bookingGeneration || openedEpoch != authSession.zfAccountEpoch.value ||
                    !authSession.isConnected(AuthKind.ZF)
                ) return@launch
                val snapshot = ClassroomBookingSnapshot(
                    context = context,
                    roomId = room.id,
                    campusCode = room.campusCode.ifBlank {
                        cur.selectedCampusCode.ifBlank { context.campusCode }
                    },
                    week = cur.week,
                    dayOfWeek = cur.dayOfWeek,
                    sections = cur.selectedSections.sorted(),
                    ownerEpoch = openedEpoch,
                )
                _state.update {
                    it.copy(
                        bookingContext = context,
                        bookingSnapshot = snapshot,
                        bookingLoading = false,
                        bookingError = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (generation != bookingGeneration || openedEpoch != authSession.zfAccountEpoch.value) return@launch
                _state.update { it.copy(bookingLoading = false, bookingError = e.toUserMessage()) }
            }
        }
    }

    fun closeBooking() {
        bookingGeneration++
        bookingOpenJob?.cancel()
        bookingOpenJob = null
        bookingSubmitJob?.cancel()
        bookingSubmitJob = null
        _state.update {
            it.copy(
                bookingRoom = null,
                bookingContext = null,
                bookingSnapshot = null,
                bookingLoading = false,
                bookingSubmitting = false,
                bookingError = null,
                bookingSuccess = null,
                bookingOutcomeUnknown = false,
            )
        }
    }

    fun submitBooking(reason: String, audience: String) {
        val cur = _state.value
        val snapshot = cur.bookingSnapshot ?: return
        if (cur.bookingSubmitting || cur.bookingSuccess != null || cur.bookingOutcomeUnknown) return
        val currentEpoch = authSession.zfAccountEpoch.value
        if (snapshot.ownerEpoch != currentEpoch) {
            closeBooking()
            return
        }
        val trimmedReason = reason.trim()
        val trimmedAudience = audience.trim()
        if (trimmedReason.length > 200 || trimmedAudience.length > 200) {
            _state.update { it.copy(bookingError = "借用理由和参加对象均不能超过 200 字") }
            return
        }
        if (!authSession.isConnected(AuthKind.ZF)) {
            _state.update { it.copy(bookingError = "教务会话已失效，请重新连接后再预约") }
            return
        }
        val generation = bookingGeneration
        _state.update {
            it.copy(bookingSubmitting = true, bookingError = null, bookingSuccess = null, bookingOutcomeUnknown = false)
        }
        bookingSubmitJob = viewModelScope.launch {
            try {
                val message = freeRoomRepository.submitBooking(
                    context = snapshot.context,
                    request = ZfClassroomBookingRequest(
                        roomId = snapshot.roomId,
                        xnm = snapshot.context.xnm,
                        xqm = snapshot.context.xqm,
                        campusCode = snapshot.campusCode,
                        week = snapshot.week,
                        dayOfWeek = snapshot.dayOfWeek,
                        sections = snapshot.sections,
                        reason = trimmedReason,
                        audience = trimmedAudience,
                    ),
                )
                if (generation != bookingGeneration || snapshot.ownerEpoch != authSession.zfAccountEpoch.value) return@launch
                _state.update {
                    it.copy(
                        bookingSubmitting = false,
                        bookingError = null,
                        bookingSuccess = message.ifBlank { "预约申请已提交，请留意学校审批结果" },
                    )
                }
                // 学校已受理申请后，旧空闲列表不再可信：在成功弹窗仍保留时后台按当前条件重查，
                // 清掉刚被申请的教室状态；重查失败只展示页面错误，不回滚或重复提交申请。
                query(cancelPrevious = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.OutcomeUnknown) {
                if (generation != bookingGeneration || snapshot.ownerEpoch != authSession.zfAccountEpoch.value) return@launch
                _state.update {
                    it.copy(bookingSubmitting = false, bookingOutcomeUnknown = true, bookingError = e.toUserMessage())
                }
            } catch (e: Throwable) {
                if (generation != bookingGeneration || snapshot.ownerEpoch != authSession.zfAccountEpoch.value) return@launch
                _state.update { it.copy(bookingSubmitting = false, bookingError = e.toUserMessage()) }
            }
        }
    }
}

private data class RoomSessionSignal(
    val casConnected: Boolean,
    val zfConnected: Boolean,
    val sessionVersion: Long,
    val accountEpoch: Long,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomScreen(
    onBack: () -> Unit,
    onOpenLogin: (AuthKind) -> Unit,
    viewModel: RoomViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    val reduceMotion = rememberReduceMotion()
    var selectedBuilding by rememberSaveable { mutableStateOf("") }
    var onlyFree by rememberSaveable { mutableStateOf(false) }
    var roomKeyword by rememberSaveable { mutableStateOf("") }
    var showAdvancedFilter by rememberSaveable { mutableStateOf(false) }

    val buildings = remember(state.rooms) {
        state.rooms.map { it.building.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
    }
    val filteredRooms = remember(state.rooms, selectedBuilding, onlyFree, roomKeyword) {
        val q = roomKeyword.trim()
        state.rooms.filter { r ->
            val matchBld = selectedBuilding.isBlank() || r.building.trim() == selectedBuilding
            // 只有明确判定为空闲才命中“仅看空闲”；状态未知不能被当成空闲。
            val matchFree = !onlyFree || ZfRoomParser.isFree(r.statusText) == true
            val matchKw = q.isEmpty() ||
                r.name.contains(q, ignoreCase = true) ||
                r.building.contains(q, ignoreCase = true)
            matchBld && matchFree && matchKw
        }
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        topBar = {
            TopAppBar(
                title = { Text("空闲教室") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        MorphIcon(AppIcons.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        HyperPullToRefreshBox(
            onRefreshJob = { viewModel.query(keepExisting = true) },
            enabled = state.zfConnected,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "study_now_hero") {
                val nowSecs = remember { defaultSectionsForNow().sorted() }
                val dayNames = listOf("", "周一", "周二", "周三", "周四", "周五", "周六", "周日")
                val curSecText = formatRoomSections(state.selectedSections)
                PrecisionSurface(
                    shape = MaterialTheme.shapes.extraLarge,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MorphIcon(AppIcons.AutoAwesome, contentDescription = null, size = 18.dp, active = true)
                            Text(
                                text = "此刻可去自习",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f),
                            )
                            StatusPill(
                                text = "第${state.week}周 ${dayNames.getOrElse(state.dayOfWeek) { "" }} $curSecText",
                                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                                contentColor = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Text(
                            text = "已自动锁定当前教学周与第 ${nowSecs.joinToString("-")} 节连堂时段，点一下秒出空教室。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (state.zfConnected) {
                                        viewModel.applyQuickPreset(defaultSectionsForNow(), resetToToday = true)
                                    } else {
                                        onOpenLogin(state.preferredLoginKind)
                                    }
                                },
                                enabled = !state.loading,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                if (state.loading) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                } else {
                                    MorphIcon(AppIcons.Search, contentDescription = null, size = 16.dp)
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (state.zfConnected) "查此刻空教室" else "连接查空教室",
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                            TextButton(onClick = { showAdvancedFilter = !showAdvancedFilter }) {
                                Text(
                                    if (showAdvancedFilter) "收起条件" else "自选条件",
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                MorphIcon(
                                    icon = if (showAdvancedFilter) AppIcons.ExpandLess else AppIcons.ExpandMore,
                                    contentDescription = null,
                                    size = 18.dp,
                                )
                            }
                        }
                    }
                }
            }

            item(key = "quick_presets") {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        "上午 1-2" to setOf(1, 2),
                        "上午 3-4" to setOf(3, 4),
                        "下午 5-6" to setOf(5, 6),
                        "下午 7-8" to setOf(7, 8),
                        "晚自习 9-10" to setOf(9, 10),
                        "半天连空 1-4" to setOf(1, 2, 3, 4),
                    ).forEach { (label, secs) ->
                        AssistChip(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.applyQuickPreset(secs)
                            },
                            label = { Text(label) },
                        )
                    }
                }
            }

            item(key = "filter") {
                AnimatedVisibility(
                    visible = showAdvancedFilter,
                    enter = fadeIn(
                        animationSpec = if (reduceMotion) snap() else AppMotion.largePanelEnter(),
                    ) + expandIn(
                        animationSpec = if (reduceMotion) snap() else AppMotion.largePanelEnter(),
                    ),
                    exit = fadeOut(
                        animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec(AppMotion.LARGE_PANEL_MS),
                    ) + shrinkOut(
                        animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec(AppMotion.LARGE_PANEL_MS),
                    ),
                ) {
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Text("周次（第 ${state.week} 周）", style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            (1..state.maxWeek.coerceAtLeast(1)).forEach { w ->
                                FilterChip(selected = state.week == w, onClick = { viewModel.setWeek(w) }, label = { Text("${w}周") })
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        Text("星期", style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(1 to "一", 2 to "二", 3 to "三", 4 to "四", 5 to "五", 6 to "六", 7 to "日").forEach { (d, lbl) ->
                                FilterChip(selected = state.dayOfWeek == d, onClick = { viewModel.setDay(d) }, label = { Text("周$lbl") })
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        Text("节次（可多选）", style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            (1..10).forEach { sec ->
                                FilterChip(
                                    selected = sec in state.selectedSections,
                                    onClick = { viewModel.toggleSection(sec) },
                                    label = { Text("第${sec}节") },
                                )
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        Text("校区与教学楼", style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            state.campuses.forEach { campus ->
                                FilterChip(
                                    selected = state.selectedCampusCode == campus.code,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        viewModel.setCampus(campus.code)
                                    },
                                    label = { Text(campus.label) },
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            state.buildings.forEach { bld ->
                                FilterChip(
                                    selected = state.selectedBuildingCode == bld.code,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        viewModel.setBuilding(bld.code)
                                    },
                                    label = { Text(bld.label) },
                                )
                            }
                        }

                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = {
                                if (state.zfConnected) viewModel.query() else onOpenLogin(state.preferredLoginKind)
                            },
                            enabled = !state.loading,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            MorphIcon(AppIcons.Search, contentDescription = null, size = 18.dp)
                            Spacer(Modifier.width(6.dp))
                            Text(if (state.zfConnected) "按自定义条件查询" else "连接校园账号查空教室")
                        }
                    }
                }
            }

            if (!state.error.isNullOrBlank()) {
                item(key = "err") {
                    ErrorStateCard(
                        title = if (state.requiresZfLogin) "需要连接校园账号" else "查询失败",
                        message = state.error.orEmpty(),
                        primaryLabel = if (state.requiresZfLogin) {
                            if (!state.casConnected) "一键连接校园账号" else "连接教务系统"
                        } else {
                            "重试"
                        },
                        onPrimary = {
                            if (state.requiresZfLogin) onOpenLogin(state.preferredLoginKind) else viewModel.query()
                        },
                    )
                }
            }

            if (state.loading && state.rooms.isEmpty()) {
                item(key = "loading") { SkeletonListItems(count = 5) }
            } else if (state.queried && state.rooms.isEmpty() && state.error == null) {
                item(key = "empty") {
                    EmptyStateCard(
                        icon = AppIcons.MeetingRoom,
                        title = "该时段未查到教室记录",
                        message = "可调整校区、教学楼、周次或节次后重新查询。",
                    )
                }
            } else if (state.rooms.isNotEmpty()) {
                item(key = "room_result_header") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ExpressiveSectionHeader(
                            title = "查询结果",
                            trailing = {
                                StatusPill(
                                    text = "共 ${filteredRooms.size} 间",
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            },
                        )
                        HyperTextField(
                            value = roomKeyword,
                            onValueChange = { roomKeyword = it },
                            placeholder = { Text("快速筛选教室号或教学楼") },
                            leadingIcon = { MorphIcon(AppIcons.Search, contentDescription = null, size = 20.dp) },
                            trailingIcon = if (roomKeyword.isNotEmpty()) {
                                {
                                    IconButton(onClick = { roomKeyword = "" }) {
                                        MorphIcon(AppIcons.Close, contentDescription = "清空", size = 18.dp)
                                    }
                                }
                            } else {
                                null
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = onlyFree,
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onlyFree = !onlyFree
                                },
                                label = { Text("仅看空闲") },
                            )
                            if (buildings.size > 1) {
                                FilterChip(
                                    selected = selectedBuilding.isBlank(),
                                    onClick = { selectedBuilding = "" },
                                    label = { Text("全部教学楼") },
                                )
                                buildings.forEach { bld ->
                                    FilterChip(
                                        selected = selectedBuilding == bld,
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            selectedBuilding = if (selectedBuilding == bld) "" else bld
                                        },
                                        label = { Text(bld) },
                                    )
                                }
                            }
                        }
                    }
                }
                items(filteredRooms, key = { "${it.building}_${it.name}" }) { room ->
                    val free = ZfRoomParser.isFree(room.statusText)
                    BentoCard(
                        modifier = Modifier.fillMaxWidth().animateItem(
                            fadeInSpec = if (reduceMotion) snap() else AppMotion.enterSpec(),
                            placementSpec = if (reduceMotion) snap() else AppMotion.settleSpec(),
                            fadeOutSpec = if (reduceMotion) snap() else AppMotion.exitSpec(),
                        ),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    room.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (room.building.isNotBlank()) {
                                    Text(
                                        room.building,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (room.statusText.isNotBlank()) {
                                StatusPill(
                                    text = room.statusText,
                                    containerColor = when (free) {
                                        true -> MaterialTheme.colorScheme.primaryContainer
                                        false -> MaterialTheme.colorScheme.errorContainer
                                        null -> MaterialTheme.colorScheme.surfaceContainerHighest
                                    },
                                    contentColor = when (free) {
                                        true -> MaterialTheme.colorScheme.onPrimaryContainer
                                        false -> MaterialTheme.colorScheme.onErrorContainer
                                        null -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                            if (room.id.isNotBlank()) {
                                HyperInlineAction(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        viewModel.openBooking(room)
                                    },
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = MaterialTheme.colorScheme.primary,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    textStyle = MaterialTheme.typography.labelMedium,
                                ) {
                                    MorphIcon(AppIcons.CalendarMonth, contentDescription = null, size = 16.dp)
                                    Spacer(Modifier.width(4.dp))
                                    Text("预约", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }
            }
        }
        }
    }
    if (state.bookingRoom != null) {
        ClassroomBookingDialog(
            state = state,
            onDismiss = viewModel::closeBooking,
            onSubmit = viewModel::submitBooking,
        )
    }
}
