package com.japt.pocket.v2.data.hall

import com.japt.pocket.v2.data.auth.SessionCacheFixture
import com.japt.pocket.v2.data.portal.PortalClient
import com.japt.pocket.v2.data.swzx.SwzxAppClient
import com.japt.pocket.v2.domain.auth.AuthKind
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 办事大厅刷新在 DAO 写入前被退出/换号打断时，旧快照不得在清理后落盘。 */
class ServiceHallRepositoryCacheGateTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun newRepository(f: SessionCacheFixture): ServiceHallRepository {
        val portal = mockk<PortalClient>(relaxed = true)
        val swzx = mockk<SwzxAppClient>(relaxed = true)
        coEvery { portal.get(any(), any()) } returns PortalClient.Envelope(
            success = true,
            message = "ok",
            statusCode = 200,
            data = json.parseToJsonElement(
                """{"records":[{"classifyName":"学工事务","appId":"a1","appName":"旧账号办事事项"}]}""",
            ),
        )
        coEvery { swzx.currentUserId(any()) } returns "20240000"
        coEvery { swzx.get(any(), any(), any()) } answers {
            val path = secondArg<String>()
            val data: JsonElement = if (path.contains("getCsszByCsbz")) {
                json.parseToJsonElement("""{"csz":"holiday-process-123456"}""")
            } else {
                json.parseToJsonElement(
                    """[{"PKID":"p1","FBBT":"旧账号离校批次","DJRQ":"2026-01-01","DJID":"dj1"}]""",
                )
            }
            SwzxAppClient.SwzxEnvelope(true, 200, "ok", data)
        }
        return ServiceHallRepository(portal, swzx, f.cacheStore, f.controller)
    }

    @Test
    fun signOutWaitsForInFlightHallCacheWriteAndLeavesNoStaleSnapshot() = runBlocking {
        val f = SessionCacheFixture()
        val repo = newRepository(f)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        f.dao.beforeUpsert = { entity ->
            if (entity.cacheKey == ServiceHallRepository.CACHE_KEY) {
                entered.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
            }
        }
        val refreshJob = async(Dispatchers.IO) { repo.refreshAllOutcome() }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val signOut = async(Dispatchers.IO) { f.controller.signOut(AuthKind.CAS) }
            // 修复前：退出不持有会话提交锁，会在阻塞的 upsert 结束前返回并被清理，随后旧数据落盘。
            val completedBeforeWaiter = withTimeoutOrNull(300L) { signOut.await() } != null
            release.countDown()
            val outcome = refreshJob.await()
            if (!completedBeforeWaiter) signOut.await()
            assertTrue(outcome is ServiceHallRefreshOutcome.Complete)
            assertFalse("退出/换号必须等待在途缓存提交完成，不能先清后写", completedBeforeWaiter)
            assertNull(f.cacheStore.get(ServiceHallRepository.CACHE_KEY, ServiceHallSnapshot.serializer()))
            val ordered = f.dao.events.filter {
                it == "put:${ServiceHallRepository.CACHE_KEY}" || it == "clear:CAS"
            }
            assertEquals(
                listOf("put:${ServiceHallRepository.CACHE_KEY}", "clear:CAS"),
                ordered,
            )
        } finally {
            release.countDown()
            refreshJob.cancel()
        }
    }
}
