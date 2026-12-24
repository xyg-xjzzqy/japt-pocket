package com.japt.pocket.v2.data.volunteer

import com.japt.pocket.v2.data.auth.SessionCacheFixture
import com.japt.pocket.v2.data.swzx.SwzxAppClient
import com.japt.pocket.v2.domain.auth.AuthKind
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 志愿缓存的读改写提交与退出/换号清理互斥；旧账号写入不能越过清缓存落盘。 */
class VolunteerRepositoryCacheGateTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun newRepository(f: SessionCacheFixture): VolunteerRepository {
        val swzx = mockk<SwzxAppClient>(relaxed = true)
        coEvery { swzx.postJson(any(), any(), any()) } returns SwzxAppClient.SwzxEnvelope(
            success = true,
            code = 200,
            message = "ok",
            data = json.parseToJsonElement(
                """{"rows":[{"HDMC":"旧账号志愿活动","HDID":"h1"}]}""",
            ),
        )
        return VolunteerRepository(swzx, f.cacheStore, f.controller)
    }

    @Test
    fun signOutWaitsForInFlightVolunteerUpsertBeforeClearingCache() = runBlocking {
        runStaleWriteRace { f -> f.controller.signOut(AuthKind.CAS) }
    }

    @Test
    fun accountSwitchWaitsForInFlightVolunteerUpsertBeforeClearingCache() = runBlocking {
        runStaleWriteRace { f ->
            f.controller.loginCas("20240001", "pw", null, null, rememberCredentials = false)
        }
    }

    private suspend fun runStaleWriteRace(cleanup: suspend (SessionCacheFixture) -> Unit) = runBlocking {
        val f = SessionCacheFixture()
        val repo = newRepository(f)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        f.dao.beforeUpsert = { entity ->
            if (entity.cacheKey == VolunteerRepository.CACHE_KEY) {
                entered.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
            }
        }
        val fetch = async(Dispatchers.IO) { repo.fetchActivities("", false, 30) }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val cleanupJob = async(Dispatchers.IO) { cleanup(f) }
            // 修复前：清理只取会话提交锁，不等待志愿缓存互斥锁中的 upsert，返回后旧账号快照又落盘。
            val completedBeforeWaiter = withTimeoutOrNull(300L) { cleanupJob.await() } != null
            release.countDown()
            val activities = fetch.await()
            if (!completedBeforeWaiter) cleanupJob.await()
            assertEquals(listOf("旧账号志愿活动"), activities.map { it.title })
            assertFalse("退出/换号必须等待在途缓存提交完成，不能先清后写", completedBeforeWaiter)
            assertNull(f.cacheStore.get(VolunteerRepository.CACHE_KEY, VolunteerCacheSnapshot.serializer()))
            val ordered = f.dao.events.filter {
                it == "put:${VolunteerRepository.CACHE_KEY}" || it == "clear:CAS"
            }
            assertEquals(
                listOf("put:${VolunteerRepository.CACHE_KEY}", "clear:CAS"),
                ordered,
            )
        } finally {
            release.countDown()
            fetch.cancel()
        }
    }
}
