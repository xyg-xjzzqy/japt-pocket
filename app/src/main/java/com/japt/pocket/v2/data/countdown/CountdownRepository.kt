package com.japt.pocket.v2.data.countdown

import com.japt.pocket.v2.data.db.EncryptedCacheStore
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
    /** 可选时间点，如 09:00 */
    val time: String = "",
    /** 可选地点 / 考场 / 座位 */
    val location: String = "",
    val note: String = "",
    val pinned: Boolean = false,
) {
    fun daysRemaining(today: LocalDate = CampusTime.today()): Long? =
        runCatching { ChronoUnit.DAYS.between(today, LocalDate.parse(date)) }.getOrNull()

    val isPast: Boolean
        get() = (daysRemaining() ?: -1L) < 0L
}

@Serializable
data class CountdownSnapshot(
    val items: List<CampusCountdown> = emptyList(),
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
) {
    // upsert/delete/togglePin 都是“读取整份快照 → 修改 → 写回”。没有串行化时，
    // 快速连续点击会让两个协程基于同一旧快照提交，后写者静默覆盖先写者。
    private val writeMutex = Mutex()

    fun observeAll(): Flow<List<CampusCountdown>> =
        cacheStore.observe(CACHE_KEY, CountdownSnapshot.serializer()).map { snap ->
            sortItems(snap?.value?.items.orEmpty())
        }

    suspend fun upsert(item: CampusCountdown) = writeMutex.withLock {
        val current = cacheStore.get(CACHE_KEY, CountdownSnapshot.serializer())?.value?.items.orEmpty()
        val next = current.filterNot { it.id == item.id } + item
        cacheStore.put(CACHE_KEY, owner = null, value = CountdownSnapshot(sortItems(next)), serializer = CountdownSnapshot.serializer())
    }

    suspend fun delete(id: String) = writeMutex.withLock {
        val current = cacheStore.get(CACHE_KEY, CountdownSnapshot.serializer())?.value?.items.orEmpty()
        val next = current.filterNot { it.id == id }
        cacheStore.put(CACHE_KEY, owner = null, value = CountdownSnapshot(sortItems(next)), serializer = CountdownSnapshot.serializer())
    }

    suspend fun togglePin(id: String) = writeMutex.withLock {
        val current = cacheStore.get(CACHE_KEY, CountdownSnapshot.serializer())?.value?.items.orEmpty()
        val next = current.map { if (it.id == id) it.copy(pinned = !it.pinned) else it }
        cacheStore.put(CACHE_KEY, owner = null, value = CountdownSnapshot(sortItems(next)), serializer = CountdownSnapshot.serializer())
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
    }
}
