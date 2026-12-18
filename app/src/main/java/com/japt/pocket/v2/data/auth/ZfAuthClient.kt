package com.japt.pocket.v2.data.auth

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.crypto.Crypto
import com.japt.pocket.v2.core.network.AppUserAgent
import com.japt.pocket.v2.core.network.MemoryCookieJar
import com.japt.pocket.v2.core.network.ZfCookies
import com.japt.pocket.v2.core.network.ZfProbeHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ZfLoginOutcome {
    data object Success : ZfLoginOutcome
    data class BadCredentials(val message: String) : ZfLoginOutcome
    data class CaptchaRequired(val message: String, val captchaBytes: ByteArray) : ZfLoginOutcome
    data class Error(val message: String) : ZfLoginOutcome
}

/**
 * 正方教务 100% 纯原生 RSA 直登客户端（零 WebView / CookieManager 依赖）。
 *
 * 实测吉职正方 V9 完整链路：
 * 1. `GET /xtgl/login_slogin.html` 拿干净的 `JSESSIONID`、`route` 与 `csrftoken`；
 * 2. `GET /xtgl/login_getPublicKey.html` 拿 Base64 RSA 公钥；
 * 3. 若学校要求图形验证码，原生拉取 `GET /jwglxt/kaptcha` 图片字节由 Compose 直接渲染，并在同一会话内提交 `yzm`；
 * 4. `POST /xtgl/login_logoutAccount.html` 后提交加密密码表单（绝不静默重试防锁号）；
 * 5. 沿 `probeHttp` 追踪正方 V9 两跳 `302 -> login_slogin(签发新JSESSIONID) -> 302 index_initMenu -> 200 OK`；
 * 6. 成功后的 `JSESSIONID` 与 `route` 已由 `@ZfCookies` 自动 AES-256-GCM 加密落盘，冷启动免重登。
 */
