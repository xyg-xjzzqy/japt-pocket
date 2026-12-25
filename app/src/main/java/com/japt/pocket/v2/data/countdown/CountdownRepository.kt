package com.japt.pocket.v2.data.countdown

import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.notification.ExamReminderSyncPort
import com.japt.pocket.v2.data.notification.ExamReminderTarget
import com.japt.pocket.v2.core.time.CampusTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
enum class CountdownCategory(val labelZh: String) {
    EXAM("考试"),
    DDL("作业 / DDL"),
    CERT("等级考证"),
    EVENT("校园日程"),
}

@Serializable
data class CampusCountdown(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val category: CountdownCategory = CountdownCategory.EXAM,
    /** ISO 日期 yyyy-MM-dd */
    val date: String,
    /** 可选时间点或时段，如 09:00 或 09:00-11:00 */
    val time: String = "",
    /** 可选地点 / 考场 / 座位 */
    val location: String = "",
    val note: String = "",
    val pinned: Boolean = false,
    /** 非空表示来自服务器下发的考试安排，用于增量同步与防重复。 */
    val sourceKey: String = "",
    /** 用户手动编辑过服务器下发的考试条目标记：后续同步不会覆盖用户改动。 */
    val userModified: Boolean = false,
) {
    val isFromServer: Boolean
        get() = sourceKey.isNotBlank()

    fun daysRemaining(today: LocalDate = CampusTime.today()): Long? =
        runCatching { ChronoUnit.DAYS.between(today, LocalDate.parse(date)) }.getOrNull()

    val isPast: Boolean
        get() = (daysRemaining() ?: -1L) < 0L
}

@Serializable
data class ServerExamSyncMeta(
    val term: String = "",
    val selectedClassName: String = "",
    val matchedClassName: String = "",
    val matchedByStudentId: Boolean = false,
    val syncedAtMillis: Long = 0L,
    val serverRowCount: Int = 0,
)

@Serializable
data class CountdownSnapshot(
    val items: List<CampusCountdown> = emptyList(),
    val syncMeta: ServerExamSyncMeta? = null,
    val dismissedSourceKeys: Set<String> = emptySet(),
)

data class CountdownPreset(
    val title: String,
    val category: CountdownCategory,
    val defaultDaysAhead: Long,
    val defaultTime: String = "09:00",
    val note: String = "",
)

/**
 * 考试与重要 DDL 倒计时仓库：本地加密持久化，不随账号退出而清除。
 */
