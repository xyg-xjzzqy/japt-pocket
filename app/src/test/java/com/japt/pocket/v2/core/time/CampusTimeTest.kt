package com.japt.pocket.v2.core.time

import com.japt.pocket.v2.feature.home.HomeBannerPeriod
import com.japt.pocket.v2.feature.home.HomeTimeTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class CampusTimeTest {
    @Test
    fun utcLateEveningIsNextCampusDayAndSelectedThemeUsesCampusClock() {
        val instant = Instant.parse("2026-03-01T17:30:00Z")
        val utcClock = Clock.fixed(instant, ZoneOffset.UTC)

        assertEquals("2026-03-02", CampusTime.today(utcClock).toString())
        assertEquals("2026-03-02", CampusTime.todayAt(instant.toEpochMilli()).toString())
        assertEquals("01:30", CampusTime.localTimeAt(instant.toEpochMilli()).toString())
        assertEquals(HomeBannerPeriod.NIGHT, HomeTimeTheme.at(instant.toEpochMilli()).period)
    }
}
