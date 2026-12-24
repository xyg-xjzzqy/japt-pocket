package com.japt.pocket.v2.data.qzxy

import android.content.Context
import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.db.EncryptedCacheDao
import com.japt.pocket.v2.data.db.EncryptedCacheEntity
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 趣智已保存设备读改写的账号隔离与并发安全测试（真实 EncryptedCacheStore + 可注入延迟/阻塞的 DAO）。
 */
class QzxyRepositorySavedDeviceTest {

    private companion object {
        const val DEVICES_KEY = "qzxy_saved_devices_v1"
    }

    private class FakeCipher : TextCipher {
        override fun encrypt(plainText: String): String = "ENC:$plainText"
        override fun decrypt(cipherText: String): String? =
            if (cipherText.startsWith("ENC:")) cipherText.removePrefix("ENC:") else null
    }

    private class ControlledCacheDao : EncryptedCacheDao {
        private val map = MutableStateFlow<Map<String, EncryptedCacheEntity>>(emptyMap())
        @Volatile var blockDevicesGet = false
        @Volatile var devicesGetDelayMs = 0L
        val getEntered = CountDownLatch(1)
        val releaseGet = CountDownLatch(1)

        override fun observe(key: String): Flow<EncryptedCacheEntity?> = map.map { it[key] }

        override suspend fun get(key: String): EncryptedCacheEntity? {
            // 模拟真实 Room/加解密调度的挂起：先取快照，再挂起，最后返回旧快照。
            val snapshot = map.value[key]
            if (key == DEVICES_KEY) {
                if (blockDevicesGet) {
                    getEntered.countDown()
                    releaseGet.await(5, TimeUnit.SECONDS)
                }
                if (devicesGetDelayMs > 0) delay(devicesGetDelayMs)
            }
            return snapshot
        }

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

        override fun observeCount(): Flow<Int> = map.map { it.size }
    }

    private class Fixture(seedDevices: List<QzxyDevice>) {
        val dao = ControlledCacheDao()
        private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val cacheStore = EncryptedCacheStore(dao, FakeCipher(), json)
        private val sessionRaw = json.encodeToString(
            QzxySession(
                loginCode = "login-A",
                userId = "user-A",
                accountId = "account-A",
                projectId = "project-A",
                telephone = "13800000000",
                displayName = "账号A",
            ),
        )
        val tokenStore = mockk<TokenStore>(relaxed = true).also { store ->
            every { store.getSecret("qzxy_session_json") } returns sessionRaw
        }
        val context = mockk<Context>(relaxed = true).also { ctx ->
            // 让懒加载的 QzxyBleController 在 JVM 单测中拿到“无蓝牙适配器”，disconnect/构造不触碰真实系统服务。
            every { ctx.getSystemService(any<String>()) } returns null
        }
        val repo = QzxyRepository(
            context = context,
            http = mockk<OkHttpClient>(relaxed = true),
            tokenStore = tokenStore,
            cacheStore = cacheStore,
        )

        init {
            runBlocking { cacheStore.put(DEVICES_KEY, null, QzxySavedDevices(seedDevices), QzxySavedDevices.serializer()) }
        }
    }

    private fun device(mac: String, isBle: Boolean = false) = QzxyDevice(
        deviceId = "id-$mac",
        deviceName = "饮水-$mac",
        macPlain = mac,
        isBle = isBle,
    )

    private suspend fun savedDevices(f: Fixture): List<QzxyDevice> =
        f.cacheStore.get(DEVICES_KEY, QzxySavedDevices.serializer())?.value?.devices.orEmpty()

    @Test
    fun removeAndTogglePreserveNormalReadModifyWriteBehavior() = runBlocking {
        val f = Fixture(listOf(device("AA"), device("BB"), device("CC")))
        assertTrue(f.repo.session.value.isLoggedIn)

        f.repo.toggleDeviceBleMode("AA", true)
        f.repo.removeSavedDevice("BB")

        val remaining = savedDevices(f)
        assertEquals(listOf("AA", "CC"), remaining.map { it.macPlain })
        assertTrue(remaining.first { it.macPlain == "AA" }.isBle)
        assertFalse(remaining.first { it.macPlain == "CC" }.isBle)
    }

