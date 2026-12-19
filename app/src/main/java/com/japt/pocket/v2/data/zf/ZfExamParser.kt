package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.json.JsonTree
import com.japt.pocket.v2.core.json.JsonTree.hasAny
import com.japt.pocket.v2.core.json.JsonTree.textOf
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit

@Serializable
data class ZfExamItem(
    val courseName: String,
    val examName: String = "",
    val timeText: String = "",
    val dateIso: String = "",
    val room: String = "",
    val seatNo: String = "",
    val campus: String = "",
    val college: String = "",
    val credit: String = "",
    val xnm: String = "",
    val xqm: String = "",
) {
    fun daysUntil(today: LocalDate = LocalDate.now()): Long? {
        if (dateIso.isBlank()) return null
        val target = runCatching { LocalDate.parse(dateIso) }.getOrNull() ?: return null
        return ChronoUnit.DAYS.between(today, target)
    }

    fun sortKey(today: LocalDate = LocalDate.now()): Long {
        val d = daysUntil(today) ?: return Long.MAX_VALUE - 1
        // 未考的按从近到远排前面，已考的排后面
        return if (d >= 0) d else 100_000L - d
    }
}

@Serializable
data class ZfExamSnapshot(
    val xnm: String = "",
    val xqm: String = "",
    val exams: List<ZfExamItem> = emptyList(),
)

/**
 * 正方教务考试安排接口（`/kwgl/kscx_cxXsksxx.html?doType=query&gnmkdm=N358105`）纯 JVM 可单测解析器。
 */
object ZfExamParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val COURSE_KEYS = arrayOf("kcmc", "courseName", "kc", "课程名称")
    private val TIME_KEYS = arrayOf("kssj", "examTime", "考试时间")
    private val ROOM_KEYS = arrayOf("cdmc", "ksdd", "jsmc", "examRoom", "考试地点", "考场")
    private val SEAT_KEYS = arrayOf("zwh", "seatNo", "座位号")
    private val CAMPUS_KEYS = arrayOf("cdxqmc", "xqmc", "campus", "校区")
    private val EXAM_NAME_KEYS = arrayOf("ksmc", "ksfs", "examName", "考试名称")
    private val COLLEGE_KEYS = arrayOf("kkxy", "kkbmmc", "college", "开课学院")
    private val CREDIT_KEYS = arrayOf("xf", "credit", "学分")

    fun parse(raw: String): List<ZfExamItem> {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        return parseRoot(root)
    }

    /** 严格解析考试安排：空白/非 JSON/业务失败/缺少行容器或课程字段 → Failure；显式空列表才是真实无考试。 */
    fun parseChecked(raw: String): ZfRowsResult<List<ZfExamItem>> {
        if (raw.isBlank()) return ZfRowsResult.Failure("考试安排接口返回空响应，可能登录已失效，请重新登录后重试。")
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull()
            ?: return ZfRowsResult.Failure("考试安排数据解析失败（响应不是 JSON，可能登录已失效或教务接口变更）。")
        if (root !is JsonObject && root !is JsonArray) {
            return ZfRowsResult.Failure("考试安排数据格式异常，请稍后重试。")
        }
        val explicit = ZfResponseChecks.hasAnyArray(root) || ZfResponseChecks.totalIsZero(root)
        if (!explicit) return ZfRowsResult.Failure("考试安排响应中未找到数据列表，可能登录已失效或接口变更。")
        val parsed = runCatching { parseRoot(root) }.getOrNull()
            ?: return ZfRowsResult.Failure("考试安排数据解析失败，请稍后重试。")
        ZfResponseChecks.businessFailure(root, parsed.isNotEmpty())?.let { return ZfRowsResult.Failure(it) }
        val rowObjects = collectRowObjects(root)
        if (rowObjects.isNotEmpty() && parsed.isEmpty()) {
            return ZfRowsResult.Failure("考试安排数据格式异常（未识别到有效考试字段），请稍后重试。")
        }
        return ZfRowsResult.Data(parsed, explicitRows = explicit)
    }

    private fun collectRowObjects(node: kotlinx.serialization.json.JsonElement): List<JsonObject> = when (node) {
        is JsonArray -> node.filterIsInstance<JsonObject>()
        is JsonObject -> node.flatMap { (key, value) ->
            when {
                key in ROW_CONTAINER_KEYS && value is JsonArray -> value.filterIsInstance<JsonObject>()
                value is JsonObject || value is JsonArray -> collectRowObjects(value)
                else -> emptyList()
            }
        }
        else -> emptyList()
    }

    private val ROW_CONTAINER_KEYS = setOf("rows", "items", "data", "list", "records", "datas")

    private fun parseRoot(root: kotlinx.serialization.json.JsonElement): List<ZfExamItem> {
        val rows = JsonTree.pickRows(root) { obj -> obj.hasAny(*COURSE_KEYS) }
        return rows.mapNotNull { obj ->
            val name = obj.textOf(*COURSE_KEYS)?.trim().orEmpty()
            if (name.isBlank()) return@mapNotNull null
            val time = obj.textOf(*TIME_KEYS).orEmpty().trim()
            ZfExamItem(
                courseName = name,
                examName = obj.textOf(*EXAM_NAME_KEYS).orEmpty().trim(),
                timeText = time,
                dateIso = extractDateIso(time),
                room = obj.textOf(*ROOM_KEYS).orEmpty().trim(),
                seatNo = obj.textOf(*SEAT_KEYS).orEmpty().trim(),
                campus = obj.textOf(*CAMPUS_KEYS).orEmpty().trim(),
                college = obj.textOf(*COLLEGE_KEYS).orEmpty().trim(),
                credit = obj.textOf(*CREDIT_KEYS).orEmpty().trim(),
                xnm = obj.textOf("xnm", "xnmc").orEmpty().trim().substringBefore('-').substringBefore('年'),
                xqm = obj.textOf("xqm", "xqmmc").orEmpty().trim()
                    .let { raw -> ZfGradeParser.normalizeXqm(raw) ?: raw },
            )
        }.distinctBy { "${it.courseName}|${it.timeText}|${it.room}" }
    }

    internal fun extractDateIso(timeText: String): String {
        val m = Regex("""(20\d{2})[-/.年](\d{1,2})[-/.月](\d{1,2})""").find(timeText) ?: return ""
        val y = m.groupValues[1].toIntOrNull() ?: return ""
        val mo = m.groupValues[2].toIntOrNull() ?: return ""
        val d = m.groupValues[3].toIntOrNull() ?: return ""
        val date = runCatching { LocalDate.of(y, mo, d) }.getOrNull() ?: return ""
        return date.toString()
    }
}
