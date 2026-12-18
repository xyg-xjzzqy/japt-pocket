package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.json.JsonTree.arrays
import com.japt.pocket.v2.core.json.JsonTree.hasAny
import com.japt.pocket.v2.core.json.JsonTree.objectKeys
import com.japt.pocket.v2.core.json.JsonTree.pickRows
import com.japt.pocket.v2.core.json.JsonTree.textOf
import com.japt.pocket.v2.domain.schedule.Course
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

    fun parse(raw: String): List<KbEntry> =
        runCatching { json.parseToJsonElement(raw) }.getOrNull()?.let(::parseElement).orEmpty()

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
        val out = sortedSetOf<Int>()
        Regex("(\\d+)\\s*[-~–—]\\s*(\\d+)\\s*周").findAll(text).forEach { m ->
            val a = m.groupValues[1].toIntOrNull() ?: return@forEach
            val b = m.groupValues[2].toIntOrNull() ?: return@forEach
            if (a in 1..MAX_NUM && b in a..MAX_NUM) out += (a..b)
        }
        if (out.isNotEmpty()) return out
        val duration = Regex("共\\s*(\\d+)\\s*周").find(text)?.groupValues?.get(1)?.toIntOrNull()
        Regex("第\\s*(\\d+)\\s*周").findAll(text).forEach { m ->
            val start = m.groupValues[1].toIntOrNull() ?: return@forEach
            val n = duration ?: 1
            (start until start + n).forEach { if (it in 1..MAX_NUM) out += it }
        }
        return out
    }

    fun expandWeeks(spec: String): Set<Int> {
        val odd = spec.contains('单')
        val even = spec.contains('双')
        val all = expandInts(spec).toSet()
        return when {
            odd && !even -> all.filter { it % 2 == 1 }.toSet()
            even && !odd -> all.filter { it % 2 == 0 }.toSet()
            else -> all
        }
    }

    fun expandInts(spec: String): List<Int> {
        val out = mutableListOf<Int>()
        val range = Regex("^(\\d+)-(\\d+)$")
        normalize(spec).split(',').forEach { part ->
            val t = part.trim()
            if (t.isEmpty()) return@forEach
            val m = range.find(t)
            if (m != null) {
                val a = m.groupValues[1].toIntOrNull() ?: return@forEach
                val b = m.groupValues[2].toIntOrNull() ?: return@forEach
                if (a in 1..MAX_NUM && b in a..MAX_NUM) out += (a..b)
                return@forEach
            }
            if (t.length >= 4 && t.length % 2 == 0 && t.all { it.isDigit() }) {
                t.chunked(2).forEach { c ->
                    c.toIntOrNull()?.takeIf { it in 1..MAX_NUM }?.let { out += it }
                }
                return@forEach
            }
            t.toLooseInt()?.takeIf { it in 1..MAX_NUM }?.let { out += it }
        }
        return out
    }

    private fun normalize(spec: String): String = spec
        .replace('，', ',').replace('、', ',').replace('；', ',').replace(';', ',')
        .replace('～', '-').replace('–', '-').replace('—', '-').replace('−', '-').replace('~', '-')
        .replace("小节", "").replace("第", "").replace("节", "").replace("周", "")
        .replace("（", "").replace("）", "").replace("(", "").replace(")", "")
        .replace("单", "").replace("双", "")
        .replace(" ", "").replace("\t", "").replace("\u00A0", "")

    private fun String?.toLooseInt(): Int? = this?.trim()?.toDoubleOrNull()?.toInt()
}
