package com.japt.pocket.v2.feature.parcel

import com.aggapp.core.model.Credential
import com.aggapp.core.model.Platform
import com.aggapp.platform.pdd.PddQrClient
import com.aggapp.platform.sf.SfAdapter
import com.aggapp.platform.taobao.TaobaoAdapter
import com.japt.pocket.v2.feature.parcel.auth.ParcelLoginViewModel
import com.japt.pocket.v2.feature.parcel.data.PlatformRegistry
import com.japt.pocket.v2.feature.parcel.data.SessionRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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

/**
 * 顺丰短信登录状态机回归：原生极验窗口是盖在表单上的模态层，
 * 打开/成功/取消都不能重建表单或丢掉手机号。仅使用 mock，不访问网络也不发送短信。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ParcelLoginStateTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createVm(): Pair<ParcelLoginViewModel, SfAdapter> {
        val sf = mockk<SfAdapter>(relaxed = true)
        val registry = mockk<PlatformRegistry>(relaxed = true)
        every { registry.adapters } returns mapOf(Platform.SF to sf)
        every { registry.qrClient } returns mockk(relaxed = true)
        val session = mockk<SessionRepository>(relaxed = true)
        every { session.loginStates } returns MutableStateFlow(emptyMap())
        return ParcelLoginViewModel(registry, session) to sf
    }

    @Test
    fun sfPhone_preservedAcrossCaptchaOpenDismissAndSuccess_invalidatedWhenEdited() = runTest(dispatcher) {
        val (vm, _) = createVm()
        advanceUntilIdle()
        vm.openLogin(Platform.SF)
        vm.sfUpdatePhone("138 0013 8000")
        vm.sfStartCaptcha(vm.state.value.sfPhoneInput)
        advanceUntilIdle()

        assertTrue(vm.state.value.sfGeetestOpen)
        assertEquals("13800138000", vm.state.value.sfPhoneInput)

        vm.sfDismissCaptcha()
        assertFalse(vm.state.value.sfGeetestOpen)
        assertEquals("关闭验证后手机号不能丢", "13800138000", vm.state.value.sfPhoneInput)

        vm.sfStartCaptcha(vm.state.value.sfPhoneInput)
        vm.sfOnCaptchaResult(
            """{"lot_number":"lot","captcha_output":"output","pass_token":"token","gen_time":"123"}""",
        )
        advanceUntilIdle()
        assertFalse(vm.state.value.busy)
        assertFalse(vm.state.value.sfGeetestOpen)
        assertTrue(vm.state.value.sfSmsSent)
        assertEquals("验证通过后手机号必须保留在表单中", "13800138000", vm.state.value.sfPhoneInput)

        vm.sfUpdatePhone("13900139000")
        assertEquals("13900139000", vm.state.value.sfPhoneInput)
        assertFalse("修改号码后必须作废旧验证码，要求重新验证", vm.state.value.sfSmsSent)
    }

    @Test
    fun pddTwoQuestionQuiz_advancingToSecondQuestionDoesNotShowWrongAnswerError() = runTest(dispatcher) {
        val qrClient = mockk<PddQrClient>()
        val registry = mockk<PlatformRegistry>(relaxed = true)
        every { registry.adapters } returns emptyMap()
        every { registry.qrClient } returns qrClient
        val session = mockk<SessionRepository>(relaxed = true)
        every { session.loginStates } returns MutableStateFlow(emptyMap())

        val q1 = PddQrClient.QuizQuestion(
            questionId = 101,
            desc = "问题一：您最近购买过哪类商品？",
            style = "TEXT",
            options = mapOf("A" to "数码", "B" to "图书"),
            correctAnswerCnt = 1,
            questionOrder = 1,
        )
        val q2 = PddQrClient.QuizQuestion(
            questionId = 102,
            desc = "问题二：您常用的收货城市是？",
            style = "TEXT",
            options = mapOf("A" to "吉安", "B" to "北京"),
            correctAnswerCnt = 1,
            questionOrder = 2,
        )
        val okCred = Credential(Platform.PDD, "pdd_token_ok", emptyMap(), 1234L)

        coEvery { qrClient.genQr() } returns PddQrClient.QrInfo("sec_key", "https://mobile.yangkeduo.com/qr")
        coEvery { qrClient.checkQr("sec_key") } returns PddQrClient.CheckResult.Ticket("ticket_1")
        coEvery { qrClient.authTicket("ticket_1", "sec_key", null, null) } returns
            PddQrClient.AuthResult.NeedVerify("vat_1")
        coEvery { qrClient.vcPreCk("vat_1") } returns PddQrClient.PreCk(1234L, "salt_1")
        coEvery { qrClient.obtainCaptcha("vat_1", "salt_1") } returns 101
        coEvery { qrClient.challengeCaptcha("vat_1", "salt_1") } returnsMany listOf(q1, q2)
        coEvery { qrClient.challengeVerifyDetailed("vat_1", "salt_1", 101, listOf("A"), 1) } returns
            PddQrClient.ChallengeVerifyResult(code = 3002, message = "")
        coEvery { qrClient.challengeVerifyDetailed("vat_1", "salt_1", 102, listOf("A"), 2) } returns
            PddQrClient.ChallengeVerifyResult(code = 0, message = "")
        coEvery { qrClient.authTicket("ticket_1", "sec_key", "vat_1", 1) } returns
            PddQrClient.AuthResult.Ok(okCred)

        val vm = ParcelLoginViewModel(registry, session)
        advanceUntilIdle()
        vm.openLogin(Platform.PDD)
        advanceUntilIdle()

        assertEquals(101, vm.state.value.pddQuiz?.questionId)
        vm.pddAnswerQuiz(listOf("A"))
        advanceUntilIdle()

        assertEquals(102, vm.state.value.pddQuiz?.questionId)
        assertFalse("第 1 题通过进入第 2 题不应标红报错", vm.state.value.pddQuizMsgIsError)
        assertTrue(
            "应提示继续回答第 2 题而非答错",
            vm.state.value.pddQuizMsg.orEmpty().contains("第 2 题"),
        )

        vm.pddAnswerQuiz(listOf("A"))
        advanceUntilIdle()
        verify { session.upsert(okCred) }
        assertEquals("拼多多登录成功", vm.state.value.message)
    }

    @Test
    fun pddQuiz_explicitWrongMessageMarksErrorState() = runTest(dispatcher) {
        val qrClient = mockk<PddQrClient>()
        val registry = mockk<PlatformRegistry>(relaxed = true)
        every { registry.adapters } returns emptyMap()
        every { registry.qrClient } returns qrClient
        val session = mockk<SessionRepository>(relaxed = true)
        every { session.loginStates } returns MutableStateFlow(emptyMap())

        val q1 = PddQrClient.QuizQuestion(101, "题1", "TEXT", mapOf("A" to "甲", "B" to "乙"), 1, 1)
        val qRetry = PddQrClient.QuizQuestion(103, "题1重出", "TEXT", mapOf("A" to "丙", "B" to "丁"), 1, 1)

        coEvery { qrClient.genQr() } returns PddQrClient.QrInfo("sec_key", "qr")
        coEvery { qrClient.checkQr("sec_key") } returns PddQrClient.CheckResult.Ticket("t1")
        coEvery { qrClient.authTicket("t1", "sec_key", null, null) } returns PddQrClient.AuthResult.NeedVerify("v1")
        coEvery { qrClient.vcPreCk("v1") } returns PddQrClient.PreCk(1L, "s1")
        coEvery { qrClient.obtainCaptcha("v1", "s1") } returns 101
        coEvery { qrClient.challengeCaptcha("v1", "s1") } returnsMany listOf(q1, qRetry)
        coEvery { qrClient.challengeVerifyDetailed("v1", "s1", 101, listOf("B"), 1) } returns
            PddQrClient.ChallengeVerifyResult(code = 3002, message = "答案不正确")

        val vm = ParcelLoginViewModel(registry, session)
        advanceUntilIdle()
        vm.openLogin(Platform.PDD)
        advanceUntilIdle()
        vm.pddAnswerQuiz(listOf("B"))
        advanceUntilIdle()

        assertTrue(vm.state.value.pddQuizMsgIsError)
        assertTrue(vm.state.value.pddQuizMsg.orEmpty().contains("答案不正确"))
    }

    @Test
    fun taobaoLoginFailure_keepsInlineErrorAndPhone_andWebFallbackSucceeds() = runTest(dispatcher) {
        val tb = mockk<TaobaoAdapter>(relaxed = true)
        every { tb.loginUrl() } returns "https://login.m.taobao.com/login.htm"
        coEvery { tb.sendSmsCode("13800138000") } returns Unit
        coEvery { tb.smsLogin("13800138000", "123456") } throws IllegalStateException("验证码校验失败")
        val webCred = Credential(Platform.TAOBAO, "cookie2=c2; unb=u1", mapOf("unb" to "u1"), 99L)
        coEvery { tb.completeRiskCheck("cookie2=c2; unb=u1") } returns webCred

        val registry = mockk<PlatformRegistry>(relaxed = true)
        every { registry.adapters } returns mapOf(Platform.TAOBAO to tb)
        every { registry.qrClient } returns mockk(relaxed = true)
        val session = mockk<SessionRepository>(relaxed = true)
        every { session.loginStates } returns MutableStateFlow(emptyMap())

        val vm = ParcelLoginViewModel(registry, session)
        advanceUntilIdle()
        vm.openLogin(Platform.TAOBAO)
        vm.tbUpdatePhone("13800138000")
        vm.sendTaobaoSms("13800138000")
        advanceUntilIdle()

        assertTrue(vm.state.value.smsSent)
        vm.loginTaobao("123456")
        advanceUntilIdle()

        assertEquals(Platform.TAOBAO, vm.state.value.activePlatform)
        assertEquals("13800138000", vm.state.value.tbPhoneInput)
        assertTrue("失败消息应保留为弹窗内联错误", vm.state.value.messageIsError)
        assertTrue(vm.state.value.message.orEmpty().contains("登录失败"))

        vm.openTaobaoWebLogin()
        assertEquals("https://login.m.taobao.com/login.htm", vm.state.value.tbRiskUrl)
        vm.tbRiskCheckPassed("cookie2=c2; unb=u1")
        advanceUntilIdle()

        coVerify { tb.completeRiskCheck("cookie2=c2; unb=u1") }
        verify { session.upsert(webCred) }
        assertEquals(null, vm.state.value.activePlatform)
        assertEquals("淘宝登录成功", vm.state.value.message)
    }
}
