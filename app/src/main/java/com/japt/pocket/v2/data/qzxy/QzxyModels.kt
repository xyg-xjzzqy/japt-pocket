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
            "phoneSystem" to "android",
            "version" to "6.5.28",
        )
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
) {
    val isHairDryer: Boolean get() = bigTypeId == 7 || deviceName.contains("吹风")
    val isDrinkingWater: Boolean get() = deviceName.contains("饮水") || deviceName.contains("直饮")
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
)

@Serializable
data class QzxySavedDevices(
    val devices: List<QzxyDevice> = emptyList(),
)

data class QzxyActiveOrder(
    val device: QzxyDevice,
    val orderNo: String,
    val startedAtMillis: Long,
    val viaBle: Boolean,
    val bleConsumeDate: String = "",
    val bleProtocolType: String = "",
    val bleRandomNumber: String = "",
)
