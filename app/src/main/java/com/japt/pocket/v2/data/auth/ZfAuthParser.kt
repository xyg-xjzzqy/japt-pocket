package com.japt.pocket.v2.data.auth

import com.japt.pocket.v2.core.config.SchoolConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 正方教务（jwglxt）原生登录页面的纯解析逻辑，100% JVM 可单测。
 */
object ZfAuthParser {

    @Serializable
    data class PublicKeyPayload(
        val modulus: String = "",
        val exponent: String = "",
    )

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val CSRF_PATTERNS = listOf(
        Regex("""<input[^>]*name\s*=\s*["']csrftoken["'][^>]*value\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE),
        Regex("""<input[^>]*value\s*=\s*["']([^"']+)["'][^>]*name\s*=\s*["']csrftoken["']""", RegexOption.IGNORE_CASE),
        Regex("""id\s*=\s*["']csrftoken["'][^>]*value\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE),
    )

    private val TIPS_PATTERN = Regex(
        """<p[^>]*id\s*=\s*["']tips["'][^>]*>(.*?)</p>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    private val CAPTCHA_HINTS = listOf("yzm", "kaptcha", "验证码", "captcha", "slide")

    fun extractCsrfToken(html: String): String? =
        CSRF_PATTERNS.firstNotNullOfOrNull { it.find(html)?.groupValues?.getOrNull(1)?.trim() }
            ?.takeIf { it.isNotBlank() }

    fun parsePublicKey(rawJson: String): PublicKeyPayload? {
        val parsed = runCatching { json.decodeFromString<PublicKeyPayload>(rawJson) }.getOrNull()
            ?: return null
        return parsed.takeIf { it.modulus.isNotBlank() && it.exponent.isNotBlank() }
    }

    /**
     * 检查登录页 HTML 是否显式开启了可见的验证码/滑块（开启时引导原生验证码输入框，不盲提交）。
     * 先剥离 HTML 注释与脚本，并忽略 hidden / display:none 的模板占位节点，避免误判。
     */
    fun requiresCaptchaOnPage(html: String): Boolean {
        val visible = html
            .replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("""<script\b[^>]*>.*?</script\s*>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), " ")
            .replace(Regex("""<div[^>]*style\s*=\s*["'][^"']*display\s*:\s*none[^"']*["'][^>]*>.*?</div>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), " ")
        val hasVisibleYzmInput = Regex("""<input\b[^>]*name\s*=\s*["']yzm["'][^>]*>""", RegexOption.IGNORE_CASE)
            .findAll(visible)
            .any { m ->
                val tag = m.value
                !Regex("""type\s*=\s*["']?hidden["']?""", RegexOption.IGNORE_CASE).containsMatchIn(tag) &&
                    !Regex("""display\s*:\s*none""", RegexOption.IGNORE_CASE).containsMatchIn(tag)
            }
        val hasVisibleKaptchaImg = Regex("""<img\b[^>]*(?:id|src)\s*=\s*["'][^"']*kaptcha[^"']*["'][^>]*>""", RegexOption.IGNORE_CASE)
            .findAll(visible)
            .any { m -> !Regex("""display\s*:\s*none""", RegexOption.IGNORE_CASE).containsMatchIn(m.value) }
        return hasVisibleYzmInput || hasVisibleKaptchaImg
    }

    fun isLoginSuccessRedirect(location: String?, finalUrl: String?): Boolean {
        val candidate = listOfNotNull(location, finalUrl).joinToString(" ")
        if (candidate.contains(SchoolConfig.ZF_HOME_MARK, ignoreCase = true)) return true
        if (location != null &&
            !location.contains(SchoolConfig.ZF_LOCAL_LOGIN_MARK, ignoreCase = true) &&
            location.contains("/jwglxt/", ignoreCase = true)
        ) {
            return true
        }
        return false
    }

    /**
     * 判断重定向链最终落地点是否已进入正方教务已登录态：
     * 吉职正方 V9 登录成功后会先 `302 -> /jwglxt/xtgl/login_slogin.html` 并签发新 `JSESSIONID`，
     * 再由第二跳 `302 -> /jwglxt/xtgl/index_initMenu.html` 落地到 `200 OK`。
     */
    fun isAuthenticatedLanding(finalUrl: String, html: String): Boolean {
        if (finalUrl.contains(SchoolConfig.ZF_HOME_MARK, ignoreCase = true)) return true
        if (finalUrl.contains(SchoolConfig.ZF_LOCAL_LOGIN_MARK, ignoreCase = true)) return false
        if (!finalUrl.contains("/jwglxt/", ignoreCase = true)) return false
        val hasLoginForm = Regex("""<input\b[^>]*name\s*=\s*["']yhm["']""", RegexOption.IGNORE_CASE)
            .containsMatchIn(html)
        return !hasLoginForm
    }

    fun extractErrorHint(html: String): String? {
        val raw = TIPS_PATTERN.find(html)?.groupValues?.getOrNull(1) ?: return null
        return raw.replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .takeIf { it.isNotBlank() }
    }

    fun looksLikeCaptchaError(hint: String?): Boolean =
        !hint.isNullOrBlank() && CAPTCHA_HINTS.any { hint.contains(it, ignoreCase = true) }

    fun looksLikeCredentialError(hint: String?): Boolean {
        if (hint.isNullOrBlank()) return false
        return hint.contains("用户名或密码", ignoreCase = true) ||
            hint.contains("密码不正确", ignoreCase = true) ||
            hint.contains("密码错误", ignoreCase = true) ||
            hint.contains("账号不存在", ignoreCase = true)
    }
}
