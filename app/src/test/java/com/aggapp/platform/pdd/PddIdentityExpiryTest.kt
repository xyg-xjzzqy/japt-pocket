package com.aggapp.platform.pdd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PddIdentityExpiryTest {
    private val now = 1_795_000_000_000L

    @Test
    fun expireMills_acceptsEpochMillisecondsEpochSecondsAndRelativeDurations() {
        assertEquals(1_795_000_587_000L, PddAdapter.normalizeIdentityExpiry(1_795_000_587_000L, now))
        assertEquals(1_795_000_587_000L, PddAdapter.normalizeIdentityExpiry(1_795_000_587L, now))
        assertEquals(now + 587_000L, PddAdapter.normalizeIdentityExpiry(587_000L, now))
        assertEquals(now + 587_000L, PddAdapter.normalizeIdentityExpiry(587L, now))
        assertNull(PddAdapter.normalizeIdentityExpiry(null, now))
        assertNull(PddAdapter.normalizeIdentityExpiry(0L, now))
        assertNull(PddAdapter.normalizeIdentityExpiry(-1L, now))
    }

    @Test
    fun pickupText_distinguishesRealCodeFromExpiredHint() {
        val real = PddAdapter.extractPickupText("取件码 152-2-6010")
        assertEquals("152-2-6010", real)
        assertTrue(PddAdapter.isDisplayablePickupCode(real!!))

        val expired = PddAdapter.extractPickupText("取件码已过期，请重新获取")
        assertEquals("已过期，请重新获取", expired)
        assertFalse(PddAdapter.isDisplayablePickupCode(expired!!))
        assertEquals("取件码已过期，请重新获取", PddAdapter.pickupHint(" 取件码已过期，请重新获取 "))
        assertNull(PddAdapter.pickupHint("取件码 152-2-6010"))

        assertFalse(PddAdapter.isDisplayablePickupCode("***"))
        assertFalse(PddAdapter.isDisplayablePickupCode("取件出示单号后五位08186"))
        assertTrue(PddAdapter.isDisplayablePickupCode("A12-3456"))
    }
}
