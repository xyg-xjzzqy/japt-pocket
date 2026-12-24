package com.japt.pocket.v2.feature.library

import com.japt.pocket.v2.core.designsystem.AppRadii
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.compose.foundation.shape.RoundedCornerShape
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.FreshnessBadge
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.SkeletonListItems
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.rememberCopyMorphTrigger
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.core.security.AccountEpochGuard
import com.japt.pocket.v2.data.library.DueUrgency
import com.japt.pocket.v2.data.library.LibCategory
import com.japt.pocket.v2.data.library.LibClient
import com.japt.pocket.v2.data.library.LibLoan
import com.japt.pocket.v2.data.library.LibSearchHit
import com.japt.pocket.v2.data.library.LibSearchSpec
import com.japt.pocket.v2.data.library.SearchField
import com.japt.pocket.v2.domain.auth.AuthKind
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import javax.inject.Inject

@Serializable
data class SavedBooksSnapshot(val books: List<LibSearchHit> = emptyList())

data class LibraryUiState(
    val casConnected: Boolean = false,
    val loans: List<LibLoan> = emptyList(),
    val loansUpdatedAt: Long = 0L,
    val loansLoading: Boolean = false,
    val loansError: String? = null,
    val loansRequiresLogin: Boolean = false,
    val searchSpec: LibSearchSpec = LibSearchSpec(),
    val searchHits: List<LibSearchHit> = emptyList(),
    val searchTotal: Int = 0,
    val searchHasMore: Boolean = false,
    val searchLoading: Boolean = false,
    val searchError: String? = null,
    val discoverBooks: List<LibSearchHit> = emptyList(),
    val discoverTopic: String = "",
    val discoverLoading: Boolean = false,
    val discoverError: String? = null,
    val hotKeywords: List<String> = emptyList(),
    val categories: List<LibCategory> = emptyList(),
    val categoriesLoading: Boolean = false,
    val savedBooks: List<LibSearchHit> = emptyList(),
    val message: String? = null,
    val diagnostic: String? = null,
    val diagnosing: Boolean = false,
    /** 续借按钮的单条锁；存在 key 时该条不可再次提交。 */
    val renewalPhases: Map<String, LibRenewalPhase> = emptyMap(),
)

