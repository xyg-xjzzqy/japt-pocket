package com.japt.pocket.v2.feature.home

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime
import kotlin.math.abs

class HomeTimeThemeTest {

    @Test
    fun periodFollowsLocalClockAcrossDayDuskAndNight() {
        assertEquals(HomeBannerPeriod.DAY, HomeTimeTheme.resolve(LocalTime.of(7, 0)).period)
        assertEquals(HomeBannerPeriod.DAY, HomeTimeTheme.resolve(LocalTime.of(12, 30)).period)
        assertEquals(HomeBannerPeriod.DAY, HomeTimeTheme.resolve(LocalTime.of(16, 0)).period)
        assertEquals(HomeBannerPeriod.DUSK, HomeTimeTheme.resolve(LocalTime.of(17, 30)).period)
        assertEquals(HomeBannerPeriod.DUSK, HomeTimeTheme.resolve(LocalTime.of(18, 0)).period)
        assertEquals(HomeBannerPeriod.NIGHT, HomeTimeTheme.resolve(LocalTime.of(19, 45)).period)
        assertEquals(HomeBannerPeriod.NIGHT, HomeTimeTheme.resolve(LocalTime.of(23, 30)).period)
        assertEquals(HomeBannerPeriod.NIGHT, HomeTimeTheme.resolve(LocalTime.of(2, 0)).period)
    }

    @Test
    fun purePeriodsKeepExpectedWeights() {
        val deepNight = HomeTimeTheme.resolve(LocalTime.of(3, 0))
        assertTrue(deepNight.nightWeight == 1f && deepNight.dayWeight == 0f && deepNight.duskWeight == 0f)

        val noon = HomeTimeTheme.resolve(LocalTime.of(12, 0))
        assertTrue(noon.dayWeight == 1f && noon.duskWeight == 0f && noon.nightWeight == 0f)

        val sunset = HomeTimeTheme.resolve(LocalTime.of(17, 30))
        assertTrue(sunset.duskWeight == 1f && sunset.dayWeight == 0f && sunset.nightWeight == 0f)

        val lateNight = HomeTimeTheme.resolve(LocalTime.of(22, 30))
        assertTrue(lateNight.nightWeight == 1f && lateNight.dayWeight == 0f && lateNight.duskWeight == 0f)
    }

    @Test
    fun transitionMidpointsBlendBothSidesInsteadOfHardSwitching() {
        val dawn = HomeTimeTheme.resolve(LocalTime.of(5, 30))
        assertEquals(0.5f, dawn.dayWeight, 0.0001f)
        assertEquals(0.5f, dawn.nightWeight, 0.0001f)
        assertEquals(0f, dawn.duskWeight, 0.0001f)

        val golden = HomeTimeTheme.resolve(LocalTime.of(16, 45))
        assertEquals(0.5f, golden.dayWeight, 0.0001f)
        assertEquals(0.5f, golden.duskWeight, 0.0001f)
        assertEquals(0f, golden.nightWeight, 0.0001f)

        val twilight = HomeTimeTheme.resolve(LocalTime.of(18, 55))
        assertEquals(0f, twilight.dayWeight, 0.0001f)
        assertEquals(0.5f, twilight.duskWeight, 0.0001f)
        assertEquals(0.5f, twilight.nightWeight, 0.0001f)
    }

    @Test
    fun daylightAndDuskDrawNoOrbAndMoonWaitsForNight() {
        val noon = HomeTimeTheme.resolve(LocalTime.of(12, 0))
        assertNull("白昼不显示月亮", noon.moonPlacement())
        assertNull("黄金时段不显示月亮", HomeTimeTheme.resolve(LocalTime.of(16, 45)).moonPlacement())
        assertNull("纯黄昏只保留晚霞与云层", HomeTimeTheme.resolve(LocalTime.of(17, 30)).moonPlacement())

        // 没有太阳后，月亮可以随夜晚权重直接柔和淡入，不必等待额外交接点。
        val twilight = HomeTimeTheme.resolve(LocalTime.of(18, 55))
        val risingMoon = requireNotNull(twilight.moonPlacement())
        assertEquals(0.5f, twilight.nightWeight, 0.0001f)
        assertEquals(twilight.nightWeight, risingMoon.alpha, 0.0001f)
        assertEquals(0.845f, risingMoon.xFraction, 0.0001f)
        assertEquals(0.275f, risingMoon.yFraction, 0.0001f)

        val night = HomeTimeTheme.resolve(LocalTime.of(22, 0))
        assertEquals(1f, requireNotNull(night.moonPlacement()).alpha, 0.0001f)
    }

