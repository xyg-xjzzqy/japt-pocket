package com.japt.pocket.v2.data.library

import com.japt.pocket.v2.core.security.AccountEpochGuard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibAccountAndParserTest {

    @Test
    fun inactiveOrResetEpochCannotCommitLateResults() {
        val guard = AccountEpochGuard<Long>()
        val initial = guard.capture()
        assertFalse(guard.isCurrent(initial))
        assertNull(guard.currentEpoch())

        val first = guard.reset(1L, activeNow = true)
        assertTrue(guard.isCurrent(first))
        assertEquals(1L, guard.currentEpoch())

        // 同一账号静默续签不重建 epoch；业务结果仍然有效。
        val sameEpochCapture = guard.capture()
        assertTrue(guard.isCurrent(first))
        assertTrue(guard.isCurrent(sameEpochCapture))

        // 换号后旧 token 即使 epoch 数值后来再次相同也不能写回。
        val second = guard.reset(2L, activeNow = true)
        assertFalse(guard.isCurrent(first))
        assertTrue(guard.isCurrent(second))
        val backToFirst = guard.reset(1L, activeNow = true)
        assertFalse(guard.isCurrent(first))
        assertFalse(guard.isCurrent(second))
        assertTrue(guard.isCurrent(backToFirst))

        val signedOut = guard.reset(null, activeNow = false)
        assertFalse(guard.isCurrent(backToFirst))
        assertFalse(guard.isCurrent(signedOut))
        assertNull(guard.currentEpoch())
        assertFalse(guard.isCurrent(guard.reset(1L, activeNow = false)))
        assertNull(guard.currentEpoch())
    }

    @Test
    fun renewSuccessWithRemainingCountIsNotMisreadAsFailure() {
        val result = LibParser.parseRenewResult(
            "<html><body>续借成功！续借次数：2。新应还日期：2026-12-31</body></html>",
            httpCode = 200,
        )
        assertEquals(true, result.ok)
        assertTrue(result.message.contains("2026-12-31"))
    }

    @Test
    fun renewFailureAndAmbiguousResponsesStayDistinct() {
        val exceeded = LibParser.parseRenewResult(
            "<div>续借失败：已超过最大续借次数</div>",
            httpCode = 200,
        )
        assertEquals(false, exceeded.ok)
        val insufficient = LibParser.parseRenewResult("<div>续借次数不足</div>", httpCode = 200)
        assertEquals(false, insufficient.ok)

        // 超时/5xx 或不可识别页面必须返回未知（调用方提示待核对），不能谎报失败诱导重试。
        assertNull(LibParser.parseRenewResult("<div>续借成功</div>", httpCode = 500).ok)
        assertNull(LibParser.parseRenewResult("<div>处理中，请稍候</div>", httpCode = 200).ok)
        assertNull(LibParser.parseRenewResult("", httpCode = 200).ok)
    }

    @Test
    fun brokenOrEmptyJsonLoansDoNotThrowAndDoNotInventRows() {
        assertTrue(LibParser.parseJsonLoans("{not-json").isEmpty())
        assertTrue(LibParser.parseJsonLoans("{\"rows\":[]}").isEmpty())
        assertTrue(LibParser.parseJsonLoans("{\"title\":\"无有效日期\"}").isEmpty())

        val loan = LibParser.parseJsonLoans(
            "{\"rows\":[{\"title\":\"算法导论\",\"dueDate\":\"2026-12-31\",\"barcode\":\"B9\"}]}",
        )
        assertEquals(1, loan.size)
        assertEquals("B9", loan.first().barcode)
        assertEquals("2026-12-31", loan.first().dueDateIso)
    }

    @Test
    fun parserKeepsOnlySameOriginRenewLink() {
        val html = """
            <table>
              <tr><th>题名</th><th>条码号</th><th>应还日期</th><th>操作</th></tr>
              <tr><td>书A</td><td>B1</td><td>2026-12-31</td>
                  <td><a href="https://evil.example/opac/loan/doRenew?id=1">续借</a></td></tr>
            </table>
        """.trimIndent()
        val foreign = LibParser.parseLoans(html, "https://lib.japt.com.cn:8090")
        assertEquals(1, foreign.size)
        assertNull(foreign.first().renewUrl)

        val local = LibParser.parseLoans(html.replace("https://evil.example", "https://lib.japt.com.cn:8090"), "https://lib.japt.com.cn:8090")
        assertEquals("https://lib.japt.com.cn:8090/opac/loan/doRenew?id=1", local.first().renewUrl)
    }
}
