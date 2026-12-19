package com.japt.pocket.v2.feature.logistics

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.logistics.CreateRepairRequest
import com.japt.pocket.v2.data.logistics.CreateSecondHandRequest
import com.japt.pocket.v2.data.logistics.GuestbookPost
import com.japt.pocket.v2.data.logistics.LogisticsAttrNode
import com.japt.pocket.v2.data.logistics.LogisticsMemberProfile
import com.japt.pocket.v2.data.logistics.LogisticsRepository
import com.japt.pocket.v2.data.logistics.LostFoundItem
import com.japt.pocket.v2.data.logistics.RepairOrder
import com.japt.pocket.v2.data.logistics.SecondHandComment
import com.japt.pocket.v2.data.logistics.SecondHandItem
import com.japt.pocket.v2.data.library.AccountEpochGuard
import com.japt.pocket.v2.domain.auth.AuthKind
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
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
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject

data class LogisticsUiState(
    val casConnected: Boolean = false,
    val requiresLogin: Boolean = false,
    val profile: LogisticsMemberProfile? = null,
    val repairOrders: List<RepairOrder> = emptyList(),
    val attrTree: List<LogisticsAttrNode> = emptyList(),
    val guestbook: List<GuestbookPost> = emptyList(),
    val guestbookFilter: String = "",
    val lostTypeId: String = "1",
    val lostFoundItems: List<LostFoundItem> = emptyList(),
    val secondHand: List<SecondHandItem> = emptyList(),
    val tradingCategory: String = "",
    val updatedAtMillis: Long = 0L,
    val loading: Boolean = false,
    val submitting: Boolean = false,
    val uploadingPhoto: Boolean = false,
    val error: String? = null,
    val toastMessage: String? = null,
    val selectedGuestbook: GuestbookPost? = null,
    val detailLoading: Boolean = false,
    val selectedTrading: SecondHandItem? = null,
    val tradingComments: List<SecondHandComment> = emptyList(),
)

