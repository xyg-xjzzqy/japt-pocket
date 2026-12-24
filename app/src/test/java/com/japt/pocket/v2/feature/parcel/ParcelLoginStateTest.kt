package com.japt.pocket.v2.feature.parcel

import com.aggapp.core.model.Platform
import com.aggapp.platform.sf.SfAdapter
import com.japt.pocket.v2.feature.parcel.auth.ParcelLoginViewModel
import com.japt.pocket.v2.feature.parcel.data.PlatformRegistry
import com.japt.pocket.v2.feature.parcel.data.SessionRepository
import io.mockk.every
import io.mockk.mockk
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
}