@Singleton
class ZfAuthClient @Inject constructor(
    @ZfProbeHttp private val probeHttp: OkHttpClient,
    @ZfCookies private val cookieJar: MemoryCookieJar,
    private val uaHolder: AppUserAgent,
) {
    private data class PendingLogin(
        val csrf: String,
        val modulus: String,
        val exponent: String,
    )

    @Volatile
    private var pendingLogin: PendingLogin? = null

    /** 在当前正方登录会话上刷新原生图形验证码（`/jwglxt/kaptcha`）。 */
    suspend fun fetchCaptchaImage(): ByteArray? = withContext(Dispatchers.IO) {
        val ua = uaHolder.resolveOrFallback()
        if (pendingLogin == null) {
            runCatching { prepareSession(ua) }
        }
        downloadKaptcha(ua)
    }

    suspend fun loginNative(
        account: String,
        password: String,
        captchaCode: String? = null,
    ): ZfLoginOutcome = withContext(Dispatchers.IO) {
        val ua = uaHolder.resolveOrFallback()
        val trimmedCode = captchaCode?.trim().orEmpty()
        try {
            val cachedPending = pendingLogin
            val session = if (trimmedCode.isNotEmpty() && cachedPending != null) {
                cachedPending
            } else {
                pendingLogin = null
                cookieJar.clear()
                when (val prep = prepareSession(ua)) {
                    is PrepOutcome.AlreadySignedIn -> return@withContext ZfLoginOutcome.Success
                    is PrepOutcome.NeedsCaptcha -> {
                        pendingLogin = prep.pending
                        return@withContext ZfLoginOutcome.CaptchaRequired(
                            message = "教务系统当前要求输入图形验证码",
                            captchaBytes = prep.captchaBytes,
                        )
                    }
                    is PrepOutcome.Failed -> {
                        cookieJar.clear()
                        return@withContext ZfLoginOutcome.Error(prep.reason)
                    }
                    is PrepOutcome.Ready -> prep.pending
                }
            }

            val encryptedPassword = runCatching {
                Crypto.encryptZfPassword(password, session.modulus, session.exponent)
            }.getOrElse {
                pendingLogin = null
                cookieJar.clear()
                return@withContext ZfLoginOutcome.Error("密码加密异常，请重试。")
            }

            // 复刻线上 login.js yhdl() 登录前清理旧会话（非阻塞容错）
            runCatching {
                probeHttp.newCall(
                    Request.Builder()
                        .url("${SchoolConfig.ZF_BASE}/xtgl/login_logoutAccount.html")
                        .header("User-Agent", ua)
                        .header("Referer", SchoolConfig.ZF_LOGIN_URL)
                        .header("Origin", ZF_ORIGIN)
                        .header("X-Requested-With", "XMLHttpRequest")
                        .post(FormBody.Builder().add("csrfTokenLogout", "").build())
                        .build(),
                ).execute().close()
            }

            val formBuilder = FormBody.Builder()
                .add("csrftoken", session.csrf)
                .add("language", "zh_CN")
                .add("ydType", "")
                .add("yhm", account)
                .add("mm", encryptedPassword)
                .add("mm", encryptedPassword)
            if (trimmedCode.isNotEmpty()) {
                formBuilder.add("yzm", trimmedCode)
            }

            val postReq = Request.Builder()
                .url("${SchoolConfig.ZF_LOGIN_URL}?time=${System.currentTimeMillis()}")
                .header("User-Agent", ua)
                .header("Referer", SchoolConfig.ZF_LOGIN_URL)
                .header("Origin", ZF_ORIGIN)
                .header("Accept", ACCEPT_HTML)
                .post(formBuilder.build())
                .build()

            val landed = executeAndFollow(postReq, ua = ua)
            if (landed.code in 200..299 && ZfAuthParser.isAuthenticatedLanding(landed.finalUrl, landed.body)) {
                pendingLogin = null
                return@withContext ZfLoginOutcome.Success
            }

            val hint = ZfAuthParser.extractErrorHint(landed.body)
            val pageNeedsCaptcha = ZfAuthParser.requiresCaptchaOnPage(landed.body) ||
                ZfAuthParser.looksLikeCaptchaError(hint)

            if (pageNeedsCaptcha) {
                val freshCsrf = ZfAuthParser.extractCsrfToken(landed.body) ?: session.csrf
                val freshKey = fetchPublicKey(ua) ?: ZfAuthParser.PublicKeyPayload(session.modulus, session.exponent)
                pendingLogin = PendingLogin(freshCsrf, freshKey.modulus, freshKey.exponent)
                val img = downloadKaptcha(ua)
                if (img != null && img.isNotEmpty()) {
                    return@withContext ZfLoginOutcome.CaptchaRequired(
                        message = hint?.takeIf { it.isNotBlank() } ?: "请输入正方教务图形验证码",
                        captchaBytes = img,
                    )
                }
            }

            pendingLogin = null
            cookieJar.clear()
            when {
                ZfAuthParser.looksLikeCredentialError(hint) ->
                    ZfLoginOutcome.BadCredentials(hint ?: "教务学号或密码错误，请核对后再试")

                !hint.isNullOrBlank() ->
                    ZfLoginOutcome.Error("教务提示：$hint")

                else ->
                    ZfLoginOutcome.Error("正方教务直登未完成（HTTP ${landed.code}），请稍后重试。")
            }
        } catch (e: IOException) {
            pendingLogin = null
            cookieJar.clear()
            ZfLoginOutcome.Error("连接正方教务失败（${e.message ?: "网络异常"}），请检查网络后重试。")
        }
    }

    private sealed interface PrepOutcome {
        data object AlreadySignedIn : PrepOutcome
        data class Ready(val pending: PendingLogin) : PrepOutcome
        data class NeedsCaptcha(val pending: PendingLogin, val captchaBytes: ByteArray) : PrepOutcome
        data class Failed(val reason: String) : PrepOutcome
    }

    private fun prepareSession(ua: String): PrepOutcome {
        val step1 = executeAndFollow(
            Request.Builder()
                .url(SchoolConfig.ZF_LOGIN_URL)
                .header("User-Agent", ua)
                .header("Accept", ACCEPT_HTML)
                .get()
                .build(),
            ua = ua,
        )
        if (step1.code in 200..299 && ZfAuthParser.isAuthenticatedLanding(step1.finalUrl, step1.body)) {
            return PrepOutcome.AlreadySignedIn
        }
        val csrf = ZfAuthParser.extractCsrfToken(step1.body)
            ?: return PrepOutcome.Failed("未能在教务登录页读取安全令牌，请稍后重试。")
        val key = fetchPublicKey(ua)
            ?: return PrepOutcome.Failed("未能读取教务加密公钥，请稍后重试。")
        val pending = PendingLogin(csrf, key.modulus, key.exponent)
        if (ZfAuthParser.requiresCaptchaOnPage(step1.body)) {
            val img = downloadKaptcha(ua)
            if (img != null && img.isNotEmpty()) {
                return PrepOutcome.NeedsCaptcha(pending, img)
            }
        }
        return PrepOutcome.Ready(pending)
    }

    private fun fetchPublicKey(ua: String): ZfAuthParser.PublicKeyPayload? {
        val pkUrl = "${SchoolConfig.ZF_BASE}${SchoolConfig.ZF_PUBLIC_KEY_PATH}?time=${System.currentTimeMillis()}"
        val pkJson = probeHttp.newCall(
            Request.Builder()
                .url(pkUrl)
                .header("User-Agent", ua)
                .header("Referer", SchoolConfig.ZF_LOGIN_URL)
                .header("X-Requested-With", "XMLHttpRequest")
                .get()
                .build(),
        ).execute().use { it.body?.string().orEmpty() }
        return ZfAuthParser.parsePublicKey(pkJson)
    }

    private fun downloadKaptcha(ua: String): ByteArray? = runCatching {
        probeHttp.newCall(
            Request.Builder()
                .url("${SchoolConfig.ZF_BASE}/kaptcha?time=${System.currentTimeMillis()}")
                .header("User-Agent", ua)
                .header("Referer", SchoolConfig.ZF_LOGIN_URL)
                .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                .get()
                .build(),
        ).execute().use { resp ->
            if (resp.isSuccessful) resp.body?.bytes()?.takeIf { it.isNotEmpty() } else null
        }
    }.getOrNull()

    private data class FollowResult(
        val code: Int,
        val finalUrl: String,
        val body: String,
    )

    /**
     * 逐跳跟随 3xx 重定向，完整兼容正方 V9 `POST login -> 302 login_slogin(发新JSESSIONID) -> 302 index_initMenu -> 200` 两阶段跳转。
     */
    private fun executeAndFollow(initial: Request, ua: String, maxHops: Int = 6): FollowResult {
        var req = initial
        var code = 0
        var finalUrl = initial.url.toString()
        var body = ""
        for (hop in 0..maxHops) {
            var nextLocation: String? = null
            probeHttp.newCall(req).execute().use { resp ->
                code = resp.code
                finalUrl = resp.request.url.toString()
                nextLocation = resp.header("Location")
                body = if (code in 300..399 && !nextLocation.isNullOrBlank()) "" else resp.body?.string().orEmpty()
            }
            if (code !in 300..399 || nextLocation.isNullOrBlank() || hop == maxHops) {
                break
            }
            val nextUrl = resolveUrl(nextLocation.orEmpty())
            req = Request.Builder()
                .url(nextUrl)
                .header("User-Agent", ua)
                .header("Referer", finalUrl)
                .header("Accept", ACCEPT_HTML)
                .get()
                .build()
        }
        return FollowResult(code = code, finalUrl = finalUrl, body = body)
    }

    private fun resolveUrl(location: String): String = when {
        location.startsWith("http://", ignoreCase = true) || location.startsWith("https://", ignoreCase = true) -> location
        location.startsWith("/") -> "$ZF_ORIGIN$location"
        else -> "${SchoolConfig.ZF_BASE}/$location"
    }

    companion object {
        private const val ZF_ORIGIN = "https://jwxt.japt.com.cn"
        private const val ACCEPT_HTML =
            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
    }
}
