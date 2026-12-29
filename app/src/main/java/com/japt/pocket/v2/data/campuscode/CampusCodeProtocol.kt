package com.japt.pocket.v2.data.campuscode

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * 吉职码（完美校园虚拟卡 `hub.17wanxiao.com` + `ecardh5.17wanxiao.com/ecardh5/bootcallback` + WebSocket）
 * 纯 JVM 协议解析器与校验逻辑，无 Android 依赖，可直接由单元测试全量覆盖。
 */
object CampusCodeProtocol {

    const val FLAG_WANXIAO_ECARDH5 = "wanxiao_ecardh5"
    const val ECARD_FUNC_2D_CODE = "HB_2DCode"
    const val DEFAULT_REFRESH_SECONDS = 30
    const val MIN_REFRESH_SECONDS = 15
    const val MAX_REFRESH_SECONDS = 300

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val LIGHT_DATA_SINGLE_REGEX = Regex("""data\s*:\s*'(data=\{[^']+\})'""")
    private val LIGHT_DATA_DOUBLE_REGEX = Regex("""data\s*:\s*"(data=\{[^"]+\})"""")
    private val HTML_ERROR_P_REGEX = Regex("""<p[^>]*>([^<]+)</p>""", RegexOption.IGNORE_CASE)

    data class RedirectResult(
        val ok: Boolean,
        val url: String = "",
        val message: String = "",
        val sessionExpired: Boolean = false,
    )

    data class BootEnvelope(
        val ok: Boolean,
        val code: Int? = null,
        val message: String = "",
        val data: JsonElement? = null,
        val root: JsonObject? = null,
        val sessionExpired: Boolean = false,
    )

    sealed interface WsEvent {
        data object LoginOk : WsEvent
        data object Ping : WsEvent
        data class PayResult(val result: CampusCodePayResult) : WsEvent
        data object Ignored : WsEvent
    }

    /** 从 `hub.17wanxiao.com/bsacs/light.action` 返回页面提取 `redirect.action` 的 `data=...` 表单载荷。 */
    fun extractLightRedirectData(html: String): String {
        val matched = (LIGHT_DATA_SINGLE_REGEX.find(html) ?: LIGHT_DATA_DOUBLE_REGEX.find(html))
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
        if (!matched.isNullOrBlank()) return matched
        return """data={"ecardFunc":"$ECARD_FUNC_2D_CODE","flag":"$FLAG_WANXIAO_ECARDH5"}"""
    }

    /** 从 `hub.17wanxiao.com` 的 B 系统提示 HTML 页提取可读错误文案。 */
    fun extractHtmlTipMessage(html: String): String {
        val text = HTML_ERROR_P_REGEX.findAll(html)
            .map { it.groupValues[1].trim() }
            .firstOrNull { it.isNotBlank() }
        return text.orEmpty()
    }

    fun parseRedirectResult(raw: String): RedirectResult {
        val trimmed = raw.trim()
        if (trimmed.startsWith("<")) {
            val tip = extractHtmlTipMessage(trimmed)
            return RedirectResult(
                ok = false,
                message = tip.ifBlank { "校园码入口跳转异常" },
                sessionExpired = looksLikeSessionExpired(tip),
            )
        }
        val obj = runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
            ?: return RedirectResult(ok = false, message = "校园码跳转响应格式异常")
        val error = obj.bool("error") ?: false
        val url = obj.str("url").orEmpty().trim()
        val msg = obj.str("message").orEmpty().ifBlank {
            obj.str("errorPage")?.let(::extractHtmlTipMessage).orEmpty()
        }
        if (!error && url.startsWith("http", ignoreCase = true)) {
            return RedirectResult(ok = true, url = url, message = msg)
        }
        return RedirectResult(
            ok = false,
            url = url,
            message = msg.ifBlank { "未获取到校园码会话地址" },
            sessionExpired = looksLikeSessionExpired(msg),
        )
    }

    fun parseBootEnvelope(raw: String): BootEnvelope {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return BootEnvelope(ok = false, message = "校园码服务返回为空")
        }
        if (trimmed.startsWith("<")) {
            val tip = extractHtmlTipMessage(trimmed)
            return BootEnvelope(
                ok = false,
                message = tip.ifBlank { "校园码会话已过期，请刷新重试" },
                sessionExpired = true,
            )
        }
        val obj = runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
            ?: return BootEnvelope(ok = false, message = "校园码接口返回非 JSON 数据")
        val code = obj.int("code_") ?: obj.int("code")
        val resultFlag = obj.bool("result_") ?: false
        val successFlag = obj.bool("success") ?: false
        // 明确返回非 0 错误码时绝不因 result_/success 冲突而被当作成功。
        val ok = if (code != null) code == 0 else (successFlag || resultFlag)
        val msg = obj.str("message_").orEmpty().ifBlank { obj.str("message").orEmpty() }
        val permissionDenied = msg.contains("没有该功能权限") || msg.contains("无权限")
        val expired = !ok && !permissionDenied && (
            code == 998 ||
                code == 4001 ||
                looksLikeSessionExpired(msg)
            )
        return BootEnvelope(
            ok = ok,
            code = code,
            message = msg,
            data = obj["data"],
            root = obj,
            sessionExpired = expired,
        )
    }

