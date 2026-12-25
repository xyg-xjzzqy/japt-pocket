package com.japt.pocket.v2.feature.room

import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.schedule.ScheduleRepository
import com.japt.pocket.v2.data.zf.FreeRoomRepository
import com.japt.pocket.v2.data.zf.RoomEntry
import com.japt.pocket.v2.data.zf.ZfClassroomBookingContext
import com.japt.pocket.v2.data.zf.ZfClassroomBookingRequest
import com.japt.pocket.v2.data.zf.ZfClient
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.Semester
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RoomBookingSafetyTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var viewModel: RoomViewModel

    private fun createViewModel(
        zfClient: ZfClient,
        accountEpoch: MutableStateFlow<Long> = MutableStateFlow(1L),
        sessionVersion: MutableStateFlow<Long> = MutableStateFlow(1L),
    ): RoomViewModel {
        Dispatchers.setMain(dispatcher)
        val auth = mockk<AuthSessionController>()
        every { auth.isConnected(any()) } returns true
        every { auth.connectedKinds } returns MutableStateFlow(setOf(AuthKind.CAS, AuthKind.ZF))
        every { auth.zfSessionVersion } returns sessionVersion
        every { auth.zfAccountEpoch } returns accountEpoch
        val schedules = mockk<ScheduleRepository>()
        every { schedules.activeSemester } returns MutableStateFlow<Semester?>(null)
        return RoomViewModel(FreeRoomRepository(zfClient), schedules, auth).also { viewModel = it }
    }

    @After
    fun tearDown() {
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun changedFiltersWhileContextLoadsCannotRewriteDisplayedRequest() = runTest(dispatcher) {
        val zfClient = mockk<ZfClient>()
        val contextGate = CompletableDeferred<ZfClassroomBookingContext>()
        coEvery { zfClient.fetchClassroomBookingContext() } coAnswers { contextGate.await() }
        val vm = createViewModel(zfClient)
        runCurrent()

        vm.setWeek(7)
        vm.setDay(3)
        vm.toggleSection(11)
        val frozenSections = (vm.state.value.selectedSections + 11).sorted()
        vm.openBooking(RoomEntry("A101", "一号教学楼", "空闲", id = "room-101", campusCode = "01"))
        runCurrent()

        // 弹窗加载期间，筛选栏被自动周次刷新或外部状态改成完全不同的一组条件。
        vm.setWeek(15)
        vm.setDay(5)
        vm.toggleSection(11)
        vm.toggleSection(12)
        assertTrue(vm.state.value.week == 15 && vm.state.value.dayOfWeek == 5)

        var submittedContext: ZfClassroomBookingContext? = null
        var submitted: ZfClassroomBookingRequest? = null
        coEvery { zfClient.submitClassroomBooking(any(), any()) } coAnswers {
            submittedContext = firstArg()
            submitted = secondArg()
            "预约申请已受理"
        }
        contextGate.complete(
            ZfClassroomBookingContext(
                xnm = "2026", xqm = "12", campusCode = "09", applicantId = "student-1",
                applicantDisplayName = "测试学生", contactPhone = "10000000000",
                collegeId = "college-1", borrowType = "1",
            )
        )
        runCurrent()

        val snapshot = vm.state.value.bookingSnapshot
        requireNotNull(snapshot)
        assertEquals(7, snapshot.week)
        assertEquals(3, snapshot.dayOfWeek)
        assertEquals(frozenSections, snapshot.sections)
        assertFalse(vm.state.value.bookingLoading)

        vm.submitBooking("  班级答辩  ", "  软件工程  ")
        runCurrent()

        assertEquals(snapshot.context, submittedContext)
        val request = requireNotNull(submitted)
        assertEquals("room-101", request.roomId)
        assertEquals("2026", request.xnm)
        assertEquals("12", request.xqm)
        assertEquals("01", request.campusCode)
        assertEquals(7, request.week)
        assertEquals(3, request.dayOfWeek)
        assertEquals(frozenSections, request.sections)
        assertEquals("班级答辩", request.reason)
        assertEquals("软件工程", request.audience)
        assertEquals("预约申请已受理", vm.state.value.bookingSuccess)
        assertFalse(vm.state.value.bookingSubmitting)
    }

    @Test
    fun closingWhileContextIsLoadingDropsLateContextAndKeepsSubmitDisabled() = runTest(dispatcher) {
        val zfClient = mockk<ZfClient>()
        val contextGate = CompletableDeferred<ZfClassroomBookingContext>()
        coEvery { zfClient.fetchClassroomBookingContext() } coAnswers { contextGate.await() }
        var submitCalls = 0
        coEvery { zfClient.submitClassroomBooking(any(), any()) } coAnswers {
            submitCalls += 1
            "不应提交"
        }
        val vm = createViewModel(zfClient)
        runCurrent()

        vm.openBooking(RoomEntry("B202", "二号教学楼", "空闲", id = "room-202"))
        runCurrent()
        vm.closeBooking()
        contextGate.complete(
            ZfClassroomBookingContext(
                xnm = "2026", xqm = "12", campusCode = "01", applicantId = "student-1",
                applicantDisplayName = "测试学生", contactPhone = "10000000000",
                collegeId = "college-1", borrowType = "1",
            )
        )
        runCurrent()

        assertNull(vm.state.value.bookingRoom)
        assertNull(vm.state.value.bookingContext)
        assertNull(vm.state.value.bookingSnapshot)
        vm.submitBooking("过期提交", "无")
        runCurrent()
        assertEquals(0, submitCalls)
    }

    @Test
    fun successfulBookingStartsAvailabilityRefreshWithoutReplayingSubmission() = runTest(dispatcher) {
        val zfClient = mockk<ZfClient>()
        val refreshGate = CompletableDeferred<String>()
        var submitCalls = 0
        var roomQueries = 0
        coEvery { zfClient.fetchActiveTerm() } returns ("2026-2027" to "12")
        coEvery { zfClient.fetchFreeRooms(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            roomQueries += 1
            if (roomQueries == 1) {
                """{"success":true,"data":{"list":[]}}"""
            } else {
                refreshGate.await()
            }
        }
        coEvery { zfClient.fetchClassroomBookingContext() } returns ZfClassroomBookingContext(
            xnm = "2026", xqm = "12", campusCode = "01", applicantId = "student-1",
            applicantDisplayName = "测试学生", contactPhone = "10000000000",
            collegeId = "college-1", borrowType = "1",
        )
        coEvery { zfClient.submitClassroomBooking(any(), any()) } coAnswers {
            submitCalls += 1
            "预约申请已受理"
        }
        val vm = createViewModel(zfClient)
        runCurrent()
        vm.query()
        runCurrent()
        vm.openBooking(RoomEntry("A101", "一号教学楼", "空闲", id = "room-101", campusCode = "01"))
        runCurrent()

        vm.submitBooking("班级答辩", "软件工程")
        runCurrent()

        assertEquals("预约申请已受理", vm.state.value.bookingSuccess)
        assertFalse(vm.state.value.bookingSubmitting)
        assertEquals("提交一次只能触发一次学校写入", 1, submitCalls)
        assertEquals("成功后必须重新查询空闲教室", 2, roomQueries)
        assertTrue("刷新期间旧空闲列表不得继续展示", vm.state.value.loading)
        assertTrue("旧空闲列表应立即失效", vm.state.value.rooms.isEmpty())
    }

    @Test
    fun formatRoomSectionsDoesNotInventIndicesBetweenNonAdjacentSections() {
        assertEquals("全天", formatRoomSections(emptySet()))
        assertEquals("第1节", formatRoomSections(setOf(1)))
        assertEquals("第1-3节", formatRoomSections(setOf(1, 2, 3)))
        assertEquals("第1、3节", formatRoomSections(setOf(1, 3)))
        assertEquals("第1、2、4节", formatRoomSections(setOf(4, 1, 2)))
    }

    @Test
    fun unknownOutcomeIsNotFailureOrSuccessAndBlocksDuplicateSubmit() = runTest(dispatcher) {
        val zfClient = mockk<ZfClient>()
        var submitCalls = 0
        coEvery { zfClient.fetchClassroomBookingContext() } returns ZfClassroomBookingContext(
            xnm = "2026", xqm = "12", campusCode = "01", applicantId = "student-1",
            applicantDisplayName = "测试学生", contactPhone = "10000000000",
            collegeId = "college-1", borrowType = "1",
        )
        coEvery { zfClient.submitClassroomBooking(any(), any()) } coAnswers {
            submitCalls += 1
            throw AppError.OutcomeUnknown()
        }
        val vm = createViewModel(zfClient)
        runCurrent()
        vm.openBooking(RoomEntry("A101", "一号教学楼", "空闲", id = "room-101", campusCode = "01"))
        runCurrent()
        vm.submitBooking("班级答辩", "本班同学")
        runCurrent()

        assertTrue(vm.state.value.bookingOutcomeUnknown)
        assertNull(vm.state.value.bookingSuccess)
        assertFalse(vm.state.value.bookingSubmitting)
        vm.submitBooking("班级答辩", "本班同学")
        runCurrent()
        assertEquals("结果未知后禁止在同一弹窗再次提交", 1, submitCalls)
    }

    @Test
    fun accountSwitchClosesOldBookingAndDropsLateApplicantContext() = runTest(dispatcher) {
        val zfClient = mockk<ZfClient>()
        val epoch = MutableStateFlow(1L)
        val version = MutableStateFlow(1L)
        val gate = CompletableDeferred<ZfClassroomBookingContext>()
        coEvery { zfClient.fetchClassroomBookingContext() } coAnswers { gate.await() }
        var submits = 0
        coEvery { zfClient.submitClassroomBooking(any(), any()) } coAnswers {
            submits += 1
            "不应提交"
        }
        val vm = createViewModel(zfClient, epoch, version)
        runCurrent()
        vm.openBooking(RoomEntry("A101", "一号教学楼", "空闲", id = "room-101", campusCode = "01"))
        runCurrent()
        epoch.value = 2L
        version.value = 2L
        runCurrent()

        assertNull(vm.state.value.bookingRoom)
        assertNull(vm.state.value.bookingContext)
        assertNull(vm.state.value.bookingSnapshot)
        assertFalse(vm.state.value.bookingLoading)
        gate.complete(
            ZfClassroomBookingContext(
                xnm = "2026", xqm = "12", campusCode = "01", applicantId = "old-student",
                applicantDisplayName = "旧账号学生", contactPhone = "10000000000",
                collegeId = "college-1", borrowType = "1",
            ),
        )
        runCurrent()
        vm.submitBooking("旧账号理由", "旧账号参加对象")
        runCurrent()
        assertNull(vm.state.value.bookingSnapshot)
        assertEquals(0, submits)
    }
}
