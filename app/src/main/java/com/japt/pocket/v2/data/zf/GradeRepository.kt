package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.domain.auth.AuthKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 成绩与绩点数据仓库：统一封装正方成绩接口、解析校验与加密快照事务提交。
 * 表现层（feature.grades）只与本仓库交互，不直接接触 ZfClient 或 Room 加密存储。
 */
@Singleton
class GradeRepository @Inject constructor(
    private val zfClient: ZfClient,
    private val cacheStore: EncryptedCacheStore,
    private val authSession: AuthSessionController,
) {
    private val commitMutex = Mutex()
    private val committer = GradeCacheCommitter(
        read = { key ->
            cacheStore.get(key, GradeSnapshot.serializer())?.let {
                GradeCacheCommitter.CachedGradeSnapshot(it.value, it.updatedAtMillis)
            }
        },
        write = { key, snap, now ->
            cacheStore.put(key, AuthKind.ZF, snap, GradeSnapshot.serializer(), now)
        },
        remove = { key -> cacheStore.clearKey(key) },
    )

    fun observeLatest(): Flow<GradeCacheCommitter.CachedGradeSnapshot?> =
        cacheStore.observe(KEY_LATEST, GradeSnapshot.serializer()).map { snap ->
            snap?.let { GradeCacheCommitter.CachedGradeSnapshot(it.value, it.updatedAtMillis) }
        }

    suspend fun getCached(option: ZfSemesterOption): GradeCacheCommitter.CachedGradeSnapshot? =
        cacheStore.get(cacheKey(option), GradeSnapshot.serializer())?.let {
            GradeCacheCommitter.CachedGradeSnapshot(it.value, it.updatedAtMillis)
        }

    suspend fun fetchAvailableSemesters(): List<ZfSemesterOption> {
        val html = zfClient.fetchGradePageHtml() ?: return emptyList()
        return withContext(Dispatchers.Default) { ZfGradeParser.parseSemesters(html) }
    }

    suspend fun fetchGrades(xnm: String, xqm: String): List<ZfGrade> {
        val raw = zfClient.fetchGrades(xnm, xqm)
        return withContext(Dispatchers.Default) {
            when (val outcome = ZfGradeParser.parseChecked(raw)) {
                is ZfRowsResult.Failure -> throw AppError.Parse(outcome.message)
                is ZfRowsResult.Data -> outcome.value
            }
        }
    }

    suspend fun commitSnapshots(
        plan: List<Pair<String, GradeSnapshot>>,
        now: Long,
        expectedAccountEpoch: Long,
        stillValid: () -> Boolean,
    ): Result<Unit> = withContext(NonCancellable) {
        commitMutex.withLock {
            if (!stillValid()) {
                Result.failure(kotlinx.coroutines.CancellationException("成绩同步已被新的请求取代"))
            } else {
                runCatching {
                    cacheStore.withZfCacheFence(
                        expectedAccountEpoch = expectedAccountEpoch,
                        currentAccountEpoch = { authSession.zfAccountEpoch.value },
                    ) { stillCurrent ->
                        committer.commit(
                            plan,
                            now,
                            stillValid = { stillValid() && stillCurrent() },
                            canRollback = stillCurrent,
                        ).getOrThrow()
                    }
                }
            }
        }
    }

    companion object {
        const val KEY_LATEST = ZfGradeSyncPolicy.KEY_LATEST
        fun cacheKey(opt: ZfSemesterOption): String = ZfGradeSyncPolicy.cacheKey(opt)
    }
}
