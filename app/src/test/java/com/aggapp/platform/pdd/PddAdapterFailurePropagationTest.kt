package com.aggapp.platform.pdd

import com.aggapp.core.model.Credential
import com.aggapp.core.model.ExpressItem
import com.aggapp.core.model.Platform
import com.aggapp.core.model.PlatformError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * PDD 关键失败语义回归：认证/限流/网络/取消不得被列表、取件码、详情的局部兜底吞成空成功。
 * 全部经 OkHttp 拦截器注入假响应，无 Android、无真实网络、无人工 sleep。
 */
class PddAdapterFailurePropagationTest {

    private val cred = Credential(Platform.PDD, "fixture-token", mapOf("pdd_user_id" to "u-1"), 0L)

    private fun jsonResponse(request: Request, code: Int, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("fixture")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    private class Fixture(
        private val anti: suspend () -> String = { "fixture-anti" },
        private val handler: (Request) -> Response,
    ) {
        val requests = CopyOnWriteArrayList<Request>()
        val adapter: PddAdapter = PddAdapter(
            OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                requests += request
                handler(request)
            }.build(),
            anti,
        )
    }

    private suspend fun expectThrown(label: String, block: suspend () -> Unit): Throwable {
        try {
            block()
        } catch (error: Throwable) {
            return error
        }
        throw AssertionError("$label: 期望抛出异常，实际正常返回")
    }

    private fun errorBody(code: String, message: String = "business failure"): String =
        """{"error_code":$code,"error_msg":"$message"}"""

    private fun assistantPage(rows: Int, idPrefix: String = "T"): String {
        val items = (1..rows).joinToString(",") { index ->
            """{"tracking_number":"$idPrefix$index","status_type":400,"track_desc":"已到达[东区驿站]","pic_url":"https://img.example/$index.jpg"}"""
        }
        return """{"error_code":0,"result":{"track_info_list":[$items]}}"""
    }

    private fun detailItem(raw: String?): ExpressItem = ExpressItem(
        id = "T1",
        platform = Platform.PDD,
        station = "东区驿站",
        trackingNo = "T1",
        raw = raw,
        imageUrl = "https://img.example/1.jpg",
    )

    // ------------------------------------------------------------------
    // fetchExpressList
    // ------------------------------------------------------------------

    @Test
    fun fetchExpressList_propagatesNeedReloginInsteadOfEmptySuccess() = runBlocking {
        val fixture = Fixture { request -> jsonResponse(request, 200, errorBody("40001", "session expired")) }
        val error = (expectThrown("list 40001") {
            fixture.adapter.fetchExpressList(cred, 1)
        }) as PlatformError.NeedRelogin
        assertEquals(Platform.PDD, error.platform)
        assertEquals(1, fixture.requests.size)
    }

    @Test
    fun fetchExpressList_propagatesRateLimitedInsteadOfEmptySuccess() = runBlocking {
        val fixture = Fixture { request -> jsonResponse(request, 200, errorBody("54001", "查询频率太快")) }
        val error = (expectThrown("list 54001") {
            fixture.adapter.fetchExpressList(cred, 1)
        }) as PlatformError.RateLimited
        assertEquals(Platform.PDD, error.platform)
    }

    @Test
    fun fetchExpressList_propagatesHttpFailureInsteadOfEmptySuccess() = runBlocking {
        val fixture = Fixture { request -> jsonResponse(request, 503, "unavailable") }
        val error = (expectThrown("list HTTP 503") {
            fixture.adapter.fetchExpressList(cred, 1)
        }) as PlatformError.NetworkError
        assertEquals(Platform.PDD, error.platform)
        assertTrue(error.cause is IOException)
    }

    @Test
    fun fetchExpressList_propagatesCancellationFromAntiContent() = runBlocking {
        val cancelled = CancellationException("caller-cancelled-list")
        val fixture = Fixture(anti = { throw cancelled }) { request -> jsonResponse(request, 200, assistantPage(1)) }
        val error = (expectThrown("list anti cancellation") {
            fixture.adapter.fetchExpressList(cred, 1)
        }) as CancellationException
        assertSame(cancelled, error)
        assertTrue(fixture.requests.isEmpty())
    }

