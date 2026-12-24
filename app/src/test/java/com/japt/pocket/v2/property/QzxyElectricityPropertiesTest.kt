package com.japt.pocket.v2.property

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.usage.ActiveRunObservation
import com.japt.pocket.v2.data.electricity.DailyElectricUse
import com.japt.pocket.v2.data.electricity.ElectricityMode
import com.japt.pocket.v2.data.electricity.ElectricityReading
import com.japt.pocket.v2.data.electricity.ElectricityRepository
import com.japt.pocket.v2.data.electricity.ElectricitySnapshot
import com.japt.pocket.v2.data.electricity.WanxiaoConfig
import com.japt.pocket.v2.data.qzxy.QzxyActiveOrder
import com.japt.pocket.v2.data.qzxy.QzxyBleAckOutcome
import com.japt.pocket.v2.data.qzxy.QzxyBleConnectionGate
import com.japt.pocket.v2.data.qzxy.QzxyBleFrame
import com.japt.pocket.v2.data.qzxy.QzxyBleOpenAckPlan
import com.japt.pocket.v2.data.qzxy.QzxyBlePending
import com.japt.pocket.v2.data.qzxy.QzxyBlePendingResolution
import com.japt.pocket.v2.data.qzxy.QzxyBleReplyGate
import com.japt.pocket.v2.data.qzxy.QzxyBleUploadStatus
import com.japt.pocket.v2.data.qzxy.QzxyDevice
import com.japt.pocket.v2.data.qzxy.QzxySession
import com.japt.pocket.v2.data.qzxy.QzxyWalletSnapshot
import com.japt.pocket.v2.data.qzxy.cacheOwnerKey
import com.japt.pocket.v2.data.qzxy.classifyQzxyBleAck
import com.japt.pocket.v2.data.qzxy.classifyQzxyBleUpload
import com.japt.pocket.v2.data.qzxy.classifyQzxyCloudRunObservation
import com.japt.pocket.v2.data.qzxy.isQzxyCloudDeviceIdle
import com.japt.pocket.v2.data.qzxy.planQzxyBleCloseAck
import com.japt.pocket.v2.data.qzxy.planQzxyBleOpenAck
import com.japt.pocket.v2.data.qzxy.resolveQzxyBlePendingState
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardRepository
import io.kotest.property.Arb
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * 把趣智蓝牙/订单待确认状态、电费金额与账号隔离的历史修复泛化成输入性质。
 * 每个性质只调用同步、可确定复现的纯逻辑；不连接网络、不启动协程、不等待真实时钟。
 */
class QzxyElectricityPropertiesTest {

    private fun bytesArb(minSize: Int, maxSize: Int): Arb<ByteArray> =
        Arb.list(Arb.int(0..255), minSize..maxSize).map { values ->
            ByteArray(values.size) { index -> values[index].toByte() }
        }

    /** 只含 g..z，保证这些测试口令不可能偶然出现在十六进制摘要中。 */
    private val opaqueToken = Arb.list(Arb.int('g'.code..'z'.code), 8..20).map { codes ->
        codes.joinToString("") { it.toChar().toString() }
    }

    /** 小写字母口令，用于 JSON 中的订单号/期望订单号对照。 */
    private val lowerToken = Arb.list(Arb.int('a'.code..'z'.code), 1..24).map { codes ->
        codes.joinToString("") { it.toChar().toString() }
    }

    private val pendingArb = Arb.int(0..QzxyBlePending.entries.lastIndex).map {
        QzxyBlePending.entries[it]
    }

    private fun uploadJson(success: Boolean?, rawCode: String?, codeAsText: Boolean): JsonObject =
        buildJsonObject {
            if (success != null) put("success", success)
            if (rawCode != null) {
                val number = rawCode.toIntOrNull()
                if (!codeAsText && number != null) put("errorCode", number) else put("errorCode", rawCode)
            }
        }

    private fun waterMeterJson(kind: Int, index: Int): JsonObject = buildJsonObject {
        when (kind % 3) {
            0 -> put("bussnesstype", "1")
            1 -> put("businesstype", "2")
            else -> put("bussnesstype", "0")
        }
        put("devicename", listOf("冷水表", "热水表", "宿舍水表")[kind % 3] + "-$index")
        put("odd", 100.0 + index)
    }

