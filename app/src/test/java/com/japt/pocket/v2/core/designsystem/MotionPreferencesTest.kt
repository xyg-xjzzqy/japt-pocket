package com.japt.pocket.v2.core.designsystem

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionPreferencesTest {

    @Test
    fun reduceMotionOnlyWhenSystemAnimatorScaleIsZero() {
        assertTrue(isReduceMotionScale(0f))
        assertTrue(isReduceMotionScale(-0f))

        assertFalse(isReduceMotionScale(0.1f))
        assertFalse(isReduceMotionScale(0.5f))
        assertFalse(isReduceMotionScale(1f))
        assertFalse(isReduceMotionScale(2f))
        assertFalse(isReduceMotionScale(Float.NaN))
    }
}
