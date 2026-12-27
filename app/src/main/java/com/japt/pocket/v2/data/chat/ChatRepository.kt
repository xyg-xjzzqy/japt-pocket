package com.japt.pocket.v2.data.chat

import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.domain.chat.ChatAccessState
import com.japt.pocket.v2.domain.chat.ChatAccessStatus
import com.japt.pocket.v2.domain.chat.ChatAuthExpiredException
import com.japt.pocket.v2.domain.chat.ChatException
import com.japt.pocket.v2.domain.chat.ChatGateway
import com.japt.pocket.v2.domain.chat.ChatMessage
import com.japt.pocket.v2.domain.chat.ChatMessagesPage
import com.japt.pocket.v2.domain.chat.ChatSession
import com.japt.pocket.v2.domain.chat.ChatStaleSessionException
import com.japt.pocket.v2.domain.chat.ChatUploadedMedia
import com.japt.pocket.v2.domain.chat.ChatUser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ChatRepository private constructor(
    private val client: ChatClient,
    private val tokenStore: TokenStore,
    private val uiPrefsStore: UiPrefsStore,
    private val authSessionController: AuthSessionController?,
    private val ticketSupplier: (suspend () -> String)?,
) : ChatGateway {
    @Inject
    constructor(
        client: ChatClient,
        tokenStore: TokenStore,
        uiPrefsStore: UiPrefsStore,
        authSessionController: AuthSessionController,
    ) : this(
        client,
        tokenStore,
        uiPrefsStore,
        authSessionController,
        null,
    )

    internal constructor(
        client: ChatClient,
        tokenStore: TokenStore,
        uiPrefsStore: UiPrefsStore,
        ticketSupplier: suspend () -> String,
    ) : this(client, tokenStore, uiPrefsStore, authSessionController = null, ticketSupplier = ticketSupplier)

    // enable/disable 的本地状态切换必须串行；generation 让已经被 disable 或更新 enable 取代的旧请求失效。
    private val sessionMutex = Mutex()
    private var sessionGeneration = 0L
    // 单次提交内所有 token 字段的读写保持一致，避免读到一次提交的中间态。
    private val localStateLock = Any()

    override fun currentSession(): ChatSession? {
        return synchronized(localStateLock) {
            val token = tokenStore.chatToken?.takeIf { it.isNotBlank() } ?: return@synchronized null
            ChatSession(
                token = token,
                userId = tokenStore.chatUserId.orEmpty(),
                nickname = tokenStore.chatNickname?.takeIf { it.isNotBlank() } ?: "同学",
            )
        }
    }

    override suspend fun applyAccess(studentId: String): ChatAccessState {
        val normalized = studentId.trim()
        val ticket = issueIdentityTicket()
        val deviceId = ensureDeviceId()
        return try {
            client.applyAccess(studentId = normalized, deviceId = deviceId, casTicket = ticket).toDomain()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ChatHttpException) {
            throw ChatException(e.message ?: "提交聊天申请失败，请稍后重试")
        } catch (_: IOException) {
            throw ChatException("连接聊天服务器失败，请检查网络后重试")
        }
    }

    override suspend fun accessStatus(studentId: String): ChatAccessState {
        val normalized = studentId.trim()
        val ticket = issueIdentityTicket()
        val deviceId = ensureDeviceId()
        val response = try {
            client.accessStatus(studentId = normalized, deviceId = deviceId, casTicket = ticket)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ChatHttpException) {
            throw ChatException(e.message ?: "查询聊天开通状态失败，请稍后重试")
        } catch (_: IOException) {
            throw ChatException("连接聊天服务器失败，请检查网络后重试")
        }
        val state = response.toDomain()
        // 黑名单、撤销审批或设备绑定变化后，不能继续在工具页展示旧入口或沿用旧 token。
        val sessionMatches = synchronized(localStateLock) {
            !tokenStore.chatToken.isNullOrBlank() && tokenStore.chatStudentId == normalized
        }
        if (!state.canChat || !sessionMatches) clearLocalSessionForStudent()
        if (state.canChat && sessionMatches) uiPrefsStore.setChatEnabled(true)
        return state
    }

    /**
     * 只有服务端确认已审批且设备匹配时才签发会话。成功后保存加密 token 与学号绑定；
     * 客户端不保存聊天密码，也不自行判断审批或黑名单。
     */
    override suspend fun enterAccess(studentId: String): ChatUser {
        val normalized = studentId.trim()
        val ticket = issueIdentityTicket()
        val (requestGeneration, deviceId) = sessionMutex.withLock {
            val generation = ++sessionGeneration
            val deviceId = ensureDeviceIdLocked()
            generation to deviceId
        }
        val response = try {
            client.enterAccess(studentId = normalized, deviceId = deviceId, casTicket = ticket)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ChatHttpException) {
            throw ChatException(e.message ?: "进入聊天失败，请稍后重试")
        } catch (_: IOException) {
            throw ChatException("连接聊天服务器失败，请检查网络后重试")
        }
        val token = response.token?.takeIf { it.isNotBlank() }
            ?: throw ChatException("聊天服务器未返回有效会话，请稍后重试")
        val user = response.user ?: throw ChatException("聊天服务器未返回用户信息，请稍后重试")
        val committed = sessionMutex.withLock {
            if (sessionGeneration != requestGeneration) return@withLock false
            currentCoroutineContext().ensureActive()
            synchronized(localStateLock) {
                tokenStore.chatToken = token
                tokenStore.chatUserId = user.id
                tokenStore.chatNickname = user.nickname
                tokenStore.chatStudentId = normalized
            }
            uiPrefsStore.setChatEnabled(true)
            true
        }
        if (!committed) throw ChatStaleSessionException()
        return user
    }

    override suspend fun deleteAccount(studentId: String) {
        val normalized = studentId.trim()
        val ticket = issueIdentityTicket()
        try {
            client.deleteAccount(studentId = normalized, casTicket = ticket)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ChatHttpException) {
            throw ChatException(e.message ?: "删除聊天账号失败，请稍后重试")
        } catch (_: IOException) {
            throw ChatException("连接聊天服务器失败，请检查网络后重试")
        }
        sessionMutex.withLock {
            sessionGeneration++
            synchronized(localStateLock) { tokenStore.clearChatSession() }
            uiPrefsStore.setChatEnabled(false)
        }
    }

    private suspend fun issueIdentityTicket(): String = try {
        val ticket = ticketSupplier?.invoke()
            ?: requireNotNull(authSessionController) {
                "请先登录统一身份认证后再试"
            }.requireServiceTicket(SchoolConfig.CAS_DEFAULT_SERVICE)
        ticket.also { require(it.isNotBlank()) { "统一身份认证未返回有效票据" } }
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: ChatException) {
        throw e
    } catch (e: Exception) {
        throw ChatException(
            e.message?.takeIf { it.isNotBlank() } ?: "请先登录统一身份认证后再试",
        )
    }

    private suspend fun ensureDeviceId(): String = sessionMutex.withLock { ensureDeviceIdLocked() }

    private fun ensureDeviceIdLocked(): String =
        tokenStore.chatDeviceId?.takeIf { it.isNotBlank() }
            ?: UUID.randomUUID().toString().also { tokenStore.chatDeviceId = it }

    private suspend fun clearLocalSessionForStudent() {
        sessionMutex.withLock {
            sessionGeneration++
            synchronized(localStateLock) { tokenStore.clearChatSession() }
            uiPrefsStore.setChatEnabled(false)
        }
    }

    /** 关闭时先在本地彻底注销，再尽力通知服务端撤销 token；网络失败也不会阻止入口隐藏。 */
    override suspend fun disable() {
        val token = sessionMutex.withLock {
            sessionGeneration++
            val token = tokenStore.chatToken
            synchronized(localStateLock) {
                tokenStore.clearChatSession()
            }
            uiPrefsStore.setChatEnabled(false)
            token
        }
        // 服务端 logout 是尽力而为的网络请求，必须在释放 sessionMutex 后执行，不能阻塞新的 enter。
        if (!token.isNullOrBlank()) {
            try {
                withTimeoutOrNull(2_500L) { client.logout(token) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // token 已在本机删除，短时离线由服务端 30 天自然过期兜底。
            }
        }
    }

    override suspend fun listMessages(
        afterId: Long?,
        limit: Int,
        expectedToken: String?,
    ): ChatMessagesPage {
        val response = withAuthorized(expectedToken) { token ->
            client.listMessages(token = token, afterId = afterId, limit = limit)
        }
        return ChatMessagesPage(
            messages = response.messages,
            online = response.online.coerceAtLeast(0),
            serverTime = response.serverTime,
            me = response.me,
            resetEpoch = response.resetEpoch,
            pinnedMessage = response.pinnedMessage,
        )
    }

    override suspend fun sendMessage(
        text: String,
        clientId: String,
        expectedToken: String?,
        replyToId: Long?,
        msgType: String,
        mediaId: String?,
    ): ChatMessage {
        val response = withAuthorized(expectedToken) { token ->
            client.sendMessage(
                token = token,
                text = text,
                clientId = clientId,
                replyToId = replyToId,
                msgType = msgType,
                mediaId = mediaId,
            )
        }
        return response.message ?: throw ChatException("消息发送失败，请重试")
    }

    override suspend fun uploadMedia(
        bytes: ByteArray,
        mime: String,
        width: Int,
        height: Int,
        kind: String,
        expectedToken: String?,
    ): ChatUploadedMedia {
        val response = withAuthorized(expectedToken) { token ->
            client.uploadMedia(
                token = token,
                bytes = bytes,
                mime = mime,
                width = width,
                height = height,
                kind = kind,
            )
        }
        val dto = response.media?.takeIf { it.id.isNotBlank() }
            ?: throw ChatException("图片上传失败，请重试")
        return ChatUploadedMedia(
            id = dto.id,
            mime = dto.mime.ifBlank { mime },
            width = dto.width,
            height = dto.height,
            kind = dto.kind.ifBlank { kind },
        )
    }

    override suspend fun fetchMediaBytes(
        mediaId: String,
        expectedToken: String?,
    ): Pair<ByteArray, String> {
        return withAuthorized(expectedToken) { token ->
            client.downloadMedia(token = token, mediaId = mediaId)
        }
    }

    override suspend fun updateNickname(nickname: String, expectedToken: String?): ChatUser {
        val session = currentSession() ?: throw ChatAuthExpiredException()
        if (expectedToken != null && session.token != expectedToken) throw ChatStaleSessionException()
        val response = authorize(session.token, expectedToken) { token ->
            client.updateNickname(token = token, nickname = nickname)
        }
        val user = response.user ?: throw ChatException("昵称修改失败，请重试")
        synchronized(localStateLock) {
            if (tokenStore.chatToken == session.token) {
                tokenStore.chatNickname = user.nickname
            }
        }
        return user
    }

    override suspend fun updateAvatar(avatar: String, expectedToken: String?): ChatUser {
        val session = currentSession() ?: throw ChatAuthExpiredException()
        if (expectedToken != null && session.token != expectedToken) throw ChatStaleSessionException()
        val response = authorize(session.token, expectedToken) { token ->
            client.updateAvatar(token = token, avatar = avatar)
        }
        return response.user ?: throw ChatException("头像修改失败，请重试")
    }

    override suspend fun recallMessage(messageId: Long, expectedToken: String?): ChatMessage {
        val response = withAuthorized(expectedToken) { token ->
            client.recallMessage(token = token, messageId = messageId)
        }
        return response.message ?: throw ChatException("消息撤回失败，请重试")
    }

    override suspend fun editMessage(
        messageId: Long,
        text: String,
        expectedToken: String?,
    ): ChatMessage {
        val response = withAuthorized(expectedToken) { token ->
            client.editMessage(token = token, messageId = messageId, text = text)
        }
        return response.message ?: throw ChatException("消息编辑失败，请重试")
    }

    override suspend fun toggleReaction(
        messageId: Long,
        emoji: String,
        expectedToken: String?,
    ): ChatMessage {
        val response = withAuthorized(expectedToken) { token ->
            client.toggleReaction(token = token, messageId = messageId, emoji = emoji)
        }
        return response.message ?: throw ChatException("表情回应失败，请重试")
    }

    override suspend fun listUsers(userIds: Set<String>, expectedToken: String?): List<ChatUser> {
        if (userIds.isEmpty()) return emptyList()
        val response = withAuthorized(expectedToken) { token ->
            client.listUsers(token = token, userIds = userIds)
        }
        return response.users
    }

    private suspend fun <T> withAuthorized(expectedToken: String?, call: suspend (String) -> T): T {
        val session = currentSession()
        if (session == null) {
            if (expectedToken == null) uiPrefsStore.setChatEnabled(false)
            throw ChatAuthExpiredException()
        }
        if (expectedToken != null && session.token != expectedToken) throw ChatStaleSessionException()
        return authorize(session.token, expectedToken, call)
    }

    private suspend fun <T> authorize(
        token: String,
        expectedToken: String?,
        call: suspend (String) -> T,
    ): T {
        val result = try {
            call(token)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ChatHttpException) {
            if (e.statusCode == 401) {
                invalidateIfCurrent(token)
                if (expectedToken != null && tokenStore.chatToken != expectedToken) {
                    throw ChatStaleSessionException()
                }
                throw ChatAuthExpiredException(e.message ?: "聊天登录状态已失效，请在设置中重新开启")
            }
            if (expectedToken != null && tokenStore.chatToken != expectedToken) throw ChatStaleSessionException()
            throw ChatException(e.message ?: "聊天请求失败，请稍后重试")
        } catch (_: IOException) {
            if (expectedToken != null && tokenStore.chatToken != expectedToken) throw ChatStaleSessionException()
            throw ChatException("连接聊天服务器失败，请检查网络后重试")
        }
        // 网络结果可能晚于“关闭后重新开启”。即便旧 token 请求成功，也不能把结果交给新会话。
        if (expectedToken != null && tokenStore.chatToken != expectedToken) throw ChatStaleSessionException()
        return result
    }

    private suspend fun invalidateIfCurrent(failedToken: String) {
        // 旧请求的 401 不能清掉用户刚刚重新开启得到的新 token，且整个失效过程必须与 enter/disable 串行。
        sessionMutex.withLock {
            val invalidated = synchronized(localStateLock) {
                if (tokenStore.chatToken == failedToken) {
                    sessionGeneration++
                    tokenStore.clearChatSession()
                    true
                } else {
                    false
                }
            }
            if (invalidated) uiPrefsStore.setChatEnabled(false)
        }
    }
}

private fun ChatAccessResponse.toDomain(): ChatAccessState {
    val parsedStatus = when (status.lowercase()) {
        "pending" -> ChatAccessStatus.PENDING
        "approved" -> ChatAccessStatus.APPROVED
        "rejected" -> ChatAccessStatus.REJECTED
        "blacklisted" -> ChatAccessStatus.BLACKLISTED
        else -> ChatAccessStatus.NONE
    }
    val application = application
    return ChatAccessState(
        status = parsedStatus,
        // 即使响应字段异常，也只有服务端明确返回 approved + canChat 才允许展示已开通。
        canChat = parsedStatus == ChatAccessStatus.APPROVED && canChat,
        message = message.orEmpty(),
        rejectReason = application?.rejectReason?.takeIf { it.isNotBlank() },
        reviewedBy = application?.reviewedBy?.takeIf { it.isNotBlank() },
        appliedAt = application?.createdAt ?: 0L,
        reviewedAt = application?.reviewedAt ?: 0L,
    )
}