    private fun isFenAligned(value: Double): Boolean {
        val cents = value * 100.0
        return abs(cents - cents.roundToLong()) < 1e-6
    }

    // ---------- 趣智蓝牙：分帧、校验与上传受理 ----------

    @Test
    fun bleFrameRoundTripPreservesArbitraryCommandPayloadAndWireCase() = forAll(
        Arb.int(0..255),
        bytesArb(0, 252),
    ) { cmd, payload ->
        val frame = QzxyBleFrame.build(cmd, payload)
        assertEquals(payload.size + 8, frame.size)
        assertEquals(cmd, QzxyBleFrame.cmdOf(frame))
        assertTrue(QzxyBleFrame.verify(frame))
        val decoded = QzxyBleFrame.parseWire(QzxyBleFrame.toWire(frame))
        assertNotNull(decoded)
        assertArrayEquals(frame, decoded!!)
        assertArrayEquals(payload, QzxyBleFrame.payloadOf(frame))

        val wire = String(QzxyBleFrame.toWire(frame), Charsets.US_ASCII)
        assertTrue(wire.startsWith("#") && wire.endsWith("\n"))
        val body = wire.substring(1, wire.length - 1)
        assertTrue(body.isNotEmpty() && body.all { it in '0'..'9' || it in 'A'..'F' })
        assertEquals(QzxyBleFrame.toHex(frame), body)

        val rawHex = QzxyBleFrame.toHex(payload)
        val decodedPayload = QzxyBleFrame.fromHex(rawHex)
        assertNotNull(decodedPayload)
        assertArrayEquals(payload, decodedPayload!!)
    }

    @Test
    fun bleFrameRejectsAnySinglePayloadOrChecksumBitFlip() = forAll(
        Arb.int(0..255),
        bytesArb(1, 64),
        Arb.int(0..7),
    ) { cmd, payload, bit ->
        val frame = QzxyBleFrame.build(cmd, payload)
        val mask = 1 shl bit

        val badPayload = frame.copyOf()
        val payloadByte = 6 + (cmd % payload.size)
        badPayload[payloadByte] = (badPayload[payloadByte].toInt() xor mask).toByte()
        assertFalse(QzxyBleFrame.verify(badPayload))
        assertNull(QzxyBleFrame.parseWire(QzxyBleFrame.toWire(badPayload)))
        assertNull(QzxyBleFrame.payloadOf(badPayload))

        val badChecksum = frame.copyOf()
        val checksumByte = 6 + payload.size
        badChecksum[checksumByte] = (badChecksum[checksumByte].toInt() xor mask).toByte()
        assertFalse(QzxyBleFrame.verify(badChecksum))
        assertNull(QzxyBleFrame.parseWire(QzxyBleFrame.toWire(badChecksum)))
    }

    @Test
    fun explicitUploadRejectionIsNeverAcceptedEvenWithAnAllowlistedCode() = forAll(
        Arb.int(0..6),
        Arb.boolean(),
    ) { codeIndex, asText ->
        val code = listOf(null, "0", "206", "209", "170", "500", "-1")[codeIndex]
        val decision = classifyQzxyBleUpload(uploadJson(success = false, rawCode = code, codeAsText = asText))
        assertEquals(QzxyBleUploadStatus.REJECTED, decision.status)
        assertTrue(decision.message.isNotBlank())
    }

    @Test
    fun missingUploadSuccessIsAlwaysUncertainNotAnAcceptedOrRejectedTerminalAnswer() = forAll(
        Arb.int(0..6),
        Arb.boolean(),
    ) { codeIndex, asText ->
        val code = listOf(null, "0", "206", "209", "170", "-1", "500")[codeIndex]
        val decision = classifyQzxyBleUpload(uploadJson(success = null, rawCode = code, codeAsText = asText))
        assertEquals(QzxyBleUploadStatus.UNCERTAIN, decision.status)
        assertTrue(decision.message.isNotBlank())
    }

