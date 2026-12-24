package com.japt.pocket.v2.feature.home

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.pow

class HomeTimeThemeTest {

    @Test
    fun onlyCleanDayAndNightThemesRemain() {
        assertEquals(
            "傍晚/晚霞主题应已完全移除，只保留白昼与夜晚",
            listOf(HomeBannerPeriod.DAY, HomeBannerPeriod.NIGHT),
            HomeBannerPeriod.entries,
        )
    }

    @Test
    fun dayAndNightResolveDirectlyWithoutADuskState() {
        val deepNight = HomeTimeTheme.resolve(LocalTime.of(2, 0))
        assertEquals(HomeBannerPeriod.NIGHT, deepNight.period)
        assertTrue(deepNight.nightWeight == 1f && deepNight.dayWeight == 0f)

        val beforeDawn = HomeTimeTheme.resolve(LocalTime.of(4, 40))
        assertTrue(beforeDawn.nightWeight == 1f && beforeDawn.dayWeight == 0f)
        val dawn = HomeTimeTheme.resolve(LocalTime.of(5, 30))
        assertEquals(0.5f, dawn.dayWeight, 0.0001f)
        assertEquals(0.5f, dawn.nightWeight, 0.0001f)

        val noon = HomeTimeTheme.resolve(LocalTime.of(12, 0))
        assertEquals(HomeBannerPeriod.DAY, noon.period)
        assertTrue(noon.dayWeight == 1f && noon.nightWeight == 0f)

        // 原先的黄金时段/晚霞/暮色时段现在都只是白昼，不再出现橙粉过渡画面。
        for (time in listOf(LocalTime.of(16, 20), LocalTime.of(17, 30), LocalTime.of(18, 0), LocalTime.of(18, 20))) {
            val visual = HomeTimeTheme.resolve(time)
            assertEquals("$time 应为白昼", HomeBannerPeriod.DAY, visual.period)
            assertTrue("$time 不应有晚霞权重", visual.dayWeight == 1f && visual.nightWeight == 0f)
        }

        val directNightfall = HomeTimeTheme.resolve(LocalTime.of(18, 45))
        assertEquals(0.5f, directNightfall.dayWeight, 0.0001f)
        assertEquals(0.5f, directNightfall.nightWeight, 0.0001f)
        assertEquals("50/50 过渡仍归入白昼，直到夜晚占优", HomeBannerPeriod.DAY, directNightfall.period)

        for (time in listOf(LocalTime.of(19, 10), LocalTime.of(19, 45), LocalTime.of(23, 30))) {
            val visual = HomeTimeTheme.resolve(time)
            assertEquals(HomeBannerPeriod.NIGHT, visual.period)
            assertTrue(visual.nightWeight == 1f && visual.dayWeight == 0f)
        }
    }

    @Test
    fun weightsStayNormalizedAndBoundaryKeyframesAreContinuous() {
        val probes = listOf(
            LocalTime.of(0, 0),
            LocalTime.of(4, 39, 59), LocalTime.of(4, 40), LocalTime.of(5, 30), LocalTime.of(6, 19, 59), LocalTime.of(6, 20),
            LocalTime.of(12, 0), LocalTime.of(18, 19, 59), LocalTime.of(18, 20), LocalTime.of(18, 45),
            LocalTime.of(19, 9, 59), LocalTime.of(19, 10), LocalTime.of(23, 59, 59),
        )
        for (time in probes) {
            val visual = HomeTimeTheme.resolve(time)
            val sum = visual.dayWeight + visual.nightWeight
            assertEquals("weights should sum to 1 at $time", 1f, sum, 0.0001f)
            assertTrue(visual.dayWeight in 0f..1f)
            assertTrue(visual.nightWeight in 0f..1f)
        }
        val beforeDawn = HomeTimeTheme.resolve(LocalTime.of(4, 39, 59))
        val dawnStart = HomeTimeTheme.resolve(LocalTime.of(4, 40))
        assertTrue(abs(beforeDawn.dayWeight - dawnStart.dayWeight) < 0.001f)
        assertTrue(abs(beforeDawn.nightWeight - dawnStart.nightWeight) < 0.001f)

        val beforeNightfall = HomeTimeTheme.resolve(LocalTime.of(18, 19, 59))
        val nightfallStart = HomeTimeTheme.resolve(LocalTime.of(18, 20))
        assertTrue(abs(beforeNightfall.dayWeight - nightfallStart.dayWeight) < 0.001f)
        assertTrue(abs(beforeNightfall.nightWeight - nightfallStart.nightWeight) < 0.001f)
    }

