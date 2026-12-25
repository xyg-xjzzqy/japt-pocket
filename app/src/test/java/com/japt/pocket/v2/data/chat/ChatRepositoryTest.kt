package com.japt.pocket.v2.data.chat

import androidx.datastore.preferences.core.Preferences
import com.japt.pocket.v2.data.auth.InMemorySharedPreferences
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.domain.chat.ChatAccessState
import com.japt.pocket.v2.domain.chat.ChatAccessStatus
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
    private val repository = ChatRepository(client, tokenStore, uiPrefsStore) { "ST-test-ticket-0001" }

    @Test
    fun enteringStoresServerIssuedTokenAndStudentBinding() = runTest {
        every { tokenStore.chatDeviceId } returns "device-1"
        coEvery { client.enterAccess("20240042", "device-1", any()) } returns ChatLoginResponse(
            ok = true,
            token = "token-new",
            expiresAt = 1_900_000_000_000L,
            user = ChatUser("u_42", "小明"),
        )

        val user = repository.enterAccess(" 20240042 ")

        assertEquals(ChatUser("u_42", "小明"), user)
        verify { tokenStore.chatToken = "token-new" }
        verify { tokenStore.chatUserId = "u_42" }
        verify { tokenStore.chatNickname = "小明" }
        verify { tokenStore.chatStudentId = "20240042" }
        coVerify { uiPrefsStore.setChatEnabled(true) }
        coVerify { client.enterAccess("20240042", "device-1", "ST-test-ticket-0001") }
    }

    @Test
    fun unapprovedStudentLeavesChatDisabledAndPersistsNothing() = runTest {
        every { tokenStore.chatDeviceId } returns "device-1"
        coEvery { client.enterAccess("20240042", "device-1", any()) } throws
            ChatHttpException(403, "聊天功能尚未审批通过")

        val error = expectFailure<ChatException> { repository.enterAccess("20240042") }

        assertEquals("聊天功能尚未审批通过", error.message)
        verify(exactly = 0) { tokenStore.chatToken = any() }
        verify(exactly = 0) { tokenStore.chatUserId = any() }
        verify(exactly = 0) { tokenStore.chatStudentId = any() }
        coVerify(exactly = 0) { uiPrefsStore.setChatEnabled(true) }
    }

    @Test
    fun networkFailureDuringEnterDoesNotPersistAnything() = runTest {
        every { tokenStore.chatDeviceId } returns "device-1"
        coEvery { client.enterAccess("20240042", "device-1", any()) } throws IOException("offline")

        val error = expectFailure<ChatException> { repository.enterAccess("20240042") }

        assertEquals("连接聊天服务器失败，请检查网络后重试", error.message)
        verify(exactly = 0) { tokenStore.chatToken = any() }
        coVerify(exactly = 0) { uiPrefsStore.setChatEnabled(true) }
    }

    @Test
    fun applyAccessSendsStudentAndDeviceAndMapsPendingStatus() = runTest {
        every { tokenStore.chatDeviceId } returns "device-1"
        coEvery { client.applyAccess("20240042", "device-1", any()) } returns ChatAccessResponse(
            ok = true,
            status = "pending",
            canChat = false,
            message = "申请已提交，请等待管理员审核",
        )

        val state = repository.applyAccess(" 20240042 ")

        assertEquals(ChatAccessStatus.PENDING, state.status)
        assertFalse(state.canChat)
        assertEquals("申请已提交，请等待管理员审核", state.message)
        coVerify { client.applyAccess("20240042", "device-1", "ST-test-ticket-0001") }
    }

    @Test
    fun accessStatusNeverTreatsNonApprovedResponseAsEnabled() = runTest {
        every { tokenStore.chatDeviceId } returns "device-1"
        coEvery { client.accessStatus("20240042", "device-1", any()) } returns ChatAccessResponse(
            ok = true,
            status = "pending",
            canChat = true,
            message = "审核中",
        )

        val state = repository.accessStatus("20240042")

        assertEquals(ChatAccessStatus.PENDING, state.status)
        assertFalse(state.canChat)
    }

    @Test
    fun blacklistedStatusClearsExistingSessionAndHidesEntry() = runTest {
        val store = TokenStore(InMemorySharedPreferences()).apply {
            chatDeviceId = "device-1"
            chatToken = "token-old"
            chatUserId = "u_1"
            chatNickname = "小明"
            chatStudentId = "20240042"
        }
        val prefs = mockk<UiPrefsStore>(relaxed = true)
        val client = mockk<ChatClient>()
        coEvery { client.accessStatus("20240042", "device-1", any()) } returns ChatAccessResponse(
            ok = true,
            status = "blacklisted",
            canChat = false,
            message = "拒绝开启聊天功能",
            application = ChatAccessApplicationResponse(blacklisted = true),
        )
        val repository = ChatRepository(client, store, prefs) { "ST-test-ticket-0001" }

        val state = repository.accessStatus("20240042")

        assertEquals(ChatAccessStatus.BLACKLISTED, state.status)
        assertNull(store.chatToken)
        assertNull(store.chatUserId)
        assertNull(store.chatStudentId)
        assertNull(repository.currentSession())
        coVerify { prefs.setChatEnabled(false) }
    }

    @Test
    fun approvedStatusKeepsOnlyMatchingStudentSession() = runTest {
        val store = TokenStore(InMemorySharedPreferences()).apply {
            chatDeviceId = "device-1"
            chatToken = "token-old"
            chatUserId = "u_old"
            chatNickname = "旧同学"
            chatStudentId = "20230001"
        }
        val prefs = mockk<UiPrefsStore>(relaxed = true)
        val client = mockk<ChatClient>()
        coEvery { client.accessStatus("20240042", "device-1", any()) } returns ChatAccessResponse(
            ok = true,
            status = "approved",
            canChat = true,
        )
        val repository = ChatRepository(client, store, prefs) { "ST-test-ticket-0001" }

        val state = repository.accessStatus("20240042")

        assertTrue(state.canChat)
        assertNull(store.chatToken)
        assertNull(store.chatStudentId)
        coVerify { prefs.setChatEnabled(false) }
    }

    @Test
    fun approvedStatusRetainsMatchingSession() = runTest {
        every { tokenStore.chatDeviceId } returns "device-1"
        every { tokenStore.chatToken } returns "token-old"
        every { tokenStore.chatStudentId } returns "20240042"
        coEvery { client.accessStatus("20240042", "device-1", any()) } returns ChatAccessResponse(
            ok = true,
            status = "approved",
            canChat = true,
        )

        val state = repository.accessStatus("20240042")

        assertTrue(state.canChat)
        verify(exactly = 0) { tokenStore.clearChatSession() }
        coVerify(exactly = 0) { uiPrefsStore.setChatEnabled(false) }
        coVerify { client.accessStatus("20240042", "device-1", "ST-test-ticket-0001") }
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
    fun disableWhileEnterIsSuspendedDiscardsLateSession() = runTest {
        val store = TokenStore(InMemorySharedPreferences()).apply {
            chatDeviceId = "device-1"
            chatToken = "token-old"
            chatUserId = "u_old"
            chatNickname = "旧同学"
            chatStudentId = "20230001"
        }
        val client = mockk<ChatClient>()
        val prefs = mockk<UiPrefsStore>(relaxed = true)
        var enabled = true
        coEvery { prefs.setChatEnabled(any()) } answers {
            enabled = firstArg()
            mockk<Preferences>(relaxed = true)
        }
        coEvery { client.logout("token-old") } returns ChatOkResponse(ok = true)
        val enterStarted = CompletableDeferred<Unit>()
        val enterGate = CompletableDeferred<ChatLoginResponse>()
        coEvery { client.enterAccess("20240042", "device-1", any()) } coAnswers {
            enterStarted.complete(Unit)
            enterGate.await()
        }
        val repository = ChatRepository(client, store, prefs) { "ST-test-ticket-0001" }

        val entering = async { runCatching { repository.enterAccess("20240042") } }
        enterStarted.await()
        repository.disable()
        assertNull(store.chatToken)
        assertNull(store.chatUserId)
        assertNull(store.chatStudentId)
        assertFalse(enabled)

        enterGate.complete(
            ChatLoginResponse(true, "token-late", 1_900_000_000_000L, ChatUser("u_late", "新同学")),
        )
        assertStale(entering.await())
        assertNull(store.chatToken)
        assertNull(store.chatUserId)
        assertFalse(enabled)
        assertNull(repository.currentSession())
    }

    @Test
    fun olderEnterResponseArrivingAfterNewerCommitCannotOverwriteNewerSession() = runTest {
        val store = TokenStore(InMemorySharedPreferences()).apply { chatDeviceId = "device-1" }
        val client = mockk<ChatClient>()
        val prefs = mockk<UiPrefsStore>(relaxed = true)
        var enabled = false
        coEvery { prefs.setChatEnabled(any()) } answers {
            enabled = firstArg()
            mockk<Preferences>(relaxed = true)
        }
        val firstStarted = CompletableDeferred<Unit>()
        val firstGate = CompletableDeferred<ChatLoginResponse>()
        val secondStarted = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<ChatLoginResponse>()
        coEvery { client.enterAccess("20230001", "device-1", any()) } coAnswers {
            firstStarted.complete(Unit)
            firstGate.await()
        }
        coEvery { client.enterAccess("20240001", "device-1", any()) } coAnswers {
            secondStarted.complete(Unit)
            secondGate.await()
        }
        val repository = ChatRepository(client, store, prefs) { "ST-test-ticket-0001" }

        val first = async { runCatching { repository.enterAccess("20230001") } }
        firstStarted.await()
        val second = async { runCatching { repository.enterAccess("20240001") } }
        secondStarted.await()

        secondGate.complete(ChatLoginResponse(true, "token-new", 2L, ChatUser("u_new", "新同学")))
        assertEquals("u_new", second.await().getOrThrow().id)
        firstGate.complete(ChatLoginResponse(true, "token-old", 1L, ChatUser("u_old", "旧同学")))
        assertStale(first.await())

        assertEquals("token-new", store.chatToken)
        assertEquals("u_new", store.chatUserId)
        assertEquals("20240001", store.chatStudentId)
        assertEquals(ChatSession("token-new", "u_new", "新同学"), repository.currentSession())
        assertTrue(enabled)
        coVerify(exactly = 1) { prefs.setChatEnabled(true) }
    }

    @Test
    fun earlierEnterResponseIsDiscardedWhileNewerEnterIsStillInFlight() = runTest {
        val store = TokenStore(InMemorySharedPreferences()).apply { chatDeviceId = "device-1" }
        val client = mockk<ChatClient>()
        val prefs = mockk<UiPrefsStore>(relaxed = true)
        var enabled = false
        coEvery { prefs.setChatEnabled(any()) } answers {
            enabled = firstArg()
            mockk<Preferences>(relaxed = true)
        }
        val firstStarted = CompletableDeferred<Unit>()
        val firstGate = CompletableDeferred<ChatLoginResponse>()
        val secondStarted = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<ChatLoginResponse>()
        coEvery { client.enterAccess("20230001", "device-1", any()) } coAnswers {
            firstStarted.complete(Unit)
            firstGate.await()
        }
        coEvery { client.enterAccess("20240001", "device-1", any()) } coAnswers {
            secondStarted.complete(Unit)
            secondGate.await()
        }
        val repository = ChatRepository(client, store, prefs) { "ST-test-ticket-0001" }

        val first = async { runCatching { repository.enterAccess("20230001") } }
        firstStarted.await()
        val second = async { runCatching { repository.enterAccess("20240001") } }
        secondStarted.await()

        firstGate.complete(ChatLoginResponse(true, "token-old", 1L, ChatUser("u_old", "旧同学")))
        assertStale(first.await())
        assertNull(store.chatToken)
        assertFalse(enabled)

        secondGate.complete(ChatLoginResponse(true, "token-new", 2L, ChatUser("u_new", "新同学")))
        assertEquals("u_new", second.await().getOrThrow().id)
        assertEquals("token-new", store.chatToken)
        assertEquals("20240001", store.chatStudentId)
        assertTrue(enabled)
    }

    @Test
    fun disableLogoutRunsOutsideSessionLockAndDoesNotBlockNewEnter() = runTest {
        val store = TokenStore(InMemorySharedPreferences()).apply {
            chatDeviceId = "device-1"
            chatToken = "token-old"
            chatUserId = "u_old"
            chatNickname = "旧同学"
            chatStudentId = "20230001"
        }
        val client = mockk<ChatClient>()
        val prefs = mockk<UiPrefsStore>(relaxed = true)
        var enabled = true
        coEvery { prefs.setChatEnabled(any()) } answers {
            enabled = firstArg()
            mockk<Preferences>(relaxed = true)
        }
        val logoutStarted = CompletableDeferred<Unit>()
        val logoutGate = CompletableDeferred<Unit>()
        coEvery { client.logout("token-old") } coAnswers {
            logoutStarted.complete(Unit)
            logoutGate.await()
            ChatOkResponse(ok = true)
        }
        coEvery { client.enterAccess("20240042", "device-1", any()) } returns
            ChatLoginResponse(true, "token-new", 3L, ChatUser("u_new", "新同学"))
        val repository = ChatRepository(client, store, prefs) { "ST-test-ticket-0001" }

        val disabling = async { repository.disable() }
        logoutStarted.await()

        val user = repository.enterAccess("20240042")

        assertEquals("u_new", user.id)
        assertEquals("token-new", store.chatToken)
        assertEquals("20240042", store.chatStudentId)
        assertTrue(enabled)

        logoutGate.complete(Unit)
        disabling.await()
        assertEquals(ChatSession("token-new", "u_new", "新同学"), repository.currentSession())
        assertTrue(enabled)
    }

    @Test
    fun deleteAccountSendsCasProofAndClearsLocalChatIdentityOnlyAfterSuccess() = runTest {
        every { tokenStore.chatToken } returns "token-old"
        coEvery { client.deleteAccount("20240042", "ST-test-ticket-0001") } returns ChatOkResponse(ok = true)

        repository.deleteAccount(" 20240042 ")

        coVerify(exactly = 1) { client.deleteAccount("20240042", "ST-test-ticket-0001") }
        verify(exactly = 1) { tokenStore.clearChatSession() }
        coVerify(exactly = 1) { uiPrefsStore.setChatEnabled(false) }
    }

    @Test
    fun failedDeleteKeepsLocalSession() = runTest {
        coEvery { client.deleteAccount("20240042", any()) } throws IOException("offline")

        val error = expectFailure<ChatException> { repository.deleteAccount("20240042") }

        assertEquals("连接聊天服务器失败，请检查网络后重试", error.message)
        verify(exactly = 0) { tokenStore.clearChatSession() }
        coVerify(exactly = 0) { uiPrefsStore.setChatEnabled(false) }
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
        assertTrue("Expected ChatStaleSessionException but got $error", error is ChatStaleSessionException)
    }
}
