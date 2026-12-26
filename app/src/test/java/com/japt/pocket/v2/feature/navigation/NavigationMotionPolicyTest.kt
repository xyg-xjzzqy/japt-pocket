package com.japt.pocket.v2.feature.navigation

import org.junit.Assert.assertEquals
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
}
