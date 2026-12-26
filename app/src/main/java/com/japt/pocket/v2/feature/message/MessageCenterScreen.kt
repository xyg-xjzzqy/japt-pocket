package com.japt.pocket.v2.feature.message

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor
import com.japt.pocket.v2.core.designsystem.appTopBarColors
import com.japt.pocket.v2.core.designsystem.liquidGlassTopBar
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.FreshnessBadge
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.SkeletonListItems
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.core.navigation.AppDestination
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.message.AffairCounts
import com.japt.pocket.v2.data.message.MessageCenterErrorPolicy
import com.japt.pocket.v2.data.message.MessageCenterRepository
import com.japt.pocket.v2.data.message.MessageCenterRequestPolicy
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
    val messageError: String? = null,
    val todoError: String? = null,
    val affairsError: String? = null,
    val affairLoading: Boolean = false,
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
    private var tabJob: Job? = null
    private var detailJob: Job? = null
    private var refreshSeq = 0L
    private var affairSeq = 0L
    private var detailSeq = 0L
    private var lastCasVersion = Long.MIN_VALUE
    private var lastCasEpoch = Long.MIN_VALUE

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
                    // 换号/退出：旧账号在途的刷新、tab、详情请求全部作废并清空页面态。
                    refreshSeq++
                    affairSeq++
                    detailSeq++
                    refreshJob?.cancel()
                    refreshJob = null
                    tabJob?.cancel()
                    tabJob = null
                    detailJob?.cancel()
                    detailJob = null
                    _state.value = MessageCenterUiState(casConnected = connected)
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
        MessageCenterRequestPolicy.isCurrent(
            requestSeq = seq,
            activeSeq = refreshSeq,
            requestEpoch = epoch,
            currentEpoch = authSession.currentCasAccountEpoch(),
        )

    private fun isCurrentAffair(seq: Long, epoch: Long, tab: AffairTab): Boolean =
        MessageCenterRequestPolicy.isCurrentTab(
            requestSeq = seq,
            activeSeq = affairSeq,
            requestEpoch = epoch,
            currentEpoch = authSession.currentCasAccountEpoch(),
            requestedTab = tab.name,
            activeTab = _state.value.affairTab.name,
        )

    fun refresh(silent: Boolean = false) {
        if (!_state.value.casConnected) return
        val tab = _state.value.affairTab
        val epoch = authSession.currentCasAccountEpoch()
        val seq = ++refreshSeq
        val affairToken = ++affairSeq
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _state.update { cur ->
                if (!isCurrentRefresh(seq, epoch)) {
                    cur
                } else {
                    // 本次刷新已抢占 affairSeq：旧 tab 请求的结果会被丢弃，必须同时结束它留下的 loading。
                    val cleared = cur.copy(affairLoading = false)
                    if (silent) {
                        cleared
                    } else {
                        cleared.copy(
                            loading = true,
                            messageError = null,
                            todoError = null,
                            affairsError = null,
                        )
                    }
                }
            }
            try {
                coroutineScope {
                    val msgResultTask = async { captureOutcome { msgRepo.refresh() } }
                    val affairResultTask = async { captureOutcome { affairRepo.refresh(tab) } }
                    val msgResult = msgResultTask.await()
                    val affairResult = affairResultTask.await()
                    val msgFailure = msgResult.exceptionOrNull()
                    val affairError = affairResult.exceptionOrNull()
                    // 只有会话失效会中断整个页面；上游单分区失败由仓库分区返回，保留各自旧数据。
                    (msgFailure as? AppError.ReLoginRequired)?.let { throw it }
                    (affairError as? AppError.ReLoginRequired)?.let { throw it }
                    if (!isCurrentRefresh(seq, epoch)) return@coroutineScope
                    val merged = msgResult.getOrNull()
                    val snapshot = merged?.snapshot
                    _state.update { cur ->
                        val tabStillCurrent = affairToken == affairSeq && cur.affairTab == tab
                        val messagesError = if (merged != null) merged.messagesError else msgFailure
                        val todosError = if (merged != null) merged.todosError else msgFailure
                        val countsError = if (merged != null) merged.countsError else msgFailure
                        val todoText = listOfNotNull(
                            todosError?.let { MessageCenterErrorPolicy.userMessage(it) },
                            countsError?.let { "待办数量：${MessageCenterErrorPolicy.userMessage(it)}" },
                        ).joinToString("；").ifBlank { null }
                        cur.copy(
                            snapshot = snapshot ?: cur.snapshot,
                            affairs = if (affairError == null && tabStillCurrent) affairResult.getOrThrow() else cur.affairs,
                            updatedAtMillis = if (snapshot != null) System.currentTimeMillis() else cur.updatedAtMillis,
                            loading = false,
                            messageError = messagesError?.let { MessageCenterErrorPolicy.userMessage(it) },
                            todoError = todoText,
                            affairsError = if (tabStillCurrent) {
                                affairError?.let { "事务审批：${MessageCenterErrorPolicy.userMessage(it)}" }
                            } else {
                                cur.affairsError
                            },
                            requiresLogin = false,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isCurrentRefresh(seq, epoch)) {
                    _state.update {
                        it.copy(
                            loading = false,
                            requiresLogin = e is AppError.ReLoginRequired || it.requiresLogin,
                            messageError = MessageCenterErrorPolicy.userMessage(e),
                            todoError = MessageCenterErrorPolicy.userMessage(e),
                            affairsError = MessageCenterErrorPolicy.userMessage(e),
                        )
                    }
                }
            }
        }
    }

    fun selectAffairTab(tab: AffairTab) {
        _state.update {
            it.copy(
                affairTab = tab,
                affairs = if (it.affairTab == tab) it.affairs else emptyList(),
                affairsError = null,
                affairLoading = true,
            )
        }
        tabJob?.cancel()
        val epoch = authSession.currentCasAccountEpoch()
        val seq = ++affairSeq
        tabJob = viewModelScope.launch {
            try {
                val items = affairRepo.refresh(tab)
                if (isCurrentAffair(seq, epoch, tab)) {
                    _state.update { cur ->
                        if (cur.affairTab == tab) {
                            cur.copy(
                                affairs = items,
                                affairsError = null,
                                affairLoading = false,
                                requiresLogin = false,
                            )
                        } else {
                            cur
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isCurrentAffair(seq, epoch, tab)) {
                    _state.update { cur ->
                        cur.copy(
                            affairs = cur.affairs,
                            affairsError = "事务审批：${MessageCenterErrorPolicy.userMessage(e)}",
                            affairLoading = false,
                            requiresLogin = e is AppError.ReLoginRequired || cur.requiresLogin,
                            toastMessage = e.toUserMessage(),
                        )
                    }
                }
            }
        }
    }

    fun openMessage(item: PortalMessageItem) {
        detailJob?.cancel()
        val seq = ++detailSeq
        val epoch = authSession.currentCasAccountEpoch()
        _state.update { it.copy(selectedMessage = item, detailLoading = true) }
        detailJob = viewModelScope.launch {
            try {
                val detail = msgRepo.fetchMessageDetail(item)
                if (MessageCenterRequestPolicy.acceptsDetail(
                        requestSeq = seq,
                        activeSeq = detailSeq,
                        requestEpoch = epoch,
                        currentEpoch = authSession.currentCasAccountEpoch(),
                        requestedMessageId = item.id,
                        selectedMessageId = _state.value.selectedMessage?.id,
                    )
                ) {
                    _state.update { it.copy(selectedMessage = detail, detailLoading = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (MessageCenterRequestPolicy.acceptsDetail(
                        requestSeq = seq,
                        activeSeq = detailSeq,
                        requestEpoch = epoch,
                        currentEpoch = authSession.currentCasAccountEpoch(),
                        requestedMessageId = item.id,
                        selectedMessageId = _state.value.selectedMessage?.id,
                    )
                ) {
                    val loginRequired = e is AppError.ReLoginRequired
                    _state.update {
                        it.copy(
                            detailLoading = false,
                            selectedMessage = if (loginRequired) null else it.selectedMessage,
                            requiresLogin = loginRequired || it.requiresLogin,
                            toastMessage = e.toUserMessage(),
                        )
                    }
                }
            }
        }
    }

    fun closeMessage() {
        detailSeq++
        detailJob?.cancel()
        detailJob = null
        _state.update { it.copy(selectedMessage = null, detailLoading = false) }
    }

    fun markAllRead() {
        val epoch = authSession.currentCasAccountEpoch()
        viewModelScope.launch {
            try {
                val msg = msgRepo.markAllMessagesRead()
                if (epoch == authSession.currentCasAccountEpoch()) {
                    _state.update { it.copy(toastMessage = msg) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (epoch == authSession.currentCasAccountEpoch()) {
                    _state.update {
                        it.copy(
                            requiresLogin = e is AppError.ReLoginRequired || it.requiresLogin,
                            toastMessage = e.toUserMessage(),
                        )
                    }
                }
            }
        }
    }

    fun markTodoRead(item: UnifiedTodoItem) {
        val epoch = authSession.currentCasAccountEpoch()
        viewModelScope.launch {
            try {
                msgRepo.markTodoRead(item.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (epoch == authSession.currentCasAccountEpoch()) {
                    // 服务端失败时不改本地未读态，只提示错误，用户可稍后重试。
                    _state.update {
                        it.copy(
                            requiresLogin = e is AppError.ReLoginRequired || it.requiresLogin,
                            toastMessage = e.toUserMessage(),
                        )
                    }
                }
            }
        }
    }

    fun loadAffairFlow(item: PortalAffairItem) {
        val cur = _state.value
        if (item.id in cur.flowStepsById || item.id in cur.loadingFlowIds) return
        val epoch = authSession.currentCasAccountEpoch()
        val affairId = item.id
        viewModelScope.launch {
            if (epoch != authSession.currentCasAccountEpoch()) return@launch
            _state.update { it.copy(loadingFlowIds = it.loadingFlowIds + affairId) }
            try {
                val steps = affairRepo.fetchFlowRecord(item)
                if (epoch == authSession.currentCasAccountEpoch()) {
                    _state.update {
                        it.copy(
                            loadingFlowIds = it.loadingFlowIds - affairId,
                            flowStepsById = it.flowStepsById + (affairId to steps),
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (epoch == authSession.currentCasAccountEpoch()) {
                    // 失败不写入空步骤，避免把“加载失败”缓存成“无进度”并阻止重试。
                    _state.update {
                        it.copy(
                            loadingFlowIds = it.loadingFlowIds - affairId,
                            requiresLogin = e is AppError.ReLoginRequired || it.requiresLogin,
                            toastMessage = e.toUserMessage(),
                        )
                    }
                }
            }
        }
    }

    private suspend fun <T> captureOutcome(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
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
    onOpenDestination: (AppDestination) -> Unit = {},
    onOpenNotificationSettings: () -> Unit = {},
    viewModel: MessageCenterViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val reduceMotion = rememberReduceMotion()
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

    val handleTodoClick: (UnifiedTodoItem) -> Unit = { todo ->
        viewModel.markTodoRead(todo)
        if (todo.processId.isNotBlank()) {
            onOpenBpmForm(todo.processId, todo.title)
        } else if (todo.url.startsWith("http://") || todo.url.startsWith("https://")) {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(todo.url)))
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                modifier = Modifier.liquidGlassTopBar(),
                colors = appTopBarColors(),
                title = { Text("全局消息中心", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    AppleGlassBackButton(onBack)
                },
                actions = {
                    if (state.casConnected && selectedTab == 1 && state.snapshot.unreadCount > 0) {
                        TextButton(onClick = viewModel::markAllRead) {
                            MorphIcon(AppIcons.DoneAll, contentDescription = null, size = 18.dp)
                            Spacer(Modifier.width(4.dp))
                            Text("全部已读")
                        }
                    }
                    IconButton(onClick = onOpenNotificationSettings) {
                        MorphIcon(AppIcons.Settings, contentDescription = "提醒设置")
                    }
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
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("全部聚合") },
                )
                val unreadSuffix = state.snapshot.unreadCount.takeIf { it > 0 }?.let { " ($it)" }.orEmpty()
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("校内消息$unreadSuffix") },
                )
                val todoTotal = state.snapshot.todos.size + state.affairs.size
                val todoSuffix = todoTotal.takeIf { it > 0 }?.let { " ($it)" }.orEmpty()
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    text = { Text("待办与审批$todoSuffix") },
                )
            }

            if (selectedTab != 0 && (!state.casConnected || state.requiresLogin)) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    EmptyStateCard(
                        icon = AppIcons.MarkEmailUnread,
                        title = "请先登录校园账号",
                        message = "登录后查看校内消息与待办审批；「全部聚合」仍可离线查看考试、快递与水电提醒",
                        actionLabel = "去登录",
                        onAction = { onOpenLogin(AuthKind.CAS) },
                    )
                }
            } else {
                HyperPullToRefreshBox(
                    loading = state.loading,
                    onRefresh = { viewModel.refresh(silent = false) },
                    enabled = state.casConnected,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    AnimatedContent(
                        targetState = selectedTab,
                        transitionSpec = {
                            if (reduceMotion) {
                                fadeIn(snap()) togetherWith fadeOut(snap())
                            } else {
                                val dir = if (targetState > initialState) 1 else -1
                                (slideInHorizontally(AppMotion.navSlideSpec()) { (it * 0.22f * dir).toInt() } +
                                    fadeIn(AppMotion.navFadeInSpec())) togetherWith
                                    (slideOutHorizontally(AppMotion.navSlideSpec()) { (-it * 0.14f * dir).toInt() } +
                                        fadeOut(AppMotion.navFadeOutSpec()))
                            }
                        },
                        label = "message_center_tab",
                    ) { tab ->
                        when (tab) {
                            0 -> UnifiedInboxPane(
                                centerState = state,
                                onOpenDestination = onOpenDestination,
                                onOpenNotificationSettings = onOpenNotificationSettings,
                                onOpenPortalMessage = viewModel::openMessage,
                                onOpenTodo = handleTodoClick,
                            )
                            1 -> MessagesListPane(
                                messages = filteredMessages,
                                unreadOnly = unreadOnly,
                                unreadCount = state.snapshot.unreadCount,
                                updatedAtMillis = state.updatedAtMillis,
                                loading = state.loading,
                                error = state.messageError,
                                onToggleUnreadOnly = { unreadOnly = it },
                                onOpenMessage = viewModel::openMessage,
                            )
                            else -> TodosAndAffairsPane(
                                todos = state.snapshot.todos,
                                affairCounts = state.snapshot.affairCounts,
                                affairTab = state.affairTab,
                                affairs = state.affairs,
                                flowStepsById = state.flowStepsById,
                                loadingFlowIds = state.loadingFlowIds,
                                loading = state.loading,
                                todoError = state.todoError,
                                affairsError = state.affairsError,
                                affairLoading = state.affairLoading,
                                onSelectAffairTab = viewModel::selectAffairTab,
                                onTodoClick = handleTodoClick,
                                onExpandAffair = viewModel::loadAffairFlow,
                            )
                        }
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
                        MorphIcon(AppIcons.OpenInNew, contentDescription = null, size = 18.dp)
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
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = !unreadOnly,
                        onClick = { onToggleUnreadOnly(false) },
                        label = { Text("全部", maxLines = 1, softWrap = false) },
                    )
                    FilterChip(
                        selected = unreadOnly,
                        onClick = { onToggleUnreadOnly(true) },
                        label = { Text("仅未读 ($unreadCount)", maxLines = 1, softWrap = false) },
                    )
                }
                if (updatedAtMillis > 0L) {
                    FreshnessBadge(updatedAtMillis = updatedAtMillis)
                }
            }
        }

        if (error != null && messages.isEmpty()) {
            item(key = "msg_err") {
                EmptyStateCard(
                    icon = AppIcons.MarkEmailUnread,
                    title = "校内消息暂未获取",
                    message = error,
                )
            }
        } else if (loading && messages.isEmpty()) {
            item(key = "msg_skel") { SkeletonListItems(count = 4) }
        } else if (messages.isEmpty()) {
            item(key = "msg_empty") {
                EmptyStateCard(
                    icon = AppIcons.MarkEmailUnread,
                    title = if (unreadOnly) "没有未读消息" else "暂无校内消息",
                    message = "",
                )
            }
        } else {
            if (error != null) {
                item(key = "msg_err_banner") {
                    SectionErrorNotice(title = "消息暂时无法更新，以下为上次内容", message = error)
                }
            }
            items(messages, key = { it.id }) { item ->
                BentoCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateItem(),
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
                            maxLines = 1,
                            softWrap = false,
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
    affairCounts: AffairCounts,
    affairTab: AffairTab,
    affairs: List<PortalAffairItem>,
    flowStepsById: Map<String, List<PortalFlowStep>>,
    loadingFlowIds: Set<String>,
    loading: Boolean,
    todoError: String?,
    affairsError: String?,
    affairLoading: Boolean,
    onSelectAffairTab: (AffairTab) -> Unit,
    onTodoClick: (UnifiedTodoItem) -> Unit,
    onExpandAffair: (PortalAffairItem) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (affairCounts.hasAny) {
            item(key = "affair_counts") {
                PrecisionSurface(
                    shape = MaterialTheme.shapes.large,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = AppSpacing.CardPadding, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        listOf(
                            "待办" to affairCounts.todo,
                            "申请中" to affairCounts.apply,
                            "已办结" to affairCounts.done,
                        ).forEach { (label, count) ->
                            if (count != null) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Text(
                                        text = count.toString(),
                                        style = MaterialTheme.typography.titleLarge.tabular(),
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(text = label, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }
        }

        if (todoError != null) {
            item(key = "todo_err") {
                if (todos.isEmpty()) {
                    val knownCount = affairCounts.todo
                    SectionErrorNotice(
                        title = when {
                            knownCount == 0 -> "当前没有待办，明细服务暂未更新"
                            knownCount != null -> "待办共 $knownCount 条，明细暂未获取"
                            else -> "待办明细暂未获取，请稍后重试"
                        },
                        message = todoError,
                    )
                } else {
                    SectionErrorNotice(title = "统一待办暂未更新，以下为上次内容", message = todoError)
                }
            }
        }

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
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusPill(
                            text = todo.status,
                            containerColor = Color(0xFFFEF3C7),
                            contentColor = Color(0xFFB45309),
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = todo.timeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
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
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AffairTab.entries.forEach { tab ->
                        FilterChip(
                            selected = affairTab == tab,
                            onClick = { onSelectAffairTab(tab) },
                            label = { Text(tab.label, maxLines = 1, softWrap = false) },
                        )
                    }
                }
            }
        }

        if (affairsError != null && affairs.isEmpty()) {
            item(key = "affair_err") { ErrorStateCard(title = "事务审批加载失败", message = affairsError) }
        } else if ((loading || affairLoading) && affairs.isEmpty()) {
            item(key = "affair_skel") { SkeletonListItems(count = 4) }
        } else if (affairs.isEmpty()) {
            item(key = "affair_empty") {
                EmptyStateCard(
                    icon = AppIcons.TaskAlt,
                    title = "暂无${affairTab.label}记录",
                    message = "下拉刷新同步最新进度",
                )
            }
        } else {
            if (affairsError != null) {
                item(key = "affair_err_banner") {
                    SectionErrorNotice(title = "事务审批暂时无法更新，以下为上次内容", message = affairsError)
                }
            }
            items(affairs, key = { "aff_${it.id}" }) { affair ->
                val steps = flowStepsById[affair.id]
                val isFlowLoading = affair.id in loadingFlowIds
                val reduceMotion = rememberReduceMotion()
                BentoCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateItem(),
                    onClick = { onExpandAffair(affair) },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusPill(
                            text = affair.status,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = affair.timeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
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
                    AnimatedVisibility(
                        visible = isFlowLoading || !steps.isNullOrEmpty(),
                        enter = expandVertically(if (reduceMotion) snap() else AppMotion.panelSpec()) +
                            fadeIn(if (reduceMotion) snap() else AppMotion.navFadeInSpec()),
                        exit = shrinkVertically(if (reduceMotion) snap() else AppMotion.panelSpec(180)) +
                            fadeOut(if (reduceMotion) snap() else AppMotion.navFadeOutSpec()),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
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
    }
}

@Composable
private fun SectionErrorNotice(title: String, message: String) {
    PrecisionSurface(
        shape = MaterialTheme.shapes.medium,
        containerColor = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = AppSpacing.CardPadding, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Text(text = message, style = MaterialTheme.typography.bodySmall)
        }
    }
}
