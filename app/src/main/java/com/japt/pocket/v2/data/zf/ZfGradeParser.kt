package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.json.JsonTree.hasAny
import com.japt.pocket.v2.core.json.JsonTree.pickRows
import com.japt.pocket.v2.core.json.JsonTree.textOf
import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.core.json.AppJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.LocalDate

object ZfGradeParser {
    private val json = AppJson.Lenient

    private val NAME_KEYS = arrayOf("kcmc", "KCMC", "kcmc_name", "coursename", "COURSENAME")
    private val CODE_KEYS = arrayOf("kch", "KCH", "kch_id", "kchm")
    private val TEACHER_KEYS = arrayOf("jsxm", "JSXM", "jsxx", "skjsxm", "teacher")
    private val SCORE_KEYS = arrayOf("bfzcj", "zpcj", "cj", "zzcj", "zscj", "cjmc", "cj_name")
    private val GPA_KEYS = arrayOf("jd", "JD", "xfjd", "gradePoint")
    private val CREDIT_KEYS = arrayOf("xf", "XF", "credit", "xf_id")
    // 优先读取可读的考试性质文案；部分班级接口同时给出数值代码 ksxz（如 1/2），不能被它遮住“重修/补考”。
    private val EXAM_KEYS = arrayOf("ksxzmc", "ksxzmc_name", "KSXZ", "ksxz", "ksxzdm")
    private val COURSE_TYPE_KEYS = arrayOf("kcxzmc", "kcxz", "kclbmc", "kklxmc", "kcxzdm")
    private val COLLEGE_KEYS = arrayOf("kkbmmc", "yxmc", "kkbm", "kkbmmc_name")
    private val NOTE_KEYS = arrayOf("bz", "cjbz", "BZ", "fxbj")
    private val XNM_KEYS = arrayOf("xnm", "XNM", "xnmmc")
    private val XQM_KEYS = arrayOf("xqm", "XQM", "xqmmc")

    private val LABELS = mapOf(
        "kcmc" to "课程名称", "kch" to "课程号", "jsxm" to "任课教师", "bfzcj" to "百分制成绩",
        "cj" to "成绩", "jd" to "绩点", "xf" to "学分", "ksxzmc" to "考试性质",
        "kcxzmc" to "课程性质", "kkbmmc" to "开课学院", "jxbmc" to "教学班",
        "qzscj" to "期中成绩", "qmcj" to "期末成绩", "syqcj" to "实验成绩", "cdxqmc" to "修读校区",
    )

    private val CONSUMED: Set<String> = buildSet {
        addAll(NAME_KEYS); addAll(CODE_KEYS); addAll(TEACHER_KEYS); addAll(SCORE_KEYS)
        addAll(GPA_KEYS); addAll(CREDIT_KEYS); addAll(EXAM_KEYS); addAll(COURSE_TYPE_KEYS)
        addAll(COLLEGE_KEYS); addAll(NOTE_KEYS); addAll(XNM_KEYS); addAll(XQM_KEYS)
    }

    private val INTERNAL_KEYS = setOf(
        "rownum_", "pageable", "queryModel", "localeKey", "listnav", "totalResult",
        "currentPage", "currentResult", "entityOrField", "limit", "offset", "pageNo",
        "pageSize", "showCount", "sorts", "totalCount", "totalPage", "time", "nd",
        "xm", "xh", "xh_id", "xj_id", "tjbz",
    )

    fun parse(raw: String): List<ZfGrade> =
        runCatching { json.parseToJsonElement(raw) }.getOrNull()?.let(::parseElement).orEmpty()

    fun parseElement(root: JsonElement): List<ZfGrade> =
        pickRows(root) { it.hasAny(*NAME_KEYS) }.mapNotNull(::rowToGrade)

