package com.japt.pocket.v2.data.db

import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.core.network.TransportFailure
import com.japt.pocket.v2.core.network.networkErrorOf
import com.japt.pocket.v2.domain.auth.AuthKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class EncryptedCacheAndTransportTest {

    @Serializable
    private data class SampleBalance(val amount: Double, val label: String)

    private class FakeCipher : TextCipher {
        override fun encrypt(plainText: String): String = "ENC:$plainText"
        override fun decrypt(cipherText: String): String? =
            if (cipherText.startsWith("ENC:")) cipherText.removePrefix("ENC:") else null
    }

    private class InMemoryCacheDao : EncryptedCacheDao {
        private val map = MutableStateFlow<Map<String, EncryptedCacheEntity>>(emptyMap())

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
        override fun observeCount(): Flow<Int> = map.map { it.size }
    }

    @Test
    fun encryptedCacheStoresDecryptsAndPurgesByAuthOwner() = runTest {
        val dao = InMemoryCacheDao()
        val store = EncryptedCacheStore(dao, FakeCipher(), Json)

        store.put("card_balance", AuthKind.CAS, SampleBalance(42.5, "一卡通"), SampleBalance.serializer(), 1000L)
        store.put("grades", AuthKind.ZF, SampleBalance(91.0, "均分"), SampleBalance.serializer(), 2000L)

        // 原始表里必须是密文而非明文
        assertTrue(dao.get("card_balance")!!.cipherText.startsWith("ENC:"))

        val snap = store.get("card_balance", SampleBalance.serializer())
        assertNotNull(snap)
        assertEquals(42.5, snap!!.value.amount, 0.001)
        assertEquals(1000L, snap.updatedAtMillis)

        // 退出 CAS 只清 CAS 缓存，不影响 ZF
        store.clearOwner(AuthKind.CAS)
        assertNull(store.get("card_balance", SampleBalance.serializer()))
        assertNotNull(store.get("grades", SampleBalance.serializer()))
        assertEquals(1, store.observeEntryCount().first())
    }

    @Test
    fun transportFailureClassifiesTransientAndCancellationCorrectly() {
        assertTrue(TransportFailure.isTransient(EOFException("unexpected end of stream")))
        assertTrue(TransportFailure.isTransient(IOException("Connection reset by peer")))
        assertFalse(TransportFailure.isTransient(IOException("Canceled")))
        assertEquals(TransportFailure.Kind.TIMEOUT, TransportFailure.kind(SocketTimeoutException("read timed out")))
    }

    @Test
    fun userFacingNetworkErrorsNeverLeakRawHostPortOrIpv6Address() {
        val raw = IOException(
            "failed to connect to www.japt.com.cn/2409:8738:9811:c30::2 (port 443) " +
                "from /2409:8938:983c:4101:7476:ffff:febf:ea1a (port 53518) after 15000ms",
        )
        val error = networkErrorOf("智慧门户 /api/private/path?token=secret", raw)
        val text = error.message.orEmpty()
        assertTrue(text.startsWith("连接智慧门户失败："))
        assertFalse(text.contains("www.japt.com.cn"))
        assertFalse(text.contains("2409:"))
        assertFalse(text.contains("port"))
        assertFalse(text.contains("token"))
        assertFalse(text.contains("failed to connect"))

        val dns = networkErrorOf("学校官网", UnknownHostException("secret.internal"))
        assertEquals("连接学校官网失败：无法解析服务器地址，请检查网络后重试", dns.message)
        assertFalse(dns.message!!.contains("secret.internal"))

        val timeout = networkErrorOf("学生请假 /restfulBpm/private", SocketTimeoutException("read timed out"), "自动重建会话重试仍失败")
        assertTrue(timeout.message!!.contains("连接学生请假失败：连接超时"))
        assertTrue(timeout.message!!.contains("自动重建会话重试仍失败"))
        assertFalse(timeout.message!!.contains("read timed out"))
    }
}
