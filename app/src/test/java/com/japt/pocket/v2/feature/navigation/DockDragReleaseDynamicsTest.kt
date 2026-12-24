package com.japt.pocket.v2.feature.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DockDragReleaseDynamicsTest {
    private val cellWidth = 200f
    private val lastIndex = TopLevelTab.entries.lastIndex

    @Test
    fun recentFingerVelocityDrivesFlingWhenTravelIsBelowHalfCell() {
        val tracker = DockDragVelocityTracker()
        tracker.addSample(timeMillis = 1_000L, xPx = 0f)
        tracker.addSample(timeMillis = 1_016L, xPx = 20f)
        tracker.addSample(timeMillis = 1_032L, xPx = 50f)
        tracker.addSample(timeMillis = 1_040L, xPx = 60f)

        val velocityPxPerSecond = tracker.velocityPxPerSecond(atTimeMillis = 1_040L)
        assertEquals(1_500f, velocityPxPerSecond, 0.01f)
        val velocityCellsPerSecond = velocityPxPerSecond / cellWidth

        // 只拖了 0.3 格，但松手前速度达到 7.5 格/秒：应沿甩动方向切到相邻项。
        val position = dockDragPosition(
            touchIndex = TopLevelTab.SCHEDULE.ordinal,
            dragTravelPx = 60f,
            cellWidthPx = cellWidth,
            lastIndex = lastIndex,
        )
        assertEquals(1.3f, position, 0.0001f)
        assertEquals(
            TopLevelTab.TOOLS.ordinal,
            dockDragReleaseTarget(
                touchIndex = TopLevelTab.SCHEDULE.ordinal,
                position = position,
                velocity = velocityCellsPerSecond,
                lastIndex = lastIndex,
            ),
        )
    }

    @Test
    fun pausingBeforeReleaseDropsOldFlingVelocityAndRebounds() {
        val tracker = DockDragVelocityTracker()
        tracker.addSample(timeMillis = 1_000L, xPx = 0f)
        tracker.addSample(timeMillis = 1_016L, xPx = 20f)
        tracker.addSample(timeMillis = 1_032L, xPx = 60f)
        // 移动结束时瞬时速度很高，但手指停住 108ms 后才抬起；旧采样已滑出 100ms 时间窗。
        tracker.addSample(timeMillis = 1_140L, xPx = 60f)

        assertEquals(0f, tracker.velocityPxPerSecond(atTimeMillis = 1_140L), 0.0001f)
        val position = dockDragPosition(
            touchIndex = TopLevelTab.SCHEDULE.ordinal,
            dragTravelPx = 60f,
            cellWidthPx = cellWidth,
            lastIndex = lastIndex,
        )
        assertEquals(1.3f, position, 0.0001f)
        assertEquals(
            TopLevelTab.SCHEDULE.ordinal,
            dockDragReleaseTarget(
                touchIndex = TopLevelTab.SCHEDULE.ordinal,
                position = position,
                velocity = 0f,
                lastIndex = lastIndex,
            ),
        )
    }

    @Test
    fun velocityTrackerHandlesRepeatedTimestampsAndTimeGoingBackwards() {
        val tracker = DockDragVelocityTracker()
        tracker.addSample(timeMillis = 500L, xPx = 10f)
        tracker.addSample(timeMillis = 500L, xPx = 30f)
        tracker.addSample(timeMillis = 520L, xPx = 70f)
        assertEquals(2_000f, tracker.velocityPxPerSecond(atTimeMillis = 520L), 0.01f)

        // 防御异常时钟回拨：不抛出、不把旧时间轴与新采样混算。
        tracker.addSample(timeMillis = 100L, xPx = 500f)
        tracker.addSample(timeMillis = 120L, xPx = 520f)
        assertEquals(1_000f, tracker.velocityPxPerSecond(atTimeMillis = 120L), 0.01f)

        tracker.clear()
        assertEquals(0f, tracker.velocityPxPerSecond(atTimeMillis = 120L), 0.0001f)
    }

    @Test
    fun rtlMirrorsTouchSlotsTravelAndFlingTargets() {
        // 物理最左格在 RTL 中是最后一项“我的”，最右格才是“今日”。
        assertEquals(TopLevelTab.ME.ordinal, dockTouchCellIndex(10f, cellWidth, lastIndex, rtl = true))
        assertEquals(TopLevelTab.TOOLS.ordinal, dockTouchCellIndex(300f, cellWidth, lastIndex, rtl = true))
        assertEquals(TopLevelTab.SCHEDULE.ordinal, dockTouchCellIndex(500f, cellWidth, lastIndex, rtl = true))
        assertEquals(TopLevelTab.HOME.ordinal, dockTouchCellIndex(790f, cellWidth, lastIndex, rtl = true))

        val touchIndex = dockTouchCellIndex(300f, cellWidth, lastIndex, rtl = true)
        assertEquals(2, touchIndex)

        // RTL 中手指向左拖 60px 是前往视觉左邻“我的”(序号 +1)，选中片也从物理槽位 1 向左到 0.7。
        val leftPosition = dockDragPosition(touchIndex, dragTravelPx = -60f, cellWidthPx = cellWidth, lastIndex = lastIndex, rtl = true)
        assertEquals(2.3f, leftPosition, 0.0001f)
        assertEquals(0.7f, dockVisualPosition(leftPosition, lastIndex, rtl = true), 0.0001f)

        val leftTracker = DockDragVelocityTracker()
        leftTracker.addSample(0L, 300f)
        leftTracker.addSample(24L, 240f)
        val logicalLeftVelocity = leftTracker.velocityPxPerSecond(24L) * -1f / cellWidth
        assertEquals(12.5f, logicalLeftVelocity, 0.01f)
        assertEquals(
            TopLevelTab.ME.ordinal,
            dockDragReleaseTarget(touchIndex, leftPosition, logicalLeftVelocity, lastIndex),
        )

        // 向右则回到视觉右邻“课表”(序号 -1)。
        val rightPosition = dockDragPosition(touchIndex, dragTravelPx = 60f, cellWidthPx = cellWidth, lastIndex = lastIndex, rtl = true)
        assertEquals(1.7f, rightPosition, 0.0001f)
        assertEquals(1.3f, dockVisualPosition(rightPosition, lastIndex, rtl = true), 0.0001f)
        assertEquals(
            TopLevelTab.SCHEDULE.ordinal,
            dockDragReleaseTarget(touchIndex, rightPosition, -7.5f, lastIndex),
        )
    }

    @Test
    fun rtlMirrorsTopLevelPageSlideDirectionAndKeepsLtrDefault() {
        assertEquals(1, topLevelSlideDirection(TopLevelTab.SCHEDULE, TopLevelTab.TOOLS))
        assertEquals(-1, topLevelSlideDirection(TopLevelTab.SCHEDULE, TopLevelTab.TOOLS, rtl = true))
        assertEquals(1, topLevelSlideDirection(TopLevelTab.SCHEDULE, TopLevelTab.HOME, rtl = true))
        assertEquals(0, topLevelSlideDirection(TopLevelTab.ME, TopLevelTab.ME, rtl = true))
        assertEquals(0, topLevelSlideDirection(null, TopLevelTab.ME, rtl = true))
    }

    @Test
    fun staleOrDraggingSpringFramesCannotOverwriteTouchedIndicatorPosition() {
        val epochBeforeGesture = 0
        val epochAfterGestureTakesOver = 1
        assertTrue(shouldApplyDockAnimation(epochBeforeGesture, epochBeforeGesture, dragging = false))
        assertFalse(shouldApplyDockAnimation(epochBeforeGesture, epochBeforeGesture, dragging = true))
        // 即使旧弹簧的下一帧已在途，手势接管后的代次也已不同，不能把选中片从触摸项拉回旧页。
        assertFalse(shouldApplyDockAnimation(epochBeforeGesture, epochAfterGestureTakesOver, dragging = false))
        assertTrue(shouldApplyDockAnimation(epochAfterGestureTakesOver, epochAfterGestureTakesOver, dragging = false))
    }
}
