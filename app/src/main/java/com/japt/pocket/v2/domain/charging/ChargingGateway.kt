package com.japt.pocket.v2.domain.charging

/**
 * 闪开充电的领域端口。
 *
 * 界面只依赖这里的数据模型与语义，不持有网络客户端、令牌存储或官方协议细节。
 * 启动/结束充电是有副作用的外部操作，调用方必须仍由用户逐次确认，且不得自动重放。
 */
interface ChargingGateway {
    fun hasSession(): Boolean
    fun savedMobile(): String?
    fun clearSession()
    /** 本地闪开会话代次；退出、换号和过期都会递增，用于阻止迟到的写请求使用新账号令牌。 */
    fun currentSessionEpoch(): Long = 0L

    suspend fun nearby(
        locationWgs84: GeoPoint,
        page: Int = 1,
        pageSize: Int = DEFAULT_PAGE_SIZE,
    ): ChargingNearbyPage

    suspend fun loadOutletStatuses(stationId: Long): List<ChargingOutletStatus>
    suspend fun loadCaptcha(): ChargingSliderCaptcha
    suspend fun verifySlider(answer: ChargingSliderAnswer): String
    suspend fun sendSmsCode(mobile: String, sliderToken: String): String
    suspend fun loginWithSms(mobile: String, smsCode: String): ChargingAccount
    suspend fun refreshAccount(): ChargingAccount

    suspend fun startCharging(
        outlet: ChargingOutletStatus,
        locationWgs84: GeoPoint? = null,
        safeOpenFlag: Int = 0,
        sessionEpoch: Long = currentSessionEpoch(),
    ): ChargingActionResult

    suspend fun stopCharging(
        recordId: Long,
        sessionEpoch: Long = currentSessionEpoch(),
    ): ChargingActionResult

    companion object {
        const val DEFAULT_PAGE_SIZE = 30
    }
}

/** 定位能力单独抽象，便于在不申请系统权限的测试与预览中替换。 */
interface ChargingLocationSource {
    fun hasPermission(): Boolean
    suspend fun currentLocation(): GeoPoint?
}