    @Test
    fun explicitUploadSuccessHonorsOnlyAllowlistedCodesAndSeparatesSignatureRejection() = forAll(
        Arb.int(0..6),
        Arb.boolean(),
    ) { codeIndex, asText ->
        val code = listOf(null, "0", "206", "209", "170", "-1", "500")[codeIndex]
        val decision = classifyQzxyBleUpload(uploadJson(success = true, rawCode = code, codeAsText = asText))
        val number = code?.toIntOrNull()
        when {
            code == null || number in setOf(0, 206, 209) ->
                assertEquals(QzxyBleUploadStatus.ACCEPTED, decision.status)
            number == 170 -> {
                assertEquals(QzxyBleUploadStatus.SIGNATURE_REJECTED, decision.status)
                assertTrue(decision.message.contains("170"))
            }
            else -> {
                assertEquals(QzxyBleUploadStatus.REJECTED, decision.status)
                assertTrue(decision.message.contains(code!!))
            }
        }
    }

    // ---------- 自动检测：只有显式成功和可信设备状态才能确认终态 ----------

    @Test
    fun cloudObservationStopsOnlyForExplicitMismatchOrExplicitEmptyOrder() = forAll(
        lowerToken,
        lowerToken,
        Arb.int(0..3),
    ) { expected, other, mode ->
        val activeOrderNo: String? = when (mode) {
            0 -> expected
            1 -> "OTHER_$other"
            2 -> "  \t "
            else -> null
        }
        val data = buildJsonObject {
            if (activeOrderNo != null) put("orderNo", activeOrderNo)
        }
        val using = buildJsonObject {
            put("success", true)
            put("data", data)
        }
        if (mode == 0) {
            assertEquals(ActiveRunObservation.RUNNING, classifyQzxyCloudRunObservation(using, expected))
            assertFalse(isQzxyCloudDeviceIdle(using, expected))
        } else {
            assertEquals(ActiveRunObservation.STOPPED, classifyQzxyCloudRunObservation(using, expected))
            assertTrue(isQzxyCloudDeviceIdle(using, expected))
        }
    }

    @Test
    fun cloudObservationWithoutPositiveSuccessOrObjectDataNeverTransitions() = forAll(
        lowerToken,
        lowerToken,
        Arb.int(0..3),
    ) { expected, orderNo, mode ->
        val data = buildJsonObject { put("orderNo", orderNo) }
        val using = when (mode) {
            0 -> buildJsonObject { put("data", data) }
            1 -> buildJsonObject { put("success", false); put("data", data) }
            2 -> buildJsonObject { put("success", true) }
            else -> buildJsonObject { put("success", true); put("data", orderNo) }
        }
        assertEquals(ActiveRunObservation.UNKNOWN, classifyQzxyCloudRunObservation(using, expected))
        if (mode <= 1) assertFalse(isQzxyCloudDeviceIdle(using, expected))
    }

    @Test
    fun bleAckClassificationDependsOnlyOnUnsignedStatusByteNotFrameLengthOrSignExtension() = forAll(
        Arb.int(0..255),
        bytesArb(0, 32),
    ) { first, suffix ->
        val payload = byteArrayOf(first.toByte()) + suffix
        val open = classifyQzxyBleAck(payload, setOf(0x80))
        val close = classifyQzxyBleAck(payload, setOf(0x80, 0x81))
        assertEquals(if (first == 0x80) QzxyBleAckOutcome.CONFIRMED else QzxyBleAckOutcome.REJECTED, open)
        assertEquals(if (first == 0x80 || first == 0x81) QzxyBleAckOutcome.CONFIRMED else QzxyBleAckOutcome.REJECTED, close)
    }

