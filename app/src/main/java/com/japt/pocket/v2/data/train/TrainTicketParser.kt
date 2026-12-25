package com.japt.pocket.v2.data.train

import com.japt.pocket.v2.core.json.AppJson

import com.japt.pocket.v2.domain.traffic.TrainSeat
import com.japt.pocket.v2.domain.traffic.TrainStation
import com.japt.pocket.v2.domain.traffic.TrainTicket
import com.japt.pocket.v2.domain.traffic.TrainTicketFormatting
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/**
 * 12306 公众查询接口的纯解析与展示规则。
 *
 * 车票接口返回的 `result` 每行是 `|` 分隔的数组，席别余票位于固定列。这里不使用密文列和
 * 预订 token，也不在日志里记录原始响应；只抽取界面需要的车次、时刻、历时与余票。
 */
object TrainTicketParser {

    const val DEFAULT_QUERY_PATH = "leftTicket/queryG"

    private val json = AppJson.Lenient

    private val queryPathRegex = Regex("""var\s+CLeftTicketUrl\s*=\s*['"]([^'"]+)['"]""")
    private val queryPathWhitelist = Regex("""leftTicket/query[A-Za-z0-9]{1,8}""")
    private val clockRegex = Regex("""^(\d{1,2}):(\d{2})$""")

    /**
     * 从初始化页提取当前查询路径（如 `leftTicket/queryG`）。只接受 `leftTicket/query…`
     * 白名单，避免把网页里的其它脚本变量误当请求地址。
     */
    fun parseInitQueryPath(html: String): String? {
        val raw = queryPathRegex.find(html)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (raw.isBlank() || raw.contains("://") || raw.startsWith("//")) return null
        val normalized = raw.trimStart('/').removePrefix("otn/")
        return normalized.takeIf { queryPathWhitelist.matches(it) }
    }

    /** 解析随包内置的车站索引（制表符分隔：站名、电报码、全拼、简拼）。 */
    fun parseStationIndex(raw: String): List<TrainStation> {
        val rows = raw.trimStart('\uFEFF').lineSequence()
            .mapNotNull { line ->
                val normalized = line.trimEnd('\r')
                if (normalized.isBlank() || normalized.startsWith("#")) return@mapNotNull null
                val fields = normalized.split('\t')
                if (fields.size < 4) return@mapNotNull null
                val name = fields[0].trim()
                val code = fields[1].trim().uppercase(Locale.ROOT)
                if (name.isBlank() || code.isBlank()) return@mapNotNull null
                TrainStation(
                    name = name,
                    telecode = code,
                    pinyin = fields[2].trim().lowercase(Locale.ROOT),
                    shortPinyin = fields[3].trim().lowercase(Locale.ROOT),
                )
            }
            .distinctBy { it.telecode }
            .toList()
        return rows
    }

    /** 兼容解析官方 `station_name.js` 的 `@简码|站名|电报码|全拼|简拼|…` 文本（供协议测试）。 */
    fun parseStationScript(raw: String): List<TrainStation> {
        val at = raw.indexOf('@')
        if (at < 0) return emptyList()
        val tail = raw.substring(at)
            .substringBefore("';")
            .substringBefore("\";")
        return tail.split('@')
            .mapNotNull { record ->
                if (record.isBlank()) return@mapNotNull null
                val fields = record.split('|')
                if (fields.size < 5) return@mapNotNull null
                val name = fields[1].trim()
                val code = fields[2].trim().uppercase(Locale.ROOT)
                if (name.isBlank() || code.isBlank()) return@mapNotNull null
                TrainStation(
                    name = name,
                    telecode = code,
                    pinyin = fields[3].trim().lowercase(Locale.ROOT),
                    shortPinyin = fields[4].trim().lowercase(Locale.ROOT),
                )
            }
            .distinctBy { it.telecode }
    }

    /**
     * 本地站名检索：站名、全拼、简拼、电报码均可命中。
     * 排序优先完全匹配与名称前缀，输入 `jax` 可以直接找到“吉安西”。
     */
    fun filterStations(stations: List<TrainStation>, query: String): List<TrainStation> {
        return TrainTicketFormatting.filterStations(stations, query)
    }

