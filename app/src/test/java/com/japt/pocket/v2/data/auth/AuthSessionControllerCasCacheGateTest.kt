package com.japt.pocket.v2.data.auth

import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.core.network.MemoryCookieJar
import com.japt.pocket.v2.data.db.EncryptedCacheDao
import com.japt.pocket.v2.data.db.EncryptedCacheEntity
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.domain.auth.AuthKind
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * CAS 归属缓存提交门与会话清理的竞态测试（真实 EncryptedCacheStore + 记录/阻塞 DAO）。
 */
class AuthSessionControllerCasCacheGateTest {

    private class FakeCipher : TextCipher {
        override fun encrypt(plainText: String): String = "ENC:$plainText"
        override fun decrypt(cipherText: String): String? =
            if (cipherText.startsWith("ENC:")) cipherText.removePrefix("ENC:") else null
    }

    private class RecordingCacheDao : EncryptedCacheDao {
        private val map = MutableStateFlow<Map<String, EncryptedCacheEntity>>(emptyMap())
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun observe(key: String): Flow<EncryptedCacheEntity?> = map.map { it[key] }
        override suspend fun get(key: String): EncryptedCacheEntity? = map.value[key]
        override suspend fun upsert(entity: EncryptedCacheEntity) {
            events += "put:${entity.cacheKey}"
            map.value = map.value + (entity.cacheKey to entity)
        }
        override suspend fun delete(key: String) {
            events += "delete:$key"
            map.value = map.value - key
        }
        override suspend fun deleteByOwner(ownerAuth: String) {
            events += "clear:$ownerAuth"
            map.value = map.value.filterValues { it.ownerAuth != ownerAuth }
        }
        override suspend fun deleteAll() {
            events += "clearAll"
            map.value = emptyMap()
        }
        override fun observeCount(): Flow<Int> = map.map { it.size }
    }

    private class Fixture(initialCasHint: String?, initialZfLoggedIn: Boolean = false) {
        var casHint: String? = initialCasHint
        var casTgt: String? = "TGT-OLD"
        var casIssuedAt: Long = 100L
        var zfHint: String? = if (initialZfLoggedIn) initialCasHint else null
        var zfLoggedIn: Boolean = initialZfLoggedIn
        var zfLoginAt: Long = 200L
        var zfPassword: String? = null

        val tokenStore = mockk<TokenStore>(relaxed = true).also { store ->
            every { store.autoReloginEnabled } returns false
            every { store.casTgt } answers { this@Fixture.casTgt }
            every { store.casTgt = any() } answers { this@Fixture.casTgt = firstArg() }
            every { store.casTgtIssuedAt } answers { this@Fixture.casIssuedAt }
            every { store.casTgtIssuedAt = any() } answers { this@Fixture.casIssuedAt = firstArg() }
            every { store.casAccountHint } answers { this@Fixture.casHint }
            every { store.casAccountHint = any() } answers { this@Fixture.casHint = firstArg() }
            every { store.zfLoggedIn } answers { this@Fixture.zfLoggedIn }
            every { store.zfLoggedIn = any() } answers { this@Fixture.zfLoggedIn = firstArg() }
            every { store.zfLoginAt } answers { this@Fixture.zfLoginAt }
            every { store.zfLoginAt = any() } answers { this@Fixture.zfLoginAt = firstArg() }
            every { store.zfAccountHint } answers { this@Fixture.zfHint }
            every { store.zfAccountHint = any() } answers { this@Fixture.zfHint = firstArg() }
            every { store.zfSavedPassword } answers { this@Fixture.zfPassword }
            every { store.zfSavedPassword = any() } answers { this@Fixture.zfPassword = firstArg() }
        }
        val casClient = mockk<CasClient>(relaxed = true).also { client ->
            coEvery { client.login(any(), any(), any(), any(), any(), any()) } answers {
                CasClient.LoginResult("TGT-${firstArg<String>()}", null)
            }
        }
        val zfAuthClient = mockk<ZfAuthClient>(relaxed = true)
        val dao = RecordingCacheDao()
        val cacheStore = EncryptedCacheStore(dao, FakeCipher(), Json { ignoreUnknownKeys = true })
        val controller = AuthSessionController(
            tokenStore = tokenStore,
            casClient = casClient,
            zfAuthClient = zfAuthClient,
            cacheStore = cacheStore,
            portalCookieJar = MemoryCookieJar(),
            libCookieJar = MemoryCookieJar(),
            bpmCookieJar = MemoryCookieJar(),
            zfCookieJar = MemoryCookieJar(),
        )
    }

    @Test
    fun casCacheCommitIsBoundToCapturedAccountEpoch() = runBlocking {
        val f = Fixture(initialCasHint = "20240000")
        val epochA = f.controller.currentCasAccountEpoch()
        var runs = 0

        assertTrue(
            f.controller.commitCasCacheIfCurrent(epochA) {
                runs++
                f.cacheStore.put("probe_cas", AuthKind.CAS, "account-A-form", String.serializer())
            },
        )
        assertEquals(1, runs)
        assertNotNull(f.cacheStore.get("probe_cas", String.serializer()))

        f.controller.signOut(AuthKind.CAS)

        assertEquals(epochA + 1, f.controller.currentCasAccountEpoch())
        assertNull(f.cacheStore.get("probe_cas", String.serializer()))
        assertFalse(f.controller.commitCasCacheIfCurrent(epochA) { runs++ })
        assertEquals(1, runs)
        assertTrue(f.dao.events.indexOf("put:probe_cas") < f.dao.events.indexOf("clear:CAS"))
    }

