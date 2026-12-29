package com.japt.pocket.v2.feature.charging

import com.japt.pocket.v2.domain.charging.ChargingAccount
import com.japt.pocket.v2.domain.charging.ChargingActionResult
import com.japt.pocket.v2.domain.charging.ChargingException
import com.japt.pocket.v2.domain.charging.ChargingGateway
import com.japt.pocket.v2.domain.charging.ChargingLocationSource
import com.japt.pocket.v2.domain.charging.ChargingNearbyPage
import com.japt.pocket.v2.domain.charging.ChargingOutletStatus
import com.japt.pocket.v2.domain.charging.ChargingSliderAnswer
import com.japt.pocket.v2.domain.charging.ChargingSliderCaptcha
import com.japt.pocket.v2.domain.charging.ChargingSliderPoint
import com.japt.pocket.v2.domain.charging.ChargingStation
import com.japt.pocket.v2.domain.charging.GeoPoint
import com.japt.pocket.v2.domain.charging.OutletAvailability
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChargingViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val location = GeoPoint(27.0974747, 114.9190854)
    private val station = ChargingStation(
        id = 1L,
        name = "吉职校园充电站",
        locationWgs84 = location,
    )
    private val availableOutlet = ChargingOutletStatus(
        outletNo = "OUTLET-1",
        serialNo = 1,
        name = "01号插座",
        availability = OutletAvailability.AVAILABLE,
        hardwareOnline = true,
        billingType = 1,
        stationBillingTypeId = 212403L,
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun loggedInRepository(): ChargingGateway = mockk {
        every { hasSession() } returns true
        every { savedMobile() } returns MOBILE
        every { currentSessionEpoch() } returns 0L
        coEvery { nearby(any(), any(), any()) } returns ChargingNearbyPage(1, listOf(station))
        coEvery { refreshAccount() } returns ChargingAccount(MOBILE, 10.15)
    }

    @Test
    fun successfulStartRefreshesOutletsEvenAfterItCancelsAnInFlightRefresh() = runTest(dispatcher) {
        val repository = loggedInRepository()
        val staleRefreshGate = CompletableDeferred<Unit>()
        var outletLoads = 0
        coEvery { repository.loadOutletStatuses(station.id) } coAnswers {
            outletLoads++
            when (outletLoads) {
                1 -> listOf(availableOutlet)
                2 -> {
                    staleRefreshGate.await()
                    listOf(availableOutlet)
                }
                else -> listOf(
                    availableOutlet.copy(
                        availability = OutletAvailability.OCCUPIED,
                        recordId = 188L,
                        isCurrentUserCharging = true,
                    )
                )
            }
        }
        coEvery { repository.startCharging(availableOutlet, any(), any(), any()) } returns
            ChargingActionResult(message = "启动成功", recordId = 188L)
        val viewModel = ChargingViewModel(repository, mockk<ChargingLocationSource>(relaxed = true))
        advanceUntilIdle()

        viewModel.openStation(station)
        advanceUntilIdle()
        viewModel.refreshOutlets()
        advanceUntilIdle()
        assertTrue(viewModel.state.value.outletsRefreshing)

        viewModel.startCharging(availableOutlet)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals("启动成功", state.actionMessage)
        assertNull(state.startingOutletNo)
        assertNull(state.actionError)
        assertFalse(state.outletsRefreshing)
        assertEquals(OutletAvailability.OCCUPIED, state.outlets.single().availability)
        assertEquals(188L, state.outlets.single().recordId)

        staleRefreshGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(OutletAvailability.OCCUPIED, viewModel.state.value.outlets.single().availability)
        coVerify(exactly = 1) { repository.startCharging(availableOutlet, any(), any(), any()) }
    }

    @Test
    fun smsLoginRequiresManualSliderAndUsesOfficialAccountBalance() = runTest(dispatcher) {
        val repository = mockk<ChargingGateway> {
            every { hasSession() } returns false
            every { savedMobile() } returns null
            coEvery { nearby(any(), any(), any()) } returns ChargingNearbyPage(0, emptyList())
        }
        val captcha = ChargingSliderCaptcha(
            id = "captcha-1",
            backgroundBase64 = "background",
            templateBase64 = "template",
            backgroundWidth = 300,
            backgroundHeight = 150,
            templateWidth = 50,
            templateHeight = 50,
        )
        coEvery { repository.loadCaptcha() } returns captcha
        coEvery { repository.verifySlider(any()) } returns "slider-token"
        coEvery { repository.sendSmsCode(MOBILE, "slider-token") } returns "验证码已发送"
        coEvery { repository.loginWithSms(MOBILE, "123456") } returns ChargingAccount(MOBILE, 10.15, couponBalanceYuan = 2.04)
        coEvery { repository.refreshAccount() } returns ChargingAccount(MOBILE, 10.15, couponBalanceYuan = 2.04)
        val viewModel = ChargingViewModel(repository, mockk<ChargingLocationSource>(relaxed = true))
        advanceUntilIdle()

        viewModel.openLogin()
        advanceUntilIdle()
        assertEquals(captcha, viewModel.state.value.login.captcha)

        viewModel.requestSmsCode(MOBILE)
        advanceUntilIdle()
        assertEquals("请先按住滑块完成拼图验证", viewModel.state.value.login.smsError)
        coVerify(exactly = 0) { repository.sendSmsCode(any(), any()) }

        viewModel.verifySlider(
            ChargingSliderAnswer(
                captcha = captcha,
                points = listOf(
                    ChargingSliderPoint(10, 50, "down", 1L),
                    ChargingSliderPoint(100, 50, "move", 2L),
                ),
            )
        )
        advanceUntilIdle()
        assertEquals("slider-token", viewModel.state.value.login.sliderToken)

        viewModel.requestSmsCode(MOBILE)
        advanceUntilIdle()
        val afterSend = viewModel.state.value.login
        assertEquals("验证码已发送", afterSend.smsMessage)
        assertEquals(0, afterSend.smsCooldownSeconds)
        assertTrue(afterSend.sliderVerified)
        assertNull(afterSend.sliderToken)
        assertNull(afterSend.captcha)
        assertFalse(afterSend.captchaLoading)
        coVerify(exactly = 1) { repository.loadCaptcha() }

        viewModel.loginWithSms(MOBILE, "123456")
        advanceUntilIdle()
        val state = viewModel.state.value
        assertTrue(state.loggedIn)
        assertEquals(MOBILE, state.accountMobile)
        assertEquals(10.15, state.accountBalanceYuan!!, 0.001)
        assertEquals(2.04, state.accountCouponBalanceYuan!!, 0.001)
        assertFalse(state.login.visible)
        assertFalse(state.accountLoading)
        coVerify(exactly = 1) { repository.sendSmsCode(MOBILE, "slider-token") }
        coVerify(exactly = 1) { repository.loginWithSms(MOBILE, "123456") }
    }

    @Test
    fun resendAfterCooldownRequiresExplicitFreshSliderInsteadOfAutomaticChallenge() = runTest(dispatcher) {
        val repository = mockk<ChargingGateway> {
            every { hasSession() } returns false
            every { savedMobile() } returns null
            coEvery { nearby(any(), any(), any()) } returns ChargingNearbyPage(0, emptyList())
        }
        val captcha = ChargingSliderCaptcha(
            id = "captcha-resend",
            backgroundBase64 = "background",
            templateBase64 = "template",
            backgroundWidth = 300,
            backgroundHeight = 150,
            templateWidth = 50,
            templateHeight = 50,
        )
        coEvery { repository.loadCaptcha() } returns captcha
        coEvery { repository.verifySlider(any()) } returns "slider-token"
        coEvery { repository.sendSmsCode(MOBILE, "slider-token") } returns "验证码已发送"
        val viewModel = ChargingViewModel(repository, mockk<ChargingLocationSource>(relaxed = true))
        advanceUntilIdle()
        viewModel.openLogin()
        advanceUntilIdle()
        viewModel.verifySlider(
            ChargingSliderAnswer(
                captcha = captcha,
                points = listOf(
                    ChargingSliderPoint(10, 50, "down", 1L),
                    ChargingSliderPoint(100, 50, "move", 2L),
                ),
            )
        )
        advanceUntilIdle()
        viewModel.requestSmsCode(MOBILE)
        advanceUntilIdle()

        val sent = viewModel.state.value.login
        assertEquals(0, sent.smsCooldownSeconds)
        assertTrue(sent.sliderVerified)
        assertNull(sent.captcha)
        coVerify(exactly = 1) { repository.loadCaptcha() }

        // 只有用户在冷却结束后主动点“重新获取验证码”，才重新加载滑块并要求再次人工验证。
        viewModel.requestSmsCode(MOBILE)
        advanceUntilIdle()
        val refreshed = viewModel.state.value.login
        assertFalse(refreshed.sliderVerified)
        assertNull(refreshed.sliderToken)
        assertEquals(captcha, refreshed.captcha)
        assertFalse(refreshed.captchaLoading)
        coVerify(exactly = 2) { repository.loadCaptcha() }
        coVerify(exactly = 1) { repository.sendSmsCode(MOBILE, "slider-token") }
    }

    @Test
    fun smsFailureCanBeRecoveredByExplicitlyRefreshingTheConsumedSlider() = runTest(dispatcher) {
        val repository = mockk<ChargingGateway> {
            every { hasSession() } returns false
            every { savedMobile() } returns null
            coEvery { nearby(any(), any(), any()) } returns ChargingNearbyPage(0, emptyList())
        }
        val firstCaptcha = ChargingSliderCaptcha(
            id = "captcha-before-sms-failure",
            backgroundBase64 = "background-1",
            templateBase64 = "template-1",
            backgroundWidth = 300,
            backgroundHeight = 150,
            templateWidth = 50,
            templateHeight = 50,
        )
        val refreshedCaptcha = firstCaptcha.copy(
            id = "captcha-after-sms-failure",
            backgroundBase64 = "background-2",
            templateBase64 = "template-2",
        )
        coEvery { repository.loadCaptcha() } returnsMany listOf(firstCaptcha, refreshedCaptcha)
        coEvery { repository.verifySlider(any()) } returns "one-shot-slider-token"
        coEvery { repository.sendSmsCode(MOBILE, "one-shot-slider-token") } throws
            ChargingException("短信请求失败，请重试")
        val viewModel = ChargingViewModel(repository, mockk<ChargingLocationSource>(relaxed = true))
        advanceUntilIdle()
        viewModel.openLogin()
        advanceUntilIdle()
        viewModel.verifySlider(
            ChargingSliderAnswer(
                captcha = firstCaptcha,
                points = listOf(
                    ChargingSliderPoint(10, 50, "down", 1L),
                    ChargingSliderPoint(100, 50, "move", 2L),
                ),
            )
        )
        advanceUntilIdle()
        viewModel.requestSmsCode(MOBILE)
        advanceUntilIdle()

        val failed = viewModel.state.value.login
        assertEquals("短信请求失败，请重试", failed.smsError)
        assertEquals("one-shot-slider-token", failed.sliderToken)
        assertTrue(failed.sliderVerified)
        assertNull(failed.smsMessage)

        // 不自动换图（暂时性网络失败可直接重试）；用户主动换图后清除旧票据与错误。
        coVerify(exactly = 1) { repository.loadCaptcha() }
        viewModel.refreshCaptcha()
        advanceUntilIdle()
        val recovered = viewModel.state.value.login
        assertEquals(refreshedCaptcha, recovered.captcha)
        assertNull(recovered.sliderToken)
        assertFalse(recovered.sliderVerified)
        assertNull(recovered.smsError)
        assertFalse(recovered.captchaLoading)
        coVerify(exactly = 2) { repository.loadCaptcha() }
    }

    @Test
    fun stopRejectsAnotherUsersOrderWithoutCallingTheOfficialEndpoint() = runTest(dispatcher) {
        val repository = loggedInRepository()
        coEvery { repository.loadOutletStatuses(station.id) } returns listOf(
            availableOutlet.copy(
                availability = OutletAvailability.OCCUPIED,
                recordId = 777L,
                isCurrentUserCharging = false,
            )
        )
        val viewModel = ChargingViewModel(repository, mockk<ChargingLocationSource>(relaxed = true))
        advanceUntilIdle()
        viewModel.openStation(station)
        advanceUntilIdle()

        viewModel.stopCharging(viewModel.state.value.outlets.single())
        advanceUntilIdle()

        assertEquals(
            "未确认这是当前账号的充电订单，请刷新插座状态后再试",
            viewModel.state.value.actionError,
        )
        assertNull(viewModel.state.value.stoppingRecordId)
        coVerify(exactly = 0) { repository.stopCharging(any(), any()) }
    }

    @Test
    fun startSuccessAfterClosingSheetKeepsBusyBlocksReentryAndRefreshesNearby() = runTest(dispatcher) {
        val repository = loggedInRepository()
        val gate = CompletableDeferred<Unit>()
        var nearbyCalls = 0
        coEvery { repository.nearby(any(), any(), any()) } coAnswers {
            nearbyCalls++
            ChargingNearbyPage(1, listOf(station))
        }
        coEvery { repository.loadOutletStatuses(station.id) } returns listOf(availableOutlet)
        coEvery { repository.startCharging(availableOutlet, any(), any(), any()) } coAnswers {
            gate.await()
            ChargingActionResult(message = "启动成功", recordId = 188L)
        }
        val viewModel = ChargingViewModel(repository, mockk<ChargingLocationSource>(relaxed = true))
        advanceUntilIdle()
        assertEquals(1, nearbyCalls)

        viewModel.openStation(station)
        advanceUntilIdle()
        viewModel.startCharging(availableOutlet)
        advanceUntilIdle()
        assertTrue(viewModel.state.value.actionBusy)
        assertEquals(availableOutlet.outletNo, viewModel.state.value.startingOutletNo)

        // 真实写请求仍在途：关闭弹层只隐藏 UI，不能清掉单飞状态或提前消费结果。
        viewModel.closeStation()
        val closedWhileBusy = viewModel.state.value
        assertNull(closedWhileBusy.selectedStation)
        assertTrue(closedWhileBusy.actionBusy)
        assertEquals(availableOutlet.outletNo, closedWhileBusy.startingOutletNo)
        assertNull(closedWhileBusy.actionMessage)

        // 弹层已关闭也不能重复启动或切换电站再写一次。
        viewModel.startCharging(availableOutlet)
        viewModel.openStation(station.copy(id = 2L))
        advanceUntilIdle()
        assertNull(viewModel.state.value.selectedStation)
        coVerify(exactly = 1) { repository.startCharging(availableOutlet, any(), any(), any()) }

        gate.complete(Unit)
        advanceUntilIdle()
        val finished = viewModel.state.value
        assertEquals("启动成功", finished.actionMessage)
        assertNull(finished.actionError)
        assertFalse(finished.actionBusy)
        assertNull(finished.startingOutletNo)
        assertNotNull(finished.pendingAction)
        assertTrue(finished.actionLocked)
        assertEquals(ChargingWriteKind.START, finished.pendingAction?.kind)
        assertTrue(finished.pendingAction?.accepted == true)
        assertEquals(2, nearbyCalls)
        coVerify(exactly = 1) { repository.startCharging(availableOutlet, any(), any(), any()) }
    }

    @Test
    fun startFailureAfterClosingSheetKeepsErrorConsumesBusyAndRefreshesNearby() = runTest(dispatcher) {
        val repository = loggedInRepository()
        val gate = CompletableDeferred<Unit>()
        var nearbyCalls = 0
        coEvery { repository.nearby(any(), any(), any()) } coAnswers {
            nearbyCalls++
            ChargingNearbyPage(1, listOf(station))
        }
        coEvery { repository.loadOutletStatuses(station.id) } returns listOf(availableOutlet)
        coEvery { repository.startCharging(availableOutlet, any(), any(), any()) } coAnswers {
            gate.await()
            throw ChargingException("插座启动失败")
        }
        val viewModel = ChargingViewModel(repository, mockk<ChargingLocationSource>(relaxed = true))
        advanceUntilIdle()
        viewModel.openStation(station)
        advanceUntilIdle()
        viewModel.startCharging(availableOutlet)
        advanceUntilIdle()

        viewModel.closeStation()
        assertTrue(viewModel.state.value.actionBusy)
        gate.complete(Unit)
        advanceUntilIdle()

        val finished = viewModel.state.value
        assertEquals("插座启动失败", finished.actionError)
        assertNull(finished.actionMessage)
        assertFalse(finished.actionBusy)
        assertNull(finished.startingOutletNo)
        assertNotNull(finished.pendingAction)
        assertTrue(finished.actionLocked)
        assertFalse(finished.pendingAction!!.accepted)
        assertEquals(2, nearbyCalls)

        // 失败响应不证明没有启动；必须等新鲜的明确在线状态才能解除写锁。
        viewModel.openStation(station)
        advanceUntilIdle()
        assertEquals(station.id, viewModel.state.value.selectedStation?.id)
        assertNull(viewModel.state.value.pendingAction)
        assertFalse(viewModel.state.value.actionLocked)
    }

    @Test
    fun stopSuccessAfterClosingSheetKeepsBusyBlocksDuplicateAndRefreshesNearby() = runTest(dispatcher) {
        val repository = loggedInRepository()
        val gate = CompletableDeferred<Unit>()
        var nearbyCalls = 0
        coEvery { repository.nearby(any(), any(), any()) } coAnswers {
            nearbyCalls++
            ChargingNearbyPage(1, listOf(station))
        }
        val chargingOutlet = availableOutlet.copy(
            availability = OutletAvailability.OCCUPIED,
            recordId = 188L,
            isCurrentUserCharging = true,
        )
        coEvery { repository.loadOutletStatuses(station.id) } returns listOf(chargingOutlet)
        coEvery { repository.stopCharging(188L, any()) } coAnswers {
            gate.await()
            ChargingActionResult(message = "停止成功", recordId = 188L)
        }
        val viewModel = ChargingViewModel(repository, mockk<ChargingLocationSource>(relaxed = true))
        advanceUntilIdle()
        assertEquals(1, nearbyCalls)
        viewModel.openStation(station)
        advanceUntilIdle()
        val outlet = viewModel.state.value.outlets.single()

        viewModel.stopCharging(outlet)
        advanceUntilIdle()
        assertTrue(viewModel.state.value.actionBusy)
        assertEquals(188L, viewModel.state.value.stoppingRecordId)

        viewModel.closeStation()
        val closedWhileBusy = viewModel.state.value
        assertNull(closedWhileBusy.selectedStation)
        assertTrue(closedWhileBusy.actionBusy)
        assertEquals(188L, closedWhileBusy.stoppingRecordId)
        assertNull(closedWhileBusy.actionMessage)

        viewModel.stopCharging(outlet)
        advanceUntilIdle()
        coVerify(exactly = 1) { repository.stopCharging(188L, any()) }

        gate.complete(Unit)
        advanceUntilIdle()
        val finished = viewModel.state.value
        assertEquals("停止成功", finished.actionMessage)
        assertNull(finished.actionError)
        assertFalse(finished.actionBusy)
        assertNull(finished.stoppingRecordId)
        assertNotNull(finished.pendingAction)
        assertTrue(finished.actionLocked)
        assertTrue(finished.pendingAction!!.accepted)
        assertEquals(ChargingWriteKind.STOP, finished.pendingAction?.kind)
        assertEquals(2, nearbyCalls)
        coVerify(exactly = 1) { repository.stopCharging(188L, any()) }
    }

    @Test
    fun stopFailureAfterClosingSheetKeepsErrorConsumesBusyAndRefreshesNearby() = runTest(dispatcher) {
        val repository = loggedInRepository()
        val gate = CompletableDeferred<Unit>()
        var nearbyCalls = 0
        coEvery { repository.nearby(any(), any(), any()) } coAnswers {
            nearbyCalls++
            ChargingNearbyPage(1, listOf(station))
        }
        val chargingOutlet = availableOutlet.copy(
            availability = OutletAvailability.OCCUPIED,
            recordId = 188L,
            isCurrentUserCharging = true,
        )
        coEvery { repository.loadOutletStatuses(station.id) } returns listOf(chargingOutlet)
        coEvery { repository.stopCharging(188L, any()) } coAnswers {
            gate.await()
            throw ChargingException("插座停止失败")
        }
        val viewModel = ChargingViewModel(repository, mockk<ChargingLocationSource>(relaxed = true))
        advanceUntilIdle()
        viewModel.openStation(station)
        advanceUntilIdle()
        viewModel.stopCharging(viewModel.state.value.outlets.single())
        advanceUntilIdle()

        viewModel.closeStation()
        assertTrue(viewModel.state.value.actionBusy)
        gate.complete(Unit)
        advanceUntilIdle()

        val finished = viewModel.state.value
        assertEquals("插座停止失败", finished.actionError)
        assertNull(finished.actionMessage)
        assertFalse(finished.actionBusy)
        assertNull(finished.stoppingRecordId)
        assertNotNull(finished.pendingAction)
        assertTrue(finished.actionLocked)
        assertFalse(finished.pendingAction!!.accepted)
        assertEquals(2, nearbyCalls)
        coVerify(exactly = 1) { repository.stopCharging(188L, any()) }
    }

    @Test
    fun confirmationRejectsStartWhenPollAlreadyChangedOutletToOccupied() = runTest(dispatcher) {
        val repository = loggedInRepository()
        val occupied = availableOutlet.copy(
            availability = OutletAvailability.OCCUPIED,
            recordId = 42L,
            isCurrentUserCharging = false,
        )
        coEvery { repository.loadOutletStatuses(station.id) } returnsMany listOf(
            listOf(availableOutlet),
            listOf(occupied),
        )
        val viewModel = ChargingViewModel(repository, mockk<ChargingLocationSource>(relaxed = true))
        advanceUntilIdle()
        viewModel.openStation(station)
        advanceUntilIdle()
        viewModel.refreshOutlets()
        advanceUntilIdle()
        assertEquals(occupied, viewModel.state.value.outlets.single())

        // 弹窗仍持有旧的 AVAILABLE 快照；确认只能按编号读取最新状态，不能按旧快照写。
        viewModel.confirmStartCharging(availableOutlet.outletNo)
        advanceUntilIdle()

        assertEquals("该插座当前不是空闲可用状态，请刷新后重试", viewModel.state.value.actionError)
        assertFalse(viewModel.state.value.actionLocked)
        coVerify(exactly = 0) { repository.startCharging(any(), any(), any(), any()) }
    }

    @Test
    fun acceptedStartStaysLockedUntilOnlineOccupiedAndCannotBeResent() = runTest(dispatcher) {
        val repository = loggedInRepository()
        val occupied = availableOutlet.copy(
            availability = OutletAvailability.OCCUPIED,
            recordId = 188L,
            isCurrentUserCharging = true,
        )
        var loads = 0
        coEvery { repository.loadOutletStatuses(station.id) } coAnswers {
            loads++
            if (loads == 2) listOf(availableOutlet) else listOf(if (loads == 1) availableOutlet else occupied)
        }
        coEvery { repository.startCharging(availableOutlet, any(), any(), any()) } returns
            ChargingActionResult(message = "启动成功", recordId = 188L)
        val viewModel = ChargingViewModel(repository, mockk<ChargingLocationSource>(relaxed = true))
        advanceUntilIdle()
        viewModel.openStation(station)
        advanceUntilIdle()
        viewModel.startCharging(availableOutlet)
        advanceUntilIdle()

        val pending = viewModel.state.value
        assertFalse(pending.actionBusy)
        assertTrue(pending.actionLocked)
        assertEquals(ChargingWriteKind.START, pending.pendingAction?.kind)
        assertTrue(pending.pendingAction?.accepted == true)
        viewModel.startCharging(pending.outlets.single())
        advanceUntilIdle()
        coVerify(exactly = 1) { repository.startCharging(any(), any(), any(), any()) }

        viewModel.refreshOutlets()
        advanceUntilIdle()
        val confirmed = viewModel.state.value
        assertNull(confirmed.pendingAction)
        assertFalse(confirmed.actionLocked)
        assertEquals(OutletAvailability.OCCUPIED, confirmed.outlets.single().availability)
    }

    @Test
    fun acceptedStopStaysLockedWhileSameOrderRemainsAndReleasesOnDifferentOrder() = runTest(dispatcher) {
        val repository = loggedInRepository()
        val charging = availableOutlet.copy(
            availability = OutletAvailability.OCCUPIED,
            recordId = 188L,
            isCurrentUserCharging = true,
        )
        val nextOrder = charging.copy(recordId = 999L, isCurrentUserCharging = false)
        var loads = 0
        coEvery { repository.loadOutletStatuses(station.id) } coAnswers {
            loads++
            listOf(if (loads >= 3) nextOrder else charging)
        }
        coEvery { repository.stopCharging(188L, any()) } returns
            ChargingActionResult(message = "停止成功", recordId = 188L)
        val viewModel = ChargingViewModel(repository, mockk<ChargingLocationSource>(relaxed = true))
        advanceUntilIdle()
        viewModel.openStation(station)
        advanceUntilIdle()
        viewModel.stopCharging(charging)
        advanceUntilIdle()

        val pending = viewModel.state.value
        assertFalse(pending.actionBusy)
        assertTrue(pending.actionLocked)
        assertEquals(ChargingWriteKind.STOP, pending.pendingAction?.kind)
        viewModel.stopCharging(pending.outlets.single())
        advanceUntilIdle()
        coVerify(exactly = 1) { repository.stopCharging(188L, any()) }

        viewModel.refreshOutlets()
        advanceUntilIdle()
        val confirmed = viewModel.state.value
        assertNull(confirmed.pendingAction)
        assertFalse(confirmed.actionLocked)
        assertEquals(999L, confirmed.outlets.single().recordId)
    }

    @Test
    fun returningFromOfficialRechargeForcesBalanceRefreshInsideFreshnessWindow() = runTest(dispatcher) {
        val repository = loggedInRepository()
        val viewModel = ChargingViewModel(repository, mockk<ChargingLocationSource>(relaxed = true))
        advanceUntilIdle()
        coVerify(exactly = 1) { repository.refreshAccount() }

        viewModel.refreshIfStale()
        advanceUntilIdle()
        coVerify(exactly = 1) { repository.refreshAccount() }

        viewModel.onRechargeOpened()
        viewModel.refreshIfStale()
        advanceUntilIdle()
        coVerify(exactly = 2) { repository.refreshAccount() }
        assertNotNull(viewModel.state.value.accountUpdatedAt)
    }

    @Test
    fun logoutImmediatelyClearsOutletsSoStaleCurrentUserRowCannotBeStopped() = runTest(dispatcher) {
        val repository = loggedInRepository()
        every { repository.clearSession() } returns Unit
        val chargingOutlet = availableOutlet.copy(
            availability = OutletAvailability.OCCUPIED,
            recordId = 188L,
            isCurrentUserCharging = true,
        )
        var loads = 0
        coEvery { repository.loadOutletStatuses(station.id) } coAnswers {
            loads++
            if (loads == 1) listOf(chargingOutlet) else throw ChargingException("网络超时")
        }
        val viewModel = ChargingViewModel(repository, mockk<ChargingLocationSource>(relaxed = true))
        advanceUntilIdle()
        viewModel.openStation(station)
        advanceUntilIdle()
        assertEquals(1, viewModel.state.value.outlets.size)
        assertTrue(viewModel.state.value.outlets.single().isCurrentUserCharging)

        // 退出后即使重拉插座失败，也必须立即清空旧账号的插座列表。
        viewModel.logout()
        assertTrue(viewModel.state.value.outlets.isEmpty())
        advanceUntilIdle()
        assertTrue(viewModel.state.value.outlets.isEmpty())
    }

    @Test
    fun stuckAcceptedPendingActionCanBeManuallyUnlockedAfterRecheck() = runTest(dispatcher) {
        val repository = loggedInRepository()
        coEvery { repository.loadOutletStatuses(station.id) } returns listOf(availableOutlet)
        coEvery { repository.startCharging(availableOutlet, any(), any(), any()) } returns
            ChargingActionResult(message = "启动成功", recordId = 188L)
        val viewModel = ChargingViewModel(repository, mockk<ChargingLocationSource>(relaxed = true))
        advanceUntilIdle()
        viewModel.openStation(station)
        advanceUntilIdle()
        viewModel.startCharging(availableOutlet)
        advanceUntilIdle()

        assertNotNull(viewModel.state.value.pendingAction)
        assertFalse(viewModel.state.value.pendingAction!!.canUnlockManually())

        // 主动查询结果后插座依然空闲（例如硬件未吸合），应允许用户手动解锁，不永久死锁。
        viewModel.recheckPendingAction()
        advanceUntilIdle()
        assertNotNull(viewModel.state.value.pendingAction)
        assertTrue(viewModel.state.value.pendingAction!!.canUnlockManually())

        viewModel.dismissPendingActionManually()
        advanceUntilIdle()
        assertNull(viewModel.state.value.pendingAction)
        assertFalse(viewModel.state.value.actionLocked)
    }

    private companion object {
        const val MOBILE = "13800138000"
    }
}
