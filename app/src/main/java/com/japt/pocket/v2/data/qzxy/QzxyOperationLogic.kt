package com.japt.pocket.v2.data.qzxy

import com.japt.pocket.v2.core.usage.ActiveRunObservation
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

internal enum class QzxyBleUploadStatus {
    ACCEPTED,
    SIGNATURE_REJECTED,
    REJECTED,
    UNCERTAIN,
}

internal data class QzxyBleUploadDecision(
    val status: QzxyBleUploadStatus,
    val message: String = "",
)

internal const val QZXY_BLE_ERR_SIGNATURE_REJECTED = 170
private val QZXY_BLE_ACCEPTED_ERROR_CODES = setOf(0, 206, 209)

/**
 * 蓝牙结算上传的受理判定：只有明确的 success=true 且无错误/已知可接受错误码才算受理。
 * 不能把 success=false、缺少 success 或错误码冲突当作成功，否则会清掉唯一的水表离线记录。
 */
internal fun classifyQzxyBleUpload(root: JsonObject): QzxyBleUploadDecision {
    val success = (root["success"] as? JsonPrimitive)?.booleanOrNull
        ?: return QzxyBleUploadDecision(
            QzxyBleUploadStatus.UNCERTAIN,
            "蓝牙结算上传响应缺少明确的 success，受理结果未确认，未清理本地水表记录，请靠近重试核对",
        )
    val code = (root["errorCode"] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.trim()?.toIntOrNull() }
    val serverMsg = listOf("errorMessage", "msg", "message")
        .firstNotNullOfOrNull { (root[it] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { text -> text.isNotEmpty() } }
    if (success) {
        if (code == null || code in QZXY_BLE_ACCEPTED_ERROR_CODES) {
            return QzxyBleUploadDecision(QzxyBleUploadStatus.ACCEPTED)
        }
        if (code == QZXY_BLE_ERR_SIGNATURE_REJECTED) {
            return QzxyBleUploadDecision(QzxyBleUploadStatus.SIGNATURE_REJECTED, "结算签名校验未通过（170），请靠近水表重试")
        }
        return QzxyBleUploadDecision(
            QzxyBleUploadStatus.REJECTED,
            "蓝牙结算上传未获受理（错误码 $code）${serverMsg?.let { "：$it" }.orEmpty()}，未清理本地水表记录",
        )
    }
    val message = when {
        code != null && serverMsg != null -> "蓝牙结算上传被拒绝（错误码 $code）：$serverMsg"
        code != null -> "蓝牙结算上传被拒绝（错误码 $code），未清理本地水表记录"
        serverMsg != null -> "蓝牙结算上传被拒绝：$serverMsg"
        else -> "蓝牙结算上传被服务端拒绝，未清理本地水表记录"
    }
    return QzxyBleUploadDecision(QzxyBleUploadStatus.REJECTED, message)
}

/** 云端停水轮询：只有明确成功的查询返回“无订单或不是当前订单”才能确认设备已空闲。 */
internal fun isQzxyCloudDeviceIdle(using: JsonObject?, expectedOrderNo: String): Boolean {
    if (using == null || expectedOrderNo.isBlank()) return false
    if ((using["success"] as? JsonPrimitive)?.booleanOrNull != true) return false
    val data = using["data"] as? JsonObject
    val activeOrderNo = (data?.get("orderNo") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    return activeOrderNo.isBlank() || activeOrderNo != expectedOrderNo
}

/**
 * 自动检测只读判定：必须同时拿到 success=true 和显式 data 对象。
 * 当前订单号仍在使用 → RUNNING；data 明确成功返回但订单号为空或已换成别的订单 → STOPPED。
 * 缺字段、success 非 true 或协议异常一律 UNKNOWN，避免一次抖动误报“已停止”。
 */
internal fun classifyQzxyCloudRunObservation(using: JsonObject?, expectedOrderNo: String): ActiveRunObservation {
    if (using == null || expectedOrderNo.isBlank()) return ActiveRunObservation.UNKNOWN
    if ((using["success"] as? JsonPrimitive)?.booleanOrNull != true) return ActiveRunObservation.UNKNOWN
    val data = using["data"] as? JsonObject ?: return ActiveRunObservation.UNKNOWN
    val activeOrderNo = (data["orderNo"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    return if (activeOrderNo == expectedOrderNo) {
        ActiveRunObservation.RUNNING
    } else {
        ActiveRunObservation.STOPPED
    }
}

/**
 * 蓝牙本地记录清理的降级判定：0x86 写回必须明确收到设备 ACK，且随后查询确认 state=0。
 * 写回失败、未提供回写数据或查询失败/仍为待结算状态，都不能当作已清理。
 */
internal fun isQzxyBleRecordCleared(writeBackAccepted: Boolean, observedState: Int?): Boolean =
    writeBackAccepted && observedState == 0

/** 只有账单已确认受理、设备记录已确认清理且仍是当前设备的订单，才允许自动移除活跃订单。 */
internal fun shouldClearQzxyBleActiveOrder(recordCleared: Boolean, sameDevice: Boolean): Boolean =
    recordCleared && sameDevice

/**
 * 蓝牙命令应答的三态语义：只有设备明确给出状态码才区分成功/失败；
 * 超时、断连、取消、写失败、空载荷或截断帧都是 UNKNOWN，绝不能当作“设备拒绝”。
 */
enum class QzxyBleAckOutcome {
    /** 设备明确确认成功。 */
    CONFIRMED,

    /** 设备明确返回非成功状态码（拒绝/未启动/未关阀）。 */
    REJECTED,

    /** 未收到可信应答：结果未知，只能进入待确认，不能作废订单或清卡。 */
    UNKNOWN,
}

private val QZXY_BLE_RATE_OK_CODES = setOf(0x80)
private val QZXY_BLE_CLOSE_OK_CODES = setOf(0x80, 0x81)

/**
 * 解析蓝牙命令的应答载荷。
 * - null：发送前未就绪、写失败、超时、断连或协程被取消（sendAndAwait 统一返回 null）；
 * - 空数组：完整帧但没有状态字节（例如 len=3 的空载荷帧，或极端截断），不能当作明确拒绝；
 * - 非空：首字节是设备状态码，成功码集合内为 CONFIRMED，否则才是 REJECTED。
 */
internal fun classifyQzxyBleAck(payload: ByteArray?, successCodes: Set<Int>): QzxyBleAckOutcome = when {
    payload == null || payload.isEmpty() -> QzxyBleAckOutcome.UNKNOWN
    ((payload[0].toInt() and 0xFF) in successCodes) -> QzxyBleAckOutcome.CONFIRMED
    else -> QzxyBleAckOutcome.REJECTED
}

/** 0x21 开阀：只有 0x80 是明确成功；0x81 等其它非空状态码均属明确拒绝（未启动）。 */
internal fun classifyQzxyBleRateAck(payload: ByteArray?): QzxyBleAckOutcome =
    classifyQzxyBleAck(payload, QZXY_BLE_RATE_OK_CODES)

/** 0x22 关阀：只有 0x80（已关）与 0x81（本来已关）是明确成功。 */
internal fun classifyQzxyBleCloseAck(payload: ByteArray?): QzxyBleAckOutcome =
    classifyQzxyBleAck(payload, QZXY_BLE_CLOSE_OK_CODES)

internal data class QzxyBleOpenAckPlan(
    val confirmedStarted: Boolean,
    /** 只有设备明确拒绝（明确未启动）时才沿用旧路径上报作废。 */
    val reportVoidNow: Boolean,
    val pending: QzxyBlePending,
)

internal fun planQzxyBleOpenAck(ack: QzxyBleAckOutcome): QzxyBleOpenAckPlan = when (ack) {
    QzxyBleAckOutcome.CONFIRMED ->
        QzxyBleOpenAckPlan(confirmedStarted = true, reportVoidNow = false, pending = QzxyBlePending.NONE)
    QzxyBleAckOutcome.REJECTED ->
        QzxyBleOpenAckPlan(confirmedStarted = false, reportVoidNow = true, pending = QzxyBlePending.NONE)
    QzxyBleAckOutcome.UNKNOWN ->
        QzxyBleOpenAckPlan(confirmedStarted = false, reportVoidNow = false, pending = QzxyBlePending.START_UNCONFIRMED)
}

internal data class QzxyBleCloseAckPlan(
    val confirmedClosed: Boolean,
    /** 设备明确拒绝关阀：沿用旧的明确失败路径（不作“已关闭”处理）。 */
    val reportVoidNow: Boolean,
    /** 仅当 !confirmedClosed 时需要落盘的待确认标记；明确成功时继续查询状态再决定。 */
    val pendingWhileOpenUnresolved: QzxyBlePending,
)

internal fun planQzxyBleCloseAck(current: QzxyBlePending, ack: QzxyBleAckOutcome): QzxyBleCloseAckPlan = when (ack) {
    QzxyBleAckOutcome.CONFIRMED ->
        QzxyBleCloseAckPlan(confirmedClosed = true, reportVoidNow = false, pendingWhileOpenUnresolved = QzxyBlePending.NONE)
    QzxyBleAckOutcome.REJECTED ->
        // 0x22 关阀被拒绝不可调用 bleFail 作废（可能已经出水或处于待结算态），交由上层重查 0x23 / 保留待确认。
        QzxyBleCloseAckPlan(
            confirmedClosed = false,
            reportVoidNow = false,
            pendingWhileOpenUnresolved = when (current) {
                QzxyBlePending.START_UNCONFIRMED,
                QzxyBlePending.START_AND_STOP_UNCONFIRMED,
                -> QzxyBlePending.START_AND_STOP_UNCONFIRMED
                else -> QzxyBlePending.STOP_UNCONFIRMED
            },
        )
    QzxyBleAckOutcome.UNKNOWN ->
        QzxyBleCloseAckPlan(
            confirmedClosed = false,
            reportVoidNow = false,
            pendingWhileOpenUnresolved = when (current) {
                QzxyBlePending.START_UNCONFIRMED,
                QzxyBlePending.START_AND_STOP_UNCONFIRMED,
                -> QzxyBlePending.START_AND_STOP_UNCONFIRMED
                else -> QzxyBlePending.STOP_UNCONFIRMED
            },
        )
}

internal enum class QzxyBlePendingResolution {
    /** 订单没有待确认标记，无需恢复。 */
    NOT_PENDING,

    /** 可信查询 state=1：设备正在出水；清除待确认标记，转为正常进行中。 */
    RUNNING_CONFIRMED,

    /** 可信查询 state=3/6：设备有待结算记录；清除待确认标记并走原有结算/清表。 */
    SETTLE_REQUIRED,

    /** 可信查询 state=0 且开阀从未确认：确认未启动，先上报作废再清卡。 */
    NOT_STARTED_VOID,

    /** 可信查询 state=0 且开阀此前已确认（只是关阀未确认）：确认已停止且无消费记录，直接清卡。 */
    STOPPED_NO_RECORD,

    /** 查询失败/未知状态码：保持待确认，绝不作废或清卡。 */
    UNRESOLVED,
}

/**
 * 后续可信状态查询（0x23 解析成功）对待确认订单的恢复决策。
 * 只有明确的 state=1/3/6/0 才推进状态；null 或其它状态码一律保持待确认。
 */
internal fun resolveQzxyBlePendingState(pending: QzxyBlePending, observedState: Int?): QzxyBlePendingResolution {
    if (pending == QzxyBlePending.NONE) return QzxyBlePendingResolution.NOT_PENDING
    return when (observedState) {
        1 -> QzxyBlePendingResolution.RUNNING_CONFIRMED
        3, 6 -> QzxyBlePendingResolution.SETTLE_REQUIRED
        0 -> if (pending == QzxyBlePending.STOP_UNCONFIRMED) {
            QzxyBlePendingResolution.STOPPED_NO_RECORD
        } else {
            QzxyBlePendingResolution.NOT_STARTED_VOID
        }
        else -> QzxyBlePendingResolution.UNRESOLVED
    }
}
