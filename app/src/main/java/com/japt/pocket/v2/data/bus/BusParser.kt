package com.japt.pocket.v2.data.bus

import com.japt.pocket.v2.domain.traffic.BusCity
import com.japt.pocket.v2.domain.traffic.BusArrival
import com.japt.pocket.v2.domain.traffic.BusLine
import com.japt.pocket.v2.domain.traffic.BusLineBoard
import com.japt.pocket.v2.domain.traffic.BusLineDetail
import com.japt.pocket.v2.domain.traffic.BusNeighbourhood
import com.japt.pocket.v2.domain.traffic.BusPlaceSearch
import com.japt.pocket.v2.domain.traffic.BusQueryException
import com.japt.pocket.v2.domain.traffic.BusStation
import com.japt.pocket.v2.domain.traffic.BusStationBoard
import com.japt.pocket.v2.domain.traffic.BusStop
import com.japt.pocket.v2.domain.traffic.BusVehicle

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

internal object BusParser {
    // 车来了 H5 公开搜索接口返回内容的传输编码密钥，仅用于读取公开查询结果。
    private const val SEARCH_AES_KEY = "422556651C7F7B2B5C266EED06068230"

    fun cities(raw: String): List<BusCity> {
        val data = parseData(raw, allowDirect = true)
        val values = data.optJSONArray("allRealtimeCity") ?: JSONArray()
        return values.objects().mapNotNull { obj ->
            val id = obj.optString("cityId").trim()
            val name = obj.optString("cityName").trim()
            if (id.isEmpty() || name.isEmpty()) null else BusCity(
                id = id,
                name = name,
                pinyin = obj.optString("pinyin"),
                hot = obj.optInt("hot", 0) == 1,
            )
        }.distinctBy { it.id }.sortedWith(compareByDescending<BusCity> { it.hot }.thenBy { it.name })
    }

    fun lines(raw: String): List<BusLine> {
        val values = parseData(raw).optJSONObject("allLines")?.optJSONArray("all") ?: JSONArray()
        return values.objects().mapNotNull { obj ->
            val id = obj.optString("lineId").trim()
            val name = obj.optString("lineName").ifBlank { obj.optString("name") }.trim()
            if (id.isEmpty() || name.isEmpty()) null else BusLine(
                id = id,
                name = name,
                start = obj.optString("startStopName").ifBlank { obj.optString("startSn") },
                end = obj.optString("endStopName").ifBlank { obj.optString("endSn") },
                firstTime = obj.optString("firstTime"),
                lastTime = obj.optString("lastTime"),
                direction = obj.optInt("direction", 0),
            )
        }.distinctBy { it.identity }
    }

    fun stops(raw: String): List<BusStop> {
        val values = parseData(raw).optJSONArray("stations") ?: JSONArray()
        return values.objects().mapNotNull { obj ->
            val order = obj.optInt("order", 0)
            val name = obj.optString("sn").trim()
            if (order <= 0 || name.isEmpty()) null else BusStop(
                order = order,
                name = name,
                id = obj.optString("sId").trim(),
                lat = obj.optDouble("lat", 0.0).takeUnless { it.isNaN() } ?: 0.0,
                lng = obj.optDouble("lng", 0.0).takeUnless { it.isNaN() } ?: 0.0,
            )
        }.distinctBy { it.order }.sortedBy { it.order }
    }

