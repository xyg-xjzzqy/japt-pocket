package com.japt.pocket.v2.data.auth

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.crypto.Crypto
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.CasHttp
import com.japt.pocket.v2.domain.auth.TGT_GONE_MESSAGE
import com.japt.pocket.v2.domain.auth.looksLikeTgtGone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.interfaces.RSAPublicKey
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CasClient @Inject constructor(
    @CasHttp private val client: OkHttpClient,
    private val json: Json,
) {
    @Serializable
    private data class TicketResponse(
        val meta: Meta? = null,
        val data: TicketData? = null,
        val tgt: String? = null,
        val ticket: String? = null,
    )

    @Serializable
    private data class Meta(
        val success: Boolean = false,
        val statusCode: Int = 0,
        val message: String? = null,
    )

    @Serializable
    private data class TicketData(
        val code: String? = null,
        val data: String? = null,
        val userId: String? = null,
        val tgt: String? = null,
        val ticket: String? = null,
    )

    @Serializable
    private data class KaptchaResponse(
        val kaptchaType: String? = null,
        val uid: String? = null,
        val content: String? = null,
    )

    data class Captcha(val uid: String, val content: String)
    data class LoginResult(val tgt: String, val ticket: String?)

    private var publicKey: RSAPublicKey? = null

    suspend fun fetchKaptcha(): Captcha? = withContext(Dispatchers.IO) {
        val body = execute(Request.Builder().url(KAPTCHA_URL).get().build())
        val parsed = runCatching { json.decodeFromString<KaptchaResponse>(body) }.getOrNull()
        val uid = parsed?.uid
        val content = parsed?.content
        if (uid.isNullOrBlank() || content.isNullOrBlank()) null else Captcha(uid, content)
    }

    suspend fun login(
        account: String,
        password: String,
        service: String? = SchoolConfig.CAS_DEFAULT_SERVICE,
        captcha: Captcha? = null,
        captchaCode: String? = null,
        otpCode: String? = null,
    ): LoginResult = withContext(Dispatchers.IO) {
        val secret = Crypto.encryptRawHex(password, ensurePublicKey())
        val form = FormBody.Builder()
            .add("username", account)
            .add("password", secret)
            .add("loginType", "")
        if (!service.isNullOrBlank()) form.add("service", service)
        if (captcha != null) {
            form.add("id", captcha.uid)
            form.add("code", captchaCode.orEmpty())
        }
        if (!otpCode.isNullOrBlank()) form.add("otpcode", otpCode)

        val body = execute(
            Request.Builder()
                .url(TICKETS_URL)
                .header("User-Agent", UA_APP)
                .post(form.build())
                .build(),
        )
        val env = runCatching { json.decodeFromString<TicketResponse>(body) }
            .getOrNull() ?: throw AppError.Parse("统一认证返回无法解析的内容")

        val tgt = env.tgt ?: env.data?.tgt
        if (!tgt.isNullOrBlank()) {
            return@withContext LoginResult(tgt, env.ticket ?: env.data?.ticket)
        }

        val code = env.data?.code.orEmpty()
        when {
            code.contains("PASS", ignoreCase = true) || code.contains("CREDENTIAL", ignoreCase = true) ->
                throw AppError.BadCredentials("学号或密码错误（code=$code）")

            code.contains("KAPTCHA", ignoreCase = true) ||
                code.contains("CAPTCHA", ignoreCase = true) ||
                code.contains("VALID", ignoreCase = true) ||
                code.contains("VERIFY", ignoreCase = true) ||
                code.contains("CODEFALSE") ->
                throw AppError.CaptchaRequired("图形验证码错误或已失效，请刷新后重试")

            code.contains("OTP", ignoreCase = true) ->
                throw AppError.OtpRequired("账号已开启二次验证，请输入动态口令")

            code.isBlank() ->
                throw AppError.Parse("统一认证未返回票据（status=${env.meta?.statusCode}）")

            else -> throw AppError.Server(env.meta?.statusCode ?: 0, "登录失败（code=$code）")
        }
    }

    /**
     * 用 CAS TGT 签发目标业务系统的 ST。
     * 新教务（Jwxt 单点入口）除 service 外还要求 `loginToken=loginToken`，其余业务不传该参数。
     */
    suspend fun serviceTicket(tgt: String, service: String, loginToken: String? = null): String = withContext(Dispatchers.IO) {
        val formBuilder = FormBody.Builder().add("service", service)
        if (!loginToken.isNullOrBlank()) formBuilder.add("loginToken", loginToken)
        val form = formBuilder.build()
        val body = try {
            execute(
                Request.Builder()
                    .url("$TICKETS_URL/$tgt")
                    .header("User-Agent", UA_APP)
                    .post(form)
                    .build(),
            )
        } catch (e: AppError.Server) {
            if (looksLikeTgtGone(e.message.orEmpty(), e.code)) {
                throw AppError.ReLoginRequired(TGT_GONE_MESSAGE)
            }
            throw e
        }
        val ticket = body.trim()
        if (ticket.startsWith("ST-", ignoreCase = true)) return@withContext ticket
        throw AppError.ReLoginRequired(TGT_GONE_MESSAGE)
    }

    private fun ensurePublicKey(): RSAPublicKey =
        publicKey ?: Crypto.rsaPublicKeyFromHex(RSA_MODULUS, RSA_EXPONENT).also { publicKey = it }

    private fun execute(request: Request): String = try {
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val serverMsg = Regex("\"message\"\\s*:\\s*\"([^\"]*)\"")
                    .find(body)?.groupValues?.get(1)
                val detail = buildString {
                    append("HTTP ${response.code}")
                    when {
                        !serverMsg.isNullOrBlank() -> append("：").append(serverMsg)
                        body.isNotBlank() -> append("：").append(body.replace(Regex("\\s+"), " ").take(120))
                    }
                }
                throw AppError.Server(response.code, detail)
            }
            body
        }
    } catch (e: AppError) {
        throw e
    } catch (e: IOException) {
        throw AppError.Network("无法连接学校统一认证服务，请检查网络", e)
    }

    companion object {
        private const val TICKETS_URL = "${SchoolConfig.CAS_BASE}/v1/tickets"
        private const val KAPTCHA_URL = "${SchoolConfig.CAS_BASE}/kaptcha"
        private const val UA_APP =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"
        private const val RSA_EXPONENT = "010001"
        private const val RSA_MODULUS =
            "00b5eeb166e069920e80bebd1fea4829d3d1f3216f2aabe79b6c47a3c18dcee5fd22c2e7ac519cab59198ece036dcf289ea8201e2a0b9ded307f8fb704136eaeb670286f5ad44e691005ba9ea5af04ada5367cd724b5a26fdb5120cc95b6431604bd219c6b7d83a6f8f24b43918ea988a76f93c333aa5a20991493d4eb1117e7b1"
    }
}
