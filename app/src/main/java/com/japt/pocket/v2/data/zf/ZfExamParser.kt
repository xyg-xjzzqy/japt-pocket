package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.json.JsonTree
import com.japt.pocket.v2.core.json.JsonTree.hasAny
import com.japt.pocket.v2.core.json.JsonTree.textOf
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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
                xnm = obj.textOf("xnm", "xnmc").orEmpty().trim().substringBefore('-'),
                xqm = obj.textOf("xqm", "xqmmc").orEmpty().trim(),
            )
        }.distinctBy { "${it.courseName}|${it.timeText}|${it.room}" }
    }

    internal fun extractDateIso(timeText: String): String {
        val m = Regex("""(20\d{2})[-/.年](\d{1,2})[-/.月](\d{1,2})""").find(timeText) ?: return ""
        val y = m.groupValues[1].toIntOrNull() ?: return ""
        val mo = m.groupValues[2].toIntOrNull() ?: return ""
        val d = m.groupValues[3].toIntOrNull() ?: return ""
        if (mo !in 1..12 || d !in 1..31) return ""
        return "%04d-%02d-%02d".format(y, mo, d)
    }
}
