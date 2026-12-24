package com.japt.pocket.v2.data.zf

import kotlinx.serialization.Serializable

@Serializable
data class GradeField(val label: String, val value: String)

@Serializable
data class ZfGrade(
    val name: String,
    val code: String = "",
    val teacher: String = "",
    val scoreText: String = "",
    val score: Double? = null,
    val gradePoint: Double? = null,
    val credit: Double? = null,
    val examType: String = "",
    val courseType: String = "",
    val college: String = "",
    val note: String = "",
    val xnm: String = "",
    val xqm: String = "",
    val extra: List<GradeField> = emptyList(),
) {
    val passed: Boolean? get() = GradeScale.passed(score, scoreText)
    private val attemptText: String
        get() = buildString {
            append(examType).append(' ').append(note)
            extra.forEach { append(' ').append(it.label).append(':').append(it.value) }
        }
    /** 补考（正常考试未通过后的补考记录）。 */
    val isMakeup: Boolean get() = attemptText.contains("补考")
    /** 重修（整门课程重新修读的记录）。 */
    val isRetakeCourse: Boolean get() = attemptText.contains("重修")
    val isRetake: Boolean get() = isMakeup || isRetakeCourse
    val isNormalAttempt: Boolean get() = !isRetake
    /** 展示用：区分正常考试、补考与重修。 */
    val attemptLabel: String
        get() = when {
            isRetakeCourse && isMakeup -> "重修/补考"
            isRetakeCourse -> "重修"
            isMakeup -> "补考"
            else -> "正常考试"
        }
    val scoreLabel: String get() = scoreText.ifBlank { "—" }
}

object GradeScale {
    private val NEGATIVE = arrayOf(
        "不及格", "不合格", "不通过", "未通过", "没通过", "没有通过", "未能通过", "未获通过",
        "不予通过", "未及格", "未合格", "没过", "未过", "差",
    )
    private val POSITIVE = arrayOf("优秀", "良好", "中等", "及格", "合格", "通过", "优", "良", "中")
    private val NEUTRAL = arrayOf("缺考", "缺勤", "缓考", "免修", "未修", "作弊", "违纪", "取消考试", "待定")
    const val PASS_LINE = 60.0

    fun passed(score: Double?, text: String): Boolean? {
        val t = text.trim()
        if (t.isNotEmpty()) {
            if (NEUTRAL.any { t.contains(it) }) return null
            if (NEGATIVE.any { t.contains(it) }) return false
            if (POSITIVE.any { t.contains(it) }) return true
        }
        return score?.let { it >= PASS_LINE }
    }

    fun estimatedScore(text: String): Double? {
        val t = text.trim()
        if (t.isEmpty()) return null
        if (NEUTRAL.any { t.contains(it) } || NEGATIVE.any { t.contains(it) }) return null
        if (t.contains("优秀") || t == "优") return 95.0
        if (t.contains("良好") || t == "良") return 85.0
        if (t.contains("中等") || t == "中") return 75.0
        if (t.contains("及格") || t.contains("合格") || t.contains("通过")) return 65.0
        return null
    }
}

@Serializable
data class ZfSemesterOption(val xnm: String, val xqm: String) {
    val isAll: Boolean get() = xnm.isBlank() && xqm.isBlank()
    val key: String get() = "$xnm/$xqm"
    val label: String get() = labelOf(xnm, xqm)
    val shortLabel: String get() = shortOf(xnm, xqm)

    companion object {
        val ALL = ZfSemesterOption("", "")

        fun termName(xqm: String): String {
            val raw = xqm.trim()
            return when (ZfGradeParser.normalizeXqm(raw)) {
                "3" -> "第1学期"
                "12" -> "第2学期"
                "16" -> "第3学期"
                else -> if (raw.isBlank()) "" else "学期$raw"
            }
        }

        fun labelOf(xnm: String, xqm: String): String {
            if (xnm.isBlank() && xqm.isBlank()) return "全部学期"
            val term = termName(xqm)
            val y = xnm.trim().toIntOrNull()
            val year = if (y == null) "" else "$y-${y + 1}"
            return listOf(year, term).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "全部学期" }
        }

        fun shortOf(xnm: String, xqm: String): String {
            if (xnm.isBlank() && xqm.isBlank()) return "全部"
            val y = xnm.trim().toIntOrNull()
            val span = if (y == null) "" else "${y % 100}-${(y + 1) % 100}"
            val rawTerm = xqm.trim()
            val term = when (ZfGradeParser.normalizeXqm(rawTerm)) {
                "3" -> "上"
                "12" -> "下"
                "16" -> "小"
                else -> rawTerm
            }
            return listOf(span, term).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "全部" }
        }
    }
}

data class GradeStats(
    val count: Int = 0,
    val creditTotal: Double = 0.0,
    val creditEarned: Double = 0.0,
    val weightedAvg: Double? = null,
    val gpa: Double? = null,
    val failedCount: Int = 0,
    val unknownCount: Int = 0,
)

@Serializable
data class GradeSnapshot(
    val xnm: String,
    val xqm: String,
    val grades: List<ZfGrade>,
)
