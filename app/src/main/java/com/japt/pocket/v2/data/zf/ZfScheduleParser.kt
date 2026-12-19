package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.json.JsonTree.arrays
import com.japt.pocket.v2.core.json.JsonTree.hasAny
import com.japt.pocket.v2.core.json.JsonTree.objectKeys
import com.japt.pocket.v2.core.json.JsonTree.pickRows
import com.japt.pocket.v2.core.json.JsonTree.textOf
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.WeeksSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
data class KbEntry(
    val name: String,
    val teacher: String,
    val room: String,
    val day: Int,
    val sections: List<Int>,
    val weeks: Set<Int>,
) {
    fun toCourse(source: String = Course.SOURCE_ZF): Course = Course(
        name = name,
        teacher = teacher,
        room = room,
        day = day,
        sections = sections,
        weeks = weeks,
        source = source,
    )
}

object ZfScheduleParser {

    private val json = Json { isLenient = true; ignoreUnknownKeys = true }
    private const val MAX_NUM = 30

    private val NAME_KEYS = arrayOf("KCMC", "kcmc", "COURSENAME", "courseName")
    private val DAY_KEYS = arrayOf("XQJ", "xqj", "XQ", "xq")
    private val DAY_NAME_KEYS = arrayOf("XQJMC", "xqjmc")
    private val SECTION_KEYS = arrayOf("JC", "jc", "JCS", "jcs", "JCOR", "jcor", "JCSJ", "jcsj")
    private val WEEK_KEYS = arrayOf("ZCD", "zcd", "ZCMC", "zcmc", "SZJ", "szj")
    private val WEEK_TEXT_KEYS = arrayOf("QSJSZ", "qsjsz", "SJKCGS", "sjkcgs", "QTKCGS", "qtkcgs")
    private val TEACHER_KEYS = arrayOf("SKJSXM", "skjsxm", "JSXM", "jsxm", "XM", "xm", "TEACHER")
    private val ROOM_KEYS = arrayOf(
        "CDMC", "cdmc", "JASMC", "jasmc", "JSMC", "jsmc", "JXLMC", "jxlmc", "JXL", "jxl",
        "ROOM", "room", "CLASSROOM", "classroom",
    )
    private val CAMPUS_KEYS = arrayOf("XQMC", "xqmc", "XQH_ID", "xqh_id")
    private val KB_CONTAINER_KEYS = setOf("kbList", "sjkList", "rows", "items", "data", "list", "records", "datas")

    fun parse(raw: String): List<KbEntry> =
        runCatching { json.parseToJsonElement(raw) }.getOrNull()?.let(::parseElement).orEmpty()

