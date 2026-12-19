package com.japt.pocket.v2.data.qiekj

import java.net.URLDecoder
import java.security.MessageDigest

/**
 * 胖乖生活（企鹅科技 userapi.qiekj.com）请求签名与扫码解析工具（纯 Kotlin，零 native 依赖）。
 */
object QiekjSigner {
    const val BASE_URL = "https://userapi.qiekj.com"
    const val CHANNEL = "android_app"
    const val VERSION = "1.151.1"
    const val PHONE_BRAND = "Redmi"
    const val DEVICE_ID = "0000000000000000"
    const val USER_AGENT =
        "QEUser/1.151.1 (com.qiekj.user; build:402; Android 14; userChannel:android_app; version:1.151.1) OkHttp/4.12.0"
    private const val APP_SECRET = "nFU9pbG8YQoAe1kFh+E7eyrdlSLglwEJeA0wwHB1j5o="

    fun sha256Hex(raw: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** 标准接口 `sign` 请求头（SHA-256 小写十六进制）。 */
    fun signRequest(
        encodedPath: String,
        timestamp: String,
        token: String,
    ): String {
        val normPath = if (encodedPath.startsWith("/")) encodedPath else "/$encodedPath"
        val raw = "appSecret=$APP_SECRET&channel=$CHANNEL&timestamp=$timestamp&token=$token&version=$VERSION&$normPath"
        return sha256Hex(raw)
    }

    /** 控设备与下单接口的 `orderRiskSign` 请求头（含末尾 version 与归一化路径）。 */
    fun signOrderRisk(
        encodedPath: String,
        categoryCode: String,
        imei: String,
        lat: String,
        lng: String,
        timestamp: String,
        token: String,
    ): String {
        val normPath = if (encodedPath.startsWith("/")) encodedPath else "/$encodedPath"
        val raw =
            "appSecret=$APP_SECRET&categoryCode=$categoryCode&channel=$CHANNEL&imei=$imei&lat=$lat&lng=$lng&timestamp=$timestamp&token=$token&version=$VERSION&$normPath"
        return sha256Hex(raw)
    }

    data class ParsedScan(
        val nqt: String = "",
        val sn: String = "",
        val imei: String = "",
        val loginToken: String? = null,
    ) {
        val isValidDevice: Boolean get() = nqt.isNotBlank() || sn.isNotBlank() || imei.isNotBlank()
    }

    /** 解析胖乖设备二维码（支持 URL 参数 NQT/SN/IMEI、纯 SN 码、以及跨机迁移码 `qiekj-login:1|<token>`）。 */
    fun parseScanInput(raw: String): ParsedScan {
        val s = raw.trim()
        if (s.isEmpty()) return ParsedScan()
        if (s.startsWith("qiekj-login:1|", ignoreCase = true)) {
            val tk = s.substringAfter('|').trim()
            return ParsedScan(loginToken = tk.takeIf { it.isNotBlank() })
        }
        fun extractParam(name: String): String {
            val m = Regex("""(?:[?&#]|^)$name=([^&#\s]+)""", RegexOption.IGNORE_CASE).find(s) ?: return ""
            return runCatching { URLDecoder.decode(m.groupValues[1], "UTF-8") }.getOrDefault(m.groupValues[1]).trim()
        }
        val nqt = extractParam("NQT")
        val sn = extractParam("SN")
        val imei = extractParam("IMEI")
        if (nqt.isNotBlank() || sn.isNotBlank() || imei.isNotBlank()) {
            return ParsedScan(nqt = nqt, sn = sn, imei = imei)
        }
        if (s.startsWith("http", ignoreCase = true)) {
            val tail = s.substringBefore('?').substringAfterLast('/').trim()
            if (tail.length >= 6) return ParsedScan(sn = tail)
        }
        return if (s.length >= 6 && s.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
            ParsedScan(sn = s)
        } else {
            ParsedScan()
        }
    }
}
