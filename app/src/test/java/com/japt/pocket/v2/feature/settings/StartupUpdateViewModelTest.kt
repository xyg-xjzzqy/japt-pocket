package com.japt.pocket.v2.feature.settings

import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.data.update.AppUpdateRepository
import com.japt.pocket.v2.data.update.GithubReleaseInfo
import com.japt.pocket.v2.data.update.UpdateCheckResult
import com.japt.pocket.v2.data.update.UpdateSourceConfig
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalCoroutinesApi::class)
class StartupUpdateViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var repository: AppUpdateRepository
    private lateinit var viewModel: StartupUpdateViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        repository = mockk()
        every { repository.builtInConfig() } returns UpdateSourceConfig()
        viewModel = StartupUpdateViewModel(repository)
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun cancelledDelayDoesNotConsumeLaunchUpdateCheckSlot() = runTest(dispatcher) {
        every { repository.consumeLaunchCheckSlot() } returns true
        coEvery { repository.checkGithubUpdate() } returns Result.success(noUpdateResult())

        viewModel.checkOnLaunchIfNeeded()
        runCurrent()
        verify(exactly = 0) { repository.consumeLaunchCheckSlot() }

        // 模拟冷启动 650ms 延迟内退出：取消不应占用本次冷启动唯一的检查机会。
        viewModel.viewModelScope.cancel()
        advanceTimeBy(1_000L)
        runCurrent()

        verify(exactly = 0) { repository.consumeLaunchCheckSlot() }
        coVerify(exactly = 0) { repository.checkGithubUpdate() }
        assertFalse(viewModel.state.value.visible)
    }

    @Test
    fun cancelledDelayLeavesSlotAvailableToNextLaunchRequest() = runTest(dispatcher) {
        val consumed = AtomicBoolean(false)
        every { repository.consumeLaunchCheckSlot() } answers { consumed.compareAndSet(false, true) }
        coEvery { repository.checkGithubUpdate() } returns Result.success(noUpdateResult())

        viewModel.checkOnLaunchIfNeeded()
        runCurrent()
        viewModel.viewModelScope.cancel()
        advanceTimeBy(1_000L)
        runCurrent()
        assertFalse(consumed.get())

        val next = StartupUpdateViewModel(repository)
        try {
            next.checkOnLaunchIfNeeded()
            advanceUntilIdle()
            verify(exactly = 1) { repository.consumeLaunchCheckSlot() }
            coVerify(exactly = 1) { repository.checkGithubUpdate() }
        } finally {
            next.viewModelScope.cancel()
        }
    }

    @Test
    fun concurrentDelayedRequestsStillIssueOnlyOneUpdateCheck() = runTest(dispatcher) {
        val consumed = AtomicBoolean(false)
        every { repository.consumeLaunchCheckSlot() } answers { consumed.compareAndSet(false, true) }
        coEvery { repository.checkGithubUpdate() } returns Result.success(noUpdateResult())

        viewModel.checkOnLaunchIfNeeded()
        viewModel.checkOnLaunchIfNeeded()
        runCurrent()
        verify(exactly = 0) { repository.consumeLaunchCheckSlot() }

        advanceUntilIdle()
        verify(exactly = 2) { repository.consumeLaunchCheckSlot() }
        coVerify(exactly = 1) { repository.checkGithubUpdate() }
    }

    private fun noUpdateResult() = UpdateCheckResult(
        currentVersion = "2.0.0",
        release = GithubReleaseInfo(
            tagName = "v2.0.0",
            versionName = "2.0.0",
            title = "2.0.0",
            body = "",
            publishedDate = "",
            htmlUrl = "",
            apkName = null,
            apkDownloadUrl = null,
            apkSizeBytes = 0L,
        ),
        hasNewVersion = false,
    )
}