    /**
     * 严格版：区分“真实空课表”和登录页/网关错误页/业务失败/未知结构。
     * 只有响应是合法 JSON、包含课表容器（或 total=0）且没有业务失败标志时才返回 Data。
     */
    fun parseChecked(raw: String): ZfRowsResult<List<KbEntry>> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return ZfRowsResult.Failure("课表接口返回空响应，可能登录已失效，请重新登录后重试。")
        }
        val root = runCatching { json.parseToJsonElement(trimmed) }.getOrNull()
            ?: return ZfRowsResult.Failure("课表数据解析失败（响应不是 JSON，可能登录已失效或教务接口变更）。")
        if (root !is JsonObject && root !is JsonArray) {
            return ZfRowsResult.Failure("课表数据格式异常，可能登录已失效或教务接口变更，请重新登录后重试。")
        }
        val entries = parseElement(root)
        ZfResponseChecks.businessFailure(root, hasRows = entries.isNotEmpty())?.let {
            return ZfRowsResult.Failure(it)
        }
        val containerArrays = scheduleRowArrays(root)
        val explicit = hasScheduleContainer(root) || ZfResponseChecks.totalIsZero(root)
        if (!explicit) {
            return ZfRowsResult.Failure("课表响应中未找到课程列表，可能登录已失效或接口变更，请重新登录后重试。")
        }
        // 容器里明明有记录却一门课都识别不出来：属于结构异常（教务改版/错误页），不能当成真实空课表。
        if (entries.isEmpty() && containerArrays.any { it.isNotEmpty() }) {
            return ZfRowsResult.Failure("课表数据格式异常（未识别到课程字段），已保留原有课表，请稍后重试。")
        }
        return ZfRowsResult.Data(entries, explicitRows = true)
    }

    private fun scheduleRowArrays(node: JsonElement): List<JsonArray> = when (node) {
        is JsonArray -> listOf(node)
        is JsonObject -> node.flatMap { (key, value) ->
            when {
                key in KB_CONTAINER_KEYS && value is JsonArray -> listOf(value)
                value is JsonObject -> scheduleRowArrays(value)
                else -> emptyList()
            }
        }
        else -> emptyList()
    }

    private fun hasScheduleContainer(node: JsonElement): Boolean = when (node) {
        is JsonArray -> true
        is JsonObject -> node.any { (key, value) ->
            (key in KB_CONTAINER_KEYS && value is JsonArray) ||
                (value is JsonObject && hasScheduleContainer(value))
        }
        else -> false
    }

    fun parseElement(root: JsonElement): List<KbEntry> =
        pickRows(root) { it.looksLikeCourse() }.mapNotNull(::rowToEntry).distinct()

    fun inspect(raw: String, limit: Int = 900): String {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull()
            ?.takeIf { it is JsonObject || it is JsonArray }
            ?: return "响应不是 JSON（前 120 字）：" + raw.take(120).replace(Regex("\\s+"), " ")
        val sb = StringBuilder()
        val top = objectKeys(root)
        if (top.isNotEmpty()) sb.append("顶层键：").append(top.take(16).joinToString(",")).append('\n')
        val found = arrays(root).filter { it.second.isNotEmpty() }.sortedByDescending { it.second.size }.take(4)
        if (found.isEmpty()) {
            sb.append("没找到对象数组")
        } else {
            found.forEach { (name, rows) ->
                sb.append(name).append('[').append(rows.size).append("]")
                sb.append('\n')
            }
        }
        sb.append("按当前规则解析出 ").append(parseElement(root).size).append(" 门课")
        return sb.toString().trim().take(limit)
    }

    private fun JsonObject.looksLikeCourse(): Boolean =
        hasAny(*NAME_KEYS) && (
            hasAny(*DAY_KEYS) || hasAny(*DAY_NAME_KEYS) || hasAny(*SECTION_KEYS) ||
                hasAny(*WEEK_KEYS) || hasAny(*WEEK_TEXT_KEYS)
            )

    private fun rowToEntry(row: JsonObject): KbEntry? {
        val name = row.textOf(*NAME_KEYS)?.trim().orEmpty()
        if (name.isBlank()) return null
        val day = row.dayOfWeek()
        val sections = expandInts(row.textOf(*SECTION_KEYS).orEmpty())
        val weeks = row.weeksOf().ifEmpty {
            if (day == 0 && sections.isEmpty()) emptySet() else (1..25).toSet()
        }
        if (day == 0 && sections.isEmpty() && weeks.isEmpty()) return null
        val teacher = row.textOf(*TEACHER_KEYS)
            ?: (row["SKJS"] as? JsonArray)
                ?.mapNotNull { (it as? JsonObject)?.textOf("XM", "xm") }
                ?.joinToString("、")
            ?: ""
        val room = row.textOf(*ROOM_KEYS) ?: row.textOf(*CAMPUS_KEYS).orEmpty()
        return KbEntry(
            name = name,
            teacher = teacher.trim(),
            room = room.trim(),
            day = day,
            sections = sections.distinct().sorted(),
            weeks = weeks,
        )
    }

    private fun JsonObject.dayOfWeek(): Int {
        textOf(*DAY_KEYS)?.let { raw ->
            raw.toLooseInt()?.takeIf { it in 1..7 }?.let { return it }
            weekdayFromName(raw)?.let { return it }
        }
        textOf(*DAY_NAME_KEYS)?.let { raw -> weekdayFromName(raw)?.let { return it } }
        return 0
    }

    fun weekdayFromName(raw: String): Int? {
        val map = mapOf('一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5, '六' to 6, '日' to 7, '天' to 7)
        for (c in raw.trim().reversed()) map[c]?.let { return it }
        return null
    }

    private fun JsonObject.weeksOf(): Set<Int> {
        textOf(*WEEK_KEYS)?.takeIf { it.isNotBlank() }?.let { return expandWeeks(it) }
        val text = textOf(*WEEK_TEXT_KEYS) ?: return emptySet()
        return weekNumbersIn(text)
    }

    fun weekNumbersIn(text: String): Set<Int> {
        if (text.isBlank()) return emptySet()
        val normalized = WeeksSpec.normalizeDigits(text)
        val duration = Regex("共\\s*(\\d+)\\s*周").find(normalized)?.groupValues?.get(1)?.toIntOrNull()
        val starts = Regex("第\\s*(\\d+)\\s*周").findAll(normalized)
            .mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
        val hasRange = Regex("\\d+\\s*[-~～–—−－至到]\\s*\\d+\\s*周").containsMatchIn(normalized)
        if (!hasRange && duration != null && starts.isNotEmpty()) {
            // 兼容“共18周，第9周开始”的起止写法。
            val out = sortedSetOf<Int>()
            starts.forEach { start -> (start until start + duration).forEach { if (it in 1..MAX_NUM) out += it } }
            val odd = normalized.contains('单')
            val even = normalized.contains('双')
            return when {
                odd && !even -> WeeksSpec.filterParity(out, WeeksSpec.Parity.ODD)
                even && !odd -> WeeksSpec.filterParity(out, WeeksSpec.Parity.EVEN)
                else -> out
            }
        }
        // 统一走 WeeksSpec：范围、单/双周（含 “1-16周(单)”）、逗号/顿号、全角数字都同一语义。
        val cleaned = normalized.replace(Regex("共\\s*\\d+\\s*周"), "")
        return WeeksSpec.parse(cleaned)
    }

    /**
     * 与 WeeksSpec.parse / 课程编辑页共用同一套周次语义。
     * 正方 `zcd` 常把教学周编码为定长 0/1 位串（如 18 位 "111…"），这里先还原为周次集合；
     * 阈值取 8 位以上，避免把紧凑写法 "1011"（第 10、11 周）误判成位串。
     */
    fun expandWeeks(spec: String): Set<Int> {
        val compact = WeeksSpec.normalizeDigits(spec).trim()
        if (compact.length >= 8 && compact.all { it == '0' || it == '1' }) {
            return compact.mapIndexedNotNull { index, c ->
                val week = index + 1
                if (c == '1' && week <= WeeksSpec.MAX_WEEK) week else null
            }.toSortedSet()
        }
        return WeeksSpec.parse(spec)
    }

    /** 节次与周次共用编号解析（含全角数字、逗号/顿号、区间与 0102 紧凑写法）。 */
    fun expandInts(spec: String): List<Int> = WeeksSpec.parseInts(spec)

    private fun String?.toLooseInt(): Int? =
        this?.let { WeeksSpec.normalizeDigits(it) }?.trim()?.toDoubleOrNull()?.toInt()
}
