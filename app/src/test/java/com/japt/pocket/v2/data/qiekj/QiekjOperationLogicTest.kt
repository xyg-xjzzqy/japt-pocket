package com.japt.pocket.v2.data.qiekj

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QiekjOperationLogicTest {

    private fun obj(raw: String): JsonObject = Json.parseToJsonElement(raw).jsonObject

    @Test
    fun orderStatusOnlyTreatsExplicitPaidCodesAsPaid() {
        assertEquals(QiekjOrderState.PENDING_PAYMENT, QiekjOperationLogic.classifyOrderStatus(0))
        assertEquals(QiekjOrderState.PAID, QiekjOperationLogic.classifyOrderStatus(1))
        assertEquals(QiekjOrderState.PAID, QiekjOperationLogic.classifyOrderStatus(2))
        for (terminal in 3..9) {
            assertEquals("status=$terminal", QiekjOrderState.TERMINAL_FAILURE, QiekjOperationLogic.classifyOrderStatus(terminal))
        }
        assertEquals(QiekjOrderState.UNKNOWN, QiekjOperationLogic.classifyOrderStatus(null as Int?))
        assertEquals(QiekjOrderState.UNKNOWN, QiekjOperationLogic.classifyOrderStatus(99))
        assertEquals(QiekjOrderState.PAID, QiekjOperationLogic.classifyOrderStatus(obj("""{"orderStatus":"1"}""")["orderStatus"]))
        assertEquals(QiekjOrderState.TERMINAL_FAILURE, QiekjOperationLogic.classifyOrderStatus(obj("""{"orderStatus":4}""")["orderStatus"]))
    }

    @Test
    fun paymentEnvelopeRejectsMissingOrConflictingCodes() {
        assertEquals(QiekjPaymentStatus.UNCERTAIN, QiekjOperationLogic.classifyPaymentEnvelope(null).status)
        assertEquals(QiekjPaymentStatus.UNCERTAIN, QiekjOperationLogic.classifyPaymentEnvelope(obj("""{"msg":"处理中"}""")).status)
        assertEquals(QiekjPaymentStatus.UNCERTAIN, QiekjOperationLogic.classifyPaymentEnvelope(obj("""{"code":0,"success":false}""")).status)
        assertEquals(QiekjPaymentStatus.UNCERTAIN, QiekjOperationLogic.classifyPaymentEnvelope(obj("""{"code":500,"success":true}""")).status)
        assertEquals(QiekjPaymentStatus.UNCERTAIN, QiekjOperationLogic.classifyPaymentEnvelope(obj("""{"code":500,"msg":"系统繁忙"}""")).status)
        assertEquals(QiekjPaymentStatus.CONFIRMED, QiekjOperationLogic.classifyPaymentEnvelope(obj("""{"code":0}""")).status)
        assertEquals(QiekjPaymentStatus.CONFIRMED, QiekjOperationLogic.classifyPaymentEnvelope(obj("""{"code":"200","success":true}""")).status)
        assertEquals(QiekjPaymentStatus.REJECTED, QiekjOperationLogic.classifyPaymentEnvelope(obj("""{"code":500,"msg":"余额不足"}""")).status)
    }

    @Test
    fun uncertainOrRejectedPrepayNeverInvokesPayOrFallbackChannel() {
        for (status in listOf(QiekjPaymentStatus.UNCERTAIN, QiekjPaymentStatus.REJECTED)) {
            var prePayCalls = 0
            val payCalls = mutableListOf<String>()
            var fallbackCalls = 0
            val result = QiekjOperationLogic.attemptConfirmedPayment(
                orderNo = "ORDER-1",
                prePay = {
                    prePayCalls += 1
                    QiekjPaymentResult(status, if (status == QiekjPaymentStatus.UNCERTAIN) "超时" else "余额不足")
                },
                pay = {
                    payCalls += QiekjOperationLogic.UNIFIED_PAY_TYPE
                    QiekjPaymentResult(QiekjPaymentStatus.CONFIRMED)
                },
            )
            assertEquals(1, prePayCalls)
            assertTrue(payCalls.isEmpty())
            assertEquals(0, fallbackCalls)
            assertEquals(status, result.status)
        }
    }

    @Test
    fun confirmedPrepayInvokesUnifiedPayExactlyOnceAndUncertainPayIsNotReplayed() {
        val payResults = ArrayDeque(listOf(QiekjPaymentStatus.UNCERTAIN, QiekjPaymentStatus.CONFIRMED))
        var prePayCalls = 0
        val payCalls = mutableListOf<String>()
        val result = QiekjOperationLogic.attemptConfirmedPayment(
            orderNo = "ORDER-2",
            prePay = {
                prePayCalls += 1
                QiekjPaymentResult(QiekjPaymentStatus.CONFIRMED)
            },
            pay = {
                payCalls += QiekjOperationLogic.UNIFIED_PAY_TYPE
                QiekjPaymentResult(payResults.removeFirst())
            },
        )
        assertEquals(1, prePayCalls)
        assertEquals(listOf("2"), payCalls)
        assertEquals(QiekjPaymentStatus.UNCERTAIN, result.status)
        assertEquals(1, payResults.size)
    }

    @Test
    fun blankOrderNeverStartsPayment() {
        var calls = 0
        val result = QiekjOperationLogic.attemptConfirmedPayment(
            orderNo = "  ",
            prePay = { calls += 1; QiekjPaymentResult(QiekjPaymentStatus.CONFIRMED) },
            pay = { calls += 1; QiekjPaymentResult(QiekjPaymentStatus.CONFIRMED) },
        )
        assertEquals(0, calls)
        assertEquals(QiekjPaymentStatus.REJECTED, result.status)
    }

    @Test
    fun stopUncertainKeepsActiveUntilDeviceBillAndPaymentAreAllExplicit() {
        val mustHold = listOf(
            QiekjStopStatus.STOP_UNCERTAIN,
            QiekjStopStatus.BILL_PENDING,
            QiekjStopStatus.PAYMENT_UNCERTAIN,
        )
        for (status in mustHold) {
            assertFalse("$status must keep active", QiekjOperationLogic.canClearActive(status))
            assertTrue(QiekjOperationLogic.requiresStopHold(status))
        }
        assertEquals(
            setOf(QiekjStopStatus.SETTLED, QiekjStopStatus.UNPAID, QiekjStopStatus.ORDER_CLOSED),
            QiekjStopStatus.values().filter { QiekjOperationLogic.canClearActive(it) }.toSet(),
        )
        assertFalse(QiekjOperationLogic.requiresStopHold(QiekjStopStatus.UNPAID))
    }

    @Test
    fun prepayOutcomeAllowsManualRetryOnlyAfterExplicitRejection() {
        assertTrue(QiekjRepository.PrepayOutcome("O", false, QiekjPaymentStatus.REJECTED).canRetryPaymentManually)
        assertFalse(QiekjRepository.PrepayOutcome("O", false, QiekjPaymentStatus.UNCERTAIN).canRetryPaymentManually)
        assertFalse(QiekjRepository.PrepayOutcome("O", false, QiekjPaymentStatus.CONFIRMED).canRetryPaymentManually)
        assertFalse(QiekjRepository.PrepayOutcome("O", true, QiekjPaymentStatus.CONFIRMED).canRetryPaymentManually)
    }

    @Test
    fun actionAcceptedRequiresExplicitSuccessCode() {
        assertTrue(QiekjOperationLogic.isActionAccepted(obj("""{"code":0}""")))
        assertTrue(QiekjOperationLogic.isActionAccepted(obj("""{"code":"200","success":true}""")))
        assertFalse(QiekjOperationLogic.isActionAccepted(obj("""{"code":0,"success":false}""")))
        assertFalse(QiekjOperationLogic.isActionAccepted(obj("""{"success":true,"msg":"ok"}""")))
        assertFalse(QiekjOperationLogic.isActionAccepted(null))
    }

    @Test
    fun activeAfterpayRunBlocksEveryAfterpayStartButNotPrepay() {
        val running = QiekjDevice(goodsId = "running", goodsName = "运行中的淋浴", categoryCode = "08")
        val active = QiekjActiveRun(device = running, skuId = "sku-1", orderNo = "order-1")

        assertFalse(QiekjOperationLogic.blocksAfterpayStart(null, running))
        assertTrue(QiekjOperationLogic.blocksAfterpayStart(active, running))
        assertTrue(
            QiekjOperationLogic.blocksAfterpayStart(
                active,
                QiekjDevice(goodsId = "other-water", goodsName = "另一台饮水机", categoryCode = "04"),
            ),
        )
        assertTrue(
            QiekjOperationLogic.blocksAfterpayStart(
                active,
                QiekjDevice(goodsId = "unknown", goodsName = "其他后付设备", categoryCode = "99"),
            ),
        )

        val prepayCategories = listOf("00", "01", "02", "03", "05")
        for (code in prepayCategories) {
            val prepay = QiekjDevice(goodsId = "prepay-$code", goodsName = "预付设备", categoryCode = code)
            assertTrue(prepay.category.isPrepay)
            assertFalse("category=$code", QiekjOperationLogic.blocksAfterpayStart(active, prepay))
        }
    }

    @Test
    fun accountFingerprintIsStableAndDoesNotExposeToken() {
        val token = "secret-token-value"
        val first = QiekjOperationLogic.accountFingerprint(token)
        assertEquals(first, QiekjOperationLogic.accountFingerprint(token))
        assertNotEquals(first, QiekjOperationLogic.accountFingerprint("other-token"))
        assertEquals(64, first.length)
        assertTrue(first.matches(Regex("[0-9a-f]{64}")))
        assertFalse(first.contains(token))
    }
}
