package com.japt.pocket.v2.data.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassReminderPlanTest {
    private fun session(
        courseId: Long,
        startMs: Long,
        endMs: Long = startMs + 45 * 60_000L,
        name: String = "课程$courseId",
        section: String = "1-2",
    ) = ClassWidgetSession(
        courseId = courseId,
        courseName = name,
        room = "教学楼 A203",
        startEpochMs = startMs,
        endEpochMs = endMs,
        sectionLabel = section,
    )

    @Test
    fun plan_assignsDistinctRequestCodesWhereOldMinuteCourseFormulaCollided() {
        // 旧公式：开始分钟 * 31 + courseId。下面两条都等于 875。
        val firstStart = 20 * 60_000L
        val secondStart = 25 * 60_000L
        val first = session(courseId = 255, startMs = firstStart)
        val second = session(courseId = 100, startMs = secondStart)
        assertEquals(
            ((firstStart / 60_000L) * 31 + 255),
            ((secondStart / 60_000L) * 31 + 100),
        )

        val planned = ClassReminderPlanner.plan(listOf(second, first), nowMs = 1_000L)

        assertEquals(listOf(firstStart, secondStart), planned.map { it.session.startEpochMs })
        assertEquals(2, planned.map { it.requestCode }.toSet().size)
        assertEquals(firstStart - ClassReminderPlanner.LEAD_TIME_MS, planned.first().triggerAtMs)
        assertEquals(secondStart - ClassReminderPlanner.LEAD_TIME_MS, planned.last().triggerAtMs)
    }

    @Test
    fun plan_excludesPastTriggerExactNowAndInvalidRange_thenSortsByStart() {
        val now = 10_000L
        val lead = 600_000L
        val exactNow = session(courseId = 1, startMs = now + lead)
        val alreadyTriggered = session(courseId = 2, startMs = now + lead - 1)
        val invalidEnd = session(courseId = 3, startMs = now + lead + 50_000L, endMs = now + lead + 40_000L)
        val later = session(courseId = 4, startMs = now + lead + 90_000L)
        val earlier = session(courseId = 5, startMs = now + lead + 1L)

        val planned = ClassReminderPlanner.plan(
            listOf(exactNow, later, invalidEnd, alreadyTriggered, earlier),
            nowMs = now,
            leadTimeMs = lead,
        )

        assertEquals(listOf(5L, 4L), planned.map { it.session.courseId })
        assertTrue(planned.all { it.triggerAtMs > now })
        assertTrue(planned.all { it.session.endEpochMs > it.session.startEpochMs })
        assertEquals(planned.size, planned.map { it.requestCode }.toSet().size)
        assertTrue(planned.zipWithNext().all { (a, b) -> a.triggerAtMs <= b.triggerAtMs })
    }

    @Test
    fun plan_sameSessionsProduceStableOrderingAndEmptyInputIsSafe() {
        val first = session(courseId = 10, startMs = 50 * 60_000L)
        val second = session(courseId = 11, startMs = 50 * 60_000L, name = "另一门课")

        assertEquals(
            ClassReminderPlanner.plan(listOf(first, second), nowMs = 1_000L),
            ClassReminderPlanner.plan(listOf(second, first), nowMs = 1_000L),
        )
        assertTrue(ClassReminderPlanner.plan(emptyList(), nowMs = 1_000L).isEmpty())
    }
}
