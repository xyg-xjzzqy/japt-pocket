package com.japt.pocket.v2.data.auth

import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.core.network.MemoryCookieJar
import com.japt.pocket.v2.data.db.EncryptedCacheDao
import com.japt.pocket.v2.data.db.EncryptedCacheEntity
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import java.util.Collections

/** 给业务仓库的会话提交门测试使用：真实缓存/控制器 + 可在写库前卡住的 DAO。 */
internal class BlockingCacheDao : EncryptedCacheDao {
    private val lock = Any()
    private val map = MutableStateFlow<Map<String, EncryptedCacheEntity>>(emptyMap())
    val events: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @Volatile
    var beforeUpsert: ((EncryptedCacheEntity) -> Unit)? = null

    override fun observe(key: String): Flow<EncryptedCacheEntity?> = map.map { it[key] }

    override suspend fun get(key: String): EncryptedCacheEntity? = map.value[key]

    override suspend fun upsert(entity: EncryptedCacheEntity) {
        beforeUpsert?.invoke(entity)
        synchronized(lock) {
            events += "put:${entity.cacheKey}"
            map.value = map.value + (entity.cacheKey to entity)
        }
    }

    override suspend fun delete(key: String) {
        synchronized(lock) {
            events += "delete:$key"
            map.value = map.value - key
        }
    }

    override suspend fun deleteByOwner(ownerAuth: String) {
        synchronized(lock) {
            events += "clear:$ownerAuth"
            map.value = map.value.filterValues { it.ownerAuth != ownerAuth }
        }
    }

    override suspend fun deleteAll() {
        synchronized(lock) {
            events += "clearAll"
            map.value = emptyMap()
        }
    }

    override fun observeCount(): Flow<Int> = map.map { it.size }
}

internal class SessionCacheFixture {
    private val fakeCipher = object : TextCipher {
        override fun encrypt(plainText: String): String = "ENC:$plainText"
        override fun decrypt(cipherText: String): String? =
            if (cipherText.startsWith("ENC:")) cipherText.removePrefix("ENC:") else null
    }

    var casHint: String? = "20240000"
    var casTgt: String? = "TGT-OLD"
    var casIssuedAt: Long = 100L
    var zfHint: String? = null
    var zfLoggedIn: Boolean = false
    var zfLoginAt: Long = 0L
    var casPassword: String? = null
    var zfPassword: String? = null

    val tokenStore = mockk<TokenStore>(relaxed = true).also { store ->
        every { store.autoReloginEnabled } returns false
        every { store.casTgt } answers { this@SessionCacheFixture.casTgt }
        every { store.casTgt = any() } answers { this@SessionCacheFixture.casTgt = firstArg() }
        every { store.casTgtIssuedAt } answers { this@SessionCacheFixture.casIssuedAt }
        every { store.casTgtIssuedAt = any() } answers { this@SessionCacheFixture.casIssuedAt = firstArg() }
        every { store.casAccountHint } answers { this@SessionCacheFixture.casHint }
        every { store.casAccountHint = any() } answers { this@SessionCacheFixture.casHint = firstArg() }
        every { store.casSavedPassword } answers { this@SessionCacheFixture.casPassword }
        every { store.casSavedPassword = any() } answers { this@SessionCacheFixture.casPassword = firstArg() }
        every { store.zfLoggedIn } answers { this@SessionCacheFixture.zfLoggedIn }
        every { store.zfLoggedIn = any() } answers { this@SessionCacheFixture.zfLoggedIn = firstArg() }
        every { store.zfLoginAt } answers { this@SessionCacheFixture.zfLoginAt }
        every { store.zfLoginAt = any() } answers { this@SessionCacheFixture.zfLoginAt = firstArg() }
        every { store.zfAccountHint } answers { this@SessionCacheFixture.zfHint }
        every { store.zfAccountHint = any() } answers { this@SessionCacheFixture.zfHint = firstArg() }
        every { store.zfSavedPassword } answers { this@SessionCacheFixture.zfPassword }
        every { store.zfSavedPassword = any() } answers { this@SessionCacheFixture.zfPassword = firstArg() }
    }
    val casClient = mockk<CasClient>(relaxed = true).also { client ->
        coEvery { client.login(any(), any(), any(), any(), any(), any()) } answers {
            CasClient.LoginResult("TGT-${firstArg<String>()}", null)
        }
    }
    val zfAuthClient = mockk<ZfAuthClient>(relaxed = true)
    val dao = BlockingCacheDao()
    val cacheStore = EncryptedCacheStore(dao, fakeCipher, Json { ignoreUnknownKeys = true })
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
