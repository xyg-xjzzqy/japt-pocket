package com.japt.pocket.v2.feature.message

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.FreshnessBadge
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.SkeletonListItems
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.message.MessageCenterRepository
import com.japt.pocket.v2.data.message.MessageCenterSnapshot
import com.japt.pocket.v2.data.message.PortalMessageItem
import com.japt.pocket.v2.data.message.UnifiedTodoItem
import com.japt.pocket.v2.data.portal.AffairTab
import com.japt.pocket.v2.data.portal.PortalAffairItem
import com.japt.pocket.v2.data.portal.PortalAffairRepository
import com.japt.pocket.v2.data.portal.PortalFlowStep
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

data class MessageCenterUiState(
    val casConnected: Boolean = false,
    val requiresLogin: Boolean = false,
    val snapshot: MessageCenterSnapshot = MessageCenterSnapshot(),
    val affairTab: AffairTab = AffairTab.TODO,
    val affairs: List<PortalAffairItem> = emptyList(),
    val flowStepsById: Map<String, List<PortalFlowStep>> = emptyMap(),
    val loadingFlowIds: Set<String> = emptySet(),
    val updatedAtMillis: Long = 0L,
    val loading: Boolean = false,
    val error: String? = null,
    val toastMessage: String? = null,
    val selectedMessage: PortalMessageItem? = null,
    val detailLoading: Boolean = false,
)