    @Test
    fun fetchExpressList_cancelDuringPaginationDelayDoesNotRequestNextPage() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val calls = AtomicInteger(0)
        val fixture = Fixture { request ->
            calls.incrementAndGet()
            firstStarted.complete(Unit)
            jsonResponse(request, 200, assistantPage(20))
        }
        val job = launch(Dispatchers.Default) { fixture.adapter.fetchExpressList(cred, 1) }
        withTimeout(5_000) {
            firstStarted.await()
            job.cancelAndJoin()
        }
        assertTrue(job.isCancelled)
        assertEquals(1, calls.get())
    }

    // ------------------------------------------------------------------
    // fetchPickupCode
    // ------------------------------------------------------------------

    @Test
    fun fetchPickupCode_propagatesNeedReloginInsteadOfNullCode() = runBlocking {
        val fixture = Fixture { request -> jsonResponse(request, 200, errorBody("40001")) }
        val error = (expectThrown("pickup 40001") {
            fixture.adapter.fetchPickupCode(cred, "T1")
        }) as PlatformError.NeedRelogin
        assertEquals(Platform.PDD, error.platform)
    }

    @Test
    fun fetchPickupCode_propagatesRateLimitedInsteadOfNullCode() = runBlocking {
        val fixture = Fixture { request -> jsonResponse(request, 200, errorBody("54001")) }
        val error = (expectThrown("pickup 54001") {
            fixture.adapter.fetchPickupCode(cred, "T1")
        }) as PlatformError.RateLimited
        assertEquals(Platform.PDD, error.platform)
    }

    @Test
    fun fetchPickupCode_propagatesCancellationFromAntiContent() = runBlocking {
        val cancelled = CancellationException("caller-cancelled-pickup")
        val fixture = Fixture(anti = { throw cancelled }) { request -> jsonResponse(request, 200, assistantPage(1)) }
        val error = (expectThrown("pickup anti cancellation") {
            fixture.adapter.fetchPickupCode(cred, "T1")
        }) as CancellationException
        assertSame(cancelled, error)
        assertTrue(fixture.requests.isEmpty())
    }

    @Test
    fun fetchPickupCode_cancelDuringPaginationDelayDoesNotUseStationFallback() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val calls = AtomicInteger(0)
        val fixture = Fixture { request ->
            calls.incrementAndGet()
            firstStarted.complete(Unit)
            jsonResponse(request, 200, assistantPage(20, idPrefix = "OTHER"))
        }
        val job = launch(Dispatchers.Default) { fixture.adapter.fetchPickupCode(cred, "T1") }
        withTimeout(5_000) {
            firstStarted.await()
            job.cancelAndJoin()
        }
        assertTrue(job.isCancelled)
        assertEquals(1, calls.get())
    }

    // ------------------------------------------------------------------
    // fetchDetail
    // ------------------------------------------------------------------

    @Test
    fun fetchDetail_propagatesNeedReloginFromOptionalTrackingSearch() = runBlocking {
        val fixture = Fixture { request ->
            assertTrue(request.url.encodedPath.endsWith("/express_trackbox/express/tracking/search"))
            jsonResponse(request, 200, errorBody("40001"))
        }
        val error = (expectThrown("detail search 40001") {
            fixture.adapter.fetchDetail(cred, detailItem(raw = null))
        }) as PlatformError.NeedRelogin
        assertEquals(Platform.PDD, error.platform)
        assertEquals(1, fixture.requests.size)
    }

    @Test
    fun fetchDetail_propagatesRateLimitedFromMainSiteTrack() = runBlocking {
        val raw = """{"shipping_id":"1","shipping_name":"中通快递","order_sn":"O-1"}"""
        val fixture = Fixture { request ->
            assertTrue(request.method == "GET" && request.url.encodedPath.endsWith("/shipping/track"))
            jsonResponse(request, 200, errorBody("54001"))
        }
        val error = (expectThrown("detail main GET 54001") {
            fixture.adapter.fetchDetail(cred, detailItem(raw))
        }) as PlatformError.RateLimited
        assertEquals(Platform.PDD, error.platform)
        assertEquals(1, fixture.requests.size)
    }

    @Test
    fun fetchDetail_propagatesNetworkFailureFromOptionalTrackingSearch() = runBlocking {
        val fixture = Fixture { request -> jsonResponse(request, 503, "unavailable") }
        val error = (expectThrown("detail search HTTP 503") {
            fixture.adapter.fetchDetail(cred, detailItem(raw = null))
        }) as PlatformError.NetworkError
        assertEquals(Platform.PDD, error.platform)
    }

    @Test
    fun fetchDetail_propagatesCancellationFromMainTrackAntiContent() = runBlocking {
        val cancelled = CancellationException("caller-cancelled-detail")
        val raw = """{"shipping_id":"1","shipping_name":"中通快递","order_sn":"O-1"}"""
        val fixture = Fixture(anti = { throw cancelled }) { request -> jsonResponse(request, 200, errorBody("54001")) }
        val error = (expectThrown("detail anti cancellation") {
            fixture.adapter.fetchDetail(cred, detailItem(raw))
        }) as CancellationException
        assertSame(cancelled, error)
        assertTrue(fixture.requests.isEmpty())
    }

    @Test
    fun fetchDetail_propagatesClassifiedAntiContentFailureInsteadOfDegrading() = runBlocking {
        val raw = """{"shipping_id":"1","shipping_name":"中通快递","order_sn":"O-1"}"""
        val fixture = Fixture(anti = { throw PlatformError.RateLimited(Platform.PDD) }) { request ->
            jsonResponse(request, 200, errorBody("54001"))
        }
        val error = (expectThrown("detail anti rate limited") {
            fixture.adapter.fetchDetail(cred, detailItem(raw))
        }) as PlatformError.RateLimited
        assertEquals(Platform.PDD, error.platform)
        assertTrue(fixture.requests.isEmpty())
    }

    @Test
    fun fetchDetail_propagatesUnexpectedAntiContentFailureFromMainTrackInsteadOfDegrading() = runBlocking {
        val raw = """{"shipping_id":"1","shipping_name":"中通快递","order_sn":"O-1"}"""
        val fixture = Fixture(anti = { throw IllegalStateException("fixture webview unavailable") }) { request ->
            jsonResponse(request, 200, errorBody("54001"))
        }
        val error = (expectThrown("detail main GET unexpected anti failure") {
            fixture.adapter.fetchDetail(cred, detailItem(raw))
        }) as PlatformError.ParseFailed
        assertTrue(error.detail.contains("anti-content 生成失败"))
        assertTrue("前置生成失败不应继续打主站或驿站域接口", fixture.requests.isEmpty())
    }

    @Test
    fun fetchDetail_trackingSearchUnexpectedAntiFailureIsNotSwallowedAsOptionalParseFailure() = runBlocking {
        val fixture = Fixture(anti = { throw IllegalStateException("fixture webview unavailable") }) { request ->
            jsonResponse(request, 200, errorBody("54001"))
        }
        val error = (expectThrown("detail search unexpected anti failure") {
            fixture.adapter.fetchDetail(cred, detailItem(raw = null))
        }) as PlatformError.ParseFailed
        assertTrue(error.detail.contains("anti-content 生成失败"))
        assertTrue(fixture.requests.isEmpty())
    }

    @Test
    fun fetchExpressList_propagatesClassifiedAntiContentFailureInsteadOfParseFailed() = runBlocking {
        val fixture = Fixture(anti = { throw PlatformError.NeedRelogin(Platform.PDD) }) { request ->
            jsonResponse(request, 200, "[]")
        }
        val error = (expectThrown("list anti need relogin") {
            fixture.adapter.fetchExpressList(cred, page = 1)
        }) as PlatformError.NeedRelogin
        assertEquals(Platform.PDD, error.platform)
        assertTrue(fixture.requests.isEmpty())
    }

    @Test
    fun fetchDetail_onlySwallowsTrackingSearchParseFailureAndStillLoadsMainTrack() = runBlocking {
        val fixture = Fixture { request ->
            if (request.method == "POST") {
                jsonResponse(request, 200, "not-json")
            } else {
                jsonResponse(
                    request,
                    200,
                    """{"error_code":0,"shipping":{"shipping_status":20,"shipping_name":"中通快递","traces":[{"statusTag":"运输中","time":"2026-10-28 10:00:00","info":"快件已揽收"}]}}""",
                )
            }
        }
        val detail = fixture.adapter.fetchDetail(cred, detailItem(raw = null))
        assertEquals(2, fixture.requests.size)
        assertEquals("中通快递", detail?.courier)
        assertEquals(listOf("运输中"), detail?.tracks?.map { it.opName })
        assertEquals(listOf("快件已揽收"), detail?.tracks?.map { it.description })
    }

    @Test
    fun fetchDetail_treatsValidNonObjectRawAsMissingOptionalSnapshot() = runBlocking {
        val fixture = Fixture { request ->
            if (request.method == "POST") {
                jsonResponse(request, 200, "not-json")
            } else {
                jsonResponse(
                    request,
                    200,
                    """{"error_code":0,"shipping":{"shipping_status":20,"shipping_name":"中通快递","traces":[{"statusTag":"运输中","time":"2026-10-28 10:00:00","info":"快件已揽收"}]}}""",
                )
            }
        }
        // raw 是可选快照；合法 JSON 但不是对象（数组/null/标量）不能抛 IllegalStateException 逃出解析收敛。
        for (nonObjectRaw in listOf("[]", "null", "\"text\"", "42")) {
            val detail = fixture.adapter.fetchDetail(cred, detailItem(nonObjectRaw))
            assertEquals("中通快递", detail?.courier)
            assertEquals(listOf("快件已揽收"), detail?.tracks?.map { it.description })
        }
    }
}
