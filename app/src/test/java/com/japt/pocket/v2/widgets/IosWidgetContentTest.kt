package com.japt.pocket.v2.widgets

import com.japt.pocket.v2.data.widget.CampusOverviewWidgetSnapshot
import com.japt.pocket.v2.data.widget.ClassReminderPlanner
import com.japt.pocket.v2.data.widget.ClassWidgetSession
import com.japt.pocket.v2.data.widget.CountdownWidgetItem
import com.japt.pocket.v2.data.widget.CountdownWidgetSnapshot
import com.japt.pocket.v2.data.widget.ParcelWidgetItem
import com.japt.pocket.v2.data.widget.ParcelWidgetSnapshot
import com.japt.pocket.v2.data.widget.ScheduleWidgetSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class IosWidgetContentTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    @Test
    fun scheduleRichFormatsSmallMediumAndLargeAgenda() {
        val baseDay = ZonedDateTime.of(2026, 9, 7, 7, 30, 0, 0, zone)
        fun sess(id: Long, name: String, sh: Int, sm: Int, eh: Int, em: Int, room: String, sec: String) =
            ClassWidgetSession(
                courseId = id,
                courseName = name,
                room = room,
                startEpochMs = ZonedDateTime.of(2026, 9, 7, sh, sm, 0, 0, zone).toInstant().toEpochMilli(),
                endEpochMs = ZonedDateTime.of(2026, 9, 7, eh, em, 0, 0, zone).toInstant().toEpochMilli(),
                sectionLabel = sec,
            )

        val snapshot = ScheduleWidgetSnapshot(
            updatedAtMs = baseDay.toInstant().toEpochMilli(),
            semesterName = "2026-2027 第1学期",
            sessions = listOf(
                sess(1, "高等数学", 8, 15, 9, 55, "A203", "1-2"),
                sess(2, "大学英语", 10, 15, 11, 55, "B102", "3-4"),
                sess(3, "数据结构", 14, 0, 15, 40, "C305", "5-6"),
            ),
        )
        val rich = WidgetContentFactory.scheduleRich(snapshot, baseDay.toInstant().toEpochMilli(), zone)

        assertEquals("08:15–09:55", rich.shortTime)
        assertEquals("A203", rich.shortRoom)
        assertEquals(listOf("10:15 大学英语", "14:00 数据结构"), rich.followingLines)
        assertEquals("今天还有 3 节课", rich.agendaHeading)
        assertEquals(3, rich.agendaEntries.size)
        assertEquals("高等数学", rich.agendaEntries.first().title)
    }

    @Test
    fun parcelRichListsTwoFreshItemsAndHidesExpiredOnes() {
        val nowMs = 1_000_000_000L
        val snapshot = ParcelWidgetSnapshot(
            updatedAtMs = nowMs,
            waitingCount = 2,
            items = listOf(
                ParcelWidgetItem("顺丰", "菜鸟驿站", "A-12", inTransit = false, updatedAtMs = nowMs),
                ParcelWidgetItem("淘宝", "兔喜驿站", "3-2-108", inTransit = false, updatedAtMs = nowMs),
            ),
        )
        val rich = WidgetContentFactory.parcelRich(snapshot, nowMs, zone)
        assertEquals("A-12", rich.primaryCode)
        assertEquals(2, rich.rows.size)
        assertEquals("3-2-108", rich.rows[1].badge)
    }

    @Test
    fun campusOverviewMarksLowElectricityAndCombinesMetrics() {
        val nowMs = ZonedDateTime.of(2026, 9, 7, 8, 0, 0, 0, zone).toInstant().toEpochMilli()
        val overview = CampusOverviewWidgetSnapshot(
            updatedAtMs = nowMs,
            cardBalanceYuan = 86.5,
            electricityKwh = 12.4,
            electricityRoom = "3栋405",
        )
        val countdowns = CountdownWidgetSnapshot(
            updatedAtMs = nowMs,
            items = listOf(
                CountdownWidgetItem("e1", "高等数学期末", "考试", "2026-09-10", "09:00", "B301"),
            ),
        )
        val content = WidgetContentFactory.campusOverview(overview, ScheduleWidgetSnapshot(), countdowns, nowMs, zone)

        assertEquals("¥86.50", content.balanceText)
        assertEquals("12.4 度", content.electricityText)
        assertTrue(content.electricityLow)
        assertEquals("3栋405", content.roomText)
        assertEquals("高等数学期末", content.examTitle)
        assertEquals("3 天", content.examBadge)
    }

    @Test
    fun countdownPrioritizesPinnedDropsPastAndMarksUrgent() {
        val nowMs = ZonedDateTime.of(2026, 9, 7, 9, 0, 0, 0, zone).toInstant().toEpochMilli()
        val snapshot = CountdownWidgetSnapshot(
            updatedAtMs = nowMs,
            items = listOf(
                CountdownWidgetItem("past", "已结束考试", "考试", "2026-09-01"),
                CountdownWidgetItem("soon", "英语四级", "考证", "2026-09-09", "09:00", "A101"),
                CountdownWidgetItem("pin", "重要答辩", "DDL", "2026-09-15", pinned = true),
            ),
        )
        val content = WidgetContentFactory.countdown(snapshot, nowMs, zone)
        assertEquals("重要答辩", content.primaryTitle)
        assertEquals("8 天", content.primaryDays)
        assertFalse(content.urgent)
        assertEquals("共 2 项", content.totalBadge)
        assertEquals(1, content.upcomingRows.size)
        assertEquals("英语四级", content.upcomingRows.first().title)
    }

    @Test
    fun classReminderPlannerCapsConcurrentAlarmsBelowAndroidLimit() {
        val nowMs = 1_000_000_000L
        val sessions = (1..250).map { i ->
            ClassWidgetSession(
                courseId = i.toLong(),
                courseName = "课程 $i",
                room = "R$i",
                startEpochMs = nowMs + i * 3_600_000L,
                endEpochMs = nowMs + i * 3_600_000L + 2_700_000L,
                sectionLabel = "1-2",
            )
        }
        val planned = ClassReminderPlanner.plan(sessions, nowMs)
        assertEquals(ClassReminderPlanner.MAX_CONCURRENT_ALARMS, planned.size)
        assertTrue(planned.size <= 120)
        assertEquals(planned.size, planned.map { it.requestCode }.distinct().size)
    }
}
