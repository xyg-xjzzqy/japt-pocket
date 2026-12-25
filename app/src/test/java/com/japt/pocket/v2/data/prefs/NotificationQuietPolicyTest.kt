package com.japt.pocket.v2.data.prefs

import com.japt.pocket.v2.core.navigation.AppDestination
import com.japt.pocket.v2.core.navigation.NotificationRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

class NotificationQuietPolicyTest {

    @Test
    fun `midnight wrap quiet hours suppress overnight and resume at end minute`() {
        val start = 23 * 60
        val end = 7 * 60
        assertFalse(NotificationQuietPolicy.isQuietAt(22 * 60 + 59, true, start, end))
        assertTrue(NotificationQuietPolicy.isQuietAt(23 * 60, true, start, end))
        assertTrue(NotificationQuietPolicy.isQuietAt(2 * 60 + 15, true, start, end))
        assertTrue(NotificationQuietPolicy.isQuietAt(6 * 60 + 59, true, start, end))
        assertFalse(NotificationQuietPolicy.isQuietAt(7 * 60, true, start, end))
        assertFalse(NotificationQuietPolicy.isQuietAt(12 * 60, true, start, end))
    }

    @Test
    fun `same day quiet hours suppress only inside half-open window`() {
        val start = 12 * 60 + 30
        val end = 14 * 60
        assertFalse(NotificationQuietPolicy.isQuietAt(12 * 60 + 29, true, start, end))
        assertTrue(NotificationQuietPolicy.isQuietAt(12 * 60 + 30, true, start, end))
        assertTrue(NotificationQuietPolicy.isQuietAt(13 * 60 + 59, true, start, end))
        assertFalse(NotificationQuietPolicy.isQuietAt(14 * 60, true, start, end))
    }

    @Test
    fun `disabled quiet hours or equal bounds never block delivery`() {
        assertFalse(NotificationQuietPolicy.isQuietAt(23 * 60 + 30, false, 23 * 60, 7 * 60))
        assertFalse(NotificationQuietPolicy.isQuietAt(12 * 60, true, 12 * 60, 12 * 60))
    }

    @Test
    fun `shouldDeliver enforces both category switch and quiet hours`() {
        val prefs = NotificationPrefs(
            classEnabled = true,
            promoEnabled = false,
            quietHoursEnabled = true,
            quietStartMinutes = 23 * 60,
            quietEndMinutes = 7 * 60,
        )
        assertTrue(NotificationQuietPolicy.shouldDeliver(prefs, NotificationCategory.CLASS, LocalTime.of(8, 20)))
        assertFalse(NotificationQuietPolicy.shouldDeliver(prefs, NotificationCategory.CLASS, LocalTime.of(23, 15)))
        assertFalse(NotificationQuietPolicy.shouldDeliver(prefs, NotificationCategory.PROMO, LocalTime.of(10, 0)))
    }

    @Test
    fun `notification deep link routes resolve to exact destinations`() {
        assertEquals(AppDestination.Schedule, NotificationRoute.resolve(NotificationRoute.SCHEDULE))
        assertEquals(AppDestination.Countdown, NotificationRoute.resolve(NotificationRoute.COUNTDOWN))
        assertEquals(AppDestination.MessageCenter, NotificationRoute.resolve(NotificationRoute.MESSAGE_CENTER))
        assertEquals(AppDestination.Parcel, NotificationRoute.resolve(NotificationRoute.PARCEL))
        assertEquals(AppDestination.Electricity, NotificationRoute.resolve(NotificationRoute.ELECTRICITY))
        assertEquals(AppDestination.CampusCode, NotificationRoute.resolve(NotificationRoute.CAMPUS_CODE))
        assertEquals(AppDestination.NotificationSettings, NotificationRoute.resolve(NotificationRoute.NOTIFICATION_SETTINGS))
        assertNull(NotificationRoute.resolve(""))
        assertNull(NotificationRoute.resolve("unknown_route"))
    }

    @Test
    fun `background poll defaults to 60 minutes wifi-only and normalizes unsupported intervals`() {
        val defaults = NotificationPrefs()
        assertEquals(60, defaults.backgroundPollIntervalMinutes)
        assertTrue(defaults.backgroundPollWifiOnly)
        assertEquals(30, NotificationPrefs.normalizePollIntervalMinutes(30))
        assertEquals(60, NotificationPrefs.normalizePollIntervalMinutes(60))
        assertEquals(120, NotificationPrefs.normalizePollIntervalMinutes(120))
        assertEquals(60, NotificationPrefs.normalizePollIntervalMinutes(15))
        assertEquals(60, NotificationPrefs.normalizePollIntervalMinutes(-1))
    }
}
