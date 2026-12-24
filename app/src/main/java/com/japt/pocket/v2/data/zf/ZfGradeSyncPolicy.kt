package com.japt.pocket.v2.data.zf

import kotlinx.coroutines.CancellationException

/**
 * 成绩统计与缓存写入策略（纯逻辑，可单测）：
 * - 展示保留全部原始成绩行；统计/等级分布按“课程”去重，同一课程多次修读（正常/补考/重修）只取一条有效成绩；
 * - 有效成绩优先通过记录，其次未知状态、不及格；同级取分数/绩点更高者，再相同取较新的记录；
 * - 缓存写入先构造完整计划，由 [GradeCacheCommitter] 统一提交，任一步失败回滚到旧快照，成功后才由 UI 更新状态。
 */
object ZfGradeSyncPolicy {
    const val KEY_LATEST = "grades_latest"

    /** 选择器可能来自旧版本缓存（xqm=1/2）；读写缓存前统一成正方规范代码（3/12/16），避免同一条缓存双份。 */
    fun cacheKey(opt: ZfSemesterOption): String {
        val canonical = canonicalSemester(opt)
        return termCacheKey(canonical.xnm, canonical.xqm)
    }

    fun canonicalSemester(opt: ZfSemesterOption): ZfSemesterOption {
        if (opt.isAll) return ZfSemesterOption.ALL
        val year = opt.xnm.trim()
        val term = ZfGradeParser.normalizeXqm(opt.xqm) ?: opt.xqm.trim()
        return ZfSemesterOption(year, term)
    }

    fun termCacheKey(xnm: String, xqm: String): String = "grades_${xnm}_${xqm}"

    fun effectiveGrades(grades: List<ZfGrade>): List<ZfGrade> {
        if (grades.size <= 1) return grades
        val groups = LinkedHashMap<String, MutableList<ZfGrade>>()
        grades.forEach { g -> groups.getOrPut(courseIdentity(g)) { mutableListOf() } += g }
        return groups.values.map { attempts ->
            if (attempts.size == 1) {
                attempts.first()
            } else {
                attempts.withIndex().maxWithOrNull(
                    compareBy<IndexedValue<ZfGrade>>(
                        { attemptRank(it.value) },
                        { scoreRank(it.value) },
                        { it.value.gradePoint ?: -1.0 },
                        { it.index },
                    ),
                )!!.value
            }
        }
    }

    fun stats(grades: List<ZfGrade>): GradeStats {
        val effective = effectiveGrades(grades)
        var creditTotal = 0.0
        var creditEarned = 0.0
        var failed = 0
        var unknown = 0
        var weightedSum = 0.0
        var weightedCredit = 0.0
        var gpSum = 0.0
        var gpCredit = 0.0
        effective.forEach { g ->
            val credit = (g.credit ?: 0.0).coerceAtLeast(0.0)
            creditTotal += credit
            when (g.passed) {
                true -> creditEarned += credit
                false -> failed += 1
                null -> unknown += 1
            }
            val score = g.score ?: GradeScale.estimatedScore(g.scoreText)
            if (score != null && credit > 0) {
                weightedSum += score * credit
                weightedCredit += credit
            }
            val gp = g.gradePoint
            if (gp != null && credit > 0) {
                gpSum += gp * credit
                gpCredit += credit
            }
        }
        return GradeStats(
            count = effective.size,
            creditTotal = round1(creditTotal),
            creditEarned = round1(creditEarned),
            weightedAvg = if (weightedCredit > 0) round2(weightedSum / weightedCredit) else null,
            gpa = if (gpCredit > 0) round2(gpSum / gpCredit) else null,
            failedCount = failed,
            unknownCount = unknown,
        )
    }

    /** “全部学期 + 按学期拆分 + 最新快照”的完整写入计划；最新快照放最后，失败时一并回滚。 */
    fun planAllCaches(grades: List<ZfGrade>, now: Long): List<Pair<String, GradeSnapshot>> {
        val out = mutableListOf<Pair<String, GradeSnapshot>>()
        val allSnap = GradeSnapshot("", "", grades)
        out += termCacheKey("", "") to allSnap
        val grouped = grades.groupBy { g ->
            val y = g.xnm.trim()
            val q = ZfGradeParser.normalizeXqm(g.xqm).orEmpty()
            if (y.toIntOrNull() != null && q.isNotBlank()) ZfSemesterOption(y, q) else null
        }
        grouped.forEach { (opt, rows) ->
            if (opt != null && rows.isNotEmpty()) {
                val canonical = canonicalSemester(opt)
                out += cacheKey(canonical) to GradeSnapshot(canonical.xnm, canonical.xqm, rows)
            }
        }
        out += KEY_LATEST to allSnap
        return out
    }

