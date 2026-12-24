package com.japt.pocket.v2.domain.traffic

data class BusCity(
    val id: String,
    val name: String,
    val pinyin: String = "",
    val hot: Boolean = false,
)

data class BusLine(
    val id: String,
    val name: String,
    val start: String,
    val end: String,
    val firstTime: String = "",
    val lastTime: String = "",
    val direction: Int = 0,
    val state: Int = -1,
    val status: String = "",
    val price: String = "",
    val stationCount: Int = 0,
    val intervalMinutes: Int = -1,
) {
    /** 同一线路 ID 可能同时返回上下行，不能只用 id 作为列表身份。 */
    val identity: String = listOf(id, direction.toString())
        .joinToString("|") { "${it.length}:$it" }
}

data class BusStop(
    val order: Int,
    val name: String,
    val id: String = "",
    val lat: Double = 0.0,
    val lng: Double = 0.0,
)

data class BusStation(
    val id: String,
    val name: String,
    val lat: Double = 0.0,
    val lng: Double = 0.0,
    val physicalId: String = "",
    val distanceMeters: Int = -1,
)

data class BusPlaceSearch(
    val stations: List<BusStation> = emptyList(),
    val lines: List<BusLine> = emptyList(),
)

/** One upcoming bus at a station. Negative values mean that the feed did not provide that field. */
data class BusArrival(
    val stopsAway: Int = -1,
    val etaMinutes: Int = -1,
    val etaSeconds: Int = -1,
    val arrivalAtEpochMs: Long? = null,
    val state: Int = 0,
    val vehicleId: String = "",
)

data class BusLineBoard(
    val line: BusLine,
    val arrivals: List<BusArrival> = emptyList(),
    val traffic: String = "",
    val intervalMinutes: Int = -1,
)

data class BusNeighbourhood(
    val station: BusStation,
    val distanceMeters: Int = -1,
    val lines: List<BusLineBoard> = emptyList(),
)

data class BusStationBoard(
    val station: BusStation,
    val lines: List<BusLineBoard> = emptyList(),
    val platformCount: Int = 1,
)

/** A vehicle reported by the official dynamic endpoint; no arrival estimate is invented locally. */
data class BusVehicle(
    val vehicleId: String = "",
    val nextStopOrder: Int = 0,
    val nextStopName: String = "",
    val state: Int = 0,
    val detail: String = "",
    val updatedAt: String = "",
) {
    val identity: String = listOf(vehicleId, nextStopOrder.toString(), nextStopName)
        .joinToString("|") { "${it.length}:$it" }
}

data class BusLineDetail(
    val line: BusLine? = null,
    val stops: List<BusStop> = emptyList(),
    val vehicles: List<BusVehicle> = emptyList(),
    val prediction: String = "",
    val departureNote: String = "",
    val tip: String = "",
    val targetOrder: Int = 0,
    val nearOrder: Int = 0,
    val realTime: Boolean = false,
)

class BusQueryException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class BusCoordinates(val latitude: Double, val longitude: Double)

/** 公交附近的按需定位端口；仅查询附近站点时调用，不落盘。 */
interface BusLocationSource {
    fun hasPermission(): Boolean
    suspend fun currentLocation(): BusCoordinates?
}

/** 车来了公开查询端口。只读；动态数据缺失时不推断车辆到站时间。 */
interface BusQueryGateway {
    suspend fun loadCities(): List<BusCity>
    suspend fun loadLines(cityId: String): List<BusLine>
    suspend fun loadStops(cityId: String, lineId: String): List<BusStop>
    suspend fun searchPlaces(cityId: String, query: String): BusPlaceSearch
    suspend fun loadStationLines(cityId: String, station: BusStation): List<BusLine>
    suspend fun loadNearby(cityId: String, lat: Double, lng: Double): List<BusNeighbourhood> = emptyList()
    suspend fun loadLineDetail(cityId: String, line: BusLine, lat: Double, lng: Double): BusLineDetail? = null
    suspend fun loadStationBoard(cityId: String, station: BusStation): BusStationBoard? = null
}
