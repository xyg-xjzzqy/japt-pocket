package com.japt.pocket.v2.data.prefs

import com.japt.pocket.v2.data.db.EncryptedCacheStore
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 应用本地加密缓存统计与维护仓库：让设置页通过仓库读取缓存状态，不直接依赖 Room/EncryptedCacheStore。
 */
@Singleton
class AppCacheRepository @Inject constructor(
    private val cacheStore: EncryptedCacheStore,
) {
    fun observeCachedSnapshotCount(): Flow<Int> = cacheStore.observeEntryCount()
}
