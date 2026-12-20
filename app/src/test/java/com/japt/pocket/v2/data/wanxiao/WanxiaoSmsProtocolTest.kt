package com.japt.pocket.v2.data.wanxiao

import com.japt.pocket.v2.data.electricity.WanxiaoCrypto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/**
 * 完美校园短信链路回归：不触网，只验证请求构造、域名策略、业务受理判断与登录令牌解析。
 */
class WanxiaoSmsProtocolTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val testKey = "123456789012345678901234"

    private fun parseObject(raw: String): JsonObject = json.parseToJsonElement(raw) as JsonObject

    private fun JsonObject.text(key: String): String = (getValue(key) as JsonPrimitive).content

    private fun protocolError(block: () -> Unit): WanxiaoSmsProtocolException =
        assertThrows(WanxiaoSmsProtocolException::class.java) { block() }

    @Test
    fun sendEndpointsUseCurrentCaptcha543OnPrimaryThenFallback() {
        assertEquals(
            listOf(
                WanxiaoSmsEndpoint(
                    "https://app.17wanxiao.com",
                    "https://app.17wanxiao.com/campus/cam_iface46/gainMatrixCaptcha543.action",
                ),
                WanxiaoSmsEndpoint(
                    "https://app.59wanmei.com",
                    "https://app.59wanmei.com/campus/cam_iface46/gainMatrixCaptcha543.action",
                ),
            ),
            WanxiaoSmsProtocol.sendEndpoints(),
        )
        assertEquals(
            WanxiaoSmsProtocol.sendEndpoints().first().url,
            WanxiaoCardRepository.URL_SEND_SMS,
        )
        assertFalse(WanxiaoCardRepository.URL_SEND_SMS.endsWith("/gainMatrixCaptcha.action"))
    }

    @Test
    fun loginEndpointsStayOnServingHostAndRejectUnknownHost() {
        val primary = WanxiaoSmsEndpoint(
            "https://app.17wanxiao.com",
            "https://app.17wanxiao.com/campus/cam_iface46/registerUsersByTelAndLoginNew.action",
        )
        val fallback = WanxiaoSmsEndpoint(
            "https://app.59wanmei.com",
            "https://app.59wanmei.com/campus/cam_iface46/registerUsersByTelAndLoginNew.action",
        )
        assertEquals(listOf(primary, fallback), WanxiaoSmsProtocol.loginEndpoints(null))
        assertEquals(listOf(primary, fallback), WanxiaoSmsProtocol.loginEndpoints(""))
        assertEquals(
            listOf(primary, fallback),
            WanxiaoSmsProtocol.loginEndpoints(WanxiaoSmsProtocol.AUTH_PRIMARY_HOST),
        )
        assertEquals(
            listOf(fallback, primary),
            WanxiaoSmsProtocol.loginEndpoints(WanxiaoSmsProtocol.AUTH_FALLBACK_HOST),
        )
        // 持久化域名只能命中内置白名单，不能被拼成任意外部地址。
        assertEquals(listOf(primary, fallback), WanxiaoSmsProtocol.loginEndpoints("https://evil.example"))
        assertEquals(
            listOf(primary, fallback),
            WanxiaoSmsProtocol.loginEndpoints("https://app.17wanxiao.com.evil.example"),
        )
        assertEquals(primary.url, WanxiaoCardRepository.URL_SMS_LOGIN)
    }

    @Test
    fun fallbackOnlyAllowedBeforeDeliveryOrWhenRouteMissing() {
        assertTrue(WanxiaoSmsProtocol.shouldTryNext(0, SmsAttemptFailure.PRE_SEND_CONNECTION))
        assertTrue(WanxiaoSmsProtocol.shouldTryNext(0, SmsAttemptFailure.ENDPOINT_MISSING))
        assertFalse(WanxiaoSmsProtocol.shouldTryNext(0, SmsAttemptFailure.AMBIGUOUS_OR_REJECTED))
        // 第二个域名已无后续候选；非法下标不得触发回退。
        for (failure in SmsAttemptFailure.values()) {
            assertFalse(WanxiaoSmsProtocol.shouldTryNext(1, failure))
            assertFalse(WanxiaoSmsProtocol.shouldTryNext(-1, failure))
            assertFalse(WanxiaoSmsProtocol.shouldTryNext(2, failure))
        }
    }

    @Test
    fun httpFailureClassificationOnlyTreatsMissingRouteAsSafeFallback() {
        for (code in listOf(404, 405, 410, 421)) {
            assertEquals(
                "HTTP $code",
                SmsAttemptFailure.ENDPOINT_MISSING,
                WanxiaoSmsProtocol.classifyHttpFailure(code),
            )
        }
        for (code in listOf(400, 401, 403, 408, 409, 422, 429, 500, 502, 503, 504)) {
            assertEquals(
                "HTTP $code 可能已进入业务或限流，不能换域名重放",
                SmsAttemptFailure.AMBIGUOUS_OR_REJECTED,
                WanxiaoSmsProtocol.classifyHttpFailure(code),
            )
        }
    }

    @Test
    fun unknownHostIsSafeButReadTimeoutOrResetIsNotReplayed() {
        val preSend = listOf<Throwable>(
            UnknownHostException("app.17wanxiao.com"),
            ConnectException("connection refused"),
            NoRouteToHostException("no route"),
            SSLHandshakeException("handshake failed"),
        )
        for (cause in preSend) {
            assertEquals(
                cause.javaClass.simpleName,
                SmsAttemptFailure.PRE_SEND_CONNECTION,
                WanxiaoSmsProtocol.classifyNetworkFailure(cause),
            )
        }
        val ambiguous = listOf<Throwable?>(
            SocketTimeoutException("read timed out"),
            IOException("unexpected end of stream"),
            IOException("connection reset"),
            null,
        )
        for (cause in ambiguous) {
            assertEquals(
                cause?.javaClass?.simpleName,
                SmsAttemptFailure.AMBIGUOUS_OR_REJECTED,
                WanxiaoSmsProtocol.classifyNetworkFailure(cause),
            )
        }
    }

    @Test
    fun legacySixteenCharDeviceIdIsRejectedAndCanonicalUuidNormalized() {
        val canonical = "123e4567-e89b-12d3-a456-426614174000"
        assertEquals(canonical, WanxiaoSmsProtocol.canonicalDeviceId("  ${canonical.uppercase()}\n"))
        assertEquals(canonical, WanxiaoSmsProtocol.canonicalDeviceId(canonical))
        assertNull(WanxiaoSmsProtocol.canonicalDeviceId("1234567890abcdef"))
        assertNull(WanxiaoSmsProtocol.canonicalDeviceId("123e4567e89b12d3a456426614174000"))
        assertNull(WanxiaoSmsProtocol.canonicalDeviceId("{$canonical}"))
        assertNull(WanxiaoSmsProtocol.canonicalDeviceId("urn:uuid:$canonical"))
        assertNull(WanxiaoSmsProtocol.canonicalDeviceId("123e4567-e89b-12d3-a456-42661417400g"))
        assertNull(WanxiaoSmsProtocol.canonicalDeviceId(""))
        assertNull(WanxiaoSmsProtocol.canonicalDeviceId("   "))
        assertNull(WanxiaoSmsProtocol.canonicalDeviceId(null))
    }

    @Test
    fun newDeviceIdIsCanonicalUuidFixedByFormatAndUniquePerInstall() {
        val generated = List(64) { WanxiaoSmsProtocol.newDeviceId() }
        for (id in generated) {
            assertEquals(36, id.length)
            assertEquals(id, WanxiaoSmsProtocol.canonicalDeviceId(id))
        }
        assertEquals(generated.size, generated.toSet().size)
        assertNotEquals(generated[0], generated[1])
    }

    @Test
    fun deviceProfileSharedByUserAgentAndLoginBodyIsSanitized() {
        val profile = WanxiaoSmsProtocol.deviceProfile("  Pixel 8 Pro\t", "14\n", " AP2A.240805.005 ")
        assertEquals("Pixel_8_Pro", profile.model)
        assertEquals("14", profile.androidVersion)
        assertEquals("AP2A.240805.005", profile.buildId)
        assertEquals(
            "Dalvik/2.1.0 (Linux; U; Android 14; Pixel_8_Pro Build/AP2A.240805.005)",
            profile.userAgent,
        )

        val body = parseObject(
            WanxiaoSmsProtocol.buildSmsLoginPayload(
                "123e4567-e89b-12d3-a456-426614174000",
                "10000000000",
                "123456",
                profile,
            ),
        )
        assertEquals(profile.model, body.text("shebeixinghao"))
        assertEquals(profile.model, body.text("telephoneModel"))
        assertTrue(profile.userAgent.contains(" ${body.text("shebeixinghao")} Build/${profile.buildId}"))

        val fallback = WanxiaoSmsProtocol.deviceProfile("中文机型\u0000\uD83D\uDCF1", " \n", null)
        assertEquals("Android", fallback.model)
        assertEquals("14", fallback.androidVersion)
        assertEquals("build", fallback.buildId)
        assertEquals("Dalvik/2.1.0 (Linux; U; Android 14; Android Build/build)", fallback.userAgent)
    }

    @Test
    fun smsSendPayloadMatchesCurrentCaptcha543Request() {
        val raw = WanxiaoSmsProtocol.buildSmsSendPayload("123e4567-e89b-12d3-a456-426614174000", "10000000000")
        val body = parseObject(raw)
        assertEquals(
            setOf("action", "confirm", "deviceId", "mobile", "requestMethod", "type"),
            body.keys,
        )
        assertEquals("registAndLogin", body.text("action"))
        assertEquals(false, (body.getValue("confirm") as JsonPrimitive).booleanOrNull)
        assertEquals("123e4567-e89b-12d3-a456-426614174000", body.text("deviceId"))
        assertEquals("10000000000", body.text("mobile"))
        assertEquals("cam_iface46/gainMatrixCaptcha543.action", body.text("requestMethod"))
        assertEquals("sms", body.text("type"))
    }

    @Test
    fun smsLoginPayloadUsesProfileModelAndNeverPasswordLoginType() {
        val profile = WanxiaoSmsProtocol.deviceProfile("Xiaomi 15 Ultra", "15", "AQ3A.250101.001")
        val body = parseObject(
            WanxiaoSmsProtocol.buildSmsLoginPayload(
                "123e4567-e89b-12d3-a456-426614174000",
                "10000000000",
                "654321",
                profile,
            ),
        )
        assertEquals(12, body.size)
        assertEquals(
            setOf(
                "appCode", "deviceId", "netWork", "qudao", "requestMethod", "shebeixinghao",
                "sms", "systemType", "telephoneInfo", "telephoneModel", "mobile", "wanxiaoVersion",
            ),
            body.keys,
        )
        assertEquals("M002", body.text("appCode"))
        assertEquals("123e4567-e89b-12d3-a456-426614174000", body.text("deviceId"))
        assertEquals("10000000000", body.text("mobile"))
        assertEquals("654321", body.text("sms"))
        assertEquals("wifi", body.text("netWork"))
        assertEquals("tencent", body.text("qudao"))
        assertEquals("android", body.text("systemType"))
        assertEquals("Xiaomi_15_Ultra", body.text("shebeixinghao"))
        assertEquals("Xiaomi_15_Ultra", body.text("telephoneModel"))
        assertEquals("12", body.text("telephoneInfo"))
        assertEquals("cam_iface46/registerUsersByTelAndLoginNew.action", body.text("requestMethod"))
        assertEquals(10583101, (body.getValue("wanxiaoVersion") as JsonPrimitive).intOrNull)
        assertFalse(body.containsKey("type"))
        assertFalse(body.containsKey("password"))
    }

    @Test
    fun passwordLoginPayloadSharesProfileAndPreservesEncryptedChars() {
        val profile = WanxiaoSmsProtocol.deviceProfile("Pixel 8 Pro", "14", "AP2A.240805.005")
        val encrypted = listOf("cipher-a", "cipher-\"b\"", "cipher\\c")
        val body = parseObject(
            WanxiaoSmsProtocol.buildPasswordLoginPayload(
                "123e4567-e89b-12d3-a456-426614174000",
                "10000000000",
                encrypted,
                profile,
            ),
        )
        assertEquals(14, body.size)
        assertEquals("M002", body.text("appCode"))
        assertEquals("tencent", body.text("qudao"))
        assertEquals("07", body.text("yunyingshang"))
        assertEquals("1", body.text("type"))
        assertEquals("10000000000", body.text("userName"))
        assertEquals("Pixel_8_Pro", body.text("shebeixinghao"))
        assertEquals("Pixel_8_Pro", body.text("telephoneModel"))
        assertEquals("cam_iface46/loginnew.action", body.text("requestMethod"))
        assertEquals(10583101, (body.getValue("wanxiaoVersion") as JsonPrimitive).intOrNull)
        assertEquals(
            encrypted,
            (body.getValue("password") as JsonArray).map { (it as JsonPrimitive).content },
        )
    }

    @Test
    fun payloadBuilderEscapesQuotesBackslashesControlsAndNewlines() {
        val odd = "a\"b\\c\n\r\t\u0001\u001f尾"
        val send = parseObject(WanxiaoSmsProtocol.buildSmsSendPayload("id-\"x\"", odd))
        assertEquals("id-\"x\"", send.text("deviceId"))
        assertEquals(odd, send.text("mobile"))
    }

    @Test
    fun businessSuccessRequiresZeroCodeAndNoContradictingResult() {
        val sent = WanxiaoSmsProtocol.evaluateBusiness(
            parseObject("""{"code_":0,"result_":true,"message_":"验证码已发送"}"""),
            "fallback",
        )
        assertEquals(SmsBusinessOutcome(true, "验证码已发送", "0"), sent)

        // 兼容 code_ 为字符串 "0" 或只返回 code_=0 的受理响应；成功时不强塞失败文案。
        assertEquals(
            SmsBusinessOutcome(true, null, "0"),
            WanxiaoSmsProtocol.evaluateBusiness(parseObject("""{"code_":"0","result_":true}"""), "fallback"),
        )
        assertEquals(
            SmsBusinessOutcome(true, null, "0"),
            WanxiaoSmsProtocol.evaluateBusiness(parseObject("""{"code_":0}"""), "fallback"),
        )
        assertEquals(
            SmsBusinessOutcome(true, "登录成功", "0"),
            WanxiaoSmsProtocol.evaluateBusiness(parseObject("""{"code_":0,"result_":"TRUE","message_":"登录成功"}"""), "fallback"),
        )
    }

    @Test
    fun businessFailureKeepsExplicitServerRejectionMessages() {
        val throttled = WanxiaoSmsProtocol.evaluateBusiness(
            parseObject("""{"code_":1001,"result_":false,"message_":"短信发送过于频繁，请稍后再试"}"""),
            "fallback",
        )
        assertEquals(SmsBusinessOutcome(false, "短信发送过于频繁，请稍后再试", "1001"), throttled)

        val codeOnly = WanxiaoSmsProtocol.evaluateBusiness(
            parseObject("""{"code_":"2003","result_":true}"""),
            "fallback",
        )
        assertEquals(SmsBusinessOutcome(false, "fallback", "2003"), codeOnly)

        for (raw in listOf(
            """{"code_":0,"result_":false,"message_":"当前账号存在风险"}""",
            """{"code_":0,"result_":"false","message_":"需要图形验证"}""",
        )) {
            val outcome = WanxiaoSmsProtocol.evaluateBusiness(parseObject(raw), "fallback")
            assertFalse(raw, outcome.ok)
            assertEquals("0", outcome.code)
            assertNotEquals("fallback", outcome.message)
        }

        val silentContradiction = WanxiaoSmsProtocol.evaluateBusiness(
            parseObject("""{"code_":0,"result_":0,"message_":""}"""),
            "fallback",
        )
        assertEquals(SmsBusinessOutcome(false, "fallback", "0"), silentContradiction)
    }

    @Test
    fun legacyResultTrueWithoutZeroCodeIsNotAcceptedAndDoesNotShowSuccessText() {
        val legacyResponses = listOf(
            """{"result_":true,"message_":"发送成功"}""",
            """{"result_":"true"}""",
            """{"code_":null,"result_":true,"message_":"success"}""",
            """{"code_":"","result_":true}""",
            """{}""",
            """{"code_":null,"result_":null,"message_":null}""",
            """{"code_":false,"result_":true}""",
        )
        for (raw in legacyResponses) {
            val outcome = WanxiaoSmsProtocol.evaluateBusiness(parseObject(raw), "未收到短信受理结果，请稍后重试")
            assertFalse(raw, outcome.ok)
            assertEquals(raw, "未收到短信受理结果，请稍后重试", outcome.message)
        }
    }

    @Test
    fun parseSmsLoginUserTokenDecryptsUserTokenWithNegotiatedKey() {
        val plain = """{"user":{"token":"wx-card-token-001","name":"同学"},"result_":true}"""
        val encrypted = WanxiaoCrypto.des3EncryptBase64(plain, testKey)
        val response = parseObject("""{"code_":0,"result_":true,"data":"$encrypted"}""")
        assertEquals("wx-card-token-001", WanxiaoSmsProtocol.parseSmsLoginUserToken(response, testKey))
    }

    @Test
    fun parseSmsLoginUserTokenAcceptsCrLfWrappedJsonAndLongerAppKey() {
        val longKey = "abcdefghijklmnopqrstuvwxyz0123456789ABCDEF"
        val plain = "\r\n {\r\n  \"user\": { \"token\": \"token-with-long-key\", \"extra\": {\"x\": 1} }\r\n }\r\n"
        val encrypted = WanxiaoCrypto.des3EncryptBase64(plain, longKey)
        val response = parseObject("""{"data":"$encrypted"}""")
        assertEquals("token-with-long-key", WanxiaoSmsProtocol.parseSmsLoginUserToken(response, longKey))
    }

    @Test
    fun parseSmsLoginUserTokenRejectsMissingOrInvalidEnvelope() {
        val validEncrypted = WanxiaoCrypto.des3EncryptBase64("""{"user":{"token":"x"}}""", testKey)

        assertEquals(
            "完美校园会话密钥无效，请重新获取验证码",
            protocolError { WanxiaoSmsProtocol.parseSmsLoginUserToken(parseObject("""{"data":"$validEncrypted"}"""), "short-key") }
                .message,
        )
        for (raw in listOf("""{"code_":0}""", """{"data":null}""", """{"data":""}""", """{"data":"   "}""")) {
            assertEquals(
                raw,
                "完美校园短信登录响应缺少 data，请重试",
                protocolError { WanxiaoSmsProtocol.parseSmsLoginUserToken(parseObject(raw), testKey) }.message,
            )
        }
        assertEquals(
            "完美校园短信登录响应解密失败，请重新获取验证码",
            protocolError { WanxiaoSmsProtocol.parseSmsLoginUserToken(parseObject("""{"data":"%%%not-base64%%%"}"""), testKey) }
                .message,
        )
        val wrongKeyError = protocolError {
            WanxiaoSmsProtocol.parseSmsLoginUserToken(parseObject("""{"data":"$validEncrypted"}"""), "abcdefghijklmnopqrstuvwx")
        }
        assertTrue(wrongKeyError.cause != null)
    }

    @Test
    fun parseSmsLoginUserTokenRejectsDecryptedPayloadWithoutUserToken() {
        fun responseFor(plain: String): JsonObject =
            parseObject("""{"data":"${WanxiaoCrypto.des3EncryptBase64(plain, testKey)}"}""")

        assertEquals(
            "完美校园短信登录响应格式异常，请重试",
            protocolError { WanxiaoSmsProtocol.parseSmsLoginUserToken(responseFor("not-json"), testKey) }.message,
        )
        assertEquals(
            "完美校园短信登录响应格式异常，请重试",
            protocolError { WanxiaoSmsProtocol.parseSmsLoginUserToken(responseFor("[1,2,3]"), testKey) }.message,
        )
        for (plain in listOf("null", "true", "\"text\"")) {
            assertEquals(
                plain,
                "完美校园短信登录响应格式异常，请重试",
                protocolError { WanxiaoSmsProtocol.parseSmsLoginUserToken(responseFor(plain), testKey) }.message,
            )
        }
        for (plain in listOf("{}", """{"result_":true}""", """{"user":null}""", """{"user":"token"}""", """{"user":[]}""")) {
            assertEquals(
                plain,
                "完美校园短信登录响应缺少用户信息，请重试",
                protocolError { WanxiaoSmsProtocol.parseSmsLoginUserToken(responseFor(plain), testKey) }.message,
            )
        }
        for (plain in listOf("""{"user":{}}""", """{"user":{"token":null}}""", """{"user":{"token":""}}""", """{"user":{"token":"   "}}""")) {
            assertEquals(
                plain,
                "完美校园短信登录响应缺少登录令牌，请重试",
                protocolError { WanxiaoSmsProtocol.parseSmsLoginUserToken(responseFor(plain), testKey) }.message,
            )
        }
    }

    @Test
    fun pendingCodeRemembersServingHostForSmsLoginAndKeepsLegacyDefault() {
        val store = SmsPendingStore(clock = { 1_000L })
        val first = store.beginRequest()
        assertTrue(store.commit(first, "10000000000", "sid-a", testKey, WanxiaoSmsProtocol.AUTH_FALLBACK_HOST))
        val fallbackPending = store.usable("10000000000")!!
        assertEquals(WanxiaoSmsProtocol.AUTH_FALLBACK_HOST, fallbackPending.endpointHost)
        assertEquals(
            WanxiaoSmsProtocol.AUTH_FALLBACK_HOST,
            WanxiaoSmsProtocol.loginEndpoints(fallbackPending.endpointHost).first().host,
        )

        // 四参数旧调用保持主域名默认值；换号不能复用此前 pending。
        val legacyStore = SmsPendingStore(clock = { 1_000L })
        val second = legacyStore.beginRequest()
        assertTrue(legacyStore.commit(second, "13900000000", "sid-b", testKey))
        assertEquals(
            WanxiaoSmsProtocol.AUTH_PRIMARY_HOST,
            legacyStore.usable("13900000000")!!.endpointHost,
        )
        assertNull(legacyStore.usable("10000000000"))
    }
}
