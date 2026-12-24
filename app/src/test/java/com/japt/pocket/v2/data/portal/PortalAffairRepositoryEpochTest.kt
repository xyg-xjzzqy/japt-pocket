package com.japt.pocket.v2.data.portal

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.bpm.BpmClient
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.domain.auth.AuthKind
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalAffairRepositoryEpochTest {
    private val applyKey = "portal_affairs_apply"

    private fun envelope(payload: String) = PortalClient.Envelope(
        success = true,
        message = "ok",
        statusCode = 200,
        data = Json.parseToJsonElement(payload),
        httpCode = 200,
    )

    private fun oldEnvelope() = envelope(
        """[{"orunId":"old-1","title":"旧账号申请","status":"0"}]""",
    )

    private fun newEnvelope() = envelope(
        """[{"orunId":"new-1","title":"新账号申请","status":"0"}]""",
    )

    private fun flowEnvelope() = envelope(
        """[{"nodeName":"学院审批","operatorName":"王老师","actionName":"同意"}]""",
    )

    private class Harness(
        val repo: PortalAffairRepository,
        val epoch: MutableStateFlow<Long>,
        val cache: EncryptedCacheStore,
    )

    private fun harness(
        portal: PortalClient,
        bpm: BpmClient = mockk(relaxed = true),
        cache: EncryptedCacheStore = mockk(relaxed = true),
        startEpoch: Long = 1L,
    ): Harness {
        val epoch = MutableStateFlow(startEpoch)
        val auth = mockk<AuthSessionController>(relaxed = true)
        every { auth.casAccountEpoch } returns epoch
        every { auth.currentCasAccountEpoch() } answers { epoch.value }
        return Harness(PortalAffairRepository(portal, bpm, cache, auth), epoch, cache)
    }

    private suspend fun captureOutcome(block: suspend () -> List<PortalAffairItem>): Result<List<PortalAffairItem>> =
        try {
            Result.success(block())
        } catch (e: Throwable) {
            Result.failure(e)
        }

    @Test
    fun oldRefreshResponseArrivingAfterAccountSwitchDoesNotWriteCache() = runTest {
        val gate = CompletableDeferred<PortalClient.Envelope>()
        val portal = mockk<PortalClient>()
        coEvery { portal.get(any(), any()) } coAnswers { gate.await() }
        val h = harness(portal)

        val outcome = async(SupervisorJob()) { captureOutcome { h.repo.refresh(AffairTab.APPLY) } }
        runCurrent()
        h.epoch.value = 2L
        gate.complete(oldEnvelope())

        assertTrue(outcome.await().exceptionOrNull() is CancellationException)
        coVerify(exactly = 0) {
            h.cache.put(any<String>(), any(), any<PortalAffairSnapshot>(), any(), any<Long>())
        }
    }

    @Test
    fun accountSwitchDuringCacheWriteRollsBackOwnSnapshotAndThrowsCancellation() = runTest {
        val portal = mockk<PortalClient>()
        val cache = mockk<EncryptedCacheStore>()
        coEvery { portal.get(any(), any()) } returns oldEnvelope()
        val written = slot<PortalAffairSnapshot>()
        val writtenAt = slot<Long>()
        lateinit var h: Harness
        coEvery {
            cache.put(any<String>(), any(), capture(written), any<KSerializer<PortalAffairSnapshot>>(), capture(writtenAt))
        } coAnswers {
            // 写盘已经进入 IO 挂起点后才换号：仅在 put 前校验无法拦住这次旧写入。
            h.epoch.value = 2L
            Unit
        }
        coEvery {
            cache.get(any<String>(), any<KSerializer<PortalAffairSnapshot>>())
        } answers { CachedSnapshot(written.captured, writtenAt.captured) }
        coEvery { cache.clearKey(any()) } just Runs
        h = harness(portal, cache = cache)

        val outcome = captureOutcome { h.repo.refresh(AffairTab.APPLY) }

        assertTrue(outcome.exceptionOrNull() is CancellationException)
        assertEquals(listOf("old-1"), written.captured.items.map { it.id })
        coVerify(exactly = 1) {
            cache.put(applyKey, AuthKind.CAS, any<PortalAffairSnapshot>(), any<KSerializer<PortalAffairSnapshot>>(), any<Long>())
        }
        coVerify(exactly = 1) { cache.clearKey(applyKey) }
    }

    @Test
    fun rollbackDoesNotDeleteANewerSnapshotThatNoLongerMatchesOwnWrite() = runTest {
        val portal = mockk<PortalClient>()
        val cache = mockk<EncryptedCacheStore>()
        coEvery { portal.get(any(), any()) } returns oldEnvelope()
        val writtenAt = slot<Long>()
        lateinit var h: Harness
        coEvery {
            cache.put(any<String>(), any(), any<PortalAffairSnapshot>(), any<KSerializer<PortalAffairSnapshot>>(), capture(writtenAt))
        } coAnswers {
            h.epoch.value = 2L
            Unit
        }
        val newer = PortalAffairSnapshot(
            listOf(PortalAffairItem(id = "new-1", title = "新账号申请")),
        )
        coEvery {
            cache.get(any<String>(), any<KSerializer<PortalAffairSnapshot>>())
        } answers { CachedSnapshot(newer, writtenAt.captured + 1L) }
        coEvery { cache.clearKey(any()) } just Runs
        h = harness(portal, cache = cache)

        val outcome = captureOutcome { h.repo.refresh(AffairTab.APPLY) }

        assertTrue(outcome.exceptionOrNull() is CancellationException)
        coVerify(exactly = 0) { cache.clearKey(any()) }
    }

    @Test
    fun currentAccountRefreshStillWritesAndReturnsTheFreshList() = runTest {
        val portal = mockk<PortalClient>()
        val cache = mockk<EncryptedCacheStore>(relaxed = true)
        coEvery { portal.get(any(), any()) } returns newEnvelope()
        val written = slot<PortalAffairSnapshot>()
        coEvery {
            cache.put(any<String>(), any(), capture(written), any<KSerializer<PortalAffairSnapshot>>(), any<Long>())
        } just Runs
        val h = harness(portal, cache = cache)

        val items = h.repo.refresh(AffairTab.APPLY)

        assertEquals(listOf("new-1"), items.map { it.id })
        assertEquals(listOf("new-1"), written.captured.items.map { it.id })
        coVerify(exactly = 1) {
            cache.put(applyKey, AuthKind.CAS, any<PortalAffairSnapshot>(), any<KSerializer<PortalAffairSnapshot>>(), any<Long>())
        }
        coVerify(exactly = 0) { cache.clearKey(any()) }
    }

    @Test
    fun oldFlowRecordResponseArrivingAfterAccountSwitchIsCancelled() = runTest {
        val gate = CompletableDeferred<PortalClient.Envelope>()
        val portal = mockk<PortalClient>()
        coEvery { portal.get(any(), any()) } coAnswers { gate.await() }
        val h = harness(portal)
        val item = PortalAffairItem(id = "old-1", orunId = "run-1", title = "旧账号申请")
        val outcome = async(SupervisorJob()) {
            try {
                Result.success(h.repo.fetchFlowRecord(item))
            } catch (e: Throwable) {
                Result.failure(e)
            }
        }
        runCurrent()
        h.epoch.value = 2L
        gate.complete(flowEnvelope())

        assertTrue(outcome.await().exceptionOrNull() is CancellationException)
        coVerify(exactly = 0) {
            h.cache.put(any<String>(), any(), any<PortalAffairSnapshot>(), any(), any<Long>())
        }
    }

    @Test
    fun oldBpmFallbackResponseArrivingAfterAccountSwitchIsCancelledAndNotCached() = runTest {
        val portal = mockk<PortalClient>()
        val bpm = mockk<BpmClient>()
        val cache = mockk<EncryptedCacheStore>(relaxed = true)
        coEvery { portal.get(any(), any()) } coAnswers { throw AppError.Server(500, "门户不可用") }
        val bpmGate = CompletableDeferred<JsonElement>()
        coEvery { bpm.fetchTasksJson(AffairTab.APPLY.name) } coAnswers { bpmGate.await() }
        val h = harness(portal, bpm, cache)
        val outcome = async(SupervisorJob()) { captureOutcome { h.repo.refresh(AffairTab.APPLY) } }
        runCurrent()
        h.epoch.value = 2L
        bpmGate.complete(Json.parseToJsonElement("""[{"orunId":"bpm-old","title":"旧账号原生待办"}]"""))

        assertTrue(outcome.await().exceptionOrNull() is CancellationException)
        coVerify(exactly = 0) {
            cache.put(any<String>(), any(), any<PortalAffairSnapshot>(), any(), any<Long>())
        }
    }
}