@HiltViewModel
class MessageCenterViewModel @Inject constructor(
    private val authSession: AuthSessionController,
    private val msgRepo: MessageCenterRepository,
    private val affairRepo: PortalAffairRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(
        MessageCenterUiState(casConnected = authSession.isConnected(AuthKind.CAS)),
    )
    val state: StateFlow<MessageCenterUiState> = _state.asStateFlow()

    private var refreshJob: Job? = null
    private var lastCasVersion = Long.MIN_VALUE

    init {
        viewModelScope.launch {
            msgRepo.observeSnapshot().collect { cached ->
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
            combine(authSession.connectedKinds, authSession.casSessionVersion) { kinds, ver ->
                (AuthKind.CAS in kinds) to ver
            }.distinctUntilChanged().collect { (connected, ver) ->
                val changed = lastCasVersion != Long.MIN_VALUE && ver != lastCasVersion
                lastCasVersion = ver
                _state.update {
                    it.copy(
                        casConnected = connected,
                        requiresLogin = if (connected) false else it.requiresLogin,
                    )
                }
                if (connected) {
                    refresh(silent = !changed && _state.value.updatedAtMillis > 0L)
                }
            }
        }
    }

    fun refresh(silent: Boolean = false) {
        if (!_state.value.casConnected) return
        val tab = _state.value.affairTab
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            if (!silent) _state.update { it.copy(loading = true, error = null) }
            try {
                coroutineScope {
                    val msgTask = async { msgRepo.refresh() }
                    val affairTask = async { runCatching { affairRepo.refresh(tab) }.getOrNull() }
                    val snap = msgTask.await()
                    val affairs = affairTask.await()
                    _state.update { cur ->
                        cur.copy(
                            snapshot = snap,
                            affairs = affairs ?: cur.affairs,
                            updatedAtMillis = System.currentTimeMillis(),
                            loading = false,
                            error = null,
                            requiresLogin = false,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update {
                    it.copy(
                        loading = false,
                        requiresLogin = e is AppError.ReLoginRequired,
                        error = e.toUserMessage(),
                    )
                }
            }
        }
    }

    fun selectAffairTab(tab: AffairTab) {
        _state.update { it.copy(affairTab = tab) }
        viewModelScope.launch {
            runCatching { affairRepo.refresh(tab) }.onSuccess { items ->
                _state.update { cur ->
                    if (cur.affairTab == tab) cur.copy(affairs = items) else cur
                }
            }
        }
    }

    fun openMessage(item: PortalMessageItem) {
        _state.update { it.copy(selectedMessage = item, detailLoading = true) }
        viewModelScope.launch {
            val detail = runCatching { msgRepo.fetchMessageDetail(item) }.getOrDefault(item)
            _state.update { it.copy(selectedMessage = detail, detailLoading = false) }
        }
    }

    fun closeMessage() {
        _state.update { it.copy(selectedMessage = null, detailLoading = false) }
    }

    fun markAllRead() {
        viewModelScope.launch {
            try {
                val msg = msgRepo.markAllMessagesRead()
                _state.update { it.copy(toastMessage = msg) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update {
                    it.copy(
                        requiresLogin = e is AppError.ReLoginRequired,
                        toastMessage = e.toUserMessage(),
                    )
                }
            }
        }
    }

    fun markTodoRead(item: UnifiedTodoItem) {
        viewModelScope.launch { msgRepo.markTodoRead(item.id) }
    }

    fun loadAffairFlow(item: PortalAffairItem) {
        val cur = _state.value
        if (item.id in cur.flowStepsById || item.id in cur.loadingFlowIds) return
        viewModelScope.launch {
            _state.update { it.copy(loadingFlowIds = it.loadingFlowIds + item.id) }
            val steps = runCatching { affairRepo.fetchFlowRecord(item) }.getOrDefault(emptyList())
            _state.update {
                it.copy(
                    loadingFlowIds = it.loadingFlowIds - item.id,
                    flowStepsById = it.flowStepsById + (item.id to steps),
                )
            }
        }
    }

    fun clearToast() {
        _state.update { it.copy(toastMessage = null) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageCenterScreen(
    onBack: () -> Unit,
    onOpenLogin: (AuthKind) -> Unit,
    onOpenBpmForm: (processId: String, title: String) -> Unit,
    viewModel: MessageCenterViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHost = remember { SnackbarHostState() }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var unreadOnly by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(state.toastMessage) {
        val msg = state.toastMessage ?: return@LaunchedEffect
        snackbarHost.showSnackbar(msg)
        viewModel.clearToast()
    }

    val filteredMessages = remember(state.snapshot.messages, unreadOnly) {
        if (unreadOnly) state.snapshot.messages.filter { !it.isRead } else state.snapshot.messages
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("消息与待办中心", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (state.casConnected && selectedTab == 0 && state.snapshot.unreadCount > 0) {
                        TextButton(onClick = viewModel::markAllRead) {
                            Icon(AppIcons.DoneAll, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("全部已读")
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHost) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            PrimaryTabRow(selectedTabIndex = selectedTab) {
                val unreadSuffix = state.snapshot.unreadCount.takeIf { it > 0 }?.let { " ($it)" }.orEmpty()
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("校内消息$unreadSuffix") },
                )
                val todoTotal = state.snapshot.todos.size + state.affairs.size
                val todoSuffix = todoTotal.takeIf { it > 0 }?.let { " ($it)" }.orEmpty()
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("待办与审批$todoSuffix") },
                )
            }

            if (!state.casConnected || state.requiresLogin) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    EmptyStateCard(
                        icon = AppIcons.MarkEmailUnread,
                        title = "连接统一身份认证同步消息与待办",
                        message = "聚合智慧门户站内消息、未读提醒、统一待办事项与我的审批进度。",
                        actionLabel = "前往连接校园账号",
                        onAction = { onOpenLogin(AuthKind.CAS) },
                    )
                }
            } else {
                HyperPullToRefreshBox(
                    loading = state.loading,
                    onRefresh = { viewModel.refresh(silent = false) },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (selectedTab == 0) {
                        MessagesListPane(
                            messages = filteredMessages,
                            unreadOnly = unreadOnly,
                            unreadCount = state.snapshot.unreadCount,
                            updatedAtMillis = state.updatedAtMillis,
                            loading = state.loading,
                            error = state.error,
                            onToggleUnreadOnly = { unreadOnly = it },
                            onOpenMessage = viewModel::openMessage,
                        )
                    } else {
                        TodosAndAffairsPane(
                            todos = state.snapshot.todos,
                            affairTab = state.affairTab,
                            affairs = state.affairs,
                            flowStepsById = state.flowStepsById,
                            loadingFlowIds = state.loadingFlowIds,
                            loading = state.loading,
                            error = state.error,
                            onSelectAffairTab = viewModel::selectAffairTab,
                            onTodoClick = { todo ->
                                viewModel.markTodoRead(todo)
                                if (todo.processId.isNotBlank()) {
                                    onOpenBpmForm(todo.processId, todo.title)
                                } else if (todo.url.startsWith("http://") || todo.url.startsWith("https://")) {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(todo.url)))
                                    }
                                }
                            },
                            onExpandAffair = viewModel::loadAffairFlow,
                        )
                    }
                }
            }
        }
    }

    state.selectedMessage?.let { msg ->
        ModalBottomSheet(onDismissRequest = viewModel::closeMessage) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(msg.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                val meta = listOf(msg.typeName, msg.sender, msg.timeText)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider()
                if (state.detailLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
                Text(
                    text = msg.content.ifBlank { "暂无正文内容" },
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (msg.url.startsWith("http://") || msg.url.startsWith("https://")) {
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(msg.url)))
                            }
                            viewModel.closeMessage()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(AppIcons.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("查看关联链接")
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun MessagesListPane(
    messages: List<PortalMessageItem>,
    unreadOnly: Boolean,
    unreadCount: Int,
    updatedAtMillis: Long,
    loading: Boolean,
    error: String?,
    onToggleUnreadOnly: (Boolean) -> Unit,
    onOpenMessage: (PortalMessageItem) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "msg_bar") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !unreadOnly,
                        onClick = { onToggleUnreadOnly(false) },
                        label = { Text("全部") },
                    )
                    FilterChip(
                        selected = unreadOnly,
                        onClick = { onToggleUnreadOnly(true) },
                        label = { Text("仅未读 ($unreadCount)") },
                    )
                }
                if (updatedAtMillis > 0L) {
                    FreshnessBadge(updatedAtMillis = updatedAtMillis)
                }
            }
        }

        if (error != null && messages.isEmpty()) {
            item(key = "msg_err") { ErrorStateCard(title = "加载失败", message = error) }
        } else if (loading && messages.isEmpty()) {
            item(key = "msg_skel") { SkeletonListItems(count = 4) }
        } else if (messages.isEmpty()) {
            item(key = "msg_empty") {
                EmptyStateCard(
                    icon = AppIcons.MarkEmailUnread,
                    title = if (unreadOnly) "没有未读消息" else "暂无校内消息",
                    message = "学校推送的审批提醒、教务通知与系统站内信将汇总展示在此。",
                )
            }
        } else {
            items(messages, key = { it.id }) { item ->
                BentoCard(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onOpenMessage(item) },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!item.isRead) {
                            StatusPill(
                                text = "未读",
                                containerColor = Color(0xFFDBEAFE),
                                contentColor = Color(0xFF1D4ED8),
                            )
                        }
                        if (item.typeName.isNotBlank()) {
                            StatusPill(
                                text = item.typeName,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = item.timeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (item.isRead) FontWeight.Medium else FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (item.content.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = item.content,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TodosAndAffairsPane(
    todos: List<UnifiedTodoItem>,
    affairTab: AffairTab,
    affairs: List<PortalAffairItem>,
    flowStepsById: Map<String, List<PortalFlowStep>>,
    loadingFlowIds: Set<String>,
    loading: Boolean,
    error: String?,
    onSelectAffairTab: (AffairTab) -> Unit,
    onTodoClick: (UnifiedTodoItem) -> Unit,
    onExpandAffair: (PortalAffairItem) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (todos.isNotEmpty()) {
            item(key = "unified_header") {
                Text(
                    text = "统一待办提醒（${todos.size}）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
            items(todos, key = { "todo_${it.id}" }) { todo ->
                BentoCard(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onTodoClick(todo) },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        StatusPill(
                            text = todo.status,
                            containerColor = Color(0xFFFEF3C7),
                            contentColor = Color(0xFFB45309),
                        )
                        Text(
                            text = todo.timeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(text = todo.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    val sub = listOf(todo.sourceApp, todo.sender).filter { it.isNotBlank() }.joinToString(" · ")
                    if (sub.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(text = sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        item(key = "affair_filters") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "事务审批进度",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AffairTab.entries.forEach { tab ->
                        FilterChip(
                            selected = affairTab == tab,
                            onClick = { onSelectAffairTab(tab) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        }

        if (error != null && affairs.isEmpty() && todos.isEmpty()) {
            item(key = "affair_err") { ErrorStateCard(title = "加载失败", message = error) }
        } else if (loading && affairs.isEmpty() && todos.isEmpty()) {
            item(key = "affair_skel") { SkeletonListItems(count = 4) }
        } else if (affairs.isEmpty()) {
            item(key = "affair_empty") {
                EmptyStateCard(
                    icon = AppIcons.TaskAlt,
                    title = "当前「${affairTab.label}」暂无记录",
                    message = "切换上方状态或下拉刷新可实时同步最新审批进度。",
                )
            }
        } else {
            items(affairs, key = { "aff_${it.id}" }) { affair ->
                val steps = flowStepsById[affair.id]
                val isFlowLoading = affair.id in loadingFlowIds
                BentoCard(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onExpandAffair(affair) },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        StatusPill(
                            text = affair.status,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            text = affair.timeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(text = affair.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    val meta = listOf(affair.category, affair.currentNode, affair.handler)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(text = meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (isFlowLoading) {
                        Spacer(Modifier.height(8.dp))
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else if (!steps.isNullOrEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            steps.forEach { step ->
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Text(
                                            text = listOf(step.nodeName, step.operator, step.action)
                                                .filter { it.isNotBlank() }
                                                .joinToString(" · "),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        if (step.timeText.isNotBlank() || step.comment.isNotBlank()) {
                                            Text(
                                                text = listOf(step.timeText, step.comment)
                                                    .filter { it.isNotBlank() }
                                                    .joinToString("  "),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    }
}