    @Test
    fun moonFadesSmoothlyWithNightWeightAndNeverAppearsInFullDay() {
        var previous = HomeTimeTheme.resolve(LocalTime.of(0, 0)).moonPlacement()
        assertEquals("midnight moon should be fully visible", 1f, requireNotNull(previous).alpha, 0.0001f)
        for (minute in 1..1_439) {
            val visual = HomeTimeTheme.resolve(LocalTime.of(minute / 60, minute % 60, 17))
            val moon = visual.moonPlacement()
            if (visual.nightWeight <= 0.002f) {
                assertNull("minute $minute is not night and should show no moon", moon)
            } else {
                val placement = requireNotNull(moon)
                assertEquals("moon visibility must equal night weight at minute $minute", visual.nightWeight, placement.alpha, 0.0001f)
                assertEquals(0.845f, placement.xFraction, 0.0001f)
                assertEquals(0.275f, placement.yFraction, 0.0001f)
                if (previous != null) {
                    assertTrue("moon alpha jumped at minute $minute", abs(placement.alpha - previous.alpha) < 0.035f)
                }
            }
            previous = moon
        }
        // 正午前后是纯天空、暖色空气与云层，没有月亮；整段白昼与黄金时段都不应出现夜间月亮。
        for (minute in 6 * 60 + 20..18 * 60 + 20) {
            assertNull("daylight minute $minute should not show a moon", HomeTimeTheme.resolve(LocalTime.of(minute / 60, minute % 60)).moonPlacement())
        }
    }

    @Test
    fun weightsAreNormalizedAndChangeInSmallStepsEveryMinute() {
        var previous = HomeTimeTheme.resolve(LocalTime.of(0, 0))
        assertWeightSum(previous)
        for (minute in 1..1_439) {
            val current = HomeTimeTheme.resolve(LocalTime.of(minute / 60, minute % 60, 17))
            assertWeightSum(current)
            assertTrue(
                "day jumped at minute $minute",
                abs(current.dayWeight - previous.dayWeight) < 0.035f,
            )
            assertTrue(
                "dusk jumped at minute $minute",
                abs(current.duskWeight - previous.duskWeight) < 0.035f,
            )
            assertTrue(
                "night jumped at minute $minute",
                abs(current.nightWeight - previous.nightWeight) < 0.035f,
            )
            previous = current
        }
        // 23:59 与次日 00:00 同属纯星夜，不应在午夜闪一下。
        val midnight = HomeTimeTheme.resolve(LocalTime.MIDNIGHT)
        assertTrue(midnight.nightWeight == 1f && previous.nightWeight == 1f)
    }

    @Test
    fun boundaryKeyframesAreContinuous() {
        val probes = listOf(
            LocalTime.of(4, 39, 59), LocalTime.of(4, 40), LocalTime.of(5, 30), LocalTime.of(6, 19, 59), LocalTime.of(6, 20),
            LocalTime.of(16, 19, 59), LocalTime.of(16, 20), LocalTime.of(16, 45), LocalTime.of(17, 9, 59), LocalTime.of(17, 10),
            LocalTime.of(18, 19, 59), LocalTime.of(18, 20), LocalTime.of(18, 55), LocalTime.of(19, 29, 59), LocalTime.of(19, 30),
            LocalTime.of(23, 59, 59),
        )
        for (time in probes) {
            val visual = HomeTimeTheme.resolve(time)
            assertWeightSum(visual)
            assertTrue(visual.dayWeight in 0f..1f)
            assertTrue(visual.duskWeight in 0f..1f)
            assertTrue(visual.nightWeight in 0f..1f)
        }
        val beforeDawn = HomeTimeTheme.resolve(LocalTime.of(4, 39, 59))
        val dawnStart = HomeTimeTheme.resolve(LocalTime.of(4, 40))
        assertTrue(abs(beforeDawn.dayWeight - dawnStart.dayWeight) < 0.001f)
        assertTrue(abs(beforeDawn.nightWeight - dawnStart.nightWeight) < 0.001f)

        val beforeGolden = HomeTimeTheme.resolve(LocalTime.of(16, 19, 59))
        val goldenStart = HomeTimeTheme.resolve(LocalTime.of(16, 20))
        assertTrue(abs(beforeGolden.duskWeight - goldenStart.duskWeight) < 0.001f)
        assertTrue(abs(beforeGolden.dayWeight - goldenStart.dayWeight) < 0.001f)

        val beforeTwilight = HomeTimeTheme.resolve(LocalTime.of(18, 19, 59))
        val twilightStart = HomeTimeTheme.resolve(LocalTime.of(18, 20))
        assertTrue(abs(beforeTwilight.nightWeight - twilightStart.nightWeight) < 0.001f)
        assertTrue(abs(beforeTwilight.duskWeight - twilightStart.duskWeight) < 0.001f)
    }

