package com.japt.pocket.v2.data.notice

import com.japt.pocket.v2.core.error.AppError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeRepositoryParseTest {

    private fun parse(raw: String): OfficialSearchPage =
        NoticeRepository.parseOfficialSearchResponse(raw, "奖学金", 0, 15)

    @Test
    fun malformedSearchEnvelopeIsParseErrorNotEmptySuccess() {
        val badResponses = listOf(
            "",
            "not-json",
            "[]",
            "{}",
            """{"data":{}}""",
            """{"data":{"page":{}}}""",
            """{"data":{"page":{"total":2}}}""",
            """{"data":{"page":{"total":2,"records":{}}}}""",
            """{"data":{"page":{"total":"many","records":[]}}}""",
        )
        badResponses.forEach { raw ->
            var caught: Throwable? = null
            try {
                parse(raw)
            } catch (e: Throwable) {
                caught = e
            }
            assertTrue("raw=$raw 应报解析错误，实际=$caught", caught is AppError.Parse)
        }
    }

    @Test
    fun explicitZeroResultsStaysEmptyButValidItemsStillParse() {
        val explicitZero = parse("""{"data":{"page":{"total":0,"records":[]}}}""")
        assertEquals(0, explicitZero.total)
        assertTrue(explicitZero.items.isEmpty())
        assertFalse(explicitZero.hasMore)

        val omittedRecordsWhenZero = parse("""{"data":{"page":{"total":0}}}""")
        assertTrue(omittedRecordsWhenZero.items.isEmpty())

        val ok = parse(
            """{"data":{"page":{"total":2,"records":[
                {"id":"a1","title":"<em>奖学金</em>评审通知","url":"/info/1001/1.htm","createDate":"2026-11-20 09:00:00"},
                {"id":"","title":" ","url":"/bad.htm"}
            ]}}}""",
        )
        assertEquals(2, ok.total)
        assertEquals(1, ok.items.size)
        val item = ok.items.single()
        assertEquals("search_a1", item.id)
        assertEquals("奖学金评审通知", item.title)
        assertEquals("2026-11-20", item.date)
        assertTrue(item.url.startsWith("https://"))
        assertTrue(ok.hasMore)
    }
}
