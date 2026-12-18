package com.japt.pocket.v2.data.qzxy

import java.security.MessageDigest

/**
 * 趣智校园（v3-api.china-qzxy.cn）签名与密码工具（基于 MIT 开源项目 yehu-imei/linyu，纯 Kotlin 零 native .so）：
 * - 登录密码：MD5 后取后 10 位大写；
 * - 短信验证码 secret：MD5(手机号前3位 + 后4位 + "klcx")；
 * - 蓝牙水表签名：双层嵌套 MD5（内层 raw + "&key=" + loginCode，外层固定密钥）。
 */
object QzxyCrypto {
    private const val BLE_OUTER_KEY = "&key=sign-kailu-855c74a88b8b494187c99b08b8c9a744"

    fun md5Hex(input: String): String =
        MessageDigest.getInstance("MD5")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** 趣智登录/改密密码格式：MD5 后取后 10 位大写。 */
    fun encryptPassword(rawPassword: String): String {
        val hash = md5Hex(rawPassword)
        return hash.takeLast(10).uppercase()
    }

    /** 发送短信验证码的动态签名参数 secret。 */
    fun smsSecret(telephone: String): String {
        val clean = telephone.trim()
        require(clean.length == 11) { "请输入 11 位手机号" }
        return md5Hex(clean.take(3) + clean.takeLast(4) + "klcx")
    }

    fun normalizeMacPlain(raw: String): String? {
        val plain = raw.replace(":", "").replace("-", "").trim().uppercase()
        return if (plain.length == 12 && plain.all { it in "0123456789ABCDEF" }) plain else null
    }

    fun normalizeMacColon(raw: String): String? =
        normalizeMacPlain(raw)?.chunked(2)?.joinToString(":")

    fun macType(devType: Int, a1: Int): String =
        "%02x%02x".format(devType and 0xFF, a1 and 0xFF)

    private fun joinSortedParams(params: Map<String, String?>): String =
        params.keys.sorted().joinToString("") { k ->
            val v = params[k] ?: return@joinToString ""
            k + v
        }

    fun klcxkjSign(loginCode: String, raw: String): String? {
        if (loginCode.isBlank()) return null
        val inner = md5Hex("$raw&key=$loginCode")
        return md5Hex(inner + BLE_OUTER_KEY)
    }

    fun signBleRateOrder(
        loginCode: String,
        telephone: String,
        deviceId: String,
        xfModel: String,
        randomNumber: String,
    ): String? = klcxkjSign(
        loginCode = loginCode,
        raw = joinSortedParams(
            mapOf(
                "telephone" to telephone,
                "deviceId" to deviceId,
                "xfModel" to xfModel,
                "randomNumber" to randomNumber.lowercase(),
            ),
        ),
    )

    fun signBleUpload(
        loginCode: String,
        telephone: String,
        xfDataLower: String,
    ): String? = klcxkjSign(
        loginCode = loginCode,
        raw = joinSortedParams(
            mapOf(
                "loginCode" to loginCode,
                "telephone" to telephone,
                "xfData" to xfDataLower.lowercase(),
            ),
        ),
    )

    fun signBleFail(
        loginCode: String,
        telephone: String,
        consumeDate: String,
    ): String? = klcxkjSign(
        loginCode = loginCode,
        raw = joinSortedParams(
            mapOf(
                "consumeDate" to consumeDate,
                "loginCode" to loginCode,
                "telephone" to telephone,
            ),
        ),
    )
}
