package com.japt.pocket.v2.feature.volunteer

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.ExpressiveSectionHeader
import com.japt.pocket.v2.core.designsystem.FreshnessBadge
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.SkeletonListItems
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.volunteer.VolunteerActivity
import com.japt.pocket.v2.data.volunteer.VolunteerApplyRecord
import com.japt.pocket.v2.data.volunteer.VolunteerDurationSummary
import com.japt.pocket.v2.data.volunteer.VolunteerFormField
import com.japt.pocket.v2.data.volunteer.VolunteerHoursPolicy
import com.japt.pocket.v2.data.volunteer.VolunteerRecord
import com.japt.pocket.v2.data.volunteer.VolunteerRequestPolicy
import com.japt.pocket.v2.data.volunteer.VolunteerRegisterStatus
import com.japt.pocket.v2.data.volunteer.VolunteerRepository
import com.japt.pocket.v2.domain.auth.AuthKind
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class VolunteerUiState(
    val casConnected: Boolean = false,
    val requiresLogin: Boolean = false,
    val activities: List<VolunteerActivity> = emptyList(),
    val myActivities: List<VolunteerActivity> = emptyList(),
    val records: List<VolunteerRecord> = emptyList(),
    val summary: VolunteerDurationSummary? = null,
    val keyword: String = "",
    val onlyAvailable: Boolean = false,
    val updatedAtMillis: Long = 0L,
    val loading: Boolean = false,
    val error: String? = null,
    val toastMessage: String? = null,
    val selectedActivity: VolunteerActivity? = null,
    val selectedRegStatus: VolunteerRegisterStatus? = null,
    val selectedApplyRecord: VolunteerApplyRecord? = null,
    val detailLoading: Boolean = false,
    val signupFields: List<VolunteerFormField>? = null,
    val submitting: Boolean = false,
)

