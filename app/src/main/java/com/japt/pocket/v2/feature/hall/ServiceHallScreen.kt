package com.japt.pocket.v2.feature.hall

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import com.japt.pocket.v2.core.designsystem.HyperInlineAction
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppRadii
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.CorporateButtonShape
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.ExpressiveSectionHeader
import com.japt.pocket.v2.core.designsystem.FreshnessBadge
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.SkeletonListItems
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.hall.HolidayBatch
import com.japt.pocket.v2.data.hall.ServiceHallApp
import com.japt.pocket.v2.data.hall.ServiceHallRefreshOutcome
import com.japt.pocket.v2.data.hall.ServiceHallRepository
import com.japt.pocket.v2.data.hall.ServiceHallSnapshot
import com.japt.pocket.v2.domain.auth.AuthKind
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ServiceHallUiState(
    val casConnected: Boolean = false,
    val requiresLogin: Boolean = false,
    val snapshot: ServiceHallSnapshot = ServiceHallSnapshot(),
    val updatedAtMillis: Long = 0L,
    val loading: Boolean = false,
    val error: String? = null,
    val toastMessage: String? = null,
    val confirmingBatchId: String? = null,
    val inspectingApp: ServiceHallApp? = null,
    val detailLoading: Boolean = false,
)

@HiltViewModel
class ServiceHallViewModel @Inject constructor(
    private val authSession: AuthSessionController,
    private val repo: ServiceHallRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(
        ServiceHallUiState(casConnected = authSession.isConnected(AuthKind.CAS)),
    )
    val state: StateFlow<ServiceHallUiState> = _state.asStateFlow()

    private var refreshJob: Job? = null
    private var detailJob: Job? = null
    private var refreshSeq = 0L
    private var detailSeq = 0L
    private var lastCasVersion = Long.MIN_VALUE
    private var lastCasEpoch = Long.MIN_VALUE

    init {
        viewModelScope.launch {
            repo.observeSnapshot().collect { cached ->
                val snap = cached?.value ?: return@collect
                _state.update { cur ->
                    cur.copy(
                        snapshot = snap,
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
                if (accountChanged) {
                    // 换号/退出：丢弃旧账号全部在途结果并清空页面状态，避免旧账号缓存/弹窗串号。
                    refreshSeq++
                    detailSeq++
                    refreshJob?.cancel()
                    refreshJob = null
                    detailJob?.cancel()
                    detailJob = null
                    _state.value = ServiceHallUiState(casConnected = connected)
                } else {
                    _state.update {
                        it.copy(
                            casConnected = connected,
                            requiresLogin = if (connected) false else it.requiresLogin,
                        )
                    }
                }
                if (connected) {
                    refresh(silent = !changed && !accountChanged && _state.value.updatedAtMillis > 0L)
                }
            }
        }
    }

    private fun isCurrentRefresh(seq: Long, epoch: Long): Boolean =
        seq == refreshSeq && epoch == authSession.currentCasAccountEpoch()

    fun refresh(silent: Boolean = false) {
        if (!_state.value.casConnected) return
        val epoch = authSession.currentCasAccountEpoch()
        val seq = ++refreshSeq
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            if (!silent) {
                _state.update {
                    if (!isCurrentRefresh(seq, epoch)) it else it.copy(loading = true, error = null)
                }
            }
            try {
                when (val outcome = repo.refreshAllOutcome()) {
                    is ServiceHallRefreshOutcome.Complete -> if (isCurrentRefresh(seq, epoch)) {
                        _state.update {
                            it.copy(
                                snapshot = outcome.snapshot,
                                updatedAtMillis = System.currentTimeMillis(),
                                loading = false,
                                error = null,
                                requiresLogin = false,
                            )
                        }
                    }
                    is ServiceHallRefreshOutcome.Partial -> if (isCurrentRefresh(seq, epoch)) {
                        _state.update {
                            it.copy(
                                // 成功源用新值（可为空）；仅失败源保留旧值，但不推进 updatedAt、不写缓存。
                                snapshot = outcome.snapshot,
                                loading = false,
                                requiresLogin = false,
                                error = "部分数据刷新失败（${outcome.failedSources.joinToString("、")}）：" +
                                    "${outcome.firstError.toUserMessage()}。已保留失败来源的上次内容",
                            )
                        }
                    }
                    is ServiceHallRefreshOutcome.Failed -> throw outcome.error
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isCurrentRefresh(seq, epoch)) {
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

    private fun isCurrentDetail(seq: Long, epoch: Long, appId: String): Boolean =
        seq == detailSeq &&
            epoch == authSession.currentCasAccountEpoch() &&
            _state.value.inspectingApp?.id == appId

    fun openApp(app: ServiceHallApp, onLaunchBpm: (String, String) -> Unit) {
        if (app.canRunNativeBpm) {
            onLaunchBpm(app.processId, app.name)
            return
        }
        detailJob?.cancel()
        val seq = ++detailSeq
        val epoch = authSession.currentCasAccountEpoch()
        _state.update { it.copy(inspectingApp = app, detailLoading = true) }
        detailJob = viewModelScope.launch {
            val resolved = try {
                repo.resolveAppDetail(app)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                app
            }
            if (!isCurrentDetail(seq, epoch, app.id)) return@launch
            if (resolved.canRunNativeBpm) {
                _state.update { it.copy(inspectingApp = null, detailLoading = false) }
                onLaunchBpm(resolved.processId, resolved.name)
            } else {
                _state.update { it.copy(inspectingApp = resolved, detailLoading = false) }
            }
        }
    }

    fun dismissInspect() {
        detailSeq++
        detailJob?.cancel()
        detailJob = null
        _state.update { it.copy(inspectingApp = null, detailLoading = false) }
    }

    fun confirmBack(batch: HolidayBatch) {
        val epoch = authSession.currentCasAccountEpoch()
        viewModelScope.launch {
            if (epoch != authSession.currentCasAccountEpoch()) return@launch
            _state.update { it.copy(confirmingBatchId = batch.pkid) }
            try {
                val msg = repo.confirmHolidayBack(batch)
                if (epoch == authSession.currentCasAccountEpoch()) {
                    _state.update { it.copy(confirmingBatchId = null, toastMessage = msg) }
                    refresh(silent = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (epoch == authSession.currentCasAccountEpoch()) {
                    _state.update {
                        it.copy(
                            confirmingBatchId = null,
                            requiresLogin = e is AppError.ReLoginRequired || it.requiresLogin,
                            toastMessage = e.toUserMessage(),
                        )
                    }
                }
            }
        }
    }

    fun clearToast() {
        _state.update { it.copy(toastMessage = null) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServiceHallScreen(
    onBack: () -> Unit,
    onOpenLogin: (AuthKind) -> Unit,
    onOpenBpmForm: (processId: String, title: String) -> Unit,
    viewModel: ServiceHallViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHost = remember { SnackbarHostState() }

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(state.toastMessage) {
        val msg = state.toastMessage ?: return@LaunchedEffect
        snackbarHost.showSnackbar(msg)
        viewModel.clearToast()
    }

    val currentApps = remember(state.snapshot, selectedTab, searchQuery, selectedCategory) {
        val base = if (selectedTab == 0) state.snapshot.flowApps else state.snapshot.systemApps
        val q = searchQuery.trim().lowercase()
        base.filter { app ->
            val catOk = selectedCategory.isBlank() ||
                app.categoryId == selectedCategory ||
                app.categoryName == selectedCategory
            val qOk = q.isBlank() ||
                app.name.lowercase().contains(q) ||
                app.department.lowercase().contains(q) ||
                app.categoryName.lowercase().contains(q)
            catOk && qOk
        }
    }

    val categories = remember(state.snapshot, selectedTab) {
        if (selectedTab == 0) {
            state.snapshot.flowCategories.ifEmpty {
                state.snapshot.flowApps
                    .mapNotNull { it.categoryName.takeIf(String::isNotBlank) }
                    .distinct()
                    .map { com.japt.pocket.v2.data.hall.ServiceHallCategory(it, it) }
            }
        } else {
            state.snapshot.systemApps
                .mapNotNull { it.categoryName.takeIf(String::isNotBlank) }
                .distinct()
                .map { com.japt.pocket.v2.data.hall.ServiceHallCategory(it, it) }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("办事大厅", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    AppleGlassBackButton(onBack)
                },
            )
        },
        snackbarHost = { AppleCenterHudHost(snackbarHost) },
        containerColor = appScaffoldContainerColor(),
    ) { padding ->
        if (!state.casConnected || state.requiresLogin) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(16.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                EmptyStateCard(
                    icon = AppIcons.HallService,
                    title = "登录校园账号",
                    message = "登录后可办理校内事务和节假日离校登记。",
                    actionLabel = "去登录",
                    onAction = { onOpenLogin(AuthKind.CAS) },
                )
            }
        } else {
            HyperPullToRefreshBox(
                loading = state.loading,
                onRefresh = { viewModel.refresh(silent = false) },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .imePadding(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // 1. 节假日离校与返校登记专卡
                    item(key = "holiday_section") {
                        HolidayLeaveSectionCard(
                            batches = state.snapshot.holidayBatches,
                            holidayProcessId = state.snapshot.holidayProcessId.ifBlank {
                                SchoolConfig.HOLIDAY_LEAVE_FALLBACK_LCID
                            },
                            confirmingBatchId = state.confirmingBatchId,
                            updatedAtMillis = state.updatedAtMillis,
                            onApplyHoliday = { pid, title -> onOpenBpmForm(pid, title) },
                            onConfirmBack = viewModel::confirmBack,
                        )
                    }

                    // 2. 办事流程 / 校内应用切换 + 搜索
                    item(key = "hall_controls") {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            PrimaryTabRow(selectedTabIndex = selectedTab) {
                                Tab(
                                    selected = selectedTab == 0,
                                    onClick = {
                                        selectedTab = 0
                                        selectedCategory = ""
                                    },
                                    text = { Text("办事流程 (${state.snapshot.flowApps.size})") },
                                )
                                Tab(
                                    selected = selectedTab == 1,
                                    onClick = {
                                        selectedTab = 1
                                        selectedCategory = ""
                                    },
                                    text = { Text("校内应用 (${state.snapshot.systemApps.size})") },
                                )
                            }
                            HyperTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("搜索事务流程、部门或服务名称…") },
                                leadingIcon = { MorphIcon(AppIcons.Search, contentDescription = null, size = 20.dp) },
                                trailingIcon = {
                                    if (searchQuery.isNotBlank()) {
                                        IconButton(onClick = { searchQuery = "" }) {
                                            MorphIcon(AppIcons.Close, contentDescription = "清除", size = 18.dp)
                                        }
                                    }
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (categories.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    FilterChip(
                                        selected = selectedCategory.isBlank(),
                                        onClick = { selectedCategory = "" },
                                        label = { Text("全部") },
                                    )
                                    categories.forEach { cat ->
                                        FilterChip(
                                            selected = selectedCategory == cat.id || selectedCategory == cat.name,
                                            onClick = { selectedCategory = cat.id },
                                            label = { Text(cat.name) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (state.error != null) {
                        item(key = "hall_err") {
                            ErrorStateCard(
                                title = if (state.snapshot.flowApps.isEmpty() && state.snapshot.systemApps.isEmpty()) {
                                    "办事大厅加载失败"
                                } else {
                                    "刷新失败，以下为上次内容"
                                },
                                message = state.error.orEmpty(),
                                primaryLabel = "重试",
                                onPrimary = { viewModel.refresh(silent = false) },
                            )
                        }
                    }
                    if (state.loading && currentApps.isEmpty() && state.error == null) {
                        item(key = "hall_skel") { SkeletonListItems(count = 5) }
                    } else if (currentApps.isEmpty()) {
                        if (state.error == null) {
                            item(key = "hall_empty") {
                                EmptyStateCard(
                                    icon = AppIcons.HallService,
                                    title = if (searchQuery.isNotBlank()) "未找到匹配事项" else "暂无可展示事项",
                                    message = "下拉刷新同步智慧门户最新办事大厅目录。",
                                )
                            }
                        }
                    } else {
                        items(currentApps, key = { "${it.id}_${it.name}" }) { app ->
                            ServiceHallAppCard(
                                app = app,
                                onClick = { viewModel.openApp(app, onOpenBpmForm) },
                            )
                        }
                    }
                }
            }
        }
    }

    state.inspectingApp?.let { app ->
        ModalBottomSheet(onDismissRequest = viewModel::dismissInspect) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(app.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (app.department.isNotBlank() || app.categoryName.isNotBlank()) {
                    Text(
                        text = listOf(app.categoryName, app.department).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (state.detailLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else if (app.description.isNotBlank()) {
                    Text(app.description, style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text(
                        text = "该服务需在浏览器中打开办理。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (app.url.startsWith("http://") || app.url.startsWith("https://")) {
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(app.url)))
                            }
                            viewModel.dismissInspect()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        MorphIcon(AppIcons.OpenInNew, contentDescription = null, size = 18.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("在系统浏览器中打开")
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

@Composable
private fun HolidayLeaveSectionCard(
    batches: List<HolidayBatch>,
    holidayProcessId: String,
    confirmingBatchId: String?,
    updatedAtMillis: Long,
    onApplyHoliday: (processId: String, title: String) -> Unit,
    onConfirmBack: (HolidayBatch) -> Unit,
) {
    BentoCard(modifier = Modifier.fillMaxWidth()) {
        if (batches.isEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "节假日离校登记",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "寒暑假及节假日去向填报与返校确认",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(
                    onClick = { onApplyHoliday(holidayProcessId, "节假日离校登记") },
                    shape = CorporateButtonShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text("发起登记", maxLines = 1, softWrap = false)
                }
            }
        } else {
            ExpressiveSectionHeader(
                title = "节假日离校登记",
                trailing = {
                    if (updatedAtMillis > 0L) {
                        FreshnessBadge(updatedAtMillis = updatedAtMillis)
                    }
                },
            )
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                batches.take(4).forEach { batch ->
                    val (bg, fg) = when (batch.status) {
                        "新" -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.primary
                        "审核中" -> Color(0xFFFEF3C7) to Color(0xFFB45309)
                        "待返校" -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.primary
                        "已返校" -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
                        "审核不通过" -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
                        else -> MaterialTheme.colorScheme.surfaceContainer to MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(AppRadii.Nested),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = batch.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (batch.registerRange.isNotBlank()) {
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = "登记时间：${batch.registerRange}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                if (batch.status.isNotBlank()) {
                                    StatusPill(text = batch.status, containerColor = bg, contentColor = fg, showDot = true)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (batch.canApply) {
                                    HyperInlineAction(
                                        onClick = { onApplyHoliday(holidayProcessId, batch.title) },
                                        shape = CorporateButtonShape,
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                        textStyle = MaterialTheme.typography.labelMedium,
                                    ) {
                                        Text(
                                            if (batch.status == "审核不通过") "重新填报" else "立即登记",
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                                if (batch.canConfirmBack) {
                                    HyperInlineAction(
                                        enabled = confirmingBatchId != batch.pkid,
                                        onClick = { onConfirmBack(batch) },
                                        shape = CorporateButtonShape,
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                        textStyle = MaterialTheme.typography.labelMedium,
                                    ) {
                                        if (confirmingBatchId == batch.pkid) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(14.dp),
                                                strokeWidth = 2.dp,
                                                color = MaterialTheme.colorScheme.onPrimary,
                                            )
                                            Spacer(Modifier.width(6.dp))
                                        }
                                        Text("确认返校", maxLines = 1, softWrap = false)
                                    }
                                }
                                if (!batch.canApply && !batch.canConfirmBack) {
                                    HyperInlineAction(
                                        onClick = { onApplyHoliday(holidayProcessId, batch.title) },
                                        shape = CorporateButtonShape,
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                        contentColor = MaterialTheme.colorScheme.primary,
                                        textStyle = MaterialTheme.typography.labelMedium,
                                    ) {
                                        Text("查看表单", maxLines = 1, softWrap = false)
                                    }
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
private fun ServiceHallAppCard(
    app: ServiceHallApp,
    onClick: () -> Unit,
) {
    BentoCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOf(app.categoryName, app.department)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                if (meta.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (app.description.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = app.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            StatusPill(
                text = if (app.canRunNativeBpm) "在线办理" else "查看",
                containerColor = if (app.canRunNativeBpm) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                },
                contentColor = if (app.canRunNativeBpm) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                showDot = app.canRunNativeBpm,
            )
        }
    }
}
