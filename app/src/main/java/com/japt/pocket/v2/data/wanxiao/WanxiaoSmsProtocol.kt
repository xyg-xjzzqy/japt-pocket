package com.japt.pocket.v2.data.wanxiao

import com.japt.pocket.v2.data.electricity.WanxiaoCrypto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.UUID
import javax.net.ssl.SSLHandshakeException

/**
 * 完美校园短信验证码 / 短信登录的纯 JVM 协议规则。
 *
 * 这里只放请求构造、设备画像、端点选择和响应解析，不依赖 Android，便于对线上真实报文做回归。
 * 协议依据（2026-12 仍在更新的公开可用客户端及本轮接口实测）：
 * - 登录族接口主域名为 app.17wanxiao.com；app.59wanmei.com 仅作为连接失败时的兜底；
 * - 短信发送使用 gainMatrixCaptcha543.action，旧 gainMatrixCaptcha.action 已不再使用；
 * - deviceId 与官方 App 一样是首装生成并固定的规范 UUID（36 字符、带连字符）；
 * - UA 里的 Android 版本 / 机型 / Build 必须与短信登录请求体里的机型描述一致；
 * - 短信发送是否受理不只看 result_，以业务码 code_ == 0 为准；短信登录成功后还必须用本次
 *   appKey 解密 data，取 user.token 作为后续校园卡请求令牌，不能直接把协商 session 当 token。
 */
internal data class WanxiaoDeviceProfile(
    val model: String,
    val androidVersion: String,
    val buildId: String,
) {
    val userAgent: String
        get() = "Dalvik/2.1.0 (Linux; U; Android $androidVersion; $model Build/$buildId)"
}

internal data class WanxiaoSmsEndpoint(
    val host: String,
    val url: String,
)

internal enum class SmsAttemptFailure {
    /** DNS、建连、TLS 握手阶段失败：请求尚未发送，可以安全换域名。 */
    PRE_SEND_CONNECTION,

    /** 主域名明确没有该路由 / 网关不存在：请求未进入业务，可以换域名。 */
    ENDPOINT_MISSING,

    /** 请求可能已送达但结果不明，或服务端已经给出限流 / 业务响应：禁止重放，避免重复发码。 */
    AMBIGUOUS_OR_REJECTED,
}

internal data class SmsBusinessOutcome(
    val ok: Boolean,
    val message: String?,
    val code: String?,
)

internal class WanxiaoSmsProtocolException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal object WanxiaoSmsProtocol {
    const val AUTH_PRIMARY_HOST = "https://app.17wanxiao.com"
    const val AUTH_FALLBACK_HOST = "https://app.59wanmei.com"
    const val SEND_PATH = "/campus/cam_iface46/gainMatrixCaptcha543.action"
    const val LOGIN_PATH = "/campus/cam_iface46/registerUsersByTelAndLoginNew.action"

    private val HOSTS = listOf(AUTH_PRIMARY_HOST, AUTH_FALLBACK_HOST)
    private val UUID_PATTERN = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun sendEndpoints(): List<WanxiaoSmsEndpoint> = HOSTS.map { WanxiaoSmsEndpoint(it, it + SEND_PATH) }

    /**
     * 短信登录优先沿用成功发出验证码的域名；该域名不可用时才尝试另一域名。
     * 只接受内置白名单，绝不把持久化值直接拼进 URL。
     */
    fun loginEndpoints(preferredHost: String?): List<WanxiaoSmsEndpoint> {
        val ordered = if (preferredHost != null && preferredHost in HOSTS) {
            listOf(preferredHost) + HOSTS.filterNot { it == preferredHost }
        } else {
            HOSTS
        }
        return ordered.map { WanxiaoSmsEndpoint(it, it + LOGIN_PATH) }
    }

    fun shouldTryNext(attemptIndex: Int, failure: SmsAttemptFailure): Boolean =
        attemptIndex >= 0 && attemptIndex < HOSTS.size - 1 &&
            (failure == SmsAttemptFailure.PRE_SEND_CONNECTION || failure == SmsAttemptFailure.ENDPOINT_MISSING)

