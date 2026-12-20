package com.japt.pocket.v2.feature.academic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AcademicScheduleTextTest {
    private val wj = '\u2060'

    @Test
    fun weekdayNeverBreaksBetweenXingAndQiOrBeforeDayCharacter() {
        val raw = "星期五第5-6节（第1-16周）"
        val formatted = formatCourseScheduleText(raw)

        assertEquals("星${wj}期${wj}五第5-6节（第1-16周）", formatted)
        assertFalse(formatted.contains("星期"))
        assertFalse(formatted.contains("期五"))
        // 仅增加不可见连接符；节次、周次、括号、标点全部原样保留。
        assertEquals(raw, formatted.replace(wj.toString(), ""))
    }

    @Test
    fun everyWeekdayAndMultipleTimeBlocksAreProtected() {
        val raw = "星期一第1-2节；星期三第3-4节；星期六第5节\n星期日第6-7节，星期天第8节"
        val formatted = formatCourseScheduleText(raw)

        for (day in listOf("一", "三", "六", "日", "天")) {
            assertTrue(formatted.contains("星${wj}期${wj}$day"))
        }
        assertFalse(formatted.contains("星期"))
        assertEquals(raw, formatted.replace(wj.toString(), ""))
    }

    @Test
    fun textWithoutWeekdayIsUnchangedIncludingEmptyAndWhitespace() {
        for (raw in listOf("", "  ", "第5-6节 · 实验楼A101", "星期", "期五")) {
            assertEquals(raw, formatCourseScheduleText(raw))
        }
    }
}
