package com.japt.pocket.v2.feature.grades

import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor
import com.japt.pocket.v2.core.designsystem.appTopBarColors
import com.japt.pocket.v2.core.designsystem.liquidGlassTopBar

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandIn
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkOut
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
import com.japt.pocket.v2.core.designsystem.sheetImeAndNavBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.AnimatedNumberText
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.FreshnessBadge
import com.japt.pocket.v2.core.designsystem.SkeletonHeroCard
import com.japt.pocket.v2.core.designsystem.SkeletonListItems
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.zf.GradeCacheCommitter
import com.japt.pocket.v2.data.zf.GradeRepository
import com.japt.pocket.v2.data.zf.GradeScale
import com.japt.pocket.v2.data.zf.GradeSnapshot
import com.japt.pocket.v2.data.zf.GradeStats
import com.japt.pocket.v2.data.zf.ZfGrade
import com.japt.pocket.v2.data.zf.ZfGradeParser
import com.japt.pocket.v2.data.zf.ZfGradeSyncPolicy
import com.japt.pocket.v2.data.zf.ZfResponseChecks
import com.japt.pocket.v2.data.zf.ZfSemesterOption
import com.japt.pocket.v2.domain.auth.AuthKind
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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

/**
 * 切学期时同步进入“新学期、无派生数据、加载中”的状态。
 * 旧成绩/统计/时间戳必须在同一个更新里清空，不能留给异步缓存读取或网络请求期间展示。
 */
internal fun GradeUiState.beginSemesterSwitch(option: ZfSemesterOption): GradeUiState =
    copy(
        selected = option,
        grades = emptyList(),
        stats = GradeStats(),
        updatedAtMillis = 0L,
        loading = true,
        syncHint = null,
        error = null,
        requiresZfLogin = false,
    )

/** 快照归属的学期必须与界面当前选中的学期一致；归属不符的缓存按未命中处理。 */
internal fun GradeSnapshot.matchesSemester(option: ZfSemesterOption): Boolean =
    ZfGradeSyncPolicy.canonicalSemester(ZfSemesterOption(xnm, xqm)) ==
        ZfGradeSyncPolicy.canonicalSemester(option)

/**
 * 仅当当前选中仍为 [option] 时套用缓存；错学期快照被忽略并清成空态，绝不让旧数据挂到新标题下。
 * 这里只负责派生数据，加载态由调用方按是否存在后续网络请求统一收尾。
 */
internal fun GradeUiState.withCachedSemester(
    option: ZfSemesterOption,
    snapshot: GradeCacheCommitter.CachedGradeSnapshot?,
): GradeUiState {
    if (selected != option) return this
    val valid = snapshot?.takeIf { it.snapshot.matchesSemester(option) }
    return copy(
        grades = valid?.snapshot?.grades.orEmpty(),
        stats = valid?.let { ZfGradeParser.stats(it.snapshot.grades) } ?: GradeStats(),
        updatedAtMillis = valid?.updatedAtMillis ?: 0L,
    )
}