    fun placeSearch(raw: String): BusPlaceSearch {
        val data = parseOptionalData(raw, allowEmpty = true) ?: return BusPlaceSearch()
        val encrypted = data.optString("encryptResult").trim()
        val payload = if (encrypted.isEmpty()) data else try {
            JSONObject(decryptSearchPayload(encrypted))
        } catch (e: BusQueryException) {
            throw e
        } catch (e: Exception) {
            throw BusQueryException("公交站点搜索数据无法解析", e)
        }
        val result = payload.optJSONObject("result") ?: payload
        val lines = result.optJSONArray("lines").orEmptyObjects().mapNotNull { obj ->
            val id = obj.optString("lineId").trim()
            val name = obj.optString("name").ifBlank { obj.optString("lineNo") }
                .ifBlank { obj.optString("lineName") }.trim()
            if (id.isEmpty() || name.isEmpty()) null else BusLine(
                id = id,
                name = name,
                start = obj.optString("startSn").ifBlank { obj.optString("startStopName") },
                end = obj.optString("endSn").ifBlank { obj.optString("endStopName") },
                firstTime = obj.optString("firstTime"),
                lastTime = obj.optString("lastTime"),
                direction = obj.optInt("direction", 0),
            )
        }.distinctBy { it.identity }
        val stations = result.optJSONArray("stations").orEmptyObjects().mapNotNull { obj ->
            val id = obj.optString("sId").trim()
            val name = obj.optString("sn").trim()
            if (id.isEmpty() || name.isEmpty()) null else BusStation(
                id = id,
                name = name,
                lat = obj.optDouble("lat", 0.0).takeUnless { it.isNaN() } ?: 0.0,
                lng = obj.optDouble("lng", 0.0).takeUnless { it.isNaN() } ?: 0.0,
            )
        }.distinctBy { it.id }
        return BusPlaceSearch(stations = stations, lines = lines)
    }

    fun stationLines(raw: String, stationId: String): List<BusLine> {
        val groups = parseData(raw).optJSONArray("nearLines").orEmptyObjects()
        val group = groups.firstOrNull { it.optString("sId").trim() == stationId } ?: return emptyList()
        val values = group.optJSONArray("lines") ?: JSONArray()
        return values.objects().mapNotNull(::lineBoard).map { it.line }.distinctBy { it.identity }
    }

    /** 官方附近线路：按物理站聚合，并保留每条线路的双向与到站预告。 */
    fun neighbourhoods(raw: String, nowMillis: Long = System.currentTimeMillis()): List<BusNeighbourhood> {
        val groups = parseData(raw).optJSONArray("nearLines").orEmptyObjects()
        return groups.mapNotNull { group ->
            val id = group.optString("sId").trim()
            val name = group.optString("sn").trim()
            if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
            val station = BusStation(
                id = id,
                name = name,
                lat = group.optDouble("lat", 0.0).finiteOrZero(),
                lng = group.optDouble("lng", 0.0).finiteOrZero(),
            )
            BusNeighbourhood(
                station = station,
                lines = distinctBoards(group.optJSONArray("lines").orEmptyObjects().mapNotNull { lineBoard(it, nowMillis) }),
            )
        }.distinctBy { it.station.id }
    }

    /** 附近物理站台（同一站可能有两个站台和不同距离）。 */
    fun nearbyStations(raw: String): List<BusStation> {
        val values = parseData(raw).optJSONArray("nearStations").orEmptyObjects()
        return values.mapNotNull { obj ->
            val id = obj.optString("sId").trim()
            val name = obj.optString("sn").trim()
            val physicalId = obj.optString("physicalStId").trim()
            if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
            BusStation(
                id = id,
                name = name,
                lat = obj.optDouble("lat", 0.0).finiteOrZero(),
                lng = obj.optDouble("lng", 0.0).finiteOrZero(),
                physicalId = physicalId,
                distanceMeters = obj.optInt("distance", -1).takeIf { it >= 0 } ?: -1,
            )
        }.distinctBy { it.physicalId.ifBlank { it.id } }
    }

    /** 官方加密线路详情（静态站点、票价、方向、运营状态）。 */
    fun lineDetail(raw: String): BusLineDetail? {
        val payload = decodedPayload(raw, "公交线路详情无法解析") ?: return null
        return parseLineDetail(payload)
    }

