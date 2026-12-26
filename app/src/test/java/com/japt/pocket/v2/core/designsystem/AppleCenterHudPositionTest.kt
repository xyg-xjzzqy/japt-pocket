package com.japt.pocket.v2.core.designsystem

import org.junit.Assert.assertEquals
import org.junit.Test

class AppleCenterHudPositionTest {

    @Test
    fun centersInWindowIgnoringBottomScaffoldAnchor() {
        val offset = computeScreenCenterPopupOffset(
            windowWidth = 1156,
            windowHeight = 2510,
            popupWidth = 500,
            popupHeight = 220,
            imeBottomPx = 0,
        )
        assertEquals(328, offset.x)
        assertEquals(1145, offset.y)
    }

    @Test
    fun shiftsCenterUpIntoVisibleViewportWhenSoftKeyboardIsOpen() {
        val offset = computeScreenCenterPopupOffset(
            windowWidth = 1156,
            windowHeight = 2510,
            popupWidth = 500,
            popupHeight = 220,
            imeBottomPx = 910,
        )
        // Visible height above IME is 1600 -> center Y = (1600 - 220) / 2 = 690
        assertEquals(328, offset.x)
        assertEquals(690, offset.y)
    }

    @Test
    fun clampsNonNegativeWhenPopupExceedsBounds() {
        val offset = computeScreenCenterPopupOffset(
            windowWidth = 200,
            windowHeight = 300,
            popupWidth = 400,
            popupHeight = 500,
            imeBottomPx = 100,
        )
        assertEquals(0, offset.x)
        assertEquals(0, offset.y)
    }
}