    fun parseUserInfo(env: BootEnvelope, fullOutId: String = ""): CampusCodeUserInfo {
        val obj = (env.data as? JsonObject) ?: env.root ?: return CampusCodeUserInfo()
        val vcDoc = obj["vcDoc"] as? JsonObject
        val tips = buildList {
            (vcDoc?.get("pwdPageRows") as? JsonArray)?.forEach { item ->
                (item as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }?.let(::add)
            }
            vcDoc?.str("pwdInputTitle")?.trim()?.takeIf { it.isNotBlank() }?.let(::add)
        }
        val outId = obj.str("outid").orEmpty().ifBlank { obj.str("stuNo").orEmpty() }
        return CampusCodeUserInfo(
            name = obj.str("name").orEmpty(),
            outId = outId,
            fullOutId = fullOutId.ifBlank { outId },
            schoolId = obj.str("school_id").orEmpty().ifBlank { obj.str("schoolId").orEmpty() },
            customerId = obj.str("customer_id").orEmpty().ifBlank { obj.str("customerId").orEmpty() },
            hideStudentNo = obj.bool("vcardStuNoHide") ?: false,
            rsaPublicKey = obj.str("rsaPublicKey").orEmpty(),
            superCode = obj.bool("superCode") ?: false,
            pageTitle = vcDoc?.str("qrPageTitle")?.takeIf { it.isNotBlank() } ?: "吉职码",
            pwdPageTitle = vcDoc?.str("pwdPageTitle").orEmpty(),
            pwdTips = tips,
        )
    }

    fun parseOnlyOutId(env: BootEnvelope): String {
        val rootOut = env.root?.str("outid").orEmpty()
        if (rootOut.isNotBlank()) return rootOut
        return (env.data as? JsonObject)?.str("outid").orEmpty()
    }

    /** `VCARD_SECURITY_VALIDATE`: code == 1 时需先完成预留手机号短信核验。 */
    fun parseSecurityValidate(env: BootEnvelope): Pair<Boolean, String> {
        val obj = env.data as? JsonObject ?: return false to ""
        val needSms = obj.int("code") == 1
        val mobile = obj.str("mobile").orEmpty().trim()
        return needSms to mobile
    }

    fun parseDeviceId(env: BootEnvelope): String {
        val obj = env.data as? JsonObject ?: env.root ?: return ""
        return obj.str("deviceid").orEmpty().ifBlank { obj.str("deviceId").orEmpty() }.trim()
    }

    /** 返回 `(isActivated, agreementAccepted)`；与 `securityVerification.js` 保持一致。 */
    fun parseActiveStatus(env: BootEnvelope): Pair<Boolean, Boolean> {
        val obj = env.data as? JsonObject ?: return false to true
        val virtualStatus = obj.int("virtualCardStatus") ?: 0
        val agreementStatus = obj.int("agreementStatus") ?: 1
        return (virtualStatus != 0) to (agreementStatus != 0)
    }

