package com.japt.pocket.v2.data.chat

import androidx.datastore.preferences.core.Preferences
import com.japt.pocket.v2.data.auth.InMemorySharedPreferences
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.domain.chat.ChatAuthExpiredException
import com.japt.pocket.v2.domain.chat.ChatException
import com.japt.pocket.v2.domain.chat.ChatSession
import com.japt.pocket.v2.domain.chat.ChatStaleSessionException
import com.japt.pocket.v2.domain.chat.ChatUser
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class ChatRepositoryTest {
    private val client = mockk<ChatClient>()
    private val tokenStore = mockk<TokenStore>(relaxed = true)
    private val uiPrefsStore = mockk<UiPrefsStore>(relaxed = true)
    private val repository = ChatRepository(client, tokenStore, uiPrefsStore)

    @Test
    fun enableStoresTokenOnlyAfterServerAcceptsPassword() = runTest {
        every { tokenStore.chatDeviceId } returns "device-1"
        coEvery { client.login("device-1", "chat-secret", "小明") } returns ChatLoginResponse(
            ok = true,
            token = "token-new",
            expiresAt = 1_900_000_000_000L,
            user = ChatUser("u_42", "小明"),
        )

        val user = repository.enable("chat-secret", " 小明 ")

        assertEquals(ChatUser("u_42", "小明"), user)
        verify { tokenStore.chatToken = "token-new" }
        verify { tokenStore.chatUserId = "u_42" }
        verify { tokenStore.chatNickname = "小明" }
        coVerify { uiPrefsStore.setChatEnabled(true) }
    }

    @Test
    fun rejectedPasswordLeavesChatDisabledAndDoesNotPersistAnything() = runTest {
        every { tokenStore.chatDeviceId } returns "device-1"
        coEvery { client.login("device-1", "wrong", null) } throws ChatHttpException(401, "密码不正确")

        val error = expectFailure<ChatException> { repository.enable("wrong", null) }

        assertEquals("密码不正确", error.message)
        verify(exactly = 0) { tokenStore.chatToken = any() }
        verify(exactly = 0) { tokenStore.chatUserId = any() }
        coVerify(exactly = 0) { uiPrefsStore.setChatEnabled(true) }
    }

    @Test
    fun networkFailureDuringEnableDoesNotPersistAnything() = runTest {
        every { tokenStore.chatDeviceId } returns "device-1"
        coEvery { client.login("device-1", "chat-secret", null) } throws IOException("offline")

        val error = expectFailure<ChatException> { repository.enable("chat-secret", null) }

        assertEquals("连接聊天服务器失败，请检查网络后重试", error.message)
        verify(exactly = 0) { tokenStore.chatToken = any() }
        coVerify(exactly = 0) { uiPrefsStore.setChatEnabled(true) }
    }

    @Test
    fun disableClearsLocalSessionImmediatelyEvenWhenLogoutFails() = runTest {
        every { tokenStore.chatToken } returns "token-old"
        coEvery { client.logout("token-old") } throws IOException("offline")

        repository.disable()

        verify { tokenStore.clearChatSession() }
        coVerify { uiPrefsStore.setChatEnabled(false) }
        coVerify { client.logout("token-old") }
    }

    @Test
    fun unauthorizedListInvalidatesCurrentTokenAndDisablesChat() = runTest {
        every { tokenStore.chatToken } returns "token-old"
        every { tokenStore.chatUserId } returns "u_1"
        every { tokenStore.chatNickname } returns "小明"
        coEvery { client.listMessages("token-old", null, 100) } throws ChatHttpException(401, "登录已过期")

        expectFailure<ChatAuthExpiredException> { repository.listMessages(null) }

        verify { tokenStore.clearChatSession() }
        coVerify { uiPrefsStore.setChatEnabled(false) }
    }

    @Test
    fun staleUnauthorizedResponseDoesNotClearNewerToken() = runTest {
        every { tokenStore.chatToken } returns "token-old"
        every { tokenStore.chatUserId } returns "u_1"
        every { tokenStore.chatNickname } returns "小明"
        coEvery { client.listMessages("token-old", null, 100) } answers {
            every { tokenStore.chatToken } returns "token-new"
            throw ChatHttpException(401, "旧会话过期")
        }

        expectFailure<ChatAuthExpiredException> { repository.listMessages(null) }

        verify(exactly = 0) { tokenStore.clearChatSession() }
        coVerify(exactly = 0) { uiPrefsStore.setChatEnabled(false) }
    }

    @Test
    fun disableWhileEnableLoginIsSuspendedDiscardsLateEnableResponse() = runTest {
        val store = TokenStore(InMemorySharedPreferences()).apply {
            chatToken = "token-old"
            chatUserId = "u_old"
            chatNickname = "旧同学"
        }
        val client = mockk<ChatClient>()
        val prefs = mockk<UiPrefsStore>(relaxed = true)
        val prefsResult = mockk<Preferences>(relaxed = true)
        var enabled = true
        coEvery { prefs.setChatEnabled(any()) } answers {
            enabled = firstArg()
            prefsResult
        }
        coEvery { client.logout("token-old") } returns ChatOkResponse(ok = true)
        val loginStarted = CompletableDeferred<Unit>()
        val loginGate = CompletableDeferred<ChatLoginResponse>()
        coEvery { client.login(any(), "chat-secret", "新同学") } coAnswers {
            loginStarted.complete(Unit)
            loginGate.await()
        }
        val repository = ChatRepository(client, store, prefs)

        // async 的子协程失败会立即取消测试作用域，因此先在子协程内接住结果再断言异常。
        val enabling = async { runCatching { repository.enable("chat-secret", " 新同学 ") } }
        loginStarted.await()
        repository.disable()
        assertNull(store.chatToken)
        assertNull(store.chatUserId)
        assertNull(store.chatNickname)
        assertFalse(enabled)
        coVerify(exactly = 1) { client.logout("token-old") }

        loginGate.complete(
            ChatLoginResponse(
                ok = true,
                token = "token-late",
                expiresAt = 1_900_000_000_000L,
                user = ChatUser("u_late", "新同学"),
            ),
        )
        assertStale(enabling.await())

        assertNull(store.chatToken)
        assertNull(store.chatUserId)
        assertNull(store.chatNickname)
        assertFalse(enabled)
        assertNull(repository.currentSession())
    }

    @Test
    fun olderEnableResponseArrivingAfterNewerCommitCannotOverwriteNewerSession() = runTest {
        val store = TokenStore(InMemorySharedPreferences())
        val client = mockk<ChatClient>()
        val prefs = mockk<UiPrefsStore>(relaxed = true)
        val prefsResult = mockk<Preferences>(relaxed = true)
        var enabled = false
        coEvery { prefs.setChatEnabled(any()) } answers {
            enabled = firstArg()
            prefsResult
        }
        val firstStarted = CompletableDeferred<Unit>()
        val firstGate = CompletableDeferred<ChatLoginResponse>()
        val secondStarted = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<ChatLoginResponse>()
        coEvery { client.login(any(), "pw-old", "旧同学") } coAnswers {
            firstStarted.complete(Unit)
            firstGate.await()
        }
        coEvery { client.login(any(), "pw-new", "新同学") } coAnswers {
            secondStarted.complete(Unit)
            secondGate.await()
        }
        val repository = ChatRepository(client, store, prefs)

        val first = async { runCatching { repository.enable("pw-old", "旧同学") } }
        firstStarted.await()
        val second = async { repository.enable("pw-new", "新同学") }
        secondStarted.await()

        secondGate.complete(
            ChatLoginResponse(true, "token-new", 2L, ChatUser("u_new", "新同学")),
        )
        assertEquals("u_new", second.await().id)
        firstGate.complete(
            ChatLoginResponse(true, "token-old", 1L, ChatUser("u_old", "旧同学")),
        )
        assertStale(first.await())

        assertEquals("token-new", store.chatToken)
        assertEquals("u_new", store.chatUserId)
        assertEquals("新同学", store.chatNickname)
        assertEquals(ChatSession("token-new", "u_new", "新同学"), repository.currentSession())
        assertTrue(enabled)
        coVerify(exactly = 1) { prefs.setChatEnabled(true) }
    }

    @Test
    fun earlierEnableResponseIsDiscardedWhileNewerEnableIsStillInFlight() = runTest {
        val store = TokenStore(InMemorySharedPreferences())
        val client = mockk<ChatClient>()
        val prefs = mockk<UiPrefsStore>(relaxed = true)
        val prefsResult = mockk<Preferences>(relaxed = true)
        var enabled = false
        coEvery { prefs.setChatEnabled(any()) } answers {
            enabled = firstArg()
            prefsResult
        }
        val firstStarted = CompletableDeferred<Unit>()
        val firstGate = CompletableDeferred<ChatLoginResponse>()
        val secondStarted = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<ChatLoginResponse>()
        coEvery { client.login(any(), "pw-old", "旧同学") } coAnswers {
            firstStarted.complete(Unit)
            firstGate.await()
        }
        coEvery { client.login(any(), "pw-new", "新同学") } coAnswers {
            secondStarted.complete(Unit)
            secondGate.await()
        }
        val repository = ChatRepository(client, store, prefs)

        val first = async { runCatching { repository.enable("pw-old", "旧同学") } }
        firstStarted.await()
        val second = async { repository.enable("pw-new", "新同学") }
        secondStarted.await()

        firstGate.complete(
            ChatLoginResponse(true, "token-old", 1L, ChatUser("u_old", "旧同学")),
        )
        assertStale(first.await())
        assertNull(store.chatToken)
        assertNull(store.chatUserId)
        assertNull(store.chatNickname)
        assertFalse(enabled)

        secondGate.complete(
            ChatLoginResponse(true, "token-new", 2L, ChatUser("u_new", "新同学")),
        )
        assertEquals("u_new", second.await().id)
        assertEquals("token-new", store.chatToken)
        assertEquals("u_new", store.chatUserId)
        assertEquals("新同学", store.chatNickname)
        assertTrue(enabled)
        coVerify(exactly = 1) { prefs.setChatEnabled(true) }
    }

    @Test
    fun disableLogoutRunsOutsideSessionLockAndDoesNotBlockNewEnable() = runTest {
        val store = TokenStore(InMemorySharedPreferences()).apply {
            chatToken = "token-old"
            chatUserId = "u_old"
            chatNickname = "旧同学"
        }
        val client = mockk<ChatClient>()
        val prefs = mockk<UiPrefsStore>(relaxed = true)
        val prefsResult = mockk<Preferences>(relaxed = true)
        var enabled = true
        coEvery { prefs.setChatEnabled(any()) } answers {
            enabled = firstArg()
            prefsResult
        }
        val logoutStarted = CompletableDeferred<Unit>()
        val logoutGate = CompletableDeferred<Unit>()
        coEvery { client.logout("token-old") } coAnswers {
            logoutStarted.complete(Unit)
            logoutGate.await()
            ChatOkResponse(ok = true)
        }
        coEvery { client.login(any(), "pw-new", "新同学") } returns
            ChatLoginResponse(true, "token-new", 3L, ChatUser("u_new", "新同学"))
        val repository = ChatRepository(client, store, prefs)

        val disabling = async { repository.disable() }
        logoutStarted.await()

        val user = repository.enable("pw-new", "新同学")

        assertEquals("u_new", user.id)
        assertEquals("token-new", store.chatToken)
        assertEquals("u_new", store.chatUserId)
        assertEquals("新同学", store.chatNickname)
        assertTrue(enabled)

        logoutGate.complete(Unit)
        disabling.await()
        assertEquals(ChatSession("token-new", "u_new", "新同学"), repository.currentSession())
        assertTrue(enabled)
    }

    private suspend inline fun <reified T : Throwable> expectFailure(
        crossinline block: suspend () -> Unit,
    ): T {
        try {
            block()
        } catch (error: Throwable) {
            if (error is T) return error
            throw error
        }
        fail("Expected ${T::class.java.simpleName} but the call succeeded")
        error("unreachable")
    }

    private fun assertStale(result: Result<ChatUser>) {
        val error = result.exceptionOrNull()
        assertTrue(
            "Expected ChatStaleSessionException but got $error",
            error is ChatStaleSessionException,
        )
    }
}
