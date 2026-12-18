package com.japt.pocket.v2.data.zf

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZfGradeAndRoomParserTest {

    @Test
    fun parsesGradesAndComputesStatsAccurately() {
        val raw = """
            {
              "totalResult": 3,
              "items": [
                {"kcmc":"高等数学","bfzcj":"90","jd":"4.0","xf":"4.0","ksxzmc":"正常考试"},
                {"kcmc":"体育","cjmc":"优秀","jd":"4.5","xf":"2.0"},
                {"kcmc":"大学英语","bfzcj":"52","jd":"0.0","xf":"2.0","ksxzmc":"补考"}
              ]
            }
        """.trimIndent()
        val grades = ZfGradeParser.parse(raw)
        assertEquals(3, grades.size)
        assertTrue(grades[0].passed == true)
        assertTrue(grades[1].passed == true)
        assertTrue(grades[2].passed == false)
        assertTrue(grades[2].isRetake)

        val stats = ZfGradeParser.stats(grades)
        assertEquals(8.0, stats.creditTotal, 0.01)
        assertEquals(6.0, stats.creditEarned, 0.01)
        assertEquals(1, stats.failedCount)
        assertEquals(81.75, stats.weightedAvg ?: 0.0, 0.01)
    }

    @Test
    fun gradeScaleChecksNegativeBeforePositive() {
        assertEquals(false, GradeScale.passed(null, "不及格"))
        assertEquals(false, GradeScale.passed(null, "不合格"))
        assertNull(GradeScale.passed(null, "缺考"))
        assertNull(GradeScale.estimatedScore("不合格"))
        assertEquals(95.0, GradeScale.estimatedScore("优秀") ?: 0.0, 0.01)
    }

    @Test
    fun parsesFreeRoomsAndNormalizesStatus() {
        val raw = """{"items":[{"jasmc":"实训楼201","jxlmc":"实训楼","syzt":"空闲"},{"jasmc":"实训楼202","jxlmc":"实训楼","syzt":"上课"}]}"""
        val rooms = ZfRoomParser.parse(raw)
        assertEquals(2, rooms.size)
        assertEquals(true, ZfRoomParser.isFree(rooms[0].statusText))
        assertEquals(false, ZfRoomParser.isFree(rooms[1].statusText))
        assertFalse(rooms.isEmpty())

        // 新版正方空闲教室（cdjy_cxKxcdlb.html）返回 cdmc/lh/zws/cdlbmc 且默认每行均为空闲
        val modernRaw = """{"items":[{"cdmc":"实训楼A302","lh":"实训楼A","xqmc":"主校区","zws":"60","cdlbmc":"多媒体教室"}]}"""
        val modernRooms = ZfRoomParser.parse(modernRaw)
        assertEquals(1, modernRooms.size)
        assertEquals("实训楼A302", modernRooms[0].name)
        assertEquals("主校区 · 实训楼A", modernRooms[0].building)
        assertEquals(true, ZfRoomParser.isFree(modernRooms[0].statusText))
        assertTrue(modernRooms[0].statusText.contains("60座"))
    }

    @Test
    fun fallbackSemestersIncludesAllAndNeverStartsWithFutureTerm() {
        // 12月处于秋季学期（xqm=3），不能把未开始的次年春季学期（xqm=12）排在首位
        val dec = ZfGradeParser.fallbackSemesters(LocalDate.of(2026, 12, 17), years = 2)
        assertTrue(dec.first().isAll)
        assertEquals("全部学期", dec.first().label)
        assertEquals("全部", dec.first().shortLabel)
        assertEquals("2026/3", dec[1].key)
        assertEquals("2025/12", dec[2].key)
        assertEquals("2025/3", dec[3].key)

        // 4月处于春季学期（xqm=12），当前学期应为 2025/12
        val apr = ZfGradeParser.fallbackSemesters(LocalDate.of(2026, 4, 10), years = 2)
        assertTrue(apr.first().isAll)
        assertEquals("2025/12", apr[1].key)
        assertEquals("2025/3", apr[2].key)
    }

    @Test
    fun extractsSemestersFromAllGradesResponse() {
        val grades = listOf(
            ZfGrade(name = "高数", xnm = "2025", xqm = "12"),
            ZfGrade(name = "英语", xnm = "2026", xqm = "3"),
            ZfGrade(name = "思政", xnm = "2025", xqm = "1"),
        )
        val extracted = ZfGradeParser.extractSemestersFromGrades(grades)
        assertEquals(listOf("2026/3", "2025/12", "2025/3"), extracted.map { it.key })
    }
}
