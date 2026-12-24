package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.data.auth.AuthAccountInfo
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.db.EncryptedCacheDao
import com.japt.pocket.v2.data.db.EncryptedCacheEntity
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.db.ScheduleDao
import com.japt.pocket.v2.data.schedule.ScheduleRepository
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.Semester
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ZfSyncCoordinatorOwnershipTest {

    private class FakeCipher : TextCipher {
        override fun encrypt(plainText: String): String = "ENC:$plainText"
        override fun decrypt(cipherText: String): String? =
            if (cipherText.startsWith("ENC:")) cipherText.removePrefix("ENC:") else null
    }

    private class InMemoryCacheDao : EncryptedCacheDao {
        val map = MutableStateFlow<Map<String, EncryptedCacheEntity>>(emptyMap())

        override fun observe(key: String): Flow<EncryptedCacheEntity?> = map.map { it[key] }
        override suspend fun get(key: String): EncryptedCacheEntity? = map.value[key]
        override suspend fun upsert(entity: EncryptedCacheEntity) {
            map.value = map.value + (entity.cacheKey to entity)
        }
        override suspend fun delete(key: String) {
            map.value = map.value - key
        }
        override suspend fun deleteByOwner(ownerAuth: String) {
            map.value = map.value.filterValues { it.ownerAuth != ownerAuth }
        }
        override suspend fun deleteAll() {
            map.value = emptyMap()
        }
        override fun observeCount(): Flow<Int> =
            map.map { entries -> entries.keys.count { it != EncryptedCacheStore.KEY_ZF_SCHEDULE_OWNER } }
    }

    private class Fixture(initialAccount: String = "2023001") {
        val cacheDao = InMemoryCacheDao()
        val scheduleDao = mockk<ScheduleDao>(relaxed = true)
        val store = EncryptedCacheStore(cacheDao, FakeCipher(), Json)
        val zfClient = mockk<ZfClient>(relaxed = true)
        val repository = mockk<ScheduleRepository>(relaxed = true)
        val infoFlow = MutableStateFlow(accountInfo(initialAccount))
        var casAccountEpoch = 0L
        var zfAccountEpoch = 0L
        val authSession = mockk<AuthSessionController>(relaxed = true)
        val coordinator: ZfSyncCoordinator

        init {
            every { authSession.accountInfo } returns infoFlow
            every { authSession.currentCasAccountEpoch() } answers { casAccountEpoch }
            every { authSession.currentZfAccountEpoch() } answers { zfAccountEpoch }

            val active = Semester(
                id = 1L,
                name = "2025-2026",
                term = 2,
                startDate = "2025-09-01",
                totalWeeks = 18,
                isActive = true,
            )
            every { repository.semesters } returns MutableStateFlow(emptyList())
            coEvery { repository.ensureBootstrap(any()) } returns active
            coEvery { zfClient.fetchActiveTerm() } returns ("2025-2026" to "12")
            coEvery { zfClient.fetchOfficialCalendar(any(), any()) } returns null
            coEvery { zfClient.fetchStudentProfile() } returns null
            coEvery { zfClient.fetchEnrolledCourses(any(), any()) } returns emptyList()
            coEvery { zfClient.fetchEvalPendingCount() } returns 0
            coEvery { zfClient.fetchAcademicWarnings() } returns emptyList()
            coEvery { scheduleDao.countCoursesBySource(any()) } returns 0
            coordinator = ZfSyncCoordinator(zfClient, repository, store, authSession, scheduleDao)
        }

        fun switchTo(account: String) {
            zfAccountEpoch += 1
            infoFlow.value = accountInfo(account)
        }
    }

    @Test
    fun legacyUnscopedCachesAreNeverShownAndAccountSwitchChangesObservedKey() = runTest {
        val f = Fixture()
        val legacy = ZfCalendarInfo(xnm = "2025", xqm = "12", totalWeeks = 18)
        f.store.put(ZfSyncCoordinator.KEY_CALENDAR, AuthKind.ZF, legacy, ZfCalendarInfo.serializer())
        assertNull("旧版无 owner 的 ZF key 不可作为当前账号回退", f.coordinator.observeCalendar().first())

        val ownerA = zfAccountOwner(f.infoFlow.value)!!
        f.store.put(
            ownerScopedKey(ZfSyncCoordinator.KEY_CALENDAR, ownerA),
            AuthKind.ZF,
            legacy.copy(totalWeeks = 19),
            ZfCalendarInfo.serializer(),
        )
        assertEquals(19, f.coordinator.observeCalendar().first()?.value?.totalWeeks)

        f.switchTo("2023002")
        assertNull("切到账号 B 后不可再观察 A 的 scoped key", f.coordinator.observeCalendar().first())
        val ownerB = zfAccountOwner(f.infoFlow.value)!!
        f.store.put(
            ownerScopedKey(ZfSyncCoordinator.KEY_CALENDAR, ownerB),
            AuthKind.ZF,
            legacy.copy(totalWeeks = 20),
            ZfCalendarInfo.serializer(),
        )
        assertEquals(20, f.coordinator.observeCalendar().first()?.value?.totalWeeks)
    }

    @Test
    fun inFlightRefreshCannotWriteRoomOrCacheAfterAccountEpochChanges() = runTest {
        val f = Fixture()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val calendar = ZfCalendarInfo(
            xnm = "2025",
            xqm = "12",
            startDate = "2025-09-01",
            endDate = "2026-01-18",
            totalWeeks = 18,
        )
        coEvery { f.zfClient.fetchOfficialCalendar(any(), any()) } coAnswers {
            started.complete(Unit)
            gate.await()
            calendar
        }
        coEvery { f.zfClient.fetchStudentProfile() } returns ZfStudentProfile(name = "旧账号")
        coEvery { f.zfClient.fetchEvalPendingCount() } returns 2
        coEvery { f.zfClient.fetchAcademicWarnings() } returns listOf("旧账号预警")

        val job = async { f.coordinator.refreshAcademicOnly() }
        started.await()
        // 模拟切号已推进账号代次/发布新账号；在途旧请求随后才返回。
        f.switchTo("2023002")
        gate.complete(Unit)
        try {
            job.await()
            fail("旧账号在途同步必须被取消，不能返回结果")
        } catch (_: CancellationException) {
            // expected
        }

        assertTrue("旧请求不得写 owner 标记或任何 scoped cache", f.cacheDao.map.value.isEmpty())
        assertNull(f.store.zfScheduleOwner())
        coVerify(exactly = 0) { f.repository.saveImportedSemester(any()) }
    }

    @Test
    fun epochChangedBeforeNewAccountIsPublishedCannotStartANewSync() = runTest {
        val f = Fixture()
        // 模拟 AuthSession 的极短窗口：epoch 已改变、旧 accountInfo 尚未 publish。
        f.zfAccountEpoch = 1L
        try {
            f.coordinator.refreshAcademicOnly()
            fail("未发布的账号代次不能开启同步")
        } catch (_: CancellationException) {
            // expected
        }
        coVerify(exactly = 0) { f.repository.ensureBootstrap(any()) }
        coVerify(exactly = 0) { f.zfClient.fetchActiveTerm() }
        assertTrue(f.cacheDao.map.value.isEmpty())
    }

    @Test
    fun currentAccountRefreshCommitsOnlyUnderItsOwnScopedKeys() = runTest {
        val f = Fixture()
        val ownerA = zfAccountOwner(f.infoFlow.value)!!
        f.store.put("stale#$ownerA", AuthKind.ZF, ZfStudentProfile(name = "A"), ZfStudentProfile.serializer())
        f.switchTo("2023002")
        yield()
        val ownerB = zfAccountOwner(f.infoFlow.value)!!

        f.coordinator.refreshAcademicOnly()

        assertEquals(ownerB, f.store.zfScheduleOwner())
        assertNull(f.store.get("stale#$ownerA", ZfStudentProfile.serializer()))
        assertNotNull(
            f.store.get(
                ownerScopedKey(ZfSyncCoordinator.KEY_ENROLLED, ownerB),
                ZfEnrolledCoursesSnapshot.serializer(),
            ),
        )
        assertNull(
            f.store.get(
                ownerScopedKey(ZfSyncCoordinator.KEY_ENROLLED, ownerA),
                ZfEnrolledCoursesSnapshot.serializer(),
            ),
        )
    }

    @Test
    fun autoSyncDoesNotTreatLegacyOrForeignRowsAsCurrentAccountsCourses() = runTest {
        val f = Fixture()
        val ownerA = zfAccountOwner(f.infoFlow.value)!!
        coEvery { f.scheduleDao.countCoursesBySource(Course.SOURCE_ZF) } returns 1
        f.store.withZfScheduleOwner(ownerA) {
            f.store.put(
                ownerScopedKey(ZfSyncCoordinator.KEY_CALENDAR, ownerA),
                AuthKind.ZF,
                ZfCalendarInfo(xnm = "2025", xqm = "12"),
                ZfCalendarInfo.serializer(),
            )
            f.store.put(
                ownerScopedKey(ZfSyncCoordinator.KEY_PROFILE, ownerA),
                AuthKind.ZF,
                ZfStudentProfile(name = "当前账号"),
                ZfStudentProfile.serializer(),
            )
        }
        f.coordinator.autoSyncIfEmpty()
        coVerify(exactly = 0) { f.zfClient.fetchActiveTerm() }

        // owner 标记丢失但旧 ZF 行仍非空：不可跳过。
        f.store.clearOwner(AuthKind.ZF)
        coEvery { f.zfClient.fetchActiveTerm() } returns null
        f.coordinator.autoSyncIfEmpty()
        coVerify(exactly = 1) { f.zfClient.fetchActiveTerm() }

        // Room 中仍是非空旧数据，但归属是另一个 owner：同样不可跳过。
        val ownerOld = zfAccountOwner(accountInfo("2022000"))!!
        f.store.withZfScheduleOwner(ownerOld) {
            f.store.put(
                ownerScopedKey(ZfSyncCoordinator.KEY_CALENDAR, ownerOld),
                AuthKind.ZF,
                ZfCalendarInfo(xnm = "2025", xqm = "12"),
                ZfCalendarInfo.serializer(),
            )
        }
        f.coordinator.autoSyncIfEmpty()
        coVerify(exactly = 2) { f.zfClient.fetchActiveTerm() }
    }

}

private fun accountInfo(account: String, connected: Boolean = true) = AuthAccountInfo(
    initialized = true,
    casConnected = connected,
    casAccountHint = account,
    zfConnected = connected,
    zfAccountHint = account,
)
