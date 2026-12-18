package com.japt.pocket.v2.data.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibParserTest {

    @Test
    fun parsesSearchCardsHoldingAndCategoryTree() {
        val searchHtml = """
            <div class="bookmeta" bookrecno="208083">
              <span class="bookmetaTitle"><a href="javascript:bookDetail(208083,1,0);">红楼梦</a></span>
              著者: <a>(清)曹雪芹著</a>
              出版社: <a>人民文学出版社</a> 出版日期: 2018
              <span class="callnosSpan">I242/99</span>
            </div>
            <script>baseParam+="&numFound=42"</script>
            <span>共 3 页</span>
        """.trimIndent()
        val page = LibParser.parseSearchPage(searchHtml, "https://lib.japt.com.cn:8090", 1)
        assertEquals(1, page.hits.size)
        assertEquals("208083", page.hits.first().bookRecno)
        assertEquals("红楼梦", page.hits.first().title)
        assertEquals(42, page.totalCount)
        assertEquals(3, page.totalPages)

        val holdingJson = """
            {
              "holdingList":[{"bookrecno":"208083","state":"2","barcode":"ZYZ001","callno":"I242/99","curlib":"JAZY","curlocal":"MJSK"}],
              "holdStateMap":{"2":{"stateName":"在馆"}},
              "libcodeMap":{"JAZY":"吉安职业技术学院"},
              "localMap":{"MJSK":"密集书库"}
            }
        """.trimIndent()
        val copies = LibParser.parseHolding(holdingJson, "208083")
        assertEquals(1, copies.size)
        assertTrue(copies.first().available)
        assertEquals("密集书库", copies.first().local)

        val xml = """<records><record><id>2</id><name><![CDATA[I]]></name><categoryDesc><![CDATA[I 文学]]></categoryDesc><childrenCount>5</childrenCount></record></records>"""
        val cats = LibParser.parseCategoryTree(xml)
        assertEquals(1, cats.size)
        assertEquals("I", cats.first().name)
    }

    @Test
    fun distinguishesSignedInPageFromReaderLoginPage() {
        val signedInHtml = """<div>欢迎您：同学 <a href="/opac/reader/login">登录</a></div>"""
        assertTrue(LibParser.looksSignedIn(signedInHtml))
        assertFalse(LibParser.looksLikeReaderLogin(signedInHtml))

        val loginHtml = """<form>读者登录 读者证号 <input type="password" name="rdPasswd" /></form>"""
        assertTrue(LibParser.looksLikeReaderLogin(loginHtml))
    }

    @Test
    fun parsesLoansWithColspanUnclosedJspAndPositionalFallback() {
        // 1. 表头含 colspan + 老 JSP 省略 </td></tr>
        val jspTable = """
            <table>
              <tr><th colspan="2">题名</th><th>条码号</th><th>借出日期</th><th>应还日期</th></tr>
              <tr><td>深入理解计算机系统<td><td>B1002938<td>2026-09-10<td>2026-10-10
            </table>
        """.trimIndent()
        val headerLoans = LibParser.parseLoans(jspTable, "https://lib.japt.com.cn:8090")
        assertEquals(1, headerLoans.size)
        assertEquals("深入理解计算机系统", headerLoans[0].title)
        assertEquals("B1002938", headerLoans[0].barcode)
        assertEquals("2026-10-10", headerLoans[0].dueDateIso)

        // 2. 无表头表格走位置兜底，同时排除信息公告噪声行
        val positionalHtml = """
            <table>
              <tr><td>信息公告：国庆开馆通知</td><td>2026-09-30</td></tr>
              <tr><td>算法导论（原书第3版）</td><td>科尔曼</td><td>2026-09-12</td><td>2026-10-12</td><td><a href="/opac/loan/doRenew?id=99">续借</a></td></tr>
            </table>
        """.trimIndent()
        val posLoans = LibParser.parseLoans(positionalHtml, "https://lib.japt.com.cn:8090")
        assertEquals(1, posLoans.size)
        assertEquals("算法导论（原书第3版）", posLoans[0].title)
        assertEquals("2026-10-12", posLoans[0].dueDateIso)
        assertEquals("https://lib.japt.com.cn:8090/opac/loan/doRenew?id=99", posLoans[0].renewUrl)

        // 3. 空结果页识别与诊断输出
        val emptyPage = """<div>对不起，找不到符合的记录!</div>"""
        assertTrue(LibParser.looksLikeEmptyResult(emptyPage))
        assertTrue(LibParser.inspect(emptyPage).contains("空结果提示=true"))
    }

    @Test
    fun buildsClassDiscoverySearchUrlCorrectly() {
        val url = LibClient.searchUrl(
            LibSearchSpec(
                keyword = "I",
                field = SearchField.CLASS,
                sort = SortBy.LOANNUM,
                onlyHolding = true,
                page = 3,
                rows = 20,
            ),
        )
        assertTrue(url.contains("q=I"))
        assertTrue(url.contains("searchWay=class"))
        assertTrue(url.contains("sortWay=loannum_sort"))
        assertTrue(url.contains("hasholding=1"))
        assertTrue(url.contains("page=3"))
    }
}
