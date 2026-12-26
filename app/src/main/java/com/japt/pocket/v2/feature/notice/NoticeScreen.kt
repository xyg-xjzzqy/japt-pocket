package com.japt.pocket.v2.feature.notice

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.FreshnessBadge
import com.japt.pocket.v2.core.designsystem.SkeletonListItems
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.notice.NOTICE_CHANNELS
import com.japt.pocket.v2.data.notice.NOTICE_CHANNEL_ALL
import com.japt.pocket.v2.data.notice.NoticeItem
import com.japt.pocket.v2.data.notice.NoticeRefreshException
import com.japt.pocket.v2.data.notice.NoticeRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class NoticeUiState(
    val channelId: String = NOTICE_CHANNEL_ALL,
    val items: List<NoticeItem> = emptyList(),
    val readIds: Set<String> = emptySet(),
    val updatedAtMillis: Long = 0L,
    val loading: Boolean = false,
    /** 是否至少完成过一次频道加载；骨架只属于首次冷加载，刷新期间保留既有空态/错误卡。 */
    val hasSettled: Boolean = false,
    val error: String? = null,
    val searchQuery: String = "",
    val searchResults: List<NoticeItem> = emptyList(),
    val searchTotal: Int = 0,
    val searchPage: Int = 0,
    val searchHasMore: Boolean = false,
    val searchLoading: Boolean = false,
    val searchError: String? = null,
) {
    val isSearchMode: Boolean get() = searchQuery.isNotBlank()
}

internal enum class NoticeContentState {
    Loading,
    Empty,
    Items,
    ErrorOnly,
}

/**
 * 列表正文的纯状态策略。
 * - 全站搜索：有结果就继续展示（含加载更多）；无结果时先看检索中，再看错误，最后才允许空结果卡。
 * - 普通列表：保持原有逻辑，骨架只属于首次冷加载。
 */
internal fun noticeContentState(
    isSearchMode: Boolean,
    searchLoading: Boolean,
    searchError: String?,
    listLoading: Boolean,
    listHasSettled: Boolean,
    listError: String?,
    visibleItemCount: Int,
): NoticeContentState {
    if (isSearchMode) {
        return when {
            visibleItemCount > 0 -> NoticeContentState.Items
            searchLoading -> NoticeContentState.Loading
            !searchError.isNullOrBlank() -> NoticeContentState.ErrorOnly
            else -> NoticeContentState.Empty
        }
    }
    return when {
        listLoading && !listHasSettled && visibleItemCount == 0 && listError.isNullOrBlank() ->
            NoticeContentState.Loading
        visibleItemCount == 0 -> NoticeContentState.Empty
        else -> NoticeContentState.Items
    }
}

private data class OfficialSearchState(
    val query: String = "",
    val results: List<NoticeItem> = emptyList(),
    val total: Int = 0,
    val page: Int = 0,
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
)

