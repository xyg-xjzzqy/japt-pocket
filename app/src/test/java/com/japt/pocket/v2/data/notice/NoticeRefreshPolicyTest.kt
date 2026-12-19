package com.japt.pocket.v2.data.notice

import com.japt.pocket.v2.core.error.AppError
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeRefreshPolicyTest {

    private fun item(id: String, date: String, title: String = "关于${id}的通知") = NoticeItem(
        id = id,
        title = title,
        url = "https://www.japt.com.cn/info/1001/${id}.htm",
        channelId = "school_tzgg",
        channelName = "全校通知",
        source = "学校官网",
        date = date,
    )

    @Test
    fun parseDetailRejectsLoginErrorAndEmptyShells() {
        val login = """
            <html><head><title>统一身份认证</title></head><body>
            <form action="/cas/login"><input type="text" name="username"><input type="password" name="password">
            <button>登录</button></form></body></html>
        """.trimIndent()
        val loginDetail = NoticeParser.parseDetail(login, "https://www.japt.com.cn/info/1001/1.htm")
        assertEquals("登录页", loginDetail.rejectedReason)
        assertTrue(loginDetail.blocks.isEmpty())

        val error = """
            <html><head><title>404 Not Found</title></head><body><h1>404</h1><p>您访问的页面不存在</p></body></html>
        """.trimIndent()
        val errorDetail = NoticeParser.parseDetail(error, "https://www.japt.com.cn/info/1001/2.htm")
        assertEquals("错误页", errorDetail.rejectedReason)
        assertTrue(errorDetail.blocks.isEmpty())

        val empty = "<html><head><title>通知公告</title></head><body><div id=\"app\"></div></body></html>"
        val emptyDetail = NoticeParser.parseDetail(empty, "https://www.japt.com.cn/info/1001/3.htm")
        assertTrue(emptyDetail.rejectedReason.isNotBlank())
        assertTrue(emptyDetail.blocks.isEmpty())
    }

    @Test
    fun parseDetailKeepsRealGenericArticleButRejectsTitleOnlyPage() {
        val real = """
            <html><head><title>关于开展春季志愿服务的通知-吉安职业技术学院</title></head><body>
            <nav><a href="/">首页</a><a href="/tzgg.htm">通知公告</a></nav>
            <article>
              <h1>关于开展春季志愿服务的通知</h1>
              <p>各二级学院、各部门：为弘扬志愿服务精神，现就春季志愿服务有关工作安排通知如下。</p>
              <p>请各单位于本月二十日前完成志愿者招募并及时报送相关材料，逾期不再受理。</p>
            </article>
            <footer>版权所有 吉安职业技术学院</footer></body></html>
        """.trimIndent()
        val detail = NoticeParser.parseDetail(real, "https://www.japt.com.cn/info/1001/88.htm")
        assertEquals("", detail.rejectedReason)
        assertFalse(detail.isEmpty)

        val titleOnly = """
            <html><head><title>关于开展春季志愿服务的通知</title></head><body>
            <article><h1>关于开展春季志愿服务的通知</h1></article></body></html>
        """.trimIndent()
        val shell = NoticeParser.parseDetail(titleOnly, "https://www.japt.com.cn/info/1001/89.htm")
        assertEquals("正文为空", shell.rejectedReason)
    }

    @Test
    fun mergePartialFailureNeverLooksLikeCompleteFreshList() {
        val fresh = item("2", "2026-11-02")
        val outcome = NoticeRefreshPolicy.merge(
            listOf("全校通知", "教务公告"),
            listOf(Result.success(listOf(fresh)), Result.failure(AppError.Server(503, "busy"))),
        )
        assertTrue(outcome is NoticeRefreshOutcome.Partial)
        outcome as NoticeRefreshOutcome.Partial
        assertEquals(listOf("教务公告"), outcome.failedChannels)
        assertEquals(listOf(fresh), outcome.items)
        assertFalse(NoticeRefreshPolicy.shouldReplaceCache(outcome))
    }

    @Test
    fun mergeAllSuccessCombinesDedupesAndRejectsEmptyAsParseFailure() {
        val a = item("1", "2026-10-01")
        val b = item("2", "2026-11-02", title = a.title)
        val newest = item("3", "2026-12-03")
        val complete = NoticeRefreshPolicy.merge(
            listOf("A", "B"),
            listOf(Result.success(listOf(a, b)), Result.success(listOf(a.copy(url = a.url + "?dup"), newest))),
        )
        assertTrue(complete is NoticeRefreshOutcome.Complete)
        // 同 id 的重复项去掉；同标题时保留日期更新的那条。
        assertEquals(listOf("3", "2"), complete.items.map { it.id })
        assertTrue(NoticeRefreshPolicy.shouldReplaceCache(complete))

        val empty = NoticeRefreshPolicy.merge(
            listOf("A", "B"),
            listOf(Result.success(emptyList()), Result.success(emptyList())),
        )
        assertTrue(empty is NoticeRefreshOutcome.Failed)
        assertTrue((empty as NoticeRefreshOutcome.Failed).error is AppError.Parse)
        assertFalse(NoticeRefreshPolicy.shouldReplaceCache(empty))
    }

    @Test
    fun mergeAllFailedKeepsFirstErrorAndRethrowsCancellation() {
        val first = AppError.Network("offline")
        val failed = NoticeRefreshPolicy.merge(
            listOf("A", "B"),
            listOf(Result.failure(first), Result.failure(AppError.Server(500, "boom"))),
        )
        assertTrue(failed is NoticeRefreshOutcome.Failed)
        assertSame(first, (failed as NoticeRefreshOutcome.Failed).error)

        var caught: Throwable? = null
        try {
            NoticeRefreshPolicy.merge(
                listOf("A", "B"),
                listOf(Result.success(listOf(item("1", "2026-01-01"))), Result.failure(CancellationException("job cancelled"))),
            )
        } catch (e: Throwable) {
            caught = e
        }
        assertTrue(caught is CancellationException)
    }
}