    /**
     * 解析实时余票响应。结构无效时抛 [TrainPayloadFormatException]，有效但无车次时返回空列表。
     * @param stationNames 本地电报码→站名表，用于补齐响应 map 可能缺少的始发/终到站。
     */
    @Throws(TrainPayloadFormatException::class)
    fun parseTickets(
        raw: String,
        stationNames: Map<String, String> = emptyMap(),
    ): List<TrainTicket> {
        val text = raw.trim().trimStart('\uFEFF')
        if (text.isBlank()) throw TrainPayloadFormatException("empty payload")
        val root = try {
            json.parseToJsonElement(text).jsonObject
        } catch (e: Exception) {
            throw TrainPayloadFormatException("not a json object", e)
        }
        val status = root.stringOrNull("status")
        if (status == "false") throw TrainPayloadFormatException("12306 status=false")
        val data = root["data"] as? JsonObject
            ?: throw TrainPayloadFormatException("missing data")
        val result = data["result"] as? JsonArray
            ?: throw TrainPayloadFormatException("missing data.result")
        val names = LinkedHashMap<String, String>(stationNames)
        (data["map"] as? JsonObject)?.forEach { (code, value) ->
            val name = (value as? JsonPrimitive)?.contentOrNull
            if (!name.isNullOrBlank()) names[code.uppercase(Locale.ROOT)] = name
        }
        val tickets = result.mapNotNull { element ->
            val row = (element as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            parseTicketRow(row, names)
        }
        if (result.isNotEmpty() && tickets.isEmpty()) {
            throw TrainPayloadFormatException("no valid ticket rows")
        }
        return tickets
    }

    private fun parseTicketRow(row: String, names: Map<String, String>): TrainTicket? {
        val fields = row.split('|')
        if (fields.size < 33) return null
        val trainCode = fields[3].trim()
        if (trainCode.isBlank()) return null
        val departTime = fields[8].trim()
        val arriveTime = fields[9].trim()
        val duration = fields[10].trim()
        val departMinutes = parseClockMinutes(departTime) ?: return null
        val durationMinutes = parseDurationMinutes(duration)
        val arriveMinutes = parseClockMinutes(arriveTime)
        val dayOffset = when {
            durationMinutes != null -> (departMinutes + durationMinutes) / 1440
            arriveMinutes != null && arriveMinutes < departMinutes -> 1
            else -> 0
        }

        val seats = seatColumns.mapNotNull { (index, label) ->
            val value = fields.getOrNull(index)?.trim().orEmpty()
            if (value.isBlank() || value == "*" || value == "--") return@mapNotNull null
            TrainSeat(label = label, availability = value)
        }
        fun stationName(code: String): String {
            val normalized = code.trim().uppercase(Locale.ROOT)
            return names[normalized] ?: normalized
        }

        return TrainTicket(
            trainCode = trainCode,
            trainNo = fields[2].trim(),
            fromStation = stationName(fields[6]),
            toStation = stationName(fields[7]),
            startStation = stationName(fields[4]),
            endStation = stationName(fields[5]),
            departTime = departTime,
            arriveTime = arriveTime,
            duration = duration,
            arriveDayOffset = dayOffset,
            bookable = fields[11].trim().equals("Y", ignoreCase = true),
            purchaseHint = fields[1].trim(),
            seats = seats,
        )
    }

    /** 12306 各席别在 `data.result` 行中的固定列；只展示响应里实际给出了数据的席别。 */
    private val seatColumns = listOf(
        32 to "商务座",
        31 to "一等座",
        30 to "二等座",
        25 to "特等座",
        21 to "高级软卧",
        33 to "动卧",
        23 to "软卧",
        28 to "硬卧",
        24 to "软座",
        29 to "硬座",
        26 to "无座",
    )

    /** 把接口的 `10:54` 历时格式转成更好读的中文时长。 */
    fun formatTrainDuration(raw: String): String {
        return TrainTicketFormatting.formatTrainDuration(raw)
    }

    /** 车次首字母的粗略车型标签，仅用于列表的辅助识别。 */
    fun trainTypeLabel(trainCode: String): String = TrainTicketFormatting.trainTypeLabel(trainCode)

    private fun parseClockMinutes(raw: String): Int? {
        val match = clockRegex.matchEntire(raw.trim()) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        if (hour !in 0..24 || minute !in 0..59) return null
        return hour * 60 + minute
    }

    private fun parseDurationMinutes(raw: String): Int? {
        val match = clockRegex.matchEntire(raw.trim()) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        if (hour < 0 || minute !in 0..59) return null
        return hour * 60 + minute
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