@HiltViewModel
class GradeViewModel @Inject constructor(
    private val gradeRepository: GradeRepository,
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
    private var lastZfAccountEpoch: Long = authSession.zfAccountEpoch.value
    /** 每次用户切换/发起新同步都递增；旧任务在提交缓存与更新界面前都要校验，避免旧响应覆盖新选择。 */
    private var runGeneration: Long = 0L
    private var userSelectedOnce: Boolean = false
    /** 正在事务式提交缓存（含可能的中途回滚）；此时缓存观察者看到的中间态不能直接套到界面。 */
    @Volatile
    private var activeCommits: Int = 0

    init {
        // 1. 持续监听本地加密缓存（同步完成后立刻反映到界面）
        viewModelScope.launch {
            gradeRepository.observeLatest().collect { latest ->
                if (activeCommits > 0) return@collect
                if (latest == null) {
                    // 缓存被清空：退出登录或切换账号。仅靠数据库清空还不够——同一个 ViewModel 可能继续存活，
                    // 必须丢弃内存中的旧账号成绩，等新会话重新同步（在途任务由会话状态变化负责取消失效）。
                    runGeneration++
                    userSelectedOnce = false
                    _state.update { cur ->
                        cur.copy(
                            semesters = ZfGradeParser.fallbackSemesters(),
                            selected = ZfSemesterOption.ALL,
                            grades = emptyList(),
                            stats = GradeStats(),
                            updatedAtMillis = 0L,
                            loading = false,
                            syncHint = null,
                            error = null,
                            requiresZfLogin = false,
                        )
                    }
                    return@collect
                }
                val snap = latest.snapshot
                val opt = ZfSemesterOption(snap.xnm, snap.xqm)
                _state.update { cur ->
                    val fromGrades = ZfGradeParser.extractSemestersFromGrades(snap.grades)
                    val mergedSemesters = mergeSemesters(listOf(opt) + fromGrades, cur.semesters)
                    // 只有当前选中的就是该快照，或冷启动尚未进行任何用户选择/同步时，才允许把 KEY_LATEST 套到界面，
                    // 避免后台写入的另一学期快照把用户正在查看的学期顶掉。
                    val shouldApply = (cur.selected.key == opt.key && latest.updatedAtMillis >= cur.updatedAtMillis) ||
                        (!userSelectedOnce && cur.selected.isAll && cur.grades.isEmpty())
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
                authSession.zfAccountEpoch,
            ) { kinds, version, accountEpoch ->
                GradeSessionSignal(AuthKind.CAS in kinds, AuthKind.ZF in kinds, version, accountEpoch)
            }.distinctUntilChanged().collect { signal ->
                val (casConn, connected, version, accountEpoch) = signal
                val accountChanged = accountEpoch != lastZfAccountEpoch
                if (accountChanged) {
                    // 账号代次不可复用：立即丢弃旧账号的内存 UI 与在途任务，即使缓存清空稍后才落库。
                    lastZfAccountEpoch = accountEpoch
                    runGeneration++
                    syncJob?.cancel()
                    syncJob = null
                    lastSyncedZfVersion = Long.MIN_VALUE
                    userSelectedOnce = false
                    _state.update {
                        GradeUiState(
                            casConnected = casConn,
                            zfConnected = connected,
                            semesters = ZfGradeParser.fallbackSemesters(),
                        )
                    }
                } else {
                    _state.update {
                        it.copy(
                            casConnected = casConn,
                            zfConnected = connected,
                            requiresZfLogin = if (connected) false else it.requiresZfLogin,
                            error = if (connected && it.requiresZfLogin) null else it.error,
                        )
                    }
                }
                if (!connected) {
                    // 教务会话已断开/切换身份：旧账号的在途同步不得继续写缓存或回填界面。
                    runGeneration++
                    syncJob?.cancel()
                    syncJob = null
                    _state.update { it.copy(loading = false, syncHint = null) }
                    return@collect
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
        userSelectedOnce = true
        val generation = ++runGeneration
        syncJob?.cancel()
        syncJob = null
        _state.update { it.beginSemesterSwitch(option) }
        viewModelScope.launch {
            if (!loadCachedFor(option, generation)) return@launch
            if (authSession.isConnected(AuthKind.ZF)) {
                if (option.isAll) autoCrawlGrades() else refreshSelected(option)
            } else {
                _state.update { cur ->
                    if (generation != runGeneration || cur.selected != option) cur
                    else cur.copy(loading = false, syncHint = null)
                }
            }
        }
    }

    /** 返回用户本次同步的真实 Job；教务未连接或已有同步在途时不产生可绑定任务。 */
    fun refresh(): Job? {
        if (!authSession.isConnected(AuthKind.ZF)) {
            _state.update {
                it.copy(
                    requiresZfLogin = true,
                    error = "请先连接正方教务系统，连接后将自动同步全部学期成绩。",
                )
            }
            return null
        }
        val target = _state.value.selected
        if (target.isAll) {
            return autoCrawlGrades()
        } else {
            return refreshSelected(target)
        }
    }

    /**
     * 自动爬取策略（100% 原生直连）：
     * 1. 拉取成绩查询页 HTML 解析真实可选学期；
     * 2. 优先一次请求「全部学期」（xnm="", xqm=""）拿齐所有成绩，并按学期拆分预缓存；
     * 3. 若学校教务不允许空参数查询，则自动依次探测最近 3 个已开始的真实学期直至拿到成绩。
     */
    private fun autoCrawlGrades(): Job? {
        if (syncJob?.isActive == true) return null
        val generation = ++runGeneration
        val job = viewModelScope.launch {
            if (generation != runGeneration) return@launch
            _state.update {
                if (generation != runGeneration) it else it.copy(
                    loading = true,
                    syncHint = "正在从正方教务自动同步成绩…",
                    error = null,
                    requiresZfLogin = false,
                )
            }
            try {
                // 并发拉取可选学期列表与全部学期成绩（2 RTT → 1 RTT），两路接口互不依赖。
                var allProbeError: AppError? = null
                val (discovered, allGrades) = coroutineScope {
                    val semestersTask = async { gradeRepository.fetchAvailableSemesters() }
                    val gradesTask = async {
                        try {
                            gradeRepository.fetchGrades("", "")
                        } catch (e: AppError.Parse) {
                            allProbeError = e
                            emptyList()
                        } catch (e: AppError.Business) {
                            if (ZfResponseChecks.isPermissionDeniedMessage(e.message.orEmpty())) throw e
                            allProbeError = e
                            emptyList()
                        }
                    }
                    semestersTask.await() to gradesTask.await()
                }
                ensureActive()
                if (generation != runGeneration) return@launch
                if (discovered.isNotEmpty()) {
                    _state.update { cur ->
                        if (generation != runGeneration) cur
                        else cur.copy(semesters = mergeSemesters(discovered, cur.semesters))
                    }
                }

                if (allGrades.isNotEmpty()) {
                    val now = System.currentTimeMillis()
                    ensureActive()
                    commitInOrder(ZfGradeSyncPolicy.planAllCaches(allGrades, now), now, generation)
                        .getOrElse { throw it }
                    if (generation != runGeneration) return@launch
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
                        if (generation != runGeneration) it else it.copy(
                            loading = false,
                            syncHint = null,
                            error = null,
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
                var anyConcreteSucceeded = false
                var lastConcreteError: AppError? = null
                for (opt in concreteCandidates) {
                    ensureActive()
                    if (generation != runGeneration) return@launch
                    _state.update { if (generation != runGeneration) it else it.copy(syncHint = "正在自动同步 ${opt.label} 成绩…") }
                    try {
                        val parsed = gradeRepository.fetchGrades(opt.xnm, opt.xqm)
                        ensureActive()
                        anyConcreteSucceeded = true
                        if (parsed.isNotEmpty()) {
                            hitOption = opt
                            hitGrades = parsed
                            break
                        }
                    } catch (e: AppError.Parse) {
                        lastConcreteError = e
                    } catch (e: AppError.Business) {
                        lastConcreteError = e
                    }
                }
                if (hitOption == null && !anyConcreteSucceeded && allProbeError != null) {
                    throw (lastConcreteError ?: allProbeError)
                }

                if (hitOption != null) {
                    val now = System.currentTimeMillis()
                    ensureActive()
                    commitInOrder(ZfGradeSyncPolicy.planFallbackCache(hitOption, hitGrades), now, generation)
                        .getOrElse { throw it }
                    if (generation != runGeneration) return@launch
                    _state.update {
                        if (generation != runGeneration) it else it.copy(
                            loading = false,
                            syncHint = null,
                            error = null,
                            selected = hitOption,
                            grades = hitGrades,
                            stats = ZfGradeParser.stats(hitGrades),
                            updatedAtMillis = now,
                        )
                    }
                } else {
                    // 全部学期与候选学期都没有拿到任何成绩：保留旧缓存与旧界面，只提示，不把空响应当成“真实无数据”。
                    if (generation != runGeneration) return@launch
                    _state.update {
                        if (generation != runGeneration) it else it.copy(
                            loading = false,
                            syncHint = null,
                            error = "教务暂未返回成绩（可能尚未出分或接口未返回数据），已保留本地缓存。",
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                _state.update {
                    if (generation != runGeneration) it else it.copy(
                        loading = false,
                        syncHint = null,
                        error = e.toUserMessage(),
                        requiresZfLogin = true,
                    )
                }
            } catch (e: Throwable) {
                _state.update {
                    if (generation != runGeneration) it else it.copy(
                        loading = false,
                        syncHint = null,
                        error = e.toUserMessage(),
                    )
                }
            }
        }
        syncJob = job
        return job
    }

    private fun refreshSelected(target: ZfSemesterOption): Job {
        userSelectedOnce = true
        syncJob?.cancel()
        val generation = ++runGeneration
        val job = viewModelScope.launch {
            if (generation != runGeneration || _state.value.selected != target) return@launch
            _state.update {
                if (generation != runGeneration || it.selected != target) it else it.copy(
                    loading = true,
                    syncHint = "正在同步 ${target.label} 成绩…",
                    error = null,
                    requiresZfLogin = false,
                )
            }
            try {
                val parsed = gradeRepository.fetchGrades(target.xnm, target.xqm)
                ensureActive()
                if (generation != runGeneration || _state.value.selected != target) return@launch
                val now = System.currentTimeMillis()
                if (parsed.isEmpty()) {
                    // 已选学期的显式空列表：本地有旧成绩时不静默清空（防止网关/教务异常空成功造成数据丢失）；
                    // 本地本来就没有该学期成绩时，仍按真实空结果展示。
                    val knownGrades = if (_state.value.selected == target) {
                        _state.value.grades
                    } else {
                        gradeRepository.getCached(target)?.snapshot?.grades.orEmpty()
                    }
                    if (knownGrades.isEmpty()) {
                        commitInOrder(ZfGradeSyncPolicy.planSelectedCaches(target, parsed), now, generation)
                            .getOrElse { throw it }
                    }
                    if (generation != runGeneration || _state.value.selected != target) return@launch
                    _state.update { cur ->
                        if (generation != runGeneration || cur.selected != target) {
                            cur.copy(loading = false, syncHint = null)
                        } else if (knownGrades.isNotEmpty()) {
                            cur.copy(
                                loading = false,
                                syncHint = null,
                                error = "教务返回了空成绩列表，已保留本地缓存；如确认成绩已被清空，请稍后重试。",
                            )
                        } else {
                            cur.copy(
                                loading = false,
                                syncHint = null,
                                error = null,
                                grades = emptyList(),
                                stats = GradeStats(),
                                updatedAtMillis = now,
                            )
                        }
                    }
                    return@launch
                }
                // 只有拿到合法且完整的响应后才在提交锁内一次性写入缓存；失败/取消不会走到这里。
                commitInOrder(ZfGradeSyncPolicy.planSelectedCaches(target, parsed), now, generation)
                    .getOrElse { throw it }
                if (generation != runGeneration || _state.value.selected != target) return@launch
                _state.update { cur ->
                    if (generation != runGeneration || cur.selected != target) {
                        cur.copy(loading = false, syncHint = null)
                    } else {
                        cur.copy(
                            loading = false,
                            syncHint = null,
                            error = null,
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
                    if (generation != runGeneration || cur.selected != target) {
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
                    if (generation != runGeneration || cur.selected != target) {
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
        syncJob = job
        return job
    }

    /**
     * 串行化的缓存提交段：先校验代次，再在 NonCancellable + Mutex 中整批写入（失败由 committer 回滚）。
     * 取消若发生在网络/解析阶段会直接抛出，不会进入这里；一旦进入提交段则要么完整写入，要么回滚旧快照。
     */
    private suspend fun commitInOrder(
        plan: List<Pair<String, GradeSnapshot>>,
        now: Long,
        generation: Long,
    ): Result<Unit> {
        if (generation != runGeneration) return Result.failure(CancellationException("成绩同步已被新的请求取代"))
        val expectedAccountEpoch = authSession.zfAccountEpoch.value
        activeCommits += 1
        try {
            return gradeRepository.commitSnapshots(
                plan = plan,
                now = now,
                expectedAccountEpoch = expectedAccountEpoch,
                stillValid = { generation == runGeneration },
            )
        } finally {
            activeCommits = (activeCommits - 1).coerceAtLeast(0)
        }
    }

    /** 返回 true 仅表示这次读取仍属于当前选中代次，可以继续发起对应学期的网络刷新。 */
    private suspend fun loadCachedFor(option: ZfSemesterOption, generation: Long): Boolean {
        currentCoroutineContext().ensureActive()
        val snap = try {
            gradeRepository.getCached(option)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // 缓存读取/解密失败等价于未命中：继续尝试网络刷新；未连接教务时由调用方结束加载态。
            null
        }
        if (generation != runGeneration || _state.value.selected != option) return false
        _state.update { cur ->
            if (generation != runGeneration || cur.selected != option) cur
            else cur.withCachedSemester(option, snap)
        }
        return generation == runGeneration && _state.value.selected == option
    }

    private fun mergeSemesters(
        primary: List<ZfSemesterOption>,
        fallback: List<ZfSemesterOption>,
    ): List<ZfSemesterOption> {
        val concrete = (primary + fallback)
            .map { ZfGradeSyncPolicy.canonicalSemester(it) }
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
        val optYear = option.xnm.trim()
        val optTerm = ZfGradeParser.normalizeXqm(option.xqm) ?: option.xqm.trim()
        return gYear == optYear && gTerm == optTerm
    }

    private fun cacheKey(opt: ZfSemesterOption): String = ZfGradeSyncPolicy.cacheKey(opt)

    companion object {
        const val KEY_LATEST = ZfGradeSyncPolicy.KEY_LATEST
    }
}

private data class GradeSessionSignal(
    val casConnected: Boolean,
    val zfConnected: Boolean,
    val sessionVersion: Long,
    val accountEpoch: Long,
)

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
    val reduceMotion = rememberReduceMotion()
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
    val keyedVisibleGrades = remember(visibleGrades) {
        val seen = HashMap<String, Int>(visibleGrades.size)
        visibleGrades.map { g ->
            val base = "${g.xnm}_${g.xqm}_${g.code}_${g.name}_${g.examType}_${g.scoreText}"
            val occ = seen.merge(base, 1, Int::plus) ?: 1
            (if (occ == 1) base else "${base}_$occ") to g
        }
    }

    var showSimulator by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        topBar = {
            TopAppBar(
                modifier = Modifier.liquidGlassTopBar(),
                colors = appTopBarColors(),
                title = { Text("成绩与绩点分析") },
                navigationIcon = {
                    AppleGlassBackButton(onBack)
                },
                actions = {
                    if (state.grades.isNotEmpty()) {
                        IconButton(onClick = { showSimulator = true }) {
                            MorphIcon(AppIcons.Calculate, contentDescription = "GPA 模拟算分")
                        }
                    }
                },
            )
        },
    ) { padding ->
        HyperPullToRefreshBox(
            onRefreshJob = { viewModel.refresh() },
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
                        HyperTextField(
                            value = keyword,
                            onValueChange = { keyword = it },
                            placeholder = { Text("搜索课程名 / 教师 / 课程性质") },
                            leadingIcon = { MorphIcon(AppIcons.Search, contentDescription = null, size = 20.dp) },
                            trailingIcon = if (keyword.isNotEmpty()) {
                                {
                                    IconButton(onClick = { keyword = "" }) {
                                        MorphIcon(AppIcons.Close, contentDescription = "清除搜索", size = 18.dp)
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
                            title = "登录教务查看成绩",
                            message = "登录后同步各学期成绩与绩点",
                            actionLabel = if (!state.casConnected) "登录校园账号" else "登录教务",
                            onAction = { onOpenLogin(state.preferredLoginKind) },
                        )
                    } else {
                        EmptyStateCard(
                            icon = AppIcons.Grade,
                            title = "${state.selected.label}暂无成绩",
                            message = "切换学期或下拉刷新重试",
                            actionLabel = "刷新",
                            onAction = viewModel::refresh,
                        )
                    }
                }
            } else if (visibleGrades.isEmpty()) {
                item(key = "filter_empty") {
                    EmptyStateCard(
                        icon = AppIcons.Search,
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
                items(
                    items = keyedVisibleGrades,
                    key = { (stableKey, _) -> stableKey },
                ) { (_, grade) ->
                    GradeItemCard(
                        grade = grade,
                        showSemesterBadge = state.selected.isAll,
                        modifier = Modifier.animateItem(
                            fadeInSpec = if (reduceMotion) snap() else AppMotion.enterSpec(),
                            placementSpec = if (reduceMotion) snap() else AppMotion.settleSpec(),
                            fadeOutSpec = if (reduceMotion) snap() else AppMotion.exitSpec(),
                        ),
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
                    count = st.count,
                )
            }
    }
    if (points.size < 2) return

    val lineColor = MaterialTheme.colorScheme.primary
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.38f)

    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MorphIcon(AppIcons.TrendingUp, contentDescription = null, tint = lineColor, size = 18.dp)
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
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(104.dp)
                .drawWithCache {
                    val minG = (points.minOf { it.gpa } - 0.35).coerceAtLeast(0.0)
                    val maxG = (points.maxOf { it.gpa } + 0.35).coerceAtLeast(minG + 0.5)
                    val padY = 14f
                    val usableH = (size.height - padY * 2).coerceAtLeast(1f)
                    val coords = points.mapIndexed { idx, pt ->
                        val x = size.width * (idx + 0.5f) / points.size.coerceAtLeast(1)
                        val norm = ((pt.gpa - minG) / (maxG - minG)).toFloat().coerceIn(0f, 1f)
                        val y = padY + usableH * (1f - norm)
                        Offset(x, y)
                    }
                    val fillBrush = Brush.verticalGradient(
                        colors = listOf(lineColor.copy(alpha = 0.22f), Color.Transparent),
                    )
                    val fillPath = Path().apply {
                        moveTo(coords.first().x, size.height - padY)
                        coords.forEach { lineTo(it.x, it.y) }
                        lineTo(coords.last().x, size.height - padY)
                        close()
                    }
                    val strokePath = Path().apply {
                        coords.forEachIndexed { idx, p ->
                            if (idx == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
                        }
                    }
                    val strokeStyle = Stroke(width = 5f, cap = StrokeCap.Round)
                    onDrawBehind {
                        for (i in 0..2) {
                            val y = padY + usableH * (i / 2f)
                            drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                        }
                        drawPath(fillPath, brush = fillBrush)
                        drawPath(strokePath, color = lineColor, style = strokeStyle)
                        coords.forEach { p ->
                            drawCircle(Color.White, radius = 9f, center = p)
                            drawCircle(lineColor, radius = 6f, center = p)
                        }
                    }
                },
        )
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            points.forEach { pt ->
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "%.2f".format(pt.gpa),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        fontWeight = FontWeight.Bold,
                        color = lineColor,
                        maxLines = 1,
                        softWrap = false,
                    )
                    Text(
                        text = pt.shortLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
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
                code = "__sim__${h.id}",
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
                .sheetImeAndNavBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("GPA 模拟算分器", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            PrecisionSurface(
                shape = MaterialTheme.shapes.large,
                containerColor = MaterialTheme.colorScheme.primaryContainer,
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
                            style = MaterialTheme.typography.titleLarge.tabular(),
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

            HyperTextField(
                value = courseName,
                onValueChange = { courseName = it },
                label = { Text("预估课程名") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                HyperTextField(
                    value = creditText,
                    onValueChange = { creditText = it },
                    label = { Text("学分") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                HyperTextField(
                    value = scoreText,
                    onValueChange = { scoreText = it },
                    label = { Text("分数") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = if (added.isEmpty()) 16.dp else 0.dp),
            ) {
                HyperSecondaryButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(0.75f),
                ) {
                    Text("关闭", maxLines = 1, softWrap = false)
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
                    modifier = Modifier.weight(1.25f),
                ) {
                    MorphIcon(AppIcons.Add, contentDescription = null, size = 18.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("加入模拟测算", maxLines = 1, softWrap = false)
                }
            }

            if (added.isNotEmpty()) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(bottom = 16.dp),
                ) {
                    added.forEach { item ->
                        Surface(
                            shape = RoundedCornerShape(AppRadii.Control),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    item.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "${item.credit}学分 · ${item.score.toInt()}分",
                                    style = MaterialTheme.typography.labelMedium.tabular(),
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                IconButton(
                                    onClick = { added.remove(item) },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    MorphIcon(AppIcons.Delete, contentDescription = "移除", size = 16.dp)
                                }
                            }
                        }
                    }
                }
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
        // 等级分布与统计口径一致：同一课程的正常/补考/重修记录只取一条有效成绩，避免重复计数。
        ZfGradeParser.effectiveGrades(grades).forEach { g ->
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    semesterLabel,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                FreshnessBadge(updatedAtMillis = updatedAtMillis)
            }
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                KpiMetric(
                    label = "加权均分",
                    value = stats.weightedAvg?.let { "%.2f".format(it) } ?: "—",
                    numeric = stats.weightedAvg,
                    modifier = Modifier.weight(1f),
                )
                KpiMetric(
                    label = "平均绩点",
                    value = stats.gpa?.let { "%.2f".format(it) } ?: "—",
                    numeric = stats.gpa,
                    modifier = Modifier.weight(1f),
                )
                KpiMetric("已获学分", "${stats.creditEarned}/${stats.creditTotal}", modifier = Modifier.weight(1.1f))
                KpiMetric("门数", "${stats.count}", modifier = Modifier.weight(0.65f))
            }
            if (buckets.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .clip(RoundedCornerShape(AppRadii.Pill)),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    buckets.forEach { (_, count, tint) ->
                        Box(
                            modifier = Modifier
                                .weight(count.toFloat())
                                .height(7.dp)
                                .background(tint.copy(alpha = 0.88f)),
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = buckets.joinToString(" · ") { "${it.first} ${it.second}门" },
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (stats.failedCount > 0) {
                Spacer(Modifier.height(10.dp))
                StatusPill(
                    text = "有 ${stats.failedCount} 门未通过",
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    showDot = true,
                    dotColor = MaterialTheme.colorScheme.error,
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
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        if (numeric != null) {
            AnimatedNumberText(
                targetValue = numeric,
                formatter = { "%.2f".format(it) },
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
        } else {
            Text(
                value,
                style = MaterialTheme.typography.titleLarge.tabular(),
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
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
    val reduceMotion = rememberReduceMotion()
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
                    grade.attemptLabel.takeIf { grade.isRetake },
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
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(animationSpec = if (reduceMotion) snap() else AppMotion.followSpec()) +
                expandIn(animationSpec = if (reduceMotion) snap() else AppMotion.followSpec()),
            exit = fadeOut(animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec()) +
                shrinkOut(animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec()),
        ) {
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
