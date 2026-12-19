package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.domain.schedule.Semester
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ZfSyncPolicyTest {

    private val oldActive = Semester(
        id = 1L, name = "2025-2026", term = 2,
        startDate = "2026-03-02", totalWeeks = 18, isActive = true,
    )

    @Test
    fun liveTermIsRecognizedOnlyWhenBothYearAndTermAreKnown() {
        assertTrue(ZfSyncPolicy.isRecognizableLiveTerm("2026-2027" to "3"))
        assertTrue(ZfSyncPolicy.isRecognizableLiveTerm("2026" to "16"))
        assertTrue(ZfSyncPolicy.isRecognizableLiveTerm("2026-2027" to "第一学期"))
        assertFalse(ZfSyncPolicy.isRecognizableLiveTerm(null))
        assertFalse(ZfSyncPolicy.isRecognizableLiveTerm("" to "3"))
        assertFalse(ZfSyncPolicy.isRecognizableLiveTerm("abcd" to "3"))
        assertFalse(ZfSyncPolicy.isRecognizableLiveTerm("2026" to "9"))
        assertFalse(ZfSyncPolicy.isRecognizableLiveTerm("2026" to "abc"))
    }

    @Test
    fun resolveTargetUsesLiveTermInsteadOfLocalActiveSemester() {
        val target = ZfSyncPolicy.resolveTarget("2026-2027" to "3", oldActive, 2026)
        assertEquals("2026", target.xnm)
        assertEquals("3", target.xqm)
        assertEquals("2026-2027", target.name)
        assertEquals(1, target.term)
        // old active remains what it was; resolving a target never mutates or renames it.
        assertEquals("2025-2026", oldActive.name)
        assertEquals(2, oldActive.term)

        val second = ZfSyncPolicy.resolveTarget("2026" to "第二学期", oldActive, 2026)
        assertEquals("12", second.xqm)
        assertEquals(2, second.term)

        val fallback = ZfSyncPolicy.resolveTarget(null, oldActive, 2026)
        assertEquals("2025-2026", fallback.name)
        assertEquals("12", fallback.xqm)
        assertEquals(2, fallback.term)
    }

    @Test
    fun newSemesterSyncNeverOverwritesOrActivatesOldActiveSemester() {
        val existing = listOf(oldActive)
        val target = ZfSyncPolicy.resolveTarget("2026-2027" to "3", oldActive, 2026)
        val calendar = ZfCalendarInfo(
            xnm = "2026", xqm = "3",
            startDate = "2026-09-07", endDate = "2027-01-10", totalWeeks = 19,
        )
        val plan = ZfSyncPolicy.reconcile(existing, oldActive, target, calendar, LocalDate.of(2026, 8, 20))

        assertTrue(plan.isNew)
        assertTrue(plan.changed)
        assertEquals(0L, plan.semester.id)
        assertEquals("2026-2027", plan.semester.name)
        assertEquals(1, plan.semester.term)
        assertEquals("2026-09-07", plan.semester.startDate)
        assertEquals(19, plan.semester.totalWeeks)
        assertFalse("新学期同步不得自动切走旧 active", plan.semester.isActive)
        // 入参旧学期保持原样（仓储只会插入/更新目标学期）。
        assertEquals(oldActive, existing.single())
        assertEquals("2025-2026", existing.single().name)
        assertEquals(2, existing.single().term)
        assertTrue(existing.single().isActive)
    }

    @Test
    fun existingInactiveTargetStaysInactiveWhileOldActiveKeepsFlag() {
        val targetSemester = Semester(
            id = 2L, name = "2026-2027", term = 1,
            startDate = "2026-09-01", totalWeeks = 18, isActive = false,
        )
        val target = ZfSyncPolicy.resolveTarget("2026-2027" to "3", oldActive, 2026)
        val calendar = ZfCalendarInfo("2026", "3", "2026-09-07", "2027-01-10", 20)
        val plan = ZfSyncPolicy.reconcile(listOf(oldActive, targetSemester), oldActive, target, calendar)

        assertFalse(plan.isNew)
        assertTrue(plan.changed)
        assertEquals(2L, plan.semester.id)
        assertEquals("2026-09-07", plan.semester.startDate)
        assertEquals(20, plan.semester.totalWeeks)
        assertFalse(plan.semester.isActive)
    }

    @Test
    fun existingActiveTargetCanBeCalibratedAndStaysActive() {
        val targetActive = Semester(
            id = 2L, name = "2026-2027", term = 1,
            startDate = "2026-09-01", totalWeeks = 18, isActive = true,
        )
        val existingOld = oldActive.copy(isActive = false)
        val target = ZfSyncPolicy.resolveTarget("2026-2027" to "3", targetActive, 2026)
        val calendar = ZfCalendarInfo("2026", "3", "2026-09-07", "2027-01-10", 19)
        val plan = ZfSyncPolicy.reconcile(listOf(existingOld, targetActive), targetActive, target, calendar)

        assertFalse(plan.isNew)
        assertTrue(plan.changed)
        assertEquals(2L, plan.semester.id)
        assertEquals(19, plan.semester.totalWeeks)
        assertTrue(plan.semester.isActive)
    }

    @Test
    fun calendarFromAnotherTermIsNeverUsedToCalibrateTarget() {
        val target = ZfSyncPolicy.resolveTarget("2026-2027" to "3", oldActive, 2026)
        val oldCalendar = ZfCalendarInfo("2025", "12", "2026-03-02", "2026-07-05", 18)
        val unknownCalendar = ZfCalendarInfo("", "", "2020-01-01", "2020-06-01", 10)
        assertFalse(ZfSyncPolicy.calendarMatchesTarget(oldCalendar, target))
        assertFalse("学年/学期都缺失的校历归属不明，不能套到目标学期", ZfSyncPolicy.calendarMatchesTarget(unknownCalendar, target))
        assertFalse(ZfSyncPolicy.calendarMatchesTarget(null, target))

        val blankCalendar = ZfCalendarInfo(
            xnm = "2026", xqm = "第一学期",
            startDate = "2026-09-07", endDate = "2027-01-10", totalWeeks = 20,
        )
        assertTrue(ZfSyncPolicy.calendarMatchesTarget(blankCalendar, target))
        val plan = ZfSyncPolicy.reconcile(listOf(oldActive), oldActive, target, oldCalendar)
        assertEquals("2026-09-01", plan.semester.startDate)
        assertEquals(18, plan.semester.totalWeeks)
    }

    @Test
    fun invalidCalendarDatesAreIgnored() {
        val target = ZfSyncPolicy.resolveTarget("2026-2027" to "3", oldActive, 2026)
        val badCalendar = ZfCalendarInfo("2026", "3", "not-a-date", "", totalWeeks = 99)
        val plan = ZfSyncPolicy.reconcile(emptyList(), oldActive, target, badCalendar)
        assertEquals("2026-09-01", plan.semester.startDate)
        assertEquals(18, plan.semester.totalWeeks)
    }
}
