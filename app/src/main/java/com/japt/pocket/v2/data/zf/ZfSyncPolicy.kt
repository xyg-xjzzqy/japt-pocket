package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.domain.schedule.TimeTable
import java.time.LocalDate

/** 一次同步的“目标学期”：教务当前真实学年/学期，与本地当前 active 学期相互独立。 */
data class ZfSyncTarget(
    val xnm: String,
    val xqm: String,
    val name: String,
    val term: Int,
)

data class ZfSemesterPlan(
    val semester: Semester,
    val isNew: Boolean,
    val changed: Boolean,
)

/** 同步目标识别与学期元数据校准的纯逻辑（不访问网络/数据库，可单测）。 */
object ZfSyncPolicy {

    /** 教务当前学期必须是可识别的“学年 + 学期码”；识别不了就失败，绝不回落旧 active 当作目标。 */
    fun isRecognizableLiveTerm(liveTerm: Pair<String, String>?): Boolean {
        if (liveTerm == null) return false
        val year = liveTerm.first.trim().substringBefore('-')
        val term = ZfGradeParser.normalizeXqm(liveTerm.second)
        return year.length == 4 && year.all(Char::isDigit) && term in setOf("3", "12", "16")
    }

    /**
     * 目标学期只由教务真实学期决定；读取失败时才回落到本地 active 学期（此时二者同一，不会改坏旧学期）。
     * 本地 active 只作为回落依据，绝不因为“目标不同”而被改名/改 term。
     */
    fun resolveTarget(liveTerm: Pair<String, String>?, active: Semester, fallbackYear: Int): ZfSyncTarget {
        val liveYear = liveTerm?.first?.trim()?.substringBefore('-')
            ?.takeIf { it.length == 4 && it.all(Char::isDigit) }
        val baseYear = active.name.trim().substringBefore('-')
            .takeIf { it.length == 4 && it.all(Char::isDigit) }
        val xnm = liveYear ?: baseYear ?: fallbackYear.toString()
        val liveXqm = liveTerm?.second?.trim()?.let(ZfGradeParser::normalizeXqm)
            ?.takeIf { it in setOf("3", "12", "16") }
        val xqm = liveXqm ?: Semester.xqmBitFromTerm(active.term).toString()
        val yearInt = xnm.toIntOrNull()
        val name = if (yearInt != null) "$yearInt-${yearInt + 1}" else active.name
        val bit = xqm.toIntOrNull() ?: Semester.xqmBitFromTerm(active.term)
        return ZfSyncTarget(
            xnm = xnm,
            xqm = xqm,
            name = name,
            term = Semester.termFromXqmBit(bit),
        )
    }

    fun calendarMatchesTarget(cal: ZfCalendarInfo?, target: ZfSyncTarget): Boolean {
        if (cal == null) return false
        val cy = cal.xnm.trim().substringBefore('-')
        val cqRaw = cal.xqm.trim()
        val cq = ZfGradeParser.normalizeXqm(cqRaw) ?: cqRaw
        // 至少要有一个可识别的学年/学期标识，不能把“两个字段都缺失”的未知校历当成任意目标学期。
        return (cy.isNotBlank() || cq.isNotBlank()) &&
            (cy.isBlank() || cy == target.xnm) &&
            (cq.isBlank() || cq == target.xqm)
    }

    /**
     * 计算目标学期的元数据写入计划：
     * - 已存在同名同 term 的学期 → 只校准它的 startDate/totalWeeks，是否 active 严格取决于当前 active 是否就是它；
     * - 不存在（新学期）→ 新建 isActive=false 的学期，旧 active 与旧学期课程完全不动；
     * - 教务校历缺失/日期非法/不属于目标学期时保留该学期原有起止设置，不拿旧 active 的字段来填。
     */
    fun reconcile(
        existing: List<Semester>,
        active: Semester?,
        target: ZfSyncTarget,
        calendar: ZfCalendarInfo?,
        today: LocalDate = LocalDate.now(),
    ): ZfSemesterPlan {
        val activeId = active?.id?.takeIf { it > 0L }
        val existingTarget = existing
            .filter { it.name.trim() == target.name && it.term == target.term }
            .sortedWith(
                compareByDescending<Semester> { activeId != null && it.id == activeId }
                    .thenByDescending { it.isActive }
                    .thenByDescending { it.id },
            )
            .firstOrNull()
        val base = existingTarget ?: Semester(
            id = 0L,
            name = target.name,
            term = target.term,
            startDate = defaultStartDate(target),
            totalWeeks = 18,
            isActive = false,
        )
        val usableCalendar = calendar?.takeIf { calendarMatchesTarget(it, target) }
        val calStart = usableCalendar?.startDate?.trim()
            ?.takeIf { it.isNotBlank() && TimeTable.parseDate(it) != null }
        val calWeeks = usableCalendar?.totalWeeks?.takeIf { it in 1..30 }
        val staysActive = existingTarget != null && (
            (activeId != null && existingTarget.id == activeId) ||
                (activeId == null && existingTarget.isActive)
            )
        // 新建学期永远不自动激活；已有学期只校准课历字段，不改 name/term/isActive 归属其它学期。
        val desired = base.copy(
            startDate = calStart ?: base.startDate,
            totalWeeks = calWeeks ?: base.totalWeeks,
            isActive = staysActive,
        )
        return ZfSemesterPlan(
            semester = desired,
            isNew = existingTarget == null,
            changed = existingTarget == null || desired != existingTarget,
        )
    }

    private fun defaultStartDate(target: ZfSyncTarget): String {
        val y = target.name.substringBefore('-').toIntOrNull() ?: return ""
        return if (target.term == 1) "$y-09-01" else "${y + 1}-03-02"
    }
}