@HiltViewModel
class VolunteerViewModel @Inject constructor(
    private val authSession: AuthSessionController,
    private val repo: VolunteerRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(
        VolunteerUiState(casConnected = authSession.isConnected(AuthKind.CAS)),
    )
    val state: StateFlow<VolunteerUiState> = _state.asStateFlow()

    private var activeTab = 0
    private var loadJob: Job? = null
    private var detailJob: Job? = null
    private var lastCasVersion = Long.MIN_VALUE
    private var lastCasEpoch = Long.MIN_VALUE
    private var refreshSeq = 0L
    private var detailSeq = 0L

    init {
        viewModelScope.launch {
            repo.observeCache().collect { cached ->
                val snap = cached?.value ?: return@collect
                _state.update { cur ->
                    cur.copy(
                        activities = cur.activities.ifEmpty { snap.activities },
                        myActivities = cur.myActivities.ifEmpty { snap.myActivities },
                        records = cur.records.ifEmpty { snap.records },
                        summary = cur.summary ?: snap.summary,
                        updatedAtMillis = maxOf(cur.updatedAtMillis, cached.updatedAtMillis),
                    )
                }
            }
        }
        viewModelScope.launch {
            combine(
                authSession.connectedKinds,
                authSession.casSessionVersion,
                authSession.casAccountEpoch,
            ) { kinds, ver, epoch ->
                Triple(AuthKind.CAS in kinds, ver, epoch)
            }.distinctUntilChanged().collect { (connected, ver, epoch) ->
                val changed = lastCasVersion != Long.MIN_VALUE && ver != lastCasVersion
                val accountChanged = lastCasEpoch != Long.MIN_VALUE && epoch != lastCasEpoch
                lastCasVersion = ver
                lastCasEpoch = epoch
                if (changed || accountChanged) repo.resetSession()
                if (accountChanged) {
                    // 换号/退出：取消旧账号在途任务并清空页面状态，防止旧账号列表、详情、错误串号。
                    refreshSeq++
                    detailSeq++
                    loadJob?.cancel()
                    loadJob = null
                    detailJob?.cancel()
                    detailJob = null
                    _state.value = VolunteerUiState(
                        casConnected = connected,
                        keyword = _state.value.keyword,
                        onlyAvailable = _state.value.onlyAvailable,
                    )
                } else {
                    _state.update {
                        it.copy(
                            casConnected = connected,
                            requiresLogin = if (connected) false else it.requiresLogin,
                        )
                    }
                }
                if (connected) {
                    refreshTab(activeTab, silent = !changed && !accountChanged && _state.value.updatedAtMillis > 0L)
                }
            }
        }
    }

    fun onTabSelected(tab: Int) {
        activeTab = tab
        if (_state.value.casConnected) {
            refreshTab(tab, silent = hasTabData(tab))
        }
    }

    fun refreshCurrent() = refreshTab(activeTab, silent = false)

    fun updateSearch(keyword: String) {
        _state.update { it.copy(keyword = keyword) }
        refreshTab(0, silent = false)
    }

    fun toggleOnlyAvailable(only: Boolean) {
        _state.update { it.copy(onlyAvailable = only) }
        refreshTab(0, silent = false)
    }

    fun openActivity(act: VolunteerActivity) {
        detailJob?.cancel()
        val seq = ++detailSeq
        val epoch = authSession.currentCasAccountEpoch()
        _state.update {
            it.copy(
                selectedActivity = act,
                selectedRegStatus = null,
                selectedApplyRecord = null,
                signupFields = null,
                detailLoading = true,
            )
        }
        detailJob = viewModelScope.launch {
            try {
                val status = repo.checkRegisterStatus(act.id)
                val record = if (status.hasRegistered) {
                    try {
                        repo.fetchApplyRecord(act.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: AppError.ReLoginRequired) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    }
                } else null
                _state.update { cur ->
                    if (!isCurrentDetail(seq, epoch, act.id)) {
                        cur
                    } else {
                        cur.copy(
                            selectedRegStatus = status,
                            selectedApplyRecord = record,
                            detailLoading = false,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { cur ->
                    if (!isCurrentDetail(seq, epoch, act.id)) {
                        cur
                    } else {
                        cur.copy(detailLoading = false, toastMessage = e.toUserMessage())
                    }
                }
            }
        }
    }

    private fun isCurrentDetail(seq: Long, epoch: Long, actId: String): Boolean =
        seq == detailSeq &&
            epoch == authSession.currentCasAccountEpoch() &&
            _state.value.selectedActivity?.id == actId

    fun startSignup(act: VolunteerActivity) {
        if (_state.value.detailLoading) return
        val epoch = authSession.currentCasAccountEpoch()
        val actId = act.id
        viewModelScope.launch {
            _state.update { cur ->
                if (cur.selectedActivity?.id != actId) cur else cur.copy(detailLoading = true)
            }
            try {
                val fields = repo.loadSignupForm(actId)
                _state.update { cur ->
                    if (cur.selectedActivity?.id != actId || epoch != authSession.currentCasAccountEpoch()) {
                        cur
                    } else {
                        cur.copy(signupFields = fields, detailLoading = false)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { cur ->
                    when {
                        epoch != authSession.currentCasAccountEpoch() -> cur
                        cur.selectedActivity?.id != actId -> cur.copy(
                            requiresLogin = e is AppError.ReLoginRequired || cur.requiresLogin,
                        )
                        else -> cur.copy(
                            detailLoading = false,
                            requiresLogin = e is AppError.ReLoginRequired,
                            toastMessage = e.toUserMessage(),
                        )
                    }
                }
            }
        }
    }

    fun submitSignup(hdid: String, answers: Map<String, String>) {
        if (_state.value.submitting) return
        viewModelScope.launch {
            _state.update { it.copy(submitting = true) }
            try {
                val msg = repo.submitSignup(hdid, answers)
                _state.update {
                    it.copy(
                        submitting = false,
                        signupFields = null,
                        selectedRegStatus = VolunteerRegisterStatus(canRegister = false, hasRegistered = true),
                        toastMessage = msg,
                    )
                }
                refreshTab(activeTab, silent = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update {
                    it.copy(
                        submitting = false,
                        requiresLogin = e is AppError.ReLoginRequired,
                        toastMessage = e.toUserMessage(),
                    )
                }
            }
        }
    }

    fun dismissActivity() {
        detailSeq++
        detailJob?.cancel()
        detailJob = null
        _state.update {
            it.copy(
                selectedActivity = null,
                selectedRegStatus = null,
                selectedApplyRecord = null,
                signupFields = null,
                detailLoading = false,
            )
        }
    }

    fun clearToast() {
        _state.update { it.copy(toastMessage = null) }
    }

    private fun refreshTab(tab: Int, silent: Boolean) {
        if (!_state.value.casConnected) return
        loadJob?.cancel()
        val seq = ++refreshSeq
        val epoch = authSession.currentCasAccountEpoch()
        val keyword = _state.value.keyword
        val onlyAvailable = _state.value.onlyAvailable
        loadJob = viewModelScope.launch {
            if (!silent) {
                _state.update {
                    if (!isCurrentRefresh(seq, epoch, tab)) it else it.copy(loading = true, error = null)
                }
            }
            try {
                when (tab) {
                    0 -> {
                        val list = repo.fetchActivities(
                            keyword = keyword,
                            onlyAvailable = onlyAvailable,
                        )
                        if (isCurrentRefresh(seq, epoch, tab)) {
                            _state.update {
                                it.copy(
                                    activities = list,
                                    updatedAtMillis = System.currentTimeMillis(),
                                    loading = false,
                                    error = null,
                                    requiresLogin = false,
                                )
                            }
                        }
                    }
                    1 -> {
                        val mine = repo.fetchMyActivities()
                        if (isCurrentRefresh(seq, epoch, tab)) {
                            _state.update {
                                it.copy(
                                    myActivities = mine,
                                    updatedAtMillis = System.currentTimeMillis(),
                                    loading = false,
                                    error = null,
                                    requiresLogin = false,
                                )
                            }
                        }
                    }
                    else -> coroutineScope {
                        val sumTask = async { captureOutcome { repo.fetchDurationSummary() } }
                        val recTask = async { captureOutcome { repo.fetchActivityRecords() } }
                        val outcome = VolunteerHoursPolicy.combine(sumTask.await(), recTask.await())
                        if (isCurrentRefresh(seq, epoch, tab)) {
                            val message = VolunteerHoursPolicy.errorMessage(outcome)
                            val loginRequired = VolunteerHoursPolicy.requiresLogin(outcome)
                            _state.update { cur ->
                                cur.copy(
                                    summary = outcome.summary.getOrNull() ?: cur.summary,
                                    records = outcome.records.getOrNull() ?: cur.records,
                                    // 任一接口失败都不推进新鲜时间戳；旧数据保留但必须显示错误。
                                    updatedAtMillis = if (outcome.fullySucceeded) System.currentTimeMillis() else cur.updatedAtMillis,
                                    loading = false,
                                    error = message,
                                    requiresLogin = if (outcome.fullySucceeded) false else loginRequired || cur.requiresLogin,
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isCurrentRefresh(seq, epoch, tab)) {
                    _state.update {
                        it.copy(
                            loading = false,
                            requiresLogin = e is AppError.ReLoginRequired || it.requiresLogin,
                            error = e.toUserMessage(),
                        )
                    }
                }
            }
        }
    }

    private fun isCurrentRefresh(seq: Long, epoch: Long, tab: Int): Boolean =
        VolunteerRequestPolicy.isCurrent(
            requestSeq = seq,
            activeSeq = refreshSeq,
            requestedTab = tab,
            activeTab = activeTab,
            requestEpoch = epoch,
            currentEpoch = authSession.currentCasAccountEpoch(),
        )

    private suspend fun <T> captureOutcome(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    private fun hasTabData(tab: Int): Boolean {
        val s = _state.value
        return when (tab) {
            0 -> s.activities.isNotEmpty()
            1 -> s.myActivities.isNotEmpty()
            else -> s.summary != null || s.records.isNotEmpty()
        }
    }
}

private val VOLUNTEER_TABS = listOf("活动广场", "我的活动", "志愿时长")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VolunteerScreen(
    onBack: () -> Unit,
    onOpenLogin: (AuthKind) -> Unit,
    viewModel: VolunteerViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHost = remember { SnackbarHostState() }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var draftQuery by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(selectedTab) { viewModel.onTabSelected(selectedTab) }
    LaunchedEffect(state.toastMessage) {
        val msg = state.toastMessage ?: return@LaunchedEffect
        snackbarHost.showSnackbar(msg)
        viewModel.clearToast()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("团委志愿服务", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    AppleGlassBackButton(onBack)
                },
            )
        },
        snackbarHost = { AppleCenterHudHost(snackbarHost) },
        containerColor = appScaffoldContainerColor(),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            PrimaryTabRow(selectedTabIndex = selectedTab) {
                VOLUNTEER_TABS.forEachIndexed { idx, label ->
                    Tab(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        text = { Text(label) },
                    )
                }
            }

            if (!state.casConnected || state.requiresLogin) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    EmptyStateCard(
                        icon = AppIcons.VolunteerHeart,
                        title = "连接统一身份认证开启志愿服务",
                        message = "支持在线浏览与报名团委志愿活动、查询审核进度与认证志愿时长成绩单。",
                        actionLabel = "前往连接校园账号",
                        onAction = { onOpenLogin(AuthKind.CAS) },
                    )
                }
            } else {
                HyperPullToRefreshBox(
                    loading = state.loading,
                    onRefresh = { viewModel.refreshCurrent() },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    when (selectedTab) {
                        0 -> ActivitySquarePane(
                            state = state,
                            draftQuery = draftQuery,
                            onDraftChange = { draftQuery = it },
                            onSubmitSearch = { viewModel.updateSearch(draftQuery) },
                            onClearSearch = {
                                draftQuery = ""
                                viewModel.updateSearch("")
                            },
                            onToggleAvailable = viewModel::toggleOnlyAvailable,
                            onActivityClick = viewModel::openActivity,
                            onRetry = { viewModel.refreshCurrent() },
                        )
                        1 -> MyActivitiesPane(
                            state = state,
                            onActivityClick = viewModel::openActivity,
                            onRetry = { viewModel.refreshCurrent() },
                        )
                        else -> VolunteerHoursPane(
                            state = state,
                            onRetry = { viewModel.refreshCurrent() },
                        )
                    }
                }
            }
        }
    }

    state.selectedActivity?.let { act ->
        VolunteerActivitySheet(
            activity = act,
            regStatus = state.selectedRegStatus,
            applyRecord = state.selectedApplyRecord,
            signupFields = state.signupFields,
            loading = state.detailLoading,
            submitting = state.submitting,
            onStartSignup = { viewModel.startSignup(act) },
            onSubmitSignup = { answers -> viewModel.submitSignup(act.id, answers) },
            onDismiss = viewModel::dismissActivity,
        )
    }
}

@Composable
private fun ActivitySquarePane(
    state: VolunteerUiState,
    draftQuery: String,
    onDraftChange: (String) -> Unit,
    onSubmitSearch: () -> Unit,
    onClearSearch: () -> Unit,
    onToggleAvailable: (Boolean) -> Unit,
    onActivityClick: (VolunteerActivity) -> Unit,
    onRetry: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "vol_search") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    HyperTextField(
                        value = draftQuery,
                        onValueChange = onDraftChange,
                        placeholder = { Text("搜索志愿服务活动名称…") },
                        leadingIcon = { MorphIcon(AppIcons.Search, contentDescription = null, size = 20.dp) },
                        trailingIcon = {
                            if (draftQuery.isNotBlank()) {
                                IconButton(onClick = onClearSearch) {
                                    MorphIcon(AppIcons.Close, contentDescription = "清除", size = 18.dp)
                                }
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = onSubmitSearch) { Text("搜索") }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = state.onlyAvailable,
                        onClick = { onToggleAvailable(!state.onlyAvailable) },
                        label = { Text("仅看可报名", maxLines = 1, softWrap = false) },
                    )
                    Spacer(Modifier.weight(1f))
                    if (state.updatedAtMillis > 0L) {
                        FreshnessBadge(updatedAtMillis = state.updatedAtMillis)
                    }
                }
            }
        }

        if (state.error != null) {
            item(key = "vol_err") {
                ErrorStateCard(
                    title = if (state.activities.isEmpty()) "加载失败" else "刷新失败，以下为上次内容",
                    message = state.error,
                    primaryLabel = "重试",
                    onPrimary = onRetry,
                )
            }
        }
        if (state.loading && state.activities.isEmpty() && state.error == null) {
            item(key = "vol_skel") { SkeletonListItems(count = 4) }
        } else if (state.activities.isEmpty()) {
            if (state.error == null) {
                item(key = "vol_empty") {
                    EmptyStateCard(
                        icon = AppIcons.VolunteerHeart,
                        title = "暂无志愿活动",
                        message = "当前筛选条件下没有开放中的团委志愿服务活动。",
                    )
                }
            }
        } else {
            items(state.activities, key = { it.id }) { act ->
                VolunteerActivityCard(activity = act, onClick = { onActivityClick(act) })
            }
        }
    }
}

@Composable
private fun MyActivitiesPane(
    state: VolunteerUiState,
    onActivityClick: (VolunteerActivity) -> Unit,
    onRetry: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.error != null) {
            item(key = "my_err") {
                ErrorStateCard(
                    title = if (state.myActivities.isEmpty()) "加载失败" else "刷新失败，以下为上次内容",
                    message = state.error,
                    primaryLabel = "重试",
                    onPrimary = onRetry,
                )
            }
        }
        if (state.loading && state.myActivities.isEmpty() && state.error == null) {
            item(key = "my_skel") { SkeletonListItems(count = 3) }
        } else if (state.myActivities.isEmpty()) {
            if (state.error == null) {
                item(key = "my_empty") {
                    EmptyStateCard(
                        icon = AppIcons.VolunteerHeart,
                        title = "暂无已参与的志愿活动",
                        message = "在「活动广场」报名审核通过后，活动会自动归档至此处。",
                    )
                }
            }
        } else {
            items(state.myActivities, key = { "mine_${it.id}" }) { act ->
                VolunteerActivityCard(activity = act, onClick = { onActivityClick(act) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VolunteerActivityCard(
    activity: VolunteerActivity,
    onClick: () -> Unit,
) {
    val (bg, fg) = when (activity.status) {
        "报名中" -> Color(0xFFDCFCE7) to Color(0xFF15803D)
        "进行中", "规划中", "等待中" -> Color(0xFFFEF3C7) to Color(0xFFB45309)
        "已结束" -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    }
    BentoCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (activity.projectName.isNotBlank()) {
                    StatusPill(
                        text = activity.projectName,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                if (activity.levelName.isNotBlank()) {
                    StatusPill(
                        text = activity.levelName,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (activity.status.isNotBlank()) {
                StatusPill(text = activity.status, containerColor = bg, contentColor = fg)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = activity.title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val timeInfo = activity.timeText.ifBlank { activity.serviceWindow }
        if (timeInfo.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "时间：$timeInfo",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (activity.location.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = "地点：${activity.location}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun VolunteerHoursPane(
    state: VolunteerUiState,
    onRetry: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val hasCachedData = state.summary != null || state.records.isNotEmpty()
        if (state.error != null) {
            item(key = "hrs_err") {
                ErrorStateCard(
                    title = if (hasCachedData) "志愿时长刷新失败，以下为上次内容" else "加载失败",
                    message = state.error,
                    primaryLabel = "重试",
                    onPrimary = onRetry,
                )
            }
        }
        if (state.loading && !hasCachedData && state.error == null) {
            item(key = "hrs_skel") { SkeletonListItems(count = 4) }
        } else if (hasCachedData) {
            state.summary?.let { sum ->
                item(key = "hrs_hero") {
                    BentoCard(
                        modifier = Modifier.fillMaxWidth(),
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                    ) {
                        ExpressiveSectionHeader(title = "志愿服务时长总览")
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            MetricCol("服务时长", "${sum.serviceTotalHours} 小时")
                            MetricCol("奖励时长", "${sum.awardTotalHours} 小时")
                            MetricCol("兑换学分", sum.creditEarned.ifBlank { "—" })
                        }
                        if (sum.standardLevel.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            StatusPill(
                                text = "达标等级：${sum.standardLevel}",
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                                contentColor = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (sum.terms.isNotEmpty()) {
                            Spacer(Modifier.height(14.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                sum.terms.forEach { t ->
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text(t.termName, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                            Text(
                                                text = "${t.earnedHours} / ${t.requiredHours} 小时 · ${t.status}",
                                                style = MaterialTheme.typography.labelSmall.tabular(),
                                                color = if (t.status == "未达标") MaterialTheme.colorScheme.error else Color(0xFF15803D),
                                            )
                                        }
                                        LinearProgressIndicator(
                                            progress = { t.progressFraction },
                                            modifier = Modifier.fillMaxWidth().height(7.dp),
                                            strokeCap = StrokeCap.Round,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val allRecords = state.records.ifEmpty {
                state.summary?.serviceItems.orEmpty() + state.summary?.awardItems.orEmpty()
            }
            if (allRecords.isEmpty()) {
                if (state.error == null) {
                    item(key = "hrs_empty") {
                        EmptyStateCard(
                            icon = AppIcons.VolunteerHeart,
                            title = "暂无认证志愿记录",
                            message = "参与团委志愿活动并完成时长认证后，将在此处累计显示。",
                        )
                    }
                }
            } else {
                item(key = "hrs_rec_hdr") {
                    ExpressiveSectionHeader(title = "认证志愿记录（${allRecords.size}）")
                }
                items(allRecords, key = { it.id }) { rec ->
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(rec.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                val sub = listOf(rec.projectName, rec.levelName, rec.sourceName)
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · ")
                                if (sub.isNotBlank()) {
                                    Spacer(Modifier.height(3.dp))
                                    Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (rec.serviceWindow.isNotBlank()) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(rec.serviceWindow, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (rec.hours.isNotBlank()) {
                                Spacer(Modifier.width(8.dp))
                                StatusPill(
                                    text = "+${rec.hours}h",
                                    containerColor = Color(0xFFDCFCE7),
                                    contentColor = Color(0xFF15803D),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricCol(label: String, value: String) {
    Column(horizontalAlignment = Alignment.Start) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(2.dp))
        Text(value, style = MaterialTheme.typography.titleMedium.tabular(), fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VolunteerActivitySheet(
    activity: VolunteerActivity,
    regStatus: VolunteerRegisterStatus?,
    applyRecord: VolunteerApplyRecord?,
    signupFields: List<VolunteerFormField>?,
    loading: Boolean,
    submitting: Boolean,
    onStartSignup: () -> Unit,
    onSubmitSignup: (Map<String, String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val draftAnswers = remember(signupFields) {
        mutableStateMapOf<String, String>().apply {
            signupFields?.forEach { put(it.id, it.initialValue) }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .sheetImeAndNavBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(activity.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (activity.projectName.isNotBlank()) {
                    StatusPill(
                        text = activity.projectName,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                if (activity.levelName.isNotBlank()) {
                    StatusPill(
                        text = activity.levelName,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (activity.registerWindow.isNotBlank()) {
                Text("报名时段：${activity.registerWindow}", style = MaterialTheme.typography.bodySmall)
            }
            if (activity.serviceWindow.isNotBlank()) {
                Text("服务时段：${activity.serviceWindow}", style = MaterialTheme.typography.bodySmall)
            }
            if (activity.location.isNotBlank()) {
                Text("服务地点：${activity.location}", style = MaterialTheme.typography.bodySmall)
            }
            if (activity.targetAudience.isNotBlank()) {
                Text("面向对象：${activity.targetAudience}", style = MaterialTheme.typography.bodySmall)
            }
            if (activity.content.isNotBlank()) {
                HorizontalDivider()
                Text("服务内容", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(activity.content, style = MaterialTheme.typography.bodyMedium)
            }

            if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
            } else if (signupFields != null) {
                HorizontalDivider()
                Text("填写报名信息", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                signupFields.forEach { field ->
                    HyperTextField(
                        value = draftAnswers[field.id].orEmpty(),
                        onValueChange = { draftAnswers[field.id] = it },
                        label = { Text(if (field.required) "${field.label} *" else field.label) },
                        singleLine = field.fieldType != "2",
                        minLines = if (field.fieldType == "2") 2 else 1,
                        maxLines = if (field.fieldType == "2") 4 else 1,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                val allRequiredFilled = signupFields.all { !it.required || !draftAnswers[it.id].isNullOrBlank() }
                Button(
                    enabled = allRequiredFilled && !submitting,
                    onClick = { onSubmitSignup(draftAnswers.toMap()) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (submitting) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("确认提交报名")
                }
            } else if (regStatus != null) {
                if (regStatus.hasRegistered) {
                    HorizontalDivider()
                    StatusPill(
                        text = "您已报名该活动",
                        containerColor = Color(0xFFDCFCE7),
                        contentColor = Color(0xFF15803D),
                    )
                    applyRecord?.auditSteps?.takeIf { it.isNotEmpty() }?.let { steps ->
                        Text("审核进度", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        steps.forEach { (node, time) ->
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(node, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                    if (time.isNotBlank()) {
                                        Text(time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                } else if (regStatus.canRegister) {
                    Button(
                        onClick = onStartSignup,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("我要报名")
                    }
                } else {
                    Text(
                        text = "当前不在可报名时段或名额已满",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