@Singleton
class CountdownRepository @Inject constructor(
    private val cacheStore: EncryptedCacheStore,
    private val examReminderSyncPort: ExamReminderSyncPort = ExamReminderSyncPort.NoOp,
) {
    // upsert/delete/togglePin 都是“读取整份快照 → 修改 → 写回”。没有串行化时，
    // 快速连续点击会让两个协程基于同一旧快照提交，后写者静默覆盖先写者。
    private val writeMutex = Mutex()

    fun observeSnapshot(): Flow<CountdownSnapshot> =
        cacheStore.observe(CACHE_KEY, CountdownSnapshot.serializer()).map { snap ->
            val raw = snap?.value ?: CountdownSnapshot()
            raw.copy(items = sortItems(raw.items))
        }

    fun observeAll(): Flow<List<CampusCountdown>> =
        observeSnapshot().map { it.items }

    suspend fun currentSnapshot(): CountdownSnapshot {
        val raw = cacheStore.get(CACHE_KEY, CountdownSnapshot.serializer())?.value ?: CountdownSnapshot()
        return raw.copy(items = sortItems(raw.items))
    }

    suspend fun replaceSnapshot(snapshot: CountdownSnapshot) = writeMutex.withLock {
        val sorted = snapshot.copy(items = sortItems(snapshot.items))
        cacheStore.put(
            CACHE_KEY,
            owner = null,
            value = sorted,
            serializer = CountdownSnapshot.serializer(),
        )
        syncExamReminders(sorted.items)
    }

    suspend fun upsert(item: CampusCountdown) = writeMutex.withLock {
        val snap = cacheStore.get(CACHE_KEY, CountdownSnapshot.serializer())?.value ?: CountdownSnapshot()
        val existing = snap.items.firstOrNull { it.id == item.id }
        val savedItem = if (existing != null && existing.isFromServer) {
            item.copy(sourceKey = existing.sourceKey, userModified = true)
        } else {
            item
        }
        val next = sortItems(snap.items.filterNot { it.id == savedItem.id } + savedItem)
        cacheStore.put(
            CACHE_KEY,
            owner = null,
            value = snap.copy(items = next),
            serializer = CountdownSnapshot.serializer(),
        )
        syncExamReminders(next)
    }

    suspend fun delete(id: String) = writeMutex.withLock {
        val snap = cacheStore.get(CACHE_KEY, CountdownSnapshot.serializer())?.value ?: CountdownSnapshot()
        val removed = snap.items.firstOrNull { it.id == id }
        val nextItems = sortItems(snap.items.filterNot { it.id == id })
        val nextDismissed = if (removed != null && removed.isFromServer) {
            snap.dismissedSourceKeys + removed.sourceKey
        } else {
            snap.dismissedSourceKeys
        }
        cacheStore.put(
            CACHE_KEY,
            owner = null,
            value = snap.copy(items = nextItems, dismissedSourceKeys = nextDismissed),
            serializer = CountdownSnapshot.serializer(),
        )
        syncExamReminders(nextItems)
    }

    suspend fun togglePin(id: String) = writeMutex.withLock {
        val snap = cacheStore.get(CACHE_KEY, CountdownSnapshot.serializer())?.value ?: CountdownSnapshot()
        val next = snap.items.map { if (it.id == id) it.copy(pinned = !it.pinned) else it }
        cacheStore.put(
            CACHE_KEY,
            owner = null,
            value = snap.copy(items = sortItems(next)),
            serializer = CountdownSnapshot.serializer(),
        )
    }

    suspend fun applyServerExams(
        incoming: List<CampusCountdown>,
        meta: ServerExamSyncMeta,
        resetUserOverrides: Boolean = false,
    ): CountdownSnapshot = writeMutex.withLock {
        val current = cacheStore.get(CACHE_KEY, CountdownSnapshot.serializer())?.value ?: CountdownSnapshot()
        val merged = mergeServerExams(
            current = current,
            incoming = incoming,
            meta = meta,
            resetUserOverrides = resetUserOverrides,
        )
        cacheStore.put(
            CACHE_KEY,
            owner = null,
            value = merged,
            serializer = CountdownSnapshot.serializer(),
        )
        syncExamReminders(merged.items)
        merged
    }

    private fun syncExamReminders(items: List<CampusCountdown>) {
        val targets = items
            .filter { it.category == CountdownCategory.EXAM || it.category == CountdownCategory.CERT }
            .map { ExamReminderTarget(it.id, it.title, it.date, it.time, it.location) }
        runCatching { examReminderSyncPort.reschedule(targets) }
    }

    companion object {
        const val CACHE_KEY = "campus_countdowns_v1"

        val QUICK_PRESETS: List<CountdownPreset> = listOf(
            CountdownPreset("期末考试周", CountdownCategory.EXAM, defaultDaysAhead = 21, defaultTime = "08:30", note = "提前核对考场与学生证"),
            CountdownPreset("大学英语四六级", CountdownCategory.CERT, defaultDaysAhead = 45, defaultTime = "09:00", note = "带齐 2B 铅笔、耳机与准考证"),
            CountdownPreset("计算机等级考试", CountdownCategory.CERT, defaultDaysAhead = 35, defaultTime = "09:00", note = "机试提前 30 分钟入场"),
            CountdownPreset("课程论文 / 实验报告截止", CountdownCategory.DDL, defaultDaysAhead = 7, defaultTime = "23:59"),
            CountdownPreset("实训答辩 / 汇报", CountdownCategory.EVENT, defaultDaysAhead = 14, defaultTime = "14:00"),
        )

        fun sortItems(items: List<CampusCountdown>, today: LocalDate = CampusTime.today()): List<CampusCountdown> =
            items.sortedWith(
                compareBy<CampusCountdown> { (it.daysRemaining(today) ?: Long.MAX_VALUE) < 0L }
                    .thenByDescending { it.pinned }
                    .thenBy { it.daysRemaining(today) ?: Long.MAX_VALUE }
                    .thenBy { it.time },
            )

        /**
         * 将服务器下发的考试安排与本地倒计时安全合并：
         * 1. 用户自建倒计时（sourceKey 为空）始终完整保留；
         * 2. 用户手动修改过的服务器考试（userModified=true）在普通同步时绝不被覆盖；
         * 3. 用户手动删除的服务器考试会进入 dismissedSourceKeys，普通同步不会复活；
         * 4. 切换班级或点击“恢复服务器原表”时清理旧班/旧覆盖状态，干净同步新表。
         */
        fun mergeServerExams(
            current: CountdownSnapshot,
            incoming: List<CampusCountdown>,
            meta: ServerExamSyncMeta,
            resetUserOverrides: Boolean = false,
            today: LocalDate = CampusTime.today(),
        ): CountdownSnapshot {
            val manualItems = current.items.filterNot { it.isFromServer }
            val existingByKey = current.items
                .filter { it.isFromServer }
                .associateBy { it.sourceKey }
            val classChanged = !current.syncMeta?.matchedClassName.isNullOrBlank() &&
                meta.matchedClassName.isNotBlank() &&
                current.syncMeta?.matchedClassName != meta.matchedClassName
            val activeDismissed = if (resetUserOverrides || classChanged) {
                emptySet()
            } else {
                current.dismissedSourceKeys
            }

            val incomingKeys = HashSet<String>(incoming.size)
            val mergedServer = mutableListOf<CampusCountdown>()

            for (serverItem in incoming) {
                val key = serverItem.sourceKey
                if (key.isBlank()) continue
                incomingKeys += key
                if (key in activeDismissed) continue

                val existing = existingByKey[key]
                if (existing != null && existing.userModified && !resetUserOverrides && !classChanged) {
                    mergedServer += existing
                } else {
                    mergedServer += serverItem.copy(
                        id = existing?.id ?: serverItem.id,
                        pinned = existing?.pinned ?: serverItem.pinned,
                        userModified = false,
                    )
                }
            }

            if (!resetUserOverrides && !classChanged) {
                existingByKey.values.forEach { old ->
                    if (old.userModified && old.sourceKey !in incomingKeys && old.sourceKey !in activeDismissed) {
                        mergedServer += old
                    }
                }
            }

            return CountdownSnapshot(
                items = sortItems(manualItems + mergedServer, today = today),
                syncMeta = meta,
                dismissedSourceKeys = activeDismissed,
            )
        }
    }
}