@HiltViewModel
class NoticeViewModel @Inject constructor(
    private val authSession: AuthSessionController,
    private val repo: NoticeRepository,
) : ViewModel() {

    private val selectedChannel = MutableStateFlow(NOTICE_CHANNEL_ALL)
    private val loading = MutableStateFlow(false)
    private val settled = MutableStateFlow(false)
    private val error = MutableStateFlow<String?>(null)
    private val searchState = MutableStateFlow(OfficialSearchState())
    private var refreshJob: Job? = null
    private var searchJob: Job? = null
    private var refreshSeq = 0L
    private var searchSeq = 0L
    private var lastAccountEpoch = authSession.currentCasAccountEpoch()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val cachedList = selectedChannel.flatMapLatest { repo.observeList(it) }

    private val channelState = combine(
        selectedChannel,
        cachedList,
        repo.observeReadIds(),
        loading,
        error,
    ) { ch, snap, readIds, isLoading, err ->
        NoticeUiState(
            channelId = ch,
            items = snap?.value?.items.orEmpty(),
            readIds = readIds,
            updatedAtMillis = snap?.updatedAtMillis ?: 0L,
            loading = isLoading,
            hasSettled = settled.value,
            error = err,
        )
    }

    val state: StateFlow<NoticeUiState> = combine(
        channelState,
        searchState,
    ) { base, s ->
            base.copy(
            searchQuery = s.query,
            searchResults = s.results,
            searchTotal = s.total,
            searchPage = s.page,
            searchHasMore = s.hasMore,
            searchLoading = s.loading,
            searchError = s.error,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = NoticeUiState(),
    )

    init {
        viewModelScope.launch {
            authSession.casAccountEpoch.collect { epoch ->
                if (epoch != lastAccountEpoch) {
                    lastAccountEpoch = epoch
                    // 换号/退出：旧账号的在途结果全部作废，错误与搜索态不得串到新账号。
                    refreshSeq++
                    searchSeq++
                    refreshJob?.cancel()
                    refreshJob = null
                    searchJob?.cancel()
                    searchJob = null
                    loading.value = false
                    error.value = null
                    searchState.value = OfficialSearchState()
                }
            }
        }
        refresh()
    }

    fun selectChannel(id: String) {
        if (searchState.value.query.isNotBlank()) clearSearch()
        if (selectedChannel.value == id) return
        selectedChannel.value = id
        error.value = null
        refresh()
    }

    /** 返回本次刷新真实 Job；搜索模式下的刷新同样由返回的 Job 持有。 */
    fun refresh(): Job? {
        val activeQuery = searchState.value.query
        if (activeQuery.isNotBlank()) {
            return searchOfficial(activeQuery, append = false)
        }
        val ch = selectedChannel.value
        refreshJob?.cancel()
        val seq = ++refreshSeq
        val epoch = authSession.currentCasAccountEpoch()
        val job = viewModelScope.launch {
            loading.value = true
            error.value = null
            try {
                repo.refreshChannel(ch)
            } catch (e: CancellationException) {
                throw e
            } catch (e: NoticeRefreshException) {
                if (isCurrentRefresh(seq, epoch, ch)) error.value = e.message ?: "部分栏目刷新失败，已保留上次内容"
            } catch (e: Throwable) {
                if (isCurrentRefresh(seq, epoch, ch)) error.value = e.toUserMessage()
            } finally {
                if (isCurrentRefresh(seq, epoch, ch)) {
                    settled.value = true
                    loading.value = false
                }
            }
        }
        refreshJob = job
        return job
    }

    private fun isCurrentRefresh(seq: Long, epoch: Long, channelId: String): Boolean =
        seq == refreshSeq &&
            epoch == authSession.currentCasAccountEpoch() &&
            selectedChannel.value == channelId

    fun searchOfficial(keyword: String, append: Boolean = false): Job? {
        val q = keyword.trim()
        if (q.isEmpty()) {
            clearSearch()
            return null
        }
        val cur = searchState.value
        val nextPage = if (append && cur.query == q) cur.page + 1 else 0
        searchJob?.cancel()
        val seq = ++searchSeq
        val epoch = authSession.currentCasAccountEpoch()
        val job = viewModelScope.launch {
            searchState.update { state ->
                if (seq != searchSeq || epoch != authSession.currentCasAccountEpoch()) {
                    state
                } else if (append && state.query == q) {
                    state.copy(loading = true, error = null)
                } else {
                    OfficialSearchState(query = q, loading = true)
                }
            }
            try {
                val page = repo.searchOfficialSite(q, pageIndex = nextPage, pageSize = 15)
                searchState.update { s ->
                    if (seq != searchSeq || s.query != q || epoch != authSession.currentCasAccountEpoch()) {
                        s
                    } else {
                        val merged = if (nextPage == 0) {
                            page.items
                        } else {
                            (s.results + page.items).distinctBy { it.id }
                        }
                        s.copy(
                            results = merged,
                            total = page.total,
                            page = page.pageIndex,
                            hasMore = page.hasMore,
                            loading = false,
                            error = null,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                searchState.update { s ->
                    if (seq != searchSeq || s.query != q || epoch != authSession.currentCasAccountEpoch()) {
                        s
                    } else {
                        s.copy(loading = false, error = e.toUserMessage())
                    }
                }
            }
        }
        searchJob = job
        return job
    }

    fun clearSearch() {
        searchSeq++
        searchJob?.cancel()
        searchJob = null
        searchState.value = OfficialSearchState()
    }

    fun markRead(id: String) {
        viewModelScope.launch { repo.markRead(id) }
    }

    fun markAllVisibleRead(items: List<NoticeItem>) {
        viewModelScope.launch { repo.markAllRead(items.map { it.id }) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoticeScreen(
    initialChannelId: String = NOTICE_CHANNEL_ALL,
    onBack: () -> Unit,
    onOpenDetail: (NoticeItem) -> Unit,
    viewModel: NoticeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val reduceMotion = rememberReduceMotion()
    val keyboard = LocalSoftwareKeyboardController.current
    var keyword by rememberSaveable { mutableStateOf("") }
    val hotQueries = remember { listOf("奖学金", "放假", "专升本", "助学金", "考试", "招聘") }

    BackHandler(enabled = state.isSearchMode || keyword.isNotBlank()) {
        keyword = ""
        viewModel.clearSearch()
    }

    LaunchedEffect(initialChannelId) {
        if (initialChannelId.isNotBlank() && initialChannelId != NOTICE_CHANNEL_ALL) {
            viewModel.selectChannel(initialChannelId)
        }
    }

    fun submitOfficialSearch(q: String = keyword) {
        val trimmed = q.trim()
        keyboard?.hide()
        if (trimmed.isEmpty()) {
            viewModel.clearSearch()
        } else {
            keyword = trimmed
            viewModel.searchOfficial(trimmed, append = false)
        }
    }

    val displayedItems = remember(state.isSearchMode, state.searchResults, state.items, keyword) {
        if (state.isSearchMode) {
            state.searchResults
        } else {
            val q = keyword.trim()
            if (q.isEmpty()) {
                state.items
            } else {
                state.items.filter {
                    it.title.contains(q, ignoreCase = true) ||
                        it.summary.contains(q, ignoreCase = true) ||
                        it.channelName.contains(q, ignoreCase = true)
                }
            }
        }
    }
    val unreadCount = remember(displayedItems, state.readIds) {
        displayedItems.count { it.id !in state.readIds }
    }
    val hasUnread = unreadCount > 0
    val isRefreshing = if (state.isSearchMode) state.searchLoading else state.loading

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        snackbarHost = { AppleCenterHudHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("通知公告") },
                navigationIcon = {
                    AppleGlassBackButton(onBack)
                },
                actions = {
                    if (hasUnread) {
                        IconButton(onClick = {
                            viewModel.markAllVisibleRead(displayedItems)
                            scope.launch { snackbar.showSnackbar("已将当前列表全部标为已读") }
                        }) {
                            MorphIcon(AppIcons.DoneAll, contentDescription = "全部标为已读")
                        }
                    }
                },
            )
        },
    ) { padding ->
        HyperPullToRefreshBox(
            onRefreshJob = { viewModel.refresh() },
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "search_filter") {
                HyperTextField(
                    value = keyword,
                    onValueChange = { next ->
                        keyword = next
                        if (next.isBlank() && state.isSearchMode) {
                            viewModel.clearSearch()
                        }
                    },
                    placeholder = {
                        Text(
                            text = "搜官网通知、奖学金…",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    leadingIcon = { MorphIcon(AppIcons.Search, contentDescription = null, size = 20.dp) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submitOfficialSearch() }),
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (keyword.isNotEmpty() || state.isSearchMode) {
                                IconButton(
                                    onClick = {
                                        keyword = ""
                                        viewModel.clearSearch()
                                    },
                                ) {
                                    MorphIcon(AppIcons.Close, contentDescription = "清除搜索", size = 18.dp)
                                }
                            }
                            if (keyword.isNotBlank()) {
                                IconButton(onClick = { submitOfficialSearch() }) {
                                    MorphIcon(AppIcons.Search, contentDescription = "官网全站搜", size = 20.dp)
                                }
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (keyword.isNotBlank() && (!state.isSearchMode || state.searchQuery != keyword.trim())) {
                item(key = "search_cta") {
                    HyperSecondaryButton(
                        onClick = { submitOfficialSearch() },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        MorphIcon(AppIcons.Search, contentDescription = null, size = 18.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("在学校官网全站检索「${keyword.trim()}」")
                    }
                }
            }

            item(key = "hot_queries") {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "全站直搜：",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    hotQueries.forEach { tag ->
                        AssistChip(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                submitOfficialSearch(tag)
                            },
                            label = { Text(tag) },
                        )
                    }
                }
            }

            if (state.isSearchMode) {
                item(key = "search_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusPill(
                            text = if (state.searchLoading && state.searchResults.isEmpty()) {
                                "正在检索全站…"
                            } else {
                                "官网全站命中 ${state.searchTotal} 条"
                            },
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            onClick = {
                                keyword = ""
                                viewModel.clearSearch()
                            },
                        ) {
                            Text("返回栏目")
                        }
                    }
                }
            } else {
                item(key = "channels") {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = state.channelId == NOTICE_CHANNEL_ALL,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.selectChannel(NOTICE_CHANNEL_ALL)
                            },
                            label = { Text("全部") },
                        )
                        NOTICE_CHANNELS.forEach { ch ->
                            FilterChip(
                                selected = state.channelId == ch.id,
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.selectChannel(ch.id)
                                },
                                label = { Text(ch.name) },
                            )
                        }
                    }
                }

                if (state.updatedAtMillis > 0L || unreadCount > 0) {
                    item(key = "fresh") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (state.updatedAtMillis > 0L) {
                                FreshnessBadge(updatedAtMillis = state.updatedAtMillis)
                            }
                            if (unreadCount > 0) {
                                StatusPill(
                                    text = "未读 $unreadCount 条",
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                    }
                }
            }

            val activeError = if (state.isSearchMode) state.searchError else state.error
            if (!activeError.isNullOrBlank()) {
                item(key = "err") {
                    ErrorStateCard(
                        title = if (state.isSearchMode) "全站检索失败" else "公告刷新失败",
                        message = activeError,
                        primaryLabel = "重试",
                        onPrimary = { viewModel.refresh() },
                    )
                }
            }

            // 全站搜索无结果且仍在检索时只能显示检索中；空结果卡必须等检索结束且没有错误才出现。
            // 普通列表的骨架仍只用于首次冷加载；刷新中保留既有空态/错误卡，避免整块内容被替换再跳回。
            when (noticeContentState(
                isSearchMode = state.isSearchMode,
                searchLoading = state.searchLoading,
                searchError = state.searchError,
                listLoading = state.loading,
                listHasSettled = state.hasSettled,
                listError = state.error,
                visibleItemCount = displayedItems.size,
            )) {
                NoticeContentState.Loading -> item(key = if (state.isSearchMode) "search_loading" else "loading") {
                    if (state.isSearchMode) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "正在检索学校官网通知…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            SkeletonListItems(count = 5)
                        }
                    } else {
                        SkeletonListItems(count = 5)
                    }
                }
                NoticeContentState.Empty -> item(key = "empty") {
                    EmptyStateCard(
                        icon = AppIcons.Campaign,
                        title = if (keyword.isNotBlank()) "未找到匹配「${keyword.trim()}」的公告" else "暂无缓存公告",
                        message = when {
                            state.isSearchMode -> "学校官网全站未检索到该关键词，可换个词试试或返回栏目列表。"
                            keyword.isNotBlank() -> "当前列表未找到，可点上方按钮搜索学校官网历史公告。"
                            else -> "下拉或点击下方按钮刷新学校公告。"
                        },
                        actionLabel = when {
                            state.isSearchMode -> "返回栏目"
                            keyword.isNotBlank() -> "全站检索"
                            else -> "刷新"
                        },
                        onAction = {
                            when {
                                state.isSearchMode -> {
                                    keyword = ""
                                    viewModel.clearSearch()
                                }
                                keyword.isNotBlank() -> submitOfficialSearch()
                                else -> viewModel.refresh()
                            }
                        },
                    )
                }
                NoticeContentState.ErrorOnly -> Unit
                NoticeContentState.Items -> {
                    items(displayedItems, key = { "${it.channelId}_${it.id}" }) { item ->
                        val unread = item.id !in state.readIds
                        val itemMotion = if (reduceMotion) {
                            Modifier
                        } else {
                            Modifier.animateItem(
                                fadeInSpec = AppMotion.enterSpec<Float>(),
                                placementSpec = AppMotion.settleSpec<IntOffset>(),
                                fadeOutSpec = AppMotion.exitSpec<Float>(),
                            )
                        }
                        BentoCard(
                            modifier = Modifier.fillMaxWidth().then(itemMotion),
                            onClick = {
                                viewModel.markRead(item.id)
                                onOpenDetail(item)
                            },
                        ) {
                            Row(verticalAlignment = Alignment.Top) {
                                if (unread) {
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 6.dp, end = 8.dp)
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary),
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        item.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (item.summary.isNotBlank()) {
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            item.summary,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (item.pinned) {
                                            StatusPill(
                                                text = "置顶",
                                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                            )
                                        }
                                        Text(
                                            listOf(item.source, item.channelName, item.date.ifBlank { "日期未知" })
                                                .filter { it.isNotBlank() }
                                                .joinToString(" · "),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (state.isSearchMode && state.searchHasMore) {
                        item(key = "load_more") {
                            HyperSecondaryButton(
                                onClick = { viewModel.searchOfficial(state.searchQuery, append = true) },
                                enabled = !state.searchLoading,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (state.searchLoading) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(8.dp))
                                    Text("正在加载更多…")
                                } else {
                                    Text("加载更多（已显示 ${state.searchResults.size}/${state.searchTotal}）")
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
