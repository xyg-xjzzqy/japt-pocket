package com.japt.pocket.v2.core.designsystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class MaterialYouSchemeTest {

    @Test
    fun lightAndDarkSchemesDifferForSameSeed() {
        val seed = 0xFF1A73E8.toInt()
        val light = MaterialYouScheme.fromSeed(seed, dark = false, variant = SchemeVariant.EXPRESSIVE)
        val dark = MaterialYouScheme.fromSeed(seed, dark = true, variant = SchemeVariant.EXPRESSIVE)
        assertNotEquals(light.background, dark.background)
        assertNotEquals(light.surfaceContainer, dark.surfaceContainer)
    }

    @Test
    fun expressiveAndTonalSpotProduceValidSchemes() {
        val seed = 0xFF00838F.toInt()
        val expressive = MaterialYouScheme.fromSeed(seed, dark = false, variant = SchemeVariant.EXPRESSIVE)
        val tonal = MaterialYouScheme.fromSeed(seed, dark = false, variant = SchemeVariant.TONAL_SPOT)
        assertNotEquals(expressive.tertiary, tonal.tertiary)
    }

    @Test
    fun relativeTimeFormatsAgesCleanly() {
        val now = 1_700_000_000_000L
        assertEquals("尚未同步", RelativeTime.formatAge(0L, now))
        assertEquals("刚刚更新", RelativeTime.formatAge(now - 30_000L, now))
        assertEquals("5 分钟前", RelativeTime.formatAge(now - 5 * 60_000L, now))
        assertEquals("2 小时前", RelativeTime.formatAge(now - 2 * 3_600_000L, now))
        assertEquals("3 天前", RelativeTime.formatAge(now - 3 * 86_400_000L, now))
    }
}
