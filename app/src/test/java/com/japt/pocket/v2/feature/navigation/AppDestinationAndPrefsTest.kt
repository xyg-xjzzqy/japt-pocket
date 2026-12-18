package com.japt.pocket.v2.feature.navigation

import com.japt.pocket.v2.core.designsystem.SchemeVariant
import com.japt.pocket.v2.data.notice.NOTICE_CHANNEL_ALL
import com.japt.pocket.v2.data.prefs.BlockBorder
import com.japt.pocket.v2.data.prefs.CourseColorMode
import com.japt.pocket.v2.data.prefs.CourseTextMode
import com.japt.pocket.v2.data.prefs.DarkMode
import com.japt.pocket.v2.data.prefs.GridDensity
import com.japt.pocket.v2.data.prefs.LabeledEnum
import com.japt.pocket.v2.data.prefs.ScheduleViewMode
import com.japt.pocket.v2.data.prefs.StartTabPref
import com.japt.pocket.v2.data.prefs.ThemePreset
import com.japt.pocket.v2.domain.auth.AuthKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppDestinationAndPrefsTest {

    @Test
    fun loginDestinationRoutesMatchAuthKind() {
        assertEquals(AppDestination.CasLogin, AppDestination.loginFor(AuthKind.CAS))
        assertEquals(AppDestination.ZfLogin, AppDestination.loginFor(AuthKind.ZF))
    }

    @Test
    fun topLevelTabsAreFourTabsInOrder() {
        assertEquals(
            listOf(AppDestination.Home, AppDestination.Schedule, AppDestination.Tools, AppDestination.Me),
            TopLevelTab.entries.map { it.destination },
        )
    }

    @Test
    fun allUiEnumsProvideNonBlankChineseLabels() {
        val groups: List<List<LabeledEnum>> = listOf(
            ThemePreset.entries,
            SchemeVariant.entries,
            DarkMode.entries,
            StartTabPref.entries,
            ScheduleViewMode.entries,
            GridDensity.entries,
            CourseTextMode.entries,
            CourseColorMode.entries,
            BlockBorder.entries,
        )
        groups.flatten().forEach { item ->
            assertTrue("Label blank for $item", item.labelZh.isNotBlank())
        }
    }

    @Test
    fun pureNativeParameterizedRoutesCarryDefaultsAndArgs() {
        assertEquals(NOTICE_CHANNEL_ALL, AppDestination.Notice().initialChannelId)
        assertEquals("jyxxw_zpxx", AppDestination.Notice("jyxxw_zpxx").initialChannelId)
        assertEquals(0, AppDestination.Leave().initialTab)
        assertEquals(1, AppDestination.Leave(initialTab = 1).initialTab)
    }
}
