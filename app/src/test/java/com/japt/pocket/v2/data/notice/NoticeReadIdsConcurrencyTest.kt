package com.japt.pocket.v2.data.notice

import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.data.db.EncryptedCacheDao
import com.japt.pocket.v2.data.db.EncryptedCacheEntity
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 已读集合并发读改写回归：旧实现两次读取都在写入前拿到空快照，后一次 put 会把先写入的 id 覆盖掉。
 * 这里人为让第一个 get 等待第二个 get 到达；修复后第二个调用应被仓库互斥锁挡在 get 外，最终两者都保留。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NoticeReadIdsConcurrencyTest {

    private class ReversibleCipher : TextCipher {
        override fun encrypt(plainText: String): String = PREFIX + plainText
        override fun decrypt(cipherText: String): String? =
            cipherText.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)

        companion object {
            private const val PREFIX = "test:"
        }
    }

    private class InterleavingCacheDao : EncryptedCacheDao {
        private var stored: EncryptedCacheEntity? = null
        private val secondGetStarted = CompletableDeferred<Unit>()
        private var getCalls = 0

        override suspend fun get(key: String): EncryptedCacheEntity? {
            getCalls += 1
            val snapshotBeforeWaiting = stored
            if (getCalls == 2) secondGetStarted.complete(Unit)
            if (getCalls == 1) {
                withTimeoutOrNull(120) { secondGetStarted.await() }
            }
            return snapshotBeforeWaiting
        }

        override suspend fun upsert(entity: EncryptedCacheEntity) {
            stored = entity
        }

        override fun observe(key: String): Flow<EncryptedCacheEntity?> = emptyFlow()
        override suspend fun delete(key: String) { stored = null }
        override suspend fun deleteByOwner(ownerAuth: String) { stored = null }
        override suspend fun deleteAll() { stored = null }
        override fun observeCount(): Flow<Int> = emptyFlow()
    }

    @Test
    fun concurrentMarkReadAndMarkAllReadPreserveEveryId() = runTest {
        val dao = InterleavingCacheDao()
        val store = EncryptedCacheStore(dao, ReversibleCipher(), Json { ignoreUnknownKeys = true })
        val repository = NoticeRepository(OkHttpClient(), store)

        val single = async { repository.markRead("notice-a") }
        val bulk = async { repository.markAllRead(listOf("notice-b", "notice-c")) }
        advanceUntilIdle()
        single.await()
        bulk.await()

        val stored = store.get(NoticeRepository.KEY_READ_IDS, ReadNoticeIdsSnapshot.serializer())
        assertEquals(
            setOf("notice-a", "notice-b", "notice-c"),
            stored?.value?.ids,
        )
    }
}
