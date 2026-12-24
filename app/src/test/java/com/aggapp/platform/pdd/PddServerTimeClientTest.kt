package com.aggapp.platform.pdd

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class PddServerTimeClientTest {

    @Test
    fun fetch_usesPlainGetWithoutCookieAndParsesServerTime() = runBlocking {
        var captured: Request? = null
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            captured = request
            response(request, 200, """{"server_time":"1795000123456","other":"ignored"}""")
        }.build()

        assertEquals("1795000123456", PddServerTimeClient(http).fetch())
        val request = captured!!
        assertEquals("GET", request.method)
        assertEquals(PddServerTimeClient.SERVER_TIME_URL, request.url.toString())
        assertEquals("api.pinduoduo.com", request.url.host)
        assertNull(request.header("Cookie"))
        assertNull(request.header("Authorization"))
        assertEquals(0, request.headers.count { it.first.equals("Cookie", ignoreCase = true) })
    }

    @Test
    fun callTimeout_cancelsSlowServerTimeCallAndFallsBackToLocalClock() = runBlocking {
        val callWasCancelled = AtomicBoolean(false)
        val http = OkHttpClient.Builder()
            .callTimeout(140, TimeUnit.MILLISECONDS)
            .addInterceptor { chain ->
                val call = chain.call()
                val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                while (!call.isCanceled() && System.nanoTime() < until) {
                    Thread.sleep(5)
                }
                callWasCancelled.set(call.isCanceled())
                throw IOException("stalled-server-time")
            }
            .build()
        val before = System.currentTimeMillis()
        val started = System.nanoTime()
        val value = withTimeout(3_000) { PddServerTimeClient(http).fetch() }
        val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        val timestamp = value.toLong()

        assertTrue("callTimeout did not cancel the slow call", callWasCancelled.get())
        assertTrue("fetch should fall back promptly, took ${elapsedMillis}ms", elapsedMillis < 1_800)
        assertTrue(timestamp in (before - 50)..(System.currentTimeMillis() + 50))
    }

    @Test
    fun callerCancellation_cancelsUnderlyingCallAndIsNotSwallowedByFallback() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val callWasCancelled = AtomicBoolean(false)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            started.countDown()
            release.await(2, TimeUnit.SECONDS)
            callWasCancelled.set(chain.call().isCanceled())
            throw IOException("released")
        }.build()
        val job = launch(Dispatchers.Default) {
            PddServerTimeClient(http).fetch()
        }
        try {
            assertTrue(started.await(1, TimeUnit.SECONDS))
            val cancelStarted = System.nanoTime()
            job.cancel()
            assertTrue(withTimeoutOrNull(1_000) { job.join(); true } != null)
            val cancelMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelStarted)
            assertTrue("cancellation waited for blocked interceptor (${cancelMillis}ms)", cancelMillis < 500)
            assertTrue(job.isCancelled)
        } finally {
            release.countDown()
        }
        val deadline = System.currentTimeMillis() + 1_000
        while (!callWasCancelled.get() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue("underlying OkHttp Call was not cancelled", callWasCancelled.get())
    }

    @Test
    fun non2xxResponse_fallsBackToLocalClock() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            response(chain.request(), 503, "UPSTREAM_SECRET_BODY")
        }.build()
        val before = System.currentTimeMillis()
        val value = PddServerTimeClient(http).fetch()
        assertTrue(value.toLong() in (before - 50)..(System.currentTimeMillis() + 50))
        assertTrue(!value.contains("SECRET"))
    }

    @Test
    fun defaultClient_hasShortConnectReadAndWholeCallDeadlines() {
        val defaults = PddServerTimeClient.defaultHttpClient()
        assertEquals(2_000, defaults.connectTimeoutMillis)
        assertEquals(2_000, defaults.readTimeoutMillis)
        assertEquals(2_000, defaults.writeTimeoutMillis)
        assertEquals(3_000, defaults.callTimeoutMillis)
    }

    private fun response(request: Request, code: Int, body: String): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("test")
        .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
        .build()
}