    fun planSelectedCaches(target: ZfSemesterOption, grades: List<ZfGrade>): List<Pair<String, GradeSnapshot>> {
        val canonical = canonicalSemester(target)
        val snap = GradeSnapshot(canonical.xnm, canonical.xqm, grades)
        return listOf(cacheKey(target) to snap, KEY_LATEST to snap)
    }

    fun planFallbackCache(target: ZfSemesterOption, grades: List<ZfGrade>): List<Pair<String, GradeSnapshot>> {
        val canonical = canonicalSemester(target)
        val snap = GradeSnapshot(canonical.xnm, canonical.xqm, grades)
        return listOf(cacheKey(target) to snap, KEY_LATEST to snap)
    }

    private fun courseIdentity(g: ZfGrade): String {
        val code = g.code.trim().uppercase()
        if (code.isNotEmpty()) return "code:$code"
        val name = g.name.filter { it.isLetterOrDigit() }.lowercase()
        // 同一门课重修时 teacher 可能不同（甚至为空），按名称归并才能避免双计；展示仍保留全部原始行。
        if (name.isNotEmpty()) return "name:$name"
        val teacher = g.teacher.filter { it.isLetterOrDigit() }.lowercase()
        return "teacher:$teacher"
    }

    /**
     * 同课程多次修读时先看是否通过，已通过优先于未通过/未知；
     * 同一通过状态下由 [scoreRank] 取最高成绩，不因“重修/补考”标签而无依据地降低已被认可的分数。
     */
    private fun attemptRank(g: ZfGrade): Int {
        return when (g.passed) {
            true -> 3
            null -> 2
            false -> 1
        }
    }

    private fun scoreRank(g: ZfGrade): Double =
        g.score ?: GradeScale.estimatedScore(g.scoreText) ?: -1.0

    private fun round1(v: Double): Double = Math.round(v * 10.0) / 10.0
    private fun round2(v: Double): Double = Math.round(v * 100.0) / 100.0
}

/**
 * 事务式缓存提交器：写入前读取全部旧值，任意写入抛错（含非取消异常）时把已写键恢复成旧快照/旧值不存在则删除。
 * 只在取得锁后由调用方以 NonCancellable 执行提交段，取消发生在提交前不会触碰缓存。
 */
class GradeCacheCommitter(
    private val read: suspend (String) -> CachedGradeSnapshot?,
    private val write: suspend (String, GradeSnapshot, Long) -> Unit,
    private val remove: suspend (String) -> Unit,
) {
    data class CachedGradeSnapshot(val snapshot: GradeSnapshot, val updatedAtMillis: Long)

    suspend fun commit(
        plan: List<Pair<String, GradeSnapshot>>,
        now: Long,
        canRollback: () -> Boolean = { true },
        stillValid: () -> Boolean = { true },
    ): Result<Unit> {
        if (plan.isEmpty()) return Result.success(Unit)
        if (!stillValid()) return Result.failure(CancellationException("成绩同步已被新的请求取代"))
        val backups = ArrayList<Pair<String, CachedGradeSnapshot?>>(plan.size)
        for ((key, _) in plan) {
            if (!stillValid()) return Result.failure(CancellationException("成绩同步已被新的请求取代"))
            backups += key to read(key)
        }
        var written = 0
        try {
            for ((key, snap) in plan) {
                // 提交中途若用户已切换学期/发起新同步，立即中止并回滚，绝不让旧请求覆盖新选择。
                if (!stillValid()) throw CancellationException("成绩同步已被新的请求取代")
                write(key, snap, now)
                written += 1
            }
            if (!stillValid()) throw CancellationException("成绩同步已被新的请求取代")
            return Result.success(Unit)
        } catch (e: Throwable) {
            var rollbackError: Throwable? = null
            for (i in 0 until written) {
                val (key, old) = backups[i]
                // 账号换主后旧备份已经不属于当前用户，绝不能用它“恢复”新账号的缓存。
                if (!canRollback()) break
                try {
                    if (old == null) remove(key) else write(key, old.snapshot, old.updatedAtMillis)
                } catch (t: Throwable) {
                    if (rollbackError == null) rollbackError = t
                }
            }
            if (rollbackError != null) e.addSuppressed(rollbackError)
            return Result.failure(e)
        }
    }
}
