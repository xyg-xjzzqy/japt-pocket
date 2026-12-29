package com.japt.pocket.v2.data.qzxy

import kotlinx.serialization.encodeToString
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

    @Test
    fun disconnectedBleGenerationCannotBeReusedByLateCallbacks() {
        val gate = QzxyBleConnectionGate()
        val first = gate.begin()
        assertTrue(gate.isCurrent(first))
        assertEquals(first, gate.snapshot())

        // 退出/重连立即使旧 GATT 连接代次失效，即使随后还没有新连接。
        gate.invalidate()
        assertFalse(gate.isCurrent(first))
        assertTrue(gate.snapshot() > first)

        val second = gate.begin()
        assertTrue(second > first)
        assertTrue(gate.isCurrent(second))
        assertFalse("旧连接的迟到回调不得命中新连接", gate.isCurrent(first))

        // 新连接建立后再次退出，新连接同样被立即作废。
        gate.invalidate()
        assertFalse(gate.isCurrent(second))
        assertFalse(gate.snapshot() == second)
    }

    @Test
    fun cachedWalletIsInvisibleAfterLogoutAndAcrossAccounts() {
        val accountA = QzxySession(loginCode = "code-a", userId = "u-a", telephone = "13800000001")
        val accountB = QzxySession(loginCode = "code-b", userId = "u-b", telephone = "13800000002")
        val wallet = QzxyWalletSnapshot(walletYuan = 12.34, ownerKey = accountA.cacheOwnerKey())

        assertEquals(wallet, wallet.visibleTo(accountA))
        assertNull("另一账号即使看到 Room 尚未删除的旧行也不可显示", wallet.visibleTo(accountB))
        assertNull("退出后立即隐藏，不依赖异步磁盘删除", wallet.visibleTo(QzxySession()))
        assertNull("旧版无归属缓存不可信", QzxyWalletSnapshot(walletYuan = 99.0).visibleTo(accountA))
        assertNull("仅有 userId 但没有登录凭证的会话不是已登录账号", wallet.visibleTo(accountA.copy(loginCode = "")))
    }

    @Test
    fun cachedActiveOrderIsScopedToAccountAndNotRestoredForBlankOwner() {
        val accountA = QzxySession(loginCode = "code-a", userId = "u-a", telephone = "13800000001")
        val accountB = QzxySession(loginCode = "code-b", userId = "u-b", telephone = "13800000002")
        val order = QzxyActiveOrder(
            device = QzxyDevice(macPlain = "001122334455"),
            orderNo = "ORDER-A",
            startedAtMillis = 1L,
            viaBle = true,
            ownerKey = accountA.cacheOwnerKey(),
        )

        assertEquals(order, order.visibleTo(accountA))
        assertNull(order.visibleTo(accountB))
        assertNull(order.visibleTo(QzxySession()))
        assertNull(order.copy(ownerKey = "").visibleTo(accountA))
        val restored = Json { ignoreUnknownKeys = true }.decodeFromString(
            QzxyActiveOrder.serializer(),
            Json.encodeToString(order),
        )
        assertEquals(order, restored.visibleTo(accountA))
        assertEquals("ORDER-A", restored.orderNo)
    }

    @Test
    fun bleRateAckEmptyOrMissingPayloadIsUnknownNeverExplicitReject() {
        // sendAndAwait 对超时、断连、取消、写失败、发送前未就绪统一返回 null；空数组是空载荷/截断，不是设备拒绝。
        assertEquals(QzxyBleAckOutcome.UNKNOWN, classifyQzxyBleRateAck(null))
        assertEquals(QzxyBleAckOutcome.UNKNOWN, classifyQzxyBleRateAck(ByteArray(0)))
        // 只有 0x80 是明确成功；其它非空状态码才属于设备明确拒绝/未启动。
        assertEquals(QzxyBleAckOutcome.CONFIRMED, classifyQzxyBleRateAck(byteArrayOf(0x80.toByte())))
        for (code in listOf(0x00, 0x01, 0x7F, 0x81, 0xFF)) {
            assertEquals(
                "state=0x${code.toString(16)}",
                QzxyBleAckOutcome.REJECTED,
                classifyQzxyBleRateAck(byteArrayOf(code.toByte())),
            )
        }
    }

    @Test
    fun bleCloseAckAcceptsOnlyExplicitClosedOrAlreadyClosedCodes() {
        assertEquals(QzxyBleAckOutcome.CONFIRMED, classifyQzxyBleCloseAck(byteArrayOf(0x80.toByte())))
        assertEquals(QzxyBleAckOutcome.CONFIRMED, classifyQzxyBleCloseAck(byteArrayOf(0x81.toByte())))
        assertEquals(QzxyBleAckOutcome.REJECTED, classifyQzxyBleCloseAck(byteArrayOf(0x00)))
        assertEquals(QzxyBleAckOutcome.REJECTED, classifyQzxyBleCloseAck(byteArrayOf(0x82.toByte())))
        assertEquals(QzxyBleAckOutcome.UNKNOWN, classifyQzxyBleCloseAck(null))
        assertEquals(QzxyBleAckOutcome.UNKNOWN, classifyQzxyBleCloseAck(ByteArray(0)))
    }

    @Test
    fun bleOpenUnknownTimeoutEmptyOrCancelNeverReportsVoidAndPersistsPending() {
        for (payload in listOf<ByteArray?>(null, ByteArray(0))) {
            val outcome = classifyQzxyBleRateAck(payload)
            assertEquals(QzxyBleAckOutcome.UNKNOWN, outcome)
            val plan = planQzxyBleOpenAck(outcome)
            assertFalse("未知不得视为已开阀", plan.confirmedStarted)
            assertFalse("未知不得上报作废", plan.reportVoidNow)
            assertEquals(QzxyBlePending.START_UNCONFIRMED, plan.pending)
        }
    }

    @Test
    fun bleOpenConfirmedAndExplicitRejectKeepLegacyPaths() {
        val confirmed = planQzxyBleOpenAck(QzxyBleAckOutcome.CONFIRMED)
        assertTrue(confirmed.confirmedStarted)
        assertFalse(confirmed.reportVoidNow)
        assertEquals(QzxyBlePending.NONE, confirmed.pending)

        val rejected = planQzxyBleOpenAck(QzxyBleAckOutcome.REJECTED)
        assertFalse(rejected.confirmedStarted)
        assertTrue("只有明确拒绝/未启动才立即上报作废", rejected.reportVoidNow)
        assertEquals("明确失败不留下待确认订单", QzxyBlePending.NONE, rejected.pending)
    }

    @Test
    fun bleEmptyReplyOfferedByGateStillClassifiesAsUnknown() {
        // 即使空载荷以完整帧形式被回包 gate 收到（不是超时），也不能当作设备明确返回 false。
        val gate = QzxyBleReplyGate()
        val generation = gate.beginOperation()
        assertTrue(gate.markWriteComplete(generation))
        assertTrue(gate.offer(0x21, ByteArray(0)))
        val payload = gate.poll(generation, 0x21)
        assertNotNull(payload)
        assertTrue(payload!!.isEmpty())
        val plan = planQzxyBleOpenAck(classifyQzxyBleRateAck(payload))
        assertFalse(plan.reportVoidNow)
        assertEquals(QzxyBlePending.START_UNCONFIRMED, plan.pending)
        gate.endOperation(generation)
    }

    @Test
    fun bleCloseUnknownNeverClaimsClosedAndPreservesOrUpgradesPending() {
        for (current in QzxyBlePending.entries) {
            val unknown = planQzxyBleCloseAck(current, QzxyBleAckOutcome.UNKNOWN)
            assertFalse("超时/断连/取消/空包不能当已关阀", unknown.confirmedClosed)
            assertFalse("关阀结果未知不得上报作废", unknown.reportVoidNow)
            val expected = when (current) {
                QzxyBlePending.START_UNCONFIRMED,
                QzxyBlePending.START_AND_STOP_UNCONFIRMED,
                -> QzxyBlePending.START_AND_STOP_UNCONFIRMED
                else -> QzxyBlePending.STOP_UNCONFIRMED
            }
            assertEquals(current.name, expected, unknown.pendingWhileOpenUnresolved)

            val rejected = planQzxyBleCloseAck(current, QzxyBleAckOutcome.REJECTED)
            assertFalse("明确拒绝关阀不是已关闭", rejected.confirmedClosed)
            assertFalse("关阀被拒绝不得调用 bleFail 作废可能已出水的订单", rejected.reportVoidNow)
            assertEquals("关阀被拒绝必须保留/升级待确认状态", expected, rejected.pendingWhileOpenUnresolved)

            val confirmed = planQzxyBleCloseAck(current, QzxyBleAckOutcome.CONFIRMED)
            assertTrue(confirmed.confirmedClosed)
            assertFalse(confirmed.reportVoidNow)
            assertEquals(QzxyBlePending.NONE, confirmed.pendingWhileOpenUnresolved)
        }
    }

    @Test
    fun blePendingResolvedOnlyByTrustedStateCodes() {
        val pendingTypes = listOf(
            QzxyBlePending.START_UNCONFIRMED,
            QzxyBlePending.STOP_UNCONFIRMED,
            QzxyBlePending.START_AND_STOP_UNCONFIRMED,
        )
        for (pending in pendingTypes) {
            for (state in listOf<Int?>(null, 0, 1, 3, 6, 2, 4, 5, 7, -1)) {
                assertEquals(QzxyBlePendingResolution.NOT_PENDING, resolveQzxyBlePendingState(QzxyBlePending.NONE, state))
            }
            assertEquals(QzxyBlePendingResolution.RUNNING_CONFIRMED, resolveQzxyBlePendingState(pending, 1))
            assertEquals(QzxyBlePendingResolution.SETTLE_REQUIRED, resolveQzxyBlePendingState(pending, 3))
            assertEquals(QzxyBlePendingResolution.SETTLE_REQUIRED, resolveQzxyBlePendingState(pending, 6))
            for (unknown in listOf<Int?>(null, 2, 4, 5, 7, -1)) {
                assertEquals(
                    "$pending state=$unknown 必须保持待确认",
                    QzxyBlePendingResolution.UNRESOLVED,
                    resolveQzxyBlePendingState(pending, unknown),
                )
            }
        }
        // state=0：只有开阀从未确认才作废；开阀已确认（仅关阀未知）只清卡，不作废。
        assertEquals(QzxyBlePendingResolution.STOPPED_NO_RECORD, resolveQzxyBlePendingState(QzxyBlePending.STOP_UNCONFIRMED, 0))
        assertEquals(QzxyBlePendingResolution.NOT_STARTED_VOID, resolveQzxyBlePendingState(QzxyBlePending.START_UNCONFIRMED, 0))
        assertEquals(QzxyBlePendingResolution.NOT_STARTED_VOID, resolveQzxyBlePendingState(QzxyBlePending.START_AND_STOP_UNCONFIRMED, 0))
    }

    @Test
    fun blePendingMarkerRoundTripsAndLegacyCacheDefaultsToNone() {
        val order = QzxyActiveOrder(
            device = QzxyDevice(macPlain = "001122334455", deviceName = "测试水表"),
            orderNo = "ORDER-P",
            startedAtMillis = 42L,
            viaBle = true,
            bleConsumeDate = "20261221120000",
            blePending = QzxyBlePending.START_UNCONFIRMED,
            ownerKey = "owner-a",
        )
        val restored = Json { ignoreUnknownKeys = true }.decodeFromString(
            QzxyActiveOrder.serializer(),
            Json.encodeToString(order),
        )
        assertEquals(order, restored)
        assertEquals(QzxyBlePending.START_UNCONFIRMED, restored.blePending)

        // 旧版本缓存没有 blePending 字段：必须默认 NONE，不能把旧订单都当成待确认。
        val legacy = Json { ignoreUnknownKeys = true }.decodeFromString(
            QzxyActiveOrder.serializer(),
            """{"device":{"macPlain":"001122334455"},"orderNo":"OLD","startedAtMillis":1,"viaBle":true,"ownerKey":"owner-a"}""",
        )
        assertEquals("OLD", legacy.orderNo)
        assertEquals(QzxyBlePending.NONE, legacy.blePending)
    }

    @Test
    fun bleFrameResyncsToLastWireStartAndRejectsLengthOverflow() {
        val rawFrame = QzxyBleFrame.build(0x23, byteArrayOf(0x80.toByte()))
        val wire = QzxyBleFrame.toWire(rawFrame)
        val corruptedWithPrefix = "STALE#GARBAGE".toByteArray(Charsets.US_ASCII) + wire
        val parsed = QzxyBleFrame.parseWire(corruptedWithPrefix)
        assertNotNull("应自动对齐到最后一个 '#' 并解析有效帧", parsed)
        assertArrayEquals(rawFrame, parsed)

        val overflow = runCatching { QzxyBleFrame.build(0x21, ByteArray(253)) }.exceptionOrNull()
        assertTrue("超过 252 字节载荷应拒绝构造防止长度截断", overflow is IllegalArgumentException)
    }

    @Test
    fun cryptoDecryptClDataHandlesMimeWhitespaceAndAsciiDigitEndingWithoutBlanking() {
        // 构造一个无 PKCS#7 填充、长度 >=48 且末尾为 ASCII 数字 '0'(0x30=48) 的明文（Base64 中插入换行符）。
        val plain = "OK-" + "A".repeat(44) + "0" // 48 bytes, last byte 0x30 (48)
        val b64WithNewline = java.util.Base64.getMimeEncoder(16, "\r\n".toByteArray()).encodeToString(plain.toByteArray(Charsets.UTF_8))
        val decoded = QzxyCrypto.decryptClDataRaw(b64WithNewline)
        // decryptClDataRaw 会对 16 字节倍数做 AES 解密；这里验证非 16 倍数带换行的 Base64 不会在换行处被截断或因末尾数字返回空串。
        val plainOdd = "OK-" + "B".repeat(45) + "0" // 49 bytes (not multiple of 16), last byte 0x30=48 <= 49
        val b64Odd = java.util.Base64.getMimeEncoder(16, "\r\n".toByteArray()).encodeToString(plainOdd.toByteArray(Charsets.UTF_8))
        assertEquals(plainOdd, QzxyCrypto.decryptClDataRaw(b64Odd))
        assertNotNull(decoded)
    }
}
