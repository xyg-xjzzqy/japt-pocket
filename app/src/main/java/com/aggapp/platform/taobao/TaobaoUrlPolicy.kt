package com.aggapp.platform.taobao

import com.aggapp.core.model.Platform
import com.aggapp.core.model.PlatformError
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.util.Locale

/**
 * 淘宝登录链路的出站 URL 安全边界。
 *
 * 登录会话 Cookie 是最高敏感级别的凭据；无论是登录响应的 redirectUrl、HTML 里的
 * returnUrl，还是 3xx Location，都必须先通过这里校验，之后才允许携带 Cookie 发请求。
 * 只接受规范 HTTPS：拒绝 userinfo、非 443 端口、畸形/空端口、反斜杠、控制字符、
 * 尾点主机以及仅字符串外观相似的第三方域。
 */
internal object TaobaoUrlPolicy {
    const val UNTRUSTED_LOGIN_REDIRECT_MESSAGE = "登录跳转地址不受信任，请重新登录"
    const val TOO_MANY_REDIRECTS_MESSAGE = "登录跳转次数过多，请重新登录"
    internal const val APPEND_ACCOUNT_ERROR_MESSAGE = "账号信息无效，请重新选择"

    /** 淘宝与天猫只信任官方根域的精确匹配或点边界子域。 */
    private val TRUSTED_SUFFIX_ROOTS = listOf("taobao.com", "tmall.com")

    /** 阿里侧只放行实际承担登录/风控验证收尾的精确主机，不泛化到整个 alibaba.com。 */
    private val TRUSTED_ALIBABA_LOGIN_HOSTS = setOf(
        "passport.alibaba.com",
        "login.alibaba.com",
        "passport.m.alibaba.com",
        "login.m.alibaba.com",
        "iv.alibaba.com",
        "aq.alibaba.com",
        "sec.alibaba.com",
        "havana.alibaba.com",
        "accounts.alibaba.com",
        "passport.cainiao.com",
        "login.cainiao.com",
    )

    fun normalizeTrustedLoginUrl(raw: String): String? {
        if (raw.isEmpty() || raw.any { it.isISOControl() || it.isWhitespace() || it == '\\' }) return null
        // 仅对 scheme/authority/path 段做严格 RFC URI 校验，允许 query 中含淘宝风控常见的 {}|[] 等字符交由 OkHttp 规范编码。
        val basePart = raw.substringBefore('?').substringBefore('#')
        val uri = try {
            URI(basePart)
        } catch (_: Exception) {
            return null
        }
        if (!uri.isAbsolute || uri.isOpaque) return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null

        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (!isTrustedHost(host)) return null

        // 用 rawAuthority 精确反查，拒绝 user@、空端口、非规范端口及其他畸形 authority。
        val authority = uri.rawAuthority?.lowercase(Locale.ROOT) ?: return null
        if (authority != host && authority != "$host:443") return null
        if (uri.port != -1 && uri.port != 443) return null

        // 再经 OkHttp 严格解析一次，防止后续实际请求 URL 与校验结果不一致。
        val parsed: HttpUrl = raw.toHttpUrlOrNull() ?: return null
        if (!parsed.isHttps || parsed.port != 443) return null
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
        if (parsed.host != host) return null
        if (!isTrustedHost(parsed.host)) return null
        return parsed.toString()
    }

    fun isTrustedLoginUrl(raw: String): Boolean = normalizeTrustedLoginUrl(raw) != null

    fun requireTrustedLoginUrl(raw: String): String =
        normalizeTrustedLoginUrl(raw) ?: throw untrustedRedirect()

    /** 解析一个 3xx Location 或相对/协议相对跳转，并在附加 Cookie 前完成可信域校验。 */
    fun resolveTrustedLoginUrl(current: String, location: String): String {
        val trustedCurrent = requireTrustedLoginUrl(current)
        if (location.isEmpty() || location.any { it.isISOControl() || it.isWhitespace() || it == '\\' }) {
            throw untrustedRedirect()
        }
        val currentHttp = trustedCurrent.toHttpUrlOrNull() ?: throw untrustedRedirect()
        // 显式绝对 URL 先走严格原始校验，避免 OkHttp resolve 宽容掉非法端口/userinfo 形态。
        val resolved = if (location.contains("://")) {
            location
        } else {
            currentHttp.resolve(location)?.toString() ?: throw untrustedRedirect()
        }
        return requireTrustedLoginUrl(resolved)
    }

    /** 安全追加账号参数，避免字符串拼接导致 query 参数注入或为不可信 base 带 Cookie。 */
    fun appendAccountQuery(base: String, uniqId: String): String {
        if (uniqId.isBlank()) {
            throw PlatformError.ParseFailed(Platform.TAOBAO, APPEND_ACCOUNT_ERROR_MESSAGE)
        }
        val trusted = requireTrustedLoginUrl(base).toHttpUrlOrNull() ?: throw untrustedRedirect()
        val appended = trusted.newBuilder()
            .removeAllQueryParameters("uniqId")
            .addQueryParameter("uniqId", uniqId)
            .build()
            .toString()
        return requireTrustedLoginUrl(appended)
    }

    private fun isTrustedHost(host: String): Boolean {
        if (host.isEmpty() || host.endsWith(".")) return false
        if (host in TRUSTED_ALIBABA_LOGIN_HOSTS) return true
        return TRUSTED_SUFFIX_ROOTS.any { root -> host == root || host.endsWith(".$root") }
    }

    private fun untrustedRedirect(): PlatformError.ParseFailed =
        PlatformError.ParseFailed(Platform.TAOBAO, UNTRUSTED_LOGIN_REDIRECT_MESSAGE)
}
