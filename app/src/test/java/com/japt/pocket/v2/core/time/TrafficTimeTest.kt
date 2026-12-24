package com.japt.pocket.v2.core.time

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class TrafficTimeTest {
    @Test
    fun businessDateAndDayBoundaryStayInShanghaiAcrossUtcMidnight() {
        val lateUtc = Instant.parse("2026-07-09T17:30:00Z")
        val utcClock = Clock.fixed(lateUtc, ZoneOffset.UTC)

        assertEquals(LocalDate.of(2026, 7, 10), TrafficTime.today(utcClock))
        assertEquals(
            Instant.parse("2026-07-09T16:00:00Z").toEpochMilli(),
            TrafficTime.startOfDayMillis(LocalDate.of(2026, 7, 10)),
        )
        assertEquals(LocalDate.of(2026, 7, 10), TrafficTime.dateAt(lateUtc.toEpochMilli()))
        assertEquals(LocalDate.of(2026, 7, 9), TrafficTime.dateAt(lateUtc.toEpochMilli() - 7_200_000))
    }
}
