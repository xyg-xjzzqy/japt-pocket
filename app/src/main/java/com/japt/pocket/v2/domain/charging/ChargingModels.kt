package com.japt.pocket.v2.domain.charging

/** WGS-84 坐标。用于 Android 定位、系统地图导航以及向闪开接口传出前的坐标转换。 */
data class GeoPoint(
    val latitude: Double,
    val longitude: Double,
)

data class ChargingStation(
    val id: Long,
    val name: String,
    val code: String? = null,
    val freeCount: Int = 0,
    val distanceMeters: Int? = null,
    val locationWgs84: GeoPoint? = null,
    val address: String? = null,
    val switchType: Int? = null,
)

data class ChargingNearbyPage(
    val total: Int,
    val stations: List<ChargingStation>,
)

/** 电站下的一个物理插座（尚未查询实时充电记录）。 */
data class ChargingOutlet(
    val outletNo: String,
    val serialNo: Int,
    val name: String,
)

enum class OutletAvailability {
    AVAILABLE,
    OCCUPIED,
    UNKNOWN,
}

/**
 * 闪开公开接口返回的插座实时状态，只保留展示需要的字段。
 * 上游响应中可能包含用户昵称、账户额度等字段，本应用不解析、不缓存、不记录。
 */
data class ChargingOutletStatus(
    val outletNo: String,
    val serialNo: Int,
    val name: String,
    val availability: OutletAvailability,
    val hardwareOnline: Boolean? = null,
    val powerText: String? = null,
    val billingFeeText: String? = null,
    val usedMinutes: Int? = null,
    val usedFeeYuan: Double? = null,
    val chargingBeginTime: String? = null,
    val recordId: Long? = null,
    val isCurrentUserCharging: Boolean = false,
    val billingType: Int? = null,
    val stationBillingTypeId: Long? = null,
    val safeOpenFlag: Int? = null,
    val closeWuyouSwitch: Int? = null,
    val safeOpenFeeYuan: Double? = null,
)

class ChargingException(
    message: String,
    cause: Throwable? = null,
    val authExpired: Boolean = false,
) : Exception(message, cause)

data class ChargingSliderCaptcha(
    val id: String,
    val backgroundBase64: String,
    val templateBase64: String,
    val backgroundWidth: Int,
    val backgroundHeight: Int,
    val templateWidth: Int,
    val templateHeight: Int,
)

data class ChargingSliderPoint(
    val x: Int,
    val y: Int,
    val type: String,
    val timestampMillis: Long,
)

data class ChargingSliderAnswer(
    val captcha: ChargingSliderCaptcha,
    val points: List<ChargingSliderPoint>,
    /** 实际渲染在屏幕上的像素尺寸；官方验证接口按显示尺寸校验轨迹，而不是原图固有尺寸。 */
    val renderedBackgroundWidth: Int = captcha.backgroundWidth,
    val renderedBackgroundHeight: Int = captcha.backgroundHeight,
    val renderedTemplateWidth: Int = captcha.templateWidth,
    val renderedTemplateHeight: Int = captcha.templateHeight,
)

data class ChargingAccount(
    val mobile: String?,
    val balanceYuan: Double?,
    /** 官方账号中单独记账的优惠/赠券余额，不等同于可提现的充值余额。 */
    val couponBalanceYuan: Double? = null,
)

data class ChargingActionResult(
    val message: String,
    val recordId: Long? = null,
)