    @Test
    fun nullOrEmptyBleAckNeverFailsOrSucceedsAndNeverTurnsAnUnconfirmedStartIntoSuccess() = forAll(
        pendingArb,
        Arb.int(0..1),
    ) { pending, emptyKind ->
        val payload: ByteArray? = if (emptyKind == 0) null else ByteArray(0)
        val open = classifyQzxyBleAck(payload, setOf(0x80))
        val close = classifyQzxyBleAck(payload, setOf(0x80, 0x81))
        assertEquals(QzxyBleAckOutcome.UNKNOWN, open)
        assertEquals(QzxyBleAckOutcome.UNKNOWN, close)

        assertEquals(
            QzxyBleOpenAckPlan(confirmedStarted = false, reportVoidNow = false, pending = QzxyBlePending.START_UNCONFIRMED),
            planQzxyBleOpenAck(open),
        )
        val closePlan = planQzxyBleCloseAck(pending, close)
        assertFalse(closePlan.confirmedClosed)
        assertFalse(closePlan.reportVoidNow)
        val expectedPending = when (pending) {
            QzxyBlePending.START_UNCONFIRMED,
            QzxyBlePending.START_AND_STOP_UNCONFIRMED,
            -> QzxyBlePending.START_AND_STOP_UNCONFIRMED
            else -> QzxyBlePending.STOP_UNCONFIRMED
        }
        assertEquals(expectedPending, closePlan.pendingWhileOpenUnresolved)
        assertTrue(closePlan.pendingWhileOpenUnresolved != QzxyBlePending.NONE)
    }

    @Test
    fun pendingOrderResolutionOnlyAdvancesOnTrustedDeviceStates() = forAll(
        pendingArb,
        Arb.boolean(),
        Arb.int(-512..512),
    ) { pending, absent, rawState ->
        val observed = if (absent) null else rawState
        val resolution = resolveQzxyBlePendingState(pending, observed)
        val expected = when {
            pending == QzxyBlePending.NONE -> QzxyBlePendingResolution.NOT_PENDING
            observed == 1 -> QzxyBlePendingResolution.RUNNING_CONFIRMED
            observed == 3 || observed == 6 -> QzxyBlePendingResolution.SETTLE_REQUIRED
            observed == 0 -> if (pending == QzxyBlePending.STOP_UNCONFIRMED) {
                QzxyBlePendingResolution.STOPPED_NO_RECORD
            } else {
                QzxyBlePendingResolution.NOT_STARTED_VOID
            }
            else -> QzxyBlePendingResolution.UNRESOLVED
        }
        assertEquals(expected, resolution)
        if (pending != QzxyBlePending.NONE && observed != null && observed !in setOf(0, 1, 3, 6)) {
            assertEquals(QzxyBlePendingResolution.UNRESOLVED, resolution)
        }
    }

    // ---------- BLE 应答隔离：写屏障、旧代次、重置与断连 ----------

    @Test
    fun replyGateDropsPreBarrierAndStaleFramesAndDefensivelyCopiesConsumedPayload() = forAll(
        Arb.int(0..255),
        bytesArb(1, 64),
    ) { cmd, payload ->
        val gate = QzxyBleReplyGate()
        val old = gate.beginOperation()
        assertTrue(gate.markWriteComplete(old))
        assertTrue(gate.offer(cmd, payload))

        val current = gate.beginOperation()
        assertTrue(current > old)
        assertFalse(gate.markWriteComplete(old))
        assertFalse(gate.offer(cmd, payload))
        assertNull(gate.poll(old, cmd))
        assertNull(gate.poll(current, cmd))

        assertTrue(gate.markWriteComplete(current))
        val original = payload.copyOf()
        assertTrue(gate.offer(cmd, payload))
        payload[0] = (payload[0].toInt() xor 0xFF).toByte()
        assertNull(gate.poll(current, (cmd + 1) and 0xFF))
        val delivered = gate.poll(current, cmd)
        assertNotNull(delivered)
        assertArrayEquals(original, delivered!!)
        assertNull(gate.poll(current, cmd))

        gate.endOperation(current)
        assertFalse(gate.offer(cmd, payload))
    }

    @Test
    fun resetInvalidatesInFlightRepliesAndTheNextOperationCannotReopenOldGeneration() = forAll(
        Arb.int(0..255),
        bytesArb(1, 32),
    ) { cmd, payload ->
        val gate = QzxyBleReplyGate()
        val old = gate.beginOperation()
        assertTrue(gate.markWriteComplete(old))
        assertTrue(gate.offer(cmd, payload))

        gate.reset()
        assertFalse(gate.markWriteComplete(old))
        assertFalse(gate.offer(cmd, payload))
        assertNull(gate.poll(old, cmd))

        val next = gate.beginOperation()
        assertTrue(next > old)
        assertTrue(gate.isActive(next))
        assertFalse(gate.isActive(old))
        assertFalse(gate.offer(cmd, payload))
        assertTrue(gate.markWriteComplete(next))
        assertTrue(gate.offer(cmd, payload))
        val delivered = gate.poll(next, cmd)
        assertNotNull(delivered)
        assertArrayEquals(payload, delivered!!)
        assertNull(gate.poll(next, cmd))
    }

