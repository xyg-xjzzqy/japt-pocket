package com.japt.pocket.v2.feature.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DockDragHandoffMotionTest {
    private val cellWidth = 200f
    private val lastIndex = TopLevelTab.entries.lastIndex

    @Test
    fun pressingAnotherTabTravelsFromCurrentIndicatorToTouchedTabBeforeFollowing() {
        val currentVisual = TopLevelTab.ME.ordinal.toFloat()
        val anchor = TopLevelTab.SCHEDULE.ordinal.toFloat()
        // 手指已经向“今日”方向移动了 0.4 格，但交接前半程不能提前吃掉这段位移。
        val follow = dockDragPosition(
            touchIndex = TopLevelTab.SCHEDULE.ordinal,
            dragTravelPx = 80f,
            cellWidthPx = cellWidth,
            lastIndex = lastIndex,
        )
        assertEquals(1.4f, follow, 0.0001f)

        assertEquals(3f, dockHandoffPosition(currentVisual, anchor, follow, progress = 0f), 0.0001f)
        assertEquals(2f, dockHandoffPosition(currentVisual, anchor, follow, progress = 0.3f), 0.0001f)
        // 到 60% 时准确抵达手指按下的“课表”，而不是仅走到起点和手指混合的中点。
        assertEquals(anchor, dockHandoffPosition(currentVisual, anchor, follow, progress = 0.6f), 0.0001f)
        assertEquals(1.2f, dockHandoffPosition(currentVisual, anchor, follow, progress = 0.8f), 0.0001f)
        assertEquals(follow, dockHandoffPosition(currentVisual, anchor, follow, progress = 1f), 0.0001f)
    }

    @Test
    fun stationaryPressSettlesExactlyOnTouchedTabAndThenFollowsOneToOne() {
        val currentVisual = 3f
        val anchor = 1f
        val follow = dockDragPosition(
            touchIndex = 1,
            dragTravelPx = -0.25f * cellWidth,
            cellWidthPx = cellWidth,
            lastIndex = lastIndex,
        )
        assertEquals(0.75f, follow, 0.0001f)
        assertEquals(anchor, dockHandoffPosition(currentVisual, anchor, followPosition = anchor, progress = 0.6f), 0.0001f)
        assertEquals(anchor, dockHandoffPosition(currentVisual, anchor, followPosition = anchor, progress = 1f), 0.0001f)
        assertEquals(follow, dockHandoffPosition(currentVisual, anchor, follow, progress = 1f), 0.0001f)
    }

    @Test
    fun fastDragDuringHandoffCannotMakeIndicatorSkipTouchedTabOrJumpAtBoundary() {
        val currentVisual = 3f
        val anchor = 1f
        val follow = -0.4f
        var previous = dockHandoffPosition(currentVisual, anchor, follow, progress = 0f)
        var maxStep = 0f
        for (step in 1..1_000) {
            val value = dockHandoffPosition(currentVisual, anchor, follow, progress = step / 1_000f)
            maxStep = maxOf(maxStep, kotlin.math.abs(value - previous))
            previous = value
        }
        assertEquals(follow, previous, 0.0001f)
        // 全程 300ms 动画在 1ms 步进下没有跳帧；最大一帧不超过约 3 个格宽位移的 1%。
        assertTrue("交接与吸收位移之间不应出现跳帧，实际最大步长=$maxStep", maxStep < 0.01f)
    }

    @Test
    fun releaseTargetUsesRawFingerPositionRatherThanMidHandoffVisual() {
        // 从“我的”(3) 按到“课表”(1)，立即向左拖 0.6 格：原始跟手位置为 0.4，
        // 应落“今日”(0)。若误用交接中点的 2.0 或锚点 1.0，都会落错页。
        val rawFollow = dockDragPosition(
            touchIndex = TopLevelTab.SCHEDULE.ordinal,
            dragTravelPx = -0.6f * cellWidth,
            cellWidthPx = cellWidth,
            lastIndex = lastIndex,
        )
        assertEquals(0.4f, rawFollow, 0.0001f)
        assertEquals(
            TopLevelTab.HOME.ordinal,
            dockDragReleaseTarget(
                touchIndex = TopLevelTab.SCHEDULE.ordinal,
                position = rawFollow,
                velocity = 0f,
                lastIndex = lastIndex,
            ),
        )
    }

    @Test
    fun handoffProgressIsClampedAndAlwaysAnchoredAtSplit() {
        assertEquals(3f, dockHandoffPosition(3f, 1f, 1.4f, -2f), 0.0001f)
        assertEquals(1.4f, dockHandoffPosition(3f, 1f, 1.4f, 2f), 0.0001f)
        assertEquals(1f, dockHandoffPosition(3f, 1f, 1.4f, DockHandoffTravelFraction), 0.0001f)
        assertEquals(3f, dockHandoffPosition(3f, 1f, 1.4f, Float.NaN), 0.0001f)
        // RTL 只是触摸/位移映射不同；交接一旦拿到触摸逻辑序号，同样先到锚点再吸收位移。
        val rtlFollow = dockDragPosition(2, dragTravelPx = -60f, cellWidthPx = cellWidth, lastIndex = lastIndex, rtl = true)
        assertEquals(2.3f, rtlFollow, 0.0001f)
        assertEquals(2.3f, dockHandoffPosition(2.5f, 2f, rtlFollow, 1f), 0.0001f)
        assertEquals(2f, dockHandoffPosition(2.5f, 2f, rtlFollow, 0.6f), 0.0001f)
        assertEquals(2.15f, dockHandoffPosition(2.5f, 2f, rtlFollow, 0.8f), 0.0001f)
    }
}