    @Test
    fun paletteColorsChangeSmoothlyAcrossTheWholeDay() {
        var previous = HomeTimeTheme.resolve(LocalTime.of(0, 0))
        for (minute in 1..1_439) {
            val current = HomeTimeTheme.resolve(LocalTime.of(minute / 60, minute % 60, 11))
            val a = previous.palette
            val b = current.palette
            assertColorNear("skyTop@$minute", a.skyTop, b.skyTop, 0.035f)
            assertColorNear("skyMid@$minute", a.skyMid, b.skyMid, 0.035f)
            assertColorNear("skyBottom@$minute", a.skyBottom, b.skyBottom, 0.035f)
            assertColorNear("cloud@$minute", a.cloud, b.cloud, 0.035f)
            assertColorNear("cloudSecondary@$minute", a.cloudSecondary, b.cloudSecondary, 0.035f)
            previous = current
        }
    }

    @Test
    fun contentAndAccentInkStayReadableThroughoutTheDay() {
        for (minute in 0 until 1_440 step 5) {
            val visual = HomeTimeTheme.resolve(LocalTime.of(minute / 60, minute % 60))
            val p = visual.palette
            // 与主题内部选取前景时使用的混合背景一致。
            val surface = mix(p.skyTop, p.skyMid, p.skyBottom, 0.22f, 0.56f, 0.22f)
            val surfaceContrast = HomeTimeTheme.contrastRatio(p.content, surface)
            assertTrue("content contrast $surfaceContrast too low at minute $minute", surfaceContrast >= 4.5f)
            val accentContrast = HomeTimeTheme.contrastRatio(p.onAccent, p.accent)
            assertTrue("accent ink contrast $accentContrast too low at minute $minute", accentContrast >= 4.0f)
            assertTrue("content must be opaque at minute $minute", p.content.alpha == 1f)
            assertTrue("glass should stay translucent at minute $minute", p.glass.alpha in 0.1f..0.9f)
            assertTrue("strong glass should be more opaque at minute $minute", p.glassStrong.alpha > p.glass.alpha)
        }
    }

    @Test
    fun dayIsFreshBlueAndNightIsDeepBlueWithoutWarmCampusOrbColors() {
        val day = HomeTimeTheme.resolve(LocalTime.of(12, 0)).palette
        assertTrue("daytime sky should be bright", luminance(day.skyBottom) > 0.75f)
        assertTrue("daytime sky should lean fresh blue", day.skyTop.blue > day.skyTop.red)
        assertTrue("daytime ink should be dark on bright sky", luminance(day.content) < 0.08f)
        assertTrue("daytime accent should be cool, not a warm sun yellow", day.accent.blue >= day.accent.red)
        assertTrue("daytime air glow should stay cool instead of orange dusk", day.horizonGlow.blue >= day.horizonGlow.red)

        for (time in listOf(LocalTime.of(17, 30), LocalTime.of(18, 0), LocalTime.of(18, 45))) {
            val mid = HomeTimeTheme.resolve(time).palette
            assertTrue("$time should no longer have pink/orange dusk sky", mid.skyMid.blue >= mid.skyMid.red)
            assertTrue("$time should not have warm peach lower sky", mid.skyBottom.blue >= mid.skyBottom.red)
        }

        val night = HomeTimeTheme.resolve(LocalTime.of(22, 0)).palette
        assertTrue("night sky should be deep navy", luminance(night.skyTop) < 0.02f && night.skyTop.blue > night.skyTop.red)
        assertTrue("stars should be cool white", night.star.blue >= night.star.red && night.star.red > 0.9f)
        assertTrue("nighttime ink should be light", luminance(night.content) > 0.8f)
        assertTrue(
            "night glass should be a translucent deep-blue tint",
            night.glass.blue > night.glass.red && night.glass.alpha in 0.1f..0.3f,
        )
        assertTrue("night strong glass should stay dark enough for white ink", luminance(night.glassStrong) < 0.35f || night.glassStrong.alpha < 0.55f)
    }

    private fun assertColorNear(label: String, a: Color, b: Color, tolerance: Float) {
        assertTrue("$label red changed too abruptly", abs(a.red - b.red) <= tolerance)
        assertTrue("$label green changed too abruptly", abs(a.green - b.green) <= tolerance)
        assertTrue("$label blue changed too abruptly", abs(a.blue - b.blue) <= tolerance)
        assertTrue("$label alpha changed too abruptly", abs(a.alpha - b.alpha) <= tolerance)
    }

    private fun mix(a: Color, b: Color, c: Color, wa: Float, wb: Float, wc: Float): Color = Color(
        red = a.red * wa + b.red * wb + c.red * wc,
        green = a.green * wa + b.green * wb + c.green * wc,
        blue = a.blue * wa + b.blue * wb + c.blue * wc,
        alpha = 1f,
    )

    private fun luminance(color: Color): Float {
        fun channel(value: Float): Float =
            if (value <= 0.04045f) value / 12.92f else ((value + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
        return 0.2126f * channel(color.red) + 0.7152f * channel(color.green) + 0.0722f * channel(color.blue)
    }
}
