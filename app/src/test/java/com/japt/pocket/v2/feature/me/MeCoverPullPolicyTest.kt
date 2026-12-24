package com.japt.pocket.v2.feature.me

import org.junit.Assert.assertEquals
import org.junit.Test

class MeCoverPullPolicyTest {

    @Test
    fun `downward drag grows cover with resistance`() {
        val next = nextMeCoverPull(currentPx = 0f, dragPx = 100f, maxPx = 300f)
        assertEquals(42f, next, 0.001f)
    }

    @Test
    fun `cover expansion never passes its limit`() {
        val next = nextMeCoverPull(currentPx = 280f, dragPx = 200f, maxPx = 300f)
        assertEquals(300f, next, 0.001f)
        assertEquals(300f, nextMeCoverPull(next, dragPx = 100f, maxPx = 300f), 0.001f)
    }

    @Test
    fun `upward drag and invalid input leave cover unchanged`() {
        assertEquals(64f, nextMeCoverPull(64f, dragPx = -50f, maxPx = 300f), 0.001f)
        assertEquals(0f, nextMeCoverPull(0f, dragPx = 100f, maxPx = 0f), 0.001f)
        assertEquals(300f, nextMeCoverPull(500f, dragPx = 0f, maxPx = 300f), 0.001f)
    }
}
