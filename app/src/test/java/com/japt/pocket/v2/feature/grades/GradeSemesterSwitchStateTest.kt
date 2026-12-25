package com.japt.pocket.v2.feature.grades

import com.japt.pocket.v2.data.zf.GradeCacheCommitter.CachedGradeSnapshot
import com.japt.pocket.v2.data.zf.GradeSnapshot
import com.japt.pocket.v2.data.zf.GradeStats
import com.japt.pocket.v2.data.zf.ZfGrade
import com.japt.pocket.v2.data.zf.ZfGradeParser
import com.japt.pocket.v2.data.zf.ZfSemesterOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 切学期纯状态回归：派生数据与标题同一次切换原子更新，错学期缓存不能挂到新选中项下。 */
class GradeSemesterSwitchStateTest {

    private val termA = ZfSemesterOption("2025", "3")
    private val termB = ZfSemesterOption("2025", "12")

    private fun grade(name: String, xnm: String, xqm: String, score: Double) = ZfGrade(
        name = name,
        code = name,
        scoreText = score.toString(),
        score = score,
        gradePoint = 4.0,
        credit = 3.0,
        xnm = xnm,
        xqm = xqm,
    )

    @Test
    fun beginSemesterSwitch_clearsEveryDerivedField_andEntersLoadingInOneUpdate() {
        val oldGrades = listOf(grade("旧学期课程", "2025", "3", 91.0))
        val old = GradeUiState(
            selected = termA,
            grades = oldGrades,
            stats = ZfGradeParser.stats(oldGrades),
            updatedAtMillis = 1234L,
            loading = false,
            syncHint = "旧提示",
            error = "旧错误",
            requiresZfLogin = true,
        )

        val switched = old.beginSemesterSwitch(termB)

        assertEquals(termB, switched.selected)
        assertTrue(switched.grades.isEmpty())
        assertEquals(GradeStats(), switched.stats)
        assertEquals(0L, switched.updatedAtMillis)
        assertTrue(switched.loading)
        assertNull(switched.syncHint)
        assertNull(switched.error)
        assertFalse(switched.requiresZfLogin)
    }

    @Test
    fun cachedSnapshot_isAppliedOnlyWhenSelectionMatches_andItsOwnershipMatches() {
        val gradesA = listOf(grade("A 课程", "2025", "3", 88.0))
        val gradesB = listOf(grade("B 课程", "2025", "12", 92.0))
        val pendingB = GradeUiState().beginSemesterSwitch(termB)

        // 即使缓存中带数据，也已不属于界面当前选中的 B，应保持加载态与空派生值。
        assertEquals(pendingB, pendingB.withCachedSemester(termA, CachedGradeSnapshot(GradeSnapshot("2025", "3", gradesA), 10L)))

        // 学期标签虽选中 B，但错归属的 A 快照必须按未命中处理。
        val wrongOwner = pendingB.withCachedSemester(termB, CachedGradeSnapshot(GradeSnapshot("2025", "3", gradesA), 10L))
        assertTrue(wrongOwner.grades.isEmpty())
        assertEquals(GradeStats(), wrongOwner.stats)
        assertEquals(0L, wrongOwner.updatedAtMillis)
        assertTrue("套用缓存本身不应提前结束后续网络加载", wrongOwner.loading)

        val matched = pendingB.withCachedSemester(
            termB,
            CachedGradeSnapshot(GradeSnapshot("2025", "12", gradesB), 222L),
        )
        assertEquals(gradesB, matched.grades)
        assertEquals(ZfGradeParser.stats(gradesB), matched.stats)
        assertEquals(222L, matched.updatedAtMillis)
        assertEquals(termB, matched.selected)
        assertTrue(matched.loading)

        val miss = pendingB.withCachedSemester(termB, null)
        assertTrue(miss.grades.isEmpty())
        assertEquals(GradeStats(), miss.stats)
        assertEquals(0L, miss.updatedAtMillis)
        assertTrue(miss.loading)
    }

    @Test
    fun legacyTermCodesInCacheMatchCanonicalSemesterSelection() {
        val legacy = ZfSemesterOption("2025", "1")
        val canonical = ZfSemesterOption("2025", "3")
        val rows = listOf(grade("旧代码课程", "2025", "1", 84.0))

        val state = GradeUiState().beginSemesterSwitch(canonical).withCachedSemester(
            canonical,
            CachedGradeSnapshot(GradeSnapshot("2025", "1", rows), 99L),
        )

        assertEquals(rows, state.grades)
        assertEquals(99L, state.updatedAtMillis)
        assertTrue(legacy.key != canonical.key)
    }
}
