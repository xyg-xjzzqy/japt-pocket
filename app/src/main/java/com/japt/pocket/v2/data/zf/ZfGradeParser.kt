package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.json.JsonTree.hasAny
import com.japt.pocket.v2.core.json.JsonTree.pickRows
import com.japt.pocket.v2.core.json.JsonTree.textOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.LocalDate

object ZfGradeParser {
    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    private val NAME_KEYS = arrayOf("kcmc", "KCMC", "kcmc_name", "coursename", "COURSENAME")
    private val CODE_KEYS = arrayOf("kch", "KCH", "kch_id", "kchm")
    private val TEACHER_KEYS = arrayOf("jsxm", "JSXM", "jsxx", "skjsxm", "teacher")
    private val SCORE_KEYS = arrayOf("bfzcj", "zpcj", "cj", "zzcj", "zscj", "cjmc", "cj_name")
    private val GPA_KEYS = arrayOf("jd", "JD", "xfjd", "gradePoint")
    private val CREDIT_KEYS = arrayOf("xf", "XF", "credit", "xf_id")
    private val EXAM_KEYS = arrayOf("ksxz", "ksxzmc", "KSXZ", "ksxzdm", "ksxzmc_name")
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

    fun stats(grades: List<ZfGrade>): GradeStats {
        var creditTotal = 0.0
        var creditEarned = 0.0
        var failed = 0
        var unknown = 0
        var weightedSum = 0.0
        var weightedCredit = 0.0
        var gpSum = 0.0
        var gpCredit = 0.0

        grades.forEach { g ->
            val credit = g.credit ?: 0.0
            creditTotal += credit
            when (g.passed) {
                true -> creditEarned += credit
                false -> failed += 1
                null -> unknown += 1
            }
            val effective = g.score ?: GradeScale.estimatedScore(g.scoreText)
            if (effective != null && credit > 0) {
                weightedSum += effective * credit
                weightedCredit += credit
            }
            val gp = g.gradePoint
            if (gp != null && credit > 0) {
                gpSum += gp * credit
                gpCredit += credit
            }
        }
        return GradeStats(
            count = grades.size,
            creditTotal = round1(creditTotal),
            creditEarned = round1(creditEarned),
            weightedAvg = if (weightedCredit > 0) round2(weightedSum / weightedCredit) else null,
            gpa = if (gpCredit > 0) round2(gpSum / gpCredit) else null,
            failedCount = failed,
            unknownCount = unknown,
        )
    }

    fun parseSemesters(html: String): List<ZfSemesterOption> {
        val xnms = optionsOf(html, "xnm").filter { it.first.toIntOrNull() != null }
        val xqms = optionsOf(html, "xqm").filter { it.first in setOf("3", "12", "16") }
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
    fun currentSemester(now: LocalDate = LocalDate.now()): ZfSemesterOption {
        val start = currentAcademicYear(now)
        val xqm = if (now.monthValue in 2..8) "12" else "3"
        return ZfSemesterOption(start.toString(), xqm)
    }

    /** 本地兜底学期列表：「全部学期」置顶，其次按时间倒序仅列已开始的当前与历史学期，避免默认落到未来空学期。 */
    fun fallbackSemesters(now: LocalDate = LocalDate.now(), years: Int = 4): List<ZfSemesterOption> {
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

    fun currentAcademicYear(now: LocalDate = LocalDate.now()): Int =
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
            score = scoreText.toDoubleOrNull(),
            gradePoint = row.textOf(*GPA_KEYS)?.trim()?.toDoubleOrNull(),
            credit = row.textOf(*CREDIT_KEYS)?.trim()?.toDoubleOrNull(),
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

    private fun round1(v: Double): Double = Math.round(v * 10.0) / 10.0
    private fun round2(v: Double): Double = Math.round(v * 100.0) / 100.0
}
