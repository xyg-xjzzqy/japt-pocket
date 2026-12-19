package com.japt.pocket.v2.core.network

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryCookieJarGenerationTest {

    private val url = "https://jw.example.edu/index.html".toHttpUrl()
    private fun cookie(name: String, value: String): Cookie = Cookie.Builder()
        .name(name).value(value).hostOnlyDomain(url.host).path("/")
        .expiresAt(System.currentTimeMillis() + 60_000L).build()

    @Test
    fun lateSetCookieFromClearedGenerationCannotResurrectSession() {
        val jar = MemoryCookieJar()
        jar.bindRequestGeneration {
            // 这次请求发出后、响应回来前，用户退出并清空了会话。
            jar.clear()
            jar.saveFromResponse(url, listOf(cookie("JSESSIONID", "old")))
        }
        assertTrue(jar.cookiesFor(url.host).isEmpty())
        // 清理之后发起的新请求属于新代次，可以正常写入。
        jar.bindRequestGeneration {
            jar.saveFromResponse(url, listOf(cookie("JSESSIONID", "fresh")))
        }
        assertEquals("fresh", jar.cookiesFor(url.host).single().value)
    }

    @Test
    fun oldBoundRequestCannotReadCookiesFromNewLoginSession() {
        val jar = MemoryCookieJar()
        val newSession = MemoryCookieJar()
        newSession.saveFromResponse(url, listOf(cookie("JSESSIONID", "new-account")))
        jar.bindRequestGeneration {
            // 旧账号的在途请求尚未真正发送，此时另一线程已完成新账号登录并整体替换 Cookie。
            jar.replaceAllFrom(newSession)
            assertTrue(jar.loadForRequest(url).isEmpty())
            assertEquals("new-account", jar.cookiesFor(url.host).single().value)
        }
        assertEquals("new-account", jar.loadForRequest(url).single().value)
    }
}
