package com.japt.pocket.v2.feature.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.domain.chat.ChatAuthExpiredException
import com.japt.pocket.v2.domain.chat.ChatException
import com.japt.pocket.v2.domain.chat.ChatGateway
import com.japt.pocket.v2.domain.chat.ChatMessage
import com.japt.pocket.v2.domain.chat.ChatPinnedMessage
import com.japt.pocket.v2.domain.chat.ChatReaction
import com.japt.pocket.v2.domain.chat.ChatReplyPreview
import com.japt.pocket.v2.domain.chat.ChatSession
import com.japt.pocket.v2.domain.chat.ChatStaleSessionException
import com.japt.pocket.v2.domain.chat.ChatUser
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.util.UUID
import javax.inject.Inject

enum class ChatDelivery { Sending, Sent, Failed }

data class ChatUiMessage(
    val clientId: String,
    val serverId: Long?,
    val senderId: String,
    val senderName: String,
    val text: String,
    val sentAt: Long,
    val outgoing: Boolean,
    val delivery: ChatDelivery,
    val revision: Long = 0L,
    val recalled: Boolean = false,
    val recalledAt: Long? = null,
    val senderAvatarVersion: Int = 0,
    val replyTo: ChatReplyPreview? = null,
    val editedAt: Long? = null,
    val reactions: List<ChatReaction> = emptyList(),
    val msgType: String = "text",
    val mediaId: String? = null,
    val mediaMime: String = "",
    val mediaWidth: Int = 0,
    val mediaHeight: Int = 0,
) {
    val isText: Boolean get() = msgType == "text"
    val isEmojiSticker: Boolean get() = msgType == "emoji_sticker"
    val isMedia: Boolean get() = (msgType == "image" || msgType == "sticker") && !mediaId.isNullOrBlank()
}

data class ChatUiState(
    val userId: String = "",
    val nickname: String = "",
    val online: Int = 0,
    val messages: List<ChatUiMessage> = emptyList(),
    val input: String = "",
    val initialLoading: Boolean = true,
    val refreshing: Boolean = false,
    val uploadingMedia: Boolean = false,
    val loadError: String? = null,
    val sendError: String? = null,
    val authExpired: Boolean = false,
    val profiles: Map<String, ChatUser> = emptyMap(),
    val serverTime: Long = 0L,
    val mutedUntil: Long = 0L,
    val recallingIds: Set<Long> = emptySet(),
    val editingIds: Set<Long> = emptySet(),
    val reactingIds: Set<Long> = emptySet(),
    val actionError: String? = null,
    val pinnedMessage: ChatPinnedMessage? = null,
    val replyingTo: ChatUiMessage? = null,
    val editingMessage: ChatUiMessage? = null,
    val selectedClientIds: Set<String> = emptySet(),
    val searchActive: Boolean = false,
    val searchQuery: String = "",
    val highlightedServerId: Long? = null,
) {
    val avatar: String get() = profiles[userId]?.avatar.orEmpty()
    val muted: Boolean get() = mutedUntil > serverTime && serverTime > 0L
    val selectionMode: Boolean get() = selectedClientIds.isNotEmpty()
}

