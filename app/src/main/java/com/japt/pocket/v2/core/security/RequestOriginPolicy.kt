package com.japt.pocket.v2.core.security

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class RequestOrigin(val scheme: String, val host: String, val port: Int)

data class RedirectResolution(
    val nextUrl: String?,
    val sameOrigin: Boolean,
    val valid: Boolean,
) {
    val canFollowSameOrigin: Boolean get() = valid && sameOrigin && nextUrl != null
}

/** 同源严格按 scheme + host + port 判断；跨域重定向绝不跟随，也不把带凭据的请求发过去。 */
object RequestOriginPolicy {
    fun originOf(url: String): RequestOrigin? {
        val parsed = url.trim().toHttpUrlOrNull() ?: return null
        return RequestOrigin(parsed.scheme, parsed.host, parsed.port)
    }

    fun isSameOrigin(fromUrl: String, toUrl: String): Boolean {
        val from = fromUrl.trim().toHttpUrlOrNull() ?: return false
        if (from.username.isNotEmpty() || from.password.isNotEmpty()) return false
        val raw = toUrl.trim()
        if (raw.isEmpty() || raw.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return false
        // 绝对目标直接解析；站点内 `/path` 相对引用以 fromUrl 为基准解析，
        // 但 `//host/path` 是协议相对跳转，不能当作普通路径。
        val target = if (raw.startsWith("/")) {
            if (raw.startsWith("//")) return false
            try {
                from.resolve(raw)
            } catch (_: IllegalArgumentException) {
                null
            } ?: return false
        } else {
            raw.toHttpUrlOrNull() ?: return false
        }
        if (target.username.isNotEmpty() || target.password.isNotEmpty()) return false
        return from.scheme == target.scheme && from.host == target.host && from.port == target.port
    }

    fun resolveRedirect(currentUrl: String, location: String?): RedirectResolution {
        val base = currentUrl.trim().toHttpUrlOrNull()
            ?: return RedirectResolution(null, sameOrigin = false, valid = false)
        val raw = location?.trim().orEmpty()
        if (raw.isEmpty()) return RedirectResolution(null, sameOrigin = false, valid = false)
        if (raw.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) {
            return RedirectResolution(null, sameOrigin = false, valid = false)
        }
        val target = try {
            base.resolve(raw)
        } catch (_: IllegalArgumentException) {
            null
        } ?: return RedirectResolution(null, sameOrigin = false, valid = false)
        // 带 userinfo 的跳转即使主机相同也不跟随，避免把凭据写进 URL。
        val noUserInfo = target.username.isEmpty() && target.password.isEmpty()
        val same = noUserInfo &&
            base.scheme == target.scheme &&
            base.host == target.host &&
            base.port == target.port
        return RedirectResolution(
            nextUrl = target.toString(),
            sameOrigin = same,
            valid = noUserInfo,
        )
    }
}
