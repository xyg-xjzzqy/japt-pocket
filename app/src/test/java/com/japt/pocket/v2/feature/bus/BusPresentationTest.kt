package com.japt.pocket.v2.feature.bus

import com.japt.pocket.v2.domain.traffic.BusArrival
import com.japt.pocket.v2.domain.traffic.BusLine
import com.japt.pocket.v2.domain.traffic.BusVehicle
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class BusPresentationTest {
    @Test
    fun arrivalLabel_prefersProvidedMinutesAndNeverFabricatesMissingEta() {
        assertEquals("即将到站", BusPresentation.arrivalLabel(BusArrival(etaMinutes = 0)))
        assertEquals("约2分钟 · 4站", BusPresentation.arrivalLabel(BusArrival(etaMinutes = 2, stopsAway = 4)))
        assertEquals("即将到站", BusPresentation.arrivalLabel(BusArrival(etaSeconds = 30)))
        assertEquals("约1分钟 · 1站", BusPresentation.arrivalLabel(BusArrival(etaSeconds = 56, stopsAway = 1)))
        assertEquals("约2分钟", BusPresentation.arrivalLabel(BusArrival(etaSeconds = 61)))
        assertEquals("2站", BusPresentation.arrivalLabel(BusArrival(stopsAway = 2)))
        assertEquals("即将到站", BusPresentation.arrivalLabel(BusArrival(stopsAway = 0)))
        assertEquals("到站信息待更新", BusPresentation.arrivalLabel(BusArrival()))
    }

    @Test
    fun arrivalLabel_usesAbsoluteArrivalTimeOnlyAsFallbackInShanghaiClock() {
        val zone = ZoneId.of("Asia/Shanghai")
        val epoch = Instant.parse("2026-07-09T16:05:00Z").toEpochMilli()

        assertEquals(
            "预计 00:05 到站 · 2站",
            BusPresentation.arrivalLabel(BusArrival(stopsAway = 2, arrivalAtEpochMs = epoch), zone),
        )
        assertEquals(
            "约3分钟",
            BusPresentation.arrivalLabel(BusArrival(etaMinutes = 3, arrivalAtEpochMs = epoch), zone),
        )
        assertEquals(
            "预计 00:05 到站",
            BusPresentation.arrivalLabel(BusArrival(arrivalAtEpochMs = epoch), zone),
        )
    }

    @Test
    fun distanceAndStationMeta_hideMissingDistance() {
        assertEquals("", BusPresentation.distanceLabel(-1))
        assertEquals("0米", BusPresentation.distanceLabel(0))
        assertEquals("999米", BusPresentation.distanceLabel(999))
        assertEquals("1.0公里", BusPresentation.distanceLabel(1000))
        assertEquals("1.3公里", BusPresentation.distanceLabel(1250))
        assertEquals("3 条线路", BusPresentation.stationMeta(-1, 3))
        assertEquals("88米 · 2 条线路", BusPresentation.stationMeta(88, 2))
    }

    @Test
    fun lineLabels_useOnlyOfficialStatusAndDirection() {
        val line = BusLine("L1", "1路", "总站", "西站", direction = 1, state = 1, status = "运营中")
        assertEquals("开往 西站", BusPresentation.directionLabel(line))
        assertEquals("运营中", BusPresentation.statusLabel(line))
        assertEquals("运营中 · 暂无实时到站", BusPresentation.statusLabel(line.copy(status = "")))
        assertEquals("运营中", BusPresentation.statusLabel(line.copy(status = ""), hasArrivals = true))
        assertEquals("等待发车", BusPresentation.statusLabel(line.copy(status = "等待发车"), hasArrivals = true))
        assertEquals("上行", BusPresentation.directionLabel(line.copy(end = "", direction = 0)))
        assertEquals("下行", BusPresentation.directionLabel(line.copy(end = "", direction = 1)))
        assertEquals("运营状态待确认", BusPresentation.statusLabel(line.copy(status = "", state = -1)))
    }

    @Test
    fun vehicleHeadline_keepsOfficialDetailAndFallsBackToNextStop() {
        assertEquals("下一站西站", BusPresentation.vehicleHeadline(BusVehicle(detail = "下一站西站", nextStopName = "西站")))
        assertEquals("下一站：西站", BusPresentation.vehicleHeadline(BusVehicle(nextStopName = "西站")))
        assertEquals("官方已更新车辆动态", BusPresentation.vehicleHeadline(BusVehicle()))
    }
}
