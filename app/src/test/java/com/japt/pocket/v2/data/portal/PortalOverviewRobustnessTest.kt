package com.japt.pocket.v2.data.portal

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalOverviewRobustnessTest {

    private fun parse(raw: String): JsonElement = Json.parseToJsonElement(raw)

    @Test
    fun rejectsNonFiniteAndOutOfRangeNumericValues() {
        assertNull(PortalOverviewParser.cardBalance(parse("""{"list":[{"JYYE":"NaN"}]}""")))
        assertNull(PortalOverviewParser.cardBalance(parse("""{"list":[{"JYYE":"Infinity"}]}""")))
        assertNull(PortalOverviewParser.cardBalance(parse("""{"list":[{"JYYE":"-Infinity"}]}""")))
        assertNull(PortalOverviewParser.cardBalance(parse("""{"list":[{"JYYE":"1e400"}]}""")))

        val weather = PortalOverviewParser.weather(
            parse("""{"list":[{"weather":"晴","temperature":"NaN","minTemp":"Infinity","maxTemp":"-Infinity"}]}"""),
        )
        assertNotNull(weather)
        assertNull(weather?.temperature)
        assertNull(weather?.minTemperature)
        assertNull(weather?.maxTemperature)
        assertNull(
            PortalOverviewParser.weather(
                parse("""{"list":[{"weather":"","temperature":"NaN","minTemp":"Infinity","maxTemp":"-Infinity"}]}"""),
            ),
        )

        assertNull(PortalOverviewParser.borrowedBooks(parse("""{"list":[{"YJSL":"1e30"}]}""")))
        assertNull(PortalOverviewParser.todo(parse("""{"list":[{"todoCount":"NaN","todoNewCount":"2"}]}""")))
        assertNull(PortalOverviewParser.todo(parse("""{"list":[{"todoCount":"1e30","todoNewCount":"2"}]}""")))
        assertNull(PortalOverviewParser.academicCalendar(parse("""{"xqj":"Infinity","weekcount":"1e30","resultsJsonArr":[]}""")))
        assertNotNull(PortalOverviewParser.todo(parse("""{"list":[{"todoCount":"2147483647","todoNewCount":"0"}]}""")))
    }

    @Test
    fun invalidPresentCountFieldsFailInsteadOfBecomingFakeZero() {
        assertNull(PortalOverviewParser.todo(parse("""{"list":[{"todoCount":"NaN","todoNewCount":"2"}]}""")))
        assertNull(PortalOverviewParser.todo(parse("""{"list":[{"todoCount":"12abc","todoNewCount":"2"}]}""")))
        assertNull(PortalOverviewParser.todo(parse("""{"list":[{"todoCount":{"bad":1},"todoNewCount":"2"}]}""")))
        assertNull(PortalOverviewParser.todo(parse("""{"list":[{"todoCount":"","todoNewCount":"2"}]}""")))
        assertNull(PortalOverviewParser.borrowedBooks(parse("""{"list":[{"YJSL":"NaN"}]}""")))
        assertNull(PortalOverviewParser.borrowedBooks(parse("""{"list":[{"YJSL":["3"]}]}""")))
        assertNull(PortalOverviewParser.mail(parse("""{"list":[{"totalCount":"12abc","newCount":"4"}]}""")))
        assertNull(PortalOverviewParser.mail(parse("""{"list":[{"totalCount":"14","newCount":"-Infinity"}]}""")))

        // 字段真正缺省或服务端明确返回 0/空列表仍是真实成功（真实空），不能被误判为失败。
        assertEquals(PortalTodoSummary(0, 0), PortalOverviewParser.todo(parse("""{"list":[]}""")))
        assertEquals(PortalTodoSummary(0, 0), PortalOverviewParser.todo(parse("""{"list":[{}]}""")))
        assertEquals(0, PortalOverviewParser.borrowedBooks(parse("""{"list":[{}]}""")))
        assertEquals(PortalMailSummary(0, 0), PortalOverviewParser.mail(parse("""{"list":[]}""")))
        assertEquals(PortalTodoSummary(5, 2), PortalOverviewParser.todo(parse("""{"list":[{"todoCount":"5","todoNewCount":"2"}]}""")))
    }

    @Test
    fun malformedMoneyIsRejectedInsteadOfRenderingNaN() {
        val sections = PortalOverviewParser.genericCardSections(
            parse(
                """{"data":{"cardno":"668812","balance":"NaN","rows":[
                    {"shmc":"第一食堂","jylx":"消费","jyje":"NaN","jyye":"Infinity","jysj":"2026-10-02 12:00"},
                    {"shmc":"校园卡圈存","jylx":"充值","jyje":"100","jyye":"100","jysj":"2026-10-02 13:00"}
                ]}}""",
            ),
        )
        val balanceFields = sections.flatMap { it.fields }.filter { it.label == "余额" || it.label == "卡余额" }
        assertTrue(balanceFields.isEmpty())
        assertTrue(sections.flatMap { it.fields }.any { it.label == "卡号" })
        val txRows = sections.flatMap { it.rows }
        assertEquals(1, txRows.size)
        assertEquals("校园卡圈存", PortalOverviewParser.parseTransactionRow(txRows.first())?.title)
        assertTrue(txRows.flatten().none { it.value.contains("NaN") || it.value.contains("Infinity") })

        assertNull(
            PortalOverviewParser.parseTransactionRow(
                listOf(CardField("交易金额", "NaN"), CardField("交易时间", "10-02 12:00")),
            ),
        )
        assertNull(
            PortalOverviewParser.parseTransactionRow(
                listOf(CardField("交易金额", "Infinity"), CardField("商户", "食堂")),
            ),
        )
        assertNull(
            PortalOverviewParser.extractBalanceFromSections(
                listOf(CardSection("账户信息", fields = listOf(CardField("余额", "NaN")))),
            ),
        )
        assertNull(
            PortalOverviewParser.extractBalanceFromSections(
                listOf(CardSection("账户信息", rows = listOf(listOf(CardField("卡余额", "Infinity"))))),
            ),
        )
        assertEquals(
            12.5,
            PortalOverviewParser.extractBalanceFromSections(
                listOf(
                    CardSection(
                        "账户信息",
                        fields = listOf(CardField("余额", "NaN"), CardField("当前余额", "¥12.50")),
                    ),
                ),
            ) ?: 0.0,
            0.001,
        )
    }

    @Test
    fun deeplyNestedConfigDoesNotOverflowAndStillFindsShallowRefs() {
        var deep: JsonElement = JsonPrimitive("leaf")
        repeat(12_000) { deep = JsonObject(mapOf("a" to deep)) }
        assertTrue(PortalOverviewParser.extractYktxqCardRefs(deep).isEmpty())

        val refs = PortalOverviewParser.extractYktxqCardRefs(
            parse(
                """{"page":{"componentArea":[{"key":"area-1","cardProps":{"cardId":"card-1"}}]}}""",
            ),
        )
        assertEquals(listOf("area-1" to "card-1"), refs)
    }

    @Test
    fun academicCalendarIgnoresNonTextMalformedAndDeepCells() {
        val mixed = PortalOverviewParser.academicCalendar(
            parse(
                """{"xqj":"7","weekcount":"18","resultsJsonArr":[["高数",123,true,null,{},"{\"bad\":","{\"courseName\":\"英语\"}",["线代"]]]}""",
            ),
        )
        assertEquals(7, mixed?.week)
        assertEquals(18, mixed?.totalWeeks)
        assertEquals(3, mixed?.classCount)

        val junkOnly = PortalOverviewParser.academicCalendar(
            parse(
                """{"xqj":"","weekcount":"","resultsJsonArr":[[123,true,null,{},"{\"bad\":","[broken",{"foo":"bar"}]]}""",
            ),
        )
        assertNull(junkOnly)

        var deepJson: JsonElement = JsonPrimitive("{\"courseName\":\"深层课\"}")
        // 8 层转义已远超解析器允许的递归深度；继续叠加转义会让测试夹具自身呈指数膨胀。
        repeat(8) { deepJson = JsonPrimitive(deepJson.toString()) }
        val deepCell = PortalOverviewParser.academicCalendar(
            JsonObject(
                mapOf(
                    "xqj" to JsonPrimitive("1"),
                    "weekcount" to JsonPrimitive("18"),
                    "resultsJsonArr" to parse("""[[]]""").let { day ->
                        kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonArray(listOf(deepJson))))
                    },
                ),
            ),
        )
        assertEquals(0, deepCell?.classCount)
    }
}