    /** App 端动态补全；只有官方给出车辆/状态时才返回对应字段。 */
    fun dynamicLine(raw: String): BusLineDetail? {
        val payload = parseOptionalData(raw, allowEmpty = true) ?: return null
        val vehicles = parseVehicles(payload.optJSONArray("buses").orEmptyObjects())
        val line = payload.optJSONObject("line")?.let(::detailLine)
        if (line == null && vehicles.isEmpty()) return null
        return BusLineDetail(
            line = line,
            vehicles = vehicles,
            prediction = text(payload, "predictionText"),
            departureNote = text(payload, "depDesc"),
            targetOrder = payload.optInt("targetOrder", 0).coerceAtLeast(0),
            nearOrder = payload.optInt("nearStnOrder", 0).coerceAtLeast(0),
            realTime = payload.optBoolean("realData", false),
        )
    }

    fun mergeDynamic(static: BusLineDetail, dynamic: BusLineDetail?): BusLineDetail {
        if (dynamic == null) return static
        val incoming = dynamic.line
        val mergedLine = static.line?.let { current ->
            incoming?.let { fresh ->
                current.copy(
                    state = fresh.state.takeIf { it >= 0 } ?: current.state,
                    status = fresh.status.ifBlank { current.status },
                    price = current.price.ifBlank { fresh.price },
                    stationCount = current.stationCount.takeIf { it > 0 } ?: fresh.stationCount,
                    intervalMinutes = current.intervalMinutes.takeIf { it >= 0 } ?: fresh.intervalMinutes,
                    firstTime = current.firstTime.ifBlank { fresh.firstTime },
                    lastTime = current.lastTime.ifBlank { fresh.lastTime },
                    start = current.start.ifBlank { fresh.start },
                    end = current.end.ifBlank { fresh.end },
                )
            } ?: current
        } ?: incoming
        return static.copy(
            line = mergedLine,
            vehicles = static.vehicles.ifEmpty { dynamic.vehicles },
            prediction = static.prediction.ifBlank { dynamic.prediction },
            departureNote = dynamic.departureNote.ifBlank { static.departureNote },
            tip = static.tip.ifBlank { dynamic.tip },
            targetOrder = dynamic.targetOrder.takeIf { it > 0 } ?: static.targetOrder,
            nearOrder = dynamic.nearOrder.takeIf { it > 0 } ?: static.nearOrder,
            realTime = static.realTime || dynamic.realTime,
        )
    }

    /** 官方加密站牌：同站多站台时合并，优先采用带实时到站预告的那一行。 */
    fun stationBoard(
        raw: String,
        station: BusStation,
        nowMillis: Long = System.currentTimeMillis(),
    ): BusStationBoard? {
        val payload = decodedPayload(raw, "公交站牌数据无法解析") ?: return null
        val entries = payload.optJSONArray("stationList").orEmptyObjects().filter { entry ->
            val id = entry.optString("sId").trim()
            val physical = entry.optString("physicalStId").trim()
            if (station.physicalId.isNotBlank()) physical == station.physicalId else id == station.id
        }
        if (entries.isEmpty()) return null
        val boards = entries.flatMap { it.optJSONArray("lines").orEmptyObjects() }
            .mapNotNull { lineBoard(it, nowMillis) }
            .groupBy { it.line.identity }
            .values
            .map { candidates -> candidates.maxByOrNull { it.arrivals.size } ?: candidates.first() }
        val first = entries.first()
        val resolved = station.copy(
            lat = first.optDouble("lat", station.lat).finiteOrZero().takeIf { it != 0.0 } ?: station.lat,
            lng = first.optDouble("lng", station.lng).finiteOrZero().takeIf { it != 0.0 } ?: station.lng,
            physicalId = first.optString("physicalStId").trim().ifBlank { station.physicalId },
            distanceMeters = first.optInt("distance", station.distanceMeters).takeIf { it >= 0 } ?: station.distanceMeters,
        )
        return BusStationBoard(station = resolved, lines = boards, platformCount = entries.size)
    }

