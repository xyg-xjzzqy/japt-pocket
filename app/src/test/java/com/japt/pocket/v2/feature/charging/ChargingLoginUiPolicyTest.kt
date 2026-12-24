package com.japt.pocket.v2.feature.charging

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChargingLoginUiPolicyTest {
    @Test
    fun awaitingSliderOffersRefreshButSuccessfulVerificationHidesIt() {
        assertTrue(canRefreshChargingCaptcha(ChargingLoginState(sliderVerified = false)))
        assertTrue(
            canRefreshChargingCaptcha(
                ChargingLoginState(sliderVerified = false, captchaError = "图形加载失败"),
            ),
        )
        assertFalse(
            canRefreshChargingCaptcha(
                ChargingLoginState(sliderVerified = true, sliderToken = "slider-token"),
            ),
        )
        assertFalse(canRefreshChargingCaptcha(ChargingLoginState(captchaLoading = true)))
        assertFalse(canRefreshChargingCaptcha(ChargingLoginState(sliderVerifying = true)))
    }

    @Test
    fun failedSmsWithRetainedTicketOffersManualRecoveryWithoutAutomaticRefresh() {
        val failed = ChargingLoginState(
            sliderVerified = true,
            sliderToken = "retained-token",
            smsError = "短信请求失败",
        )
        assertTrue(canRefreshChargingCaptcha(failed))
        // 发送成功后旧票据已消费，不再显示换图，也不再要求重复滑块验证。
        assertFalse(
            canRefreshChargingCaptcha(
                failed.copy(sliderToken = null, smsError = null, smsMessage = "短信已发送"),
            ),
        )
    }
}