    /** 返回 `activateType`（`2` 表示支持 `vcard_activate_nopass` 免密自动激活）。 */
    fun parseActivateType(env: BootEnvelope): Int {
        val obj = env.data as? JsonObject ?: return 1
        return obj.int("activateType") ?: 1
    }

    fun parsePayCode(
        env: BootEnvelope,
        nowMillis: Long,
        userInfo: CampusCodeUserInfo,
        deviceId: String,
    ): CampusCodePayload? {
        val obj = env.data as? JsonObject ?: return null
        val payCode = obj.str("paycode").orEmpty().ifBlank { obj.str("payCode").orEmpty() }.trim()
        if (payCode.isBlank()) return null
        val rawAge = obj.int("age") ?: DEFAULT_REFRESH_SECONDS
        val clampedAge = rawAge.coerceIn(MIN_REFRESH_SECONDS, MAX_REFRESH_SECONDS)
        return CampusCodePayload(
            payCode = payCode,
            refreshSeconds = clampedAge,
            fetchedAtMillis = nowMillis,
            userInfo = userInfo,
            deviceId = deviceId,
        )
    }

    fun buildWsSubscribePayload(schoolId: String, fullOutId: String): String =
        buildJsonObject { put("subscriber", "$schoolId$fullOutId") }.toString()

    fun buildWsPingPayload(): String =
        buildJsonObject { put("command", "ping") }.toString()

    fun parsePayResultWsMessage(raw: String): WsEvent {
        val trimmed = raw.trim()
        if (trimmed.equals("ping", ignoreCase = true) || trimmed.equals("pong", ignoreCase = true)) {
            return WsEvent.Ping
        }
        val obj = runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
            ?: return WsEvent.Ignored
        return when (obj.str("command")) {
            "login" -> WsEvent.LoginOk
            "ping", "pong" -> WsEvent.Ping
            "payResult" -> {
                val payload = obj["json"] as? JsonObject ?: return WsEvent.Ignored
                val opfare = payload.double("opfare") ?: 0.0
                val payStatus = payload.str("paystatus").orEmpty()
                val outMsg = payload.str("outmessage").orEmpty()
                val success = payStatus == "1" ||
                    payStatus.equals("success", ignoreCase = true) ||
                    payStatus.equals("true", ignoreCase = true) ||
                    outMsg.contains("成功")
                WsEvent.PayResult(
                    CampusCodePayResult(
                        amountYuan = opfare,
                        merchantInfo = obj.str("merchantinfo").orEmpty()
                            .ifBlank { payload.str("merchantinfo").orEmpty() }
                            .ifBlank { "校园消费终端" },
                        productName = payload.str("productname").orEmpty(),
                        payTime = payload.str("paytime").orEmpty(),
                        orderNo = payload.str("orderno").orEmpty(),
                        success = success,
                        message = outMsg.ifBlank { if (success) "扫码核销成功" else "核销未完成" },
                    ),
                )
            }
            else -> WsEvent.Ignored
        }
    }

    fun looksLikeSessionExpired(message: String): Boolean {
        if (message.isBlank()) return false
        return message.contains("会话失效") ||
            message.contains("会话过期") ||
            message.contains("登录失效") ||
            message.contains("重新登录") ||
            message.contains("token", ignoreCase = true) ||
            message.contains("缺少app参数") ||
            message.contains("超时")
    }

    fun maskMobile(mobile: String): String {
        val clean = mobile.trim()
        return if (clean.length == 11) "${clean.take(3)}****${clean.takeLast(4)}" else clean
    }
}

private fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.int(key: String): Int? {
    val p = this[key] as? JsonPrimitive ?: return null
    return p.intOrNull ?: p.contentOrNull?.trim()?.toIntOrNull()
}

private fun JsonObject.double(key: String): Double? {
    val p = this[key] as? JsonPrimitive ?: return null
    return p.doubleOrNull ?: p.contentOrNull?.trim()?.toDoubleOrNull()
}

private fun JsonObject.bool(key: String): Boolean? {
    val p = this[key] as? JsonPrimitive ?: return null
    return p.booleanOrNull ?: p.contentOrNull?.trim()?.lowercase()?.let {
        when (it) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
    }
}
