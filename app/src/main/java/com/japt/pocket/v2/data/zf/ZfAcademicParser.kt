package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.json.JsonTree
import com.japt.pocket.v2.core.json.JsonTree.hasAny
import com.japt.pocket.v2.core.json.JsonTree.textOf
import com.japt.pocket.v2.domain.schedule.WeekCalculator
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.LocalDate
import java.time.temporal.ChronoUnit

@Serializable
data class ZfCalendarInfo(
    val xnm: String = "",
    val xqm: String = "",
    val startDate: String = "",
    val endDate: String = "",
    val totalWeeks: Int = 18,
    val classDates: List<String> = emptyList(),
) {
    val termLabel: String
        get() {
            val year = xnm.toIntOrNull()
            val yearText = if (year != null) "$year-${year + 1}" else xnm
            val qText = when (ZfGradeParser.normalizeXqm(xqm)) {
                "3" -> "第1学期"
                "12" -> "第2学期"
                "16" -> "第3学期"
                else -> ""
            }
            return listOf(yearText, qText).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "当前学期" }
        }

    fun startLocalDate(): LocalDate? = runCatching { LocalDate.parse(startDate) }.getOrNull()
    fun endLocalDate(): LocalDate? = runCatching { LocalDate.parse(endDate) }.getOrNull()

    fun currentWeek(today: LocalDate = LocalDate.now()): Int {
        val start = startLocalDate() ?: return 1
        val offset = (ChronoUnit.WEEKS.between(WeekCalculator.mondayOf(start), WeekCalculator.mondayOf(today)) + 1).toInt()
        return offset.coerceIn(1, totalWeeks.coerceAtLeast(1))
    }

    fun daysUntilEnd(today: LocalDate = LocalDate.now()): Long? {
        val end = endLocalDate() ?: return null
        return ChronoUnit.DAYS.between(today, end)
    }

    fun weekDateRange(week: Int): Pair<LocalDate, LocalDate>? {
        val start = startLocalDate() ?: return null
        val monday = WeekCalculator.mondayOf(start).plusWeeks((week - 1).toLong())
        return monday to monday.plusDays(6)
    }
}

/**
 * 仅保留公开学籍/院系/专业/班级元数据，绝不采集身份证号、手机号、家庭住址等敏感个人隐私。
 */
@Serializable
data class ZfStudentProfile(
    val name: String = "",
    val studentId: String = "",
    val college: String = "",
    val major: String = "",
    val className: String = "",
    val grade: String = "",
    val enrollmentDate: String = "",
    val studyYears: String = "",
    val educationLevel: String = "",
    val status: String = "",
) {
    val hasAcademicInfo: Boolean
        get() = name.isNotBlank() || college.isNotBlank() || major.isNotBlank() || className.isNotBlank()

    fun mergeWith(other: ZfStudentProfile): ZfStudentProfile = ZfStudentProfile(
        name = name.ifBlank { other.name },
        studentId = studentId.ifBlank { other.studentId },
        college = college.ifBlank { other.college },
        major = major.ifBlank { other.major },
        className = className.ifBlank { other.className },
        grade = grade.ifBlank { other.grade },
        enrollmentDate = enrollmentDate.ifBlank { other.enrollmentDate },
        studyYears = studyYears.ifBlank { other.studyYears },
        educationLevel = educationLevel.ifBlank { other.educationLevel },
        status = status.ifBlank { other.status },
    )
}

@Serializable
data class ZfRoomOption(
    val code: String,
    val label: String,
)

@Serializable
data class ZfEnrolledCourse(
    val courseName: String,
    val courseCode: String = "",
    val credit: String = "",
    val category: String = "",
    val teacher: String = "",
    val college: String = "",
    val className: String = "",
    val scheduleText: String = "",
    val locationText: String = "",
    val isRetake: Boolean = false,
) {
    val creditValue: Double get() = credit.toDoubleOrNull() ?: 0.0
}