private data class LibVolatile(
    val loansLoading: Boolean = false,
    val loansError: String? = null,
    val loansRequiresLogin: Boolean = false,
    val searchSpec: LibSearchSpec = LibSearchSpec(),
    val searchHits: List<LibSearchHit> = emptyList(),
    val searchTotal: Int = 0,
    val searchHasMore: Boolean = false,
    val searchLoading: Boolean = false,
    val searchError: String? = null,
    val discoverBooks: List<LibSearchHit> = emptyList(),
    val discoverTopic: String = "",
    val discoverLoading: Boolean = false,
    val discoverError: String? = null,
    val hotKeywords: List<String> = emptyList(),
    val categories: List<LibCategory> = emptyList(),
    val categoriesLoading: Boolean = false,
    val message: String? = null,
    val diagnostic: String? = null,
    val diagnosing: Boolean = false,
    val renewalState: LibRenewalState = LibRenewalState(),
)

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val libClient: LibClient,
    private val authSession: AuthSessionController,
    private val cacheStore: EncryptedCacheStore,
) : ViewModel() {

    private val volatile = MutableStateFlow(LibVolatile())
    private var lastDiscoverCode: String? = null
    private var lastCasVersion: Long = Long.MIN_VALUE
    private var lastCasConnected: Boolean? = null
    private var initialDelayDone = false
    private val accountLock = Any()
    private val accountEpoch = AccountEpochGuard(DISCONNECTED_EPOCH, initiallyActive = true)
    private val savedBooksMutex = Mutex()
    private var loansJob: Deferred<Boolean>? = null
    private var searchJob: Job? = null
    private var autoRefreshJob: Job? = null
    private var discoverJob: Job? = null
    private var categoriesJob: Job? = null
    private var hotJob: Job? = null
    private var diagnoseJob: Job? = null
    private val renewLock = Any()
    private val renewJobs = mutableMapOf<String, Job>()

    init {
        viewModelScope.launch {
            combine(
                authSession.connectedKinds,
                authSession.casAccountEpoch,
            ) { kinds, ver -> (AuthKind.CAS in kinds) to ver }
                .distinctUntilChanged()
                .collect { (connected, ver) ->
                    val changed = lastCasConnected != connected || (connected && lastCasVersion != ver)
                    if (changed) {
                        synchronized(accountLock) {
                            accountEpoch.reset(
                                newEpoch = if (connected) ver else DISCONNECTED_EPOCH,
                                activeNow = true,
                            )
                        }
                        cancelAccountJobs()
                        clearAccountState()
                        lastCasVersion = ver
                        lastCasConnected = connected
                        if (connected) {
                            scheduleRefresh()
                        }
                    }
                }
        }
    }

    val state: StateFlow<LibraryUiState> = combine(
        authSession.connectedKinds,
        authSession.casAccountEpoch,
        libClient.observeCachedLoans(),
        cacheStore.observe(KEY_SAVED_BOOKS, SavedBooksSnapshot.serializer()),
        volatile,
    ) { kinds, ver, cached, saved, v ->
        val connected = AuthKind.CAS in kinds
        val visibleCache = cached?.takeIf { connected && it.value.casVersion == ver && ver >= 0L }
        LibraryUiState(
            casConnected = connected,
            loans = visibleCache?.value?.loans.orEmpty(),
            loansUpdatedAt = visibleCache?.updatedAtMillis ?: 0L,
            loansLoading = v.loansLoading,
            loansError = v.loansError,
            loansRequiresLogin = v.loansRequiresLogin,
            searchSpec = v.searchSpec,
            searchHits = v.searchHits,
            searchTotal = v.searchTotal,
            searchHasMore = v.searchHasMore,
            searchLoading = v.searchLoading,
            searchError = v.searchError,
            discoverBooks = v.discoverBooks,
            discoverTopic = v.discoverTopic,
            discoverLoading = v.discoverLoading,
            discoverError = v.discoverError,
            hotKeywords = v.hotKeywords,
            categories = v.categories,
            categoriesLoading = v.categoriesLoading,
            savedBooks = saved?.value?.books.orEmpty(),
            message = v.message,
            diagnostic = v.diagnostic,
            diagnosing = v.diagnosing,
            renewalPhases = v.renewalState.phases,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = LibraryUiState(),
    )

    fun toggleBookmark(hit: LibSearchHit) {
        viewModelScope.launch {
            savedBooksMutex.withLock {
                val cur = cacheStore.get(KEY_SAVED_BOOKS, SavedBooksSnapshot.serializer())?.value?.books.orEmpty()
                val key = hit.bookRecno.ifBlank { "${hit.title}|${hit.callNo}" }
                val exists = cur.any { it.bookRecno.ifBlank { "${it.title}|${it.callNo}" } == key }
                val next = if (exists) {
                    cur.filterNot { it.bookRecno.ifBlank { "${it.title}|${it.callNo}" } == key }
                } else {
                    listOf(hit) + cur
                }
                cacheStore.put(KEY_SAVED_BOOKS, owner = null, value = SavedBooksSnapshot(next), serializer = SavedBooksSnapshot.serializer())
                notify(if (exists) "已从书单移除《${hit.title}》" else "已收藏《${hit.title}》到书单")
            }
        }
    }

    private companion object {
        const val KEY_SAVED_BOOKS = "lib_saved_books_v1"
        const val DISCONNECTED_EPOCH = -1L
    }

    private fun operationToken(): AccountEpochGuard.Token<Long> {
        val connected = AuthKind.CAS in authSession.connectedKinds.value
        val expected = if (connected) authSession.casAccountEpoch.value else DISCONNECTED_EPOCH
        synchronized(accountLock) {
            val current = accountEpoch.capture()
            return if (current.active && current.epoch == expected) {
                current
            } else {
                accountEpoch.reset(newEpoch = expected, activeNow = true)
            }
        }
    }

    private fun isCurrent(token: AccountEpochGuard.Token<Long>): Boolean {
        val connected = AuthKind.CAS in authSession.connectedKinds.value
        val expected = if (connected) authSession.casAccountEpoch.value else DISCONNECTED_EPOCH
        return accountEpoch.isCurrent(token) && token.epoch == expected
    }

    private fun cancelAccountJobs() {
        autoRefreshJob?.cancel()
        autoRefreshJob = null
        loansJob?.cancel()
        loansJob = null
        searchJob?.cancel()
        searchJob = null
        discoverJob?.cancel()
        discoverJob = null
        categoriesJob?.cancel()
        categoriesJob = null
        hotJob?.cancel()
        hotJob = null
        diagnoseJob?.cancel()
        diagnoseJob = null
        // 续借属于非幂等写：账号切换后取消等待协程并丢弃其回调，但绝不重新发送。
        synchronized(renewLock) {
            renewJobs.values.forEach { it.cancel() }
            renewJobs.clear()
        }
    }

    private fun clearAccountState() {
        // 书单是全局保存内容，不随账号切换清空；其余界面状态全部属于旧账号 epoch。
        volatile.value = LibVolatile()
        lastDiscoverCode = null
    }

    private fun scheduleRefresh() {
        autoRefreshJob?.cancel()
        autoRefreshJob = viewModelScope.launch {
            val token = operationToken()
            if (!initialDelayDone) {
                initialDelayDone = true
                delay(220L)
            }
            if (!isCurrent(token)) return@launch
            refreshLoans()
        }
    }

    /** 返回本次真实借阅同步 Job；未连接、账号已切换或已有请求在途时不产生任务。 */
    fun refreshLoans(): Job? {
        if (AuthKind.CAS !in authSession.connectedKinds.value) return null
        return launchLoansRefresh(operationToken())
    }

    /**
     * 唯一创建在借同步的入口。[Deferred] 的布尔结果表示本次服务端同步是否成功；
     * 取消仍按结构化并发向上传播，业务失败则被本任务记录并返回 false。
     */
    private fun launchLoansRefresh(token: AccountEpochGuard.Token<Long>): Deferred<Boolean>? {
        if (token.epoch != authSession.casAccountEpoch.value) return null
        if (loansJob?.isActive == true) return null
        // 只允许在本次刷新开始前就等待核对的记录被这次成功快照解锁；旧的在途刷新不能解锁新结果。
        val reconcileKeys = synchronized(renewLock) { volatile.value.renewalState.awaitingSyncKeys() }
        val request = viewModelScope.async(start = CoroutineStart.LAZY) {
            if (!isCurrent(token)) return@async false
            volatile.update { it.copy(loansLoading = true, loansError = null, loansRequiresLogin = false) }
            try {
                libClient.currentLoans()
                if (!isCurrent(token)) return@async false
                volatile.update {
                    it.copy(
                        loansLoading = false,
                        renewalState = it.renewalState.onRefreshSucceeded(reconcileKeys),
                    )
                }
                true
            } catch (e: CancellationException) {
                if (isCurrent(token)) volatile.update { it.copy(loansLoading = false) }
                throw e
            } catch (e: AppError.ReLoginRequired) {
                if (!isCurrent(token)) return@async false
                volatile.update { it.copy(loansLoading = false, loansError = e.toUserMessage(), loansRequiresLogin = true) }
                false
            } catch (e: Throwable) {
                if (!isCurrent(token)) return@async false
                volatile.update { it.copy(loansLoading = false, loansError = e.toUserMessage()) }
                false
            }
        }
        loansJob = request
        request.start()
        return request
    }

    /**
     * 续借成功后的同步：若已有刷新在途，先等它彻底结束，再发起/接管一次新的刷新。
     * 唯一一条非幂等续借写请求从进入 [renew] 到本函数返回期间始终持有该条记录的锁。
     */
    private suspend fun refreshLoansAfterRenew(token: AccountEpochGuard.Token<Long>): Boolean {
        val inFlight = loansJob?.takeIf { it.isActive }
        when (planLibRenewalRefresh(inFlight != null)) {
            LibRenewalRefreshPlan.WAIT_THEN_START_FRESH -> {
                inFlight?.join()
                if (!isCurrent(token)) return false
            }
            LibRenewalRefreshPlan.START_FRESH -> Unit
        }
        val fresh = launchLoansRefresh(operationToken())
        if (fresh != null) return fresh.await()
        // 等旧刷新结束的间隙里，另一个调用者可能已经启动了 renewal 之后的新刷新；接管并等它结束，
        // 不能把 refresh 因已有任务在途而返回 null 当作“已经刷新完成”。
        val concurrent = loansJob?.takeIf { it.isActive } ?: return false
        return concurrent.await()
    }

    fun renew(loan: LibLoan) {
        if (AuthKind.CAS !in authSession.connectedKinds.value) {
            notify("请先连接统一身份认证后再续借")
            return
        }
        val key = loan.barcode.ifBlank { loan.title }
        val token = operationToken()
        if (!isCurrent(token)) return
        val begun = synchronized(renewLock) {
            val current = volatile.value.renewalState
            val next = current.begin(key)
            if (next != null) {
                volatile.update { it.copy(renewalState = next) }
                true
            } else {
                false
            }
        }
        if (!begun) return
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val res = libClient.renew(loan)
                if (!isCurrent(token)) return@launch
                synchronized(renewLock) {
                    if (isCurrent(token)) {
                        volatile.update {
                            it.copy(
                                message = res.message,
                                renewalState = it.renewalState.onRenewResult(key, res.ok),
                            )
                        }
                    }
                }
                if (res.ok == true) {
                    val refreshed = refreshLoansAfterRenew(token)
                    if (!isCurrent(token)) return@launch
                    synchronized(renewLock) {
                        if (isCurrent(token)) {
                            volatile.update {
                                it.copy(renewalState = it.renewalState.onRenewSyncSettled(key, refreshed))
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                // 账号切换会清空所有锁；其他发生在写请求/等待刷新期间的取消说明结果尚未确认，保守锁定。
                if (isCurrent(token)) {
                    synchronized(renewLock) {
                        if (isCurrent(token)) {
                            volatile.update { it.copy(renewalState = it.renewalState.onRenewUncertain(key)) }
                        }
                    }
                }
                throw e
            } catch (e: Throwable) {
                if (isCurrent(token)) {
                    synchronized(renewLock) {
                        if (isCurrent(token)) {
                            volatile.update {
                                it.copy(
                                    message = e.toUserMessage(),
                                    renewalState = it.renewalState.onRenewUncertain(key),
                                )
                            }
                        }
                    }
                }
            } finally {
                // 锁的释放只由上面的明确状态迁移完成；这里只清理同 epoch 的 Job 引用。
                synchronized(renewLock) {
                    if (!isCurrent(token)) return@synchronized
                    renewJobs.remove(key)
                }
            }
        }
        synchronized(renewLock) {
            if (!isCurrent(token)) {
                job.cancel()
                return
            }
            renewJobs[key] = job
        }
        job.start()
    }

    fun search(keyword: String, field: SearchField = volatile.value.searchSpec.field, page: Int = 1) {
        val trimmed = keyword.trim()
        if (trimmed.isBlank()) {
            clearSearch()
            return
        }
        if (page == 1) {
            searchJob?.cancel()
        } else if (searchJob?.isActive == true) {
            return
        }
        val spec = volatile.value.searchSpec.copy(keyword = trimmed, field = field, page = page)
        val token = operationToken()
        searchJob = viewModelScope.launch {
            if (!isCurrent(token)) return@launch
            volatile.update { it.copy(searchSpec = spec, searchLoading = true, searchError = null) }
            try {
                val res = libClient.search(spec)
                if (!isCurrent(token)) return@launch
                volatile.update { cur ->
                    if (!isCurrent(token) || cur.searchSpec.keyword != trimmed || cur.searchSpec.field != field) {
                        cur
                    } else {
                        val merged = if (page == 1) res.hits else cur.searchHits + res.hits
                        cur.copy(
                            searchLoading = false,
                            searchHits = merged,
                            searchTotal = res.totalCount,
                            searchHasMore = res.hasMore,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrent(token)) return@launch
                volatile.update { cur ->
                    if (cur.searchSpec.keyword != trimmed || cur.searchSpec.field != field) {
                        cur
                    } else {
                        cur.copy(searchLoading = false, searchError = e.toUserMessage())
                    }
                }
            }
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        volatile.update {
            it.copy(
                searchSpec = it.searchSpec.copy(keyword = "", page = 1),
                searchHits = emptyList(),
                searchTotal = 0,
                searchHasMore = false,
                searchLoading = false,
                searchError = null,
            )
        }
        if (volatile.value.discoverBooks.isEmpty()) {
            loadRandomBooks()
        }
    }

    fun loadRandomBooks() {
        if (discoverJob?.isActive == true) return
        val token = operationToken()
        discoverJob = viewModelScope.launch {
            if (!isCurrent(token)) return@launch
            volatile.update { it.copy(discoverLoading = true, discoverError = null) }
            try {
                val batch = libClient.randomDiscovery(count = 10, excludeCode = lastDiscoverCode)
                if (!isCurrent(token)) return@launch
                lastDiscoverCode = batch.categoryCode
                volatile.update {
                    it.copy(
                        discoverLoading = false,
                        discoverBooks = batch.hits,
                        discoverTopic = batch.categoryLabel,
                        discoverError = if (batch.hits.isEmpty()) "暂未获取到馆藏书目，可点击换一批重试" else null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrent(token)) return@launch
                volatile.update { it.copy(discoverLoading = false, discoverError = e.toUserMessage()) }
            }
        }
    }

    fun loadCategories(parentId: String = "0") {
        if (categoriesJob?.isActive == true) return
        val token = operationToken()
        categoriesJob = viewModelScope.launch {
            if (!isCurrent(token)) return@launch
            volatile.update { it.copy(categoriesLoading = true) }
            try {
                val list = libClient.categories(parentId)
                if (!isCurrent(token)) return@launch
                volatile.update { it.copy(categoriesLoading = false, categories = list) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                if (isCurrent(token)) volatile.update { it.copy(categoriesLoading = false) }
            }
        }
    }

    fun loadHotKeywords() {
        if (volatile.value.hotKeywords.isNotEmpty()) return
        if (hotJob?.isActive == true) return
        val token = operationToken()
        hotJob = viewModelScope.launch {
            if (!isCurrent(token)) return@launch
            try {
                val words = libClient.fetchHotKeywords()
                if (isCurrent(token) && words.isNotEmpty()) {
                    volatile.update { it.copy(hotKeywords = words) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // 热搜词是可选装饰数据，失败保持空即可。
            }
        }
    }

    fun runDiagnose() {
        if (diagnoseJob?.isActive == true) return
        if (AuthKind.CAS !in authSession.connectedKinds.value) {
            notify("请先连接统一身份认证后再诊断")
            return
        }
        val token = operationToken()
        diagnoseJob = viewModelScope.launch {
            if (!isCurrent(token)) return@launch
            volatile.update { it.copy(diagnosing = true) }
            try {
                val text = libClient.diagnoseLoans()
                if (!isCurrent(token)) return@launch
                volatile.update { it.copy(diagnosing = false, diagnostic = text) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isCurrent(token)) {
                    volatile.update { it.copy(diagnosing = false, diagnostic = "诊断失败：${e.toUserMessage()}") }
                }
            }
        }
    }

    fun notify(text: String) = volatile.update { it.copy(message = text) }

    fun consumeMessage() = volatile.update { it.copy(message = null) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onBack: () -> Unit,
    onOpenLogin: (AuthKind) -> Unit,
    onOpenBook: (recno: String) -> Unit,
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    val reduceMotion = rememberReduceMotion()
    var query by rememberSaveable { mutableStateOf("") }
    var searchField by remember { mutableStateOf(SearchField.ANY) }

    BackHandler(enabled = tabIndex == 1 && (query.isNotBlank() || state.searchSpec.keyword.isNotBlank())) {
        query = ""
        viewModel.clearSearch()
    }

    fun copyCallNo(callNo: String) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText("call_no", callNo))
        viewModel.notify("已复制索书号：$callNo")
    }

    LaunchedEffect(tabIndex) {
        if (tabIndex == 1) {
            if (state.discoverBooks.isEmpty() && !state.discoverLoading) {
                viewModel.loadRandomBooks()
            }
            if (state.hotKeywords.isEmpty()) {
                viewModel.loadHotKeywords()
            }
        }
        if (tabIndex == 3 && state.categories.isEmpty()) viewModel.loadCategories()
    }
    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(msg)
        viewModel.consumeMessage()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("图书借阅") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        MorphIcon(AppIcons.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            PrimaryTabRow(selectedTabIndex = tabIndex) {
                listOf("我的在借", "馆藏检索", "书单(${state.savedBooks.size})", "分类").forEachIndexed { i, title ->
                    Tab(
                        selected = tabIndex == i,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            tabIndex = i
                        },
                        text = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }

            AnimatedContent(
                targetState = tabIndex,
                transitionSpec = {
                    fadeIn(
                        animationSpec = if (reduceMotion) snap<Float>() else AppMotion.enterSpec<Float>(),
                    ) togetherWith fadeOut(
                        animationSpec = if (reduceMotion) snap<Float>() else AppMotion.exitSpec<Float>(),
                    )
                },
                label = "library_tab",
            ) { currentTab ->
                when (currentTab) {
                    0 -> LoansTab(
                        state = state,
                        onOpenLogin = onOpenLogin,
                        onRefresh = { viewModel.refreshLoans() },
                        onRenew = viewModel::renew,
                        onDiagnose = viewModel::runDiagnose,
                        onCopied = {
                            viewModel.notify("已复制图书馆接口诊断信息")
                        },
                    )
                    1 -> SearchTab(
                        state = state,
                        query = query,
                        field = searchField,
                        onQueryChange = { next ->
                            query = next
                            if (next.isBlank()) viewModel.clearSearch()
                        },
                        onClearQuery = {
                            query = ""
                            viewModel.clearSearch()
                        },
                        onFieldChange = { searchField = it },
                        onSearch = { viewModel.search(query, searchField, 1) },
                        onQuickSearch = { kw ->
                            query = kw
                            searchField = SearchField.ANY
                            viewModel.search(kw, SearchField.ANY, 1)
                        },
                        onLoadMore = { viewModel.search(state.searchSpec.keyword, state.searchSpec.field, state.searchSpec.page + 1) },
                        onShuffleDiscover = viewModel::loadRandomBooks,
                        onCopyCallNo = ::copyCallNo,
                        onToggleBookmark = viewModel::toggleBookmark,
                        onOpenBook = onOpenBook,
                    )
                    2 -> SavedBooksTab(
                        books = state.savedBooks,
                        onCopyCallNo = ::copyCallNo,
                        onToggleBookmark = viewModel::toggleBookmark,
                        onOpenBook = onOpenBook,
                        onGoSearch = { tabIndex = 1 },
                    )
                    else -> CategoriesTab(
                        state = state,
                        onPickCategory = { cat ->
                            val q = cat.name.ifBlank { cat.id }
                            query = q
                            searchField = SearchField.CLASS
                            tabIndex = 1
                            viewModel.search(q, SearchField.CLASS, 1)
                        },
                        onReload = { viewModel.loadCategories() },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoansTab(
    state: LibraryUiState,
    onOpenLogin: (AuthKind) -> Unit,
    onRefresh: () -> Job?,
    onRenew: (LibLoan) -> Unit,
    onDiagnose: () -> Unit,
    onCopied: () -> Unit,
) {
    val context = LocalContext.current
    HyperPullToRefreshBox(
        onRefreshJob = { if (state.casConnected) onRefresh() else null },
        enabled = state.casConnected,
        modifier = Modifier.fillMaxSize(),
    ) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!state.casConnected) {
            item {
                EmptyStateCard(
                    icon = AppIcons.MenuBook,
                    title = "连接统一身份认证查看在借图书",
                    message = "馆藏检索与分类浏览可免登录直接使用；查看在借与续借需连接校园门户。",
                    actionLabel = "连接统一身份认证",
                    onAction = { onOpenLogin(AuthKind.CAS) },
                )
            }
            return@LazyColumn
        }

        if (state.loansUpdatedAt > 0L) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FreshnessBadge(updatedAtMillis = state.loansUpdatedAt)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDiagnose, enabled = !state.diagnosing) {
                        Text(if (state.diagnosing) "诊断中…" else "接口诊断")
                    }
                }
            }
        }

        if (!state.loansError.isNullOrBlank()) {
            item {
                ErrorStateCard(
                    title = if (state.loansRequiresLogin) "需要重新连接" else "读取在借失败",
                    message = state.loansError.orEmpty(),
                    primaryLabel = if (state.loansRequiresLogin) "连接统一身份认证" else "重试",
                    onPrimary = { if (state.loansRequiresLogin) onOpenLogin(AuthKind.CAS) else onRefresh() },
                )
            }
        }

        if (state.loansLoading && state.loans.isEmpty()) {
            item { SkeletonListItems(count = 4) }
        } else if (state.loans.isEmpty() && !state.loansLoading) {
            item {
                EmptyStateCard(
                    icon = AppIcons.MenuBook,
                    title = "当前没有在借图书",
                    message = "已自动通过 OPAC 与智慧门户双源核对；若刚借出可点击重新同步，或点下方接口诊断排查。",
                    actionLabel = "重新同步",
                    onAction = { onRefresh() },
                )
            }
            if (state.loansUpdatedAt == 0L) {
                item {
                    HyperSecondaryButton(
                        onClick = onDiagnose,
                        enabled = !state.diagnosing,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (state.diagnosing) "诊断中…" else "排查原因（接口诊断）")
                    }
                }
            }
        } else {
            itemsIndexed(state.loans, key = { idx, loan -> "${idx}_${loan.barcode}_${loan.title}" }) { _, loan ->
                val days = loan.daysLeft()
                val urgency = DueUrgency.of(days)
                BentoCard(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(loan.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                listOf(loan.author, loan.location).filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "应还：${loan.dueText.ifBlank { "未知" }}",
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        days?.let { d ->
                            StatusPill(
                                text = if (d < 0) "已逾期 ${-d} 天" else "剩 ${d} 天",
                                containerColor = when (urgency) {
                                    DueUrgency.OVERDUE, DueUrgency.SOON -> MaterialTheme.colorScheme.errorContainer
                                    DueUrgency.WEEK -> MaterialTheme.colorScheme.tertiaryContainer
                                    else -> MaterialTheme.colorScheme.secondaryContainer
                                },
                                contentColor = when (urgency) {
                                    DueUrgency.OVERDUE, DueUrgency.SOON -> MaterialTheme.colorScheme.onErrorContainer
                                    DueUrgency.WEEK -> MaterialTheme.colorScheme.onTertiaryContainer
                                    else -> MaterialTheme.colorScheme.onSecondaryContainer
                                },
                            )
                        }
                    }
                    days?.let { d ->
                        val remainRatio = (d.coerceIn(0, 30) / 30f).coerceIn(0.04f, 1f)
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { if (d < 0) 1f else remainRatio },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(AppRadii.Pill)),
                            color = when (urgency) {
                                DueUrgency.OVERDUE, DueUrgency.SOON -> MaterialTheme.colorScheme.error
                                DueUrgency.WEEK -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.primary
                            },
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        )
                    }
                    if (loan.renewUrl != null || loan.renewArg != null || loan.barcode.isNotBlank()) {
                        val renewalKey = loan.barcode.ifBlank { loan.title }
                        val renewalPhase = state.renewalPhases[renewalKey]
                        Spacer(Modifier.height(10.dp))
                        HyperSecondaryButton(
                            onClick = { onRenew(loan) },
                            enabled = renewalPhase == null,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                when (renewalPhase) {
                                    LibRenewalPhase.SUBMITTING -> "续借申请中…"
                                    LibRenewalPhase.REFRESHING -> "正在同步续借结果…"
                                    LibRenewalPhase.AWAITING_SYNC -> "请刷新核对续借结果"
                                    null -> "申请续借"
                                },
                            )
                        }
                    }
                }
            }
        }

        if (!state.diagnostic.isNullOrBlank()) {
            item(key = "lib_diag") {
                BentoCard(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "图书馆接口诊断",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        val (diagCopied, markDiagCopied) = rememberCopyMorphTrigger()
                        HyperSecondaryButton(onClick = {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("lib_diag", state.diagnostic))
                            markDiagCopied()
                            onCopied()
                        }) {
                            MorphIcon(
                                icon = if (diagCopied) AppIcons.Check else AppIcons.ContentCopy,
                                contentDescription = null,
                                size = 16.dp,
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(if (diagCopied) "已复制" else "复制")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    SelectionContainer {
                        Text(
                            state.diagnostic,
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

@Composable
private fun SearchTab(
    state: LibraryUiState,
    query: String,
    field: SearchField,
    onQueryChange: (String) -> Unit,
    onClearQuery: () -> Unit,
    onFieldChange: (SearchField) -> Unit,
    onSearch: () -> Unit,
    onQuickSearch: (String) -> Unit,
    onLoadMore: () -> Unit,
    onShuffleDiscover: () -> Unit,
    onCopyCallNo: (String) -> Unit,
    onToggleBookmark: (LibSearchHit) -> Unit,
    onOpenBook: (String) -> Unit,
) {
    val savedKeys = remember(state.savedBooks) {
        state.savedBooks.map { it.bookRecno.ifBlank { "${it.title}|${it.callNo}" } }.toSet()
    }
    val reduceMotion = rememberReduceMotion()
    val keyboard = LocalSoftwareKeyboardController.current
    val showingDiscovery = query.isBlank() && state.searchHits.isEmpty() && !state.searchLoading
    val defaultTags = remember { listOf("Python", "高等数学", "英语", "护理", "会计", "红楼梦") }
    val quickTags = state.hotKeywords.ifEmpty { defaultTags }

    fun submitSearch() {
        keyboard?.hide()
        onSearch()
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "search_box") {
            BentoCard(modifier = Modifier.fillMaxWidth()) {
                HyperTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    label = { Text("书名 / 作者 / ISBN / 分类号") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submitSearch() }),
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = onClearQuery) {
                                    MorphIcon(AppIcons.Close, contentDescription = "清空搜索词", size = 18.dp)
                                }
                            }
                            IconButton(onClick = ::submitSearch) {
                                MorphIcon(AppIcons.Search, contentDescription = "检索", size = 20.dp)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SearchField.entries.forEach { f ->
                        FilterChip(selected = field == f, onClick = { onFieldChange(f) }, label = { Text(f.label) })
                    }
                }
            }
        }

        if (showingDiscovery) {
            item(key = "quick_tags") {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (state.hotKeywords.isNotEmpty()) "全校热搜：" else "热搜：",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    quickTags.forEach { tag ->
                        AssistChip(
                            onClick = {
                                keyboard?.hide()
                                onQuickSearch(tag)
                            },
                            label = { Text(tag) },
                        )
                    }
                }
            }
            item(key = "discover_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "馆藏随机漫游",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    if (state.discoverTopic.isNotBlank()) {
                        Spacer(Modifier.width(8.dp))
                        StatusPill(
                            text = state.discoverTopic,
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = onShuffleDiscover,
                        enabled = !state.discoverLoading,
                    ) {
                        MorphIcon(AppIcons.Shuffle, contentDescription = null, size = 16.dp)
                        Spacer(Modifier.width(4.dp))
                        Text(if (state.discoverLoading) "挑书中…" else "换一批")
                    }
                }
            }

            if (!state.discoverError.isNullOrBlank()) {
                item(key = "discover_err") {
                    ErrorStateCard(
                        title = "随机漫游暂未加载",
                        message = state.discoverError.orEmpty(),
                        primaryLabel = "换一批试试",
                        onPrimary = onShuffleDiscover,
                    )
                }
            }

            if (state.discoverLoading && state.discoverBooks.isEmpty()) {
                item(key = "discover_loading") { SkeletonListItems(count = 5) }
            } else {
                itemsIndexed(
                    items = state.discoverBooks,
                    key = { idx, hit -> "disc_${idx}_${hit.bookRecno}_${hit.title}" },
                ) { _, hit ->
                    val bKey = hit.bookRecno.ifBlank { "${hit.title}|${hit.callNo}" }
                    // 书目卡片：入场/退出走 AppMotion，排序与占位变化用统一落位曲线；减弱动效时全部关闭。
                    val itemMotion = if (reduceMotion) {
                        Modifier
                    } else {
                        Modifier.animateItem(
                            fadeInSpec = AppMotion.enterSpec<Float>(),
                            placementSpec = AppMotion.settleSpec<IntOffset>(),
                            fadeOutSpec = AppMotion.exitSpec<Float>(),
                        )
                    }
                    BookHitCard(
                        hit = hit,
                        bookmarked = bKey in savedKeys,
                        onToggleBookmark = { onToggleBookmark(hit) },
                        onCopyCallNo = onCopyCallNo,
                        onOpenBook = onOpenBook,
                        modifier = itemMotion,
                    )
                }
            }
        } else {
            if (!state.searchError.isNullOrBlank()) {
                item(key = "search_err") {
                    ErrorStateCard(title = "检索失败", message = state.searchError.orEmpty(), primaryLabel = "重试", onPrimary = onSearch)
                }
            }

            if (state.searchLoading && state.searchHits.isEmpty()) {
                item(key = "search_loading") { SkeletonListItems(count = 5) }
            } else {
                itemsIndexed(
                    items = state.searchHits,
                    key = { idx, hit -> "hit_${idx}_${hit.bookRecno}_${hit.title}_${hit.callNo}" },
                ) { _, hit ->
                    val bKey = hit.bookRecno.ifBlank { "${hit.title}|${hit.callNo}" }
                    val itemMotion = if (reduceMotion) {
                        Modifier
                    } else {
                        Modifier.animateItem(
                            fadeInSpec = AppMotion.enterSpec<Float>(),
                            placementSpec = AppMotion.settleSpec<IntOffset>(),
                            fadeOutSpec = AppMotion.exitSpec<Float>(),
                        )
                    }
                    BookHitCard(
                        hit = hit,
                        bookmarked = bKey in savedKeys,
                        onToggleBookmark = { onToggleBookmark(hit) },
                        onCopyCallNo = onCopyCallNo,
                        onOpenBook = onOpenBook,
                        modifier = itemMotion,
                    )
                }

                if (state.searchHasMore) {
                    item(key = "load_more") {
                        Button(
                            onClick = onLoadMore,
                            enabled = !state.searchLoading,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (state.searchLoading) "加载中…" else "加载更多（共 ${state.searchTotal} 条）")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BookHitCard(
    hit: LibSearchHit,
    bookmarked: Boolean,
    onToggleBookmark: () -> Unit,
    onCopyCallNo: (String) -> Unit,
    onOpenBook: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    BentoCard(
        modifier = modifier.fillMaxWidth(),
        onClick = if (hit.bookRecno.isNotBlank()) ({ onOpenBook(hit.bookRecno) }) else null,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    hit.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOf(hit.author, hit.publisher, hit.pubYear)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                if (meta.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (hit.callNo.isNotBlank() || hit.mediaType.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (hit.callNo.isNotBlank()) {
                            val (callNoCopied, markCallNoCopied) = rememberCopyMorphTrigger()
                            StatusPill(
                                text = "索书号 ${hit.callNo}",
                                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                icon = if (callNoCopied) AppIcons.Check else AppIcons.ContentCopy,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(AppRadii.Pill))
                                    .clickable {
                                        onCopyCallNo(hit.callNo)
                                        markCallNoCopied()
                                    },
                            )
                        }
                        if (hit.mediaType.isNotBlank()) {
                            StatusPill(
                                text = hit.mediaType,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            IconButton(onClick = onToggleBookmark, modifier = Modifier.size(34.dp)) {
                MorphIcon(
                    icon = if (bookmarked) AppIcons.Bookmark else AppIcons.BookmarkBorder,
                    contentDescription = if (bookmarked) "取消收藏" else "收藏到书单",
                    tint = if (bookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    size = 20.dp,
                    active = bookmarked,
                )
            }
            if (hit.bookRecno.isNotBlank()) {
                MorphIcon(AppIcons.ChevronRight, contentDescription = null, size = 18.dp)
            }
        }
    }
}

@Composable
private fun SavedBooksTab(
    books: List<LibSearchHit>,
    onCopyCallNo: (String) -> Unit,
    onToggleBookmark: (LibSearchHit) -> Unit,
    onOpenBook: (String) -> Unit,
    onGoSearch: () -> Unit,
) {
    if (books.isEmpty()) {
        Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
            EmptyStateCard(
                icon = AppIcons.Bookmark,
                title = "还没有收藏的图书",
                message = "在馆藏检索或随机漫游中点书签图标，即可将想借的图书与索书号存入个人书单，到书架前一键查看。",
                actionLabel = "去馆藏挑书",
                onAction = onGoSearch,
            )
        }
        return
    }
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(
            items = books,
            key = { idx, hit -> "saved_${idx}_${hit.bookRecno}_${hit.title}" },
        ) { _, hit ->
            BookHitCard(
                hit = hit,
                bookmarked = true,
                onToggleBookmark = { onToggleBookmark(hit) },
                onCopyCallNo = onCopyCallNo,
                onOpenBook = onOpenBook,
            )
        }
    }
}

@Composable
private fun CategoriesTab(
    state: LibraryUiState,
    onPickCategory: (LibCategory) -> Unit,
    onReload: () -> Unit,
) {
    if (state.categoriesLoading) {
        Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
            SkeletonListItems(count = 6)
        }
        return
    }
    if (state.categories.isEmpty()) {
        Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
            EmptyStateCard(
                icon = AppIcons.MenuBook,
                title = "未能加载中图法分类",
                message = "点击重试从图书馆 OPAC 读取实时分类树。",
                actionLabel = "重试",
                onAction = onReload,
            )
        }
        return
    }
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(state.categories, key = { it.id.ifBlank { it.name } }) { cat ->
            BentoCard(modifier = Modifier.fillMaxWidth(), onClick = { onPickCategory(cat) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(cat.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    MorphIcon(AppIcons.ChevronRight, contentDescription = null, size = 20.dp)
                }
            }
        }
    }
}