    fun classifyHttpFailure(statusCode: Int): SmsAttemptFailure = when (statusCode) {
        404, 405, 410, 421 -> SmsAttemptFailure.ENDPOINT_MISSING
        400, 401, 403, 422 -> SmsAttemptFailure.AMBIGUOUS_OR_REJECTED
        else -> SmsAttemptFailure.AMBIGUOUS_OR_REJECTED
    }

    fun classifyNetworkFailure(cause: Throwable?): SmsAttemptFailure = when (cause) {
        is UnknownHostException,
        is ConnectException,
        is NoRouteToHostException,
        is SSLHandshakeException,
        -> SmsAttemptFailure.PRE_SEND_CONNECTION
        // 读超时、连接被重置等可能发生在服务端已受理之后，不能换域名重放。
        else -> SmsAttemptFailure.AMBIGUOUS_OR_REJECTED
    }

    /** 仅接受标准 8-4-4-4-12 的 UUID；仓库历史写入的 16 位去连字符值必须迁移。 */
    fun canonicalDeviceId(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (!UUID_PATTERN.matches(trimmed)) return null
        return runCatching { UUID.fromString(trimmed).toString() }.getOrNull()
    }

    /** 与官方客户端一致：首装生成规范 UUID 后固定使用，不再每次请求随机换设备。 */
    fun newDeviceId(): String = UUID.randomUUID().toString()

    fun deviceProfile(model: String?, androidVersion: String?, buildId: String?): WanxiaoDeviceProfile =
        WanxiaoDeviceProfile(
            model = sanitizeAscii(model).ifEmpty { "Android" },
            androidVersion = sanitizeAscii(androidVersion).ifEmpty { "14" },
            buildId = sanitizeAscii(buildId).ifEmpty { "build" },
        )

    /** 只保留可打印 ASCII，空格转下划线，避免个别 ROM 的异常字符破坏 UA / JSON。 */
    private fun sanitizeAscii(raw: String?): String = buildString {
        raw?.trim().orEmpty().forEach { c ->
            if (c.code in 0x20..0x7E) append(if (c == ' ') '_' else c)
        }
    }

    fun buildSmsSendPayload(deviceId: String, phone: String): String = buildJsonObjectText {
        putString("action", "registAndLogin")
        putBoolean("confirm", false)
        putString("deviceId", deviceId)
        putString("mobile", phone)
        putString("requestMethod", "cam_iface46/gainMatrixCaptcha543.action")
        putString("type", "sms")
    }

    fun buildSmsLoginPayload(
        deviceId: String,
        phone: String,
        code: String,
        profile: WanxiaoDeviceProfile,
    ): String = buildJsonObjectText {
        putString("appCode", "M002")
        putString("deviceId", deviceId)
        putString("netWork", "wifi")
        putString("qudao", "tencent")
        putString("requestMethod", "cam_iface46/registerUsersByTelAndLoginNew.action")
        putString("shebeixinghao", profile.model)
        putString("sms", code)
        putString("systemType", "android")
        putString("telephoneInfo", "12")
        putString("telephoneModel", profile.model)
        putString("mobile", phone)
        putNumber("wanxiaoVersion", WANXIAO_VERSION)
    }

    fun buildPasswordLoginPayload(
        deviceId: String,
        phone: String,
        encryptedChars: List<String>,
        profile: WanxiaoDeviceProfile,
    ): String = buildJsonObjectText {
        putString("appCode", "M002")
        putString("deviceId", deviceId)
        putString("netWork", "wifi")
        putStringArray("password", encryptedChars)
        putString("qudao", "tencent")
        putString("requestMethod", "cam_iface46/loginnew.action")
        putString("shebeixinghao", profile.model)
        putString("systemType", "android")
        putString("telephoneInfo", "12")
        putString("telephoneModel", profile.model)
        putString("type", "1")
        putString("userName", phone)
        putNumber("wanxiaoVersion", WANXIAO_VERSION)
        putString("yunyingshang", "07")
    }

