package com.japt.pocket.v2.feature.grades

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AnimatedNumberText
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.FreshnessBadge
import com.japt.pocket.v2.core.designsystem.SkeletonHeroCard
import com.japt.pocket.v2.core.designsystem.SkeletonListItems
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.zf.GradeScale
import com.japt.pocket.v2.data.zf.GradeSnapshot
import com.japt.pocket.v2.data.zf.GradeStats
import com.japt.pocket.v2.data.zf.ZfClient
import com.japt.pocket.v2.data.zf.ZfGrade
import com.japt.pocket.v2.data.zf.ZfGradeParser
import com.japt.pocket.v2.data.zf.ZfSemesterOption
import com.japt.pocket.v2.domain.auth.AuthKind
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class GradeUiState(
    val casConnected: Boolean = false,
    val zfConnected: Boolean = false,
    val semesters: List<ZfSemesterOption> = ZfGradeParser.fallbackSemesters(),
    val selected: ZfSemesterOption = ZfSemesterOption.ALL,
    val grades: List<ZfGrade> = emptyList(),
    val stats: GradeStats = GradeStats(),
    val updatedAtMillis: Long = 0L,
    val loading: Boolean = false,
    val syncHint: String? = null,
    val error: String? = null,
    val requiresZfLogin: Boolean = false,
) {
    val preferredLoginKind: AuthKind
        get() = if (!casConnected && !zfConnected) AuthKind.CAS else AuthKind.ZF
}