@Serializable
data class ZfEnrolledCoursesSnapshot(
    val xnm: String = "",
    val xqm: String = "",
    val courses: List<ZfEnrolledCourse> = emptyList(),
)

@Serializable
data class ZfAcademicStatusSnapshot(
    val evalPendingCount: Int = 0,
    val evalChecked: Boolean = false,
    val warningCount: Int = 0,
    val warnings: List<String> = emptyList(),
    val warningChecked: Boolean = false,
)

@Serializable
data class ZfRoomFilterOptions(
    val campuses: List<ZfRoomOption> = DEFAULT_CAMPUSES,
    val buildings: List<ZfRoomOption> = DEFAULT_BUILDINGS,
) {
    companion object {
        val DEFAULT_CAMPUSES: List<ZfRoomOption> = listOf(
            ZfRoomOption("", "全部校区"),
            ZfRoomOption("01", "本部校区"),
            ZfRoomOption("02", "井冈山校区"),
        )

        val DEFAULT_BUILDINGS: List<ZfRoomOption> = listOf(
            ZfRoomOption("", "全部楼宇"),
            ZfRoomOption("07", "一号教学楼"),
            ZfRoomOption("08", "二号教学楼"),
            ZfRoomOption("09", "三号教学楼"),
            ZfRoomOption("10", "四号教学楼"),
            ZfRoomOption("01", "实训楼一"),
            ZfRoomOption("02", "实训楼2"),
            ZfRoomOption("03", "实训楼3"),
            ZfRoomOption("04", "实训楼4"),
            ZfRoomOption("05", "实训楼5"),
            ZfRoomOption("06", "实训楼6"),
            ZfRoomOption("21", "公共实训基地"),
            ZfRoomOption("22", "公共实训基地教学楼"),
            ZfRoomOption("24", "基地综合楼"),
            ZfRoomOption("25", "木林森一号楼"),
            ZfRoomOption("26", "木林森二号楼"),
            ZfRoomOption("27", "木林森三号楼"),
            ZfRoomOption("18", "艺术中心大楼"),
            ZfRoomOption("20", "创意创业园"),
            ZfRoomOption("23", "绘本馆"),
            ZfRoomOption("30", "艺校舞蹈楼"),
            ZfRoomOption("32", "四号实训楼"),
            ZfRoomOption("28", "场外场地"),
            ZfRoomOption("99", "LED生产实训中心"),
            ZfRoomOption("98", "合力泰泰和科技园"),
        )
    }
}

/**
 * 解析吉职正方 V9 实测已授权的学生端功能：
 * - `N2151` 课表页当前默认学年/学期与 `xsxx` 学生元数据
 * - `Y210501` 官方校历 (`ksrq` / `jsrq` / `skrq`)
 * - `N100801` 个人学籍档案（仅提取公开学业元数据）
 * - `N2155` 空闲教室真实校区与 25 栋教学楼清单
 */
object ZfAcademicParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parseSelectedTermFromHtml(html: String): Pair<String, String>? {
        val xnm = extractSelectedOption(html, "xnm")
            ?.trim()?.substringBefore('-')
            ?.takeIf { it.length == 4 && it.all(Char::isDigit) }
        val xqm = extractSelectedOption(html, "xqm")?.let(ZfGradeParser::normalizeXqm)
        return if (xnm != null && xqm != null) xnm to xqm else null
    }

    fun parseCalendarHtml(
        html: String,
        xnm: String = "",
        xqm: String = "",
    ): ZfCalendarInfo? {
        val start = extractHiddenInput(html, "ksrq") ?: return null
        val end = extractHiddenInput(html, "jsrq").orEmpty()
        val startDate = runCatching { LocalDate.parse(start) }.getOrNull() ?: return null
        val endDate = runCatching { LocalDate.parse(end) }.getOrNull()
        val weeks = if (endDate != null && !endDate.isBefore(startDate)) {
            val w = ChronoUnit.WEEKS.between(
                WeekCalculator.mondayOf(startDate),
                WeekCalculator.mondayOf(endDate),
            ).toInt() + 1
            w.coerceIn(1, 30)
        } else {
            18
        }
        val classDates = Regex("""skrq\.push\(\s*['"](\d{4}-\d{2}-\d{2})['"]\s*\)""")
            .findAll(html)
            .map { it.groupValues[1] }
            .distinct()
            .sorted()
            .toList()

        val inferredXnm = xnm.ifBlank {
            if (startDate.monthValue >= 8) startDate.year.toString() else (startDate.year - 1).toString()
        }
        val inferredXqm = ZfGradeParser.normalizeXqm(xqm) ?: if (xqm.isBlank()) {
            if (startDate.monthValue in 2..7) "12" else "3"
        } else {
            xqm.trim()
        }
        return ZfCalendarInfo(
            xnm = inferredXnm,
            xqm = inferredXqm,
            startDate = start,
            endDate = end,
            totalWeeks = weeks,
            classDates = classDates,
        )
    }

    fun parseStudentProfileHtml(html: String): ZfStudentProfile? {
        val pairRe = Regex(
            """(?is)class\s*=\s*["'][^"']*control-label[^"']*["'][^>]*>(.*?)</label>.*?class\s*=\s*["'][^"']*form-control-static[^"']*["'][^>]*>(.*?)</p>""",
        )
        val map = LinkedHashMap<String, String>()
        pairRe.findAll(html).forEach { m ->
            val key = stripTags(m.groupValues[1]).replace("：", "").replace(":", "").replace(" ", "").trim()
            val value = stripTags(m.groupValues[2]).trim()
            if (key.isNotBlank() && value.isNotBlank() && key !in map) {
                map[key] = value
            }
        }
        if (map.isEmpty()) return null
        val profile = ZfStudentProfile(
            name = map["姓名"].orEmpty(),
            studentId = map["学号"].orEmpty(),
            college = map["学院名称"] ?: map["所属学院"].orEmpty(),
            major = map["专业名称"] ?: map["招生专业"].orEmpty(),
            className = map["班级名称"] ?: map["行政班"].orEmpty(),
            grade = map["年级"].orEmpty(),
            enrollmentDate = map["入学日期"].orEmpty(),
            studyYears = map["学制"].orEmpty(),
            educationLevel = map["学历层次"] ?: map["培养层次"].orEmpty(),
            status = map["学籍状态"].orEmpty(),
        )
        return profile.takeIf { it.hasAcademicInfo }
    }

    fun parseStudentProfileFromKbJson(raw: String): ZfStudentProfile? {
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        val xsxx = root["xsxx"] as? JsonObject ?: return null
        fun str(vararg keys: String): String =
            keys.firstNotNullOfOrNull { (xsxx[it] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotBlank() } }.orEmpty()
        val profile = ZfStudentProfile(
            name = str("XM", "xm"),
            studentId = str("XH", "xh"),
            college = str("JGMC", "jgmc"),
            major = str("ZYMC", "zymc"),
            className = str("BJMC", "bjmc"),
            grade = str("NJDM_ID", "njdm_id"),
        )
        return profile.takeIf { it.hasAcademicInfo }
    }

    fun parseRoomOptionsHtml(html: String): ZfRoomFilterOptions {
        val rawCampuses = parseSelectOptions(html, "xqh_id")
            .filter { it.code.isNotBlank() }
        val campuses = if (rawCampuses.isNotEmpty()) {
            listOf(ZfRoomOption("", "全部校区")) + rawCampuses
        } else {
            ZfRoomFilterOptions.DEFAULT_CAMPUSES
        }

        val rawBuildings = parseSelectOptions(html, "lh")
            .filter { it.code.isNotBlank() && it.code != "wlh" }
        val buildings = if (rawBuildings.isNotEmpty()) {
            val priority = mapOf("07" to 1, "08" to 2, "09" to 3, "10" to 4, "01" to 5, "02" to 6, "03" to 7, "04" to 8, "05" to 9, "06" to 10, "21" to 11, "22" to 12)
            val sorted = rawBuildings.sortedWith(compareBy<ZfRoomOption> { priority[it.code] ?: 99 }.thenBy { it.label })
            listOf(ZfRoomOption("", "全部楼宇")) + sorted
        } else {
            ZfRoomFilterOptions.DEFAULT_BUILDINGS
        }
        return ZfRoomFilterOptions(campuses = campuses, buildings = buildings)
    }

    private val ENROLLED_KEYS = arrayOf("kcmc", "KCMC")
    private val EVAL_KEYS = arrayOf("kcmc", "jxb_id", "pjzt", "kcmc_name")
    private val WARNING_KEYS = arrayOf("yjlxmc", "yjyy", "yjnr", "tjsj", "xnm", "yjyy")

    private fun checkedRoot(raw: String, label: String): ZfRowsResult<Pair<JsonElement, Boolean>> {
        if (raw.isBlank()) return ZfRowsResult.Failure("$label 接口返回空响应，可能登录已失效，请重新登录后重试。")
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull()
            ?: return ZfRowsResult.Failure("$label 数据解析失败（响应不是 JSON，可能登录已失效或教务接口变更）。")
        if (root !is JsonObject && root !is JsonArray) {
            return ZfRowsResult.Failure("$label 返回了空数据或格式异常，可能登录已失效，请重新登录后重试。")
        }
        val explicit = ZfResponseChecks.hasAnyArray(root) || ZfResponseChecks.totalIsZero(root)
        if (!explicit) return ZfRowsResult.Failure("$label 响应中未找到数据列表，可能登录已失效或接口变更。")
        ZfResponseChecks.businessFailure(root, hasRows = false)?.let { return ZfRowsResult.Failure(it) }
        return ZfRowsResult.Data(root to explicit)
    }

    /** 提取数据数组里的行对象；用于区分“显式空数组”与“有行但字段完全不认识”。 */
    private fun collectRowObjects(node: JsonElement): List<JsonObject> = when (node) {
        is JsonArray -> node.filterIsInstance<JsonObject>()
        is JsonObject -> node.flatMap { (key, value) ->
            when {
                key in setOf("rows", "items", "data", "list", "records", "datas") && value is JsonArray ->
                    value.filterIsInstance<JsonObject>()
                value is JsonObject || value is JsonArray -> collectRowObjects(value)
                else -> emptyList()
            }
        }
        else -> emptyList()
    }

    /** 严格解析选课名单：空体/非 JSON/业务失败/缺行容器/行字段异常 → Failure；显式空数组才是真实空课表。 */
    fun parseEnrolledCoursesChecked(raw: String): ZfRowsResult<List<ZfEnrolledCourse>> {
        val root = when (val checked = checkedRoot(raw, "选课名单")) {
            is ZfRowsResult.Failure -> return checked
            is ZfRowsResult.Data -> checked.value.first
        }
        val rowObjects = collectRowObjects(root)
        val rows = JsonTree.pickRows(root) { it.hasAny(*ENROLLED_KEYS) }
        if (rowObjects.isNotEmpty() && rows.isEmpty()) {
            return ZfRowsResult.Failure("选课名单数据格式异常（未识别到课程字段），已保留原有数据，请稍后重试。")
        }
        val parsed = rows.mapNotNull { obj ->
            val name = obj.textOf("kcmc", "KCMC")?.trim().orEmpty()
            if (name.isBlank()) return@mapNotNull null
            val teacherRaw = obj.textOf("jsxx", "jsxm", "JSXM").orEmpty()
            val teacher = parseTeacherFromJsxx(teacherRaw)
            val category = obj.textOf("kcxzmc", "kclbmc", "kklxmc").orEmpty()
                .takeIf { it != "无" }.orEmpty()
            val location = obj.textOf("jxdd", "cdmc").orEmpty()
                .split(';').map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" / ")
            ZfEnrolledCourse(
                courseName = name,
                courseCode = obj.textOf("kch", "KCH").orEmpty(),
                credit = obj.textOf("xf", "XF").orEmpty(),
                category = category,
                teacher = teacher,
                college = obj.textOf("kkxymc", "jgmc", "kkbmmc").orEmpty(),
                className = obj.textOf("jxbmc", "JXBMC").orEmpty(),
                scheduleText = obj.textOf("sksj", "qsjsz").orEmpty().replace(";", " · "),
                locationText = location,
                isRetake = obj.textOf("cxbj").orEmpty().let { it == "是" || it == "1" },
            )
        }.distinctBy { "${it.courseCode}|${it.courseName}|${it.className}" }
        if (rows.isNotEmpty() && parsed.isEmpty()) {
            return ZfRowsResult.Failure("选课名单数据格式异常（课程名称为空），已保留原有数据，请稍后重试。")
        }
        return ZfRowsResult.Data(parsed, explicitRows = true)
    }

    /** 保持 ZfClient 调用签名；解析失败抛 AppError.Parse，绝不把失败响应当作“无选课/空课表”。 */
    fun parseEnrolledCoursesJson(raw: String): List<ZfEnrolledCourse> =
        when (val result = parseEnrolledCoursesChecked(raw)) {
            is ZfRowsResult.Data -> result.value
            is ZfRowsResult.Failure -> throw com.japt.pocket.v2.core.error.AppError.Parse(result.message)
        }

    /** 严格解析评教任务：显式 rows=[] → Data(0)；空体/非 JSON/业务失败/字段异常 → Failure。 */
    fun parseEvalPendingChecked(raw: String): ZfRowsResult<Int> {
        val root = when (val checked = checkedRoot(raw, "评教任务")) {
            is ZfRowsResult.Failure -> return checked
            is ZfRowsResult.Data -> checked.value.first
        }
        val rowObjects = collectRowObjects(root)
        val rows = JsonTree.pickRows(root) { it.hasAny(*EVAL_KEYS) }
        if (rowObjects.isNotEmpty() && rows.isEmpty()) {
            return ZfRowsResult.Failure("评教任务数据格式异常（未识别到评教字段），暂无法确认待评教数量，请稍后重试。")
        }
        val count = rows.count { row ->
            val st = row.textOf("tjzt", "pjzt", "zt").orEmpty()
            !st.contains("已评") && !st.contains("已提交") && st != "1"
        }
        return ZfRowsResult.Data(count, explicitRows = true)
    }

    /** 保持 ZfClient 调用签名；解析失败抛 AppError.Parse，避免把失败响应当作“无待评教”。 */
    fun parseEvalPendingCount(raw: String): Int =
        when (val result = parseEvalPendingChecked(raw)) {
            is ZfRowsResult.Data -> result.value
            is ZfRowsResult.Failure -> throw com.japt.pocket.v2.core.error.AppError.Parse(result.message)
        }

    /** 严格解析学业预警：显式空 rows → Data(empty)；行字段异常/业务失败 → Failure。 */
    fun parseAcademicWarningsChecked(raw: String): ZfRowsResult<List<String>> {
        val root = when (val checked = checkedRoot(raw, "学业预警")) {
            is ZfRowsResult.Failure -> return checked
            is ZfRowsResult.Data -> checked.value.first
        }
        val rowObjects = collectRowObjects(root)
        val rows = JsonTree.pickRows(root) { it.hasAny(*WARNING_KEYS) }
        if (rowObjects.isNotEmpty() && rows.isEmpty()) {
            return ZfRowsResult.Failure("学业预警数据格式异常（未识别到预警字段），暂无法确认预警状态，请稍后重试。")
        }
        val parsed = rows.mapNotNull { row ->
            listOf(
                row.textOf("yjlxmc", "yjmc"),
                row.textOf("yjyy", "yjnr", "bz"),
                row.textOf("xnmc", "xnm"),
            ).filterNotNull().filter { it.isNotBlank() }.joinToString(" · ").takeIf { it.isNotBlank() }
        }
        if (rows.isNotEmpty() && parsed.isEmpty()) {
            return ZfRowsResult.Failure("学业预警数据格式异常（预警内容为空），暂无法确认预警状态，请稍后重试。")
        }
        return ZfRowsResult.Data(parsed, explicitRows = true)
    }

    /**
     * 解析 `N105505` 学业预警 JSON。接口在“无预警”时真实返回空体或字面量 null，这是合法空集合；
     * 其它空响应/非 JSON/业务失败/字段异常则抛出 AppError.Parse，由上层保留旧缓存并显示错误。
     */
    fun parseAcademicWarnings(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.isBlank() || trimmed == "null") return emptyList()
        return when (val result = parseAcademicWarningsChecked(trimmed)) {
            is ZfRowsResult.Data -> result.value
            is ZfRowsResult.Failure -> throw com.japt.pocket.v2.core.error.AppError.Parse(result.message)
        }
    }

    private fun parseTeacherFromJsxx(raw: String): String {
        if (raw.isBlank()) return ""
        return raw.split(';', '；', ',')
            .mapNotNull { part ->
                val segs = part.split('/').map { it.trim() }.filter { it.isNotEmpty() && it != "无" }
                when {
                    segs.size >= 2 -> segs[1]
                    segs.size == 1 -> segs[0]
                    else -> null
                }
            }
            .distinct()
            .joinToString("、")
    }

    private fun extractHiddenInput(html: String, idOrName: String): String? {
        val esc = Regex.escape(idOrName)
        val patterns = listOf(
            Regex("""(?i)<input[^>]*\b(?:id|name)\s*=\s*["']$esc["'][^>]*\bvalue\s*=\s*["']([^"']+)["']"""),
            Regex("""(?i)<input[^>]*\bvalue\s*=\s*["']([^"']+)["'][^>]*\b(?:id|name)\s*=\s*["']$esc["']"""),
        )
        return patterns.firstNotNullOfOrNull { it.find(html)?.groupValues?.getOrNull(1)?.trim() }
            ?.takeIf { it.isNotBlank() }
    }

    private fun extractSelectedOption(html: String, selectId: String): String? {
        val selectRe = Regex("""(?is)<select[^>]*(?:id|name)\s*=\s*["']?${Regex.escape(selectId)}["']?[^>]*>(.*?)</select>""")
        val body = selectRe.find(html)?.groupValues?.get(1) ?: return null
        val selectedRe = Regex("""(?is)<option[^>]*selected[^>]*>""")
        val tag = selectedRe.find(body)?.value ?: return null
        return Regex("""(?i)value\s*=\s*["']?([^"'>\s]+)""").find(tag)?.groupValues?.getOrNull(1)?.trim()
    }

    private fun parseSelectOptions(html: String, selectId: String): List<ZfRoomOption> {
        val selectRe = Regex("""(?is)<select[^>]*(?:id|name)\s*=\s*["']?${Regex.escape(selectId)}["']?[^>]*>(.*?)</select>""")
        val body = selectRe.find(html)?.groupValues?.get(1) ?: return emptyList()
        val optRe = Regex("""(?is)<option([^>]*)>(.*?)</option>""")
        return optRe.findAll(body).mapNotNull { m ->
            val attrs = m.groupValues[1]
            val label = stripTags(m.groupValues[2]).trim()
            val code = Regex("""(?i)value\s*=\s*["']([^"']*)["']""").find(attrs)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (label.isBlank()) null else ZfRoomOption(code, label)
        }.distinctBy { it.code }.toList()
    }

    private fun stripTags(raw: String): String =
        raw.replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}