    @Test
    fun connectionGenerationIsMonotonicAndInvalidationNeverRevivesOldCallbacks() = forAll(
        Arb.int(1..40),
    ) { rounds ->
        val gate = QzxyBleConnectionGate()
        var previous = gate.snapshot()
        val stale = mutableListOf<Long>()
        repeat(rounds) {
            val generation = gate.begin()
            assertTrue(generation > previous)
            assertTrue(gate.isCurrent(generation))
            stale.forEach { assertFalse(gate.isCurrent(it)) }
            gate.invalidate()
            assertFalse(gate.isCurrent(generation))
            assertFalse(gate.isCurrent(0L))
            assertTrue(gate.snapshot() > generation)
            stale += generation
            stale.forEach { assertFalse(gate.isCurrent(it)) }
            previous = gate.snapshot()
        }
    }

    // ---------- 账号隔离、金额精度、刷新合并与水电表解析 ----------

    @Test
    fun accountBoundQzxyCachesAreInvisibleToOtherAccountsLogoutAndLegacyRecords() = forAll(
        opaqueToken,
        opaqueToken,
        Arb.boolean(),
    ) { first, second, legacy ->
        val accountA = QzxySession(loginCode = "code-a", userId = "user-a-$first", telephone = "tel-a-$first")
        val accountB = QzxySession(loginCode = "code-b", userId = "user-b-$second", telephone = "tel-b-$second")
        val ownerKey = if (legacy) "" else accountA.cacheOwnerKey()
        val wallet = QzxyWalletSnapshot(walletYuan = 12.34, ownerKey = ownerKey)
        val order = QzxyActiveOrder(
            device = QzxyDevice(macPlain = "001122334455"),
            orderNo = "ORDER-A",
            startedAtMillis = 1L,
            viaBle = true,
            blePending = QzxyBlePending.STOP_UNCONFIRMED,
            ownerKey = ownerKey,
        )

        if (legacy) {
            assertNull(wallet.visibleTo(accountA))
            assertNull(order.visibleTo(accountA))
        } else {
            assertEquals(wallet, wallet.visibleTo(accountA))
            assertEquals(order, order.visibleTo(accountA))
        }
        assertNull(wallet.visibleTo(accountB))
        assertNull(order.visibleTo(accountB))
        assertNull(wallet.visibleTo(accountA.copy(loginCode = "")))
        assertNull(order.visibleTo(accountA.copy(userId = "")))
        assertNull(wallet.visibleTo(QzxySession()))
        assertNull(order.visibleTo(QzxySession()))
    }

