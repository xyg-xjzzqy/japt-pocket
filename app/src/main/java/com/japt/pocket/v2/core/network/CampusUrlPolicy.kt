package com.japt.pocket.v2.core.network

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 校园 Web 跳转的通用 URL 策略。与具体业务仓库无关，供门户、事务、志愿等客户端共用，
 * 避免一个 data 业务包为了 URL 工具反向依赖另一个业务包。
 */
object CampusUrlPolicy {
    fun isSameOrigin(targetUrl: String, originUrl: String): Boolean {
        val target = targetUrl.trim().toHttpUrlOrNull() ?: return false
        val origin = originUrl.trim().toHttpUrlOrNull() ?: return false
        return target.scheme.equals(origin.scheme, ignoreCase = true) &&
            target.host.equals(origin.host, ignoreCase = true) &&
            target.port == origin.port
    }

    fun upgradeHostToHttps(url: String, host: String): String {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true)) return trimmed
        val rest = trimmed.substring("http://".length)
        val boundary = rest.getOrNull(host.length)
        val isTargetHost = rest.startsWith(host, ignoreCase = true) &&
            (boundary == null || boundary == '/' || boundary == ':' || boundary == '?' || boundary == '#')
        return if (isTargetHost) "https://$rest" else trimmed
    }

    fun upgradeSwzxHttps(url: String): String = upgradeHostToHttps(url, "swzx.japt.com.cn")
}
