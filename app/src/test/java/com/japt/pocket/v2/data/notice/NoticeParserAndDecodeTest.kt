package com.japt.pocket.v2.data.notice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class NoticeParserAndDecodeTest {

    @Test
    fun parsesBodaCmsListAndMarksPinnedItems() {
        val ch = NOTICE_CHANNELS.first { it.id == "jwc_tzgg" }
        val html = """
            <ul>
              <li id="line_u9_0"><a href="info/1027/1600.htm"><div class="tx-date"><span>06-10</span><b>2026</b></div><h3>置顶通知</h3><p>重要提示</p></a></li>
              <li id="line_u9_1"><a href="info/1027/1656.htm"><div class="tx-date"><span>09-14</span><b>2026</b></div><h3>新学期选课通知</h3><p>请按时选课</p></a></li>
            </ul>
            <a href="tzgg/11.htm">下页</a>
        """.trimIndent()
        val page = NoticeParser.parseList(html, ch.listUrl, ch)
        assertEquals(2, page.items.size)
        assertTrue(page.items[0].pinned)
        assertEquals("2026-06-10", page.items[0].date)
        assertEquals("https://www.japt.com.cn/jwc/tzgg/11.htm", page.nextUrl)
    }

    @Test
    fun parsesSchoolNoticeBoxDateJobListAndProcedures() {
        val schoolCh = NOTICE_CHANNELS.first { it.id == "school_tzgg" }
        val schoolHtml = """
            <div class="text-list"><ul>
              <li><a href="info/1060/175841.htm">
                <div class="date"><b>24</b><span>2026.11</span></div>
                <div class="tx"><h3 class="line1">关于2025-2026学年学校奖学金奖励对象的公示</h3><p class="line1">公示期5个工作日</p></div>
              </a></li>
            </ul></div>
        """.trimIndent()
        val schoolPage = NoticeParser.parseList(schoolHtml, schoolCh.listUrl, schoolCh)
        assertEquals(1, schoolPage.items.size)
        assertEquals("2026-11-24", schoolPage.items[0].date)
        assertEquals("关于2025-2026学年学校奖学金奖励对象的公示", schoolPage.items[0].title)
        assertEquals("https://www.japt.com.cn/info/1060/175841.htm", schoolPage.items[0].url)

        val jobCh = NOTICE_CHANNELS.first { it.id == "jyxxw_zpxx" }
        val jobHtml = """
            <ul class="list">
              <li><a href="info/1098/2915.htm"><span>2026-12-04</span>南亚新材料科技股份有限公司2026招聘简章</a></li>
            </ul>
        """.trimIndent()
        val jobPage = NoticeParser.parseList(jobHtml, jobCh.listUrl, jobCh)
        assertEquals(1, jobPage.items.size)
        assertEquals("2026-12-04", jobPage.items[0].date)
        assertEquals("南亚新材料科技股份有限公司2026招聘简章", jobPage.items[0].title)

        val procCh = NOTICE_CHANNELS.first { it.id == "jwc_bslc" }
        val procHtml = """
            <ul>
              <li><a href="../info/1035/2017.htm">12-10 2026 学籍异动办理流程</a></li>
            </ul>
        """.trimIndent()
        val procPage = NoticeParser.parseList(procHtml, procCh.listUrl, procCh)
        assertEquals(1, procPage.items.size)
        assertEquals("2026-12-10", procPage.items[0].date)
        assertEquals("学籍异动办理流程", procPage.items[0].title)
        assertEquals("https://www.japt.com.cn/jwc/info/1035/2017.htm", procPage.items[0].url)
    }

    @Test
    fun parsesDetailBlocksAndDecodesGbkFallback() {
        val detailHtml = """
            <h3>放假安排</h3>
            <div id="vsb_content">
              <p>第一段内容</p>
              <table>
                <tr><th>事项</th><th>时间</th></tr>
                <tr><td>返校报到</td><td>9月1日</td></tr>
              </table>
              <p><a href="../../files/notice.pdf">附件通知.pdf</a></p>
            </div>
        """.trimIndent()
        val detail = NoticeParser.parseDetail(detailHtml, "https://www.japt.com.cn/jwc/info/1027/1656.htm")
        assertEquals("放假安排", detail.title)
        assertTrue(detail.blocks.any { it is NoticeBlock.Paragraph && it.text == "第一段内容" })
        val table = detail.blocks.filterIsInstance<NoticeBlock.Table>().firstOrNull()
        assertEquals(listOf(listOf("事项", "时间"), listOf("返校报到", "9月1日")), table?.rows)
        assertTrue(detail.blocks.any { it is NoticeBlock.Link && it.attachment && it.url.endsWith("/files/notice.pdf") })

        val gbkBytes = "教务处通知".toByteArray(Charset.forName("GB18030"))
        assertEquals("教务处通知", NoticeRepository.decode(gbkBytes, "text/html"))
    }
}
