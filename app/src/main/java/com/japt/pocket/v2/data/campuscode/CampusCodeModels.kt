package com.japt.pocket.v2.data.campuscode

/**
 * 完美校园虚拟卡（吉职码 / ecardh5 `userInfo` + `onlyOutid`）持卡人基础信息。
 */
data class CampusCodeUserInfo(
    val name: String = "",
    val outId: String = "",
    val fullOutId: String = "",
    val schoolId: String = "",
    val customerId: String = "",
    val hideStudentNo: Boolean = false,
    val rsaPublicKey: String = "",
    val superCode: Boolean = false,
    val pageTitle: String = "吉职码",
    val pwdPageTitle: String = "",
    val pwdTips: List<String> = emptyList(),
) {
    /** 遵循服务端 `vcardStuNoHide` 配置展示姓名与学号。 */
    val displayIdentity: String
        get() = when {
            name.isBlank() && outId.isBlank() -> ""
            hideStudentNo || outId.isBlank() -> name
            name.isBlank() -> outId
            else -> "$name  $outId"
        }

    /** WebSocket 支付结果订阅标识：`school_id + fullOutid`。 */
    val wsSubscriber: String
        get() {
            val sid = schoolId.ifBlank { customerId }.trim()
            val oid = fullOutId.ifBlank { outId }.trim()
            return if (sid.isNotBlank() && oid.isNotBlank()) "$sid$oid" else ""
        }
}

/**
 * 单次拉取到的实时动态吉职码载荷（永不拿过期的旧码当有效码展示）。
 */
data class CampusCodePayload(
    val payCode: String,
    val refreshSeconds: Int,
    val fetchedAtMillis: Long,
    val userInfo: CampusCodeUserInfo,
    val deviceId: String,
) {
    val expiresAtMillis: Long
        get() = fetchedAtMillis + refreshSeconds * 1_000L
}

/**
 * 通过 `wss://vcmessage.17wanxiao.com/websocket/payresult` 实时推送的扫码核销 / 支付结果。
 */
data class CampusCodePayResult(
    val amountYuan: Double,
    val merchantInfo: String,
    val productName: String,
    val payTime: String,
    val orderNo: String,
    val success: Boolean,
    val message: String,
)

/**
 * 吉职码状态机结果：完整覆盖免密出码、一卡通预留手机号短信核验、6 位校园卡密码激活。
 */
sealed interface CampusCodeStep {
    data class Ready(val payload: CampusCodePayload) : CampusCodeStep

    data class NeedsSmsVerification(
        val mobile: String,
        val userInfo: CampusCodeUserInfo,
    ) : CampusCodeStep

    data class NeedsPasswordActivation(
        val userInfo: CampusCodeUserInfo,
        val deviceId: String,
        val agreementRequired: Boolean,
        val tips: List<String>,
    ) : CampusCodeStep
}
