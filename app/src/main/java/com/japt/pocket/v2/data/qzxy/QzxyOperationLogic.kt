package com.japt.pocket.v2.data.qzxy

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
 * 蓝牙本地记录清理的降级判定：0x86 写回必须明确收到设备 ACK，且随后查询确认 state=0。
 * 写回失败、未提供回写数据或查询失败/仍为待结算状态，都不能当作已清理。
 */
internal fun isQzxyBleRecordCleared(writeBackAccepted: Boolean, observedState: Int?): Boolean =
    writeBackAccepted && observedState == 0

/** 只有账单已确认受理、设备记录已确认清理且仍是当前设备的订单，才允许自动移除活跃订单。 */
internal fun shouldClearQzxyBleActiveOrder(recordCleared: Boolean, sameDevice: Boolean): Boolean =
    recordCleared && sameDevice
