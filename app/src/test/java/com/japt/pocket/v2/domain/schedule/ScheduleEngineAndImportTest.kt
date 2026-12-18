package com.japt.pocket.v2.domain.schedule

import com.japt.pocket.v2.data.zf.ZfScheduleParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class ScheduleEngineAndImportTest {

    @Test
    fun weekCalculatorAndNextCourseResolverWorkTogether() {
        val semester = Semester(id = 1, name = "2026-2027", term = 1, startDate = "2026-09-07", totalWeeks = 18, isActive = true)
        val tt = ScheduleDefaults.defaultTimeTable()
        val c1 = Course(id = 1, name = "高等数学", room = "A101", day = 1, sections = listOf(1, 2), weeks = (1..16).toSet())
        val c2 = Course(id = 2, name = "程序设计", room = "B203", day = 1, sections = listOf(3, 4), weeks = (1..16).toSet())

        val mondayWeek2 = LocalDate.of(2026, 9, 14)
        assertEquals(2, WeekCalculator.weekOf(semester, mondayWeek2))

        val sessions = SessionExpander.sessionsOn(listOf(c1, c2), semester, mondayWeek2, tt)
        assertEquals(2, sessions.size)

        val duringFirst = NextCourseResolver.agendaOfDay(sessions, LocalTime.of(8, 30))
        assertEquals("高等数学", duringFirst.ongoing?.course?.name)
        assertEquals("程序设计", duringFirst.next?.course?.name)

        val afterAll = NextCourseResolver.agendaOfDay(sessions, LocalTime.of(12, 30))
        assertNull(afterAll.ongoing)
        assertNull(afterAll.next)
        assertEquals(2, afterAll.finished.size)
    }

    @Test
    fun gridLayoutSplitsOverlappingCoursesIntoColumns() {
        val monday = LocalDate.of(2026, 9, 14)
        val s1 = CourseSession(Course(id = 1, name = "A", day = 1, sections = listOf(1, 2)), monday, 2, listOf(1, 2))
        val s2 = CourseSession(Course(id = 2, name = "B", day = 1, sections = listOf(2, 3)), monday, 2, listOf(2, 3))
        val blocks = GridLayout.layout(listOf(s1, s2))
        assertEquals(2, blocks.size)
        assertTrue(blocks.all { it.columnCount == 2 })
        assertEquals(setOf(0, 1), blocks.map { it.column }.toSet())
    }

    @Test
    fun scheduleParserHandlesRegularAndPracticeCourses() {
        val raw = """
            {
              "kbList": [
                {"kcmc":"数据结构","xm":"李老师","cdmc":"实训楼301","xqj":"2","jcs":"3-4","zcd":"1-16周(单)"}
              ],
              "sjkList": [
                {"kcmc":"电工基本技能实训","jsxm":"王老师","qsjsz":"第9周","xqmc":"本部校区"}
              ]
            }
        """.trimIndent()
        val parsed = ZfScheduleParser.parse(raw)
        assertEquals(2, parsed.size)
        val regular = parsed.first { it.name == "数据结构" }
        assertEquals(2, regular.day)
        assertEquals(listOf(3, 4), regular.sections)
        assertEquals(setOf(1, 3, 5, 7, 9, 11, 13, 15), regular.weeks)

        val practice = parsed.first { it.name == "电工基本技能实训" }
        assertEquals(0, practice.day)
        assertEquals(setOf(9), practice.weeks)
    }
}