    @Test
    fun sameAccountReloginKeepsCasEpochAndDoesNotClearCasOrOtherServiceCache() = runBlocking {
        val f = Fixture(initialCasHint = "20240001", initialZfLoggedIn = true)
        val casEpoch = f.controller.currentCasAccountEpoch()
        val zfEpoch = f.controller.currentZfAccountEpoch()
        f.cacheStore.put("probe_cas", AuthKind.CAS, "cas-A", String.serializer())
        f.cacheStore.put("probe_zf", AuthKind.ZF, "zf-A", String.serializer())

        f.controller.loginCas("20240001", "new-password", null, null, rememberCredentials = false)

        assertEquals(casEpoch, f.controller.currentCasAccountEpoch())
        assertEquals(zfEpoch, f.controller.currentZfAccountEpoch())
        assertEquals("cas-A", f.cacheStore.get("probe_cas", String.serializer())?.value)
        assertEquals("zf-A", f.cacheStore.get("probe_zf", String.serializer())?.value)
        assertTrue(f.zfLoggedIn)
        assertTrue(f.dao.events.none { it.startsWith("clear") })
        verify(exactly = 0) { f.zfAuthClient.invalidateSession() }
    }

    @Test
    fun accountSwitchWaitsForInflightCasCommitAndClearsPublishedCache() = runBlocking {
        val f = Fixture(initialCasHint = "20240000")
        val epochA = f.controller.currentCasAccountEpoch()
        assertTrue(
            f.controller.commitCasCacheIfCurrent(epochA) {
                f.cacheStore.put("probe_cas", AuthKind.CAS, "cas-A", String.serializer())
            },
        )
        f.cacheStore.put("probe_other", null, "unowned", String.serializer())
        val gateEntered = CountDownLatch(1)
        val releaseGate = CountDownLatch(1)
        val commit = async(Dispatchers.IO) {
            f.controller.commitCasCacheIfCurrent(epochA) {
                gateEntered.countDown()
                assertTrue(releaseGate.await(5, TimeUnit.SECONDS))
                f.cacheStore.put("probe_cas", AuthKind.CAS, "published-by-old-request", String.serializer())
            }
        }
        try {
            assertTrue(gateEntered.await(5, TimeUnit.SECONDS))
            val switch = async(Dispatchers.IO) {
                f.controller.loginCas("20240002", "pw", null, null, rememberCredentials = false)
            }
            // 旧请求仍在提交门内时，换号清理必须等待，不能先清后写。
            assertNull(withTimeoutOrNull(300L) { switch.await() })
            assertFalse(f.dao.events.contains("clear:CAS"))

            releaseGate.countDown()
            assertTrue(commit.await())
            switch.await()
        } finally {
            releaseGate.countDown()
        }

        assertEquals(epochA + 1, f.controller.currentCasAccountEpoch())
        val ordered = f.dao.events.filter { it == "put:probe_cas" || it == "clear:CAS" }
        assertEquals(listOf("put:probe_cas", "put:probe_cas", "clear:CAS"), ordered)
        assertNull(f.cacheStore.get("probe_cas", String.serializer()))
        // 仅 CAS 归属缓存被换号清理；无归属/其他服务缓存不在本次清理范围。
        assertEquals("unowned", f.cacheStore.get("probe_other", String.serializer())?.value)
    }

    @Test
    fun signOutWaitsForInflightCasCommitSoStaleWriteCannotLandAfterClear() = runBlocking {
        val f = Fixture(initialCasHint = "20240000")
        val epochA = f.controller.currentCasAccountEpoch()
        val gateEntered = CountDownLatch(1)
        val releaseGate = CountDownLatch(1)
        val commit = async(Dispatchers.IO) {
            f.controller.commitCasCacheIfCurrent(epochA) {
                gateEntered.countDown()
                assertTrue(releaseGate.await(5, TimeUnit.SECONDS))
                f.cacheStore.put("probe_cas", AuthKind.CAS, "published-during-logout", String.serializer())
            }
        }
        try {
            assertTrue(gateEntered.await(5, TimeUnit.SECONDS))
            val logout = async(Dispatchers.IO) { f.controller.signOut(AuthKind.CAS) }
            assertNull(withTimeoutOrNull(300L) { logout.await() })
            assertFalse(f.dao.events.contains("clear:CAS"))

            releaseGate.countDown()
            assertTrue(commit.await())
            logout.await()
        } finally {
            releaseGate.countDown()
        }

        val ordered = f.dao.events.filter { it == "put:probe_cas" || it == "clear:CAS" }
        assertEquals(listOf("put:probe_cas", "clear:CAS"), ordered)
        assertNull(f.cacheStore.get("probe_cas", String.serializer()))
    }
}