    /**
     * 严格解析成绩响应：空白/非 JSON/业务失败/无数据容器 → Failure，绝不当作“真实无成绩”。
     * 显式空数组或 total=0 才返回 Data(emptyList(), explicitRows=true)。
     */
    fun parseChecked(raw: String): ZfRowsResult<List<ZfGrade>> {
        if (raw.isBlank()) return ZfRowsResult.Failure("教务返回了空响应，可能登录已失效，请重新登录后重试。")
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull()
            ?: return ZfRowsResult.Failure("成绩数据解析失败（响应不是 JSON，可能登录已失效或教务接口变更）。")
        if (root !is JsonObject && root !is JsonArray) {
            ZfResponseChecks.businessFailure(root, hasRows = false)?.let { return ZfRowsResult.Failure(it) }
            return ZfRowsResult.Failure("成绩数据格式异常，未更新成绩与缓存。")
        }
        val parsed = runCatching { parseElement(root) }.getOrNull()
            ?: return ZfRowsResult.Failure("成绩数据解析失败，未更新成绩与缓存。")
        ZfResponseChecks.businessFailure(root, parsed.isNotEmpty())?.let { return ZfRowsResult.Failure(it) }
        val explicit = ZfResponseChecks.hasAnyArray(root) || ZfResponseChecks.totalIsZero(root)
        if (parsed.isEmpty() && !explicit) {
            return ZfRowsResult.Failure("教务响应中未找到成绩列表，可能登录已失效或接口变更，已保留原成绩缓存。")
        }
        // 显式给出了记录却一条都识别不出来（字段改名/错误结构）：不是真实空成绩，不能覆盖旧缓存。
        if (parsed.isEmpty() && collectRowObjects(root).isNotEmpty()) {
            return ZfRowsResult.Failure("成绩数据格式异常（未识别到课程字段），已保留原成绩缓存，请稍后重试。")
        }
        return ZfRowsResult.Data(parsed, explicitRows = explicit)
    }

    private fun collectRowObjects(node: JsonElement): List<JsonObject> = when (node) {
        is JsonArray -> node.filterIsInstance<JsonObject>()
        is JsonObject -> node.flatMap { (key, value) ->
            when {
                key in ZfResponseChecks.ROW_CONTAINER_KEYS && value is JsonArray -> value.filterIsInstance<JsonObject>()
                value is JsonObject || value is JsonArray -> collectRowObjects(value)
                else -> emptyList()
            }
        }
        else -> emptyList()
    }

    /** 统计按课程去重，正常/补考/重修多次记录不重复计入。 */
    fun stats(grades: List<ZfGrade>): GradeStats = ZfGradeSyncPolicy.stats(grades)

    /** 按课程去重后的有效成绩（用于统计与等级分布；原始明细列表不受影响）。 */
    fun effectiveGrades(grades: List<ZfGrade>): List<ZfGrade> = ZfGradeSyncPolicy.effectiveGrades(grades)

    fun parseSemesters(html: String): List<ZfSemesterOption> {
        // 页面 value 可能是 3/12/16，也可能是旧版 1/2 或直接是“第一学期”等文案；统一归一成正方规范代码。
        val xnms = optionsOf(html, "xnm").mapNotNull { (raw, label) ->
            val year = listOf(raw, label).firstOrNull { candidate ->
                val y = candidate.trim().substringBefore('-')
                y.length == 4 && y.all(Char::isDigit)
            }?.trim()?.substringBefore('-') ?: return@mapNotNull null
            year to label
        }.distinctBy { it.first }
        val xqms = optionsOf(html, "xqm").mapNotNull { (raw, label) ->
            val code = normalizeXqm(raw) ?: normalizeXqm(label) ?: return@mapNotNull null
            code to label
        }.distinctBy { it.first }
        if (xnms.isEmpty() || xqms.isEmpty()) return emptyList()
        val pairs = xnms.flatMap { y -> xqms.map { q -> ZfSemesterOption(y.first, q.first) } }
            .distinctBy { it.key }
            .sortedWith(
                compareByDescending<ZfSemesterOption> { it.xnm.toIntOrNull() ?: 0 }
                    .thenByDescending { it.xqm.toIntOrNull() ?: 0 },
            )
        return listOf(ZfSemesterOption.ALL) + pairs
    }

    /** 推算当前实际所处学期（9-1月为第1学期 xqm=3，2-8月为第2学期 xqm=12）。 */
    fun currentSemester(now: LocalDate = CampusTime.today()): ZfSemesterOption {
        val start = currentAcademicYear(now)
        val xqm = if (now.monthValue in 2..8) "12" else "3"
        return ZfSemesterOption(start.toString(), xqm)
    }

