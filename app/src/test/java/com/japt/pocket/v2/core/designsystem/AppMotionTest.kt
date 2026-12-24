package com.japt.pocket.v2.core.designsystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 六条生物运动准则的 JVM 合约：节奏、轻重、错峰、跟随、即时、单峰克制。 */
class AppMotionTest {
    @Test
    fun weightTiersUseShortFeedbackLightHintsAndLongLargePanels() {
        assertEquals(90, AppMotion.FEEDBACK_MS)
        assertEquals(300, AppMotion.LIGHT_MS)
        assertEquals(750, AppMotion.LARGE_PANEL_MS)
        assertTrue(AppMotion.FEEDBACK_MS < 100)
        assertEquals(AppMotion.LIGHT_MS, AppMotion.enterSpec<Float>().durationMillis)
        assertEquals(AppMotion.LIGHT_MS, AppMotion.exitSpec<Float>().durationMillis)
        assertEquals(AppMotion.LARGE_PANEL_MS, AppMotion.largePanelEnter<Float>().durationMillis)
        assertEquals(AppMotion.FEEDBACK_MS, AppMotion.feedbackSpec<Float>().durationMillis)
        assertEquals(AppMotion.LIGHT_MS, AppMotion.settleSpec<Float>().durationMillis)
    }

    @Test
    fun organicCurveHasAnticipationThenFastMoveAndSlowSettle() {
        assertEquals(0f, AppMotion.OrganicEase.transform(0f), 0f)
        assertTrue("开始应先出现反向蓄力", AppMotion.OrganicEase.transform(0.05f) < 0f)
        assertEquals(1f, AppMotion.OrganicEase.transform(1f), 0f)
        assertTrue(AppMotion.OrganicEase.transform(0.35f) > 0.35f)
        assertTrue(AppMotion.OrganicEase.transform(0.60f) > 0.60f)

        val midStroke = AppMotion.OrganicEase.transform(0.4f) - AppMotion.OrganicEase.transform(0.3f)
        val finalStroke = AppMotion.OrganicEase.transform(0.9f) - AppMotion.OrganicEase.transform(0.8f)
        assertTrue("中段应比收势段快得多", midStroke > finalStroke * 4f)
    }

    @Test
    fun immediateFeedbackHasNoAnticipationAndFinishesWithinAHundredMilliseconds() {
        assertEquals(0f, AppMotion.ResponsiveEase.transform(0f), 0f)
        assertTrue(AppMotion.ResponsiveEase.transform(0.05f) > 0f)
        assertTrue(AppMotion.feedbackSpec<Float>().durationMillis <= 100)
        // 90ms 是完整时长；归一化前 10% 已明显离开起点，中点已走过大半。
        assertTrue(AppMotion.ResponsiveEase.transform(0.1f) > 0.2f)
        assertTrue(AppMotion.ResponsiveEase.transform(0.5f) > 0.8f)
    }

    @Test
    fun staggerUsesThirtyToSixtyMillisecondBeatsAndCapsLongLists() {
        assertTrue(AppMotion.STAGGER_STEP_MS in 30..60)
        assertEquals(0, AppMotion.staggerDelayMs(-3))
        assertEquals(0, AppMotion.staggerDelayMs(0))
        assertEquals(45, AppMotion.staggerDelayMs(1))
        assertEquals(135, AppMotion.staggerDelayMs(3))
        for (index in 1..AppMotion.MAX_STAGGER_STEPS) {
            val step = AppMotion.staggerDelayMs(index) - AppMotion.staggerDelayMs(index - 1)
            assertTrue(step in 30..60)
        }
        val cap = AppMotion.staggerDelayMs(AppMotion.MAX_STAGGER_STEPS)
        assertEquals(cap, AppMotion.staggerDelayMs(AppMotion.MAX_STAGGER_STEPS + 20))
    }

    @Test
    fun staggerRejectsOutOfRangeStepsAndNegativeCap() {
        var rejected = false
        runCatching { AppMotion.staggerDelayMs(1, stepMs = 20) }.onFailure { rejected = true }
        assertTrue(rejected)
        rejected = false
        runCatching { AppMotion.staggerDelayMs(1, stepMs = 80) }.onFailure { rejected = true }
        assertTrue(rejected)
        rejected = false
        runCatching { AppMotion.staggerDelayMs(1, maxSteps = -1) }.onFailure { rejected = true }
        assertTrue(rejected)
    }

    @Test
    fun followersArriveHalfABeatAfterTheirLead() {
        assertEquals(150, AppMotion.followDelayMs())
        assertEquals(150, AppMotion.followDelayMs(AppMotion.LIGHT_MS))
        assertEquals(375, AppMotion.followDelayMs(AppMotion.LARGE_PANEL_MS))
        assertEquals(0, AppMotion.followDelayMs(1))
        val follow = AppMotion.followSpec<Float>()
        assertEquals(150, follow.delay)
        assertEquals(AppMotion.LIGHT_MS, follow.durationMillis)
    }

    @Test
    fun reboundOvershootsOnceWithinFiveToTenPercentThenRestsExactlyAtTarget() {
        var peak = 0f
        var peakIndex = -1
        var crossingsAfterPeak = 0
        val samples = 2000
        for (i in 0..samples) {
            val value = AppMotion.restrainedRebound(i / samples.toFloat())
            assertTrue(value.isFinite())
            assertTrue(value >= 0f)
            if (value > peak) {
                peak = value
                peakIndex = i
            }
        }
        val overshoot = peak - 1f
        assertTrue("过冲应至少 5%，实际 $overshoot", overshoot >= 0.05f)
        assertTrue("过冲不应超过 10%，实际 $overshoot", overshoot <= 0.10f)

        // 峰值之后只允许单调向 1 回落，不允许第二次越过目标再颤动。
        for (i in peakIndex + 1..samples) {
            val value = AppMotion.restrainedRebound(i / samples.toFloat())
            assertTrue(value <= 1f + overshoot + 0.0001f)
            if (value > 1f + 0.0005f) crossingsAfterPeak++
        }
        assertTrue(crossingsAfterPeak > 0)
        assertEquals(1f, AppMotion.restrainedRebound(1f), 0f)
        assertEquals(0f, AppMotion.restrainedRebound(0f), 0f)
        assertEquals(1f, AppMotion.restrainedRebound(1.5f), 0f)
        assertEquals(0f, AppMotion.restrainedRebound(-1f), 0f)
    }

    @Test
    fun reboundHasNoSecondaryDipBelowRestAndItsPeakIsNearSevenPercent() {
        val peak = (0..1000).maxOf { AppMotion.restrainedRebound(it / 1000f) }
        assertEquals(1.069f, peak, 0.002f)
        assertTrue((0..1000).all { AppMotion.restrainedRebound(it / 1000f) >= 0f })
        assertFalse(AppMotion.restrainedRebound(0.5f).isNaN())
        assertEquals(1f, AppMotion.restrainedRebound(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, AppMotion.restrainedRebound(Float.NaN), 0f)
    }
}
