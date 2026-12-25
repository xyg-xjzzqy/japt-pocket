package com.japt.pocket.v2.data.library

import com.japt.pocket.v2.data.db.EncryptedCacheStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class SavedBooksSnapshot(val books: List<LibSearchHit> = emptyList())

data class CachedLibLoans(
    val snapshot: LibLoansSnapshot,
    val updatedAtMillis: Long,
)

/**
 * 图书馆统一数据仓库：封装 OPAC/门户在借数据、续借、检索、详情、借阅提交及本地收藏书单缓存。
 * 表现层（feature.library）仅依赖本仓库，不直接接触 LibClient 或 EncryptedCacheStore。
 */
@Singleton
class LibraryRepository @Inject constructor(
    private val libClient: LibClient,
    private val cacheStore: EncryptedCacheStore,
) {
    private val savedBooksMutex = Mutex()

    fun observeCachedLoans(): Flow<CachedLibLoans?> =
        libClient.observeCachedLoans().map { cached ->
            cached?.let { CachedLibLoans(snapshot = it.value, updatedAtMillis = it.updatedAtMillis) }
        }

    fun observeSavedBooks(): Flow<List<LibSearchHit>> =
        cacheStore.observe(KEY_SAVED_BOOKS, SavedBooksSnapshot.serializer())
            .map { it?.value?.books.orEmpty() }

    /** 切换收藏状态；返回 true 表示已加入收藏，false 表示已从收藏移除。 */
    suspend fun toggleBookmark(hit: LibSearchHit): Boolean = savedBooksMutex.withLock {
        val cur = cacheStore.get(KEY_SAVED_BOOKS, SavedBooksSnapshot.serializer())?.value?.books.orEmpty()
        val key = hit.bookRecno.ifBlank { "${hit.title}|${hit.callNo}" }
        val exists = cur.any { it.bookRecno.ifBlank { "${it.title}|${it.callNo}" } == key }
        val next = if (exists) {
            cur.filterNot { it.bookRecno.ifBlank { "${it.title}|${it.callNo}" } == key }
        } else {
            listOf(hit) + cur
        }
        cacheStore.put(
            KEY_SAVED_BOOKS,
            owner = null,
            value = SavedBooksSnapshot(next),
            serializer = SavedBooksSnapshot.serializer(),
        )
        !exists
    }

    suspend fun currentLoans(): List<LibLoan> = libClient.currentLoans()

    suspend fun renew(loan: LibLoan): LibRenewResult = libClient.renew(loan)

    suspend fun search(spec: LibSearchSpec): LibSearchPage = libClient.search(spec)

    suspend fun randomDiscovery(count: Int = 10, excludeCode: String? = null): LibDiscoveryBatch =
        libClient.randomDiscovery(count = count, excludeCode = excludeCode)

    suspend fun categories(parentId: String = "0"): List<LibCategory> =
        libClient.categories(parentId)

    suspend fun fetchHotKeywords(): List<String> = libClient.fetchHotKeywords()

    suspend fun diagnoseLoans(): String = libClient.diagnoseLoans()

    suspend fun bookDetail(bookRecno: String): LibBookDetail = libClient.bookDetail(bookRecno)

    suspend fun loadBorrowPage(bookRecno: String, kind: LibBorrowKind): LibBorrowPage =
        libClient.loadBorrowPage(bookRecno, kind)

    suspend fun prepareExpressTrolley(bookRecno: String, barcode: String): LibBorrowPage =
        libClient.prepareExpressTrolley(bookRecno, barcode)

    suspend fun submitBorrowForm(
        form: LibBorrowPage.Form,
        values: Map<String, String>,
    ): LibActionResult = libClient.submitBorrowForm(form, values)

    companion object {
        const val KEY_SAVED_BOOKS = "lib_saved_books_v1"
    }
}