@HiltViewModel
class GradeViewModel @Inject constructor(
    private val zfClient: ZfClient,
    private val cacheStore: EncryptedCacheStore,
    private val authSession: AuthSessionController,
) : ViewModel() {

    private val _state = MutableStateFlow(
        GradeUiState(
            casConnected = authSession.isConnected(AuthKind.CAS),
            zfConnected = authSession.isConnected(AuthKind.ZF),
        ),
    )
    val state: StateFlow<GradeUiState> = _state.asStateFlow()

    private var syncJob: Job? = null
    private var lastSyncedZfVersion: Long = Long.MIN_VALUE

    init {
        // 1. 持续监听本地加密缓存（同步完成后立刻反映到界面）
        viewModelScope.launch {
            cacheStore.observe(KEY_LATEST, GradeSnapshot.serializer()).collect { latest ->
                if (latest == null) return@collect
                val snap = latest.value
                val opt = ZfSemesterOption(snap.xnm, snap.xqm)
                _state.update { cur ->
                    val fromGrades = ZfGradeParser.extractSemestersFromGrades(snap.grades)
                    val mergedSemesters = mergeSemesters(listOf(opt) + fromGrades, cur.semesters)
                    val shouldApply = cur.grades.isEmpty() ||
                        (cur.selected.key == opt.key && latest.updatedAtMillis >= cur.updatedAtMillis)
                    if (shouldApply) {
                        cur.copy(
                            semesters = mergedSemesters,
                            selected = opt,
                            grades = snap.grades,
                            stats = ZfGradeParser.stats(snap.grades),
                            updatedAtMillis = latest.updatedAtMillis,
                        )
                    } else {
                        cur.copy(semesters = mergedSemesters)
                    }
                }
            }
        }

        // 2. 响应式监听教务连接状态：首次进入或从教务登录页返回后，立刻自动爬取成绩
        viewModelScope.launch {
            combine(
                authSession.connectedKinds,
                authSession.zfSessionVersion,
            ) { kinds, version ->
                Triple(AuthKind.CAS in kinds, AuthKind.ZF in kinds, version)
            }.distinctUntilChanged().collect { (casConn, connected, version) ->
                _state.update {
                    it.copy(
                        casConnected = casConn,
                        zfConnected = connected,
                        requiresZfLogin = if (connected) false else it.requiresZfLogin,
                        error = if (connected && it.requiresZfLogin) null else it.error,
                    )
                }
                if (connected && version != lastSyncedZfVersion) {
                    val isInitial = lastSyncedZfVersion == Long.MIN_VALUE
                    lastSyncedZfVersion = version
                    if (isInitial) delay(220L)
                    autoCrawlGrades()
                }
            }
        }
    }

    fun selectSemester(option: ZfSemesterOption) {
        if (_state.value.selected == option) return
        syncJob?.cancel()
        _state.update { it.copy(selected = option, loading = false, syncHint = null, error = null, requiresZfLogin = false) }
        viewModelScope.launch {
            loadCachedFor(option)
            if (authSession.isConnected(AuthKind.ZF)) {
                if (option.isAll) autoCrawlGrades() else refreshSelected(option)
            }
        }
    }

    fun refresh() {
        if (!authSession.isConnected(AuthKind.ZF)) {
            _state.update {
                it.copy(
                    requiresZfLogin = true,
                    error = "请先连接正方教务系统，连接后将自动同步全部学期成绩。",
                )
            }
            return
        }
        val target = _state.value.selected
        if (target.isAll) {
            autoCrawlGrades()
        } else {
            refreshSelected(target)
        }
    }

    /**
     * 自动爬取策略（100% 原生直连）：
     * 1. 拉取成绩查询页 HTML 解析真实可选学期；
     * 2. 优先一次请求「全部学期」（xnm="", xqm=""）拿齐所有成绩，并按学期拆分预缓存；
     * 3. 若学校教务不允许空参数查询，则自动依次探测最近 3 个已开始的真实学期直至拿到成绩。
     */
    private fun autoCrawlGrades() {
        if (syncJob?.isActive == true) return
        syncJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    loading = true,
                    syncHint = "正在从正方教务自动同步成绩…",
                    error = null,
                    requiresZfLogin = false,
                )
            }
            try {
                val html = zfClient.fetchGradePageHtml()
                val discovered = withContext(Dispatchers.Default) {
                    html?.let { ZfGradeParser.parseSemesters(it) }.orEmpty()
                }
                if (discovered.isNotEmpty()) {
                    _state.update { cur ->
                        cur.copy(semesters = mergeSemesters(discovered, cur.semesters))
                    }
                }

                // 优先直接爬取全部学期（一次拿全，省去学生猜学期）
                val allRaw = zfClient.fetchGrades("", "")
                val allGrades = withContext(Dispatchers.Default) { ZfGradeParser.parse(allRaw) }
                val now = System.currentTimeMillis()

                if (allGrades.isNotEmpty()) {
                    cacheAllAndSplitSemesters(allGrades, now)
                    val fromGrades = ZfGradeParser.extractSemestersFromGrades(allGrades)
                    val merged = mergeSemesters(fromGrades + discovered, _state.value.semesters)
                    val currentSelected = _state.value.selected
                    val displayedGrades = if (currentSelected.isAll) {
                        allGrades
                    } else {
                        allGrades.filter { matchesSemester(it, currentSelected) }
                    }
                    val targetOption = if (displayedGrades.isNotEmpty()) currentSelected else ZfSemesterOption.ALL
                    val finalGrades = if (targetOption.isAll) allGrades else displayedGrades
                    _state.update {
                        it.copy(
                            loading = false,
                            syncHint = null,
                            semesters = merged,
                            selected = targetOption,
                            grades = finalGrades,
                            stats = ZfGradeParser.stats(finalGrades),
                            updatedAtMillis = now,
                        )
                    }
                    return@launch
                }

                // 兜底探测：若本校教务接口要求显式传 xnm/xqm，自动试最近 3 个非未来学期
                val concreteCandidates = _state.value.semesters
                    .filterNot { it.isAll }
                    .take(3)
                var hitOption: ZfSemesterOption? = null
                var hitGrades: List<ZfGrade> = emptyList()
                for (opt in concreteCandidates) {
                    _state.update { it.copy(syncHint = "正在自动同步 ${opt.label} 成绩…") }
                    val raw = zfClient.fetchGrades(opt.xnm, opt.xqm)
                    val parsed = ZfGradeParser.parse(raw)
                    if (parsed.isNotEmpty()) {
                        hitOption = opt
                        hitGrades = parsed
                        break
                    }
                }

                if (hitOption != null) {
                    val snap = GradeSnapshot(hitOption.xnm, hitOption.xqm, hitGrades)
                    cacheStore.put(cacheKey(hitOption), AuthKind.ZF, snap, GradeSnapshot.serializer(), now)
                    cacheStore.put(KEY_LATEST, AuthKind.ZF, snap, GradeSnapshot.serializer(), now)
                    _state.update {
                        it.copy(
                            loading = false,
                            syncHint = null,
                            selected = hitOption,
                            grades = hitGrades,
                            stats = ZfGradeParser.stats(hitGrades),
                            updatedAtMillis = now,
                        )
                    }
                } else {
                    _state.update {
                        it.copy(
                            loading = false,
                            syncHint = null,
                            grades = emptyList(),
                            stats = GradeStats(),
                            updatedAtMillis = now,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                _state.update {
                    it.copy(
                        loading = false,
                        syncHint = null,
                        error = e.toUserMessage(),
                        requiresZfLogin = true,
                    )
                }
            } catch (e: Throwable) {
                _state.update {
                    it.copy(
                        loading = false,
                        syncHint = null,
                        error = e.toUserMessage(),
                    )
                }
            }
        }
    }

    private fun refreshSelected(target: ZfSemesterOption) {
        syncJob?.cancel()
        syncJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    loading = true,
                    syncHint = "正在同步 ${target.label} 成绩…",
                    error = null,
                    requiresZfLogin = false,
                )
            }
            try {
                val raw = zfClient.fetchGrades(target.xnm, target.xqm)
                val parsed = ZfGradeParser.parse(raw)
                val now = System.currentTimeMillis()
                val snap = GradeSnapshot(target.xnm, target.xqm, parsed)
                cacheStore.put(cacheKey(target), AuthKind.ZF, snap, GradeSnapshot.serializer(), now)
                if (parsed.isNotEmpty()) {
                    cacheStore.put(KEY_LATEST, AuthKind.ZF, snap, GradeSnapshot.serializer(), now)
                }
                _state.update { cur ->
                    if (cur.selected != target) {
                        cur.copy(loading = false, syncHint = null)
                    } else {
                        cur.copy(
                            loading = false,
                            syncHint = null,
                            grades = parsed,
                            stats = ZfGradeParser.stats(parsed),
                            updatedAtMillis = now,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                _state.update { cur ->
                    if (cur.selected != target) {
                        cur
                    } else {
                        cur.copy(
                            loading = false,
                            syncHint = null,
                            error = e.toUserMessage(),
                            requiresZfLogin = true,
                        )
                    }
                }
            } catch (e: Throwable) {
                _state.update { cur ->
                    if (cur.selected != target) {
                        cur
                    } else {
                        cur.copy(
                            loading = false,
                            syncHint = null,
                            error = e.toUserMessage(),
                        )
                    }
                }
            }
        }
    }

    private suspend fun cacheAllAndSplitSemesters(allGrades: List<ZfGrade>, now: Long) {
        val allSnap = GradeSnapshot("", "", allGrades)
        cacheStore.put(cacheKey(ZfSemesterOption.ALL), AuthKind.ZF, allSnap, GradeSnapshot.serializer(), now)
        cacheStore.put(KEY_LATEST, AuthKind.ZF, allSnap, GradeSnapshot.serializer(), now)
        val grouped = allGrades.groupBy { g ->
            val y = g.xnm.trim()
            val q = ZfGradeParser.normalizeXqm(g.xqm).orEmpty()
            if (y.toIntOrNull() != null && q.isNotBlank()) ZfSemesterOption(y, q) else null
        }
        grouped.forEach { (opt, rows) ->
            if (opt != null && rows.isNotEmpty()) {
                cacheStore.put(
                    cacheKey(opt),
                    AuthKind.ZF,
                    GradeSnapshot(opt.xnm, opt.xqm, rows),
                    GradeSnapshot.serializer(),
                    now,
                )
            }
        }
    }

    private suspend fun loadCachedFor(option: ZfSemesterOption) {
        val snap = cacheStore.get(cacheKey(option), GradeSnapshot.serializer())
        if (snap != null) {
            _state.update {
                it.copy(
                    grades = snap.value.grades,
                    stats = ZfGradeParser.stats(snap.value.grades),
                    updatedAtMillis = snap.updatedAtMillis,
                )
            }
        } else {
            _state.update { it.copy(grades = emptyList(), stats = GradeStats(), updatedAtMillis = 0L) }
        }
    }

    private fun mergeSemesters(
        primary: List<ZfSemesterOption>,
        fallback: List<ZfSemesterOption>,
    ): List<ZfSemesterOption> {
        val concrete = (primary + fallback)
            .filterNot { it.isAll }
            .distinctBy { it.key }
            .sortedWith(
                compareByDescending<ZfSemesterOption> { it.xnm.toIntOrNull() ?: 0 }
                    .thenByDescending { it.xqm.toIntOrNull() ?: 0 },
            )
        return listOf(ZfSemesterOption.ALL) + concrete
    }

    private fun matchesSemester(grade: ZfGrade, option: ZfSemesterOption): Boolean {
        val gYear = grade.xnm.trim()
        val gTerm = ZfGradeParser.normalizeXqm(grade.xqm) ?: grade.xqm.trim()
        return gYear == option.xnm && gTerm == option.xqm
    }

    private fun cacheKey(opt: ZfSemesterOption): String = "grades_${opt.xnm}_${opt.xqm}"

    companion object {
        const val KEY_LATEST = "grades_latest"
    }
}

