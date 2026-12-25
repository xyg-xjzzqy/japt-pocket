package com.japt.pocket.v2.data.backup

import com.japt.pocket.v2.data.countdown.CampusCountdown
import com.japt.pocket.v2.data.countdown.CountdownCategory
import com.japt.pocket.v2.data.countdown.CountdownSnapshot
import com.japt.pocket.v2.data.prefs.NotificationPrefs
import com.japt.pocket.v2.data.prefs.SyncRefreshStrategy
import com.japt.pocket.v2.data.prefs.UiPrefs
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.Semester
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AppBackupCodecTest {

    @Test
    fun `backup encode and decode preserve schedule countdowns and prefs without secrets`() {
        val payload = AppBackupPayload(
            schemaVersion = AppBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAtMillis = 1_700_000_000_000L,
            semesters = listOf(
                Semester(id = 1L, name = "2026-2027", term = 1, startDate = "2026-09-07", totalWeeks = 18, isActive = true),
            ),
            courses = listOf(
                Course(
                    id = 10L,
                    name = "高等数学",
                    teacher = "张老师",
                    room = "3-201",
                    campus = "主校区",
                    day = 1,
                    sections = listOf(1, 2),
                    weeks = setOf(1, 2, 3),
                    semesterId = 1L,
                    source = "zf",
                ),
            ),
            countdowns = CountdownSnapshot(
                items = listOf(
                    CampusCountdown(
                        id = "c1",
                        title = "高等数学期末",
                        category = CountdownCategory.EXAM,
                        date = "2027-01-08",
                        time = "09:00-11:00",
                        location = "教学楼 201",
                        sourceKey = "srv_math_1",
                        userModified = true,
                    ),
                ),
            ),
            uiSettings = AppBackupCodec.fromUiPrefs(
                UiPrefs(
                    screenPrivacyEnabled = true,
                    parcelModuleEnabled = false,
                    syncRefreshStrategy = SyncRefreshStrategy.WIFI_ONLY_AUTO,
                ),
            ),
            notificationSettings = AppBackupCodec.fromNotificationPrefs(
                NotificationPrefs(
                    quietHoursEnabled = true,
                    quietStartMinutes = 22 * 60 + 30,
                    quietEndMinutes = 7 * 60 + 30,
                    lowElectricityThresholdKwh = 15,
                    backgroundPollIntervalMinutes = 120,
                    backgroundPollWifiOnly = false,
                    pinnedItemIds = setOf("exam_c1"),
                ),
            ),
        )

        val encoded = AppBackupCodec.encode(payload)
        assertFalse(encoded.contains("password", ignoreCase = true))
        assertFalse(encoded.contains("cookie", ignoreCase = true))
        assertFalse(encoded.contains("casTgt", ignoreCase = true))

        val decoded = AppBackupCodec.decode(encoded)
        assertEquals(1, decoded.semesters.size)
        assertEquals("高等数学", decoded.courses.single().name)
        assertEquals("高等数学期末", decoded.countdowns.items.single().title)
        assertTrue(decoded.countdowns.items.single().userModified)
        assertTrue(decoded.uiSettings.screenPrivacyEnabled)
        assertFalse(decoded.uiSettings.parcelModuleEnabled)
        assertEquals(SyncRefreshStrategy.WIFI_ONLY_AUTO.name, decoded.uiSettings.syncRefreshStrategy)
        assertEquals(listOf("exam_c1"), decoded.notificationSettings.pinnedItemIds)
        assertEquals(15, decoded.notificationSettings.lowElectricityThresholdKwh)
        assertEquals(120, decoded.notificationSettings.backgroundPollIntervalMinutes)
        assertFalse(decoded.notificationSettings.backgroundPollWifiOnly)
    }

    @Test
    fun `decode rejects empty, malformed, and unsupported schema versions`() {
        assertThrows(IllegalStateException::class.java) { AppBackupCodec.decode("   ") }
        assertThrows(IllegalStateException::class.java) { AppBackupCodec.decode("{not-valid") }
        assertThrows(IllegalStateException::class.java) {
            AppBackupCodec.decode("""{"schemaVersion":99}""")
        }
    }
}