    @Test
    fun backgroundAndDecorativeColorsTransitionSmoothly() {
        var previous = HomeTimeTheme.resolve(LocalTime.of(0, 0))
        for (minute in 1..1_439) {
            val current = HomeTimeTheme.resolve(LocalTime.of(minute / 60, minute % 60, 11))
            val a = previous.palette
            val b = current.palette
            assertColorNear("skyTop@$minute", a.skyTop, b.skyTop, 0.035f)
            assertColorNear("skyMid@$minute", a.skyMid, b.skyMid, 0.035f)
            assertColorNear("skyBottom@$minute", a.skyBottom, b.skyBottom, 0.035f)
            assertColorNear("orbCore@$minute", a.orbCore, b.orbCore, 0.035f)
            assertColorNear("orbGlow@$minute", a.orbGlow, b.orbGlow, 0.035f)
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
    fun dayIsBrightWithWarmSunDuskIsOrangePinkAndNightIsDarkWithMoonStars() {
        val day = HomeTimeTheme.resolve(LocalTime.of(12, 0)).palette
        assertTrue("daytime sky should be bright", luminance(day.skyBottom) > 0.75f)
        assertTrue("sun glow should be warm golden", day.orbGlow.red > day.orbGlow.blue && day.orbCore.red > 0.9f)
        assertTrue("daytime ink should be dark on bright sky", luminance(day.content) < 0.08f)

        val dusk = HomeTimeTheme.resolve(LocalTime.of(17, 30)).palette
        assertTrue("dusk mid sky should lean pink/orange", dusk.skyMid.red > dusk.skyMid.blue && dusk.skyMid.blue > dusk.skyMid.green)
        assertTrue("dusk lower sky should lean peach/orange", dusk.skyBottom.red > dusk.skyBottom.green && dusk.skyBottom.red > dusk.skyBottom.blue)
        assertTrue("dusk glow should be orange-coral", dusk.orbGlow.red > dusk.orbGlow.green && dusk.orbGlow.green > dusk.orbGlow.blue)
        assertTrue("dusk cloud should be warm blush", dusk.cloudSecondary.red > dusk.cloudSecondary.blue)

        val night = HomeTimeTheme.resolve(LocalTime.of(22, 0)).palette
        assertTrue("night sky should be deep navy", luminance(night.skyTop) < 0.02f && night.skyTop.blue > night.skyTop.red)
        assertTrue("moon should be pale warm yellow", night.moon.red > 0.95f && night.moon.green > 0.85f && night.moon.blue < night.moon.red)
        assertTrue("stars should be cool white", night.star.blue >= night.star.red && night.star.red > 0.9f)
        assertTrue("nighttime ink should be light", luminance(night.content) > 0.8f)
        assertTrue(
            "night glass should be a translucent deep-blue tint",
            night.glass.blue > night.glass.red && night.glass.alpha in 0.1f..0.3f,
        )
        assertTrue("night strong glass should stay dark enough for white ink", luminance(night.glassStrong) < 0.35f || night.glassStrong.alpha < 0.55f)
    }

    private fun assertWeightSum(visual: HomeBannerVisual) {
        val sum = visual.dayWeight + visual.duskWeight + visual.nightWeight
        assertEquals("weights should sum to 1 at minute ${visual.minuteOfDay}", 1f, sum, 0.0001f)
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
        fun channel(value: Float): Float = if (value <= 0.04045f) value / 12.92f else Math.pow(((value + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
        return 0.2126f * channel(color.red) + 0.7152f * channel(color.green) + 0.0722f * channel(color.blue)
    }
}
