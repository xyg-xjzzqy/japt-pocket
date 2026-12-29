package com.japt.pocket.v2.data.bus

import com.japt.pocket.v2.core.network.WebHttp
import com.japt.pocket.v2.domain.traffic.BusCity
import com.japt.pocket.v2.domain.traffic.BusLine
import com.japt.pocket.v2.domain.traffic.BusLineDetail
import com.japt.pocket.v2.domain.traffic.BusNeighbourhood
import com.japt.pocket.v2.domain.traffic.BusPlaceSearch
import com.japt.pocket.v2.domain.traffic.BusQueryException
import com.japt.pocket.v2.domain.traffic.BusQueryGateway
import com.japt.pocket.v2.domain.traffic.BusStation
import com.japt.pocket.v2.domain.traffic.BusStationBoard
import com.japt.pocket.v2.domain.traffic.BusStop
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Public, read-only bus city/line/stop queries; no account, cookies, location, or write actions. */
@Singleton
class BusRepository @Inject constructor(
    @WebHttp private val client: OkHttpClient,
) : BusQueryGateway {
    private val anonymousId = "browser_${UUID.randomUUID().toString().replace("-", "").take(20)}"

    override suspend fun loadCities(): List<BusCity> = request(
        path = "/cdatasource/citylist",
        params = mapOf("type" to "all", "s" to "android", "v" to "3.80.0", "src" to "webapp_default"),
        allowDirect = true,
    ) { BusParser.cities(it) }

    override suspend fun loadLines(cityId: String): List<BusLine> = request(
        path = "/api/bus/cityLineList", params = appParams(cityId),
    ) { BusParser.lines(it) }

    override suspend fun loadStops(cityId: String, lineId: String): List<BusStop> = request(
        path = "/api/bus/line!lineRoute.action", params = appParams(cityId) + ("lineId" to lineId),
    ) { BusParser.stops(it) }

    override suspend fun searchPlaces(cityId: String, query: String): BusPlaceSearch = request(
        path = "/api/bus/query!encryptedNSearch.action",
        params = h5Params(cityId) + ("key" to query),
    ) { BusParser.placeSearch(it) }

    override suspend fun loadStationLines(cityId: String, station: BusStation): List<BusLine> {
        if (!hasValidCoordinates(station.lat, station.lng)) {
            throw BusQueryException("该站点缺少有效坐标，暂无法查询途经线路")
        }
        return request(path = "/api/bus/stop!nearlines.action", params = nearbyParams(cityId, station.lat, station.lng)) {
            BusParser.stationLines(it, station.id)
        }
    }

    private fun hasValidCoordinates(lat: Double, lng: Double): Boolean =
        lat.isFinite() && lng.isFinite() &&
            lat in -90.0..90.0 && lng in -180.0..180.0 &&
            !(lat == 0.0 && lng == 0.0)

    override suspend fun loadNearby(cityId: String, lat: Double, lng: Double): List<BusNeighbourhood> = coroutineScope {
        val stationsTask = async {
            try {
                request(path = "/api/bus/stop!nearPhysicalStns.action", params = nearbyParams(cityId, lat, lng)) {
                    BusParser.nearbyStations(it)
                }
            } catch (_: BusQueryException) {
                emptyList()
            }
        }
        val groupsTask = async {
            request(path = "/api/bus/stop!nearlines.action", params = nearbyParams(cityId, lat, lng)) {
                BusParser.neighbourhoods(it)
            }
        }
        val groups = groupsTask.await()
        val stations = stationsTask.await()
        groups.map { group ->
            val nearest = stations.filter { it.id == group.station.id }
                .minByOrNull { it.distanceMeters.takeIf { distance -> distance >= 0 } ?: Int.MAX_VALUE }
            val mergedStation = if (nearest == null) group.station else group.station.copy(
                lat = nearest.lat.takeIf { it != 0.0 } ?: group.station.lat,
                lng = nearest.lng.takeIf { it != 0.0 } ?: group.station.lng,
                physicalId = nearest.physicalId,
                distanceMeters = nearest.distanceMeters,
            )
            group.copy(station = mergedStation)
        }.sortedWith(compareBy<BusNeighbourhood> {
            it.station.distanceMeters.takeIf { distance -> distance >= 0 } ?: Int.MAX_VALUE
        }.thenByDescending { it.lines.size })
    }

    override suspend fun loadLineDetail(cityId: String, line: BusLine, lat: Double, lng: Double): BusLineDetail? {
        val static = request(
            path = "/api/bus/line!encryptedLineDetail.action",
            params = lineDetailParams(cityId, line, lat, lng),
        ) { BusParser.lineDetail(it) }?.takeUnless { it.line == null && it.stops.isEmpty() && it.vehicles.isEmpty() }
            ?: return null
        if (static.vehicles.isNotEmpty()) return static
        val dynamic = try {
            request(
                path = "/api/bus/line!timeTable.action",
                params = appParams(cityId, lat, lng) + mapOf(
                    "lineId" to line.id,
                    "lineName" to line.name,
                    "direction" to line.direction.toString(),
                    "targetOrder" to "0",
                ),
            ) { BusParser.dynamicLine(it) }
        } catch (e: BusQueryException) {
            null
        }
        return BusParser.mergeDynamic(static, dynamic)
    }

    override suspend fun loadStationBoard(cityId: String, station: BusStation): BusStationBoard? {
        if (station.physicalId.isNotBlank()) {
            val board = request(
                path = "/api/bus/stop!encryptedPhyStnDetail.action",
                params = h5Params(cityId, station.lat, station.lng) + mapOf(
                    "physicalStId" to station.physicalId,
                    "stnName" to station.name,
                ),
            ) { BusParser.stationBoard(it, station) }
            if (board != null) return board
        }
        val nearby = request(
            path = "/api/bus/stop!nearlines.action",
            params = nearbyParams(cityId, station.lat, station.lng),
        ) { BusParser.neighbourhoods(it) }
        val group = nearby.firstOrNull { it.station.id == station.id } ?: return null
        return BusStationBoard(station = station.copy(lat = group.station.lat, lng = group.station.lng), lines = group.lines)
    }

    private fun nearbyParams(cityId: String, lat: Double, lng: Double): Map<String, String> =
        appParams(cityId, lat, lng) + mapOf(
            "geo_lat" to lat.toString(), "geo_lng" to lng.toString(),
            "gpstype" to "wgs", "cityState" to "2",
        )

    private fun lineDetailParams(cityId: String, line: BusLine, lat: Double, lng: Double): Map<String, String> {
        // 与官方 H5 的公开签名参数顺序一致；空值不参与签名。
        val signed = linkedMapOf(
            "lineId" to line.id,
            "lineName" to line.name,
            "direction" to line.direction.coerceAtLeast(0).toString(),
            "stationName" to "",
            "nextStationName" to "",
            "lineNo" to line.name,
            "targetOrder" to "0",
        )
        val signText = signed.entries.filter { it.value.isNotEmpty() }.joinToString("&") { "${it.key}=${it.value}" }
        val sign = MessageDigest.getInstance("MD5")
            .digest((signText + "qwihrnbtmj").toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        return h5Params(cityId, lat, lng) + signed + ("cryptoSign" to sign)
    }

    private fun appParams(cityId: String, lat: Double = 0.0, lng: Double = 0.0) = mapOf(
        "s" to "android", "v" to "7.6.8", "vc" to "436", "src" to "android", "sign" to "1",
        "userId" to anonymousId, "h5Id" to anonymousId, "cityId" to cityId,
        "geo_lat" to lat.toString(), "geo_lng" to lng.toString(),
        "lat" to lat.toString(), "lng" to lng.toString(), "gpstype" to "wgs",
    )

    private fun h5Params(cityId: String, lat: Double = 0.0, lng: Double = 0.0) = mapOf(
        "s" to "h5", "v" to "9.1.2", "vc" to "1", "src" to "wechat_shaoguan", "sign" to "1",
        "userId" to anonymousId, "h5Id" to anonymousId, "cityId" to cityId,
        "geo_lat" to lat.toString(), "geo_lng" to lng.toString(),
        "lat" to lat.toString(), "lng" to lng.toString(), "gpstype" to "wgs",
    )

    private suspend fun <T> request(
        path: String,
        params: Map<String, String>,
        allowDirect: Boolean = false,
        parse: (String) -> T,
    ): T {
        val base = "https://web.chelaile.net.cn$path".toHttpUrlOrNull()
            ?: throw BusQueryException("公交查询地址无效")
        val url = base.newBuilder().apply { params.forEach { (key, value) -> addQueryParameter(key, value) } }.build()
        val request = Request.Builder().url(url)
            .header("Accept", "application/json, text/plain, */*")
            .header("Referer", "https://web.chelaile.net.cn/")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
            .get().build()
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            BusQueryException("连接公交查询服务失败，请稍后重试", e),
                        )
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        if (!continuation.isActive) return
                        try {
                            if (!response.isSuccessful) {
                                throw BusQueryException("公交服务暂不可用（HTTP ${response.code}）")
                            }
                            val body = response.body?.string().orEmpty()
                            if (body.isBlank()) throw BusQueryException("公交服务返回空数据")
                            val parsed = parse(body)
                            if (continuation.isActive) continuation.resume(parsed)
                        } catch (e: Exception) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(
                                    if (e is BusQueryException) e
                                    else if (e is IOException) BusQueryException("连接公交查询服务失败，请稍后重试", e)
                                    else e,
                                )
                            }
                        }
                    }
                }
            })
        }
    }
}
