package com.japt.pocket.v2.data.zf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 收尾审计补测：教室状态否定词、学期代码/名称统一、考试性质可读文案优先。 */
class ZfAuditAddendumTest {

    @Test
    fun roomFreeStateDoesNotTreatUnavailableOrUnknownAsFree() {
        assertTrue(ZfRoomParser.isFree("空闲") == true)
        assertTrue(ZfRoomParser.isFree("可用") == true)
        assertTrue(ZfRoomParser.isFree("未占用") == true)
        assertTrue(ZfRoomParser.isFree("空闲（可用）") == true)
        assertFalse(ZfRoomParser.isFree("不可用") == true)
        assertFalse(ZfRoomParser.isFree("已占用") == true)
        assertFalse(ZfRoomParser.isFree("维修中") == true)
        assertNull(ZfRoomParser.isFree("状态未知"))
        assertNull(ZfRoomParser.isFree("  "))
    }

    @Test
    fun semesterOptionsNormalizeLegacyCodesAndNames() {
        val html = """
            <select id="xnm">
              <option value="2025-2026">2025-2026学年</option>
              <option value="2024">2024-2025学年</option>
            </select>
            <select id="xqm">
              <option value="第一学期">第一学期</option>
              <option value="2">第二学期</option>
              <option value="3学期">第三学期</option>
            </select>
        """.trimIndent()
        val options = ZfGradeParser.parseSemesters(html)
        assertEquals(ZfSemesterOption.ALL, options.first())
        assertEquals(
            listOf("2025/16", "2025/12", "2025/3", "2024/16", "2024/12", "2024/3"),
            options.drop(1).map { it.key },
        )
        assertEquals("2025-2026 第1学期", ZfSemesterOption("2025", "1").label)
        assertEquals("25-26 上", ZfSemesterOption("2025", "第一学期").shortLabel)
        assertEquals("第2学期", ZfSemesterOption.termName("2"))
    }

    @Test
    fun selectedTermAndCalendarLabelUseSameNormalization() {
        val selected = """
            <select id="xnm"><option value="2025-2026" selected>2025-2026</option></select>
            <select id="xqm"><option value="第一学期" selected>第一学期</option></select>
        """.trimIndent()
        assertEquals("2025" to "3", ZfAcademicParser.parseSelectedTermFromHtml(selected))
        val html = """
            <input id="ksrq" value="2025-09-01">
            <input id="jsrq" value="2026-01-11">
        """.trimIndent()
        val calendar = ZfAcademicParser.parseCalendarHtml(html, "2025", "第一学期")!!
        assertEquals("3", calendar.xqm)
        assertEquals("2025-2026 第1学期", calendar.termLabel)
    }

    @Test
    fun retakeLabelWinsOverNumericExamCode() {
        val raw = """{"rows":[{"kcmc":"高等数学","kch":"C001","ksxz":"2","ksxzmc":"重修","bfzcj":"78","xf":"3","jd":"2.8","xnm":"2025","xqm":"3"}]}"""
        val grades = when (val result = ZfGradeParser.parseChecked(raw)) {
            is ZfRowsResult.Data -> result.value
            is ZfRowsResult.Failure -> throw AssertionError(result.message)
        }
        val grade = grades.single()
        assertEquals("重修", grade.examType)
        assertTrue(grade.isRetakeCourse)
        val stats = ZfGradeParser.stats(grades)
        assertEquals(1, stats.count)
        assertEquals(3.0, stats.creditEarned, 0.0001)
    }
}
