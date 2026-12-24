package com.japt.pocket.v2.data.qzxy

import kotlinx.serialization.Serializable

@Serializable
data class QzxySession(
    val loginCode: String = "",
    val userId: String = "",
    val accountId: String = "",
    val projectId: String = "",
    val telephone: String = "",
    val displayName: String = "",
    val schoolName: String = "",
    val projectAccounts: Map<String, String> = emptyMap(),
) {
    val isLoggedIn: Boolean get() = loginCode.isNotBlank() && userId.isNotBlank()

    fun authFields(targetProjectId: String? = null): Map<String, String> {
        val pid = targetProjectId?.takeIf { it.isNotBlank() && it != "0" } ?: projectId
        val aid = if (pid != projectId) projectAccounts[pid] ?: accountId else accountId
        return mapOf(
            "loginCode" to loginCode,
            "userId" to userId,
            "accountId" to aid,
            "projectId" to pid,
            "telephone" to telephone,
            "telPhone" to telephone,
            "phoneSystem" to DEFAULT_PHONE_SYSTEM,
            "version" to DEFAULT_CLIENT_VERSION,
        )
    }

    /**
     * 蓝牙三接口（rateOrder / upload / fail）专用兼容参数：
     * 服务端自 2026-12 起对旧蓝牙接口拦截 phoneSystem=android，仅放行 ios + 6.5.34；
     * 这两个字段不参与蓝牙签名，登录/钱包/云端接口仍保持 android 语义不变。
     */
    fun bleCompatAuthFields(targetProjectId: String? = null): Map<String, String> =
        authFields(targetProjectId) + mapOf(
            "phoneSystem" to BLE_COMPAT_PHONE_SYSTEM,
            "version" to BLE_COMPAT_VERSION,
        )

    companion object {
        const val DEFAULT_PHONE_SYSTEM = "android"
        const val DEFAULT_CLIENT_VERSION = "6.5.28"
        const val BLE_COMPAT_PHONE_SYSTEM = "ios"
        const val BLE_COMPAT_VERSION = "6.5.34"
    }
}

@Serializable
data class QzxyDevice(
    val deviceId: String = "",
    val deviceName: String = "",
    val snCode: String = "",
    val macPlain: String = "",
    val projectId: String = "",
    val bigTypeId: Int = 0,
    val smallTypeId: Int = 0,
    val withholdMoney: Double = 0.0,
    val onlineStatusId: Int = 1,
    val isBle: Boolean = false,
    /** 空口广播连接 MAC（部分学校台账 MAC 与 BLE 广播地址首字节高两位不同）。 */
    val connectMac: String = "",
) {
    val isHairDryer: Boolean get() = bigTypeId == 7 || deviceName.contains("吹风")
    val isDrinkingWater: Boolean get() = deviceName.contains("饮水") || deviceName.contains("直饮")
    val bleConnectMac: String
        get() = connectMac.takeIf { it.isNotBlank() } ?: QzxyCrypto.connectAddressFor(macPlain)
}

@Serializable
data class QzxyDryerMode(
    val modeId: Int,
    val modeName: String,
    val priceYuan: Double,
    val durationMinutes: String,
)

@Serializable
data class QzxyUseCode(
    val useCode: String = "",
    val enabled: Boolean = false,
    val startTime: String = "",
    val canResetToday: Boolean = false,
    val resetReason: String = "",
)

@Serializable
data class QzxyBillItem(
    val orderId: String,
    val consumeDate: String,
    val consumeMoneyYuan: String,
    val description: String,
)

@Serializable
data class QzxyWalletSnapshot(
    val walletYuan: Double? = null,
    val campusCardYuan: Double? = null,
    val campusSigned: Boolean = false,
    val useCode: QzxyUseCode? = null,
    val bills: List<QzxyBillItem> = emptyList(),
    /** 本地缓存的账号归属；旧版无归属缓存一律不展示。 */
    val ownerKey: String = "",
) {
    /** 未登录、旧版无归属缓存或其他账号的缓存均不可见。 */
    fun visibleTo(session: QzxySession): QzxyWalletSnapshot? =
        takeIf { session.isLoggedIn && ownerKey == session.cacheOwnerKey() }
}

@Serializable
data class QzxySavedDevices(
    val devices: List<QzxyDevice> = emptyList(),
)

/**
 * 蓝牙订单里尚未得到设备/可信状态确认的部分；默认 NONE 兼容旧缓存。
 * - START_UNCONFIRMED：0x21 开阀未收到可信应答，可能未启动也可能已经出水；
 * - STOP_UNCONFIRMED：开阀已确认，0x22 关阀未收到可信应答，可能仍在出水；
 * - START_AND_STOP_UNCONFIRMED：开阀未确认后又尝试关阀且关阀也未确认。
 */
@Serializable
enum class QzxyBlePending {
    NONE,
    START_UNCONFIRMED,
    STOP_UNCONFIRMED,
    START_AND_STOP_UNCONFIRMED,
}

@Serializable
data class QzxyActiveOrder(
    val device: QzxyDevice,
    val orderNo: String,
    val startedAtMillis: Long,
    val viaBle: Boolean,
    val bleConsumeDate: String = "",
    val bleProtocolType: String = "",
    val bleRandomNumber: String = "",
    val bleConnectMac: String = "",
    /** 蓝牙开/关阀结果待确认标记；非 NONE 时禁止按“已确认出水/已结束”展示或作废。 */
    val blePending: QzxyBlePending = QzxyBlePending.NONE,
    /** 本地缓存的账号归属；恢复订单前必须与当前账号一致。 */
    val ownerKey: String = "",
) {
    fun visibleTo(session: QzxySession): QzxyActiveOrder? =
        takeIf { session.isLoggedIn && ownerKey == session.cacheOwnerKey() }
}

internal fun QzxySession.cacheOwnerKey(): String = "$userId\u0000$telephone"

sealed interface QzxyBleStartResult {
    data class Started(val order: QzxyActiveOrder, val resumed: Boolean = false) : QzxyBleStartResult
    data class Recovered(val message: String) : QzxyBleStartResult
    data class Occupied(val device: QzxyDevice, val stateCode: Int, val message: String) : QzxyBleStartResult
    /** 开阀 ACK 未知：订单已落盘为待确认，不能报告为已开阀成功，也不能上报作废。 */
    data class Pending(val order: QzxyActiveOrder, val message: String) : QzxyBleStartResult
}

/** 待确认蓝牙订单经可信状态查询后的恢复结果。 */
sealed interface QzxyBleReconcileResult {
    val message: String

    data class Pending(override val message: String) : QzxyBleReconcileResult
    data class Running(val order: QzxyActiveOrder, override val message: String) : QzxyBleReconcileResult
    data class Settled(val costYuan: Double?, override val message: String) : QzxyBleReconcileResult
    data class NotStarted(val voided: Boolean, override val message: String) : QzxyBleReconcileResult
}
