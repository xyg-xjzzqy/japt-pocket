package com.japt.pocket.v2.feature.settings

import com.japt.pocket.v2.data.auth.AuthAccountInfo
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.domain.chat.ChatGateway
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.prefs.AppCacheRepository
import com.japt.pocket.v2.data.prefs.HomeLayoutEditCoordinator
import com.japt.pocket.v2.data.prefs.UiPrefs
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.data.update.AppUpdateRepository
import com.japt.pocket.v2.data.update.GithubReleaseInfo
import com.japt.pocket.v2.data.update.UpdateCheckResult
import com.japt.pocket.v2.data.update.UpdateSourceConfig
import androidx.lifecycle.viewModelScope
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelUpdateCheckTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var viewModel: SettingsViewModel
    private lateinit var repository: AppUpdateRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val prefs = mockk<UiPrefsStore>()
        every { prefs.flow } returns MutableStateFlow(UiPrefs())
        val auth = mockk<AuthSessionController>()
        every { auth.accountInfo } returns MutableStateFlow(AuthAccountInfo())
        val cache = mockk<EncryptedCacheStore>()
        every { cache.observeEntryCount() } returns flowOf(0)
        repository = mockk()
        every { repository.builtInConfig() } returns UpdateSourceConfig()
        viewModel = SettingsViewModel(
            uiPrefsStore = prefs,
            authSession = auth,
            appCacheRepository = AppCacheRepository(cache),
            updateRepository = repository,
            homeLayoutEditCoordinator = mockk<HomeLayoutEditCoordinator>(relaxed = true),
            chatRepository = mockk<ChatGateway>(relaxed = true).also {
                every { it.currentSession() } returns null
            },
        ).also { it.ioDispatcher = dispatcher }
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun rapidRepeatedChecksOnlyIssueOneNetworkRequest() = runTest {
        val release = GithubReleaseInfo(
            tagName = "v2.3.2",
            versionName = "2.3.2",
            title = "2.3.2",
            body = "",
            publishedDate = "",
            htmlUrl = "",
            apkName = null,
            apkDownloadUrl = null,
            apkSizeBytes = 0,
        )
        var calls = 0
        coEvery { repository.checkGithubUpdate() } coAnswers {
            calls += 1
            delay(1_000)
            Result.success(UpdateCheckResult("2.3.2", release, hasNewVersion = false))
        }
        every { repository.findCachedApk(any()) } returns null

        viewModel.checkGithubUpdate()
        viewModel.checkGithubUpdate()
        viewModel.checkGithubUpdate()
        advanceUntilIdle()

        assertEquals(1, calls)
        coVerify(exactly = 1) { repository.checkGithubUpdate() }
        assertFalse(viewModel.updateState.value.checking)
        assertEquals("2.3.2", viewModel.updateState.value.checkResult?.release?.versionName)
    }
}
