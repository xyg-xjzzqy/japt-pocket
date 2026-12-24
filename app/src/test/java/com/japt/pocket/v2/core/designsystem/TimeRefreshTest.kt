package com.japt.pocket.v2.core.designsystem

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class TimeRefreshTest {

    @Test
    fun formatAge_keepsThresholdsAndHandlesFutureOrMissingTimestamps() {
        val now = 1_700_000_100_000L

        assertEquals("尚未同步", RelativeTime.formatAge(0L, now))
        assertEquals("尚未同步", RelativeTime.formatAge(-1L, now))
        assertEquals("刚刚更新", RelativeTime.formatAge(now + 5_000L, now))
        assertEquals("刚刚更新", RelativeTime.formatAge(now - 59_999L, now))
        assertEquals("1 分钟前", RelativeTime.formatAge(now - 60_000L, now))
        assertEquals("59 分钟前", RelativeTime.formatAge(now - 59 * 60_000L, now))
        assertEquals("1 小时前", RelativeTime.formatAge(now - 60 * 60_000L, now))
        assertEquals("23 小时前", RelativeTime.formatAge(now - (24 * 60 - 1) * 60_000L, now))
        assertEquals("1 天前", RelativeTime.formatAge(now - 24 * 60 * 60_000L, now))
    }

    @Test
    fun formatFreshness_prefixesAgedValuesButNotJustNowOrMissing() {
        val now = 1_700_000_100_000L

        assertEquals("尚未同步", RelativeTime.formatFreshness(0L, now))
        assertEquals("刚刚更新", RelativeTime.formatFreshness(now - 59_999L, now))
        assertEquals("更新于 1 分钟前", RelativeTime.formatFreshness(now - 60_000L, now))
        assertEquals(
            "最后同步 2 小时前",
            RelativeTime.formatFreshness(now - 2 * 60 * 60_000L, now, prefix = "最后同步 "),
        )
    }

    @Test
    fun millisUntilNextMinute_alignsToWallClockBoundary() {
        val alignedMinute = 1_700_000_040_000L
        assertEquals(0L, alignedMinute % 60_000L)

        // 恰好在边界上仍等待完整一分钟，不能返回 0 导致空转。
        assertEquals(60_000L, RelativeTime.millisUntilNextMinute(alignedMinute))
        assertEquals(59_999L, RelativeTime.millisUntilNextMinute(alignedMinute + 1L))
        assertEquals(1L, RelativeTime.millisUntilNextMinute(alignedMinute + 59_999L))
        assertEquals(60_000L, RelativeTime.millisUntilNextMinute(alignedMinute + 60_000L))
        assertEquals(1L, RelativeTime.millisUntilNextMinute(alignedMinute - 1L))
    }

    @Test
    fun minuteTicker_emitsNowThenEachMinuteBoundary() = runTest {
        val alignedMinute = 1_700_000_040_000L
        val emitted = mutableListOf<Long>()
        val job = launch {
            minuteTickerFlow { alignedMinute + testScheduler.currentTime }
                .take(3)
                .collect { emitted += it }
        }

        runCurrent()
        assertEquals(listOf(alignedMinute), emitted)

        advanceTimeBy(59_999L)
        runCurrent()
        assertEquals("不应在分钟中途重复发射", 1, emitted.size)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf(alignedMinute, alignedMinute + 60_000L), emitted)

        advanceTimeBy(59_999L)
        runCurrent()
        assertEquals(2, emitted.size)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(
            listOf(alignedMinute, alignedMinute + 60_000L, alignedMinute + 120_000L),
            emitted,
        )
        job.join()
    }

    @Test
    fun minuteTicker_firstWaitIsShorterWhenStartingMidMinute() = runTest {
        val alignedMinute = 1_700_000_040_000L
        val startedAt = alignedMinute + 20_001L
        val emitted = mutableListOf<Long>()
        val job = launch {
            minuteTickerFlow { startedAt + testScheduler.currentTime }
                .take(2)
                .collect { emitted += it }
        }

        runCurrent()
        assertEquals(listOf(startedAt), emitted)

        advanceTimeBy(39_998L)
        runCurrent()
        assertEquals("首次等待应对齐下一个边界，而不是固定等 60 秒", 1, emitted.size)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf(startedAt, alignedMinute + 60_000L), emitted)
        assertEquals(0L, emitted.last() % 60_000L)
        job.join()
    }
}
