package com.aggapp.platform.taobao

import com.aggapp.core.model.PlatformError
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TaobaoLoginClientSecurityTest {

    private data class Seen(val method: String, val host: String, val path: String, val cookie: String?)

    private class Backend {
        var loginJson =
            """{"hasError":false,"redirectUrl":"https:\/\/evil.example\/steal?leak=RESPONSE_SECRET"}"""
        var loginSetCookie = "LEAK=RESP_COOKIE_SECRET"
        var selectPage = ""
        var selectReturnLocation = "https://evil.example/steal?secret=RESPONSE_SECRET"
        var ivCheckHits = 0
        val seen = mutableListOf<Seen>()

        val client: OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            seen += Seen(req.method, req.url.host, req.url.encodedPath, req.header("Cookie"))
            when {
                req.method == "GET" && req.url.encodedPath.endsWith("/login.htm") -> TaobaoLoginClientSecurityTest.fakeResponse(
                    req,
                    200,
                    body = """<html><script>{"csrfId":"$CSRF"}</script></html>""",
                    setCookies = listOf("SID=session-secret; Path=/", "cna=cna-secret; Path=/"),
                )
                req.method == "POST" && req.url.encodedPath.endsWith("/sendSms.do") -> TaobaoLoginClientSecurityTest.fakeResponse(
                    req,
                    200,
                    body = """{"smsToken":"$SMS_TOKEN","hasError":false}""",
                    setCookies = listOf("SMS=send-secret; Path=/"),
                )
                req.method == "POST" && req.url.encodedPath.endsWith("/sms/login.do") -> TaobaoLoginClientSecurityTest.fakeResponse(
                    req,
                    200,
                    body = loginJson,
                    setCookies = listOf(loginSetCookie),
                )
                req.url.encodedPath.endsWith("/multiAccountSelect.htm") -> TaobaoLoginClientSecurityTest.fakeResponse(
                    req,
                    200,
                    body = selectPage,
                    setCookies = listOf("SELECT=select-secret; Path=/"),
                )
                req.url.encodedPath.endsWith("/continue.htm") -> TaobaoLoginClientSecurityTest.fakeResponse(
                    req,
                    302,
                    location = selectReturnLocation,
                    body = "RESPONSE_SECRET",
                )
                req.url.encodedPath.endsWith("/check.htm") -> {
                    ivCheckHits += 1
                    TaobaoLoginClientSecurityTest.fakeResponse(
                        req,
                        200,
                        body = "<html>Loading...</html>",
                        setCookies = listOf("cookie2=C2; Path=/", "unb=UNB; Path=/"),
                    )
                }
                else -> TaobaoLoginClientSecurityTest.fakeResponse(req, 404, body = "unexpected ${req.url}")
            }
        }.build()

        suspend fun readyClient(): TaobaoLoginClient {
            val login = TaobaoLoginClient(client)
            login.openLoginPage()
            login.sendSms(TaobaoLoginClientSecurityTest.PHONE)
            return login
        }
    }

    @Test
    fun untrustedLoginRedirect_failsWithStableMessageAndNeverForwardsSessionToThirdParty() {
        val backend = Backend()
        val login = runBlocking { backend.readyClient() }
        val error = assertThrows(PlatformError.ParseFailed::class.java) {
            runBlocking { login.login(PHONE, "1234") }
        }
        assertEquals(TaobaoUrlPolicy.UNTRUSTED_LOGIN_REDIRECT_MESSAGE, error.detail)
        assertNoSecret(error.message.orEmpty(), "session-secret", "sm2-secret-token", "RESPONSE_SECRET", "evil.example")
        assertEquals(3, backend.seen.size)
        assertTrue(backend.seen.all { it.host == "login.m.taobao.com" })
        assertTrue(backend.seen[1].cookie.orEmpty().contains("SID=session-secret"))
    }

    @Test
    fun untrustedReturnUrlInAccountSelectPage_isRejectedWithoutPageBodyOrCookieLeak() {
        val backend = Backend()
        backend.loginJson =
            """{"hasError":false,"redirectUrl":"https:\/\/passport.taobao.com\/havanaone\/login\/multiAccountSelect.htm?contextToken=ctx-secret"}"""
        backend.selectPage = accountPage(
            returnUrl = """https:\/\/evil.example\/continue?token=PAGE_SECRET""",
        )
        val login = runBlocking { backend.readyClient() }
        val error = assertThrows(PlatformError.ParseFailed::class.java) {
            runBlocking { login.login(PHONE, "1234") }
        }
        assertEquals(TaobaoUrlPolicy.UNTRUSTED_LOGIN_REDIRECT_MESSAGE, error.detail)
        assertNoSecret(error.message.orEmpty(), "ctx-secret", "PAGE_SECRET", "session-secret", "sm2-secret-token")
        assertEquals(4, backend.seen.size)
        assertEquals("passport.taobao.com", backend.seen[3].host)
        assertTrue(backend.seen[3].path.endsWith("/multiAccountSelect.htm"))
        assertTrue(backend.seen[3].cookie.orEmpty().contains("SID=session-secret"))
    }

    @Test
    fun selectAccountUntrustedRedirect_isRejectedBeforeItReceivesSessionCookie() {
        val backend = Backend()
        backend.loginJson =
            """{"hasError":false,"redirectUrl":"https:\/\/passport.taobao.com\/havanaone\/login\/multiAccountSelect.htm?contextToken=ctx-secret"}"""
        backend.selectPage = accountPage(
            returnUrl = """https:\/\/passport.taobao.com\/havanaone\/login\/continue.htm?contextToken=ctx-secret""",
        )
        val login = runBlocking { backend.readyClient() }
        val outcome = runBlocking { login.login(PHONE, "1234") }
        assertTrue(outcome is SmsLoginOutcome.NeedSelectAccount)
        assertTrue(login.pendingAccounts.single().uniqId == "U1")

        val error = assertThrows(PlatformError.ParseFailed::class.java) {
            runBlocking { login.selectAccount("U1") }
        }
        assertEquals(TaobaoUrlPolicy.UNTRUSTED_LOGIN_REDIRECT_MESSAGE, error.detail)
        assertNoSecret(error.message.orEmpty(), "ctx-secret", "session-secret", "RESPONSE_SECRET", "evil.example")
        assertEquals(5, backend.seen.size)
        val selectCall = backend.seen.last()
        assertEquals("passport.taobao.com", selectCall.host)
        assertTrue(selectCall.path.endsWith("/continue.htm"))
        assertTrue(selectCall.cookie.orEmpty().contains("SID=session-secret"))
        assertTrue(backend.seen.none { it.host == "evil.example" })
    }

    @Test
    fun rejectedLogin_neverSurfacesServerTitleCookieTokenOrBody_andDebugDumpIsRedacted() {
        val backend = Backend()
        backend.loginJson =
            """{"hasError":false,"titleMsg":"系统繁忙 BODY_SECRET_987","cookie2":"COOKIE_SECRET_456"}"""
        backend.loginSetCookie = "LEAK=RESP_COOKIE_SECRET"
        val login = runBlocking { backend.readyClient() }
        val error = assertThrows(PlatformError.ParseFailed::class.java) {
            runBlocking { login.login(PHONE, "1234") }
        }
        assertEquals(TB_LOGIN_REJECTED_MESSAGE, error.detail)
        assertNoSecret(
            error.message.orEmpty(),
            "BODY_SECRET_987",
            "COOKIE_SECRET_456",
            "RESP_COOKIE_SECRET",
            "sm2-secret-token",
            "session-secret",
        )
        val dump = login.debugDump()
        assertTrue(dump.contains("csrf=present"))
        assertTrue(dump.contains("smsToken=present"))
        assertTrue(dump.contains("redacted"))
        assertNoSecret(dump, CSRF, SMS_TOKEN, "session-secret", "send-secret", "RESP_COOKIE_SECRET")
    }

    @Test
    fun successWithoutBothLoginCookies_isSanitized() {
        val backend = Backend()
        backend.loginJson = """{"loginResult":"success","hasError":false,"detail":"SUCCESS_BODY_SECRET"}"""
        backend.loginSetCookie = "UNB=unb-response-secret"
        val login = runBlocking { backend.readyClient() }
        val error = assertThrows(PlatformError.ParseFailed::class.java) {
            runBlocking { login.login(PHONE, "1234") }
        }
        assertEquals(TB_LOGIN_INCOMPLETE_MESSAGE, error.detail)
        assertNoSecret(
            error.message.orEmpty(),
            "SUCCESS_BODY_SECRET",
            "unb-response-secret",
            "sm2-secret-token",
            "session-secret",
        )
    }

    @Test
    fun finalNonRiskLoginPage_isFetchedOnlyOnce() {
        val backend = Backend()
        backend.loginJson =
            """{"hasError":false,"redirectUrl":"https:\/\/passport.taobao.com\/iv\/check.htm?havana_iv_token=abc"}"""
        val login = runBlocking { backend.readyClient() }
        val outcome = runBlocking { login.login(PHONE, "1234") }
        assertTrue(outcome is SmsLoginOutcome.Done)
        val done = outcome as SmsLoginOutcome.Done
        assertEquals(1, backend.ivCheckHits)
        assertEquals(4, backend.seen.size)
        assertEquals("C2", done.cookies["cookie2"])
        assertEquals("UNB", done.cookies["unb"])
    }

    @Test
    fun non2xxLoginPage_returnsFixedNetworkErrorWithoutResponseBody() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            fakeResponse(chain.request(), 500, body = "UPSTREAM_SECRET_BODY")
        }.build()
        val error = assertThrows(PlatformError.NetworkError::class.java) {
            runBlocking { TaobaoLoginClient(client).openLoginPage() }
        }
        assertEquals(TB_NETWORK_ERROR_MESSAGE, error.cause?.message)
        assertNoSecret(error.message.orEmpty(), "UPSTREAM_SECRET_BODY")
    }

    @Test
    fun sixDigitSmsCodeAndEscapedRiskRedirect_areHandledCleanly() {
        val backend = Backend()
        backend.loginJson =
            """{"hasError":true,"content":{"data":{"iframeRedirectUrl":"https:\/\/passport.taobao.com\/iv\/verify_modes.htm?a=1\u0026b=2"}}}"""
        val login = runBlocking { backend.readyClient() }
        val outcome = runBlocking { login.login(PHONE, "123456") }
        assertTrue(outcome is SmsLoginOutcome.RiskCheck)
        val risk = outcome as SmsLoginOutcome.RiskCheck
        assertEquals("https://passport.taobao.com/iv/verify_modes.htm?a=1&b=2", risk.url)
    }

    @Test
    fun protocolRelativeOrHttpLandingRedirectWithFullCookies_succeedsWithoutUntrustedError() {
        val backend = Backend()
        backend.loginJson =
            """{"hasError":false,"redirectUrl":"\/\/m.taobao.com\/index.htm?ext={\"from\":\"wap\"}"}"""
        backend.loginSetCookie = "cookie2=C2; Path=/"
        val clientWithBoth = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.encodedPath.endsWith("/login.htm") -> fakeResponse(
                    req, 200, """<html><script>{"csrfId":"$CSRF"}</script></html>""",
                    setCookies = listOf("SID=s1; Path=/"),
                )
                req.url.encodedPath.endsWith("/sendSms.do") -> fakeResponse(
                    req, 200, """{"smsToken":"$SMS_TOKEN","hasError":false}""",
                )
                req.url.encodedPath.endsWith("/sms/login.do") -> fakeResponse(
                    req, 200, """{"hasError":false,"redirectUrl":"http:\/\/m.taobao.com\/?from=wap_tb"}""",
                    setCookies = listOf("cookie2=C2_OK; Path=/", "unb=UNB_OK; Path=/"),
                )
                else -> fakeResponse(req, 404)
            }
        }.build()
        val login = TaobaoLoginClient(clientWithBoth)
        runBlocking {
            login.openLoginPage()
            login.sendSms(PHONE)
        }
        val outcome = runBlocking { login.login(PHONE, "1234") }
        assertTrue(outcome is SmsLoginOutcome.Done)
        val done = outcome as SmsLoginOutcome.Done
        assertEquals("C2_OK", done.cookies["cookie2"])
        assertEquals("UNB_OK", done.cookies["unb"])
    }

    private fun accountPage(returnUrl: String): String =
        """<script>window.viewData={"mutiAccountDOS":[{"uniqId":"U1","taobaoNick":"nick","imageUrl":"https://img.example/a.png","isMostFrequently":true,"lastActiveTime":"今天"}],"returnUrl":"$returnUrl"};</script>"""

    private fun assertNoSecret(text: String, vararg secrets: String) {
        secrets.forEach { secret -> assertFalse("unexpected secret in: $text", text.contains(secret)) }
    }

    private companion object {
        const val PHONE = "13800138000"
        const val CSRF = "abcdef1234567890abcdef1234567890"
        const val SMS_TOKEN = "sm2-secret-token"

        fun fakeResponse(
            request: Request,
            code: Int,
            body: String = "",
            location: String? = null,
            setCookies: List<String> = emptyList(),
        ): Response = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("test")
            .apply {
                if (location != null) header("Location", location)
                setCookies.forEach { addHeader("Set-Cookie", it) }
            }
            .body(body.toResponseBody("text/html; charset=utf-8".toMediaType()))
            .build()
    }
}
