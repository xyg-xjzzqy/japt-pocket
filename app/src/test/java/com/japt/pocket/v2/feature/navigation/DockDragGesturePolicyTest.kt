package com.japt.pocket.v2.feature.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DockDragGesturePolicyTest {
    private val cellWidth = 200f
    private val lastIndex = TopLevelTab.entries.lastIndex

    @Test
    fun touchCellIsDecidedByTheActualDownPosition() {
        // 每格 200px：落在哪一格由按下点的局部 x 向下取整决定，而不是由当前选中页决定。
        assertEquals(0, dockTouchCellIndex(touchX = 0f, cellWidthPx = cellWidth, lastIndex = lastIndex))
        assertEquals(0, dockTouchCellIndex(touchX = 199.9f, cellWidthPx = cellWidth, lastIndex = lastIndex))
        assertEquals(1, dockTouchCellIndex(touchX = 200f, cellWidthPx = cellWidth, lastIndex = lastIndex))
        assertEquals(1, dockTouchCellIndex(touchX = 399.9f, cellWidthPx = cellWidth, lastIndex = lastIndex))
        assertEquals(2, dockTouchCellIndex(touchX = 400f, cellWidthPx = cellWidth, lastIndex = lastIndex))
        assertEquals(3, dockTouchCellIndex(touchX = 799f, cellWidthPx = cellWidth, lastIndex = lastIndex))

        // 胶囊内边距里的按下点、以及超出胶囊的坐标都收敛到首尾格。
        assertEquals(0, dockTouchCellIndex(touchX = -12f, cellWidthPx = cellWidth, lastIndex = lastIndex))
        assertEquals(lastIndex, dockTouchCellIndex(touchX = 5000f, cellWidthPx = cellWidth, lastIndex = lastIndex))

        // 当前页是“我的”(3)，手指按在“课表”(1) 的中间：手势锚点必须是 1。
        assertEquals(TopLevelTab.SCHEDULE.ordinal, dockTouchCellIndex(touchX = 300f, cellWidthPx = cellWidth, lastIndex = lastIndex))
        assertEquals(TopLevelTab.ME.ordinal, lastIndex)
    }

    @Test
    fun followPositionIsAnchoredAtTouchedCellAfterHandoff() {
        val touchIndex = dockTouchCellIndex(touchX = 300f, cellWidthPx = cellWidth, lastIndex = lastIndex)
        assertEquals(1, touchIndex)

        // 交接动画到达触摸项后、相对按下点尚未产生位移时，跟手坐标以触摸项为原点；
        // 从旧页到触摸项的平滑交接轨迹由 DockDragHandoffMotionTest 单独覆盖。
        assertEquals(1f, dockDragPosition(touchIndex, dragTravelPx = 0f, cellWidthPx = cellWidth, lastIndex = lastIndex), 0.0001f)

        // 之后每移动 20px（0.1 格）选中片就前进 0.1 格，连续跟手、没有额外弹簧或跳变。
        assertEquals(1.1f, dockDragPosition(touchIndex, dragTravelPx = 20f, cellWidthPx = cellWidth, lastIndex = lastIndex), 0.0001f)
        assertEquals(1.5f, dockDragPosition(touchIndex, dragTravelPx = 100f, cellWidthPx = cellWidth, lastIndex = lastIndex), 0.0001f)
        assertEquals(1.8f, dockDragPosition(touchIndex, dragTravelPx = 160f, cellWidthPx = cellWidth, lastIndex = lastIndex), 0.0001f)
        // 反方向同样从触摸项起算。
        assertEquals(0.6f, dockDragPosition(touchIndex, dragTravelPx = -80f, cellWidthPx = cellWidth, lastIndex = lastIndex), 0.0001f)
    }

    @Test
    fun dragPositionFollowsFingerInsideCapsuleAndDampsAtBothEnds() {
        assertEquals(0f, dockDragPosition(1, dragTravelPx = -cellWidth, cellWidthPx = cellWidth, lastIndex = lastIndex), 0.0001f)
        assertEquals(3f, dockDragPosition(1, dragTravelPx = 2f * cellWidth, cellWidthPx = cellWidth, lastIndex = lastIndex), 0.0001f)

        // 越出首格左侧半格：只保留 18% 的位移，方向仍然跟手。
        assertEquals(-0.09f, dockDragPosition(0, dragTravelPx = -100f, cellWidthPx = cellWidth, lastIndex = lastIndex), 0.0001f)
        // 越出末格右侧半格：同样被阻尼，不会 1:1 拖出胶囊。
        assertEquals(3.09f, dockDragPosition(3, dragTravelPx = 100f, cellWidthPx = cellWidth, lastIndex = lastIndex), 0.0001f)
        // 从中间项一口气拖过两端时，越界部分同样只按阻尼延伸。
        assertEquals(-0.36f, dockDragPosition(1, dragTravelPx = -3f * cellWidth, cellWidthPx = cellWidth, lastIndex = lastIndex), 0.0001f)
        assertEquals(3.36f, dockDragPosition(1, dragTravelPx = 4f * cellWidth, cellWidthPx = cellWidth, lastIndex = lastIndex), 0.0001f)
    }

    @Test
    fun slowShortDragReboundsToTouchedTabNotOldSelectedTab() {
        // 慢速、位移不足半格：回弹到手指按下的“课表”(1)，而不是旧页“我的”(3)。
        assertEquals(1, dockDragReleaseTarget(touchIndex = 1, position = 1.35f, velocity = 1.5f, lastIndex = lastIndex))
        assertEquals(1, dockDragReleaseTarget(touchIndex = 1, position = 0.7f, velocity = -1.2f, lastIndex = lastIndex))
        assertEquals(2, dockDragReleaseTarget(touchIndex = 2, position = 2.45f, velocity = 2f, lastIndex = lastIndex))
        assertEquals(3, dockDragReleaseTarget(touchIndex = 3, position = 3.1f, velocity = 1.5f, lastIndex = lastIndex))
        // 速度差一点到阈值仍算不足。
        assertEquals(1, dockDragReleaseTarget(touchIndex = 1, position = 1.1f, velocity = 2.99f, lastIndex = lastIndex))
        assertEquals(1, dockDragReleaseTarget(touchIndex = 1, position = 0.9f, velocity = -2.99f, lastIndex = lastIndex))
    }

    @Test
    fun touchingAnotherTabAndReleasingWithoutMovingCommitsToThatTab() {
        val target = dockDragReleaseTarget(touchIndex = 1, position = 1f, velocity = 0f, lastIndex = lastIndex)
        assertEquals(TopLevelTab.SCHEDULE.ordinal, target)
        assertEquals(TopLevelTab.SCHEDULE, TopLevelTab.entries[target])
        // 旧选中页是“我的”(3)，目标页是“课表”(1)：必须通知导航切页，不能把指示片留在旧页。
        assertTrue(shouldSwitchAfterDockDrag(target, TopLevelTab.ME.ordinal))

        val same = dockDragReleaseTarget(touchIndex = 3, position = 3f, velocity = 0f, lastIndex = lastIndex)
        assertEquals(TopLevelTab.ME.ordinal, same)
        assertFalse(shouldSwitchAfterDockDrag(same, TopLevelTab.ME.ordinal))
    }

    @Test
    fun dragBeyondHalfCellSnapsToNearestTab() {
        // 向右超过半格吸附到右侧相邻格，向左超过半格吸附到左侧相邻格。
        assertEquals(2, dockDragReleaseTarget(touchIndex = 1, position = 1.51f, velocity = 0f, lastIndex = lastIndex))
        assertEquals(0, dockDragReleaseTarget(touchIndex = 1, position = 0.49f, velocity = 0f, lastIndex = lastIndex))
        // 恰好半格不算“超过”，视为不足而回到触摸格。
        assertEquals(1, dockDragReleaseTarget(touchIndex = 1, position = 1.5f, velocity = 0f, lastIndex = lastIndex))
        assertEquals(1, dockDragReleaseTarget(touchIndex = 1, position = 0.5f, velocity = 0f, lastIndex = lastIndex))
        // 连续拖过多格时直接吸附到最近的那一格，并被首尾夹紧。
        assertEquals(3, dockDragReleaseTarget(touchIndex = 1, position = 2.6f, velocity = 0.2f, lastIndex = lastIndex))
        assertEquals(1, dockDragReleaseTarget(touchIndex = 2, position = 0.7f, velocity = -0.2f, lastIndex = lastIndex))
        assertEquals(0, dockDragReleaseTarget(touchIndex = 1, position = -0.36f, velocity = -0.5f, lastIndex = lastIndex))
        assertEquals(3, dockDragReleaseTarget(touchIndex = 2, position = 3.4f, velocity = 0.5f, lastIndex = lastIndex))
    }

    @Test
    fun fastFlickSwitchesToAdjacentTabInFlickDirectionEvenWhenDisplacementIsSmall() {
        // 位移只有 0.12 格，但速度超过阈值：向右甩到相邻的下一项，向左甩到相邻上一项。
        assertEquals(2, dockDragReleaseTarget(touchIndex = 1, position = 1.12f, velocity = 3.5f, lastIndex = lastIndex))
        assertEquals(0, dockDragReleaseTarget(touchIndex = 1, position = 0.9f, velocity = -3.5f, lastIndex = lastIndex))
        // 速度恰好达到阈值也算甩动。
        assertEquals(2, dockDragReleaseTarget(touchIndex = 1, position = 1.05f, velocity = DockDragFlingVelocity, lastIndex = lastIndex))
        assertEquals(0, dockDragReleaseTarget(touchIndex = 1, position = 0.95f, velocity = -DockDragFlingVelocity, lastIndex = lastIndex))
        // 一次甩动只前进一格，即使速度极大也不会跨过多个页面。
        assertEquals(2, dockDragReleaseTarget(touchIndex = 1, position = 1.05f, velocity = 30f, lastIndex = lastIndex))
        // 在两端向外甩不会越界，贴着端点停下。
        assertEquals(0, dockDragReleaseTarget(touchIndex = 0, position = -0.05f, velocity = -8f, lastIndex = lastIndex))
        assertEquals(3, dockDragReleaseTarget(touchIndex = 3, position = 3.04f, velocity = 8f, lastIndex = lastIndex))
        assertEquals(2, dockDragReleaseTarget(touchIndex = 3, position = 2.95f, velocity = -4f, lastIndex = lastIndex))
    }

    @Test
    fun releaseTargetMatchesActualTopLevelTabOrderAndPageSemantics() {
        val schedule = TopLevelTab.SCHEDULE.ordinal
        // 从“课表”按下：向右足够 → 右邻“工具”；向左足够 → 左邻“今日”。
        val right = dockDragReleaseTarget(touchIndex = schedule, position = schedule + 0.8f, velocity = 0f, lastIndex = lastIndex)
        val left = dockDragReleaseTarget(touchIndex = schedule, position = schedule - 0.8f, velocity = 0f, lastIndex = lastIndex)
        assertEquals(TopLevelTab.TOOLS, TopLevelTab.entries[right])
        assertEquals(TopLevelTab.HOME, TopLevelTab.entries[left])
        // 导航动效方向由当前页到目标页的序号决定，拖动选中的目标页必须与之一致。
        assertEquals(1, topLevelSlideDirection(TopLevelTab.SCHEDULE, TopLevelTab.entries[right]))
        assertEquals(-1, topLevelSlideDirection(TopLevelTab.SCHEDULE, TopLevelTab.entries[left]))
        // 旧页是“我的”时，拖动切到的右/左邻仍是按下的“课表”的邻居，而不是“我的”的邻居。
        assertEquals(TopLevelTab.TOOLS, TopLevelTab.entries[right])
        assertEquals(TopLevelTab.ME, TopLevelTab.entries[lastIndex])
    }

    @Test
    fun pendingDragCommitHoldsTargetUntilNavigationCatchesUpThenYields() {
        val commit = DockDragCommit(targetOrdinal = TopLevelTab.SCHEDULE.ordinal, fromOrdinal = TopLevelTab.ME.ordinal)
        // 松手后导航状态还没追上：选中片先朝提交的目标收敛，不弹回旧的“我的”。
        assertEquals(TopLevelTab.SCHEDULE.ordinal, dockSettleTarget(selectedOrdinal = TopLevelTab.ME.ordinal, commit = commit))
        // 导航已经切到目标：目标一致，不会重复触发动画或跳回。
        assertEquals(TopLevelTab.SCHEDULE.ordinal, dockSettleTarget(selectedOrdinal = TopLevelTab.SCHEDULE.ordinal, commit = commit))
        // 期间用户又点了别的页：旧提交作废，一切以最新 selectedOrdinal 为准。
        assertEquals(TopLevelTab.TOOLS.ordinal, dockSettleTarget(selectedOrdinal = TopLevelTab.TOOLS.ordinal, commit = commit))
        assertEquals(TopLevelTab.HOME.ordinal, dockSettleTarget(selectedOrdinal = TopLevelTab.HOME.ordinal, commit = null))
    }
}
