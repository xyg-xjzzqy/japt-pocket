package com.japt.pocket.v2.feature.room

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.ExpressiveSectionHeader
import com.japt.pocket.v2.core.designsystem.SkeletonListItems
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.schedule.ScheduleRepository
import com.japt.pocket.v2.data.zf.RoomEntry
import com.japt.pocket.v2.data.zf.ZfClient
import com.japt.pocket.v2.data.zf.ZfRoomFilterOptions
import com.japt.pocket.v2.data.zf.ZfRoomOption
import com.japt.pocket.v2.data.zf.ZfRoomParser
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.domain.schedule.WeekCalculator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalTime
import javax.inject.Inject

private fun defaultSectionsForNow(now: LocalTime = LocalTime.now()): Set<Int> {
    val mins = now.hour * 60 + now.minute
    return when {
        mins < 10 * 60 -> setOf(1, 2)
        mins < 12 * 60 + 20 -> setOf(3, 4)
        mins < 15 * 60 + 45 -> setOf(5, 6)
        mins < 18 * 60 -> setOf(7, 8)
        else -> setOf(9, 10)
    }
}

data class RoomUiState(
    val casConnected: Boolean = false,
    val zfConnected: Boolean = false,
    val week: Int = 1,
    val dayOfWeek: Int = LocalDate.now().dayOfWeek.value,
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
) {
    val preferredLoginKind: AuthKind
        get() = if (!casConnected && !zfConnected) AuthKind.CAS else AuthKind.ZF
}

@HiltViewModel
class RoomViewModel @Inject constructor(
    private val zfClient: ZfClient,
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
    private var liveTermCache: Pair<String, String>? = null
    private var optionsLoaded = false
    private var maxWeek: Int = 20
    private var queryJob: Job? = null

    init {
        viewModelScope.launch {
            val sem = scheduleRepository.activeSemester.firstOrNull()
            if (sem != null) {
                maxWeek = sem.totalWeeks.coerceIn(1, 30)
                _state.update { it.copy(week = WeekCalculator.currentWeek(sem)) }
            }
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
            ) { kinds, ver -> Triple(AuthKind.CAS in kinds, AuthKind.ZF in kinds, ver) }
                .distinctUntilChanged()
                .collect { (casConn, connected, ver) ->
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
        if (optionsLoaded) return
        viewModelScope.launch {
            runCatching { zfClient.fetchRoomFilterOptions() }.onSuccess { opts ->
                optionsLoaded = true
                _state.update { it.copy(campuses = opts.campuses, buildings = opts.buildings) }
            }
            runCatching { zfClient.fetchActiveTerm() }.onSuccess { term ->
                if (term != null) liveTermCache = term
            }
        }
    }

    fun setWeek(week: Int) = _state.update { it.copy(week = week.coerceIn(1, maxWeek)) }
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
                dayOfWeek = if (resetToToday) LocalDate.now().dayOfWeek.value else cur.dayOfWeek,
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

    fun query(cancelPrevious: Boolean = false) {
        if (cancelPrevious) {
            queryJob?.cancel()
        } else if (queryJob?.isActive == true) {
            return
        }
        val cur = _state.value
        queryJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, requiresZfLogin = false) }
            try {
                val sem = scheduleRepository.activeSemester.firstOrNull()
                val live = liveTermCache ?: runCatching { zfClient.fetchActiveTerm() }.getOrNull()?.also { liveTermCache = it }
                val xnm = live?.first
                    ?: sem?.name?.substringBefore('-')?.takeIf { it.length == 4 }
                    ?: LocalDate.now().let { if (it.monthValue >= 9) it.year else it.year - 1 }.toString()
                val xqm = live?.second
                    ?: Semester.xqmBitFromTerm(sem?.term ?: 1).toString()
                val raw = zfClient.fetchFreeRooms(
                    xnm = xnm,
                    xqm = xqm,
                    zc = cur.week.toString(),
                    xqj = cur.dayOfWeek.toString(),
                    jcdm = cur.selectedSections.sorted().joinToString(","),
                    jxl = cur.selectedBuildingCode,
                    xqhId = cur.selectedCampusCode,
                )
                val parsed = withContext(Dispatchers.Default) { ZfRoomParser.parse(raw) }
                _state.update { it.copy(loading = false, queried = true, rooms = parsed) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                _state.update { it.copy(loading = false, error = e.toUserMessage(), requiresZfLogin = true) }
            } catch (e: Throwable) {
                _state.update { it.copy(loading = false, error = e.toUserMessage()) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomScreen(
    onBack: () -> Unit,
    onOpenLogin: (AuthKind) -> Unit,
    viewModel: RoomViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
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
            val matchFree = !onlyFree || ZfRoomParser.isFree(r.statusText) != false
            val matchKw = q.isEmpty() ||
                r.name.contains(q, ignoreCase = true) ||
                r.building.contains(q, ignoreCase = true)
            matchBld && matchFree && matchKw
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("空闲教室") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        HyperPullToRefreshBox(
            loading = state.loading,
            onRefresh = {
                if (state.zfConnected) viewModel.query() else onOpenLogin(state.preferredLoginKind)
            },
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
                val curSecText = state.selectedSections.sorted().let { s ->
                    if (s.size >= 2) "第${s.first()}-${s.last()}节" else s.firstOrNull()?.let { "第${it}节" } ?: "全天"
                }
                Surface(
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(AppIcons.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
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
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                modifier = Modifier.weight(1f),
                            ) {
                                if (state.loading) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                } else {
                                    Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (state.zfConnected) "查此刻空教室" else "连接账号查空教室")
                                }
                            }
                            TextButton(onClick = { showAdvancedFilter = !showAdvancedFilter }) {
                                Text(if (showAdvancedFilter) "收起条件" else "自选条件")
                                Icon(
                                    if (showAdvancedFilter) AppIcons.ExpandLess else AppIcons.ExpandMore,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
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
                AnimatedVisibility(visible = showAdvancedFilter) {
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Text("周次（第 ${state.week} 周）", style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            (1..18).forEach { w ->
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
                            Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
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
                        OutlinedTextField(
                            value = roomKeyword,
                            onValueChange = { roomKeyword = it },
                            placeholder = { Text("快速筛选教室号或教学楼") },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                            trailingIcon = if (roomKeyword.isNotEmpty()) {
                                {
                                    IconButton(onClick = { roomKeyword = "" }) {
                                        Icon(Icons.Rounded.Close, contentDescription = "清空")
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
                    BentoCard(modifier = Modifier.fillMaxWidth().animateItem()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(room.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                if (room.building.isNotBlank()) {
                                    Text(
                                        room.building,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        }
                    }
                }
            }
        }
        }
    }
}