    private fun parseLineDetail(payload: JSONObject): BusLineDetail {
        val line = payload.optJSONObject("line")?.let(::detailLine)
        return BusLineDetail(
            line = line,
            stops = stopsFrom(payload.optJSONArray("stations")),
            vehicles = parseVehicles(payload.optJSONArray("buses").orEmptyObjects()),
            prediction = text(payload, "predictionText"),
            departureNote = text(payload, "depDesc"),
            tip = text(payload, "tip"),
            targetOrder = payload.optInt("targetOrder", 0).coerceAtLeast(0),
            nearOrder = payload.optInt("nearStnOrder", 0).coerceAtLeast(0),
            realTime = payload.optBoolean("realData", false),
        )
    }

    private fun stopsFrom(values: JSONArray?): List<BusStop> = values.orEmptyObjects().mapNotNull { obj ->
        val order = obj.optInt("order", 0)
        val name = obj.optString("sn").trim()
        if (order <= 0 || name.isEmpty()) null else BusStop(
            order = order,
            name = name,
            id = obj.optString("sId").trim(),
            lat = obj.optDouble("lat", 0.0).finiteOrZero(),
            lng = obj.optDouble("lng", 0.0).finiteOrZero(),
        )
    }.distinctBy { it.order }.sortedBy { it.order }

    private fun detailLine(obj: JSONObject): BusLine? {
        val id = obj.optString("lineId").trim()
        val name = obj.optString("name").ifBlank { obj.optString("lineName") }
            .ifBlank { obj.optString("lineNo") }.trim()
        if (id.isEmpty() || name.isEmpty()) return null
        val rawState = obj.optInt("state", -1).takeIf { it >= 0 } ?: -1
        val desc = text(obj, "desc").ifBlank { text(obj, "shortDesc") }
        return BusLine(
            id = id,
            name = name,
            start = obj.optString("startSn").ifBlank { obj.optString("startStopName") }.trim(),
            end = obj.optString("endSn").ifBlank { obj.optString("endStopName") }.trim(),
            firstTime = obj.optString("firstTime").trim(),
            lastTime = obj.optString("lastTime").trim(),
            direction = obj.optInt("direction", 0),
            state = rawState,
            status = desc,
            price = obj.optString("price").trim(),
            stationCount = obj.optInt("stationsNum", 0).coerceAtLeast(0),
            intervalMinutes = obj.optInt("depIntervalM", -1).takeIf { it >= 0 } ?: -1,
        )
    }

    private fun lineBoard(wrapper: JSONObject, nowMillis: Long = System.currentTimeMillis()): BusLineBoard? {
        val line = wrapper.optJSONObject("line")?.let(::detailLine) ?: return null
        val arrivals = wrapper.optJSONArray("stnStates").orEmptyObjects().mapNotNull { obj ->
            val stopsAway = obj.optInt("value", -1).takeIf { it >= 0 } ?: -1
            val minutes = obj.optInt("time", -1).takeIf { it >= 0 } ?: -1
            val seconds = obj.optInt("seconds", -1).takeIf { it >= 0 }
                ?: obj.optInt("travelTime", -1).takeIf { it >= 0 } ?: -1
            val epoch = obj.optLong("arrivalTime", -1L).takeIf { it > 0L }
            if (stopsAway < 0 && minutes < 0 && seconds < 0 && epoch == null) return@mapNotNull null
            BusArrival(
                stopsAway = stopsAway,
                etaMinutes = minutes,
                etaSeconds = seconds,
                arrivalAtEpochMs = epoch,
                state = obj.optInt("state", 0),
                vehicleId = obj.optString("busId").ifBlank { obj.optString("licence") }.trim(),
            )
        }.sortedBy { arrivalSortKey(it, nowMillis) }
        return BusLineBoard(
            line = line,
            arrivals = arrivals,
            traffic = text(wrapper, "traffic"),
            intervalMinutes = wrapper.optInt("depIntervalM", -1).takeIf { it >= 0 } ?: line.intervalMinutes,
        )
    }

    private fun distinctBoards(values: List<BusLineBoard>): List<BusLineBoard> =
        values.groupBy { it.line.identity }
            .values.map { candidates -> candidates.maxByOrNull { it.arrivals.size } ?: candidates.first() }

