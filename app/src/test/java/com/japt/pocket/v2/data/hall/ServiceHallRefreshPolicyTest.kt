package com.japt.pocket.v2.data.hall

import com.japt.pocket.v2.core.error.AppError
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceHallRefreshPolicyTest {

    private val oldCategory = ServiceHallCategory("c1", "旧分类")
    private val oldFlow = ServiceHallApp("f1", "旧流程")
    private val oldSystem = ServiceHallApp("s1", "旧应用")
    private val oldBatch = HolidayBatch("h1", "旧批次")
    private val prev = ServiceHallSnapshot(
        flowCategories = listOf(oldCategory),
        flowApps = listOf(oldFlow),
        systemApps = listOf(oldSystem),
        holidayBatches = listOf(oldBatch),
        holidayProcessId = "lcid-old",
    )
    private val newCategory = ServiceHallCategory("c2", "新分类")
    private val newFlow = ServiceHallApp("f2", "新流程")
    private val newSystem = ServiceHallApp("s2", "新应用")
    private val newBatch = HolidayBatch("h2", "新批次")

    @Test
    fun emptyFreshResultsAreAuthoritativeAndDoNotFallBackToOldValues() {
        val outcome = ServiceHallRefreshPolicy.merge(
            prev = prev,
            categories = Result.success(emptyList()),
            flowApps = Result.success(emptyList()),
            systemApps = Result.success(emptyList()),
            holidayLcid = Result.success(""),
            holidayBatches = Result.success(emptyList()),
            fallbackLcid = "lcid-fallback",
        )
        assertTrue(outcome is ServiceHallRefreshOutcome.Complete)
        val snap = (outcome as ServiceHallRefreshOutcome.Complete).snapshot
        assertTrue(snap.flowCategories.isEmpty())
        assertTrue(snap.flowApps.isEmpty())
        assertTrue(snap.systemApps.isEmpty())
        assertTrue(snap.holidayBatches.isEmpty())
        assertEquals("lcid-fallback", snap.holidayProcessId)
    }

    @Test
    fun successfulRefreshReplacesEverySource() {
        val outcome = ServiceHallRefreshPolicy.merge(
            prev = prev,
            categories = Result.success(listOf(newCategory)),
            flowApps = Result.success(listOf(newFlow)),
            systemApps = Result.success(listOf(newSystem)),
            holidayLcid = Result.success("lcid-new"),
            holidayBatches = Result.success(listOf(newBatch)),
            fallbackLcid = "lcid-fallback",
        )
        assertTrue(outcome is ServiceHallRefreshOutcome.Complete)
        val snap = (outcome as ServiceHallRefreshOutcome.Complete).snapshot
        assertEquals(listOf(newCategory), snap.flowCategories)
        assertEquals(listOf(newFlow), snap.flowApps)
        assertEquals(listOf(newSystem), snap.systemApps)
        assertEquals(listOf(newBatch), snap.holidayBatches)
        assertEquals("lcid-new", snap.holidayProcessId)
    }

    @Test
    fun partialFailureKeepsOnlyFailedSourceAndReportsPartial() {
        val systemErr = AppError.Network("offline")
        val holidayErr = AppError.Server(500, "节假日接口失败")
        val outcome = ServiceHallRefreshPolicy.merge(
            prev = prev,
            categories = Result.success(listOf(newCategory)),
            flowApps = Result.success(emptyList()),
            systemApps = Result.failure(systemErr),
            holidayLcid = Result.success(""),
            holidayBatches = Result.failure(holidayErr),
            fallbackLcid = "lcid-fallback",
        )
        assertTrue(outcome is ServiceHallRefreshOutcome.Partial)
        outcome as ServiceHallRefreshOutcome.Partial
        // 成功源即使返回空列表也用新值；失败源保留旧值。
        assertEquals(listOf(newCategory), outcome.snapshot.flowCategories)
        assertTrue(outcome.snapshot.flowApps.isEmpty())
        assertEquals(listOf(oldSystem), outcome.snapshot.systemApps)
        assertEquals(listOf(oldBatch), outcome.snapshot.holidayBatches)
        assertEquals("lcid-fallback", outcome.snapshot.holidayProcessId)
        assertEquals(listOf("校内应用", "节假日批次"), outcome.failedSources)
        // firstError 与 failedSources 一样按固定数据源顺序取第一个失败源（校内应用先于节假日批次）。
        assertSame(systemErr, outcome.firstError)
    }

    @Test
    fun allOrdinaryFailuresProduceFailedInsteadOfOldDataSuccess() {
        val ordinary = AppError.Network("offline")
        val outcome = ServiceHallRefreshPolicy.merge(
            prev = prev,
            categories = Result.failure(ordinary),
            flowApps = Result.failure(ordinary),
            systemApps = Result.failure(ordinary),
            holidayLcid = Result.failure(ordinary),
            holidayBatches = Result.failure(ordinary),
            fallbackLcid = "lcid-fallback",
        )
        assertTrue(outcome is ServiceHallRefreshOutcome.Failed)
        assertSame(ordinary, (outcome as ServiceHallRefreshOutcome.Failed).error)
    }

    @Test
    fun anyReloginMakesOutcomeFailedAndCancellationIsRethrown() {
        val relogin = AppError.ReLoginRequired()
        val failed = ServiceHallRefreshPolicy.merge(
            prev = prev,
            categories = Result.success(listOf(newCategory)),
            flowApps = Result.failure(relogin),
            systemApps = Result.success(listOf(newSystem)),
            holidayLcid = Result.success("lcid-new"),
            holidayBatches = Result.success(listOf(newBatch)),
            fallbackLcid = "lcid-fallback",
        )
        assertTrue(failed is ServiceHallRefreshOutcome.Failed)
        assertSame(relogin, (failed as ServiceHallRefreshOutcome.Failed).error)

        var caught: Throwable? = null
        try {
            ServiceHallRefreshPolicy.merge(
                prev = prev,
                categories = Result.success(listOf(newCategory)),
                flowApps = Result.failure(CancellationException("cancelled")),
                systemApps = Result.success(emptyList()),
                holidayLcid = Result.success(""),
                holidayBatches = Result.success(emptyList()),
                fallbackLcid = "lcid-fallback",
            )
        } catch (e: Throwable) {
            caught = e
        }
        assertTrue(caught is CancellationException)
    }
}
