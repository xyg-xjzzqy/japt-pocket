package com.japt.pocket.v2.feature.navigation

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationMotionPolicyTest {
    @Test
    fun movingToTabOnTheRightSlidesForward() {
        assertEquals(1, topLevelSlideDirection(TopLevelTab.HOME, TopLevelTab.SCHEDULE))
        assertEquals(1, topLevelSlideDirection(TopLevelTab.SCHEDULE, TopLevelTab.TOOLS))
        assertEquals(1, topLevelSlideDirection(TopLevelTab.TOOLS, TopLevelTab.ME))
        assertEquals(1, topLevelSlideDirection(TopLevelTab.HOME, TopLevelTab.ME))
    }

    @Test
    fun movingToTabOnTheLeftSlidesBackward() {
        assertEquals(-1, topLevelSlideDirection(TopLevelTab.ME, TopLevelTab.TOOLS))
        assertEquals(-1, topLevelSlideDirection(TopLevelTab.TOOLS, TopLevelTab.SCHEDULE))
        assertEquals(-1, topLevelSlideDirection(TopLevelTab.SCHEDULE, TopLevelTab.HOME))
        assertEquals(-1, topLevelSlideDirection(TopLevelTab.ME, TopLevelTab.HOME))
    }

    @Test
    fun sameOrUnknownTabHasNoDirection() {
        assertEquals(0, topLevelSlideDirection(TopLevelTab.HOME, TopLevelTab.HOME))
        assertEquals(0, topLevelSlideDirection(null, TopLevelTab.ME))
        assertEquals(0, topLevelSlideDirection(TopLevelTab.ME, null))
        assertEquals(0, topLevelSlideDirection(null, null))
    }

    @Test
    fun dockUsesEqualWideItemsAndStaysWithinAvailableWidth() {
        // 360dp 宽屏减去两侧各 12dp 后，胶囊铺满可用宽度；四项均分，不再被旧的 300dp 上限压窄。
        val compact = computeDockGeometry(availableWidth = 336.dp, tabCount = 4)
        assertEquals(82f, compact.cellWidth.value, 0.001f)
        assertEquals(336f, compact.dockWidth.value, 0.001f)
        assertEquals(compact.dockWidth.value, compact.cellWidth.value * 4 + 8f, 0.001f)

        // 更宽的屏幕封顶在 344dp，每项 84dp；首尾仍共享同样的 4dp 内边距。
        val regular = computeDockGeometry(availableWidth = 361.33f.dp, tabCount = 4)
        assertEquals(84f, regular.cellWidth.value, 0.001f)
        assertEquals(344f, regular.dockWidth.value, 0.001f)

        val narrow = computeDockGeometry(availableWidth = 300.dp, tabCount = 4)
        assertEquals(73f, narrow.cellWidth.value, 0.001f)
        assertEquals(300f, narrow.dockWidth.value, 0.001f)
    }

    @Test
    fun dragReleaseCanReturnToHomeFromLaterTabs() {
        assertTrue(shouldSwitchAfterDockDrag(targetIndex = 0, currentSelectedIndex = 2))
        assertTrue(shouldSwitchAfterDockDrag(targetIndex = 2, currentSelectedIndex = 0))
        assertFalse(shouldSwitchAfterDockDrag(targetIndex = 0, currentSelectedIndex = 0))
        assertFalse(shouldSwitchAfterDockDrag(targetIndex = 2, currentSelectedIndex = 2))
    }

    @Test
    fun dragHapticTargetChangesOnlyWhenCrossingIntoTabCell() {
        // 槽位宽归一化为 1：选中片越过相邻格中点才算到达下一个图标。
        assertEquals(0, dockDragHoverIndex(position = 0f, lastIndex = 3))
        assertEquals(0, dockDragHoverIndex(position = 0.49f, lastIndex = 3))
        assertEquals(1, dockDragHoverIndex(position = 0.50f, lastIndex = 3))
        assertEquals(1, dockDragHoverIndex(position = 1.20f, lastIndex = 3))
        assertEquals(2, dockDragHoverIndex(position = 1.75f, lastIndex = 3))
        assertEquals(3, dockDragHoverIndex(position = 3.49f, lastIndex = 3))

        // 两端越界回弹只停留在首尾格，不重复触发新的图标反馈。
        assertEquals(0, dockDragHoverIndex(position = -0.4f, lastIndex = 3))
        assertEquals(3, dockDragHoverIndex(position = 3.8f, lastIndex = 3))
    }

    @Test
    fun selectedDockContentIsLiftedOnDarkCapsule() {
        val primary = Color(0xFF458EFF)
        val darkSelected = dockSelectedContentColor(dark = true, primary = primary)
        val lightSelected = dockSelectedContentColor(dark = false, primary = primary)

        assertTrue(darkSelected.luminance() > primary.luminance())
        assertEquals(primary, lightSelected)
        // Color 以 8 bit 通道存储 alpha，复制后会四舍五入到最近的 1/255。
        assertEquals(0.80f, dockUnselectedContentColor(true, Color(0xFFF2F2F5)).alpha, 0.002f)
        assertEquals(0.88f, dockUnselectedContentColor(false, Color(0xFF1A1C1E)).alpha, 0.002f)
    }
}
