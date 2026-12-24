package com.japt.pocket.v2.domain.traffic

import java.time.LocalDate
import java.util.Locale

/** 12306 车站（电报码用于查询，拼音与简拼用于本地模糊筛选）。 */
data class TrainStation(
    val name: String,
    val telecode: String,
    val pinyin: String,
    val shortPinyin: String,
)

/** 一个车次的某席别余票；`有` 或正整数表示可购，`无`、候补等保持原始提示。 */
data class TrainSeat(
    val label: String,
    val availability: String,
) {
    val isAvailable: Boolean
        get() = availability == "有" || (availability.toIntOrNull()?.let { it > 0 } == true)
}

/** 一次成功查询得到的车次信息。时间保留 12306 原始 `HH:mm`，日期偏移由历时推算。 */
data class TrainTicket(
    val trainCode: String,
    val trainNo: String,
    val fromStation: String,
    val toStation: String,
    val startStation: String,
    val endStation: String,
    val departTime: String,
    val arriveTime: String,
    val duration: String,
    val arriveDayOffset: Int,
    val bookable: Boolean,
    val purchaseHint: String,
    val seats: List<TrainSeat>,
)

/** 带用户可读文案的查询异常，避免把网络栈或接口细节直接暴露到界面。 */
class TrainQueryException(
    val userMessage: String,
    cause: Throwable? = null,
) : Exception(userMessage, cause)

data class TrainSearchCriteria(
    val date: LocalDate,
    val from: TrainStation,
    val to: TrainStation,
    val studentTicket: Boolean,
)

/** 只读车次/站点查询端口。登录、乘客信息与下单不属于该端口。 */
interface TrainQueryGateway {
    suspend fun loadStations(): List<TrainStation>
    suspend fun search(
        date: LocalDate,
        fromStation: TrainStation,
        toStation: TrainStation,
        studentTicket: Boolean,
    ): List<TrainTicket>
}

/** 无网络、无平台依赖的车票展示规则，供界面与解析测试共用。 */
object TrainTicketFormatting {
    private val clockRegex = Regex("""^(\d{1,2}):(\d{2})$""")

    fun filterStations(stations: List<TrainStation>, query: String): List<TrainStation> {
        val q = query.trim().lowercase(Locale.ROOT).replace(" ", "")
        if (q.isBlank()) return stations
        return stations.mapNotNull { station ->
            val name = station.name.lowercase(Locale.ROOT)
            val rank = when {
                name == q || station.shortPinyin == q -> 0
                name.startsWith(q) -> 1
                station.pinyin.startsWith(q) -> 2
                name.contains(q) || station.pinyin.contains(q) || station.shortPinyin.contains(q) -> 3
                station.telecode.equals(q, ignoreCase = true) -> 4
                else -> return@mapNotNull null
            }
            station to rank
        }.sortedWith(
            compareBy<Pair<TrainStation, Int>> { it.second }
                .thenBy { it.first.name.length }
                .thenBy { it.first.name },
        ).map { it.first }
    }

    /** 把接口的 `10:54` 历时格式转成更好读的中文时长。 */
    fun formatTrainDuration(raw: String): String {
        val match = clockRegex.matchEntire(raw.trim())
        val hour = match?.groupValues?.get(1)?.toIntOrNull()
        val minute = match?.groupValues?.get(2)?.toIntOrNull()
        if (hour == null || minute == null || hour < 0 || minute !in 0..59) {
            return raw.ifBlank { "--" }
        }
        val hours = hour + minute / 60
        val rest = minute % 60
        return when {
            hours > 0 && rest > 0 -> "${hours}小时${rest}分"
            hours > 0 -> "${hours}小时"
            else -> "${rest}分"
        }
    }

    /** 车次首字母的粗略车型标签，仅用于列表的辅助识别。 */
    fun trainTypeLabel(trainCode: String): String = when (trainCode.firstOrNull()?.uppercaseChar()) {
        'G' -> "高铁"
        'D' -> "动车"
        'C' -> "城际"
        'Z' -> "直达"
        'T' -> "特快"
        'K' -> "快速"
        'S' -> "市郊"
        'Y' -> "旅游"
        else -> "普速"
    }
}
