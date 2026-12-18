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
import com.japt.pocket.v2.domain.auth.AuthKind
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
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
    private var loadJob: Job? = null
    private var lastCasVersion = Long.MIN_VALUE

    init {
        viewModelScope.launch {
            repo.observeCache().collect { cached ->
                val snap = cached?.value ?: return@collect
                _state.update { cur ->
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
            combine(authSession.connectedKinds, authSession.casSessionVersion) { kinds, ver ->
                (AuthKind.CAS in kinds) to ver
            }.distinctUntilChanged().collect { (connected, ver) ->
                val changed = lastCasVersion != Long.MIN_VALUE && ver != lastCasVersion
                lastCasVersion = ver
                if (changed) repo.resetSession()
                _state.update {
                    it.copy(
                        casConnected = connected,
                        requiresLogin = if (connected) false else it.requiresLogin,
                    )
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
        viewModelScope.launch {
            runCatching { repo.fetchAttrTree() }.onSuccess { tree ->
                _state.update { it.copy(attrTree = tree) }
            }
        }
    }

    fun clearToast() {
        _state.update { it.copy(toastMessage = null) }
    }

    fun openGuestbookDetail(post: GuestbookPost) {
        _state.update { it.copy(selectedGuestbook = post, detailLoading = true) }
        viewModelScope.launch {
            try {
                val fresh = repo.fetchGuestbookDetail(post.id) ?: post
                _state.update { it.copy(selectedGuestbook = fresh, detailLoading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(detailLoading = false, toastMessage = e.toUserMessage()) }
            }
        }
    }

    fun closeGuestbookDetail() {
        _state.update { it.copy(selectedGuestbook = null, detailLoading = false) }
    }

    fun replyGuestbook(gid: String, msg: String, onDone: () -> Unit) {
        if (msg.isBlank()) return
        runMutation("回复已发送") {
            val res = repo.replyGuestbookPost(gid, msg)
            val fresh = runCatching { repo.fetchGuestbookDetail(gid) }.getOrNull()
            if (fresh != null) _state.update { it.copy(selectedGuestbook = fresh) }
            onDone()
            res
        }
    }

    fun createGuestbook(type: String, msg: String, photoPaths: List<String>, onDone: () -> Unit) {
        runMutation("留言已提交") {
            val res = repo.createGuestbookPost(type, msg, photoPaths)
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
        runMutation("失物招领信息已发布") {
            val res = repo.createLostFound(typeId, msg, linkman, tel, address, photoPaths)
            onDone()
            _state.update { it.copy(lostTypeId = typeId) }
            refreshTab(2, silent = true)
            res
        }
    }

    fun openTradingDetail(item: SecondHandItem) {
        _state.update { it.copy(selectedTrading = item, tradingComments = emptyList(), detailLoading = true) }
        viewModelScope.launch {
            try {
                val comments = repo.fetchSecondHandComments(item.id)
                _state.update { it.copy(tradingComments = comments, detailLoading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                _state.update { it.copy(detailLoading = false) }
            }
        }
    }

    fun closeTradingDetail() {
        _state.update { it.copy(selectedTrading = null, tradingComments = emptyList(), detailLoading = false) }
    }

    fun commentSecondHand(tradId: String, msg: String, onDone: () -> Unit) {
        if (msg.isBlank()) return
        runMutation("留言已发送") {
            val res = repo.createSecondHandComment(tradId, msg)
            val fresh = runCatching { repo.fetchSecondHandComments(tradId) }.getOrNull()
            if (fresh != null) _state.update { it.copy(tradingComments = fresh) }
            onDone()
            res
        }
    }

    fun createSecondHand(req: CreateSecondHandRequest, onDone: () -> Unit) {
        runMutation("二手宝贝已提交") {
            val res = repo.createSecondHandItem(req)
            onDone()
            refreshTab(3, silent = true)
            res
        }
    }

    fun createRepairOrder(req: CreateRepairRequest, onDone: () -> Unit) {
        runMutation("报修工单已提交") {
            val res = repo.createRepairOrder(req)
            onDone()
            refreshTab(0, silent = true)
            res
        }
    }

    fun cancelRepairOrder(orderId: String) {
        runMutation("已撤销工单") {
            val res = repo.cancelRepairOrder(orderId)
            refreshTab(0, silent = true)
            res
        }
    }

    fun rateRepairOrder(orderId: String, star: Int, repaired: Boolean, review: String, onDone: () -> Unit) {
        runMutation("评价已提交") {
            val res = repo.rateRepairOrder(orderId, star, repaired, review)
            onDone()
            refreshTab(0, silent = true)
            res
        }
    }

    fun addOrderNote(orderId: String, msg: String, onDone: () -> Unit) {
        val uname = _state.value.profile?.username.orEmpty()
        runMutation("工单留言已发送") {
            val res = repo.addOrderNote(orderId, msg, uname)
            onDone()
            res
        }
    }

    fun uploadPhoto(context: Context, uri: Uri, onUploaded: (String) -> Unit) {
        viewModelScope.launch {
            _state.update { it.copy(uploadingPhoto = true) }
            try {
                val dataUrl = withContext(Dispatchers.IO) { compressUriToDataUrl(context, uri) }
                    ?: throw IllegalStateException("无法读取所选图片")
                val urlPath = repo.uploadImageBase64(dataUrl)
                onUploaded(urlPath)
                _state.update { it.copy(uploadingPhoto = false, toastMessage = "图片上传成功") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update {
                    it.copy(
                        uploadingPhoto = false,
                        requiresLogin = e is AppError.ReLoginRequired,
                        toastMessage = e.toUserMessage(),
                    )
                }
            }
        }
    }

    private fun refreshTab(tab: Int, silent: Boolean) {
        if (!_state.value.casConnected) return
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            if (!silent) _state.update { it.copy(loading = true, error = null) }
            try {
                coroutineScope {
                    val profileTask = if (_state.value.profile == null) {
                        async { runCatching { repo.fetchProfile() }.getOrNull() }
                    } else null

                    when (tab) {
                        0 -> {
                            val ordersTask = async { repo.fetchRepairOrders() }
                            val attrTask = if (_state.value.attrTree.isEmpty()) {
                                async { runCatching { repo.fetchAttrTree() }.getOrNull() }
                            } else null
                            val orders = ordersTask.await()
                            val attrs = attrTask?.await()
                            val prof = profileTask?.await()
                            _state.update { cur ->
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
                            _state.update { cur ->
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
                            _state.update { cur ->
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
                            _state.update { cur ->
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
                _state.update { cur ->
                    cur.copy(
                        loading = false,
                        requiresLogin = e is AppError.ReLoginRequired,
                        error = e.toUserMessage(),
                    )
                }
            }
        }
    }

    private fun runMutation(fallbackSuccess: String, block: suspend () -> String) {
        viewModelScope.launch {
            _state.update { it.copy(submitting = true) }
            try {
                val msg = block().ifBlank { fallbackSuccess }
                _state.update { it.copy(submitting = false, toastMessage = msg) }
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

    private fun hasDataForTab(tab: Int): Boolean {
        val s = _state.value
        return when (tab) {
            0 -> s.repairOrders.isNotEmpty()
            1 -> s.guestbook.isNotEmpty()
            2 -> s.lostFoundItems.isNotEmpty()
            else -> s.secondHand.isNotEmpty()
        }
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
