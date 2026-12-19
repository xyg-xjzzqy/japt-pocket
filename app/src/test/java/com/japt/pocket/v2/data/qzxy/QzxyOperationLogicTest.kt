package com.japt.pocket.v2.data.qzxy

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QzxyOperationLogicTest {

    private fun obj(raw: String): JsonObject = Json.parseToJsonElement(raw).jsonObject

    @Test
    fun bleUploadOnlyAcceptsExplicitSuccessWithAcceptableErrorCode() {
        for (raw in listOf(
            """{"success":true}""",
            """{"success":true,"errorCode":0}""",
            """{"success":true,"errorCode":"0"}""",
            """{"success":true,"errorCode":206}""",
            """{"success":true,"errorCode":209}""",
        )) {
            assertEquals(raw, QzxyBleUploadStatus.ACCEPTED, classifyQzxyBleUpload(obj(raw)).status)
        }
    }

    @Test
    fun bleUploadNeverTreatsSuccessFalseAsAcceptedEvenWithOkCode() {
        for (raw in listOf(
            """{"success":false,"errorCode":0}""",
            """{"success":false,"errorCode":206}""",
            """{"success":false,"errorCode":209}""",
            """{"success":false,"errorCode":500,"errorMessage":"重复流水"}""",
        )) {
            assertEquals(raw, QzxyBleUploadStatus.REJECTED, classifyQzxyBleUpload(obj(raw)).status)
        }
    }

    @Test
    fun bleUploadMissingSuccessIsUncertainAndNeverAccepted() {
        for (raw in listOf(
            """{"errorCode":0}""",
            """{"errorCode":206}""",
            """{"errorCode":209}""",
            """{}""",
        )) {
            assertEquals(raw, QzxyBleUploadStatus.UNCERTAIN, classifyQzxyBleUpload(obj(raw)).status)
        }
    }

    @Test
    fun bleUploadRejectsSignatureAndUnknownServerError() {
        val signature = classifyQzxyBleUpload(obj("""{"success":true,"errorCode":170}"""))
        assertEquals(QzxyBleUploadStatus.SIGNATURE_REJECTED, signature.status)
        assertTrue(signature.message.contains("170"))
        val rejected = classifyQzxyBleUpload(obj("""{"success":true,"errorCode":500,"errorMessage":"服务器异常"}"""))
        assertEquals(QzxyBleUploadStatus.REJECTED, rejected.status)
        assertTrue(rejected.message.contains("500"))
        assertTrue(rejected.message.contains("未清理"))
    }

    @Test
    fun cloudDeviceIdleRequiresExplicitSuccessfulQueryWithoutCurrentOrder() {
        assertFalse(isQzxyCloudDeviceIdle(null, "O1"))
        assertFalse(isQzxyCloudDeviceIdle(obj("""{"data":{"orderNo":""}}"""), "O1"))
        assertFalse(isQzxyCloudDeviceIdle(obj("""{"success":false,"data":{"orderNo":""}}"""), "O1"))
        assertFalse(isQzxyCloudDeviceIdle(obj("""{"success":true,"data":{"orderNo":"O1"}}"""), "O1"))
        assertFalse(isQzxyCloudDeviceIdle(obj("""{"success":true,"data":{"orderNo":""}}"""), ""))
        assertTrue(isQzxyCloudDeviceIdle(obj("""{"success":true,"data":{"orderNo":"OTHER"}}"""), "O1"))
        assertTrue(isQzxyCloudDeviceIdle(obj("""{"success":true,"data":{"orderNo":""}}"""), "O1"))
        assertTrue(isQzxyCloudDeviceIdle(obj("""{"success":true,"data":{}}"""), "O1"))
        assertTrue(isQzxyCloudDeviceIdle(obj("""{"success":true}"""), "O1"))
    }

    @Test
    fun lateAckFromPreviousOperationIsDiscardedAtBoundary() {
        val gate = QzxyBleReplyGate()
        val previous = gate.beginOperation()
        assertTrue(gate.markWriteComplete(previous))
        assertTrue(gate.offer(0x10, byteArrayOf(1)))

        // 上一次调用结束或新调用开始：旧 ACK 仍迟到，也不能进入新操作的等待队列。
        gate.endOperation(previous)
        assertFalse(gate.offer(0x10, byteArrayOf(2)))
        val current = gate.beginOperation()
        assertTrue(current > previous)
        assertFalse(gate.offer(0x10, byteArrayOf(3)))
        assertNull(gate.poll(current, 0x10))
        assertTrue(gate.markWriteComplete(current))
        assertTrue(gate.offer(0x10, byteArrayOf(4)))
        assertArrayEquals(byteArrayOf(4), gate.poll(current, 0x10))
        assertNull(gate.poll(previous, 0x10))
        gate.endOperation(current)
    }

    @Test
    fun ackArrivingBeforeWriteCompletesCannotSatisfyCurrentRequest() {
        val gate = QzxyBleReplyGate()
        val generation = gate.beginOperation()
        assertFalse(gate.offer(0x20, byteArrayOf(9)))
        assertTrue(gate.markWriteComplete(generation))
        assertTrue(gate.offer(0x20, byteArrayOf(7)))
        assertNull("wrong command must not consume an ACK", gate.poll(generation, 0x21))
        val payload = gate.poll(generation, 0x20)
        assertNotNull(payload)
        assertArrayEquals(byteArrayOf(7), payload)
        assertNull(gate.poll(generation, 0x20))
        gate.endOperation(generation)
    }

    @Test
    fun disconnectInvalidatesInFlightGenerationAndCannotBeReopened() {
        val gate = QzxyBleReplyGate()
        val generation = gate.beginOperation()
        assertTrue(gate.markWriteComplete(generation))
        assertTrue(gate.offer(0x30, byteArrayOf(5)))
        gate.reset()
        assertFalse(gate.isActive(generation))
        assertFalse(gate.markWriteComplete(generation))
        assertFalse(gate.offer(0x30, byteArrayOf(6)))
        assertNull(gate.poll(generation, 0x30))
        val next = gate.beginOperation()
        assertTrue(next > generation)
        assertFalse(gate.isActive(generation))
        assertTrue(gate.markWriteComplete(next))
    }

    @Test
    fun degradedBleCleanupRequiresWriteBackAckAndConfirmedIdleState() {
        // 写回失败/超时即使查询偶发 state=0 也不能降级当作清理成功。
        assertFalse(isQzxyBleRecordCleared(writeBackAccepted = false, observedState = 0))
        assertFalse(isQzxyBleRecordCleared(writeBackAccepted = false, observedState = 3))
        // 写回 ACK 不等于清表完成：仍需查询确认设备已空闲。
        assertFalse(isQzxyBleRecordCleared(writeBackAccepted = true, observedState = null))
        assertFalse(isQzxyBleRecordCleared(writeBackAccepted = true, observedState = 3))
        assertFalse(isQzxyBleRecordCleared(writeBackAccepted = true, observedState = 6))
        assertTrue(isQzxyBleRecordCleared(writeBackAccepted = true, observedState = 0))
    }

    @Test
    fun unconfirmedBleRecordCleanupNeverClearsActiveOrder() {
        // recordCleared=false（上传不确定、写回失败或清表未确认）必须保留 active。
        assertFalse(shouldClearQzxyBleActiveOrder(recordCleared = false, sameDevice = true))
        assertFalse(shouldClearQzxyBleActiveOrder(recordCleared = false, sameDevice = false))
        // 设备不一致时不能清掉另一台水表的活动订单。
        assertFalse(shouldClearQzxyBleActiveOrder(recordCleared = true, sameDevice = false))
        assertTrue(shouldClearQzxyBleActiveOrder(recordCleared = true, sameDevice = true))
    }
}
