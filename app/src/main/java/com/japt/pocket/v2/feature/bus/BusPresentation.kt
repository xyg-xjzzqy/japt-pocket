package com.japt.pocket.v2.feature.bus

import com.japt.pocket.v2.domain.traffic.BusArrival
import com.japt.pocket.v2.domain.traffic.BusLine
import com.japt.pocket.v2.domain.traffic.BusVehicle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil

/** 公交信息仅做展示格式化，不补造官方未提供的 ETA。 */
internal object BusPresentation {
    private val clockFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

    fun arrivalLabel(arrival: BusArrival, zoneId: ZoneId = ZoneId.systemDefault()): String {
        val eta = when {
            arrival.etaMinutes == 0 -> "即将到站"
            arrival.etaMinutes > 0 -> "约${arrival.etaMinutes}分钟"
            arrival.etaSeconds in 0..30 -> "即将到站"
            arrival.etaSeconds > 30 -> "约${ceil(arrival.etaSeconds / 60.0).toInt()}分钟"
            arrival.stopsAway == 0 -> "即将到站"
            else -> ""
        }
        val estimatedClock = if (eta.isEmpty()) {
            arrival.arrivalAtEpochMs?.let { epochMillis ->
                val time = Instant.ofEpochMilli(epochMillis).atZone(zoneId).format(clockFormatter)
                "预计 $time 到站"
            }.orEmpty()
        } else {
            ""
        }
        val stops = if (arrival.stopsAway > 0) "${arrival.stopsAway}站" else ""
        return listOf(eta.ifEmpty { estimatedClock }, stops)
            .filter { it.isNotEmpty() }.joinToString(" · ").ifBlank { "到站信息待更新" }
    }

    fun distanceLabel(meters: Int): String = when {
        meters < 0 -> ""
        meters < 1000 -> "${meters}米"
        else -> String.format(Locale.US, "%.1f公里", meters / 1000.0)
    }

    fun directionLabel(line: BusLine): String = when {
        line.end.isNotBlank() -> "开往 ${line.end}"
        line.direction == 0 -> "上行"
        else -> "下行"
    }

    fun statusLabel(line: BusLine, hasArrivals: Boolean = false): String = when {
        line.status.isNotBlank() -> line.status
        line.state < 0 && !hasArrivals -> "运营状态待确认"
        hasArrivals -> "运营中"
        line.state >= 0 -> "运营中 · 暂无实时到站"
        else -> "运营状态待确认"
    }

    fun vehicleHeadline(vehicle: BusVehicle): String = vehicle.detail.ifBlank {
        if (vehicle.nextStopName.isNotBlank()) "下一站：${vehicle.nextStopName}" else "官方已更新车辆动态"
    }

    fun stationMeta(distanceMeters: Int, lines: Int): String = listOf(
        distanceLabel(distanceMeters),
        if (lines > 0) "$lines 条线路" else "",
    ).filter { it.isNotEmpty() }.joinToString(" · ").ifBlank { "$lines 条线路" }
}