    @Test
    fun electricityKeysPartitionAccountAndMeterIdentityWithoutLeakingCredentialsOrDisplayText() = forAll(
        opaqueToken,
        opaqueToken,
    ) { casA, wxA ->
        val scopeA = ElectricityRepository.electricityAccountScope(casA, wxA)
        val scopeCasChanged = ElectricityRepository.electricityAccountScope(casA + "g", wxA)
        val scopeWxChanged = ElectricityRepository.electricityAccountScope(casA, wxA + "g")
        val scopeB = ElectricityRepository.electricityAccountScope(casA + "gg", wxA + "gg")
        assertEquals("cas:$casA|wx:$wxA", scopeA)
        assertEquals(scopeA, ElectricityRepository.electricityAccountScope("  $casA\t", " $wxA "))
        assertEquals("cas:anon|wx:anon", ElectricityRepository.electricityAccountScope(null, " \t"))
        assertEquals(4, setOf(scopeA, scopeCasChanged, scopeWxChanged, scopeB).size)

        val configKey = ElectricityRepository.electricityConfigKey(scopeA)
        assertTrue(Regex("wanxiao_electricity_config_v2_[0-9a-f]{24}").matches(configKey))
        assertFalse(configKey.contains(casA) || configKey.contains(wxA))
        assertEquals(4, setOf(
            configKey,
            ElectricityRepository.electricityConfigKey(scopeCasChanged),
            ElectricityRepository.electricityConfigKey(scopeWxChanged),
            ElectricityRepository.electricityConfigKey(scopeB),
        ).size)

        val base = WanxiaoConfig(
            mode = ElectricityMode.DIRECT_ROOM,
            schoolCode = "school-$casA",
            studentAccount = "student-$wxA",
            roomVerify = "room-$casA-$wxA",
            payProId = "ignored-in-direct-mode",
        )
        val meterKey = ElectricityRepository.electricityMeterKey(scopeA, base)
        assertTrue(Regex("wanxiao_electricity_meter_v2_[0-9a-f]{32}").matches(meterKey))
        assertFalse(meterKey.contains(casA) || meterKey.contains(wxA))
        assertEquals(
            meterKey,
            ElectricityRepository.electricityMeterKey(
                scopeA,
                base.copy(roomDisplayName = "display-name-is-not-identity", lowBalanceThreshold = 0.01),
            ),
        )
        assertFalse(meterKey == ElectricityRepository.electricityMeterKey(scopeCasChanged, base))
        assertFalse(meterKey == ElectricityRepository.electricityMeterKey(scopeWxChanged, base))
        assertFalse(meterKey == ElectricityRepository.electricityMeterKey(scopeB, base))

        val variants = listOf(
            base.copy(schoolCode = base.schoolCode + "-other"),
            base.copy(studentAccount = base.studentAccount + "-other"),
            base.copy(roomVerify = base.roomVerify + "-other"),
            base.copy(mode = ElectricityMode.CLOUD_LOGIN, payProId = "pay-$casA"),
            base.copy(mode = ElectricityMode.CLOUD_LOGIN, payProId = "pay-$casA-other"),
        )
        val meterKeys = variants.map { ElectricityRepository.electricityMeterKey(scopeA, it) }
        assertEquals(variants.size + 1, (meterKeys + meterKey).toSet().size)
    }

    @Test
    fun historyMergeReplacesSameDateKeepsOnlyNewestWindowAndNeverDuplicatesDates() = forAll(
        Arb.list(Arb.int(0..139), 0..135).map { ids -> ids.distinct() },
        Arb.int(0..150),
    ) { ids, latestId ->
        val existing = ids.map { id ->
            ElectricityReading(timestampMillis = id * 1000L, dateKey = "day-$id", remainingKwh = id * 0.25)
        }
        val latest = ElectricityReading(
            timestampMillis = (ids.maxOrNull() ?: 0) * 1000L + 500L,
            dateKey = "day-$latestId",
            remainingKwh = 42.5,
            roomFullName = "latest-reading",
        )
        val merged = ElectricityRepository.mergeHistory(existing, latest)
        val expected = (existing.filterNot { it.dateKey == latest.dateKey } + latest)
            .sortedBy { it.timestampMillis }
            .takeLast(90)
        assertEquals(expected, merged)
        assertEquals(merged.size, merged.map { it.dateKey }.toSet().size)
        assertEquals(merged.sortedBy { it.timestampMillis }, merged)
        assertEquals(latest, merged.single { it.dateKey == latest.dateKey })
        assertEquals(minOf(90, ids.count { it != latestId } + 1), merged.size)
    }

    @Test
    fun dailyAverageIncludesZeroDaysButNeverNonFiniteOrNegativeSamples() = forAll(
        Arb.list(Arb.int(0..100_000), 1..60),
        Arb.int(0..12),
    ) { hundredths, invalidCount ->
        val valid = hundredths.mapIndexed { index, value ->
            DailyElectricUse("day-$index", dayUseKwh = value / 100.0)
        }
        val invalidValues = listOf(-0.01, -1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)
        val dirty = valid + List(invalidCount) { index ->
            DailyElectricUse("dirty-$index", dayUseKwh = invalidValues[index % invalidValues.size])
        }
        val snapshot = ElectricitySnapshot(weeklyDailyUses = dirty)
        val average = snapshot.dailyAverageKwh()
        assertNotNull(average)
        val expected = hundredths.sum().toDouble() / 100.0 / hundredths.size
        assertEquals(expected, average!!, 1e-9)
        assertTrue(average.isFinite() && average >= 0.0)
        val reversed = snapshot.copy(weeklyDailyUses = dirty.reversed()).dailyAverageKwh()
        assertNotNull(reversed)
        assertEquals(average, reversed!!, 1e-9)
    }

