package com.japt.pocket.v2.feature.settings

import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.data.auth.AuthAccountInfo
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.prefs.AppCacheRepository
import com.japt.pocket.v2.data.prefs.HomeLayoutEditCoordinator
import com.japt.pocket.v2.data.prefs.UiPrefs
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.data.update.AppUpdateRepository
import com.japt.pocket.v2.data.update.UpdateSourceConfig
import com.japt.pocket.v2.domain.chat.ChatAccessState
import com.japt.pocket.v2.domain.chat.ChatAccessStatus
import com.japt.pocket.v2.domain.chat.ChatGateway
import com.japt.pocket.v2.domain.chat.ChatUser
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelChatAccessTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var viewModel: SettingsViewModel
    private lateinit var chat: ChatGateway
    private val account = MutableStateFlow(
        AuthAccountInfo(casConnected = true, casAccountHint = "20240042"),
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val prefs = mockk<UiPrefsStore>()
        every { prefs.flow } returns MutableStateFlow(UiPrefs())
        val auth = mockk<AuthSessionController>()
        every { auth.accountInfo } returns account
        val cache = mockk<EncryptedCacheStore>()
        every { cache.observeEntryCount() } returns flowOf(0)
        val updateRepository = mockk<AppUpdateRepository>()
        every { updateRepository.builtInConfig() } returns UpdateSourceConfig()
        chat = mockk()
        every { chat.currentSession() } returns null
        coEvery { chat.accessStatus(any()) } returns ChatAccessState(status = ChatAccessStatus.PENDING)
        viewModel = SettingsViewModel(
            uiPrefsStore = prefs,
            authSession = auth,
            appCacheRepository = AppCacheRepository(cache),
            updateRepository = updateRepository,
            homeLayoutEditCoordinator = mockk<HomeLayoutEditCoordinator>(relaxed = true),
            chatRepository = chat,
        )
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun settingsReadsUnifiedIdentityStudentAndLoadsServerStatus() = runTest {
        advanceUntilIdle()

        assertEquals("20240042", viewModel.chatState.value.studentId)
        assertEquals(ChatAccessStatus.PENDING, viewModel.chatState.value.access.status)
        assertFalse(viewModel.chatState.value.signedIn)
        coVerify(exactly = 1) { chat.accessStatus("20240042") }
    }

    @Test
    fun blacklistResponseRemainsBlacklistedAndCannotEnableLocally() = runTest {
        coEvery { chat.applyAccess("20240042") } returns ChatAccessState(
            status = ChatAccessStatus.BLACKLISTED,
            canChat = false,
            message = "拒绝开启聊天功能",
        )
        advanceUntilIdle()

        viewModel.applyChat()
        advanceUntilIdle()

        val state = viewModel.chatState.value
        assertEquals(ChatAccessStatus.BLACKLISTED, state.access.status)
        assertFalse(state.access.canChat)
        assertFalse(state.signedIn)
        assertFalse(state.busy)
        assertEquals("拒绝开启聊天功能", state.access.message)
    }

    @Test
    fun approvedStudentEntersOnlyAfterServerIssuesSession() = runTest {
        coEvery { chat.accessStatus("20240042") } returns ChatAccessState(
            status = ChatAccessStatus.APPROVED,
            canChat = true,
        )
        coEvery { chat.enterAccess("20240042") } returns ChatUser("u_42", "小明")
        advanceUntilIdle()
        val event = async { viewModel.chatEvents.first() }

        viewModel.refreshChatStatus()
        advanceUntilIdle()
        assertTrue(viewModel.chatState.value.access.canChat)
        assertFalse(viewModel.chatState.value.signedIn)

        viewModel.enterChat()
        advanceUntilIdle()

        assertEquals(ChatSettingsEvent.Entered, event.await())
        assertTrue(viewModel.chatState.value.signedIn)
        assertFalse(viewModel.chatState.value.busy)
    }

    @Test
    fun zfAccountIsNeverUsedAsChatStudentAndManualEntryIsUnavailable() = runTest {
        account.value = AuthAccountInfo(
            casConnected = false,
            zfConnected = true,
            zfAccountHint = "zf-should-not-be-used",
        )
        advanceUntilIdle()

        viewModel.applyChat()

        assertEquals("", viewModel.chatState.value.studentId)
        assertEquals("请先登录统一身份认证", viewModel.chatState.value.error)
        coVerify(exactly = 0) { chat.applyAccess("") }
        assertFalse(viewModel.chatState.value.busy)
    }

    @Test
    fun switchingUnifiedIdentityDropsOldStatusAndUsesNewStudentOnly() = runTest {
        advanceUntilIdle()
        coEvery { chat.accessStatus("20249999") } returns ChatAccessState(
            status = ChatAccessStatus.NONE,
        )

        account.value = AuthAccountInfo(casConnected = true, casAccountHint = "20249999")
        advanceUntilIdle()

        assertEquals("20249999", viewModel.chatState.value.studentId)
        assertEquals(ChatAccessStatus.NONE, viewModel.chatState.value.access.status)
        coVerify(exactly = 1) { chat.accessStatus("20240042") }
        coVerify(exactly = 1) { chat.accessStatus("20249999") }
    }

    @Test
    fun deleteAccountUsesAuthenticatedStudentAndSignsOutLocallyAfterSuccess() = runTest {
        advanceUntilIdle()
        coEvery { chat.deleteAccount("20240042") } returns Unit
        val event = async { viewModel.chatEvents.first() }

        viewModel.deleteChatAccount()
        advanceUntilIdle()

        coVerify(exactly = 1) { chat.deleteAccount("20240042") }
        assertEquals(ChatSettingsEvent.SignedOut, event.await())
        assertFalse(viewModel.chatState.value.signedIn)
        assertFalse(viewModel.chatState.value.busy)
        assertEquals(ChatAccessStatus.NONE, viewModel.chatState.value.access.status)
        assertTrue(viewModel.chatState.value.notice?.contains("已删除") == true)
    }
}
