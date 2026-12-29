package com.japt.pocket.v2.data.qiekj

import kotlinx.serialization.Serializable

@Serializable
enum class QiekjCategory(val code: String, val labelZh: String) {
    WATER("04", "饮水机"),
    SHOWER("08", "淋浴"),
    WASH("00", "洗衣机"),
    SHOE("01", "洗鞋机"),
    DRYER("02", "烘干机"),
    HAIR("03", "吹风机"),
    CHARGE("05", "充电桩"),
    OTHER("", "校园设备");

    val isPrepay: Boolean get() = this in setOf(WASH, SHOE, DRYER, HAIR, CHARGE)

    companion object {
        fun fromCode(raw: String?): QiekjCategory {
            val norm = raw?.trim().orEmpty().padStart(2, '0')
            return entries.firstOrNull { it.code.isNotEmpty() && it.code == norm } ?: OTHER
        }
    }
}

@Serializable
data class QiekjAccountInfo(
    val userName: String = "",
    val phone: String = "",
    val campusName: String = "",
    val balanceYuan: String = "0.00",
    val tokenCoin: String = "0.00",
    val integral: String = "0",
    val signedInToday: Boolean = false,
)

@Serializable
data class QiekjDevice(
    val goodsId: String,
    val goodsName: String,
    val categoryCode: String = "",
    val sn: String = "",
    val imei: String = "",
    val orgId: String = "",
    val shopId: String = "",
    val locationLabel: String = "",
    val workStatus: Int = 0,
    val favorite: Boolean = false,
    val isBluetooth: Boolean = false,
    val soldState: Int? = null,
) {
    val category: QiekjCategory get() = QiekjCategory.fromCode(categoryCode)
}

@Serializable
data class QiekjSkuOption(
    val skuId: String,
    val name: String,
    val priceYuan: String,
    val durationLabel: String = "",
    val billingUnit: String = "",
    val available: Boolean = true,
)

@Serializable
data class QiekjOrderItem(
    val id: String,
    val orderNo: String,
    val machineName: String,
    val functionName: String = "",
    val payPrice: String = "0.00",
    val createTime: String = "",
    val shopName: String = "",
    val orderStatus: Int = 0,
)

@Serializable
data class QiekjCachedSnapshot(
    val account: QiekjAccountInfo = QiekjAccountInfo(),
    val devices: List<QiekjDevice> = emptyList(),
    val orders: List<QiekjOrderItem> = emptyList(),
    /** 仅保存当前 Token 的稳定 SHA-256 指纹（不落明文），用于隔离不同账号的加密缓存。 */
    val ownerFingerprint: String = "",
)

@Serializable
data class QiekjActiveRun(
    val device: QiekjDevice,
    val skuId: String = "",
    val orderNo: String = "",
    val startedAtMillis: Long = System.currentTimeMillis(),
    /** 已发出停止请求但尚未确认设备/账单/扣款结果；为 true 时禁止自动或盲目再次停止。 */
    val stopPendingConfirmation: Boolean = false,
    val ownerFingerprint: String = "",
    val orderId: String = "",
    val pendingStopStatus: String = "",
    val accountPhone: String = "",
)

/** 预付费订单写前落盘（WAL），防止支付后崩溃/离开页面丢失订单号导致重复扣款。 */
@Serializable
data class QiekjPendingPrepay(
    val orderNo: String,
    val orderId: String = "",
    val deviceGoodsId: String = "",
    val deviceName: String = "",
    val skuName: String = "",
    val priceYuan: String = "",
    val paymentStatus: QiekjPaymentStatus = QiekjPaymentStatus.UNCERTAIN,
    val message: String = "",
    val createdAtMillis: Long = System.currentTimeMillis(),
    val ownerFingerprint: String = "",
    val accountPhone: String = "",
) {
    val canRetryPaymentManually: Boolean get() = paymentStatus == QiekjPaymentStatus.REJECTED
    val canRetryStartManually: Boolean get() = paymentStatus == QiekjPaymentStatus.CONFIRMED
}

sealed interface QiekjInspectResult {
    data class Ready(
        val device: QiekjDevice,
        val skus: List<QiekjSkuOption>,
    ) : QiekjInspectResult

    data class UnpaidOrder(
        val device: QiekjDevice,
        val orderNo: String,
        val orderId: String?,
        val payPriceYuan: String?,
        val message: String,
    ) : QiekjInspectResult
}

data class QiekjWaterStopResult(
    val orderNo: String,
    val orderId: String? = null,
    val autoPaid: Boolean = false,
    val payPriceYuan: String? = null,
    val status: QiekjStopStatus = if (autoPaid) QiekjStopStatus.SETTLED else QiekjStopStatus.UNPAID,
    val message: String = "",
) {
    /** 只有停止、账单和扣款都有明确结论时才允许清除活跃会话。 */
    val activeCleared: Boolean get() = QiekjOperationLogic.canClearActive(status)
}
