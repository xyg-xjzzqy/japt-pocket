package com.japt.pocket.v2.data.zf

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ZfGradeSyncPolicyTest {

    private fun grade(
        name: String,
        code: String = "",
        score: Double,
        credit: Double = 3.0,
        gradePoint: Double? = null,
        examType: String = "正常考试",
        teacher: String = "",
        note: String = "",
        xnm: String = "2025",
        xqm: String = "3",
    ) = ZfGrade(
        name = name, code = code, teacher = teacher, scoreText = score.toString(),
        score = score, gradePoint = gradePoint, credit = credit, examType = examType,
        note = note, xnm = xnm, xqm = xqm,
    )

    @Test
    fun retakeAndMakeupAreNotDoubleCountedButRawRowsArePreserved() {
        val failed = grade("高等数学", code = "C001", score = 55.0, gradePoint = 0.0)
        val makeup = grade("高等数学", code = "C001", score = 82.0, gradePoint = 3.2, examType = "补考")
        val retake = grade(
            "高等数学", code = "C001", score = 78.0, gradePoint = 2.8,
            examType = "重修", teacher = "李老师",
        )
        val raw = listOf(failed, makeup, retake)

        assertEquals(3, raw.size)
        assertTrue(retake.isRetake)
        assertTrue(retake.isRetakeCourse)
        assertFalse(retake.isMakeup)
        assertEquals("重修", retake.attemptLabel)
        assertTrue(makeup.isMakeup)
        assertFalse(makeup.isRetakeCourse)
        assertEquals("补考", makeup.attemptLabel)
        assertTrue(failed.isNormalAttempt)
        assertEquals("正常考试", failed.attemptLabel)

        val effective = ZfGradeParser.effectiveGrades(raw)
        assertEquals(1, effective.size)
        // 多次修读只计一条：已通过记录中取最高成绩，不因重修标签丢掉更高的有效成绩。
        assertEquals(82.0, effective.first().score!!, 0.0001)

        val stats = ZfGradeParser.stats(raw)
        assertEquals(1, stats.count)
        assertEquals(3.0, stats.creditTotal, 0.0001)
        assertEquals(3.0, stats.creditEarned, 0.0001)
        assertEquals(0, stats.failedCount)
        assertEquals(82.0, stats.weightedAvg!!, 0.0001)
        assertEquals(3.2, stats.gpa!!, 0.0001)
        // 统计是纯函数，原始明细（页面展示用）一条不少、顺序不变。
        assertEquals(listOf(55.0, 82.0, 78.0), raw.map { it.score })
    }

    @Test
    fun retakeWithDifferentTeacherAndBlankCodeStillCountsOnce() {
        val first = grade("大学英语", score = 58.0, credit = 2.0, teacher = "王老师")
        val retake = grade("大学英语", score = 76.0, credit = 2.0, examType = "重修", teacher = "赵老师")
        val stats = ZfGradeSyncPolicy.stats(listOf(first, retake))
        assertEquals(1, stats.count)
        assertEquals(2.0, stats.creditEarned, 0.0001)
        assertEquals(0, stats.failedCount)
        assertEquals(76.0, stats.weightedAvg!!, 0.0001)
        assertEquals(2, listOf(first, retake).size)
    }

    @Test
    fun differentCoursesAreStillCountedSeparately() {
        val a = grade("高等数学", code = "C001", score = 90.0, credit = 4.0, gradePoint = 4.0)
        val b = grade("大学英语", code = "C002", score = 70.0, credit = 2.0, gradePoint = 2.0)
        val stats = ZfGradeSyncPolicy.stats(listOf(a, b))
        assertEquals(2, stats.count)
        assertEquals(6.0, stats.creditTotal, 0.0001)
        assertEquals((90.0 * 4 + 70.0 * 2) / 6.0, stats.weightedAvg!!, 0.01)
        assertEquals((4.0 * 4 + 2.0 * 2) / 6.0, stats.gpa!!, 0.01)
    }

    @Test
    fun unknownAndFailedAttemptsDoNotEarnCreditsOrBeatPassedOnes() {
        val unknown = grade("课程A", code = "A", score = 88.0, credit = 1.0).copy(scoreText = "待定", score = 88.0)
        val failed = grade("课程A", code = "A", score = 40.0, credit = 1.0)
        val passed = grade("课程A", code = "A", score = 61.0, credit = 1.0, examType = "补考")
        assertEquals(61.0, ZfGradeSyncPolicy.effectiveGrades(listOf(unknown, failed, passed)).single().score!!, 0.0001)
        assertEquals(1, ZfGradeSyncPolicy.stats(listOf(unknown, failed, passed)).count)
        val onlyFailed = ZfGradeSyncPolicy.stats(listOf(failed))
        assertEquals(1, onlyFailed.failedCount)
        assertEquals(0.0, onlyFailed.creditEarned, 0.0001)
        assertEquals(1.0, onlyFailed.creditTotal, 0.0001)
    }

    @Test
    fun higherScoringPassedAttemptStaysEffectiveWithoutDoubleCounting() {
        val normal = grade("线性代数", code = "M002", score = 92.0, credit = 3.0, gradePoint = 4.0)
        val makeup = grade("线性代数", code = "M002", score = 85.0, credit = 3.0, gradePoint = 3.5, examType = "补考")
        val retake = grade("线性代数", code = "M002", score = 68.0, credit = 3.0, gradePoint = 2.3, examType = "重修")
        val effective = ZfGradeParser.effectiveGrades(listOf(normal, makeup, retake))
        assertEquals(1, effective.size)
        assertEquals(92.0, effective.single().score!!, 0.0001)

        val stats = ZfGradeParser.stats(listOf(normal, makeup, retake))
        assertEquals(1, stats.count)
        assertEquals(3.0, stats.creditTotal, 0.0001)
        assertEquals(3.0, stats.creditEarned, 0.0001)
        assertEquals(92.0, stats.weightedAvg!!, 0.0001)
        assertEquals(4.0, stats.gpa!!, 0.0001)
        assertEquals(0, stats.failedCount)
        // 原始明细仍保留，用于展示每一次考试。
        assertEquals(listOf(92.0, 85.0, 68.0), listOf(normal, makeup, retake).map { it.score })
    }

    @Test
    fun failedRetakeDoesNotHideAnEarlierPass() {
        val passed = grade("概率论", code = "M003", score = 65.0, credit = 2.0, gradePoint = 1.5)
        val failedRetake = grade("概率论", code = "M003", score = 45.0, credit = 2.0, gradePoint = 0.0, examType = "重修")
        assertEquals(65.0, ZfGradeParser.effectiveGrades(listOf(passed, failedRetake)).single().score!!, 0.0001)
        val stats = ZfGradeParser.stats(listOf(passed, failedRetake))
        assertEquals(0, stats.failedCount)
        assertEquals(2.0, stats.creditEarned, 0.0001)
        assertEquals(65.0, stats.weightedAvg!!, 0.0001)
    }

    @Test
    fun negativeChineseOutcomesAreNotPassedAndNeverGetAnEstimatedPassScore() {
        val words = listOf("不通过", "没有通过", "未能通过", "未获通过", "不予通过", "未通过", "不及格", "不合格")
        words.forEach { word ->
            assertFalse("应判不通过: $word", GradeScale.passed(null, word)!!)
            assertNull("不应估算及格分: $word", GradeScale.estimatedScore(word))
            val g = grade("课程-$word", code = "N-$word", score = 0.0, credit = 2.0).copy(
                scoreText = word, score = null, gradePoint = null,
            )
            val stats = ZfGradeParser.stats(listOf(g))
            assertEquals("失败数: $word", 1, stats.failedCount)
            assertEquals("已获学分: $word", 0.0, stats.creditEarned, 0.0001)
            assertEquals("总修学分: $word", 2.0, stats.creditTotal, 0.0001)
            assertNull("不应进入加权均分: $word", stats.weightedAvg)
            assertNull("不应凭文本估算绩点: $word", stats.gpa)
        }
        // 真“通过”仍保持通过并估算 65，不能被负向补丁误伤。
        assertTrue(GradeScale.passed(null, "通过")!!)
        assertEquals(65.0, GradeScale.estimatedScore("通过")!!, 0.0001)
    }

    @Test
    fun cachePlanCanonicalizesLegacyTermCodesAndKeepsAllRows() {
        val legacy = grade("课程A", code = "A", score = 80.0, xqm = "1")
        val canonical = grade("课程B", code = "B", score = 90.0, xqm = "3")
        val plan = ZfGradeSyncPolicy.planAllCaches(listOf(legacy, canonical), 123L)

        assertEquals("grades__", plan.first().first)
        assertEquals("grades_latest", plan.last().first)
        val termEntries = plan.subList(1, plan.size - 1)
        assertEquals(1, termEntries.size)
        assertEquals("grades_2025_3", termEntries.single().first)
        assertEquals("2025", termEntries.single().second.xnm)
        assertEquals("3", termEntries.single().second.xqm)
        // 同一学期两条不同课程都保留，去重只用于统计，不删展示明细。
        assertEquals(2, termEntries.single().second.grades.size)
        assertEquals(2, plan.last().second.grades.size)

        assertEquals("grades_2025_3", ZfGradeSyncPolicy.cacheKey(ZfSemesterOption("2025", "1")))
        assertEquals("grades_2025_12", ZfGradeSyncPolicy.cacheKey(ZfSemesterOption("2025", "2")))
        assertEquals("grades_2025_16", ZfGradeSyncPolicy.cacheKey(ZfSemesterOption("2025", "3学期")))

        val selected = ZfGradeSyncPolicy.planSelectedCaches(ZfSemesterOption("2025", "1"), listOf(legacy))
        assertEquals(listOf("grades_2025_3", "grades_latest"), selected.map { it.first })
        assertEquals("3", selected.first().second.xqm)
        assertEquals(1, selected.first().second.grades.size)
    }

    @Test
    fun failedCommitRollsBackWrittenKeysAndRestoresOldTimestamps() = runBlocking {
        val oldA = GradeSnapshot("2025", "3", listOf(grade("旧A", code = "A", score = 60.0)))
        val oldB = GradeSnapshot("2025", "3", listOf(grade("旧B", code = "B", score = 61.0)))
        val newA = GradeSnapshot("2025", "3", listOf(grade("新A", code = "A", score = 95.0)))
        val boom = GradeSnapshot("2025", "3", listOf(grade("boom", code = "B", score = 99.0)))
        val store = linkedMapOf("k1" to (oldA to 11L), "k2" to (oldB to 22L))
        val committer = GradeCacheCommitter(
            read = { key -> store[key]?.let { GradeCacheCommitter.CachedGradeSnapshot(it.first, it.second) } },
            write = { key, snap, now ->
                if (snap.grades.any { it.name == "boom" }) throw IOException("disk full")
                store[key] = snap to now
            },
            remove = { key -> store.remove(key); Unit },
        )

        val result = committer.commit(listOf("k1" to newA, "k2" to boom), 999L)
        assertTrue(result.isFailure)
        assertEquals(oldA, store["k1"]!!.first)
        assertEquals(11L, store["k1"]!!.second)
        assertEquals(oldB, store["k2"]!!.first)
        assertEquals(22L, store["k2"]!!.second)
        assertFalse(store.values.any { it.second == 999L })
    }

    @Test
    fun failedCommitRemovesKeysThatDidNotExistBefore() = runBlocking {
        val oldA = GradeSnapshot("2025", "3", listOf(grade("旧A", code = "A", score = 60.0)))
        val newA = GradeSnapshot("2025", "3", listOf(grade("新A", code = "A", score = 95.0)))
        val boom = GradeSnapshot("2025", "3", listOf(grade("boom", code = "B", score = 99.0)))
        val store = linkedMapOf("k1" to (oldA to 11L))
        val committer = GradeCacheCommitter(
            read = { key -> store[key]?.let { GradeCacheCommitter.CachedGradeSnapshot(it.first, it.second) } },
            write = { key, snap, now ->
                if (snap.grades.any { it.name == "boom" }) throw IOException("write failed")
                store[key] = snap to now
            },
            remove = { key -> store.remove(key); Unit },
        )

        val result = committer.commit(listOf("k1" to newA, "kNew" to boom), 999L)
        assertTrue(result.isFailure)
        assertEquals(oldA, store["k1"]!!.first)
        assertEquals(11L, store["k1"]!!.second)
        assertNull(store["kNew"])
    }

    @Test
    fun successfulCommitWritesEveryKeyWithTheSameTimestamp() = runBlocking {
        val oldA = GradeSnapshot("2025", "3", listOf(grade("旧A", code = "A", score = 60.0)))
        val newA = GradeSnapshot("2025", "3", listOf(grade("新A", code = "A", score = 95.0)))
        val newB = GradeSnapshot("2025", "3", listOf(grade("新B", code = "B", score = 88.0)))
        val store = linkedMapOf("k1" to (oldA to 11L))
        val committer = GradeCacheCommitter(
            read = { key -> store[key]?.let { GradeCacheCommitter.CachedGradeSnapshot(it.first, it.second) } },
            write = { key, snap, now -> store[key] = snap to now },
            remove = { key -> store.remove(key); Unit },
        )

        val result = committer.commit(listOf("k1" to newA, "kNew" to newB), 999L)
        assertTrue(result.isSuccess)
        assertEquals(newA, store["k1"]!!.first)
        assertEquals(999L, store["k1"]!!.second)
        assertEquals(newB, store["kNew"]!!.first)
        assertEquals(999L, store["kNew"]!!.second)
    }

    @Test
    fun supersededCommitStopsMidwayAndRollsBack() = runBlocking {
        val oldA = GradeSnapshot("2025", "3", listOf(grade("旧A", code = "A", score = 60.0)))
        val oldB = GradeSnapshot("2025", "3", listOf(grade("旧B", code = "B", score = 61.0)))
        val newA = GradeSnapshot("2025", "3", listOf(grade("新A", code = "A", score = 95.0)))
        val newB = GradeSnapshot("2025", "3", listOf(grade("新B", code = "B", score = 88.0)))
        val store = linkedMapOf("k1" to (oldA to 11L), "k2" to (oldB to 22L))
        var valid = true
        var freshWrites = 0
        val committer = GradeCacheCommitter(
            read = { key -> store[key]?.let { GradeCacheCommitter.CachedGradeSnapshot(it.first, it.second) } },
            write = { key, snap, now ->
                if (now == 999L) freshWrites += 1
                store[key] = snap to now
                if (key == "k1" && now == 999L) valid = false
            },
            remove = { key -> store.remove(key); Unit },
        )

        val result = committer.commit(listOf("k1" to newA, "k2" to newB), 999L, stillValid = { valid })
        assertTrue(result.isFailure)
        assertEquals(1, freshWrites)
        assertEquals(oldA, store["k1"]!!.first)
        assertEquals(11L, store["k1"]!!.second)
        assertEquals(oldB, store["k2"]!!.first)
        assertEquals(22L, store["k2"]!!.second)
    }

    @Test
    fun accountSwitchDuringCommitPreventsOldBackupFromOverwritingNewOwnerCache() = runBlocking {
        val oldA = GradeSnapshot("2025", "3", listOf(grade("旧账号A", code = "A", score = 60.0)))
        val newA = GradeSnapshot("2025", "3", listOf(grade("旧账号新A", code = "A", score = 95.0)))
        val newB = GradeSnapshot("2025", "3", listOf(grade("旧账号B", code = "B", score = 88.0)))
        val store = linkedMapOf("k1" to (oldA to 11L))
        var accountCurrent = true
        val committer = GradeCacheCommitter(
            read = { key -> store[key]?.let { GradeCacheCommitter.CachedGradeSnapshot(it.first, it.second) } },
            write = { key, snap, now ->
                if (key == "k2") {
                    // clearOwner 在换号后清掉旧键（或新账号已开始写入），旧任务随后才失败。
                    accountCurrent = false
                    store.remove("k1")
                    throw IOException("old owner superseded during clear")
                }
                store[key] = snap to now
            },
            remove = { key -> store.remove(key); Unit },
        )

        val result = committer.commit(
            listOf("k1" to newA, "k2" to newB),
            999L,
            stillValid = { accountCurrent },
            canRollback = { accountCurrent },
        )
        assertTrue(result.isFailure)
        assertNull("旧账号的备份不得被回滚进已清空/换主后的缓存", store["k1"])
    }
}