@HiltViewModel
class ChatViewModel @Inject constructor(
    private val repository: ChatGateway,
) : ViewModel() {
    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    private var pollingJob: Job? = null
    private var highlightJob: Job? = null
    private val refreshMutex = Mutex()
    /** 当前 UI 状态所属的聊天 token；token 变化时绝不复用旧消息或旧昵称。 */
    private var boundToken: String? = null
    private var resetEpoch: Long? = null

    /**
     * 仅在页面处于前台时轮询。进入时立即刷新一次，随后每 2 秒增量拉取；
     * 离开页面即取消，避免退到后台后持续耗电。
     */
    fun startPolling() {
        val session = repository.currentSession()
        if (session == null) {
            boundToken = null
            _state.value = ChatUiState(
                initialLoading = false,
                authExpired = true,
                loadError = "聊天登录状态已失效，请在设置中重新开启",
            )
            return
        }
        resetIfSessionChanged(session)
        if (pollingJob?.isActive == true) return
        pollingJob = viewModelScope.launch {
            while (isActive && !_state.value.authExpired) {
                // 页面不销毁但会话被重新开启时，在新一轮立即切到新 token，不沿用旧人的消息。
                repository.currentSession()?.let(::resetIfSessionChanged)
                refreshInternal(userInitiated = false)
                if (_state.value.authExpired) break
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    fun stopPolling() {
        pollingJob?.cancel()
        pollingJob = null
    }

    fun refreshNow() {
        viewModelScope.launch {
            adoptActiveSessionOrExpire()
            refreshInternal(userInitiated = true)
        }
    }

    fun retryLoad() {
        viewModelScope.launch {
            adoptActiveSessionOrExpire()
            refreshInternal(userInitiated = true)
        }
    }

    private suspend fun refreshInternal(userInitiated: Boolean) {
        if (!refreshMutex.tryLock()) return
        val session = repository.currentSession()
        if (session == null) {
            expireSession(boundToken, null)
            refreshMutex.unlock()
            return
        }
        resetIfSessionChanged(session)
        if (userInitiated) _state.update { it.copy(refreshing = true) }
        try {
            // 正在发送的乐观消息由发送响应负责落位，避免轮询把同一消息先映射一次。
            if (_state.value.messages.any { it.serverId == null && it.delivery == ChatDelivery.Sending }) {
                return
            }
            val tracked = _state.value.messages.filter { it.serverId != null }
            // 新协议按 revision 增量同步（含撤回/删除产生的墓碑）；兼容旧服务端/旧测试消息时退回 id。
            val afterId = tracked.mapNotNull { it.revision.takeIf { revision -> revision > 0L } }.maxOrNull()
                ?: tracked.mapNotNull { it.serverId }.maxOrNull()
            val page = repository.listMessages(afterId = afterId, limit = 100, expectedToken = session.token)
            if (boundToken != session.token) return
            val current = _state.value
            val knownProfiles = current.profiles + listOfNotNull(page.me).associateBy { it.id }
            // 只拉取头像版本比本地缓存更新的发送者。历史消息保存的是当时版本，不能因此每轮都重拉。
            val needProfiles = page.messages.asSequence()
                .filter { it.senderId != page.me?.id && it.senderAvatarVersion > 0 }
                .filter { it.senderAvatarVersion > (knownProfiles[it.senderId]?.avatarVersion ?: -1) }
                .map { it.senderId }
                .toSet()
            val fetchedProfiles = if (needProfiles.isEmpty()) {
                emptyList()
            } else {
                try {
                    repository.listUsers(needProfiles, session.token)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: ChatStaleSessionException) {
                    throw e
                } catch (e: ChatAuthExpiredException) {
                    throw e
                } catch (_: Exception) {
                    // 头像只是附属信息，服务端此接口临时失败不能阻断消息同步；下轮仍会重试。
                    emptyList()
                }
            }
            if (boundToken != session.token) return
            val epochChanged = resetEpoch?.let { it != page.resetEpoch } == true
            resetEpoch = page.resetEpoch
            _state.update { current ->
                val userId = current.userId.ifBlank { session.userId }
                val me = page.me
                val profiles = current.profiles + fetchedProfiles.associateBy { it.id } + listOfNotNull(me).associateBy { it.id }
                val existing = if (epochChanged) emptyList() else current.messages
                current.copy(
                    userId = userId,
                    nickname = me?.nickname?.takeIf { it.isNotBlank() }
                        ?: if (current.nickname.isBlank()) session.nickname else current.nickname,
                    online = page.online,
                    messages = mergeChatMessages(existing, page.messages, userId),
                    profiles = profiles,
                    serverTime = page.serverTime,
                    mutedUntil = me?.mutedUntil ?: current.mutedUntil,
                    pinnedMessage = page.pinnedMessage,
                    recallingIds = if (epochChanged) emptySet() else current.recallingIds,
                    editingIds = if (epochChanged) emptySet() else current.editingIds,
                    reactingIds = if (epochChanged) emptySet() else current.reactingIds,
                    replyingTo = if (epochChanged) null else current.replyingTo,
                    editingMessage = if (epochChanged) null else current.editingMessage,
                    selectedClientIds = if (epochChanged) emptySet() else current.selectedClientIds,
                    initialLoading = false,
                    loadError = null,
                    authExpired = false,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: ChatStaleSessionException) {
            // 旧请求的未完成/401/成功结果都已不属于当前 UI，不展示错误，也不停止轮询。
            adoptActiveSessionOrExpire(session.token)
        } catch (e: ChatAuthExpiredException) {
            expireSession(session.token, e.message)
        } catch (e: ChatException) {
            if (boundToken != session.token) return
            _state.update {
                it.copy(
                    initialLoading = false,
                    loadError = e.message ?: "聊天消息加载失败，请稍后重试",
                )
            }
        } catch (_: Exception) {
            if (boundToken != session.token) return
            _state.update {
                it.copy(
                    initialLoading = false,
                    loadError = "聊天消息加载失败，请稍后重试",
                )
            }
        } finally {
            if (boundToken == session.token) _state.update { it.copy(refreshing = false) }
            refreshMutex.unlock()
        }
    }

    fun onInputChange(value: String) {
        _state.update { it.copy(input = value.take(MAX_MESSAGE_LENGTH), sendError = null) }
    }

    fun startReply(message: ChatUiMessage) {
        if (message.recalled || message.serverId == null) return
        _state.update {
            it.copy(
                replyingTo = message,
                editingMessage = null,
                selectedClientIds = emptySet(),
            )
        }
    }

    fun cancelReply() {
        _state.update { it.copy(replyingTo = null) }
    }

    fun startEdit(message: ChatUiMessage) {
        if (!message.isText || !message.outgoing || message.recalled || message.serverId == null || message.delivery != ChatDelivery.Sent) {
            return
        }
        _state.update {
            it.copy(
                editingMessage = message,
                replyingTo = null,
                input = message.text.take(MAX_MESSAGE_LENGTH),
                selectedClientIds = emptySet(),
                sendError = null,
            )
        }
    }

    fun cancelEdit() {
        _state.update { it.copy(editingMessage = null, input = "", sendError = null) }
    }

    fun mentionUser(senderName: String) {
        val clean = senderName.trim()
        if (clean.isEmpty()) return
        val tag = "@$clean "
        _state.update { current ->
            val next = if (current.input.endsWith(tag)) {
                current.input
            } else {
                val sep = if (current.input.isEmpty() || current.input.last().isWhitespace()) "" else " "
                (current.input + sep + tag).take(MAX_MESSAGE_LENGTH)
            }
            current.copy(input = next, sendError = null)
        }
    }

    fun enterMultiSelect(clientId: String) {
        val target = _state.value.messages.firstOrNull { it.clientId == clientId } ?: return
        if (target.recalled) return
        _state.update {
            it.copy(
                selectedClientIds = setOf(clientId),
                replyingTo = null,
                editingMessage = null,
            )
        }
    }

    fun toggleSelect(clientId: String) {
        val target = _state.value.messages.firstOrNull { it.clientId == clientId } ?: return
        if (target.recalled) return
        _state.update { current ->
            val next = if (clientId in current.selectedClientIds) {
                current.selectedClientIds - clientId
            } else {
                current.selectedClientIds + clientId
            }
            current.copy(selectedClientIds = next)
        }
    }

    fun clearSelection() {
        _state.update { it.copy(selectedClientIds = emptySet()) }
    }

    fun recallSelectedMessages() {
        val selected = _state.value.selectedClientIds
        val targets = _state.value.messages.filter {
            it.clientId in selected && it.outgoing && !it.recalled && it.serverId != null && it.delivery == ChatDelivery.Sent
        }
        clearSelection()
        targets.forEach { recallMessage(it.clientId) }
    }

    fun toggleSearch() {
        _state.update { current ->
            if (current.searchActive) current.copy(searchActive = false, searchQuery = "")
            else current.copy(searchActive = true, selectedClientIds = emptySet())
        }
    }

    fun onSearchQueryChange(query: String) {
        _state.update { it.copy(searchQuery = query.take(64)) }
    }

    fun closeSearch() {
        _state.update { it.copy(searchActive = false, searchQuery = "") }
    }

    fun highlightMessage(serverId: Long) {
        highlightJob?.cancel()
        _state.update { it.copy(highlightedServerId = serverId) }
        highlightJob = viewModelScope.launch {
            delay(1_600L)
            _state.update { if (it.highlightedServerId == serverId) it.copy(highlightedServerId = null) else it }
        }
    }

    fun sendMessage() {
        val editing = _state.value.editingMessage
        if (editing != null) {
            submitEdit(editing)
            return
        }
        val text = _state.value.input.trim()
        if (text.isEmpty()) return
        if (_state.value.muted) {
            _state.update { it.copy(sendError = "你已被禁言，暂时无法发送消息") }
            return
        }
        val session = repository.currentSession()
        if (session == null) {
            boundToken = null
            _state.value = ChatUiState(
                initialLoading = false,
                authExpired = true,
                loadError = "聊天登录状态已失效，请在设置中重新开启",
            )
            return
        }
        resetIfSessionChanged(session)
        val replyPreview = buildReplyPreview(_state.value.replyingTo)
        val clientId = "c_" + UUID.randomUUID().toString().replace("-", "")
        val pending = ChatUiMessage(
            clientId = clientId,
            serverId = null,
            senderId = session.userId,
            senderName = session.nickname,
            text = text,
            sentAt = System.currentTimeMillis(),
            outgoing = true,
            delivery = ChatDelivery.Sending,
            senderAvatarVersion = _state.value.profiles[session.userId]?.avatarVersion ?: 0,
            replyTo = replyPreview,
        )
        _state.update {
            it.copy(
                input = "",
                replyingTo = null,
                sendError = null,
                messages = it.messages + pending,
            )
        }
        deliver(pending, session.token)
    }

    fun sendEmojiSticker(emoji: String) {
        val clean = emoji.trim()
        if (clean.isEmpty()) return
        if (_state.value.muted) {
            _state.update { it.copy(sendError = "你已被禁言，暂时无法发送表情") }
            return
        }
        val session = repository.currentSession()
        if (session == null) {
            expireSession(boundToken, null)
            return
        }
        resetIfSessionChanged(session)
        val replyPreview = buildReplyPreview(_state.value.replyingTo)
        val clientId = "c_" + UUID.randomUUID().toString().replace("-", "")
        val pending = ChatUiMessage(
            clientId = clientId,
            serverId = null,
            senderId = session.userId,
            senderName = session.nickname,
            text = clean,
            sentAt = System.currentTimeMillis(),
            outgoing = true,
            delivery = ChatDelivery.Sending,
            senderAvatarVersion = _state.value.profiles[session.userId]?.avatarVersion ?: 0,
            replyTo = replyPreview,
            msgType = "emoji_sticker",
        )
        _state.update {
            it.copy(
                replyingTo = null,
                sendError = null,
                messages = it.messages + pending,
            )
        }
        deliver(pending, session.token)
    }

    fun sendMediaBytes(
        bytes: ByteArray,
        mime: String,
        width: Int,
        height: Int,
        kind: String = "image",
        caption: String = "",
        onUploadedMediaId: ((String) -> Unit)? = null,
    ) {
        if (bytes.isEmpty()) return
        if (_state.value.muted) {
            _state.update { it.copy(sendError = "你已被禁言，暂时无法发送图片") }
            return
        }
        val session = repository.currentSession()
        if (session == null) {
            expireSession(boundToken, null)
            return
        }
        resetIfSessionChanged(session)
        val cleanKind = if (kind == "sticker") "sticker" else "image"
        val replyPreview = buildReplyPreview(_state.value.replyingTo)
        _state.update { it.copy(uploadingMedia = true, sendError = null, replyingTo = null) }
        viewModelScope.launch {
            try {
                val uploaded = repository.uploadMedia(
                    bytes = bytes,
                    mime = mime,
                    width = width,
                    height = height,
                    kind = cleanKind,
                    expectedToken = session.token,
                )
                if (boundToken != session.token) return@launch
                onUploadedMediaId?.invoke(uploaded.id)
                val clientId = "c_" + UUID.randomUUID().toString().replace("-", "")
                val pending = ChatUiMessage(
                    clientId = clientId,
                    serverId = null,
                    senderId = session.userId,
                    senderName = session.nickname,
                    text = caption.trim().take(MAX_MESSAGE_LENGTH),
                    sentAt = System.currentTimeMillis(),
                    outgoing = true,
                    delivery = ChatDelivery.Sending,
                    senderAvatarVersion = _state.value.profiles[session.userId]?.avatarVersion ?: 0,
                    replyTo = replyPreview,
                    msgType = cleanKind,
                    mediaId = uploaded.id,
                    mediaMime = uploaded.mime,
                    mediaWidth = uploaded.width.takeIf { it > 0 } ?: width,
                    mediaHeight = uploaded.height.takeIf { it > 0 } ?: height,
                )
                _state.update { it.copy(messages = it.messages + pending) }
                deliver(pending, session.token)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: ChatStaleSessionException) {
                adoptActiveSessionOrExpire(session.token)
            } catch (e: ChatAuthExpiredException) {
                if (boundToken != session.token) return@launch
                expireSession(session.token, e.message)
            } catch (e: ChatException) {
                if (boundToken != session.token) return@launch
                _state.update { it.copy(sendError = e.message ?: "图片上传失败，请稍后重试") }
            } catch (_: Exception) {
                if (boundToken != session.token) return@launch
                _state.update { it.copy(sendError = "图片上传失败，请稍后重试") }
            } finally {
                if (boundToken == session.token) _state.update { it.copy(uploadingMedia = false) }
            }
        }
    }

    fun sendFavoriteSticker(
        existingMediaId: String?,
        bytesProvider: () -> ByteArray?,
        mime: String,
        width: Int,
        height: Int,
        onMediaIdReady: (String) -> Unit,
    ) {
        if (_state.value.muted) {
            _state.update { it.copy(sendError = "你已被禁言，暂时无法发送表情包") }
            return
        }
        val session = repository.currentSession()
        if (session == null) {
            expireSession(boundToken, null)
            return
        }
        resetIfSessionChanged(session)
        if (existingMediaId.isNullOrBlank()) {
            val bytes = bytesProvider()
            if (bytes == null || bytes.isEmpty()) {
                _state.update { it.copy(sendError = "本地表情包文件缺失，请重新添加") }
                return
            }
            sendMediaBytes(
                bytes = bytes,
                mime = mime,
                width = width,
                height = height,
                kind = "sticker",
                onUploadedMediaId = onMediaIdReady,
            )
            return
        }
        val replyPreview = buildReplyPreview(_state.value.replyingTo)
        val clientId = "c_" + UUID.randomUUID().toString().replace("-", "")
        val pending = ChatUiMessage(
            clientId = clientId,
            serverId = null,
            senderId = session.userId,
            senderName = session.nickname,
            text = "",
            sentAt = System.currentTimeMillis(),
            outgoing = true,
            delivery = ChatDelivery.Sending,
            senderAvatarVersion = _state.value.profiles[session.userId]?.avatarVersion ?: 0,
            replyTo = replyPreview,
            msgType = "sticker",
            mediaId = existingMediaId,
            mediaMime = mime,
            mediaWidth = width,
            mediaHeight = height,
        )
        _state.update { it.copy(replyingTo = null, sendError = null, messages = it.messages + pending) }
        viewModelScope.launch {
            try {
                val sent = repository.sendMessage(
                    text = "",
                    clientId = pending.clientId,
                    expectedToken = session.token,
                    replyToId = pending.replyTo?.id,
                    msgType = "sticker",
                    mediaId = existingMediaId,
                )
                if (boundToken != session.token) return@launch
                commitSentMessage(pending, sent)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: ChatStaleSessionException) {
                adoptActiveSessionOrExpire(session.token)
            } catch (e: ChatAuthExpiredException) {
                if (boundToken != session.token) return@launch
                markMessageFailed(pending.clientId)
                expireSession(session.token, e.message)
            } catch (e: ChatException) {
                // 若远端图片已超过 30 天保留期，自动用本地文件重新上传一次
                val expiredOnServer = e.message?.let { it.contains("不存在") || it.contains("过期") } == true
                val localBytes = if (expiredOnServer) bytesProvider() else null
                if (localBytes != null && localBytes.isNotEmpty() && boundToken == session.token) {
                    _state.update { cur -> cur.copy(messages = cur.messages.filterNot { it.clientId == pending.clientId }) }
                    sendMediaBytes(
                        bytes = localBytes,
                        mime = mime,
                        width = width,
                        height = height,
                        kind = "sticker",
                        onUploadedMediaId = onMediaIdReady,
                    )
                    return@launch
                }
                if (boundToken != session.token) return@launch
                markMessageFailed(pending.clientId)
                _state.update { it.copy(sendError = e.message ?: "表情包发送失败，点击重试") }
            } catch (_: Exception) {
                if (boundToken != session.token) return@launch
                markMessageFailed(pending.clientId)
                _state.update { it.copy(sendError = "表情包发送失败，点击重试") }
            }
        }
    }

    suspend fun loadMedia(mediaId: String): Pair<ByteArray, String>? {
        val session = repository.currentSession() ?: return null
        return try {
            repository.fetchMediaBytes(mediaId = mediaId, expectedToken = session.token)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private fun buildReplyPreview(target: ChatUiMessage?): ChatReplyPreview? =
        target?.serverId?.let { targetId ->
            val rawPreview = when (target.msgType) {
                "image" -> if (target.text.isNotBlank()) "[图片] ${target.text}" else "[图片]"
                "sticker" -> if (target.text.isNotBlank()) "[表情包] ${target.text}" else "[表情包]"
                else -> target.text
            }
            ChatReplyPreview(
                id = targetId,
                senderName = target.senderName,
                text = if (rawPreview.length > 80) rawPreview.take(80) + "…" else rawPreview,
            )
        }

    private fun commitSentMessage(pending: ChatUiMessage, sent: ChatMessage) {
        _state.update { current ->
            val mapped = ChatUiMessage(
                clientId = pending.clientId,
                serverId = sent.id,
                senderId = sent.senderId,
                senderName = sent.senderName,
                text = sent.text,
                sentAt = sent.sentAt,
                outgoing = sent.senderId == current.userId.ifBlank { pending.senderId },
                delivery = ChatDelivery.Sent,
                revision = sent.revision,
                recalled = sent.recalled,
                recalledAt = sent.recalledAt,
                senderAvatarVersion = sent.senderAvatarVersion,
                replyTo = sent.replyTo,
                editedAt = sent.editedAt,
                reactions = sent.reactions,
                msgType = sent.msgType,
                mediaId = sent.mediaId,
                mediaMime = sent.mediaMime,
                mediaWidth = sent.mediaWidth,
                mediaHeight = sent.mediaHeight,
            )
            val withoutOld = current.messages.filterNot {
                it.clientId == pending.clientId || (it.serverId != null && it.serverId == sent.id)
            }
            current.copy(
                messages = sortChatMessages(withoutOld + mapped),
                sendError = null,
            )
        }
    }

    private fun submitEdit(target: ChatUiMessage) {
        val serverId = target.serverId ?: return
        val text = _state.value.input.trim()
        if (text.isEmpty()) return
        if (_state.value.muted) {
            _state.update { it.copy(sendError = "你已被禁言，暂时无法编辑消息") }
            return
        }
        if (text == target.text) {
            cancelEdit()
            return
        }
        if (serverId in _state.value.editingIds) return
        val session = repository.currentSession()
        if (session == null) {
            expireSession(boundToken, null)
            return
        }
        resetIfSessionChanged(session)
        _state.update {
            it.copy(
                input = "",
                editingMessage = null,
                editingIds = it.editingIds + serverId,
                actionError = null,
            )
        }
        viewModelScope.launch {
            try {
                val updated = repository.editMessage(serverId, text, session.token)
                if (boundToken != session.token) return@launch
                _state.update { current ->
                    current.copy(
                        messages = mergeChatMessages(
                            current.messages,
                            listOf(updated),
                            current.userId.ifBlank { session.userId },
                        ),
                        editingIds = current.editingIds - serverId,
                        actionError = null,
                    )
                }
            } catch (ce: CancellationException) {
                if (boundToken == session.token) {
                    _state.update { it.copy(editingIds = it.editingIds - serverId) }
                }
                throw ce
            } catch (_: ChatStaleSessionException) {
                _state.update { it.copy(editingIds = it.editingIds - serverId) }
                adoptActiveSessionOrExpire(session.token)
            } catch (e: ChatAuthExpiredException) {
                _state.update { it.copy(editingIds = it.editingIds - serverId) }
                if (boundToken != session.token) return@launch
                expireSession(session.token, e.message)
            } catch (e: ChatException) {
                if (boundToken != session.token) return@launch
                _state.update {
                    it.copy(
                        editingIds = it.editingIds - serverId,
                        actionError = e.message ?: "消息编辑失败，请稍后重试",
                    )
                }
            } catch (_: Exception) {
                if (boundToken != session.token) return@launch
                _state.update {
                    it.copy(
                        editingIds = it.editingIds - serverId,
                        actionError = "消息编辑失败，请稍后重试",
                    )
                }
            }
        }
    }

    fun toggleReaction(clientId: String, emoji: String) {
        val message = _state.value.messages.firstOrNull { it.clientId == clientId } ?: return
        val serverId = message.serverId ?: return
        if (message.recalled || message.delivery != ChatDelivery.Sent) return
        if (serverId in _state.value.reactingIds) return
        val session = repository.currentSession()
        if (session == null) {
            expireSession(boundToken, null)
            return
        }
        resetIfSessionChanged(session)
        val previousReactions = message.reactions
        val optimistic = applyOptimisticReaction(previousReactions, emoji)
        _state.update { current ->
            current.copy(
                reactingIds = current.reactingIds + serverId,
                actionError = null,
                messages = current.messages.map {
                    if (it.serverId == serverId) it.copy(reactions = optimistic) else it
                },
            )
        }
        viewModelScope.launch {
            try {
                val updated = repository.toggleReaction(serverId, emoji, session.token)
                if (boundToken != session.token) return@launch
                _state.update { current ->
                    current.copy(
                        messages = mergeChatMessages(
                            current.messages,
                            listOf(updated),
                            current.userId.ifBlank { session.userId },
                        ),
                        reactingIds = current.reactingIds - serverId,
                        actionError = null,
                    )
                }
            } catch (ce: CancellationException) {
                if (boundToken == session.token) {
                    _state.update { it.copy(reactingIds = it.reactingIds - serverId) }
                }
                throw ce
            } catch (_: ChatStaleSessionException) {
                _state.update { it.copy(reactingIds = it.reactingIds - serverId) }
                adoptActiveSessionOrExpire(session.token)
            } catch (e: ChatAuthExpiredException) {
                _state.update { it.copy(reactingIds = it.reactingIds - serverId) }
                if (boundToken != session.token) return@launch
                expireSession(session.token, e.message)
            } catch (e: ChatException) {
                if (boundToken != session.token) return@launch
                _state.update { current ->
                    current.copy(
                        reactingIds = current.reactingIds - serverId,
                        actionError = e.message ?: "表情回应失败，请稍后重试",
                        messages = current.messages.map {
                            if (it.serverId == serverId) it.copy(reactions = previousReactions) else it
                        },
                    )
                }
            } catch (_: Exception) {
                if (boundToken != session.token) return@launch
                _state.update { current ->
                    current.copy(
                        reactingIds = current.reactingIds - serverId,
                        actionError = "表情回应失败，请稍后重试",
                        messages = current.messages.map {
                            if (it.serverId == serverId) it.copy(reactions = previousReactions) else it
                        },
                    )
                }
            }
        }
    }

    fun retryMessage(clientId: String) {
        if (_state.value.muted) {
            _state.update { it.copy(sendError = "你已被禁言，暂时无法发送消息") }
            return
        }
        val message = _state.value.messages.firstOrNull {
            it.clientId == clientId && it.serverId == null && it.delivery == ChatDelivery.Failed
        } ?: return
        _state.update { current ->
            current.copy(
                sendError = null,
                messages = current.messages.map {
                    if (it.clientId == clientId) it.copy(delivery = ChatDelivery.Sending) else it
                },
            )
        }
        val session = repository.currentSession()
        if (session == null || boundToken != session.token) {
            adoptActiveSessionOrExpire()
            return
        }
        deliver(message, session.token)
    }

    private fun deliver(pending: ChatUiMessage, expectedToken: String) {
        viewModelScope.launch {
            try {
                // 同一 clientId 重试时服务端可幂等去重，不会产生两条真实消息。
                val replyId = pending.replyTo?.id
                val sent = if (pending.msgType == "text" && pending.mediaId == null) {
                    if (replyId != null) {
                        repository.sendMessage(pending.text, pending.clientId, expectedToken, replyId)
                    } else {
                        repository.sendMessage(pending.text, pending.clientId, expectedToken)
                    }
                } else {
                    repository.sendMessage(
                        text = pending.text,
                        clientId = pending.clientId,
                        expectedToken = expectedToken,
                        replyToId = replyId,
                        msgType = pending.msgType,
                        mediaId = pending.mediaId,
                    )
                }
                if (boundToken != expectedToken) return@launch
                commitSentMessage(pending, sent)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: ChatStaleSessionException) {
                adoptActiveSessionOrExpire(expectedToken)
            } catch (e: ChatAuthExpiredException) {
                if (boundToken != expectedToken) return@launch
                markMessageFailed(pending.clientId)
                expireSession(expectedToken, e.message)
            } catch (e: ChatException) {
                if (boundToken != expectedToken) return@launch
                markMessageFailed(pending.clientId)
                _state.update { it.copy(sendError = e.message ?: "消息发送失败，点击重试") }
            } catch (_: Exception) {
                if (boundToken != expectedToken) return@launch
                markMessageFailed(pending.clientId)
                _state.update { it.copy(sendError = "消息发送失败，点击重试") }
            }
        }
    }

    private fun markMessageFailed(clientId: String) {
        _state.update { current ->
            current.copy(
                messages = current.messages.map {
                    if (it.clientId == clientId && it.serverId == null) {
                        it.copy(delivery = ChatDelivery.Failed)
                    } else {
                        it
                    }
                },
            )
        }
    }

    fun dismissSendError() {
        _state.update { it.copy(sendError = null) }
    }

    fun dismissActionError() {
        _state.update { it.copy(actionError = null) }
    }

    fun recallMessage(clientId: String) {
        val message = _state.value.messages.firstOrNull { it.clientId == clientId } ?: return
        val serverId = message.serverId ?: return
        if (!message.outgoing || message.recalled || message.delivery != ChatDelivery.Sent) return
        if (serverId in _state.value.recallingIds) return
        val session = repository.currentSession()
        if (session == null) {
            expireSession(boundToken, null)
            return
        }
        resetIfSessionChanged(session)
        _state.update {
            it.copy(recallingIds = it.recallingIds + serverId, actionError = null)
        }
        viewModelScope.launch {
            try {
                val recalled = repository.recallMessage(serverId, session.token)
                if (boundToken != session.token) return@launch
                _state.update { current ->
                    current.copy(
                        messages = mergeChatMessages(
                            current.messages,
                            listOf(recalled.copy(recalled = true)),
                            current.userId.ifBlank { session.userId },
                        ),
                        recallingIds = current.recallingIds - serverId,
                        actionError = null,
                    )
                }
            } catch (ce: CancellationException) {
                if (boundToken == session.token) {
                    _state.update { it.copy(recallingIds = it.recallingIds - serverId) }
                }
                throw ce
            } catch (_: ChatStaleSessionException) {
                _state.update { it.copy(recallingIds = it.recallingIds - serverId) }
                adoptActiveSessionOrExpire(session.token)
            } catch (e: ChatAuthExpiredException) {
                _state.update { it.copy(recallingIds = it.recallingIds - serverId) }
                if (boundToken != session.token) return@launch
                expireSession(session.token, e.message)
            } catch (e: ChatException) {
                if (boundToken != session.token) return@launch
                _state.update {
                    it.copy(
                        recallingIds = it.recallingIds - serverId,
                        actionError = e.message ?: "消息撤回失败，请稍后重试",
                    )
                }
            } catch (_: Exception) {
                if (boundToken != session.token) return@launch
                _state.update {
                    it.copy(
                        recallingIds = it.recallingIds - serverId,
                        actionError = "消息撤回失败，请稍后重试",
                    )
                }
            }
        }
    }

    private fun resetIfSessionChanged(session: ChatSession) {
        if (boundToken == session.token) return
        boundToken = session.token
        resetEpoch = null
        // token 属于另一轮会话：丢弃旧消息、待发送气泡、草稿与弹窗，避免跨会话串数据。
        _state.value = ChatUiState(
            userId = session.userId,
            nickname = session.nickname,
            initialLoading = true,
        )
    }

    private fun adoptActiveSessionOrExpire(previousToken: String? = boundToken) {
        val current = repository.currentSession()
        if (current != null && current.token != previousToken) {
            resetIfSessionChanged(current)
            return
        }
        if (current == null && boundToken != null && (previousToken == null || boundToken == previousToken)) {
            expireSession(boundToken, null)
        }
    }

    private fun expireSession(expectedToken: String?, message: String?) {
        // 已经切到新会话时，旧请求的认证失败不能把新会话标成过期。
        val current = repository.currentSession()
        if (current != null && expectedToken != null && current.token != expectedToken) {
            resetIfSessionChanged(current)
            return
        }
        boundToken = null
        _state.value = ChatUiState(
            initialLoading = false,
            authExpired = true,
            loadError = message ?: "聊天登录状态已失效，请在设置中重新开启",
        )
    }

    private companion object {
        const val POLL_INTERVAL_MS = 2_000L
        const val MAX_MESSAGE_LENGTH = 500
    }
}

internal fun chatNicknameError(nickname: String): String? {
    val length = nickname.codePointCount(0, nickname.length)
    return when {
        length == 0 -> "请输入昵称"
        length > 16 -> "昵称最多 16 个字"
        else -> null
    }
}

internal fun chatAvatarError(dataUrl: String): String? {
    if (dataUrl.length > MAX_AVATAR_DATA_URL_CHARS) return "头像图片过大，请换一张更小的图片"
    val prefix = when {
        dataUrl.startsWith("data:image/jpeg;base64,") -> "data:image/jpeg;base64,"
        dataUrl.startsWith("data:image/png;base64,") -> "data:image/png;base64,"
        dataUrl.startsWith("data:image/webp;base64,") -> "data:image/webp;base64,"
        else -> return "头像格式不支持，请重新选择"
    }
    val payload = dataUrl.removePrefix(prefix)
    if (payload.isEmpty() || payload.any { it !in 'A'..'Z' && it !in 'a'..'z' && it !in '0'..'9' && it != '+' && it != '/' && it != '=' }) {
        return "头像图片数据无效，请重新选择"
    }
    return null
}

private const val MAX_AVATAR_DATA_URL_CHARS = 44_000

internal fun sortChatMessages(messages: List<ChatUiMessage>): List<ChatUiMessage> =
    messages.sortedWith(
        compareBy<ChatUiMessage> { it.sentAt }
            .thenBy { it.serverId ?: Long.MAX_VALUE }
            .thenBy { it.clientId },
    )

/**
 * 合并服务端增量消息：服务端 id 是唯一键；如果轮询先于发送响应带回自己刚发的消息，
 * 则按发送者与文本认领对应的本地乐观消息，避免短暂显示双气泡。
 */
internal fun mergeChatMessages(
    existing: List<ChatUiMessage>,
    incoming: List<ChatMessage>,
    userId: String,
): List<ChatUiMessage> {
    val result = existing.toMutableList()
    for (message in incoming) {
        val sameServer = result.indexOfFirst { it.serverId == message.id }
        if (sameServer >= 0) {
            val old = result[sameServer]
            // 撤回/管理员删除后的墓碑不接收乱序到达的旧明文快照，避免“已撤回”又被还原。
            val keepTombstone = old.recalled
            val finalRecalled = old.recalled || message.recalled
            result[sameServer] = old.copy(
                senderId = message.senderId,
                senderName = message.senderName,
                text = if (keepTombstone && !message.recalled) "" else message.text,
                sentAt = message.sentAt,
                outgoing = message.senderId == userId,
                delivery = ChatDelivery.Sent,
                revision = maxOf(old.revision, message.revision),
                recalled = finalRecalled,
                recalledAt = message.recalledAt ?: old.recalledAt,
                senderAvatarVersion = maxOf(old.senderAvatarVersion, message.senderAvatarVersion),
                replyTo = if (finalRecalled) null else message.replyTo ?: old.replyTo,
                editedAt = if (finalRecalled) null else message.editedAt ?: old.editedAt,
                reactions = if (finalRecalled) emptyList() else message.reactions,
                msgType = if (finalRecalled) "text" else message.msgType,
                mediaId = if (finalRecalled) null else message.mediaId ?: old.mediaId,
                mediaMime = if (finalRecalled) "" else message.mediaMime.ifBlank { old.mediaMime },
                mediaWidth = if (finalRecalled) 0 else if (message.mediaWidth > 0) message.mediaWidth else old.mediaWidth,
                mediaHeight = if (finalRecalled) 0 else if (message.mediaHeight > 0) message.mediaHeight else old.mediaHeight,
            )
            continue
        }
        val pendingIndex = if (message.senderId == userId) {
            // 只认领唯一一条仍在发送中的同内容气泡。多条并发同内容无法凭服务端字段区分，
            // 失败气泡更不能靠内容猜测（否则会把已落库的另一条误标成失败）。
            val candidates = result.withIndex().filter {
                it.value.serverId == null && it.value.outgoing &&
                    it.value.msgType == message.msgType &&
                    it.value.mediaId == message.mediaId &&
                    it.value.text == message.text &&
                    it.value.delivery == ChatDelivery.Sending && !message.recalled
            }
            candidates.singleOrNull()?.index ?: -1
        } else {
            -1
        }
        val mapped = ChatUiMessage(
            clientId = if (pendingIndex >= 0) result[pendingIndex].clientId else "srv-${message.id}",
            serverId = message.id,
            senderId = message.senderId,
            senderName = message.senderName,
            text = message.text,
            sentAt = message.sentAt,
            outgoing = message.senderId == userId,
            delivery = ChatDelivery.Sent,
            revision = message.revision,
            recalled = message.recalled,
            recalledAt = message.recalledAt,
            senderAvatarVersion = message.senderAvatarVersion,
            replyTo = message.replyTo,
            editedAt = message.editedAt,
            reactions = message.reactions,
            msgType = message.msgType,
            mediaId = message.mediaId,
            mediaMime = message.mediaMime,
            mediaWidth = message.mediaWidth,
            mediaHeight = message.mediaHeight,
        )
        if (pendingIndex >= 0) result[pendingIndex] = mapped else result.add(mapped)
    }
    return sortChatMessages(result)
}

internal fun applyOptimisticReaction(
    current: List<ChatReaction>,
    emoji: String,
): List<ChatReaction> {
    val existing = current.indexOfFirst { it.emoji == emoji }
    if (existing < 0) {
        return current + ChatReaction(emoji = emoji, count = 1, me = true)
    }
    val item = current[existing]
    val mutable = current.toMutableList()
    if (item.me) {
        if (item.count <= 1) mutable.removeAt(existing)
        else mutable[existing] = item.copy(count = item.count - 1, me = false)
    } else {
        mutable[existing] = item.copy(count = item.count + 1, me = true)
    }
    return mutable
}