    /**
     * 短信接口业务结果：
     * - code_ 必须是数值/字符串 0；
     * - 若服务端同时返回 result_，则不得显式为 false 或其他非 true 值；
     * - 只有 result_=true 而缺 code_（旧网关假成功）不算成功。
     */
    fun evaluateBusiness(obj: JsonObject, failureFallback: String): SmsBusinessOutcome {
        val code = primitiveText(obj["code_"])
        val result = primitiveText(obj["result_"])
        val message = primitiveText(obj["message_"])
        val codeOk = code == "0"
        val resultContradicts = result != null && !result.equals("true", ignoreCase = true)
        val ok = codeOk && !resultContradicts
        val acceptedFailure = code != null || resultContradicts
        return SmsBusinessOutcome(
            ok = ok,
            // 只有 result_=true 的旧式假成功即便带“成功”文案也不能透传为错误提示。
            message = if (ok) message else if (acceptedFailure) message ?: failureFallback else failureFallback,
            code = code,
        )
    }

    /**
     * 校验短信登录成功响应：data 应为 Base64(3DES-CBC(appKey 明文字节前 24 字节, IV=66666666))，
     * 明文为带非空 user.token 的 JSON 对象。
     *
     * 注意：这里返回的 user.token 仅用于确认登录应答完整。后续 YKT/云缴费接口沿用握手
     * session 作为授权令牌（参考公开客户端 bath 的 MainActivity 与 charge、以及本项目
     * ElectricityRepository 的既有约定），不能在调用方用本返回值替换 session。
     */
    fun parseSmsLoginUserToken(response: JsonObject, appKey: String): String {
        if (appKey.toByteArray(Charsets.UTF_8).size < 24) {
            throw WanxiaoSmsProtocolException("完美校园会话密钥无效，请重新获取验证码")
        }
        val encrypted = primitiveText(response["data"])
            ?: throw WanxiaoSmsProtocolException("完美校园短信登录响应缺少 data，请重试")
        val plain = try {
            WanxiaoCrypto.des3Decrypt(encrypted, appKey)
        } catch (e: Exception) {
            throw WanxiaoSmsProtocolException("完美校园短信登录响应解密失败，请重新获取验证码", e)
        }
        val root = try {
            json.parseToJsonElement(plain.replace("\r", "").trim()) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: throw WanxiaoSmsProtocolException("完美校园短信登录响应格式异常，请重试")
        val user = root["user"] as? JsonObject
            ?: throw WanxiaoSmsProtocolException("完美校园短信登录响应缺少用户信息，请重试")
        val token = primitiveText(user["token"])
            ?: throw WanxiaoSmsProtocolException("完美校园短信登录响应缺少登录令牌，请重试")
        return token
    }

    private fun primitiveText(el: kotlinx.serialization.json.JsonElement?): String? =
        (el as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

    private const val WANXIAO_VERSION = 10583101

    private inline fun buildJsonObjectText(block: WanxiaoJsonBuilder.() -> Unit): String =
        WanxiaoJsonBuilder().apply(block).build()

    /** 很小的有序 JSON 构造器，避免为了纯协议测试再引入 Android 侧依赖。 */
    private class WanxiaoJsonBuilder {
        private val fields = mutableListOf<String>()

        fun putString(key: String, value: String) {
            fields += "\"${escape(key)}\":\"${escape(value)}\""
        }

        fun putNumber(key: String, value: Int) {
            fields += "\"${escape(key)}\":$value"
        }

        fun putBoolean(key: String, value: Boolean) {
            fields += "\"${escape(key)}\":$value"
        }

        fun putStringArray(key: String, values: List<String>) {
            fields += "\"${escape(key)}\":[" + values.joinToString(",") { "\"${escape(it)}\"" } + "]"
        }

        fun build(): String = fields.joinToString(prefix = "{", postfix = "}", separator = ",")

        private fun escape(raw: String): String = buildString(raw.length + 8) {
            raw.forEach { c ->
                when (c) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
                }
            }
        }
    }
}
