package com.japt.pocket.v2.data.notice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeParserTest {

    @Test
    fun parseDetailHandlesVsbContent2AndDoesNotHijackTitleFromFooter() {
        val html = """
            <html>
            <head><title>2026年五一放假安排通知-吉安职业技术学院</title></head>
            <body>
              <div class="sidebar">
                <h3>井冈山应用科技学校赴吉安桌面说电子商务有限公司开展访企拓岗活动</h3>
              </div>
              <form name="_newscontent_fromname">
                <div class="article-header">
                  <h2>2026年五一放假安排通知</h2>
                  <p>发布日期：2026-04-20 来源：党政办公室</p>
                </div>
                <div id="vsb_content_2">
                  <div class="v_news_content">
                    <p>各二级学院、各部门：根据国务院办公厅通知精神，现将放假安排通知如下。</p>
                    <p>一、5月1日至5月5日放假调休，共5天。</p>
                  </div>
                </div>
                <ul class="att-list">
                  <li>附件【<a href="/system/_content/download.jsp?urltype=news.DownloadAttachUrl&owner=1&wbfileid=99">值班安排表.docx</a>】</li>
                </ul>
              </form>
              <footer>
                <h3>井冈山应用科技学校赴吉安桌面说电子商务有限公司开展访企拓岗活动</h3>
              </footer>
            </body>
            </html>
        """.trimIndent()

        val detail = NoticeParser.parseDetail(html, "https://www.japt.com.cn/info/1001/8888.htm")
        assertEquals("2026年五一放假安排通知", detail.title)
        assertEquals("2026-04-20", detail.date)
        assertEquals("党政办公室", detail.origin)
        assertFalse(detail.isEmpty)
        val paragraphs = detail.blocks.filterIsInstance<NoticeBlock.Paragraph>()
        assertEquals(2, paragraphs.size)
        assertTrue(paragraphs[0].text.contains("国务院办公厅"))
        val links = detail.blocks.filterIsInstance<NoticeBlock.Link>()
        assertEquals(1, links.size)
        assertTrue(links[0].attachment)
        assertEquals("值班安排表.docx", links[0].text)
        assertTrue(links[0].url.startsWith("https://www.japt.com.cn/system/_content/download.jsp"))
    }

    @Test
    fun parseDetailExtractsEmbeddedPdfFromShowVsbpdfIframe() {
        val html = """
            <html>
            <head><title>关于开展奖学金评选的通知-吉安职业技术学院学工处</title></head>
            <body>
              <form name="_newscontent_fromname">
                <h3>关于开展奖学金评选的通知</h3>
                <div>时间：2026-09-18</div>
                <div id="vsb_content_500">
                  <script>showVsbpdfIframe("/_upload/article/files/2026/scholarship.pdf","100%","700","","");</script>
                </div>
              </form>
              <div class="footer"><h3>井冈山应用科技学校赴吉安桌面说电子商务有限公司开展访企拓岗活动</h3></div>
            </body>
            </html>
        """.trimIndent()

        val detail = NoticeParser.parseDetail(html, "https://www.japt.com.cn/xgc/info/1099/3001.htm")
        assertEquals("关于开展奖学金评选的通知", detail.title)
        assertEquals("2026-09-18", detail.date)
        val links = detail.blocks.filterIsInstance<NoticeBlock.Link>()
        assertEquals(1, links.size)
        assertEquals("https://www.japt.com.cn/_upload/article/files/2026/scholarship.pdf", links[0].url)
    }

    @Test
    fun parseDetailFallsBackToTitleTagInsteadOfFooterWhenNoBodyFound() {
        val html = """
            <html>
            <head><title>期末考试考场安排公示-吉安职业技术学院教务处</title></head>
            <body>
              <div class="unknown-wrapper"></div>
              <div class="hot-footer">
                <h3>井冈山应用科技学校赴吉安桌面说电子商务有限公司开展访企拓岗活动</h3>
              </div>
            </body>
            </html>
        """.trimIndent()

        val detail = NoticeParser.parseDetail(html, "https://www.japt.com.cn/jwc/info/1027/9999.htm")
        assertEquals("期末考试考场安排公示", detail.title)
        assertTrue(detail.isEmpty)
        assertTrue(detail.diagnostic.contains("body=none"))
    }

    @Test
    fun parseDetailMatchesVNewsContentAndOrisrcImages() {
        val html = """
            <html>
            <head><title>迎新活动通知-吉安职业技术学院</title></head>
            <body>
              <div class="nav"><h3>井冈山应用科技学校赴吉安桌面说电子商务有限公司开展访企拓岗活动</h3></div>
              <div class="art-header"><h1>迎新活动通知</h1><p>发布日期：2026-09-01</p></div>
              <div class="v_news_content">
                <p>欢迎新同学报到！</p>
                <img src="/images/thumb.jpg" orisrc="/__local/A/B/campus.jpg" alt="校园地图" />
              </div>
            </body>
            </html>
        """.trimIndent()

        val detail = NoticeParser.parseDetail(html, "https://www.japt.com.cn/info/1010/1234.htm")
        assertEquals("迎新活动通知", detail.title)
        val imgs = detail.blocks.filterIsInstance<NoticeBlock.Image>()
        assertEquals(1, imgs.size)
        assertEquals("https://www.japt.com.cn/__local/A/B/campus.jpg", imgs[0].url)
    }
}