    @Test
    fun waterOnlySwaeResponseNeverFallsBackToBodyOrWaterValueAsElectricity() = forAll(
        Arb.list(Arb.int(0..2), 1..6),
        Arb.int(0..2),
    ) { kinds, mode ->
        val waterItems = kinds.mapIndexed { index, kind -> waterMeterJson(kind, index) }
        val body = buildJsonObject {
            put("result", "0")
            put("roomfullname", "water-only-room")
            when (mode) {
                0 -> {
                    put("odd", 999.0)
                    put("modlist", JsonArray(waterItems))
                }
                1 -> put("detaillist", JsonArray(waterItems))
                else -> {
                    put("bussnesstype", "1")
                    put("quantity", 888.0)
                }
            }
        }
        val raw = buildJsonObject {
            put("result_", "true")
            put("body", body)
        }.toString()
        var rejected = false
        try {
            ElectricityRepository.parseSwaeIndexResult(raw, "fallback")
        } catch (error: AppError.Parse) {
            rejected = true
        }
        assertTrue("water-only response was not rejected: mode=$mode", rejected)
    }

    @Test
    fun mixedSwaeListsSelectElectricValueEvenWhenWaterEntriesPrecedeItAndBodyHasBait() = forAll(
        Arb.int(0..1_000_000_000),
        Arb.list(Arb.int(0..2), 1..5),
        Arb.boolean(),
    ) { hundredths, waterKinds, detailOnly ->
        val electricKwh = hundredths / 100.0
        val electric = buildJsonObject {
            put("bussnesstype", "0")
            put("devicename", "宿舍电表")
            if (detailOnly) put("quantity", electricKwh) else put("odd", electricKwh)
        }
        val waters = waterKinds.mapIndexed { index, kind -> waterMeterJson(kind, index) }
        val listKey = if (detailOnly) "detaillist" else "modlist"
        val body = buildJsonObject {
            put("result", "0")
            put("roomfullname", "mixed-room")
            put("odd", -777.0)
            put(listKey, JsonArray(waters + electric))
        }
        val raw = buildJsonObject {
            put("result_", "true")
            put("body", body)
        }.toString()

        val parsed = ElectricityRepository.parseSwaeIndexResult(raw, "fallback")
        assertEquals(electricKwh, parsed.reading.remainingKwh, 1e-9)
        assertEquals("mixed-room", parsed.reading.roomFullName)
        assertNotNull(parsed.waterMeter)
        assertEquals(100.0, parsed.waterMeter!!.remainingTons, 0.0)
    }

