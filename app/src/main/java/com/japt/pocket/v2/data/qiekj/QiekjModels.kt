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
) {
    val category: QiekjCategory get() = QiekjCategory.fromCode(categoryCode)
}

@Serializable
data class QiekjSkuOption(
    val skuId: String,
    val name: String,
    val priceYuan: String,
    val durationLabel: String = "",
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
)

data class QiekjActiveRun(
    val device: QiekjDevice,
    val skuId: String = "",
    val orderNo: String = "",
    val startedAtMillis: Long = System.currentTimeMillis(),
)