@HiltViewModel
class LogisticsViewModel @Inject constructor(
    private val authSession: AuthSessionController,
    private val repo: LogisticsRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(
        LogisticsUiState(casConnected = authSession.isConnected(AuthKind.CAS)),
    )
    val state: StateFlow<LogisticsUiState> = _state.asStateFlow()

    private var activeTab: Int = 0
    private val accountLock = Any()
    private val accountEpoch = AccountEpochGuard(UNBOUND_EPOCH, initiallyActive = false)
    private var loadJob: Job? = null
    private var attrJob: Job? = null
    private var guestbookDetailJob: Job? = null
    private var tradingDetailJob: Job? = null
    private var mutationJob: Job? = null
    private var uploadJob: Job? = null
    private var lastCasVersion = Long.MIN_VALUE
    private var lastCasConnected: Boolean? = null

    init {
        viewModelScope.launch {
            repo.observeCache().collect { cached ->
                val snap = cached?.value ?: return@collect
                val version = authSession.casAccountEpoch.value
                if (AuthKind.CAS !in authSession.connectedKinds.value || snap.casVersion != version) return@collect
                _state.update { cur ->
                    if (!cur.casConnected || lastCasVersion != version) return@update cur
                    cur.copy(
                        profile = cur.profile ?: snap.profile,
                        repairOrders = cur.repairOrders.ifEmpty { snap.repairOrders },
                        attrTree = cur.attrTree.ifEmpty { snap.attrTree },
                        guestbook = if (cur.guestbookFilter.isBlank() && cur.guestbook.isEmpty()) snap.guestbook else cur.guestbook,
                        lostFoundItems = if (cur.lostFoundItems.isEmpty()) {
                            if (cur.lostTypeId == "2") snap.lostFoundLost else snap.lostFoundFound
                        } else cur.lostFoundItems,
                        secondHand = if (cur.tradingCategory.isBlank() && cur.secondHand.isEmpty()) snap.secondHand else cur.secondHand,
                        updatedAtMillis = maxOf(cur.updatedAtMillis, cached.updatedAtMillis),
                    )
                }
            }
        }
        viewModelScope.launch {
            combine(authSession.connectedKinds, authSession.casAccountEpoch) { kinds, ver ->
                (AuthKind.CAS in kinds) to ver
            }.distinctUntilChanged().collect { (connected, ver) ->
                val epoch = if (connected) ver else UNBOUND_EPOCH
                synchronized(accountLock) {
                    // operationToken 可能已先把 guard 同步到同一 epoch，不要无谓重置并孤立新请求。
                    val current = accountEpoch.capture()
                    if (!(current.active && current.epoch == epoch)) {
                        accountEpoch.reset(newEpoch = epoch, activeNow = connected)
                    }
                }
                val changed = lastCasConnected != null &&
                    (lastCasConnected != connected || lastCasVersion != ver)
                lastCasVersion = ver
                lastCasConnected = connected
                if (changed) {
                    cancelAccountJobs()
                    // 先让仓储 epoch 失效，再清磁盘/内存；任何旧账号回调都无法回写或重新填充。
                    repo.resetSession()
                    _state.value = LogisticsUiState(casConnected = connected)
                    repo.clearCache()
                } else {
                    _state.update { it.copy(casConnected = connected) }
                }
                if (connected) {
                    refreshTab(activeTab, silent = !changed && _state.value.updatedAtMillis > 0L)
                }
            }
        }
    }

    fun onTabSelected(tab: Int) {
        activeTab = tab
        if (_state.value.casConnected) {
            refreshTab(tab, silent = hasDataForTab(tab))
        }
    }

    fun refreshCurrent() {
        refreshTab(activeTab, silent = false)
    }

    fun selectGuestbookFilter(filter: String) {
        _state.update { it.copy(guestbookFilter = filter) }
        refreshTab(1, silent = false)
    }

    fun selectLostType(typeId: String) {
        _state.update { it.copy(lostTypeId = typeId) }
        refreshTab(2, silent = false)
    }

    fun selectTradingCategory(code: String) {
        _state.update { it.copy(tradingCategory = code) }
        refreshTab(3, silent = false)
    }

    fun ensureAttrTreeLoaded() {
        if (_state.value.attrTree.isNotEmpty() || !_state.value.casConnected) return
        if (attrJob?.isActive == true) return
        val token = operationToken() ?: return
        attrJob = viewModelScope.launch {
            if (!isCurrent(token)) return@launch
            try {
                val tree = repo.fetchAttrTree()
                if (!isCurrent(token)) return@launch
                _state.update { if (isCurrent(token)) it.copy(attrTree = tree) else it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // 地点树是报修表单的辅助数据，静默失败，不覆盖主列表的错误状态。
            }
        }
    }

    fun clearToast() {
        _state.update { it.copy(toastMessage = null) }
    }

    fun openGuestbookDetail(post: GuestbookPost) {
        guestbookDetailJob?.cancel()
        val token = operationToken()
        if (token == null) {
            guestbookDetailJob = null
            _state.update { it.copy(selectedGuestbook = post, detailLoading = false) }
            return
        }
        _state.update { it.copy(selectedGuestbook = post, detailLoading = true) }
        guestbookDetailJob = viewModelScope.launch {
            try {
                val fresh = repo.fetchGuestbookDetail(post.id) ?: post
                if (!isCurrent(token)) return@launch
                _state.update { it.copy(selectedGuestbook = fresh, detailLoading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrent(token)) return@launch
                _state.update { it.copy(detailLoading = false, toastMessage = e.toUserMessage()) }
            }
        }
    }

    fun closeGuestbookDetail() {
        guestbookDetailJob?.cancel()
        guestbookDetailJob = null
        _state.update { it.copy(selectedGuestbook = null, detailLoading = false) }
    }

    fun replyGuestbook(gid: String, msg: String, onDone: () -> Unit) {
        if (msg.isBlank()) return
        runMutation("回复已发送") { token ->
            val res = repo.replyGuestbookPost(gid, msg)
            if (!isCurrent(token)) throw CancellationException("后勤账号已切换")
            val fresh = try {
                repo.fetchGuestbookDetail(gid)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            if (!isCurrent(token)) throw CancellationException("后勤账号已切换")
            if (fresh != null) _state.update { if (isCurrent(token)) it.copy(selectedGuestbook = fresh) else it }
            onDone()
            res
        }
    }

    fun createGuestbook(type: String, msg: String, photoPaths: List<String>, onDone: () -> Unit) {
        runMutation("留言已提交") { token ->
            val res = repo.createGuestbookPost(type, msg, photoPaths)
            if (!isCurrent(token)) throw CancellationException("后勤账号已切换")
            onDone()
            refreshTab(1, silent = true)
            res
        }
    }

    fun createLostFound(
        typeId: String,
        msg: String,
        linkman: String,
        tel: String,
        address: String,
        photoPaths: List<String>,
        onDone: () -> Unit,
    ) {
        runMutation("失物招领信息已发布") { token ->
            val res = repo.createLostFound(typeId, msg, linkman, tel, address, photoPaths)
            if (!isCurrent(token)) throw CancellationException("后勤账号已切换")
            onDone()
            _state.update { it.copy(lostTypeId = typeId) }
            refreshTab(2, silent = true)
            res
        }
    }

    fun openTradingDetail(item: SecondHandItem) {
        tradingDetailJob?.cancel()
        val token = operationToken()
        if (token == null) {
            tradingDetailJob = null
            _state.update { it.copy(selectedTrading = item, tradingComments = emptyList(), detailLoading = false) }
            return
        }
        _state.update { it.copy(selectedTrading = item, tradingComments = emptyList(), detailLoading = true) }
        tradingDetailJob = viewModelScope.launch {
            try {
                val comments = repo.fetchSecondHandComments(item.id)
                if (!isCurrent(token)) return@launch
                _state.update { it.copy(tradingComments = comments, detailLoading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrent(token)) return@launch
                _state.update { it.copy(detailLoading = false, toastMessage = e.toUserMessage()) }
            }
        }
    }

    fun closeTradingDetail() {
        tradingDetailJob?.cancel()
        tradingDetailJob = null
        _state.update { it.copy(selectedTrading = null, tradingComments = emptyList(), detailLoading = false) }
    }

    fun commentSecondHand(tradId: String, msg: String, onDone: () -> Unit) {
        if (msg.isBlank()) return
        runMutation("留言已发送") { token ->
            val res = repo.createSecondHandComment(tradId, msg)
            if (!isCurrent(token)) throw CancellationException("后勤账号已切换")
            val fresh = try {
                repo.fetchSecondHandComments(tradId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            if (!isCurrent(token)) throw CancellationException("后勤账号已切换")
            if (fresh != null) _state.update { if (isCurrent(token)) it.copy(tradingComments = fresh) else it }
            onDone()
            res
        }
    }

    fun createSecondHand(req: CreateSecondHandRequest, onDone: () -> Unit) {
        runMutation("二手宝贝已提交") { token ->
            val res = repo.createSecondHandItem(req)
            if (!isCurrent(token)) throw CancellationException("后勤账号已切换")
            onDone()
            refreshTab(3, silent = true)
            res
        }
    }

    fun createRepairOrder(req: CreateRepairRequest, onDone: () -> Unit) {
        runMutation("报修工单已提交") { token ->
            val res = repo.createRepairOrder(req)
            if (!isCurrent(token)) throw CancellationException("后勤账号已切换")
            onDone()
            refreshTab(0, silent = true)
            res
        }
    }

    fun cancelRepairOrder(orderId: String) {
        runMutation("已撤销工单") { token ->
            val res = repo.cancelRepairOrder(orderId)
            if (!isCurrent(token)) throw CancellationException("后勤账号已切换")
            refreshTab(0, silent = true)
            res
        }
    }

    fun rateRepairOrder(orderId: String, star: Int, repaired: Boolean, review: String, onDone: () -> Unit) {
        runMutation("评价已提交") { token ->
            val res = repo.rateRepairOrder(orderId, star, repaired, review)
            if (!isCurrent(token)) throw CancellationException("后勤账号已切换")
            onDone()
            refreshTab(0, silent = true)
            res
        }
    }

    fun addOrderNote(orderId: String, msg: String, onDone: () -> Unit) {
        val uname = _state.value.profile?.username.orEmpty()
        runMutation("工单留言已发送") { token ->
            val res = repo.addOrderNote(orderId, msg, uname)
            if (!isCurrent(token)) throw CancellationException("后勤账号已切换")
            onDone()
            res
        }
    }

    fun uploadPhoto(context: Context, uri: Uri, onUploaded: (String) -> Unit) {
        if (uploadJob?.isActive == true) return
        val token = operationToken() ?: return
        uploadJob = viewModelScope.launch {
            if (!isCurrent(token)) return@launch
            _state.update { it.copy(uploadingPhoto = true) }
            try {
                val dataUrl = withContext(Dispatchers.IO) { compressUriToDataUrl(context, uri) }
                    ?: throw IllegalStateException("无法读取所选图片")
                if (!isCurrent(token)) return@launch
                val urlPath = repo.uploadImageBase64(dataUrl)
                if (!isCurrent(token)) return@launch
                onUploaded(urlPath)
                _state.update { it.copy(uploadingPhoto = false, toastMessage = "图片上传成功") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrent(token)) return@launch
                _state.update {
                    it.copy(
                        uploadingPhoto = false,
                        requiresLogin = e is AppError.ReLoginRequired,
                        toastMessage = e.toUserMessage(),
                    )
                }
            } finally {
                if (isCurrent(token)) uploadJob = null
            }
        }
    }

    private fun refreshTab(tab: Int, silent: Boolean) {
        if (!_state.value.casConnected) return
        val token = operationToken() ?: return
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            if (!isCurrent(token)) return@launch
            if (!silent) _state.update { it.copy(loading = true, error = null) }
            try {
                coroutineScope {
                    val profileTask = if (_state.value.profile == null) {
                        async {
                            try {
                                repo.fetchProfile()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Throwable) {
                                null
                            }
                        }
                    } else null

                    when (tab) {
                        0 -> {
                            val ordersTask = async { repo.fetchRepairOrders() }
                            val attrTask = if (_state.value.attrTree.isEmpty()) {
                                async {
                                    try {
                                        repo.fetchAttrTree()
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Throwable) {
                                        null
                                    }
                                }
                            } else null
                            val orders = ordersTask.await()
                            val attrs = attrTask?.await()
                            val prof = profileTask?.await()
                            if (!isCurrent(token)) return@coroutineScope
                            _state.update { cur ->
                                if (!isCurrent(token)) return@update cur
                                cur.copy(
                                    profile = prof ?: cur.profile,
                                    repairOrders = orders,
                                    attrTree = attrs?.takeIf { it.isNotEmpty() } ?: cur.attrTree,
                                    updatedAtMillis = System.currentTimeMillis(),
                                    loading = false,
                                    error = null,
                                    requiresLogin = false,
                                )
                            }
                        }
                        1 -> {
                            val filter = _state.value.guestbookFilter
                            val posts = repo.fetchGuestbook(filter)
                            val prof = profileTask?.await()
                            if (!isCurrent(token)) return@coroutineScope
                            _state.update { cur ->
                                if (!isCurrent(token)) return@update cur
                                cur.copy(
                                    profile = prof ?: cur.profile,
                                    guestbook = posts,
                                    updatedAtMillis = System.currentTimeMillis(),
                                    loading = false,
                                    error = null,
                                    requiresLogin = false,
                                )
                            }
                        }
                        2 -> {
                            val tid = _state.value.lostTypeId
                            val items = repo.fetchLostFound(tid)
                            val prof = profileTask?.await()
                            if (!isCurrent(token)) return@coroutineScope
                            _state.update { cur ->
                                if (!isCurrent(token)) return@update cur
                                cur.copy(
                                    profile = prof ?: cur.profile,
                                    lostFoundItems = items,
                                    updatedAtMillis = System.currentTimeMillis(),
                                    loading = false,
                                    error = null,
                                    requiresLogin = false,
                                )
                            }
                        }
                        else -> {
                            val cat = _state.value.tradingCategory
                            val items = repo.fetchSecondHand(cat)
                            val prof = profileTask?.await()
                            if (!isCurrent(token)) return@coroutineScope
                            _state.update { cur ->
                                if (!isCurrent(token)) return@update cur
                                cur.copy(
                                    profile = prof ?: cur.profile,
                                    secondHand = items,
                                    updatedAtMillis = System.currentTimeMillis(),
                                    loading = false,
                                    error = null,
                                    requiresLogin = false,
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrent(token)) return@launch
                _state.update { cur ->
                    if (!isCurrent(token)) return@update cur
                    cur.copy(
                        loading = false,
                        requiresLogin = e is AppError.ReLoginRequired,
                        error = e.toUserMessage(),
                    )
                }
            }
        }
    }

    private fun runMutation(
        fallbackSuccess: String,
        block: suspend (AccountEpochGuard.Token<Long>) -> String,
    ) {
        if (mutationJob?.isActive == true) return
        val token = operationToken()
        if (token == null) {
            _state.update { it.copy(toastMessage = "请先连接统一身份认证后再操作") }
            return
        }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            if (!isCurrent(token)) return@launch
            _state.update { if (isCurrent(token)) it.copy(submitting = true) else it }
            try {
                val msg = block(token).ifBlank { fallbackSuccess }
                if (!isCurrent(token)) return@launch
                _state.update { if (isCurrent(token)) it.copy(submitting = false, toastMessage = msg) else it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrent(token)) return@launch
                _state.update {
                    if (!isCurrent(token)) return@update it
                    it.copy(
                        submitting = false,
                        requiresLogin = e is AppError.ReLoginRequired,
                        toastMessage = e.toUserMessage(),
                    )
                }
            } finally {
                if (isCurrent(token)) mutationJob = null
            }
        }
        mutationJob = job
        job.start()
    }

    private fun hasDataForTab(tab: Int): Boolean {
        val s = _state.value
        return when (tab) {
            0 -> s.repairOrders.isNotEmpty()
            1 -> s.guestbook.isNotEmpty()
            2 -> s.lostFoundItems.isNotEmpty()
            else -> s.secondHand.isNotEmpty()
        }
    }

    private fun operationToken(): AccountEpochGuard.Token<Long>? {
        if (AuthKind.CAS !in authSession.connectedKinds.value) return null
        val version = authSession.casAccountEpoch.value
        synchronized(accountLock) {
            val current = accountEpoch.capture()
            return if (current.active && current.epoch == version) {
                current
            } else {
                accountEpoch.reset(newEpoch = version, activeNow = true)
            }
        }
    }

    private fun isCurrent(token: AccountEpochGuard.Token<Long>): Boolean =
        accountEpoch.isCurrent(token) &&
            AuthKind.CAS in authSession.connectedKinds.value &&
            authSession.casAccountEpoch.value == token.epoch

    private fun cancelAccountJobs() {
        loadJob?.cancel()
        loadJob = null
        attrJob?.cancel()
        attrJob = null
        guestbookDetailJob?.cancel()
        guestbookDetailJob = null
        tradingDetailJob?.cancel()
        tradingDetailJob = null
        // 写请求取消只代表不再接收旧账号回调；底层已发出的请求绝不在这里或重连后重放。
        mutationJob?.cancel()
        mutationJob = null
        uploadJob?.cancel()
        uploadJob = null
    }

    private companion object {
        const val UNBOUND_EPOCH = -1L
    }

    private fun compressUriToDataUrl(context: Context, uri: Uri): String? {
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val maxSide = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
        var sample = 1
        while (maxSide / sample > 1200) sample *= 2
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts) ?: return null
        val scaled = if (bmp.width > 1000 || bmp.height > 1000) {
            val scale = 1000f / maxOf(bmp.width, bmp.height)
            Bitmap.createScaledBitmap(
                bmp,
                (bmp.width * scale).toInt().coerceAtLeast(1),
                (bmp.height * scale).toInt().coerceAtLeast(1),
                true,
            ).also { if (it !== bmp) bmp.recycle() }
        } else {
            bmp
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 75, out)
        scaled.recycle()
        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        return "data:image/jpeg;base64,$b64"
    }
}
