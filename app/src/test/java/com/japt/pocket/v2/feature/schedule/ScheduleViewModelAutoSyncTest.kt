package com.japt.pocket.v2.feature.schedule

import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.prefs.UiPrefs
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.data.schedule.ScheduleRepository
import com.japt.pocket.v2.data.zf.ZfSyncCoordinator
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.Semester
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleViewModelAutoSyncTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun newAccountVersionIsNotConsumedWhileOldCoursesRemainAndSyncStartsOnceAfterTheyClear() = runTest(dispatcher) {
        val connected = MutableStateFlow(setOf(AuthKind.ZF))
        val version = MutableStateFlow(1L)
        val accountEpoch = MutableStateFlow(1L)
        val courses = MutableStateFlow(listOf(Course(name = "旧账号课程")))
        val auth = mockk<AuthSessionController>(relaxed = true)
        every { auth.connectedKinds } returns connected
        every { auth.zfSessionVersion } returns version
        every { auth.zfAccountEpoch } returns accountEpoch
        every { auth.currentZfAccountEpoch() } answers { accountEpoch.value }

        val repository = mockk<ScheduleRepository>(relaxed = true)
        every { repository.activeSemester } returns MutableStateFlow<Semester?>(null)
        every { repository.semesters } returns MutableStateFlow(emptyList<Semester>())
        every { repository.timeTables } returns MutableStateFlow(emptyList<com.japt.pocket.v2.domain.schedule.TimeTable>())
        every { repository.activeCourses } returns courses
        coEvery { repository.ensureBootstrap() } returns Semester(id = 1L, name = "2025-2026", isActive = true)

        val prefs = mockk<UiPrefsStore>(relaxed = true)
        every { prefs.flow } returns MutableStateFlow(UiPrefs())
        val coordinator = mockk<ZfSyncCoordinator>(relaxed = true)
        coEvery { coordinator.syncScheduleAndCalendar(any(), any()) } throws AppError.Parse("测试中止同步")

        val viewModel = ScheduleViewModel(repository, prefs, coordinator, auth, java.time.Clock.systemUTC())
        try {
            runCurrent()
            coVerify(exactly = 0) { coordinator.syncScheduleAndCalendar(any(), any()) }

            // 复现旧缺陷的最坏时序：账号代次已变、会话版本先广播，但 Room 仍有旧账号课表。
            accountEpoch.value = 2L
            version.value = 2L
            runCurrent()
            coVerify(exactly = 0) { coordinator.syncScheduleAndCalendar(any(), any()) }

            // Room 随后完成清理：此刻才应自动同步一次，不能用已记下的版本永久跳过。
            courses.value = emptyList()
            runCurrent()
            coVerify(exactly = 1) { coordinator.syncScheduleAndCalendar(any(), any()) }

            // 同一版本后续再收到空列表不应重复自动同步。
            courses.value = listOf(Course(name = "临时手选课"))
            courses.value = emptyList()
            runCurrent()
            coVerify(exactly = 1) { coordinator.syncScheduleAndCalendar(any(), any()) }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }
}