private enum class GradeSortMode(val label: String) {
    DEFAULT("默认顺序"),
    SCORE_DESC("高分优先"),
    CREDIT_DESC("高学分优先"),
    EXCELLENT_ONLY("仅看 90+"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GradeScreen(
    onBack: () -> Unit,
    onOpenLogin: (AuthKind) -> Unit,
    viewModel: GradeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    var keyword by rememberSaveable { mutableStateOf("") }
    var sortMode by rememberSaveable { mutableStateOf(GradeSortMode.DEFAULT) }

    val visibleGrades = remember(state.grades, keyword, sortMode) {
        val q = keyword.trim()
        val filtered = state.grades.filter { g ->
            val matchKw = q.isEmpty() ||
                g.name.contains(q, ignoreCase = true) ||
                g.teacher.contains(q, ignoreCase = true) ||
                g.courseType.contains(q, ignoreCase = true)
            val est = g.score ?: GradeScale.estimatedScore(g.scoreText)
            val matchMode = sortMode != GradeSortMode.EXCELLENT_ONLY || (est != null && est >= 90.0)
            matchKw && matchMode
        }
        when (sortMode) {
            GradeSortMode.SCORE_DESC -> filtered.sortedByDescending {
                it.score ?: GradeScale.estimatedScore(it.scoreText) ?: -1.0
            }
            GradeSortMode.CREDIT_DESC -> filtered.sortedByDescending { it.credit ?: -1.0 }
            else -> filtered
        }
    }

    var showSimulator by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("成绩与绩点分析") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (state.grades.isNotEmpty()) {
                        IconButton(onClick = { showSimulator = true }) {
                            Icon(AppIcons.Calculate, contentDescription = "GPA 模拟算分")
                        }
                    }
                },
            )
        },
    ) { padding ->
        HyperPullToRefreshBox(
            loading = state.loading,
            onRefresh = {
                if (state.zfConnected) viewModel.refresh() else onOpenLogin(state.preferredLoginKind)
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
            item(key = "semesters") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.semesters.forEach { opt ->
                        FilterChip(
                            selected = state.selected.key == opt.key,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.selectSemester(opt)
                            },
                            label = { Text(opt.shortLabel) },
                        )
                    }
                }
            }

            if (state.grades.isNotEmpty()) {
                item(key = "kpi") {
                    GradeSummaryHero(
                        semesterLabel = state.selected.label,
                        stats = state.stats,
                        grades = state.grades,
                        updatedAtMillis = state.updatedAtMillis,
                    )
                }

                // 跨多学期时自动绘制纯原生 Canvas 绩点与均分走势折线图
                if (state.selected.isAll) {
                    item(key = "trend_chart") {
                        GpaTrendChartCard(grades = state.grades)
                    }
                }

                item(key = "grade_filter") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = keyword,
                            onValueChange = { keyword = it },
                            placeholder = { Text("搜索课程名 / 教师 / 课程性质") },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                            trailingIcon = if (keyword.isNotEmpty()) {
                                {
                                    IconButton(onClick = { keyword = "" }) {
                                        Icon(Icons.Rounded.Close, contentDescription = "清除搜索")
                                    }
                                }
                            } else {
                                null
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            GradeSortMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = sortMode == mode,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        sortMode = mode
                                    },
                                    label = { Text(mode.label) },
                                )
                            }
                        }
                    }
                }
            }

            if (!state.error.isNullOrBlank()) {
                item(key = "error") {
                    ErrorStateCard(
                        title = if (state.requiresZfLogin) "需要连接校园账号" else "自动同步未完成",
                        message = state.error.orEmpty(),
                        primaryLabel = if (state.requiresZfLogin) {
                            if (!state.casConnected) "一键连接校园账号" else "连接教务自动拉取"
                        } else {
                            "重新同步"
                        },
                        onPrimary = {
                            if (state.requiresZfLogin) onOpenLogin(state.preferredLoginKind) else viewModel.refresh()
                        },
                    )
                }
            }

            if (state.loading && state.grades.isEmpty()) {
                item(key = "loading_hero") { SkeletonHeroCard() }
                item(key = "loading_list") { SkeletonListItems(count = 5) }
            } else if (state.grades.isEmpty()) {
                item(key = "empty") {
                    if (!state.zfConnected) {
                        EmptyStateCard(
                            icon = AppIcons.Grade,
                            title = "连接校园账号自动查成绩",
                            message = "支持一次账密一键双登，连接后将自动从正方教务直连拉取全部学期成绩并离线加密缓存。",
                            actionLabel = if (!state.casConnected) "一键连接校园账号" else "连接教务系统",
                            onAction = { onOpenLogin(state.preferredLoginKind) },
                        )
                    } else {
                        EmptyStateCard(
                            icon = AppIcons.Grade,
                            title = "${state.selected.label}暂无成绩记录",
                            message = "系统已从正方教务自动同步成绩。你可以切换其他学期或点击下方重新同步。",
                            actionLabel = "重新自动同步",
                            onAction = viewModel::refresh,
                        )
                    }
                }
            } else if (visibleGrades.isEmpty()) {
                item(key = "filter_empty") {
                    EmptyStateCard(
                        icon = Icons.Rounded.Search,
                        title = "没有符合筛选条件的课程",
                        message = "清空搜索词或切回「默认顺序」查看全部 ${state.grades.size} 门成绩。",
                        actionLabel = "重置筛选",
                        onAction = {
                            keyword = ""
                            sortMode = GradeSortMode.DEFAULT
                        },
                    )
                }
            } else {
                itemsIndexed(
                    items = visibleGrades,
                    key = { idx, g -> "${idx}_${g.xnm}_${g.xqm}_${g.code}_${g.name}_${g.examType}" },
                ) { _, grade ->
                    GradeItemCard(
                        grade = grade,
                        showSemesterBadge = state.selected.isAll,
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
        }
    }

    if (showSimulator) {
        GpaSimulatorSheet(
            existingGrades = state.grades,
            currentStats = state.stats,
            onDismiss = { showSimulator = false },
        )
    }
}