    /** 本地兜底学期列表：「全部学期」置顶，其次按时间倒序仅列已开始的当前与历史学期，避免默认落到未来空学期。 */
    fun fallbackSemesters(now: LocalDate = CampusTime.today(), years: Int = 4): List<ZfSemesterOption> {
        val start = currentAcademicYear(now)
        val inSecondTerm = now.monthValue in 2..8
        val list = mutableListOf(ZfSemesterOption.ALL)
        for (y in start downTo start - years + 1) {
            if (y < start || inSecondTerm) {
                list += ZfSemesterOption(y.toString(), "12")
            }
            list += ZfSemesterOption(y.toString(), "3")
        }
        return list
    }

    /** 从全部学期成绩中反推真实有成绩的学期列表（按时间倒序）。 */
    fun extractSemestersFromGrades(grades: List<ZfGrade>): List<ZfSemesterOption> =
        grades.mapNotNull { g ->
            val y = g.xnm.trim().takeIf { it.toIntOrNull() != null } ?: return@mapNotNull null
            val q = normalizeXqm(g.xqm) ?: return@mapNotNull null
            ZfSemesterOption(y, q)
        }.distinctBy { it.key }
            .sortedWith(
                compareByDescending<ZfSemesterOption> { it.xnm.toIntOrNull() ?: 0 }
                    .thenByDescending { it.xqm.toIntOrNull() ?: 0 },
            )

    fun normalizeXqm(raw: String): String? = when (raw.trim()) {
        "3", "1", "第一学期", "第1学期" -> "3"
        "12", "2", "第二学期", "第2学期" -> "12"
        "16", "3学期", "第三学期", "第3学期" -> "16"
        else -> null
    }

    fun currentAcademicYear(now: LocalDate = CampusTime.today()): Int =
        if (now.monthValue >= 9) now.year else now.year - 1

    private fun rowToGrade(row: JsonObject): ZfGrade? {
        val name = row.textOf(*NAME_KEYS)?.trim().orEmpty()
        if (name.isEmpty()) return null
        val scoreText = row.textOf(*SCORE_KEYS)?.trim().orEmpty()
        val extra = row.entries
            .filter { (k, v) -> k !in CONSUMED && k !in INTERNAL_KEYS && valueOf(v).isNotBlank() }
            .map { (k, v) -> GradeField(LABELS[k] ?: k, valueOf(v).take(200)) }
        return ZfGrade(
            name = name,
            code = row.textOf(*CODE_KEYS).orEmpty(),
            teacher = row.textOf(*TEACHER_KEYS).orEmpty(),
            scoreText = scoreText,
            score = scoreText.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 },
            gradePoint = row.textOf(*GPA_KEYS)?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 },
            credit = row.textOf(*CREDIT_KEYS)?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 },
            examType = row.textOf(*EXAM_KEYS).orEmpty(),
            courseType = row.textOf(*COURSE_TYPE_KEYS).orEmpty(),
            college = row.textOf(*COLLEGE_KEYS).orEmpty(),
            note = row.textOf(*NOTE_KEYS).orEmpty(),
            xnm = row.textOf(*XNM_KEYS).orEmpty(),
            xqm = row.textOf(*XQM_KEYS).orEmpty(),
            extra = extra,
        )
    }

    private fun valueOf(element: JsonElement): String = when (element) {
        is JsonPrimitive -> element.contentOrNull.orEmpty().trim()
        is JsonArray -> element.mapNotNull { valueOf(it).takeIf { s -> s.isNotBlank() } }.joinToString("、")
        is JsonObject -> element.entries.mapNotNull { (k, v) ->
            valueOf(v).takeIf { it.isNotBlank() }?.let { "$k=$it" }
        }.joinToString("、")
    }

    private fun optionsOf(html: String, target: String): List<Pair<String, String>> {
        val selectRe = Regex("(?is)<select[^>]*(?:id|name)\\s*=\\s*[\"']?${Regex.escape(target)}[\"']?[^>]*>(.*?)</select>")
        val body = selectRe.find(html)?.groupValues?.get(1) ?: return emptyList()
        val optionRe = Regex("(?is)<option[^>]*>(.*?)</option>")
        return optionRe.findAll(body).mapNotNull { m ->
            val tag = m.value.substringBefore('>')
            val label = m.groupValues[1].replace(Regex("(?is)<[^>]+>"), " ").replace("&nbsp;", " ").trim()
            val value = Regex("""(?i)value\s*=\s*["']?([^"'>\s]+)""").find(tag)?.groupValues?.get(1) ?: label
            if (value.isBlank()) null else value to label
        }.distinctBy { it.first }.toList()
    }

}
