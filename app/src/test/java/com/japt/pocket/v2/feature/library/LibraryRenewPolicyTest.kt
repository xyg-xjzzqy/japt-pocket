package com.japt.pocket.v2.feature.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryRenewPolicyTest {

    @Test
    fun sameLoanCannotBeginAgainInAnyLockedPhaseButAnotherLoanCan() {
        val idle = LibRenewalState()
        val submitting = assertNotNull(idle.begin("barcode-1")).let { idle.begin("barcode-1")!! }
        assertNull(submitting.begin("barcode-1"))

        val other = submitting.begin("barcode-2")
        assertNotNull(other)
        assertEquals(setOf("barcode-1", "barcode-2"), other!!.phases.keys)

        val refreshing = submitting.onRenewResult("barcode-1", true)
        assertEquals(LibRenewalPhase.REFRESHING, refreshing.phases["barcode-1"])
        assertNull(refreshing.begin("barcode-1"))

        val awaiting = refreshing.onRenewResult("barcode-1", null)
        assertEquals(LibRenewalPhase.AWAITING_SYNC, awaiting.phases["barcode-1"])
        assertNull(awaiting.begin("barcode-1"))
    }

    @Test
    fun onlyConfirmedRejectionUnlocksWithoutRefreshingAndNullNeverRetries() {
        val submitting = LibRenewalState().begin("same-title")!!
        val rejected = submitting.onRenewResult("same-title", false)
        assertTrue(rejected.phases.isEmpty())
        assertNotNull(rejected.begin("same-title"))

        val pending = submitting.onRenewResult("same-title", null)
        assertEquals(LibRenewalPhase.AWAITING_SYNC, pending.phases["same-title"])
        // null 表示结果未知：状态机不提供任何“再次提交”的迁移，只能由刷新结果收敛。
        assertNull(pending.begin("same-title"))
        assertEquals(LibRenewalPhase.AWAITING_SYNC, pending.onRenewResult("same-title", null).phases["same-title"])
    }

    @Test
    fun renewalLockSurvivesRefreshFailureAndReleasesOnlyAfterSuccessfulSync() {
        val refreshing = LibRenewalState().begin("barcode-1")!!.onRenewResult("barcode-1", true)
        val refreshFailed = refreshing.onRenewSyncSettled("barcode-1", false)
        assertEquals(LibRenewalPhase.AWAITING_SYNC, refreshFailed.phases["barcode-1"])
        assertNull(refreshFailed.begin("barcode-1"))

        val synced = refreshFailed.onRenewSyncSettled("barcode-1", true)
        assertTrue(synced.phases.isEmpty())
        assertNotNull(synced.begin("barcode-1"))

        val refreshed = refreshing.onRenewSyncSettled("barcode-1", true)
        assertTrue(refreshed.phases.isEmpty())
    }

    @Test
    fun oldInFlightRefreshCannotUnlockResultAwaitingSyncButManualRefreshCan() {
        val awaiting = LibRenewalState().begin("barcode-1")!!.onRenewResult("barcode-1", null)
        // 旧刷新在续借返回前启动，它看到的同步集合是空的。
        val afterOldRefresh = awaiting.onRefreshSucceeded(emptySet())
        assertEquals(awaiting, afterOldRefresh)
        assertEquals(setOf("barcode-1"), afterOldRefresh.awaitingSyncKeys())

        // 后来启动的刷新只接管启动时已经处于 AWAITING_SYNC 的记录。
        val captured = afterOldRefresh.awaitingSyncKeys()
        val newerSubmitting = afterOldRefresh.begin("barcode-2")!!
        val newerAwaiting = newerSubmitting.onRenewResult("barcode-2", null)
        val afterManualRefresh = newerAwaiting.onRefreshSucceeded(captured)
        assertNull(afterManualRefresh.phases["barcode-1"])
        assertEquals(LibRenewalPhase.AWAITING_SYNC, afterManualRefresh.phases["barcode-2"])
    }

    @Test
    fun uncertainWriteOrCancellationStaysLockedButNeverTouchesUnknownKeys() {
        val submitting = LibRenewalState().begin("barcode-1")!!
        val uncertain = submitting.onRenewUncertain("barcode-1")
        assertEquals(LibRenewalPhase.AWAITING_SYNC, uncertain.phases["barcode-1"])
        assertTrue(uncertain.onRenewUncertain("missing").phases.containsKey("missing").not())

        val unknownSuccess = submitting.onRenewSyncSettled("other", true)
        assertEquals(submitting, unknownSuccess)
    }

    @Test
    fun postRenewRefreshAlwaysPlansAFreshSnapshotAfterAnyInFlightRequest() {
        assertEquals(LibRenewalRefreshPlan.START_FRESH, planLibRenewalRefresh(hasRefreshInFlight = false))
        assertEquals(
            LibRenewalRefreshPlan.WAIT_THEN_START_FRESH,
            planLibRenewalRefresh(hasRefreshInFlight = true),
        )
    }
}
