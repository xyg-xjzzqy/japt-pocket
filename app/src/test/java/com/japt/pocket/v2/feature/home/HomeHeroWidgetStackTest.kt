package com.japt.pocket.v2.feature.home

import androidx.compose.ui.graphics.Color
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.CourseSession
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.absoluteValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeHeroWidgetStackTest {
    private fun session(
        name: String = "高等数学",
        room: String = "博学楼 2-318",
        start: LocalTime? = LocalTime.of(8, 0),
        end: LocalTime? = LocalTime.of(9, 40),
        sections: List<Int> = listOf(1, 2),
    ) = CourseSession(
        course = Course(
            name = name,
            teacher = "李老师",
            room = room,
            day = 1,
            sections = sections,
            weeks = setOf(1),
        ),
        date = LocalDate.of(2026, 12, 21),
        weekIndex = 1,
        sections = sections,
        start = start,
        end = end,
    )

    @Test
    fun widgetStackKeepsStatusPageAndAddsNextClassOnlyWhenPresent() {
        assertEquals(listOf(HomeHeroWidgetKind.CAMPUS_STATUS), homeHeroWidgetPages(null))
        assertEquals(
            listOf(HomeHeroWidgetKind.CAMPUS_STATUS, HomeHeroWidgetKind.NEXT_CLASS),
            homeHeroWidgetPages(session()),
        )
        // 两张 Hero 卡片共用同一紧凑高度；内容变多时仍由 heightIn 自然撑高，不截断文字。
        assertEquals(172f, HomeHeroCardMinHeight.value, 0.001f)
    }

    @Test
    fun legacyFocusCardYieldsOnlyWhenNextClassIsPromotedWithoutOngoingClass() {
        val nextOnly = HomeCourseFocus(next = session())
        assertTrue(keepLegacyClassFocusCard(nextOnly, authReady = true, showByPolicy = true).not())

        val ongoingAndNext = HomeCourseFocus(ongoing = session(name = "正在上的课"), next = session())
        assertTrue(keepLegacyClassFocusCard(ongoingAndNext, authReady = true, showByPolicy = true))

        assertTrue(keepLegacyClassFocusCard(nextOnly, authReady = false, showByPolicy = true))
        assertTrue(keepLegacyClassFocusCard(HomeCourseFocus(), authReady = true, showByPolicy = true))
        assertTrue(keepLegacyClassFocusCard(nextOnly, authReady = true, showByPolicy = false).not())
    }

    @Test
    fun verticalWidgetDeckLoopsAcrossBothEndsWithASoftOvershoot() {
        // 普通区间内纵向位移与拖动一一对应；超过一整页后只保留很小的弹性过冲。
        assertEquals(0.32f, homeHeroDeckDragFraction(0.32f, selectedIndex = 0, pageCount = 2), 0.0001f)
        assertTrue(
            homeHeroDeckDragFraction(1.8f, selectedIndex = 0, pageCount = 2) in
                1f..(1f + HomeHeroDeckMaximumOvershoot),
        )

        // 两张卡时两个方向都直接进入另一张，不再在首页/末页产生拉不动的阻尼边界。
        assertEquals(-0.8f, homeHeroDeckDragFraction(-0.8f, selectedIndex = 0, pageCount = 2), 0.0001f)
        assertEquals(0.8f, homeHeroDeckDragFraction(0.8f, selectedIndex = 1, pageCount = 2), 0.0001f)
        // 三张以上也必须能双向翻动，且任意页都可继续向前/向后进入下一张。
        assertTrue(homeHeroDeckDragFraction(-0.4f, selectedIndex = 0, pageCount = 3) < 0f)
        assertTrue(homeHeroDeckDragFraction(0.4f, selectedIndex = 2, pageCount = 3) > 0f)
        assertEquals(0f, homeHeroDeckDragFraction(0.5f, selectedIndex = 1, pageCount = 1), 0.0001f)
    }

    @Test
    fun loopedIndexWrapsForwardAndBackwardForAnyPageCount() {
        assertEquals(1, homeHeroDeckLoopedIndex(0, 1, pageCount = 2))
        assertEquals(0, homeHeroDeckLoopedIndex(1, 1, pageCount = 2))
        assertEquals(1, homeHeroDeckLoopedIndex(0, -1, pageCount = 2))
        assertEquals(0, homeHeroDeckLoopedIndex(1, -1, pageCount = 2))
        assertEquals(0, homeHeroDeckLoopedIndex(2, 1, pageCount = 3))
        assertEquals(2, homeHeroDeckLoopedIndex(0, -1, pageCount = 3))
        assertEquals(0, homeHeroDeckLoopedIndex(0, 1, pageCount = 0))
    }

    @Test
    fun shortDragUsesDistanceOrFlingToChooseSettleDirection() {
        assertEquals(0, homeHeroDeckSettleDirection(0.1f, 0f))
        assertEquals(0, homeHeroDeckSettleDirection(-0.1f, 0f))
        assertEquals(1, homeHeroDeckSettleDirection(0.19f, 0f))
        assertEquals(-1, homeHeroDeckSettleDirection(-0.19f, 0f))
        assertEquals(1, homeHeroDeckSettleDirection(0.03f, -800f))
        assertEquals(-1, homeHeroDeckSettleDirection(-0.03f, 800f))
        assertEquals(0, homeHeroDeckSettleDirection(0.01f, -1200f))
    }

    @Test
    fun settlePlanKeepsDistanceAndFlingDecisionsWithTargetedLanding() {
        // 未过阈值：回正当前页，只需补间。
        assertEquals(
            HomeHeroDeckSettlePlan(0f, 0, animated = true),
            homeHeroDeckSettlePlan(0.1f, 0f, reduceMotion = false, pageCount = 2),
        )
        // 拖动距离或快速甩动决定换页，目标仍是整页进度。
        assertEquals(
            HomeHeroDeckSettlePlan(1f, 1, animated = true),
            homeHeroDeckSettlePlan(0.19f, 0f, reduceMotion = false, pageCount = 2),
        )
        assertEquals(
            HomeHeroDeckSettlePlan(-1f, -1, animated = true),
            homeHeroDeckSettlePlan(-0.03f, 800f, reduceMotion = false, pageCount = 2),
        )
        // 已经停在整页进度时仍要原子交换索引，只是不需要再补间。
        assertEquals(
            HomeHeroDeckSettlePlan(1f, 1, animated = false),
            homeHeroDeckSettlePlan(1f, 0f, reduceMotion = false, pageCount = 2),
        )
        // 单页没有可换的卡片，始终归零且不动画。
        assertEquals(
            HomeHeroDeckSettlePlan(0f, 0, animated = false),
            homeHeroDeckSettlePlan(0.5f, -900f, reduceMotion = false, pageCount = 1),
        )
    }

    @Test
    fun settlePlanWithReducedMotionStillSwapsPagesButNeverAnimates() {
        val shortDrag = homeHeroDeckSettlePlan(0.05f, 0f, reduceMotion = true, pageCount = 2)
        assertEquals(0f, shortDrag.targetFraction, 0f)
        assertEquals(0, shortDrag.pageDelta)
        assertTrue(!shortDrag.animated)

        val flingBack = homeHeroDeckSettlePlan(-0.03f, 800f, reduceMotion = true, pageCount = 2)
        assertEquals(-1f, flingBack.targetFraction, 0f)
        assertEquals(-1, flingBack.pageDelta)
        assertTrue(!flingBack.animated)

        val pastHalfPage = homeHeroDeckSettlePlan(0.9f, -800f, reduceMotion = true, pageCount = 2)
        assertEquals(1f, pastHalfPage.targetFraction, 0f)
        assertEquals(1, pastHalfPage.pageDelta)
        assertTrue(!pastHalfPage.animated)
    }

    @Test
    fun interruptedSettleResumesWithoutVisibleJump() {
        for (raw in listOf(-1.8f, -0.7f, 0.7f, 1.8f)) {
            for (selected in 0..1) {
                val fraction = homeHeroDeckDragFraction(raw, selected, pageCount = 2)
                val recoveredRaw = homeHeroDeckRawFraction(fraction, selected, pageCount = 2)
                assertEquals(raw, recoveredRaw, 0.001f)
                assertEquals(
                    fraction,
                    homeHeroDeckDragFraction(recoveredRaw, selected, pageCount = 2),
                    0.001f,
                )
            }
        }
    }

    @Test
    fun incomingWidgetFadesInEaseOutBehindCurrentCard() {
        assertEquals(0f, homeHeroDeckEnterEase(0f), 0.0001f)
        assertEquals(1f, homeHeroDeckEnterEase(1f), 0.0001f)
        assertEquals(0.875f, homeHeroDeckEnterEase(0.5f), 0.0001f)
        assertTrue(homeHeroDeckEnterEase(0.2f) > 0.2f)
        assertTrue(homeHeroDeckEnterEase(0.8f) > homeHeroDeckEnterEase(0.4f))
    }

    @Test
    fun outgoingWidgetStaysReadableThenFadesSmoothly() {
        assertEquals(1f, homeHeroDeckExitAlpha(0f), 0.0001f)
        assertEquals(0f, homeHeroDeckExitAlpha(1f), 0.0001f)
        assertEquals(0f, homeHeroDeckExitAlpha(1.2f), 0.0001f)
        assertEquals(homeHeroDeckExitAlpha(-0.4f), homeHeroDeckExitAlpha(0.4f), 0.0001f)
        assertTrue(homeHeroDeckExitAlpha(0.2f) > 0.85f)
        assertTrue(homeHeroDeckExitAlpha(0.8f) < 0.2f)
    }

    @Test
    fun incomingWidgetSmoothlyStraightensBeforeTakingOver() {
        // 静止态没有额外倾斜；滑到整页时角度必须连续回到 0，否则索引交换的最后一帧会突然弹正。
        assertEquals(0f, homeHeroDeckIncomingRotation(0f), 0.0001f)
        assertEquals(0f, homeHeroDeckIncomingRotation(1f), 0.0001f)
        assertEquals(0f, homeHeroDeckIncomingRotation(-1f), 0.0001f)
        assertEquals(0f, homeHeroDeckIncomingRotation(1.2f), 0.0001f)
        assertEquals(0f, homeHeroDeckIncomingRotation(-1.2f), 0.0001f)

        // 上下滑方向对称；中段有一点反向倾斜，但越靠近落位越趋近于正。
        assertEquals(
            -homeHeroDeckIncomingRotation(-0.4f),
            homeHeroDeckIncomingRotation(0.4f),
            0.0001f,
        )
        val early = homeHeroDeckIncomingRotation(0.25f).absoluteValue
        val middle = homeHeroDeckIncomingRotation(0.5f).absoluteValue
        val late = homeHeroDeckIncomingRotation(0.8f).absoluteValue
        assertTrue(early > 0f)
        assertTrue(early > middle)
        assertTrue(middle > late)
        assertTrue(late > 0f)
    }

    @Test
    fun countdownUsesReadableMinuteAndHourLabels() {
        assertEquals("时间待定", nextClassCountdownLabel(null))
        assertEquals("即将上课", nextClassCountdownLabel(-3))
        assertEquals("即将上课", nextClassCountdownLabel(0))
        assertEquals("1 分钟后", nextClassCountdownLabel(1))
        assertEquals("59 分钟后", nextClassCountdownLabel(59))
        assertEquals("1 小时后", nextClassCountdownLabel(60))
        assertEquals("1 小时 1 分后", nextClassCountdownLabel(61))
        assertEquals("2 小时 30 分后", nextClassCountdownLabel(150))
        assertEquals("24 小时后", nextClassCountdownLabel(24 * 60))
    }

    @Test
    fun nextClassShowsStartAndEndOrFallsBackToSections() {
        assertEquals("08:00 – 09:40", session().nextClassTimeLabel())
        assertEquals(
            "第 3-5 节",
            session(start = null, end = null, sections = listOf(5, 3, 4)).nextClassTimeLabel(),
        )
        assertEquals("第 2 节", session(start = null, end = null, sections = listOf(2)).nextClassTimeLabel())
        assertEquals("上课时间待定", session(start = null, end = null, sections = emptyList()).nextClassTimeLabel())
    }

    @Test
    fun pageFadeIsCenteredAndSoftensBothSides() {
        assertEquals(1f, homeHeroPageAlpha(0f), 0.0001f)
        assertEquals(homeHeroPageAlpha(-0.4f), homeHeroPageAlpha(0.4f), 0.0001f)
        assertTrue(homeHeroPageAlpha(0.5f) < 0.7f)
        assertTrue(homeHeroPageAlpha(1f) > 0f)
        assertEquals(1f, homeHeroPageAlpha(-0f), 0.0001f)
        assertEquals(homeHeroPageAlpha(1f), homeHeroPageAlpha(-1f), 0.0001f)
        assertEquals(homeHeroPageAlpha(1f), homeHeroPageAlpha(2f), 0.0001f)
    }

    @Test
    fun allReservedPeriodPalettesKeepWhiteTextReadable() {
        HomeHeroPeriod.entries.forEach { period ->
            val palette = NextClassHeroPalette.of(period)
            listOf("start" to palette.backgroundStart, "end" to palette.backgroundEnd).forEach { (edge, color) ->
                val contrast = contrastRatio(Color.White, color)
                assertTrue("$period $edge text contrast was $contrast", contrast >= 4.5f)
            }
            assertEquals(palette, NextClassHeroPalette.of(period))
        }
        assertTrue(colorDistance(NextClassHeroPalette.Day.backgroundStart, NextClassHeroPalette.Day.backgroundEnd) > 0.08f)
        assertTrue(nextClassCountdownLabel(1).isNotBlank())
    }

    @Test
    fun translucentCountdownCapsuleStillKeepsWhiteTextReadable() {
        HomeHeroPeriod.entries.forEach { period ->
            val palette = NextClassHeroPalette.of(period)
            listOf(palette.backgroundStart, palette.backgroundEnd).forEach { background ->
                val composite = blendOver(palette.capsuleFill, background)
                val contrast = contrastRatio(Color.White, composite)
                assertTrue("$period capsule text contrast was $contrast", contrast >= 4.5f)
            }
        }
    }

    private fun blendOver(foreground: Color, background: Color): Color {
        val a = foreground.alpha
        return Color(
            red = foreground.red * a + background.red * (1f - a),
            green = foreground.green * a + background.green * (1f - a),
            blue = foreground.blue * a + background.blue * (1f - a),
            alpha = 1f,
        )
    }

    private fun contrastRatio(a: Color, b: Color): Float {
        val l1 = relativeLuminance(a)
        val l2 = relativeLuminance(b)
        return (maxOf(l1, l2) + 0.05f) / (minOf(l1, l2) + 0.05f)
    }

    private fun relativeLuminance(color: Color): Float {
        fun channel(value: Float): Float =
            if (value <= 0.04045f) value / 12.92f else Math.pow(((value + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
        return 0.2126f * channel(color.red) + 0.7152f * channel(color.green) + 0.0722f * channel(color.blue)
    }

    private fun colorDistance(a: Color, b: Color): Float {
        val dr = a.red - b.red
        val dg = a.green - b.green
        val db = a.blue - b.blue
        return kotlin.math.sqrt(dr * dr + dg * dg + db * db)
    }
}
