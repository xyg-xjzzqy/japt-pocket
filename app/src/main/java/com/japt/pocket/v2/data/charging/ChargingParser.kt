package com.japt.pocket.v2.data.charging

import com.japt.pocket.v2.core.json.AppJson

import com.japt.pocket.v2.domain.charging.ChargingAccount
import com.japt.pocket.v2.domain.charging.ChargingActionResult
import com.japt.pocket.v2.domain.charging.ChargingNearbyPage
import com.japt.pocket.v2.domain.charging.ChargingOutlet
import com.japt.pocket.v2.domain.charging.ChargingOutletStatus
import com.japt.pocket.v2.domain.charging.ChargingSliderCaptcha
import com.japt.pocket.v2.domain.charging.ChargingStation
import com.japt.pocket.v2.domain.charging.GeoPoint
import com.japt.pocket.v2.domain.charging.OutletAvailability

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.roundToInt

/** 闪开公开查询接口的容错解析；字段可能为数字或字符串，未使用字段一律忽略。 */
object ChargingParser {

    private val json = AppJson.Lenient

    fun parseNearby(raw: String): ChargingNearbyPage {
        val root = parseEnvelope(raw)
        val data = root.objectOrNull("data") ?: throw ChargingPayloadException("附近电站数据为空")
        val rows = data.arrayOrNull("elecStationData") ?: JsonArray(emptyList())
        val stations = rows.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val id = obj.longOrNull("stationId") ?: return@mapNotNull null
            val name = obj.textOrNull("stationName")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val lat = obj.doubleOrNull("latitude")
            val lng = obj.doubleOrNull("longitude")
            val wgs = if (lat != null && lng != null && lat in -90.0..90.0 && lng in -180.0..180.0) {
                ChinaCoordinates.gcj02ToWgs84(GeoPoint(lat, lng))
            } else {
                null
            }
            ChargingStation(
                id = id,
                name = name,
                code = obj.textOrNull("stationNo"),
                freeCount = obj.intOrNull("freeNum")?.coerceAtLeast(0) ?: 0,
                distanceMeters = obj.doubleOrNull("distance")?.takeIf { it.isFinite() && it >= 0 }?.roundToInt(),
                locationWgs84 = wgs,
                address = obj.textOrNull("address"),
                switchType = obj.intOrNull("switchType"),
            )
        }.distinctBy { it.id }
        val total = maxOf(objInt(data, "totalRows"), stations.size)
        return ChargingNearbyPage(total = total, stations = stations)
    }

    fun parseStationOutlets(raw: String): List<ChargingOutlet> {
        val root = parseEnvelope(raw)
        val rows = root.arrayOrNull("data") ?: JsonArray(emptyList())
        return rows.mapIndexedNotNull { index, element ->
            val obj = element as? JsonObject ?: return@mapIndexedNotNull null
            val outletNo = obj.textOrNull("outletNo") ?: return@mapIndexedNotNull null
            val serial = obj.intOrNull("outletSerialNo") ?: (index + 1)
            val name = obj.textOrNull("vOutletName")?.takeIf { it.isNotBlank() } ?: "插座 $serial"
            ChargingOutlet(outletNo = outletNo, serialNo = serial, name = name)
        }.distinctBy { it.outletNo }
    }

    fun parseOutletStatus(raw: String, outlet: ChargingOutlet): ChargingOutletStatus {
        val root = parseEnvelope(raw)
        val data = root.objectOrNull("data") ?: throw ChargingPayloadException("插座状态数据为空")
        val outletObj = data.objectOrNull("outlet") ?: throw ChargingPayloadException("缺少插座信息")
        val recordId = outletObj.longOrNull("iCurrentChargingRecordId")
        val outletSwitchOn = outletObj.intOrNull("iState")?.let { it != 0 }
        val hardwareOnline = data.objectOrNull("station")
            ?.textOrNull("iHardWareState")
            ?.let {
                when (it) {
                    "在线" -> true
                    "离线" -> false
                    else -> null
                }
            }
        val availability = when {
            recordId == null || hardwareOnline != true -> OutletAvailability.UNKNOWN
            recordId > 0L -> OutletAvailability.OCCUPIED
            recordId == 0L && outletSwitchOn == true -> OutletAvailability.AVAILABLE
            else -> OutletAvailability.UNKNOWN
        }
        val powerFee = data.objectOrNull("powerFee")
        val usedFee = data.doubleOrNull("usedfee")
        val usedMinutes = data.intOrNull("usedmin")
        // 官方插座详情同时返回可选计费方案；启动充电必须原样使用该方案 ID，不能自行计算或猜测。
        val bills = data.arrayOrNull("billListDtoList")
            ?.mapNotNull { it as? JsonObject }
            .orEmpty()
        val selectedBill = bills.firstOrNull { it.intOrNull("isDefaultBilling") == 1 } ?: bills.firstOrNull()
        return ChargingOutletStatus(
            outletNo = outletObj.textOrNull("vOutletNo") ?: outlet.outletNo,
            serialNo = outlet.serialNo,
            name = outletObj.textOrNull("vOutletName") ?: outlet.name,
            availability = availability,
            hardwareOnline = hardwareOnline,
            powerText = powerFee?.textOrNull("billingPower"),
            billingFeeText = powerFee?.textOrNull("billingFee"),
            usedMinutes = usedMinutes?.takeIf { it >= 0 },
            usedFeeYuan = usedFee?.takeIf { it.isFinite() && it >= 0 },
            chargingBeginTime = data.textOrNull("chargingBeginTime"),
            recordId = recordId?.takeIf { it > 0L },
            isCurrentUserCharging = data.flexibleBoolean("currentUser") == true,
            billingType = selectedBill?.intOrNull("billingType"),
            stationBillingTypeId = selectedBill?.longOrNull("stationBillingTypeId")?.takeIf { it > 0L },
            safeOpenFlag = data.intOrNull("safeOpenFlag"),
            closeWuyouSwitch = data.intOrNull("closeWuyouSwitch"),
            safeOpenFeeYuan = data.doubleOrNull("safeOpenFee")?.takeIf { it.isFinite() && it >= 0 },
        )
    }

    fun parseSliderCaptcha(raw: String): ChargingSliderCaptcha {
        val data = authData(raw)
        val id = data.textOrNull("id") ?: throw ChargingPayloadException("图形验证数据缺少编号")
        val background = normalizeBase64Image(data.textOrNull("backgroundImage"))
            ?: throw ChargingPayloadException("图形验证缺少背景图")
        val template = normalizeBase64Image(data.textOrNull("templateImage"))
            ?: throw ChargingPayloadException("图形验证缺少拼图")
        val bgWidth = data.intOrNull("backgroundImageWidth") ?: data.intOrNull("bgImageWidth")
        val bgHeight = data.intOrNull("backgroundImageHeight") ?: data.intOrNull("bgImageHeight")
        val pieceWidth = data.intOrNull("templateImageWidth") ?: data.intOrNull("templateWidth")
        val pieceHeight = data.intOrNull("templateImageHeight") ?: data.intOrNull("templateHeight")
        if (bgWidth == null || bgHeight == null || pieceWidth == null || pieceHeight == null ||
            bgWidth <= 0 || bgHeight <= 0 || pieceWidth <= 0 || pieceHeight <= 0 || pieceWidth >= bgWidth
        ) {
            throw ChargingPayloadException("图形验证图片尺寸异常")
        }
        return ChargingSliderCaptcha(
            id = id,
            backgroundBase64 = background,
            templateBase64 = template,
            backgroundWidth = bgWidth,
            backgroundHeight = bgHeight,
            templateWidth = pieceWidth,
            templateHeight = pieceHeight,
        )
    }

    fun parseSliderToken(raw: String): String =
        authData(raw).textOrNull("token")?.takeIf { it.length >= 8 }
            ?: throw ChargingPayloadException("人机验证未通过，请重试")

    fun parseSmsSentMessage(raw: String): String {
        val root = parseSuccessEnvelope(raw)
        val msg = root.textOrNull("msg")
        if (msg != null && isExplicitActionFailureMessage(msg)) {
            throw ChargingPayloadException(msg, serverCode = root.textOrNull("code"))
        }
        return msg?.takeIf { it !in listOf("OK", "ok", "成功", "success") }
            ?: "验证码已发送，请留意短信"
    }

    fun parseLoginToken(raw: String): String {
        return parseLoginFields(raw).first
    }

    fun parseLoginMobile(raw: String): String? {
        return parseLoginFields(raw).second
    }

    /**
     * 注册/登录接口与只读查询使用了不同的网关信封：成功码可能为 0，也可能只在 data 中
     * 直接返回会话字符串。仅在响应明确表示成功且确实提取到会话令牌时才接纳；错误码和
     * success=false 仍走严格错误处理，保留服务端给出的可操作原因。
     */
    private fun parseLoginFields(raw: String): Pair<String, String?> {
        val root = parseJsonObject(raw)
        val success = root.flexibleBoolean("success")
        val code = root.textOrNull("code")
        val message = root.textOrNull("msg") ?: root.textOrNull("message")
        // 只要服务端给了 code，就必须是明确的登录成功码；success=true 也不能把网关的
        // 500/业务错误码变成成功，否则异常响应里碰巧出现的 token 字段会被当成已登录。
        // 官方部分入口用带前导零的数字码（如 "00000"），按数值归一后仍只接纳 0/1/200。
        val normalizedCode = code
            ?.takeIf { candidate -> candidate.isNotEmpty() && candidate.all { it in '0'..'9' } }
            ?.trimStart('0')
            ?.ifEmpty { "0" }
        val recognizedSuccessCode = normalizedCode in LOGIN_SUCCESS_CODES
        val explicitFailure = success == false || (code != null && !recognizedSuccessCode)
        val successSignal = recognizedSuccessCode ||
            (success == true && code == null) ||
            (code == null && message in LOGIN_SUCCESS_MESSAGES)

        val payload = unwrapAuthObject(root["data"], depth = 0)
            ?: root.takeIf { it.hasAuthPayloadFields() }
        val objectToken = payload?.textOrNull("token")?.takeIf { it.looksLikeSessionToken() }
        val bareToken = (root["data"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.contentOrNull
            ?.trim()
            ?.takeIf { it.looksLikeSessionToken() }
        val token = objectToken ?: bareToken
        if (!explicitFailure && successSignal && token != null) {
            val mobile = payload?.textOrNull("mobile") ?: payload?.textOrNull("userMobile")
            return token to mobile
        }

        val strictData = authData(raw, "登录未返回有效会话，请重新获取验证码")
        val strictToken = strictData.textOrNull("token")?.takeIf { it.looksLikeSessionToken() }
            ?: throw ChargingPayloadException("登录未返回有效会话")
        return strictToken to (strictData.textOrNull("mobile") ?: strictData.textOrNull("userMobile"))
    }

    private fun String.looksLikeSessionToken(): Boolean =
        length >= 8 && all { it.code in 33..126 }

    fun parseAccount(raw: String): ChargingAccount {
        val data = authData(raw)
        return ChargingAccount(
            mobile = data.textOrNull("userMobile") ?: data.textOrNull("mobile"),
            balanceYuan = data.doubleOrNull("funds")?.takeIf { it.isFinite() && it >= 0 },
            couponBalanceYuan = data.doubleOrNull("couponFunds")?.takeIf { it.isFinite() && it >= 0 },
        )
    }

    fun parseOpenResult(raw: String, fallbackRecordId: Long? = null): ChargingActionResult {
        val root = parseEnvelope(raw, setOf("1", "200"))
        val data = root.objectOrNull("data")
        if (data != null && (data.flexibleBoolean("state") == false || data.flexibleBoolean("success") == false)) {
            throw ChargingPayloadException(
                data.textOrNull("message") ?: data.textOrNull("msg") ?: "开启充电未成功，请检查插头连接",
                serverCode = root.textOrNull("code"),
            )
        }
        val msg = data?.textOrNull("message") ?: data?.textOrNull("msg") ?: root.textOrNull("msg")?.takeIf { it != "成功" }
        if (msg != null && isExplicitActionFailureMessage(msg)) {
            throw ChargingPayloadException(msg, serverCode = root.textOrNull("code"))
        }
        return ChargingActionResult(
            message = msg ?: "已发送启动指令",
            recordId = data?.longOrNull("recordId")?.takeIf { it > 0L } ?: fallbackRecordId,
        )
    }

    fun parseStopResult(raw: String): String {
        val root = parseEnvelope(raw, setOf("1", "200"))
        val data = root["data"]
        if (data is JsonObject &&
            (data.flexibleBoolean("state") == false || data.flexibleBoolean("success") == false)
        ) {
            throw ChargingPayloadException(
                data.textOrNull("message") ?: data.textOrNull("msg") ?: "结束充电未成功，请刷新插座状态",
                serverCode = root.textOrNull("code"),
            )
        }
        val text = when (data) {
            is JsonPrimitive -> data.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
            is JsonObject -> data.textOrNull("message") ?: data.textOrNull("msg")
            else -> root.textOrNull("msg")?.takeIf { it != "成功" }
        }
        if (text != null && isExplicitActionFailureMessage(text)) {
            throw ChargingPayloadException(text, serverCode = root.textOrNull("code"))
        }
        return text ?: "已发送结束指令"
    }

    /**
     * 闪开不同网关的登录响应会把 `data` 包成 JSON 字符串，个别网关甚至直接平铺会话字段。
     * 这里只解包已经确认成功的响应信封；错误码仍由 [parseSuccessEnvelope] 原样拦截。
     */
    private fun authData(
        raw: String,
        missingMessage: String = "闪开服务返回的数据为空",
    ): JsonObject {
        val root = parseSuccessEnvelope(raw)
        val payload = unwrapAuthObject(root["data"], depth = 0)
        if (payload != null) return payload
        if (root.hasAuthPayloadFields()) return root
        // 部分业务错误也会用 HTTP 200 + 成功码返回空 data；优先展示服务端给出的可操作原因，
        // 只有确实没有业务信息时才使用对应场景的提示，避免把“验证码无效”误报成“数据为空”。
        val serverMessage = root.textOrNull("msg") ?: root.textOrNull("message")
        if (serverMessage != null && serverMessage.lowercase() !in NEUTRAL_MESSAGES) {
            throw ChargingPayloadException(serverMessage)
        }
        throw ChargingPayloadException(missingMessage)
    }

    private fun unwrapAuthObject(element: JsonElement?, depth: Int): JsonObject? {
        if (depth > 3) return null
        val obj = when (element) {
            is JsonObject -> element
            is JsonPrimitive -> {
                val text = element.contentOrNull?.trim().orEmpty()
                if (!text.startsWith("{")) return null
                try {
                    json.parseToJsonElement(text) as? JsonObject
                } catch (_: Exception) {
                    null
                }
            }
            else -> null
        } ?: return null
        // 少数网关返回 {"code":"1","data":{...}} 这样的二次业务信封；没有业务 data 的普通对象保持原样。
        if (obj.textOrNull("code") != null && obj["data"] != null) {
            unwrapAuthObject(obj["data"], depth + 1)?.let { return it }
        }
        return obj
    }

    private fun JsonObject.hasAuthPayloadFields(): Boolean =
        listOf("token", "mobile", "userMobile", "funds", "id", "backgroundImage", "templateImage")
            .any { containsKey(it) }

    private fun parseSuccessEnvelope(raw: String): JsonObject = parseEnvelope(raw, setOf("1", "200"))

    private fun parseEnvelope(raw: String, allowedCodes: Set<String> = setOf("1")): JsonObject {
        val root = parseJsonObject(raw)
        val code = root.textOrNull("code")
        val success = root.boolOrNull("success")
        if (code != null && code !in allowedCodes) {
            throw ChargingPayloadException(
                message = root.textOrNull("msg")?.takeIf { it.isNotBlank() } ?: "闪开服务返回异常",
                serverCode = code,
            )
        }
        if (success == false) {
            throw ChargingPayloadException(
                message = root.textOrNull("msg")?.takeIf { it.isNotBlank() } ?: "闪开服务返回异常",
                serverCode = code,
            )
        }
        // 缺少 code 且没有显式 success=true（如 `{}` 或无关网关 JSON）绝不当成成功响应。
        if (code == null && success != true) {
            throw ChargingPayloadException(
                message = root.textOrNull("msg")?.takeIf { it.isNotBlank() } ?: "闪开服务响应缺少状态标识",
            )
        }
        return root
    }

    private fun parseJsonObject(raw: String): JsonObject = try {
        json.parseToJsonElement(raw).jsonObject
    } catch (e: Exception) {
        throw ChargingPayloadException("闪开服务返回的数据无法解析")
    }

    private fun normalizeBase64Image(value: String?): String? {
        val raw = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return raw.substringAfter("base64,", raw)
    }

    private fun JsonObject.objectOrNull(key: String): JsonObject? = this[key] as? JsonObject

    private fun JsonObject.arrayOrNull(key: String): JsonArray? = this[key] as? JsonArray

    private fun JsonObject.textOrNull(key: String): String? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        return primitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
    }

    private fun JsonObject.doubleOrNull(key: String): Double? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        if (primitive.contentOrNull == null) return null
        return primitive.contentOrNull?.toDoubleOrNull()
    }

    private fun JsonObject.intOrNull(key: String): Int? =
        doubleOrNull(key)?.takeIf { it.isFinite() && it in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble() }?.toInt()

    private fun JsonObject.longOrNull(key: String): Long? {
        val raw = (this[key] as? JsonPrimitive)?.contentOrNull?.trim() ?: return null
        raw.toLongOrNull()?.let { return it }
        val decimal = raw.toBigDecimalOrNull() ?: return null
        return runCatching { decimal.longValueExact() }.getOrNull()
    }

    private fun JsonObject.boolOrNull(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.flexibleBoolean(key: String): Boolean? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        return primitive.booleanOrNull ?: when (primitive.contentOrNull) {
            "1", "true", "TRUE" -> true
            "0", "false", "FALSE" -> false
            else -> null
        }
    }

    private fun objInt(obj: JsonObject, key: String): Int = obj.intOrNull(key) ?: 0

    private fun isExplicitActionFailureMessage(message: String): Boolean {
        val lower = message.trim().lowercase()
        if (lower.isEmpty()) return false
        return ACTION_FAILURE_WORDS.any { lower.contains(it) }
    }

    private val ACTION_FAILURE_WORDS = listOf("失败", "错误", "异常", "无效", "频繁", "超限", "过期", "拒绝", "不存在", "未找到", "failed", "error")
    private val NEUTRAL_MESSAGES = setOf("ok", "成功", "success", "操作成功", "请求成功")
    private val LOGIN_SUCCESS_CODES = setOf("0", "1", "200")
    private val LOGIN_SUCCESS_MESSAGES = setOf("注册成功", "登录成功", "操作成功")
}

internal class ChargingPayloadException(
    message: String,
    val serverCode: String? = null,
) : Exception(message)
