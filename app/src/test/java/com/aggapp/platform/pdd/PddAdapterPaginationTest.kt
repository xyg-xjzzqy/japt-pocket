package com.aggapp.platform.pdd

import com.aggapp.core.model.Credential
import com.aggapp.core.model.ExpressStatus
import com.aggapp.core.model.Platform
import com.aggapp.core.model.PlatformError
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** 拼多多列表/取码分页与已取状态的回归；经拦截器注入响应，无真实网络、无 Android 依赖。 */
class PddAdapterPaginationTest {

    private val cred = Credential(Platform.PDD, "fixture-token", mapOf("pdd_user_id" to "u-1"), 0L)
    private val offsetPattern = Regex("\"offset\"\\s*:\\s*(\\d+)")

    private data class Recorded(val path: String, val body: String)

    private class Fixture(handler: (Request, String) -> Response) {
        val requests = CopyOnWriteArrayList<Recorded>()
        val adapter: PddAdapter = PddAdapter(
            OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val buffer = Buffer()
                request.body?.writeTo(buffer)
                val body = buffer.readUtf8()
                requests += Recorded(request.url.encodedPath, body)
                handler(request, body)
            }.build(),
            { "fixture-anti" },
            pageDelayMs = 0L,
            sourceDelayMs = 0L,
        )
    }

    private fun jsonResponse(request: Request, body: String): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("fixture")
        .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
        .build()

    private fun row(
        trackingNo: String,
        statusType: Int = 400,
        pickCode: String = "",
    ): String = """{"tracking_number":"$trackingNo","status_type":$statusType,"track_desc":"已到达[测试驿站]","pick_code":"$pickCode"}"""

    private fun assistant(rows: List<String>): String =
        """{"error_code":0,"result":{"track_info_list":[${rows.joinToString(",")}]}}"""

    private fun station(
        combine: String = "[]",
        packageOut: String = "[]",
    ): String = """{"error_code":0,"result":{"combine_list":$combine,"package_out_list":$packageOut}}"""

    private fun isAssistant(path: String) = path.endsWith("/express_trackbox/list")
    private fun isStation(path: String) = path.endsWith("/express_trackbox/station/package")

    private fun offsetOf(body: String, request: Request): Int =
        offsetPattern.find(body)?.groupValues?.getOrNull(1)?.toInt()
            ?: throw AssertionError("请求缺少 offset：${request.url}")

    @Test
    fun fetchExpressListBatch_readsPastFifthPageUntilShortPage() = runBlocking {
        val fixture = Fixture { request, body ->
            when {
                isAssistant(request.url.encodedPath) -> {
                    val offset = offsetOf(body, request)
                    val rows = (1..20).mapNotNull { index ->
                        val number = offset + index
                        if (number <= 47) row("A$number") else null
                    }
                    jsonResponse(request, assistant(rows))
                }
                isStation(request.url.encodedPath) -> jsonResponse(request, station())
                else -> error("unexpected path ${request.url}")
            }
        }

        val batch = fixture.adapter.fetchExpressListBatch(cred)

        assertEquals(47, batch.items.size)
        assertEquals(47, batch.items.map { it.trackingNo }.toSet().size)
        assertEquals(3, batch.pagesFetched)
        assertFalse(batch.truncated)
        val offsets = fixture.requests.filter { isAssistant(it.path) }
            .map { offsetPattern.find(it.body)?.groupValues?.get(1)?.toInt() }
        assertEquals(listOf(0, 20, 40), offsets)
    }

    @Test
    fun fetchExpressListBatch_stopsWhenBackendIgnoresOffsetWithNoNewRows() = runBlocking {
        val repeated = (1..20).map { row("SAME$it") }
        val fixture = Fixture { request, _ ->
            when {
                isAssistant(request.url.encodedPath) -> jsonResponse(request, assistant(repeated))
                isStation(request.url.encodedPath) -> jsonResponse(request, station())
                else -> error("unexpected path ${request.url}")
            }
        }

        val batch = fixture.adapter.fetchExpressListBatch(cred)

        assertEquals(20, batch.items.size)
        assertEquals(2, fixture.requests.count { isAssistant(it.path) })
        assertEquals(2, batch.pagesFetched)
        assertFalse(batch.truncated)
    }

    @Test
    fun fetchExpressListBatch_marksTruncatedAtSafetyLimitInsteadOfSilentFivePages() = runBlocking {
        val fixture = Fixture { request, body ->
            when {
                isAssistant(request.url.encodedPath) -> {
                    val offset = offsetOf(body, request)
                    jsonResponse(request, assistant((1..20).map { row("P${offset + it}") }))
                }
                isStation(request.url.encodedPath) -> jsonResponse(request, station())
                else -> error("unexpected path ${request.url}")
            }
        }

        val batch = fixture.adapter.fetchExpressListBatch(cred)

        assertEquals(PddAdapter.MAX_LIST_PAGES, batch.pagesFetched)
        assertEquals(PddAdapter.MAX_LIST_PAGES * PddAdapter.PAGE_SIZE, batch.items.size)
        assertEquals(PddAdapter.MAX_LIST_PAGES * PddAdapter.PAGE_SIZE, batch.items.map { it.trackingNo }.toSet().size)
        assertEquals(PddAdapter.MAX_LIST_PAGES, fixture.requests.count { isAssistant(it.path) })
        assertTrue(batch.truncated)
    }

    @Test
    fun fetchExpressListBatch_packageOutListGroupsAndFlatRowsStayPicked() = runBlocking {
        val assistantRows = listOf(
            row("P1", 400, "A-1"),
            row("P2", 400, "B-1"),
            row("P4", 200),
        )
        val combine = """[{"company_name":"在架站","address":"在架地址","combine_track_list":[
            {"tracking_number":"P1","pick_code":"在架码1"},
            {"tracking_number":"P2","pick_code":"在架码2"},
            {"tracking_number":"P4","pick_code":""}
        ]}]"""
        val packageOut = """[
            {"company_name":"出库站","address":"出库地址","combine_track_list":[
                {"tracking_number":"P1","pick_code":"出库码1"},
                {"tracking_number":"P3","pick_code":"C-3"}
            ]},
            {"tracking_number":"P2","station_name":"平铺站","address":"平铺地址","pick_code":"出库码2"},
            {"tracking_number":"P4","station_name":"平铺站","address":"平铺地址","pick_code":"D-4"},
            {"tracking_number":"P5","station_name":"平铺新站","address":"平铺新址","pick_code":"E-5"}
        ]"""
        val fixture = Fixture { request, _ ->
            when {
                isAssistant(request.url.encodedPath) -> jsonResponse(request, assistant(assistantRows))
                isStation(request.url.encodedPath) -> jsonResponse(request, station(combine, packageOut))
                else -> error("unexpected path ${request.url}")
            }
        }

        val batch = fixture.adapter.fetchExpressListBatch(cred)
        val byNo = batch.items.associateBy { it.trackingNo }

        assertEquals(setOf("P1", "P2", "P3", "P4", "P5"), byNo.keys)
        val statusByNo = byNo.mapValues { it.value.status }
        assertTrue("package_out_list 的已取状态必须覆盖助手/在架待取：$statusByNo", byNo.values.all { it.status == ExpressStatus.PICKED })
        assertEquals("A-1", byNo.getValue("P1").pickupCode)
        assertEquals("B-1", byNo.getValue("P2").pickupCode)
        assertEquals("C-3", byNo.getValue("P3").pickupCode)
        assertEquals("出库站", byNo.getValue("P3").station)
        assertEquals("D-4", byNo.getValue("P4").pickupCode)
        assertEquals("E-5", byNo.getValue("P5").pickupCode)
        assertEquals("平铺新站", byNo.getValue("P5").station)
    }

    @Test
    fun fetchPickupCode_findsTargetOnSixthPageWithoutStationFallback() = runBlocking {
        val fixture = Fixture { request, body ->
            assertTrue("命中后不应请求驿站", isAssistant(request.url.encodedPath))
            val offset = offsetOf(body, request)
            val rows = (0 until 20).map { index ->
                val number = offset + index
                if (number == 105) row("TARGET", 400, "T-6-666") else row("O$number")
            }
            jsonResponse(request, assistant(rows))
        }

        val code = fixture.adapter.fetchPickupCode(cred, "TARGET")

        assertNotNull(code)
        assertEquals("T-6-666", code?.code)
        val offsets = fixture.requests.map { offsetPattern.find(it.body)?.groupValues?.get(1)?.toInt() }
        assertEquals(listOf(0, 20, 40, 60, 80, 100), offsets)
    }

    @Test
    fun fetchPickupCode_preservesExpiredHintFoundAfterFifthPage() = runBlocking {
        val expiredHint = "取件码已过期，请重新获取"
        val fixture = Fixture { request, body ->
            when {
                isAssistant(request.url.encodedPath) -> {
                    val offset = offsetOf(body, request)
                    val rows = (0 until 20).map { index ->
                        val number = offset + index
                        if (number == 115) row("TARGET", 400, expiredHint) else row("O$number")
                    }
                    jsonResponse(request, assistant(rows))
                }
                isStation(request.url.encodedPath) -> jsonResponse(request, station())
                else -> error("unexpected path ${request.url}")
            }
        }

        val code = fixture.adapter.fetchPickupCode(cred, "TARGET")

        assertNotNull("第六页命中的过期提示不能被前五页兜底吞掉", code)
        assertEquals(expiredHint, code?.code)
        assertEquals(6, fixture.requests.count { isAssistant(it.path) })
        assertEquals(1, fixture.requests.count { isStation(it.path) })
    }

    @Test
    fun fetchPickupCode_throwsExplicitFailureAtSafetyLimitWithoutStationFallback() = runBlocking {
        val fixture = Fixture { request, body ->
            assertTrue("达上限后不能伪装成正常无码再查驿站", isAssistant(request.url.encodedPath))
            val offset = offsetOf(body, request)
            jsonResponse(request, assistant((1..20).map { row("O${offset + it}") }))
        }

        var thrown: Throwable? = null
        try {
            fixture.adapter.fetchPickupCode(cred, "NEVER-FOUND")
        } catch (error: Throwable) {
            thrown = error
        }

        assertTrue("应显式抛 ParseFailed，实际：$thrown", thrown is PlatformError.ParseFailed)
        assertEquals(PddAdapter.MAX_ASSISTANT_PAGES, fixture.requests.size)
        assertTrue(fixture.requests.none { isStation(it.path) })
    }
}
