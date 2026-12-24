package com.japt.pocket.v2.data.wanxiao

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** 完美校园 XYK_TRADE_DETAIL 有界分页回归（纯 JVM）。 */
class WanxiaoTradePagingTest {

    private fun tx(id: String, time: String = "2026-12-19 12:00:00") = WanxiaoCardTransaction(
        id = id,
        title = "食堂消费",
        merchant = "一食堂",
        timeText = time,
        amountYuan = 1.0,
        isIncome = false,
    )

    private fun rawPage(ids: IntRange): String {
        val rows = ids.joinToString(",") { i ->
            """{"journo":"J$i","opfare":"-1.00","accdscrp":"食堂消费","termName":"一食堂","businessopdt":"2026-12-19 12:00:00","type":0}"""
        }
        return """{"code_":0,"body":{"_result":1,"data":[$rows]}}"""
    }

    @Test
    fun thirtyFiveItemsAcrossTwoPagesRequestsOffsetZeroAndThirty() {
        // 用真实解析器解析两页响应：第一页 30 条，第二页 5 条（短页）
        val rawPages = listOf(rawPage(1..30), rawPage(31..35))
        val requested = mutableListOf<Pair<Int, Int>>()
        val result = WanxiaoCardRepository.collectTradePages { beginIndex, count ->
            requested += beginIndex to count
            val raw = when (beginIndex) {
                0 -> rawPages[0]
                30 -> rawPages[1]
                else -> error("unexpected beginIndex=$beginIndex")
            }
            WanxiaoCardRepository.parseTradeDetail(raw)
        }
        assertEquals(listOf(0 to 30, 30 to 30), requested)
        assertEquals(2, result.pagesFetched)
        assertEquals((1..35).map { "J$it" }, result.items.map { it.id })
        assertFalse(result.reachedPageLimit)
    }

    @Test
    fun exactlyThirtyItemsProbesNextPageAndStopsOnEmptyPage() {
        val server = (1..30).map { tx("J$it") }
        val requested = mutableListOf<Pair<Int, Int>>()
        val result = WanxiaoCardRepository.collectTradePages { beginIndex, count ->
            requested += beginIndex to count
            server.drop(beginIndex).take(count)
        }
        // 满 30 条不足以证明结束，必须再请求 beginIndex=30，收到空页才停止
        assertEquals(listOf(0 to 30, 30 to 30), requested)
        assertEquals(2, result.pagesFetched)
        assertEquals(server.map { it.id }, result.items.map { it.id })
        assertFalse(result.reachedPageLimit)
    }

    @Test
    fun emptyFirstPageStopsAfterSingleRequest() {
        val requested = mutableListOf<Pair<Int, Int>>()
        val result = WanxiaoCardRepository.collectTradePages { beginIndex, count ->
            requested += beginIndex to count
            emptyList()
        }
        assertEquals(listOf(0 to 30), requested)
        assertEquals(1, result.pagesFetched)
        assertTrue(result.items.isEmpty())
        assertFalse(result.reachedPageLimit)
    }

    @Test
    fun duplicateFullPageIsNotAccumulatedTwiceAndStopsPagination() {
        val page = (1..30).map { tx("J$it") }
        val requested = mutableListOf<Pair<Int, Int>>()
        val result = WanxiaoCardRepository.collectTradePages { beginIndex, count ->
            requested += beginIndex to count
            page // 模拟服务端忽略 beginIndex，每次都返回同一页
        }
        assertEquals(listOf(0 to 30, 30 to 30), requested)
        assertEquals(2, result.pagesFetched)
        assertEquals(page.map { it.id }, result.items.map { it.id })
        assertFalse(result.reachedPageLimit)
    }

    @Test
    fun duplicateContentWithDifferentOrderAlsoStops() {
        val page = (1..30).map { tx("J$it") }
        val requested = mutableListOf<Int>()
        val result = WanxiaoCardRepository.collectTradePages { beginIndex, _ ->
            requested += beginIndex
            if (beginIndex == 0) page else page.reversed()
        }
        assertEquals(listOf(0, 30), requested)
        assertEquals(2, result.pagesFetched)
        assertEquals(30, result.items.size)
        assertFalse(result.reachedPageLimit)
    }

    @Test
    fun paginationStopsAtSafetyPageLimitWithoutExtraRequest() {
        val requested = mutableListOf<Pair<Int, Int>>()
        val result = WanxiaoCardRepository.collectTradePages { beginIndex, count ->
            requested += beginIndex to count
            (beginIndex until beginIndex + count).map { tx("J$it") }
        }
        val expectedIndexes = (0 until WanxiaoCardRepository.TRADE_DETAIL_MAX_PAGES).map {
            it * WanxiaoCardRepository.TRADE_DETAIL_PAGE_SIZE
        }
        assertEquals(expectedIndexes.map { it to WanxiaoCardRepository.TRADE_DETAIL_PAGE_SIZE }, requested)
        assertEquals(WanxiaoCardRepository.TRADE_DETAIL_MAX_PAGES, result.pagesFetched)
        assertEquals(
            WanxiaoCardRepository.TRADE_DETAIL_MAX_PAGES * WanxiaoCardRepository.TRADE_DETAIL_PAGE_SIZE,
            result.items.size,
        )
        assertTrue(result.reachedPageLimit)
    }

    @Test
    fun requestParamCarriesRangeOffsetAndPageSize() {
        val param = Json.parseToJsonElement(
            WanxiaoCardRepository.buildTradeDetailParam("2026-12-01", "2026-12-22", 30, 30),
        ) as JsonObject
        assertEquals("2026-12-01", param["beginDate"]!!.jsonPrimitive.content)
        assertEquals("2026-12-22", param["endDate"]!!.jsonPrimitive.content)
        assertEquals(30, param["beginIndex"]!!.jsonPrimitive.int)
        assertEquals(30, param["count"]!!.jsonPrimitive.int)
    }

    @Test
    fun mergedTradesAreDedupedSortedNewestFirstAndCappedAtFifty() {
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        val base = LocalDateTime.of(2026, 12, 19, 12, 0, 0)
        val collected = (1..60).map {
            tx("J$it", base.plusMinutes(it.toLong()).format(fmt))
        } + tx("J60", "2026-12-19 14:00:00")
        val merged = WanxiaoCardRepository.mergeRecentTrades(collected)
        assertEquals(50, merged.size)
        assertEquals(merged.size, merged.map { it.id }.distinct().size)
        assertEquals("J60", merged.first().id)
        assertEquals("J11", merged.last().id)
        assertEquals(merged.map { it.timeText }.sortedDescending(), merged.map { it.timeText })
    }
}
