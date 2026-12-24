package com.japt.pocket.v2.feature.countdown

import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.countdown.CampusCountdown
import com.japt.pocket.v2.data.countdown.CountdownCategory
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CountdownPartitionTest {

    private val today = LocalDate.of(2026, 12, 23)

    private fun item(
        id: String,
        date: String,
        category: CountdownCategory = CountdownCategory.EXAM,
    ) = CampusCountdown(id = id, title = id, category = category, date = date)

    @Test
    fun `midnight regrouping moves today item into past without waiting for storage change`() {
        val dueToday = item("today", "2026-12-23")
        val dueTomorrow = item("tomorrow", "2026-12-24")

        assertEquals(
            "本周二之前应为进行中/已结束",
            listOf("today", "tomorrow") to emptyList<String>(),
            partitionCountdowns(listOf(dueToday, dueTomorrow), null, today).ids(),
        )
        assertEquals(
            "周三的校园日应把周二项目归入已结束",
            listOf("tomorrow") to listOf("today"),
            partitionCountdowns(listOf(dueToday, dueTomorrow), null, today.plusDays(1)).ids(),
        )
    }

    @Test
    fun `past invalid and filtered entries are classified deterministically`() {
        val valid = item("valid", "2026-12-25")
        val past = item("past", "2026-12-22")
        val invalid = item("bad-date", "not-a-date")
        val otherCategory = item("ddl", "2026-12-24", CountdownCategory.DDL)
        val items = listOf(valid, past, invalid, otherCategory)

        assertEquals(
            "全部类别应保留原始相对顺序并按日期有效性分组",
            listOf("valid", "ddl") to listOf("past", "bad-date"),
            partitionCountdowns(items, null, today).ids(),
        )
        assertEquals(
            "考试筛选应排除 DDL 项",
            listOf("valid") to listOf("past", "bad-date"),
            partitionCountdowns(items, CountdownCategory.EXAM, today).ids(),
        )
        assertTrue(partitionCountdowns(emptyList(), null, today).let { it.first.isEmpty() && it.second.isEmpty() })
    }

    @Test
    fun `campus today is Shanghai date even when device timezone is behind`() {
        val original = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val justAfterCampusMidnight = Instant.parse("2026-09-06T20:00:00Z")
            val clock = Clock.fixed(justAfterCampusMidnight, CampusTime.ZONE)
            assertEquals(LocalDate.of(2026, 9, 7), CampusTime.today(clock))
            assertEquals("Asia/Shanghai", CampusTime.ZONE.id)

            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
            assertEquals(LocalDate.of(2026, 9, 7), CampusTime.today(clock))
        } finally {
            TimeZone.setDefault(original)
        }
    }

    private fun Pair<List<CampusCountdown>, List<CampusCountdown>>.ids() =
        first.map { it.id } to second.map { it.id }
}
