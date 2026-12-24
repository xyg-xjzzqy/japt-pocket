package com.aggapp.platform.taobao

import com.aggapp.core.model.PlatformError
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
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
import java.util.concurrent.atomic.AtomicInteger

class TaobaoHttpRedirectTest {

    private data class Seen(val method: String, val url: String, val cookie: String?)

    private fun response(
        request: Request,
        code: Int,
        location: String? = null,
        body: String = "",
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("test")
        .apply { if (location != null) header("Location", location) }
        .body(body.toResponseBody("text/plain; charset=utf-8".toMediaType()))
        .build()

    @Test
    fun trustedRelativeRedirect_carriesCookieOnNextHop_and302DowngradesPostToGet() = runBlocking {
        val seen = mutableListOf<Seen>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            seen += Seen(req.method, req.url.toString(), req.header("Cookie"))
            when (req.url.encodedPath) {
                "/start" -> response(req, 302, location = "/step2")
                "/step2" -> response(req, 200, body = "ok")
                else -> error("unexpected path ${req.url.encodedPath}")
            }
        }.build()
        val form = FormBody.Builder().add("phone", "13800138000").build()
        val result = taobaoPost(
            client,
            "https://login.m.taobao.com/start",
            form,
            "SID=session-secret",
            "https://login.m.taobao.com/",
            null,
        )
        assertEquals(200, result.code)
        assertEquals("ok", result.body)
        assertEquals(listOf("POST", "GET"), seen.map { it.method })
        assertEquals("https://login.m.taobao.com/step2", seen[1].url)
        assertEquals("SID=session-secret", seen[1].cookie)
    }

    @Test
    fun trusted307Redirect_preservesPostAndCookie() = runBlocking {
        val seen = mutableListOf<Seen>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            seen += Seen(req.method, req.url.toString(), req.header("Cookie"))
            if (req.url.encodedPath == "/start") response(req, 307, location = "/step2")
            else response(req, 200, body = "done")
        }.build()
        val result = taobaoGetNoRedirect(
            OkHttpClient.Builder().addInterceptor { chain ->
                response(chain.request(), 302, location = "/next")
            }.build(),
            "https://login.m.taobao.com/start",
            "SID=session-secret",
            "https://login.m.taobao.com/",
        )
        // 显式 no-redirect 入口只返回首跳，重定向目标由调用方校验后再请求。
        assertEquals(302, result.code)
        assertEquals("/next", result.location)
        assertTrue(seen.isEmpty())

        val posted = taobaoPost(
            client,
            "https://login.m.taobao.com/start",
            FormBody.Builder().add("a", "b").build(),
            "SID=session-secret",
            "https://login.m.taobao.com/",
            null,
        )
        assertEquals(200, posted.code)
        assertEquals(listOf("POST", "POST"), seen.map { it.method })
        assertEquals("SID=session-secret", seen[1].cookie)
    }

    @Test
    fun crossHostRedirect_isRejectedBeforeSecondRequestOrCookieForwarding() {
        val seen = mutableListOf<Seen>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            seen += Seen(req.method, req.url.toString(), req.header("Cookie"))
            response(req, 302, location = "https://evil.example/steal?cookie=1")
        }.build()
        val error = assertThrows(PlatformError.ParseFailed::class.java) {
            runBlocking {
                taobaoGet(client, "https://login.m.taobao.com/start", "SID=session-secret", "https://login.m.taobao.com/")
            }
        }
        assertEquals(TaobaoUrlPolicy.UNTRUSTED_LOGIN_REDIRECT_MESSAGE, error.detail)
        assertEquals(1, seen.size)
        assertEquals("login.m.taobao.com", java.net.URI(seen.single().url).host)
        assertFalse(error.message.orEmpty().contains("session-secret"))
        assertFalse(error.message.orEmpty().contains("evil.example"))
    }

    @Test
    fun untrustedInitialUrl_isRejectedBeforeAnyCallOrCookieAttachment() {
        val calls = AtomicInteger(0)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            response(chain.request(), 200, body = "must-not-run")
        }.build()
        listOf("https://evil.example/login", "http://login.m.taobao.com/login", "https://login.m.taobao.com@evil.example/").forEach { url ->
            val error = assertThrows(PlatformError.ParseFailed::class.java) {
                runBlocking { taobaoGet(client, url, "SID=session-secret", "https://login.m.taobao.com/") }
            }
            assertEquals(TaobaoUrlPolicy.UNTRUSTED_LOGIN_REDIRECT_MESSAGE, error.detail)
        }
        val noRedirectError = assertThrows(PlatformError.ParseFailed::class.java) {
            runBlocking {
                taobaoGetNoRedirect(client, "https://evil.example/login", "SID=session-secret", "https://login.m.taobao.com/")
            }
        }
        assertEquals(TaobaoUrlPolicy.UNTRUSTED_LOGIN_REDIRECT_MESSAGE, noRedirectError.detail)
        assertEquals(0, calls.get())
    }

    @Test
    fun tooManyTrustedRedirects_failClosedWithBoundedRequests() {
        val calls = AtomicInteger(0)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            response(chain.request(), 302, location = "/loop")
        }.build()
        val error = assertThrows(PlatformError.ParseFailed::class.java) {
            runBlocking { taobaoGet(client, "https://login.m.taobao.com/start", "SID=session-secret", "https://login.m.taobao.com/") }
        }
        assertEquals(TaobaoUrlPolicy.TOO_MANY_REDIRECTS_MESSAGE, error.detail)
        assertEquals(6, calls.get())
    }
}
