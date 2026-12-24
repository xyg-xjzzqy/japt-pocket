package com.japt.pocket.v2.data.chat

import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.domain.chat.ChatAuthExpiredException
import com.japt.pocket.v2.domain.chat.ChatException
import com.japt.pocket.v2.domain.chat.ChatGateway
import com.japt.pocket.v2.domain.chat.ChatMessage
import com.japt.pocket.v2.domain.chat.ChatMessagesPage
import com.japt.pocket.v2.domain.chat.ChatSession
import com.japt.pocket.v2.domain.chat.ChatStaleSessionException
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
class ChatRepository @Inject constructor(
    private val client: ChatClient,
    private val tokenStore: TokenStore,
    private val uiPrefsStore: UiPrefsStore,
) : ChatGateway {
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
                nickname = tokenStore.chatNickname?.takeIf { it.isNotBlank() } ?: "吉职同学",
            )
        }
    }

    /**
     * 使用共享聊天密码开启聊天。只有服务端验证成功后才保存加密 token 并打开显示开关；
     * 密码本身绝不落盘，也不复用任何校园账号凭据。
     */
    override suspend fun enable(password: String, nickname: String?): ChatUser {
        val (requestGeneration, deviceId) = sessionMutex.withLock {
            val generation = ++sessionGeneration
            val deviceId = tokenStore.chatDeviceId?.takeIf { it.isNotBlank() }
                ?: UUID.randomUUID().toString().also { tokenStore.chatDeviceId = it }
            generation to deviceId
        }
        val response = try {
            client.login(deviceId = deviceId, password = password, nickname = nickname?.trim()?.takeIf { it.isNotEmpty() })
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ChatHttpException) {
            throw ChatException(e.message ?: "聊天开启失败，请稍后重试")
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
            }
            uiPrefsStore.setChatEnabled(true)
            true
        }
        if (!committed) throw ChatStaleSessionException()
        return user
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
        // 服务端 logout 是尽力而为的网络请求，必须在释放 sessionMutex 后执行，不能阻塞新的 enable。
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
        )
    }

    override suspend fun sendMessage(
        text: String,
        clientId: String,
        expectedToken: String?,
    ): ChatMessage {
        val response = withAuthorized(expectedToken) { token ->
            client.sendMessage(token = token, text = text, clientId = clientId)
        }
        return response.message ?: throw ChatException("消息发送失败，请重试")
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
        // 旧请求的 401 不能清掉用户刚刚重新开启得到的新 token。
        val invalidated = synchronized(localStateLock) {
            if (tokenStore.chatToken == failedToken) {
                tokenStore.clearChatSession()
                true
            } else {
                false
            }
        }
        if (invalidated) uiPrefsStore.setChatEnabled(false)
    }
}