private data class TermTrendPoint(
    val shortLabel: String,
    val gpa: Double,
    val avg: Double,
    val count: Int,
)

@Composable
private fun GpaTrendChartCard(grades: List<ZfGrade>) {
    val points = remember(grades) {
        grades.groupBy { g ->
            val y = g.xnm.trim()
            val q = ZfGradeParser.normalizeXqm(g.xqm) ?: g.xqm.trim()
            y to q
        }.filterKeys { (y, q) -> y.toIntOrNull() != null && q.isNotBlank() }
            .entries
            .sortedWith(compareBy<Map.Entry<Pair<String, String>, List<ZfGrade>>> { it.key.first.toIntOrNull() ?: 0 }.thenBy { it.key.second.toIntOrNull() ?: 0 })
            .mapNotNull { (k, list) ->
                val st = ZfGradeParser.stats(list)
                val gpa = st.gpa ?: return@mapNotNull null
                TermTrendPoint(
                    shortLabel = ZfSemesterOption.shortOf(k.first, k.second),
                    gpa = gpa,
                    avg = st.weightedAvg ?: 0.0,
                    count = list.size,
                )
            }
    }
    if (points.size < 2) return

    val lineColor = MaterialTheme.colorScheme.primary
    val fillBrush = Brush.verticalGradient(
        colors = listOf(lineColor.copy(alpha = 0.22f), Color.Transparent),
    )
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.38f)

    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(AppIcons.TrendingUp, contentDescription = null, tint = lineColor, modifier = Modifier.size(18.dp))
            Text("各学期绩点走势", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            val delta = points.last().gpa - points.first().gpa
            Text(
                text = if (delta >= 0) "+%.2f".format(delta) else "%.2f".format(delta),
                style = MaterialTheme.typography.labelMedium.tabular(),
                fontWeight = FontWeight.Bold,
                color = if (delta >= 0) lineColor else MaterialTheme.colorScheme.error,
            )
        }
        Spacer(Modifier.height(12.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(104.dp),
        ) {
            val minG = (points.minOf { it.gpa } - 0.35).coerceAtLeast(0.0)
            val maxG = (points.maxOf { it.gpa } + 0.35).coerceAtLeast(minG + 0.5)
            val padX = 24f
            val padY = 14f
            val usableW = (size.width - padX * 2).coerceAtLeast(1f)
            val usableH = (size.height - padY * 2).coerceAtLeast(1f)

            for (i in 0..2) {
                val y = padY + usableH * (i / 2f)
                drawLine(gridColor, Offset(padX, y), Offset(size.width - padX, y), strokeWidth = 1f)
            }

            val coords = points.mapIndexed { idx, pt ->
                val x = padX + usableW * (idx.toFloat() / (points.size - 1).coerceAtLeast(1))
                val norm = ((pt.gpa - minG) / (maxG - minG)).toFloat().coerceIn(0f, 1f)
                val y = padY + usableH * (1f - norm)
                Offset(x, y)
            }

            val fillPath = Path().apply {
                moveTo(coords.first().x, size.height - padY)
                coords.forEach { lineTo(it.x, it.y) }
                lineTo(coords.last().x, size.height - padY)
                close()
            }
            drawPath(fillPath, brush = fillBrush)

            val strokePath = Path().apply {
                coords.forEachIndexed { idx, p ->
                    if (idx == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
                }
            }
            drawPath(strokePath, color = lineColor, style = Stroke(width = 5f, cap = StrokeCap.Round))
            coords.forEach { p ->
                drawCircle(Color.White, radius = 9f, center = p)
                drawCircle(lineColor, radius = 6f, center = p)
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            points.forEach { pt ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "%.2f".format(pt.gpa),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        fontWeight = FontWeight.Bold,
                        color = lineColor,
                    )
                    Text(
                        text = pt.shortLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private data class HypotheticalCourse(
    val id: Long,
    val name: String,
    val credit: Double,
    val score: Double,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GpaSimulatorSheet(
    existingGrades: List<ZfGrade>,
    currentStats: GradeStats,
    onDismiss: () -> Unit,
) {
    val added = remember { mutableStateListOf<HypotheticalCourse>() }
    var courseName by remember { mutableStateOf("") }
    var creditText by remember { mutableStateOf("2.0") }
    var scoreText by remember { mutableStateOf("90") }

    val simulated = remember(existingGrades, added.toList()) {
        val extras = added.map { h ->
            val gp = ((h.score - 50.0) / 10.0).coerceIn(0.0, 5.0)
            ZfGrade(
                name = h.name,
                scoreText = h.score.toString(),
                score = h.score,
                credit = h.credit,
                gradePoint = if (h.score < 60.0) 0.0 else gp,
            )
        }
        ZfGradeParser.stats(existingGrades + extras)
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("GPA 模拟算分器", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("当前绩点 / 均分", style = MaterialTheme.typography.labelSmall)
                        Text(
                            "${currentStats.gpa?.let { "%.2f".format(it) } ?: "—"} / ${currentStats.weightedAvg?.let { "%.1f".format(it) } ?: "—"}",
                            style = MaterialTheme.typography.titleMedium.tabular(),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text("→", style = MaterialTheme.typography.titleLarge)
                    Column(horizontalAlignment = Alignment.End) {
                        Text("预计绩点 / 均分", style = MaterialTheme.typography.labelSmall)
                        Text(
                            "${simulated.gpa?.let { "%.2f".format(it) } ?: "—"} / ${simulated.weightedAvg?.let { "%.1f".format(it) } ?: "—"}",
                            style = MaterialTheme.typography.titleLarge.tabular(),
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = courseName,
                    onValueChange = { courseName = it },
                    label = { Text("预估课程名") },
                    singleLine = true,
                    modifier = Modifier.weight(1.4f),
                )
                OutlinedTextField(
                    value = creditText,
                    onValueChange = { creditText = it },
                    label = { Text("学分") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(0.75f),
                )
                OutlinedTextField(
                    value = scoreText,
                    onValueChange = { scoreText = it },
                    label = { Text("分数") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(0.8f),
                )
            }

            Button(
                onClick = {
                    val cr = creditText.toDoubleOrNull() ?: return@Button
                    val sc = scoreText.toDoubleOrNull() ?: return@Button
                    if (cr > 0.0 && sc in 0.0..100.0) {
                        added += HypotheticalCourse(
                            id = System.nanoTime(),
                            name = courseName.trim().ifBlank { "模拟课程 ${added.size + 1}" },
                            credit = cr,
                            score = sc,
                        )
                        courseName = ""
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("加入模拟测算")
            }

            if (added.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    added.forEach { item ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(item.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                Text(
                                    "${item.credit}学分 · ${item.score.toInt()}分",
                                    style = MaterialTheme.typography.labelMedium.tabular(),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                IconButton(
                                    onClick = { added.remove(item) },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "移除", modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }

            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().padding(bottom = 18.dp),
            ) {
                Text("关闭")
            }
        }
    }
}

@Composable
private fun GradeSummaryHero(
    semesterLabel: String,
    stats: GradeStats,
    grades: List<ZfGrade>,
    updatedAtMillis: Long,
) {
    val buckets = remember(grades) {
        var exc = 0
        var good = 0
        var mid = 0
        var pass = 0
        var fail = 0
        grades.forEach { g ->
            val est = g.score ?: GradeScale.estimatedScore(g.scoreText)
            when {
                g.passed == false || (est != null && est < 60.0) -> fail++
                est != null && est >= 90.0 -> exc++
                est != null && est >= 80.0 -> good++
                est != null && est >= 70.0 -> mid++
                est != null || g.passed == true -> pass++
            }
        }
        listOf(
            Triple("90+", exc, Color(0xFF1E8E3E)),
            Triple("80+", good, Color(0xFF1A73E8)),
            Triple("70+", mid, Color(0xFF9334E6)),
            Triple("60+", pass, Color(0xFFF9AB00)),
            Triple("<60", fail, Color(0xFFD93025)),
        ).filter { it.second > 0 }
    }
    val gradient = Brush.linearGradient(
        colors = listOf(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.9f),
        ),
    )

    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.12f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(gradient)
                .padding(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(semesterLabel, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                FreshnessBadge(updatedAtMillis = updatedAtMillis)
            }
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                KpiMetric(
                    label = "加权均分",
                    value = stats.weightedAvg?.let { "%.2f".format(it) } ?: "—",
                    numeric = stats.weightedAvg,
                )
                KpiMetric(
                    label = "平均绩点",
                    value = stats.gpa?.let { "%.2f".format(it) } ?: "—",
                    numeric = stats.gpa,
                )
                KpiMetric("已获学分", "${stats.creditEarned}/${stats.creditTotal}")
                KpiMetric("门数", "${stats.count}")
            }
            if (buckets.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    buckets.forEach { (_, count, tint) ->
                        Box(
                            modifier = Modifier
                                .weight(count.toFloat())
                                .height(8.dp)
                                .background(tint.copy(alpha = 0.88f)),
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = buckets.joinToString(" · ") { "${it.first} ${it.second}门" },
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                )
            }
            if (stats.failedCount > 0) {
                Spacer(Modifier.height(10.dp))
                StatusPill(
                    text = "有 ${stats.failedCount} 门未通过",
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }
}

@Composable
private fun KpiMetric(
    label: String,
    value: String,
    numeric: Double? = null,
) {
    Column {
        if (numeric != null) {
            AnimatedNumberText(
                targetValue = numeric,
                formatter = { "%.2f".format(it) },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        } else {
            Text(value, style = MaterialTheme.typography.titleLarge.tabular(), fontWeight = FontWeight.Bold)
        }
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
        )
    }
}

@Composable
private fun GradeItemCard(
    grade: ZfGrade,
    showSemesterBadge: Boolean,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val failed = grade.passed == false
    val semesterTag = remember(grade.xnm, grade.xqm) {
        val y = grade.xnm.trim()
        val q = ZfGradeParser.normalizeXqm(grade.xqm) ?: grade.xqm.trim()
        if (y.toIntOrNull() != null && q.isNotBlank()) ZfSemesterOption.shortOf(y, q) else ""
    }
    BentoCard(
        modifier = modifier.fillMaxWidth(),
        containerColor = if (failed) {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        onClick = { expanded = !expanded },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(grade.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                val meta = listOfNotNull(
                    semesterTag.takeIf { showSemesterBadge && it.isNotBlank() },
                    grade.credit?.let { "学分 $it" },
                    grade.gradePoint?.let { "绩点 $it" },
                    grade.courseType.takeIf { it.isNotBlank() },
                    grade.examType.takeIf { it.isNotBlank() && grade.isRetake },
                ).joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(
                        meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = grade.scoreLabel,
                style = MaterialTheme.typography.headlineSmall.tabular(),
                color = when (grade.passed) {
                    false -> MaterialTheme.colorScheme.error
                    true -> MaterialTheme.colorScheme.primary
                    null -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column {
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                val details = buildList {
                    if (semesterTag.isNotBlank()) add("学期" to ZfSemesterOption.labelOf(grade.xnm, ZfGradeParser.normalizeXqm(grade.xqm) ?: grade.xqm))
                    if (grade.teacher.isNotBlank()) add("教师" to grade.teacher)
                    if (grade.college.isNotBlank()) add("开课学院" to grade.college)
                    if (grade.examType.isNotBlank()) add("考试性质" to grade.examType)
                    if (grade.note.isNotBlank()) add("备注" to grade.note)
                    grade.extra.take(6).forEach { add(it.label to it.value) }
                }
                details.forEach { (k, v) ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(k, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(v, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
