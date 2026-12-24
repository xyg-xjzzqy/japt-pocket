package com.japt.pocket.v2.core.designsystem

import com.japt.pocket.v2.data.prefs.NavBarStyle
import com.japt.pocket.v2.data.prefs.navBarStyleOrDefault
import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeNavBarPrefsTest {
    @Test
    fun liquidGlassPreferenceIsRemovedAndLegacyValueMigratesToFloating() {
        assertEquals(
            listOf(NavBarStyle.CLASSIC, NavBarStyle.FLOATING),
            NavBarStyle.entries,
        )
        assertEquals(NavBarStyle.FLOATING, navBarStyleOrDefault("LIQUID_GLASS"))
        assertEquals(NavBarStyle.FLOATING, navBarStyleOrDefault("FLOATING"))
        assertEquals(NavBarStyle.CLASSIC, navBarStyleOrDefault("CLASSIC"))
        assertEquals(NavBarStyle.CLASSIC, navBarStyleOrDefault(null))
        assertEquals(NavBarStyle.CLASSIC, navBarStyleOrDefault("UNKNOWN"))
    }

    @Test
    fun customAccentOnlyChangesAccentRolesAndKeepsTheBaseCanvas() {
        val base = MaterialYouScheme.fromSeed(0xFF315A9A.toInt(), dark = false, variant = SchemeVariant.TONAL_SPOT)
        val accent = MaterialYouScheme.fromSeed(0xFFB34A4A.toInt(), dark = false, variant = SchemeVariant.VIBRANT)
        val themed = applyAccentRoles(base, accent)
        assertEquals(accent.primary, themed.primary)
        assertEquals(accent.primaryContainer, themed.primaryContainer)
        assertEquals(accent.secondary, themed.secondary)
        assertEquals(base.background, themed.background)
        assertEquals(base.surface, themed.surface)
        assertEquals(base.tertiary, themed.tertiary)
        assertEquals(base.error, themed.error)
    }

    @Test
    fun differentVariantsProduceDifferentAccentForSameSeed() {
        val tonal = MaterialYouScheme.fromSeed(0xFFB34A4A.toInt(), dark = false, variant = SchemeVariant.TONAL_SPOT)
        val vibrant = MaterialYouScheme.fromSeed(0xFFB34A4A.toInt(), dark = false, variant = SchemeVariant.VIBRANT)
        assert(tonal.primary != vibrant.primary || tonal.primaryContainer != vibrant.primaryContainer)
    }

    @Test
    fun extendedPalettesHaveDistinctStableSeeds() {
        val builtIns = ThemePreset.entries.filter { it.seedArgb != null }
        assertEquals(builtIns.size, builtIns.map { it.seedArgb }.toSet().size)
        assertEquals("薄荷海盐", ThemePreset.MINT.labelZh)
    }
}