    private fun arrivalSortKey(arrival: BusArrival, nowMillis: Long): Long = when {
        arrival.etaSeconds in 0..Int.MAX_VALUE -> arrival.etaSeconds * 1_000L
        arrival.etaMinutes == 0 -> 0L
        arrival.etaMinutes > 0 -> arrival.etaMinutes * 60_000L
        arrival.arrivalAtEpochMs != null -> (arrival.arrivalAtEpochMs - nowMillis).coerceAtLeast(0L)
        arrival.stopsAway == 0 -> 0L
        arrival.stopsAway > 0 -> arrival.stopsAway * 180_000L
        else -> Long.MAX_VALUE
    }

    private fun parseVehicles(values: List<JSONObject>): List<BusVehicle> = values.mapNotNull { obj ->
        val detail = listOf(text(obj, "busDesc"), text(obj, "assistDesc"))
            .filter { it.isNotEmpty() }.distinct().joinToString(" · ")
        val vehicle = BusVehicle(
            vehicleId = obj.optString("busId").ifBlank { obj.optString("licence") }.trim(),
            nextStopOrder = obj.optInt("order", 0).coerceAtLeast(0),
            nextStopName = text(obj, "nextStationName"),
            state = obj.optInt("state", 0),
            detail = detail,
            updatedAt = text(obj, "timeStr"),
        )
        if (vehicle.vehicleId.isEmpty() && vehicle.nextStopName.isEmpty() && vehicle.detail.isEmpty()) null else vehicle
    }.distinctBy { it.identity }

    private fun decodedPayload(raw: String, errorMessage: String): JSONObject? {
        val data = parseOptionalData(raw, allowEmpty = true) ?: return null
        val encrypted = data.optString("encryptResult").trim()
        if (encrypted.isEmpty()) return data
        return try {
            JSONObject(decryptSearchPayload(encrypted))
        } catch (e: Exception) {
            throw BusQueryException(errorMessage, e)
        }
    }

    private fun text(obj: JSONObject, key: String): String =
        (obj.opt(key) as? String)?.trim().orEmpty()

    private fun Double.finiteOrZero(): Double = if (isFinite()) this else 0.0

    private fun parseData(raw: String, allowDirect: Boolean = false): JSONObject {
        return parseOptionalData(raw, allowDirect)
            ?: throw BusQueryException("公交服务没有返回数据")
    }

    private fun parseOptionalData(
        raw: String,
        allowDirect: Boolean = false,
        allowEmpty: Boolean = false,
    ): JSONObject? {
        var text = raw.trim()
        if (text.startsWith("**YGKJ")) text = text.removePrefix("**YGKJ")
        if (text.endsWith("YGKJ##")) text = text.removeSuffix("YGKJ##")
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw BusQueryException("公交服务返回的数据无法解析", e)
        }
        val envelope = root.optJSONObject("jsonr") ?: if (allowDirect) root else {
            throw BusQueryException("公交服务返回的数据格式异常")
        }
        val status = envelope.optString("status").trim()
        if (status == "01" && allowEmpty) return null
        // 旧版城市列表接口直接在根节点返回 status=OK（有时还带玩笑性质的 errmsg）；
        // 新版 jsonr 接口使用 status=00。两者都是成功，不能只看 00。
        if (status.isNotEmpty() && status != "00" && !status.equals("OK", ignoreCase = true)) {
            val message = envelope.optString("errmsg").ifBlank { "接口状态 $status" }
            throw BusQueryException("公交服务：$message")
        }
        return envelope.optJSONObject("data") ?: root.optJSONObject("data")
        ?: if (allowDirect) root else throw BusQueryException("公交服务没有返回数据")
    }

    private fun decryptSearchPayload(encoded: String): String {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(SEARCH_AES_KEY.toByteArray(Charsets.UTF_8), "AES"),
        )
        return String(cipher.doFinal(Base64.getDecoder().decode(encoded)), Charsets.UTF_8)
    }

    private fun JSONArray?.orEmptyObjects(): List<JSONObject> =
        if (this == null) emptyList() else objects()

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
}
