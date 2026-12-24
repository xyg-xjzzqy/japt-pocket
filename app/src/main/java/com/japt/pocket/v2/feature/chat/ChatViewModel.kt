package com.japt.pocket.v2.feature.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.domain.chat.ChatAuthExpiredException
import com.japt.pocket.v2.domain.chat.ChatException
import com.japt.pocket.v2.domain.chat.ChatGateway
import com.japt.pocket.v2.domain.chat.ChatMessage
import com.japt.pocket.v2.domain.chat.ChatSession
import com.japt.pocket.v2.domain.chat.ChatStaleSessionException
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
)

data class ChatUiState(
    val userId: String = "",
    val nickname: String = "",
    val online: Int = 0,
    val messages: List<ChatUiMessage> = emptyList(),
    val input: String = "",
    val initialLoading: Boolean = true,
    val refreshing: Boolean = false,
    val loadError: String? = null,
    val sendError: String? = null,
    val authExpired: Boolean = false,
    val showNicknameDialog: Boolean = false,
    val nicknameDraft: String = "",
    val nicknameSaving: Boolean = false,
    val nicknameError: String? = null,
)

@HiltViewModel
class ChatViewModel @Inject constructor(
    private val repository: ChatGateway,
) : ViewModel() {
    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    private var pollingJob: Job? = null
    private val refreshMutex = Mutex()
    /** 当前 UI 状态所属的聊天 token；token 变化时绝不复用旧消息或旧昵称。 */
    private var boundToken: String? = null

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
            val afterId = _state.value.messages.mapNotNull { it.serverId }.maxOrNull()
            val page = repository.listMessages(afterId = afterId, limit = 100, expectedToken = session.token)
            if (boundToken != session.token) return
            _state.update { current ->
                current.copy(
                    userId = session.userId,
                    nickname = if (current.nickname.isBlank()) session.nickname else current.nickname,
                    online = page.online,
                    messages = mergeChatMessages(current.messages, page.messages, current.userId.ifBlank { session.userId }),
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

    fun sendMessage() {
        val text = _state.value.input.trim()
        if (text.isEmpty()) return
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
        )
        _state.update {
            it.copy(
                input = "",
                sendError = null,
                messages = it.messages + pending,
            )
        }
        deliver(pending, session.token)
    }

    fun retryMessage(clientId: String) {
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
                val sent = repository.sendMessage(pending.text, pending.clientId, expectedToken)
                if (boundToken != expectedToken) return@launch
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
                    )
                    val withoutOld = current.messages.filterNot {
                        it.clientId == pending.clientId || (it.serverId != null && it.serverId == sent.id)
                    }
                    current.copy(
                        messages = sortChatMessages(withoutOld + mapped),
                        sendError = null,
                    )
                }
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

    fun openNicknameDialog() {
        _state.update {
            it.copy(
                showNicknameDialog = true,
                nicknameDraft = it.nickname,
                nicknameError = null,
            )
        }
    }

    fun updateNicknameDraft(value: String) {
        if (value.codePointCount(0, value.length) > MAX_NICKNAME_LENGTH + 4) return
        _state.update { it.copy(nicknameDraft = value, nicknameError = null) }
    }

    fun closeNicknameDialog() {
        if (_state.value.nicknameSaving) return
        _state.update { it.copy(showNicknameDialog = false, nicknameError = null) }
    }

    fun saveNickname() {
        val current = _state.value
        if (current.nicknameSaving) return
        val nickname = current.nicknameDraft.trim()
        val validation = chatNicknameError(nickname)
        if (validation != null) {
            _state.update { it.copy(nicknameError = validation) }
            return
        }
        _state.update { it.copy(nicknameSaving = true, nicknameError = null) }
        val session = repository.currentSession()
        if (session == null) {
            expireSession(null, null)
            return
        }
        resetIfSessionChanged(session)
        viewModelScope.launch {
            try {
                val user = repository.updateNickname(nickname, session.token)
                if (boundToken != session.token) return@launch
                _state.update {
                    it.copy(
                        nickname = user.nickname,
                        nicknameDraft = user.nickname,
                        nicknameSaving = false,
                        showNicknameDialog = false,
                        nicknameError = null,
                    )
                }
            } catch (ce: CancellationException) {
                if (boundToken == session.token) _state.update { it.copy(nicknameSaving = false) }
                throw ce
            } catch (_: ChatStaleSessionException) {
                adoptActiveSessionOrExpire(session.token)
            } catch (e: ChatAuthExpiredException) {
                if (boundToken != session.token) return@launch
                _state.update { it.copy(nicknameSaving = false) }
                expireSession(session.token, e.message)
            } catch (e: ChatException) {
                if (boundToken != session.token) return@launch
                _state.update {
                    it.copy(
                        nicknameSaving = false,
                        nicknameError = e.message ?: "昵称修改失败，请稍后重试",
                    )
                }
            } catch (_: Exception) {
                if (boundToken != session.token) return@launch
                _state.update { it.copy(nicknameSaving = false, nicknameError = "昵称修改失败，请稍后重试") }
            }
        }
    }

    private fun resetIfSessionChanged(session: ChatSession) {
        if (boundToken == session.token) return
        boundToken = session.token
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
        const val MAX_NICKNAME_LENGTH = 16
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
            result[sameServer] = result[sameServer].copy(
                senderId = message.senderId,
                senderName = message.senderName,
                text = message.text,
                sentAt = message.sentAt,
                outgoing = message.senderId == userId,
                delivery = ChatDelivery.Sent,
            )
            continue
        }
        val pendingIndex = if (message.senderId == userId) {
            // 只认领唯一一条仍在发送中的同文本气泡。多条并发同文本无法凭服务端字段区分，
            // 失败气泡更不能靠文本猜测（否则会把已落库的另一条误标成失败）。
            val candidates = result.withIndex().filter {
                it.value.serverId == null && it.value.outgoing && it.value.text == message.text &&
                    it.value.delivery == ChatDelivery.Sending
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
        )
        if (pendingIndex >= 0) result[pendingIndex] = mapped else result.add(mapped)
    }
    return sortChatMessages(result)
}