    @Test
    fun revokedSessionRejectsBothMutationsWithoutTouchingSavedDevices() = runBlocking {
        val f = Fixture(listOf(device("AA"), device("BB"), device("CC")))
        f.repo.invalidateSessionNow()
        assertFalse(f.repo.session.value.isLoggedIn)

        val removeError = runCatching { f.repo.removeSavedDevice("AA") }.exceptionOrNull()
        val toggleError = runCatching { f.repo.toggleDeviceBleMode("BB", true) }.exceptionOrNull()

        assertTrue("removeSavedDevice should require login, got $removeError", removeError is AppError.ReLoginRequired)
        assertTrue("toggleDeviceBleMode should require login, got $toggleError", toggleError is AppError.ReLoginRequired)
        val after = savedDevices(f)
        assertEquals(listOf("AA", "BB", "CC"), after.map { it.macPlain })
        assertTrue(after.none { it.isBle })
    }

    @Test
    fun logoutDuringCacheReadCancelsToggleAndPreventsStaleWriteBack() = runBlocking {
        val f = Fixture(listOf(device("AA"), device("BB"), device("CC")))
        f.dao.blockDevicesGet = true

        val pending = async(Dispatchers.IO) { f.repo.toggleDeviceBleMode("AA", true) }
        try {
            assertTrue(f.dao.getEntered.await(5, TimeUnit.SECONDS))
            // 读改写已拿到旧快照并挂起期间退出：invalidateSessionNow 不取 accountMutex，靠发布前二次校验拦截。
            f.repo.invalidateSessionNow()
            f.dao.releaseGet.countDown()

            val error = runCatching { pending.await() }.exceptionOrNull()
            assertTrue("stale toggle should be cancelled, got $error", error is CancellationException)
            val after = savedDevices(f)
            assertEquals(listOf("AA", "BB", "CC"), after.map { it.macPlain })
            assertTrue(after.none { it.isBle })
        } finally {
            f.dao.blockDevicesGet = false
            f.dao.releaseGet.countDown()
        }
    }

    @Test
    fun logoutDuringCacheReadCancelsRemoveAndPreventsStaleWriteBack() = runBlocking {
        val f = Fixture(listOf(device("AA"), device("BB"), device("CC")))
        f.dao.blockDevicesGet = true

        val pending = async(Dispatchers.IO) { f.repo.removeSavedDevice("AA") }
        try {
            assertTrue(f.dao.getEntered.await(5, TimeUnit.SECONDS))
            f.repo.invalidateSessionNow()
            f.dao.releaseGet.countDown()

            val error = runCatching { pending.await() }.exceptionOrNull()
            assertTrue("stale remove should be cancelled, got $error", error is CancellationException)
            assertEquals(listOf("AA", "BB", "CC"), savedDevices(f).map { it.macPlain })
        } finally {
            f.dao.blockDevicesGet = false
            f.dao.releaseGet.countDown()
        }
    }

    @Test
    fun concurrentRemoveAndTogglesDoNotLoseReadModifyWriteUpdates() = runBlocking {
        val f = Fixture(listOf(device("AA"), device("BB"), device("CC")))
        // 让每次读都挂起：无互斥时多个请求都会基于同一份旧快照写回并互相覆盖。
        f.dao.devicesGetDelayMs = 120L

        awaitAll(
            async(Dispatchers.IO) { f.repo.toggleDeviceBleMode("AA", true) },
            async(Dispatchers.IO) { f.repo.toggleDeviceBleMode("BB", true) },
            async(Dispatchers.IO) { f.repo.removeSavedDevice("CC") },
        )

        val after = savedDevices(f)
        assertEquals(listOf("AA", "BB"), after.map { it.macPlain })
        assertTrue(after.first { it.macPlain == "AA" }.isBle)
        assertTrue(after.first { it.macPlain == "BB" }.isBle)
    }
}
