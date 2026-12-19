package com.japt.pocket.v2.data.portal

import com.japt.pocket.v2.feature.home.CasSessionChange
import com.japt.pocket.v2.feature.home.HomeRefreshPolicy
import com.japt.pocket.v2.feature.home.HomeRefreshStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRefreshPolicyTest {

    private val cached = PortalOverviewSnapshot(
        profile = PortalProfile("张三", "20260001"),
        borrowedBooks = 3,
    )

    private fun partialReport(): PortalRefreshReport = PortalOverviewPolicy.buildReport(
        merged = cached.copy(weather = PortalWeather("晴", 20.0, 12.0, 25.0, "", "")),
        previousUpdatedAt = 100L,
        now = 900L,
        failures = listOf("待办", "邮件"),
        requiresLogin = false,
        succeededCount = 9,
        totalCount = 11,
        persisted = false,
    )

    private fun completeReport(): PortalRefreshReport = PortalOverviewPolicy.buildReport(
        merged = cached,
        previousUpdatedAt = 100L,
        now = 900L,
        failures = emptyList(),
        requiresLogin = false,
        succeededCount = 11,
        totalCount = 11,
        persisted = true,
    )

    @Test
    fun classifyCasChangeDistinguishesSilentRotationFromAccountSwitch() {
        assertEquals(CasSessionChange.SessionRotated, HomeRefreshPolicy.classifyCasChange(Long.MIN_VALUE, 1L, null, 1L))
        assertEquals(CasSessionChange.SessionRotated, HomeRefreshPolicy.classifyCasChange(Long.MIN_VALUE, 0L, null, 0L))
        assertEquals(CasSessionChange.None, HomeRefreshPolicy.classifyCasChange(1L, 1L, 1L, 1L))
        assertEquals(CasSessionChange.SessionRotated, HomeRefreshPolicy.classifyCasChange(1L, 2L, 1L, 1L))
        assertEquals(CasSessionChange.AccountChanged, HomeRefreshPolicy.classifyCasChange(1L, 2L, 1L, 2L))
        assertEquals(CasSessionChange.AccountChanged, HomeRefreshPolicy.classifyCasChange(1L, 1L, 1L, 2L))
    }

    @Test
    fun canPublishRejectsOldGenerationAndOldEpoch() {
        assertTrue(HomeRefreshPolicy.canPublish(3L, 3L, 7L, 7L))
        assertFalse(HomeRefreshPolicy.canPublish(2L, 3L, 7L, 7L))
        assertFalse(HomeRefreshPolicy.canPublish(3L, 3L, 6L, 7L))
    }

    @Test
    fun accountSwitchAlwaysRestartsVisiblyWhileSilentRotationKeepsCachedPresentation() {
        assertFalse(HomeRefreshPolicy.silentOnRestart(CasSessionChange.AccountChanged, hasCachedOverview = true))
        assertTrue(HomeRefreshPolicy.silentOnRestart(CasSessionChange.SessionRotated, hasCachedOverview = true))
        assertFalse(HomeRefreshPolicy.silentOnRestart(CasSessionChange.SessionRotated, hasCachedOverview = false))
    }

    @Test
    fun partialReportProducesStalePartialOutcomeAndHealingCandidate() {
        val report = partialReport()
        val outcome = HomeRefreshPolicy.outcomeForReport(report, hasAnyVisibleData = true, silent = false)

        assertTrue(outcome.stale)
        assertTrue(outcome.partial)
        assertEquals(listOf("待办", "邮件"), outcome.failedSources)
        assertNull(outcome.globalError)
        assertFalse(outcome.requiresCasLogin)
        assertTrue(outcome.canHeal)
    }

    @Test
    fun allSourcesFailedWithVisibleDataShowsStaleInsteadOfGlobalError() {
        val report = PortalOverviewPolicy.buildReport(
            merged = cached,
            previousUpdatedAt = 100L,
            now = 900L,
            failures = listOf("待办", "天气", "邮件"),
            requiresLogin = false,
            succeededCount = 0,
            totalCount = 11,
            persisted = false,
        )
        val outcome = HomeRefreshPolicy.outcomeForReport(report, hasAnyVisibleData = false, silent = false)

        assertTrue(outcome.stale)
        assertFalse(outcome.partial)
        assertNull(outcome.globalError)
        assertEquals(3, outcome.failedSources.size)
        assertTrue(outcome.canHeal)
    }

    @Test
    fun allSourcesFailedWithoutAnyDataShowsGlobalError() {
        val report = PortalOverviewPolicy.buildReport(
            merged = PortalOverviewSnapshot(),
            previousUpdatedAt = 0L,
            now = 900L,
            failures = listOf("待办", "天气"),
            requiresLogin = false,
            succeededCount = 0,
            totalCount = 11,
            persisted = false,
        )
        val outcome = HomeRefreshPolicy.outcomeForReport(report, hasAnyVisibleData = false, silent = false)

        assertTrue(outcome.stale)
        assertEquals("校园门户暂时无法连接，下拉即可重试", outcome.globalError)
        assertTrue(outcome.canHeal)

        val silentOutcome = HomeRefreshPolicy.outcomeForReport(report, hasAnyVisibleData = false, silent = true)
        assertNull(silentOutcome.globalError)
        assertTrue(silentOutcome.stale)
    }

    @Test
    fun requiresLoginNeverTriggersSilentHeal() {
        val report = PortalOverviewPolicy.buildReport(
            merged = cached,
            previousUpdatedAt = 100L,
            now = 900L,
            failures = listOf("待办"),
            requiresLogin = true,
            succeededCount = 0,
            totalCount = 11,
            persisted = false,
        )
        val outcome = HomeRefreshPolicy.outcomeForReport(report, hasAnyVisibleData = true, silent = false)

        assertTrue(outcome.requiresCasLogin)
        assertTrue(outcome.stale)
        assertFalse(outcome.canHeal)
        assertNull(outcome.globalError)
    }

    @Test
    fun silentRefreshFailureDoesNotScheduleAnotherHeal() {
        val outcome = HomeRefreshPolicy.outcomeForReport(partialReport(), hasAnyVisibleData = true, silent = true)

        assertTrue(outcome.stale)
        assertTrue(outcome.partial)
        assertFalse(outcome.canHeal)
    }

    @Test
    fun completeReportUpdatesOverrideAndClearsStaleFlags() {
        val afterPartial = HomeRefreshPolicy.statusAfterReport(
            current = HomeRefreshStatus(refreshing = true),
            report = partialReport(),
            outcome = HomeRefreshPolicy.outcomeForReport(partialReport(), hasAnyVisibleData = true, silent = false),
        )
        assertEquals(100L, afterPartial.overviewOverrideAt)
        assertTrue(afterPartial.overviewStale)
        assertTrue(afterPartial.overviewPartial)
        assertFalse(afterPartial.refreshing)
        assertEquals(listOf("待办", "邮件"), afterPartial.overviewFailures)

        val healed = HomeRefreshPolicy.statusAfterReport(
            current = afterPartial.copy(refreshing = true),
            report = completeReport(),
            outcome = HomeRefreshPolicy.outcomeForReport(completeReport(), hasAnyVisibleData = true, silent = true),
        )
        assertEquals(900L, healed.overviewOverrideAt)
        assertEquals(cached, healed.overviewOverride)
        assertFalse(healed.overviewStale)
        assertFalse(healed.overviewPartial)
        assertTrue(healed.overviewFailures.isEmpty())
        assertFalse(healed.refreshing)
    }

    @Test
    fun throwableWithVisibleDataMarksStaleWithoutGlobalError() {
        val status = HomeRefreshPolicy.statusAfterThrowable(
            current = HomeRefreshStatus(refreshing = true, overviewOverride = cached, overviewOverrideAt = 100L),
            message = "网络不可用",
            hasAnyVisibleData = true,
            silent = false,
        )

        assertFalse(status.refreshing)
        assertTrue(status.overviewStale)
        assertFalse(status.overviewPartial)
        assertEquals(listOf("网络不可用"), status.overviewFailures)
        assertNull(status.globalError)
        assertEquals(100L, status.overviewOverrideAt)
        assertEquals(cached, status.overviewOverride)
    }

    @Test
    fun throwableWithoutVisibleDataSurfacesErrorOnlyWhenNotSilent() {
        val visible = HomeRefreshPolicy.statusAfterThrowable(
            current = HomeRefreshStatus(refreshing = true),
            message = "网络不可用",
            hasAnyVisibleData = false,
            silent = false,
        )
        assertEquals("网络不可用", visible.globalError)
        assertTrue(visible.overviewStale)
        assertEquals(listOf("网络不可用"), visible.overviewFailures)

        val silent = HomeRefreshPolicy.statusAfterThrowable(
            current = HomeRefreshStatus(refreshing = true),
            message = "网络不可用",
            hasAnyVisibleData = false,
            silent = true,
        )
        assertNull(silent.globalError)
        assertTrue(silent.overviewStale)
    }

    @Test
    fun reloginThrowableFlagsRequiresLogin() {
        val status = HomeRefreshPolicy.statusAfterThrowable(
            current = HomeRefreshStatus(refreshing = true),
            message = "登录已过期",
            hasAnyVisibleData = false,
            silent = false,
            requiresLogin = true,
        )

        assertTrue(status.requiresCasLogin)
        assertEquals(listOf("登录已过期"), status.overviewFailures)
    }
}
