package com.japt.pocket.v2.data.bpm

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 非幂等提交的响应分类回归：明确成功/业务拒绝保持原流程，
 * 5xx、HTML、非 JSON、空响应和业务状态不明必须进入“待确认”，不能提示稍后重试。
 */
class BpmWriteOutcomePolicyTest {

    private val json = Json

    private fun classify(
        code: Int,
        body: String,
        success: Boolean,
        explicitFailure: Boolean = BpmWriteOutcomePolicy.hasExplicitFailureSignal(body, json),
        transportUncertain: Boolean = false,
    ) = BpmWriteOutcomePolicy.classify(
        httpCode = code,
        rawBody = body,
        json = json,
        parsedSuccess = success,
        explicitFailure = explicitFailure,
        transportUncertain = transportUncertain,
    )

    @Test
    fun http200ParsedSuccess_isConfirmedSuccess() {
        val body = """{"meta":{"success":true,"message":"ok"},"data":{"id":"1"}}"""
        assertEquals(BpmSubmitOutcome.SUCCESS, classify(200, body, success = true))
    }

    @Test
    fun http200ExplicitBusinessFailure_staysExplicitRejection() {
        val body = """{"meta":{"success":false,"message":"申请时间与已有记录冲突"}}"""
        assertTrue(BpmWriteOutcomePolicy.hasExplicitFailureSignal(body, json))
        assertEquals(BpmSubmitOutcome.REJECTED, classify(200, body, success = false))
    }

    @Test
    fun http200NonZeroBusinessCode_isExplicitRejection() {
        val body = """{"code":1007,"msg":"当前不在申请时间窗口"}"""
        assertTrue(BpmWriteOutcomePolicy.hasExplicitFailureSignal(body, json))
        assertEquals(BpmSubmitOutcome.REJECTED, classify(200, body, success = false))
    }

    @Test
    fun http400JsonBusinessError_isExplicitRejection() {
        val body = """{"success":false,"message":"必填项缺失"}"""
        assertEquals(BpmSubmitOutcome.REJECTED, classify(400, body, success = false))
    }

    @Test
    fun http408Timeout_isUncertainEvenWithJson() {
        val body = """{"success":false,"message":"request timeout"}"""
        assertEquals(BpmSubmitOutcome.RESULT_UNCONFIRMED, classify(408, body, success = false, explicitFailure = true))
    }

    @Test
    fun http500EvenWithJson_isUncertainAndNotBusinessRejection() {
        val body = """{"meta":{"success":false,"message":"内部错误"},"code":500}"""
        assertEquals(BpmSubmitOutcome.RESULT_UNCONFIRMED, classify(500, body, success = false, explicitFailure = true))
    }

    @Test
    fun http502HtmlGatewayPage_isUncertain() {
        val body = "<!DOCTYPE html><html><body>502 Bad Gateway</body></html>"
        assertEquals(BpmSubmitOutcome.RESULT_UNCONFIRMED, classify(502, body, success = false))
    }

    @Test
    fun http200HtmlLoginOrGatewayPage_isUncertain() {
        val body = "<html><body>统一身份认证 password username</body></html>"
        assertEquals(BpmSubmitOutcome.RESULT_UNCONFIRMED, classify(200, body, success = false))
    }

    @Test
    fun http200NonJsonOrTruncatedJson_isUncertain() {
        assertEquals(
            BpmSubmitOutcome.RESULT_UNCONFIRMED,
            classify(200, """{"success":true,"data":""", success = false),
        )
        assertEquals(BpmSubmitOutcome.RESULT_UNCONFIRMED, classify(200, "plain text ok", success = false))
    }

    @Test
    fun http200EmptyJsonOrNoExplicitBusinessState_isUncertain() {
        assertEquals(BpmSubmitOutcome.RESULT_UNCONFIRMED, classify(200, "{}", success = false))
        assertEquals(BpmSubmitOutcome.RESULT_UNCONFIRMED, classify(200, """{"message":"处理中"}""", success = false))
    }

    @Test
    fun unknownNonNumericCodeOrBoolean_isNotTreatedAsExplicitFailure() {
        assertFalse(BpmWriteOutcomePolicy.hasExplicitFailureSignal("""{"code":"E_TEMPORARY"}""", json))
        assertFalse(BpmWriteOutcomePolicy.hasExplicitFailureSignal("""{"success":"maybe"}""", json))
        assertEquals(
            BpmSubmitOutcome.RESULT_UNCONFIRMED,
            classify(200, """{"code":"E_TEMPORARY"}""", success = false),
        )
    }

    @Test
    fun transportInterruption_isAlwaysUncertain() {
        assertEquals(
            BpmSubmitOutcome.RESULT_UNCONFIRMED,
            classify(200, """{"success":true}""", success = true, transportUncertain = true),
        )
    }

    @Test
    fun onlyExplicitAuthRejectionCanAutoReplay_nonIdempotentWrite() {
        assertTrue(BpmWriteOutcomePolicy.canReplayAfterAuthRejection(401))
        assertTrue(BpmWriteOutcomePolicy.canReplayAfterAuthRejection(403))
        assertFalse(BpmWriteOutcomePolicy.canReplayAfterAuthRejection(302))
        assertFalse(BpmWriteOutcomePolicy.canReplayAfterAuthRejection(500))
    }

    @Test
    fun unconfirmedMessageTellsUserToCheckBeforeResubmitting() {
        assertTrue(BPM_SUBMIT_UNCONFIRMED_MESSAGE.contains("提交结果待确认"))
        assertTrue(BPM_SUBMIT_UNCONFIRMED_MESSAGE.contains("我的申请"))
        assertTrue(BPM_SUBMIT_UNCONFIRMED_MESSAGE.contains("勿重复提交"))
    }
}
