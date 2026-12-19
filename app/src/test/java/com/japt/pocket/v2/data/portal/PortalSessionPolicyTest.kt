package com.japt.pocket.v2.data.portal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalSessionPolicyTest {

    private val oldSnapshot = PortalOverviewSnapshot(
        profile = PortalProfile("张三", "20260001"),
        borrowedBooks = 3,
    )
    private val freshSnapshot = oldSnapshot.copy(todo = PortalTodoSummary(total = 5, newCount = 2))
    private val freshProfile = PortalProfile("张三", "20260001")

    @Test
    fun newerOverviewSupersedesOlderOverviewTicket() {
        val gate = PortalRequestGate()
        val first = gate.startOverview()
        val second = gate.startOverview()

        assertTrue(second > first)
        assertFalse(gate.canCommitOverview(first))
        assertTrue(gate.canCommitOverview(second))
    }

    @Test
    fun overviewRefreshInvalidatesOlderCardWriterButEarlierOverviewStillCommits() {
        val gate = PortalRequestGate()
        val cardTicket = gate.startCardRefresh()
        val overviewTicket = gate.startOverview()

        assertTrue(overviewTicket > cardTicket)
        assertTrue(gate.canCommitOverview(overviewTicket))
        assertFalse(gate.canCommitCard(cardTicket))
        assertTrue(gate.canCommitCard(overviewTicket))
    }

    @Test
    fun laterCardRefreshSupersedesOlderCardButNotNewerOverview() {
        val gate = PortalRequestGate()
        val overviewTicket = gate.startOverview()
        val firstCard = gate.startCardRefresh()
        val secondCard = gate.startCardRefresh()

        assertTrue(gate.canCommitOverview(overviewTicket))
        assertFalse(gate.canCommitCard(firstCard))
        assertTrue(gate.canCommitCard(secondCard))
    }

    @Test
    fun sameEpochTrustedRefreshMayReusePreviousFields() {
        assertTrue(
            PortalOverviewPolicy.canReusePrevious(
                sameEpochTrusted = true,
                hasFreshProfile = false,
                previousProfileUserId = "20260001",
                freshProfileUserId = null,
            ),
        )
        assertTrue(
            PortalOverviewPolicy.canReusePrevious(
                sameEpochTrusted = true,
                hasFreshProfile = true,
                previousProfileUserId = "20260001",
                freshProfileUserId = "20260001",
            ),
        )
        assertFalse(
            PortalOverviewPolicy.canReusePrevious(
                sameEpochTrusted = true,
                hasFreshProfile = true,
                previousProfileUserId = "20260001",
                freshProfileUserId = "20260002",
            ),
        )
    }

    @Test
    fun coldStartOnlyReusesPreviousFieldsWhenFreshProfileConfirmsSameUser() {
        assertTrue(
            PortalOverviewPolicy.canReusePrevious(
                sameEpochTrusted = false,
                hasFreshProfile = true,
                previousProfileUserId = "20260001",
                freshProfileUserId = "20260001",
            ),
        )
        assertFalse(
            PortalOverviewPolicy.canReusePrevious(
                sameEpochTrusted = false,
                hasFreshProfile = true,
                previousProfileUserId = "20260001",
                freshProfileUserId = "20260002",
            ),
        )
        assertFalse(
            PortalOverviewPolicy.canReusePrevious(
                sameEpochTrusted = false,
                hasFreshProfile = false,
                previousProfileUserId = "20260001",
                freshProfileUserId = null,
            ),
        )
        assertFalse(
            PortalOverviewPolicy.canReusePrevious(
                sameEpochTrusted = false,
                hasFreshProfile = true,
                previousProfileUserId = "",
                freshProfileUserId = "20260001",
            ),
        )
    }

    @Test
    fun queryUserIdNeverFallsBackToUntrustedPreviousValue() {
        assertEquals("20260002", PortalOverviewPolicy.resolveQueryUserId(" 20260002 ", "20260001", previousTrusted = true))
        assertEquals("20260001", PortalOverviewPolicy.resolveQueryUserId("  ", " 20260001 ", previousTrusted = true))
        assertEquals("", PortalOverviewPolicy.resolveQueryUserId("", "20260001", previousTrusted = false))
        assertEquals("", PortalOverviewPolicy.resolveQueryUserId(" ", null, previousTrusted = true))
    }

    @Test
    fun onlyCompleteAllSourceSuccessIsPersistable() {
        assertTrue(PortalOverviewPolicy.shouldPersist(emptyList(), 11, 11, requiresLogin = false))
        assertFalse(PortalOverviewPolicy.shouldPersist(listOf("待办"), 10, 11, requiresLogin = false))
        assertFalse(PortalOverviewPolicy.shouldPersist(emptyList(), 0, 11, requiresLogin = false))
        assertFalse(PortalOverviewPolicy.shouldPersist(emptyList(), 0, 0, requiresLogin = false))
        assertFalse(PortalOverviewPolicy.shouldPersist(emptyList(), 11, 11, requiresLogin = true))
        assertFalse(PortalOverviewPolicy.shouldPersist(listOf("教务"), 11, 11, requiresLogin = false))
    }

    @Test
    fun completeRefreshReportUsesNewTimestampAndIsNotStale() {
        val report = PortalOverviewPolicy.buildReport(
            merged = freshSnapshot,
            previousUpdatedAt = 100L,
            now = 900L,
            failures = emptyList(),
            requiresLogin = false,
            succeededCount = 11,
            totalCount = 11,
            persisted = true,
        )

        assertEquals(900L, report.updatedAtMillis)
        assertTrue(report.persisted)
        assertTrue(report.freshComplete)
        assertFalse(report.stale)
        assertFalse(report.partialFailure)
        assertEquals(freshSnapshot, report.snapshot)
    }

    @Test
    fun partialFailureBackfillsInMemoryButKeepsOldTimestampAndIsExplicitlyStale() {
        val report = PortalOverviewPolicy.buildReport(
            merged = oldSnapshot.copy(weather = PortalWeather("晴", 20.0, 12.0, 25.0, "", "")),
            previousUpdatedAt = 100L,
            now = 900L,
            failures = listOf("待办"),
            requiresLogin = false,
            succeededCount = 10,
            totalCount = 11,
            persisted = true,
        )

        assertEquals(100L, report.updatedAtMillis)
        assertFalse(report.persisted)
        assertFalse(report.freshComplete)
        assertTrue(report.stale)
        assertTrue(report.partialFailure)
        assertEquals(3, report.snapshot.borrowedBooks)
        assertEquals("晴", report.snapshot.weather?.condition)
    }

    @Test
    fun allSourcesFailedKeepsOldDataWithOldTimestampAndNoPartialFlag() {
        val report = PortalOverviewPolicy.buildReport(
            merged = oldSnapshot,
            previousUpdatedAt = 100L,
            now = 900L,
            failures = listOf("待办", "天气"),
            requiresLogin = false,
            succeededCount = 0,
            totalCount = 11,
            persisted = false,
        )

        assertEquals(100L, report.updatedAtMillis)
        assertFalse(report.persisted)
        assertTrue(report.stale)
        assertFalse(report.partialFailure)
        assertEquals(oldSnapshot, report.snapshot)
    }

    @Test
    fun realEmptyAllSuccessIsFreshAndPersistable() {
        val report = PortalOverviewPolicy.buildReport(
            merged = PortalOverviewSnapshot(),
            previousUpdatedAt = 0L,
            now = 900L,
            failures = emptyList(),
            requiresLogin = false,
            succeededCount = 11,
            totalCount = 11,
            persisted = false,
        )

        assertTrue(report.freshComplete)
        assertFalse(report.stale)
        assertEquals(900L, report.updatedAtMillis)
        assertFalse(report.persisted)
    }

    @Test
    fun replayPolicyAllowsQueriesAndReadsButNeverWrites() {
        assertEquals(PortalRequestKind.WritePost, PortalReplayPolicy.postKind(idempotentQuery = false))
        assertEquals(PortalRequestKind.IdempotentQueryPost, PortalReplayPolicy.postKind(idempotentQuery = true))

        assertTrue(PortalReplayPolicy.canReplayAfterTransportFailure(PortalRequestKind.Read))
        assertTrue(PortalReplayPolicy.canReplayAfterTransportFailure(PortalRequestKind.IdempotentQueryPost))
        assertFalse(PortalReplayPolicy.canReplayAfterTransportFailure(PortalRequestKind.WritePost))

        assertTrue(PortalReplayPolicy.canReplayAfterRelogin(PortalRequestKind.Read))
        assertTrue(PortalReplayPolicy.canReplayAfterRelogin(PortalRequestKind.IdempotentQueryPost))
        assertFalse(PortalReplayPolicy.canReplayAfterRelogin(PortalRequestKind.WritePost))
    }

    @Test
    fun coldStartCacheIsVisibleOnlyAfterInitAndOwnerMarkerMatches() {
        val first = PortalCachePolicy.nextScope(
            previous = null,
            epoch = 0L,
            initialized = false,
            ownerKey = "",
            now = 500L,
        )
        assertFalse(PortalCachePolicy.allows(first, snapshotUpdatedAtMillis = 10L, storedOwnerKey = "20260001"))

        val initialized = PortalCachePolicy.nextScope(
            previous = first,
            epoch = 0L,
            initialized = true,
            ownerKey = "20260001",
            now = 600L,
        )
        assertTrue(initialized.coldStartOnly)
        assertEquals(0L, initialized.acceptedSinceMillis)
        assertTrue(PortalCachePolicy.allows(initialized, snapshotUpdatedAtMillis = 10L, storedOwnerKey = "20260001"))
        assertFalse(PortalCachePolicy.allows(initialized, snapshotUpdatedAtMillis = 10L, storedOwnerKey = "20269999"))
        assertFalse(PortalCachePolicy.allows(initialized, snapshotUpdatedAtMillis = 10L, storedOwnerKey = null))
        assertFalse(PortalCachePolicy.allows(initialized, snapshotUpdatedAtMillis = 10L, storedOwnerKey = ""))
    }

    @Test
    fun coldStartWithoutOwnerKeyNeverShowsCache() {
        val scope = PortalCachePolicy.nextScope(null, 3L, initialized = true, ownerKey = "  ", now = 500L)
        assertFalse(PortalCachePolicy.allows(scope, snapshotUpdatedAtMillis = 900L, storedOwnerKey = ""))
        assertFalse(PortalCachePolicy.allows(scope, snapshotUpdatedAtMillis = 900L, storedOwnerKey = "20260001"))
    }

    @Test
    fun inProcessEpochChangeAcceptsOnlyNewWritesOfCurrentOwner() {
        val cold = PortalCachePolicy.nextScope(null, 0L, initialized = true, ownerKey = "20260001", now = 500L)
        val switched = PortalCachePolicy.nextScope(cold, 1L, initialized = true, ownerKey = "20260002", now = 1000L)

        assertFalse(switched.coldStartOnly)
        assertEquals(1000L, switched.acceptedSinceMillis)
        assertFalse(PortalCachePolicy.allows(switched, snapshotUpdatedAtMillis = 999L, storedOwnerKey = "20260002"))
        assertTrue(PortalCachePolicy.allows(switched, snapshotUpdatedAtMillis = 1000L, storedOwnerKey = "20260002"))
        assertFalse(PortalCachePolicy.allows(switched, snapshotUpdatedAtMillis = 2000L, storedOwnerKey = "20260001"))
        assertFalse(PortalCachePolicy.allows(switched, snapshotUpdatedAtMillis = 2000L, storedOwnerKey = null))
    }

    @Test
    fun sameEpochAccountInfoRefreshKeepsColdScopeWhileLaterEpochResetsWindow() {
        val cold = PortalCachePolicy.nextScope(null, 0L, initialized = true, ownerKey = "A", now = 500L)
        val republished = PortalCachePolicy.nextScope(cold, 0L, initialized = true, ownerKey = "A", now = 800L)
        assertEquals(cold, republished)

        val second = PortalCachePolicy.nextScope(cold, 1L, initialized = false, ownerKey = "", now = 1000L)
        val third = PortalCachePolicy.nextScope(second, 2L, initialized = true, ownerKey = "C", now = 1500L)
        assertEquals(1500L, third.acceptedSinceMillis)
        assertFalse(third.coldStartOnly)
        assertFalse(PortalCachePolicy.allows(second, snapshotUpdatedAtMillis = 2000L, storedOwnerKey = "C"))
    }
}