    @Test
    fun cloudElectricityParserRejectsNonFiniteQuantityButKeepsSignedFiniteReadings() = forAll(
        Arb.int(0..200_000),
        Arb.int(0..4),
    ) { magnitude, textMode ->
        val signed = if (textMode % 2 == 0) magnitude else -magnitude
        val quantityText = when (textMode) {
            0 -> signed.toString()
            1 -> signed.toString()
            2 -> "剩余 $signed 度"
            3 -> "$signed,kWh"
            else -> signed.toString()
        }
        val key = listOf("quantity", "odd", "remain")[magnitude % 3]
        val raw = buildJsonObject { put(key, quantityText) }.toString()
        val parsed = ElectricityRepository.parseCloudRoomState(raw, "fallback")
        assertEquals(signed.toDouble(), parsed.remainingKwh, 0.0)
        assertTrue(parsed.remainingKwh.isFinite())

        // 科学计数法是一个完整数值 token；修复前清洗器会删除 e/E，把 1e3 误读为 13、1e309 误读为 1309。
        val exponent = (magnitude % 9) - 4
        val scientificText = "${signed}e$exponent"
        val scientificRaw = buildJsonObject { put(key, scientificText) }.toString()
        val scientificParsed = ElectricityRepository.parseCloudRoomState(scientificRaw, "fallback")
        val scientificExpected = signed.toDouble() * Math.pow(10.0, exponent.toDouble())
        assertTrue(scientificParsed.remainingKwh.isFinite())
        assertEquals(scientificExpected, scientificParsed.remainingKwh, Math.abs(scientificExpected) * 1e-12 + 1e-300)

        val overflowText = (if (textMode % 2 == 0) "1e" else "-1e") + (309 + magnitude % 72)
        val nonFiniteText = listOf("NaN", "Infinity", "-Infinity", overflowText)[magnitude % 4]
        val dirtyRaw = buildJsonObject { put(key, nonFiniteText) }.toString()
        var rejected = false
        try {
            ElectricityRepository.parseCloudRoomState(dirtyRaw, "fallback")
        } catch (error: AppError.Parse) {
            rejected = true
        }
        assertTrue("non-finite cloud quantity was published: $nonFiniteText", rejected)
    }

    @Test
    fun cardBalancesRoundToFenAndNeverLoseMoreThanOneFenBetweenComponentsAndTotal() = forAll(
        Arb.long(-1_000_000_000L..1_000_000_000L),
        Arb.long(-1_000_000_000L..1_000_000_000L),
        Arb.int(0..2),
    ) { mainMilli, subsidyMilli, aliasMode ->
        val main = mainMilli / 1000.0
        val subsidy = subsidyMilli / 1000.0
        val body = buildJsonObject {
            put("_result", 1)
            when (aliasMode) {
                0 -> {
                    put("mainFare", main)
                    put("subsidyFare", subsidy)
                }
                1 -> {
                    put("oddfare", main.toString())
                    put("subsidy", subsidy.toString())
                }
                else -> put("data", buildJsonObject {
                    put("mainfare", main)
                    put("subsidyfare", subsidy)
                })
            }
        }
        val root = buildJsonObject { put("body", body) }
        val parsed = WanxiaoCardRepository.parseXykBaseInfo(root.toString())
        val expectedMain = (main * 100.0).roundToLong() / 100.0
        val expectedSubsidy = (subsidy * 100.0).roundToLong() / 100.0
        val expectedTotal = ((main + subsidy) * 100.0).roundToLong() / 100.0
        assertEquals(expectedMain, parsed.mainFare, 1e-9)
        assertEquals(expectedSubsidy, parsed.subsidyFare, 1e-9)
        assertEquals(expectedTotal, parsed.totalBalance, 1e-9)
        assertTrue(parsed.mainFare.isFinite() && parsed.subsidyFare.isFinite() && parsed.totalBalance.isFinite())
        assertTrue(isFenAligned(parsed.mainFare))
        assertTrue(isFenAligned(parsed.subsidyFare))
        assertTrue(isFenAligned(parsed.totalBalance))
        val componentDrift = abs((parsed.mainFare + parsed.subsidyFare) - parsed.totalBalance)
        assertTrue("component/total drift exceeded one fen: $componentDrift", componentDrift <= 0.010000001)
    }

    @Test
    fun cardBalanceAliasesRejectNonFiniteNumbers() = forAll(
        Arb.long(310L..380L),
        Arb.boolean(),
    ) { exponent, negative ->
        val overflow = (if (negative) "-1e" else "1e") + exponent
        val body = buildJsonObject {
            put("_result", 1)
            if (negative) {
                put("mainFare", 1.0)
                put(listOf("subsidyFare", "subsidyfare", "subsidy")[(exponent % 3).toInt()], overflow)
            } else {
                put(listOf("mainFare", "oddfare", "balance")[(exponent % 3).toInt()], overflow)
            }
        }
        val root = buildJsonObject { put("body", body) }
        var rejected = false
        try {
            WanxiaoCardRepository.parseXykBaseInfo(root.toString())
        } catch (error: AppError.Parse) {
            rejected = true
        }
        assertTrue("overflowing card balance was accepted: $overflow", rejected)
    }
}
