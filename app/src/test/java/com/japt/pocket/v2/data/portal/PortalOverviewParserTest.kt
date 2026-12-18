package com.japt.pocket.v2.data.portal

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalOverviewParserTest {

    private fun parse(raw: String) = Json.parseToJsonElement(raw)

    @Test
    fun parsesAllPortalOverviewSources() {
        val profile = PortalOverviewParser.profile(parse("""{"userName":"张三","userId":"20260001"}"""))
        assertEquals("张三", profile?.displayName)
        assertEquals("20260001", profile?.userId)

        val todo = PortalOverviewParser.todo(parse("""{"list":[{"todoCount":"5","todoNewCount":"2"}]}"""))
        assertEquals(5, todo?.total)
        assertEquals(2, todo?.newCount)

        val weather = PortalOverviewParser.weather(
            parse("""{"list":[{"weather":"多云","temperature":"22","minTemp":"16","maxTemp":"26","wind":"北风","windLevel":"2级"}]}"""),
        )
        assertEquals("多云", weather?.condition)
        assertEquals(22.0, weather?.temperature ?: 0.0, 0.01)

        val balance = PortalOverviewParser.cardBalance(parse("""{"list":[{"JYYE":"128.50"}]}"""))
        assertEquals(128.50, balance ?: 0.0, 0.001)

        val borrowed = PortalOverviewParser.borrowedBooks(parse("""{"list":[{"YJSL":"3"}]}"""))
        assertEquals(3, borrowed)

        val mail = PortalOverviewParser.mail(parse("""{"list":[{"totalCount":"14","newCount":"4"}]}"""))
        assertEquals(14, mail?.total)
        assertEquals(4, mail?.unread)

        val academic = PortalOverviewParser.academicCalendar(
            parse("""{"xqj":"7","weekcount":"18","resultsJsonArr":[["高数",""],["英语"]]}"""),
        )
        assertEquals(7, academic?.week)
        assertEquals(18, academic?.totalWeeks)
        assertEquals(2, academic?.classCount)

        val sched = PortalOverviewParser.schedule(
            parse("""{"list":[{"id":"1","title":"<b>班会</b>","startTime":"2026-10-02 14:30","endTime":"15:30","location":"实训楼201"}]}"""),
        )
        assertEquals(1, sched?.size)
        assertEquals("班会", sched?.first()?.title)
        assertEquals("14:30 - 15:30", sched?.first()?.timeText)

        val notices = PortalOverviewParser.notices(
            parse("""{"list":[{"infoId":"99","infoTitle":"关于放假的通知","publishTime":"2026-10-01 09:00","infoUrl":"https://www.japt.com.cn/info/1001/99.htm"},{"infoId":"100","infoTitle":"非法链接过滤","publishTime":"2026-10-02","infoUrl":"javascript:alert(1)"}]}"""),
            fallbackColumn = "学院要闻",
        )
        assertEquals(2, notices?.size)
        assertEquals("学院要闻", notices?.first()?.column)
        assertEquals("2026-10-01", notices?.first()?.publishedDate)
        assertEquals("https://www.japt.com.cn/info/1001/99.htm", notices?.first()?.url)
        assertEquals("", notices?.last()?.url)
    }

    @Test
    fun parsesGenericCardSectionsAndHandlesEmpty() {
        val sections = PortalOverviewParser.genericCardSections(
            parse("""{"data":{"cardno":"668812","balance":"45.2","rows":[{"tradetime":"10-02 12:00","amount":"12.5","place":"一食堂"}]}}"""),
        )
        assertTrue(sections.isNotEmpty())
        assertEquals("¥45.20", sections.first().fields.first { it.label == "余额" }.value)
        assertNotNull(sections.last().rows.firstOrNull())
        assertEquals(45.20, PortalOverviewParser.extractBalanceFromSections(sections) ?: 0.0, 0.001)
        assertNull(PortalOverviewParser.cardBalance(parse("""{"list":[]}""")))
        assertEquals(0.0, PortalOverviewParser.cardBalance(parse("""{"list":[{"JYYE":"0"}]}""")) ?: -1.0, 0.001)
    }

    @Test
    fun extractsYktxqCardRefsIncludingPortalTypoCommpentName() {
        val raw = """
            {
              "pageContent": {
                "component": [{
                  "componentArea": [{
                    "id": "9bbe207e",
                    "key": "9bbe207e",
                    "cardProps": {
                      "cardName": "一卡通详情",
                      "commpentName": "ListComponent",
                      "cardId": "4affff7aa062400eb89d232778c7d131"
                    }
                  }]
                }]
              }
            }
        """.trimIndent()
        val refs = PortalOverviewParser.extractYktxqCardRefs(parse(raw))
        assertEquals(1, refs.size)
        assertEquals("9bbe207e" to "4affff7aa062400eb89d232778c7d131", refs.first())
    }

    @Test
    fun filtersNoiseKeysFormatsTimestampsAndParsesTransactions() {
        val raw = """
            {
              "data": {
                "id": "99999",
                "orgId": "org_1",
                "kzt": "正常",
                "rows": [
                  {"id":"1","rownum_":"1","shmc":"第一食堂二楼","jylx":"餐费消费","jyje":"12.5","jyye":"87.5","jysj":"20261002123045"},
                  {"id":"2","shmc":"校园卡圈存","jylx":"微信充值","jyje":"100","jyye":"100","jysj":"2026-10-01T08:15:00.000+08:00"}
                ]
              }
            }
        """.trimIndent()
        val sections = PortalOverviewParser.genericCardSections(parse(raw))
        val scalarLabels = sections.flatMap { it.fields }.map { it.label }
        assertTrue("卡状态" in scalarLabels)
        assertTrue("id" !in scalarLabels && "orgId" !in scalarLabels)

        val txRows = sections.flatMap { it.rows }
        assertEquals(2, txRows.size)

        val spend = PortalOverviewParser.parseTransactionRow(txRows[0])
        assertNotNull(spend)
        assertEquals("第一食堂二楼", spend?.title)
        assertEquals("餐费消费 · 2026-10-02 12:30", spend?.subtitle)
        assertEquals("-¥12.50", spend?.amountText)
        assertEquals(false, spend?.isIncome)
        assertEquals("¥87.50", spend?.balanceAfter)

        val topUp = PortalOverviewParser.parseTransactionRow(txRows[1])
        assertNotNull(topUp)
        assertEquals("校园卡圈存", topUp?.title)
        assertEquals("微信充值 · 2026-10-01 08:15", topUp?.subtitle)
        assertEquals("+¥100.00", topUp?.amountText)
        assertEquals(true, topUp?.isIncome)
    }
}
