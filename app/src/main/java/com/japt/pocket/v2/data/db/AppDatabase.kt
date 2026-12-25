package com.japt.pocket.v2.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.domain.schedule.TimeSlot
import com.japt.pocket.v2.domain.schedule.TimeTable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

data class CachedSnapshot<T>(
    val value: T,
    val updatedAtMillis: Long,
)

@Entity(tableName = "encrypted_cache")
data class EncryptedCacheEntity(
    @PrimaryKey val cacheKey: String,
    val ownerAuth: String,
    val cipherText: String,
    val updatedAtMillis: Long,
)

@Entity(tableName = "semesters")
data class SemesterEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val term: Int,
    val startDate: String,
    val totalWeeks: Int,
    val isActive: Boolean,
)

@Entity(tableName = "time_tables")
data class TimeTableEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val effectiveFrom: String,
    val effectiveTo: String,
    val slotsJson: String,
)

@Entity(
    tableName = "courses",
    indices = [Index("semesterId"), Index("day")],
)
data class CourseEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val teacher: String,
    val room: String,
    val campus: String,
    val colorArgb: Int,
    val note: String,
    val credit: Float,
    val day: Int,
    val sections: List<Int>,
    val weeks: Set<Int>,
    val semesterId: Long,
    val timeTableId: Long,
    val source: String,
    val updatedAt: Long,
)

class ScheduleConverters {
    @TypeConverter
    fun intListToString(list: List<Int>): String = list.joinToString(",")

    @TypeConverter
    fun stringToIntList(raw: String): List<Int> =
        if (raw.isBlank()) emptyList() else raw.split(',').mapNotNull { it.toIntOrNull() }

    @TypeConverter
    fun intSetToString(set: Set<Int>): String = set.sorted().joinToString(",")

    @TypeConverter
    fun stringToIntSet(raw: String): Set<Int> =
        if (raw.isBlank()) emptySet() else raw.split(',').mapNotNull { it.toIntOrNull() }.toSet()
}

private val mapperJson = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }

fun SemesterEntity.toDomain(): Semester = Semester(id, name, term, startDate, totalWeeks, isActive)
fun Semester.toEntity(): SemesterEntity = SemesterEntity(id, name, term, startDate, totalWeeks, isActive)

fun TimeTableEntity.toDomain(): TimeTable {
    val slots = runCatching {
        mapperJson.decodeFromString(ListSerializer(TimeSlot.serializer()), slotsJson)
    }.getOrDefault(emptyList())
    return TimeTable(id, name, effectiveFrom, effectiveTo, slots)
}

fun TimeTable.toEntity(): TimeTableEntity = TimeTableEntity(
    id = id,
    name = name,
    effectiveFrom = effectiveFrom,
    effectiveTo = effectiveTo,
    slotsJson = mapperJson.encodeToString(ListSerializer(TimeSlot.serializer()), slots),
)

fun CourseEntity.toDomain(): Course = Course(
    id, name, teacher, room, campus, colorArgb, note, credit,
    day, sections, weeks, semesterId, timeTableId, source, updatedAt,
)

fun Course.toEntity(): CourseEntity = CourseEntity(
    id, name, teacher, room, campus, colorArgb, note, credit,
    day, sections, weeks, semesterId, timeTableId, source, updatedAt,
)

@Dao
interface EncryptedCacheDao {
    @Query("SELECT * FROM encrypted_cache WHERE cacheKey = :key LIMIT 1")
    fun observe(key: String): Flow<EncryptedCacheEntity?>

    @Query("SELECT * FROM encrypted_cache WHERE cacheKey = :key LIMIT 1")
    suspend fun get(key: String): EncryptedCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: EncryptedCacheEntity)

    @Query("DELETE FROM encrypted_cache WHERE cacheKey = :key")
    suspend fun delete(key: String)

    @Query("DELETE FROM encrypted_cache WHERE ownerAuth = :ownerAuth")
    suspend fun deleteByOwner(ownerAuth: String)

    @Query("DELETE FROM encrypted_cache")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM encrypted_cache WHERE cacheKey != 'zf_schedule_owner_v1'")
    fun observeCount(): Flow<Int>
}

@Dao
interface ScheduleDao {
    // 旧版 Room 的课程没有账号归属。保留表结构（数据库版本不变），只在教务课表有明确 owner 标记时
    // 才显示 source=zf 的课程；手工/其他来源课程不受影响。旧版遗留的 ZF 记录在首次挂载/换号时清理。
    @Query(
        """
        SELECT * FROM semesters
        WHERE EXISTS (
            SELECT 1 FROM encrypted_cache
            WHERE cacheKey = 'zf_schedule_owner_v1' AND ownerAuth = 'ZF'
        ) OR EXISTS (
            SELECT 1 FROM courses
            WHERE courses.semesterId = semesters.id AND courses.source != 'zf'
        )
        ORDER BY name DESC, term DESC
        """,
    )
    fun observeSemesters(): Flow<List<SemesterEntity>>

    @Query(
        """
        SELECT * FROM semesters
        WHERE isActive = 1 AND (
            EXISTS (
                SELECT 1 FROM encrypted_cache
                WHERE cacheKey = 'zf_schedule_owner_v1' AND ownerAuth = 'ZF'
            ) OR EXISTS (
                SELECT 1 FROM courses
                WHERE courses.semesterId = semesters.id AND courses.source != 'zf'
            )
        )
        ORDER BY id LIMIT 1
        """,
    )
    fun observeActiveSemester(): Flow<SemesterEntity?>

    @Query(
        """
        SELECT * FROM semesters
        WHERE isActive = 1 AND (
            EXISTS (
                SELECT 1 FROM encrypted_cache
                WHERE cacheKey = 'zf_schedule_owner_v1' AND ownerAuth = 'ZF'
            ) OR EXISTS (
                SELECT 1 FROM courses
                WHERE courses.semesterId = semesters.id AND courses.source != 'zf'
            )
        )
        ORDER BY id LIMIT 1
        """,
    )
    suspend fun activeSemester(): SemesterEntity?

    @Query(
        """
        SELECT COUNT(*) FROM semesters
        WHERE EXISTS (
            SELECT 1 FROM encrypted_cache
            WHERE cacheKey = 'zf_schedule_owner_v1' AND ownerAuth = 'ZF'
        ) OR EXISTS (
            SELECT 1 FROM courses
            WHERE courses.semesterId = semesters.id AND courses.source != 'zf'
        )
        """,
    )
    suspend fun semesterCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSemester(entity: SemesterEntity): Long

    @Query("UPDATE semesters SET isActive = 0")
    suspend fun clearActiveSemester()

    @Query("UPDATE semesters SET isActive = 1 WHERE id = :id")
    suspend fun activateSemester(id: Long)

    @Transaction
    suspend fun setActiveSemester(id: Long) {
        clearActiveSemester()
        activateSemester(id)
    }

    @Query("DELETE FROM semesters WHERE id = :id")
    suspend fun deleteSemester(id: Long)

    @Query("SELECT * FROM time_tables ORDER BY id")
    fun observeTimeTables(): Flow<List<TimeTableEntity>>

    @Query("SELECT COUNT(*) FROM time_tables")
    suspend fun timeTableCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTimeTable(entity: TimeTableEntity): Long

    @Query("DELETE FROM time_tables WHERE id = :id")
    suspend fun deleteTimeTable(id: Long)

    @Query(
        """
        SELECT * FROM courses
        WHERE semesterId = :semesterId AND (
            source != 'zf' OR EXISTS (
                SELECT 1 FROM encrypted_cache
                WHERE cacheKey = 'zf_schedule_owner_v1' AND ownerAuth = 'ZF'
            )
        )
        """,
    )
    fun observeCourses(semesterId: Long): Flow<List<CourseEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCourse(entity: CourseEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCourses(list: List<CourseEntity>)

    @Query("DELETE FROM courses WHERE id = :id")
    suspend fun deleteCourse(id: Long)

    @Query("DELETE FROM courses WHERE semesterId = :semesterId AND source = :source")
    suspend fun deleteCoursesBySource(semesterId: Long, source: String)

    @Query("SELECT COUNT(*) FROM courses WHERE source = :source")
    suspend fun countCoursesBySource(source: String): Int

    @Query("SELECT DISTINCT semesterId FROM courses WHERE source = :source")
    suspend fun semesterIdsWithSource(source: String): List<Long>

    @Query("DELETE FROM courses WHERE source = :source")
    suspend fun deleteAllCoursesBySource(source: String)

    @Query(
        """
        DELETE FROM semesters WHERE id IN (:ids) AND NOT EXISTS (
            SELECT 1 FROM courses WHERE courses.semesterId = semesters.id
        )
        """,
    )
    suspend fun deleteEmptySemesters(ids: List<Long>)

    /** 仅清除教务导入课程及其留下的空学期；手工课程、含手工课程的学期都保留。 */
    @Transaction
    suspend fun purgeImportedSchedule(source: String) {
        val affected = semesterIdsWithSource(source)
        if (affected.isEmpty()) return
        deleteAllCoursesBySource(source)
        deleteEmptySemesters(affected)
    }

    @Transaction
    suspend fun replaceBySource(semesterId: Long, source: String, list: List<CourseEntity>) {
        deleteCoursesBySource(semesterId, source)
        upsertCourses(list)
    }
}

@Database(
    entities = [
        EncryptedCacheEntity::class,
        SemesterEntity::class,
        TimeTableEntity::class,
        CourseEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
@TypeConverters(ScheduleConverters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun encryptedCacheDao(): EncryptedCacheDao
    abstract fun scheduleDao(): ScheduleDao
}

@Singleton
class EncryptedCacheStore @Inject constructor(
    private val dao: EncryptedCacheDao,
    private val cipher: TextCipher,
    private val json: Json,
) {
    @Volatile
    private var scheduleOwnerDao: ScheduleDao? = null

    private val maintenanceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var ownershipReady: Deferred<Unit>? = null

    private data class DecodedCacheEntry(
        val ownerAuth: String,
        val cipherText: String,
        val updatedAtMillis: Long,
        val serializer: KSerializer<*>,
        val snapshot: CachedSnapshot<*>,
    )

    private val decodeCache = java.util.concurrent.ConcurrentHashMap<String, DecodedCacheEntry>()

    /**
     * Hilt 在构造后注入；保留三参主构造以兼容已有的轻量单测/手工缓存实例。
     * 迁移不能占用调用线程（冷启动时它正是主线程）：在 IO 启动清理，所有缓存入口先等待该任务完成。
     * 这样既不会让旧账号课程在清理前泄漏到首屏，也不会把 Room 首次建库和事务塞进首帧。
     */
    @Inject
    fun attachScheduleOwnership(scheduleDao: ScheduleDao) {
        scheduleOwnerDao = scheduleDao
        ownershipReady = maintenanceScope.async {
            zfOwnershipMutex.withLock {
                if (readZfScheduleOwner() == null) {
                    // 无标记、标记损坏/被篡改或密文无法解密，都按“没有可信归属”处理。
                    dao.delete(KEY_ZF_SCHEDULE_OWNER)
                    dao.deleteByOwner(AuthKind.ZF.name)
                    evictOwnerFromDecodeCache(AuthKind.ZF.name)
                    scheduleDao.purgeImportedSchedule(Course.SOURCE_ZF)
                }
            }
        }
    }

    private suspend fun awaitOwnership() {
        ownershipReady?.await()
    }

    fun observeEntryCount(): Flow<Int> = dao.observeCount()

    fun <T> observe(key: String, serializer: KSerializer<T>): Flow<CachedSnapshot<T>?> = flow {
        awaitOwnership()
        emitAll(dao.observe(key).map { entity -> entity?.decode(serializer) })
    }.flowOn(Dispatchers.Default)

    suspend fun <T> get(key: String, serializer: KSerializer<T>): CachedSnapshot<T>? {
        awaitOwnership()
        val entity = dao.get(key) ?: return null
        cachedDecodeHit(entity, serializer)?.let { return it }
        return withContext(Dispatchers.Default) {
            entity.decode(serializer)
        }
    }

    suspend fun <T> put(
        key: String,
        owner: AuthKind?,
        value: T,
        serializer: KSerializer<T>,
        nowMillis: Long = System.currentTimeMillis(),
    ) = withContext(Dispatchers.Default) {
        awaitOwnership()
        val raw = json.encodeToString(serializer, value)
        val encrypted = cipher.encrypt(raw)
        val ownerAuth = owner?.name ?: OWNER_PUBLIC
        dao.upsert(
            EncryptedCacheEntity(
                cacheKey = key,
                ownerAuth = ownerAuth,
                cipherText = encrypted,
                updatedAtMillis = nowMillis,
            ),
        )
        putDecodeCache(
            key = key,
            entry = DecodedCacheEntry(
                ownerAuth = ownerAuth,
                cipherText = encrypted,
                updatedAtMillis = nowMillis,
                serializer = serializer,
                snapshot = CachedSnapshot(value, nowMillis),
            ),
        )
    }

    suspend fun clearKey(key: String) {
        awaitOwnership()
        if (key == KEY_ZF_SCHEDULE_OWNER) {
            clearOwner(AuthKind.ZF)
        } else {
            decodeCache.remove(key)
            dao.delete(key)
        }
    }

    suspend fun clearOwner(owner: AuthKind) {
        awaitOwnership()
        if (owner != AuthKind.ZF) {
            evictOwnerFromDecodeCache(owner.name)
            dao.deleteByOwner(owner.name)
            return
        }
        // 与 withZfScheduleOwner 共用同一把进程内互斥锁：清号要么先于同步写入（随即被 fence 拒绝），
        // 要么等同步写完后再清掉，不会出现“清号完成后旧同步又落盘”。
        zfOwnershipMutex.withLock {
            evictOwnerFromDecodeCache(AuthKind.ZF.name)
            dao.delete(KEY_ZF_SCHEDULE_OWNER)
            dao.deleteByOwner(AuthKind.ZF.name)
            scheduleOwnerDao?.purgeImportedSchedule(Course.SOURCE_ZF)
        }
    }

    suspend fun clearAll() {
        awaitOwnership()
        zfOwnershipMutex.withLock {
            decodeCache.clear()
            dao.deleteAll()
            scheduleOwnerDao?.purgeImportedSchedule(Course.SOURCE_ZF)
        }
    }

    /**
     * 当前 Round 的教务课表/档案是否已有归属指纹。旧版本无该标记的数据一律视为“未验证”，
     * 既不能展示给已登录账号，也不能让 autoSyncIfEmpty 误以为已有当前账号的课表。
     */
    suspend fun zfScheduleOwner(): String? {
        awaitOwnership()
        return zfOwnershipMutex.withLock { readZfScheduleOwner() }
    }

    /**
     * 一次教务缓存提交/回滚必须共享账号归属锁：账号切换会先递增代次再等待本锁清理，
     * 因此旧任务要么在切换前完整提交并被随后的 clearOwner 删除，要么在看到新代次后
     * 直接放弃（且不得把旧备份回滚进新账号的缓存）。
     */
    internal suspend fun <T> withZfCacheFence(
        expectedAccountEpoch: Long,
        currentAccountEpoch: () -> Long,
        block: suspend (stillCurrent: () -> Boolean) -> T,
    ): T {
        awaitOwnership()
        return zfOwnershipMutex.withLock {
            val stillCurrent = { currentAccountEpoch() == expectedAccountEpoch }
            if (!stillCurrent()) throw CancellationException("ZF account changed")
            block(stillCurrent)
        }
    }

    /**
     * 把一次教务写入绑定到某个账号 owner。owner 变化/缺失时先清除旧的 ZF 缓存、课程与空学期，
     * 再写新 owner 标记；[validate] 在持锁前后各校验一次账号代次，过期同步不会落盘。
     */
    internal suspend fun <T> withZfScheduleOwner(
        owner: String,
        validate: () -> Unit = {},
        block: suspend () -> T,
    ): T {
        require(isValidZfScheduleOwner(owner)) { "Invalid ZF schedule owner" }
        awaitOwnership()
        return zfOwnershipMutex.withLock {
            validate()
            if (readZfScheduleOwner() != owner) {
                // 先删标记及全部 ZF 值：旧 scoped key 不再可读；再清 Room 中旧的教务导入数据。
                evictOwnerFromDecodeCache(AuthKind.ZF.name)
                dao.delete(KEY_ZF_SCHEDULE_OWNER)
                dao.deleteByOwner(AuthKind.ZF.name)
                scheduleOwnerDao?.purgeImportedSchedule(Course.SOURCE_ZF)
            }
            dao.upsert(
                EncryptedCacheEntity(
                    cacheKey = KEY_ZF_SCHEDULE_OWNER,
                    ownerAuth = AuthKind.ZF.name,
                    cipherText = cipher.encrypt(OWNER_VERSION_PREFIX + owner),
                    updatedAtMillis = System.currentTimeMillis(),
                ),
            )
            validate()
            block()
        }
    }

    private suspend fun readZfScheduleOwner(): String? {
        val stored = dao.get(KEY_ZF_SCHEDULE_OWNER) ?: return null
        if (stored.ownerAuth != AuthKind.ZF.name) return null
        val plain = cipher.decrypt(stored.cipherText) ?: return null
        return plain.removePrefix(OWNER_VERSION_PREFIX)
            .takeIf { plain.startsWith(OWNER_VERSION_PREFIX) && isValidZfScheduleOwner(it) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> cachedDecodeHit(
        entity: EncryptedCacheEntity,
        serializer: KSerializer<T>,
    ): CachedSnapshot<T>? {
        val cached = decodeCache[entity.cacheKey] ?: return null
        if (cached.cipherText == entity.cipherText &&
            cached.updatedAtMillis == entity.updatedAtMillis &&
            cached.serializer === serializer
        ) {
            return cached.snapshot as CachedSnapshot<T>
        }
        return null
    }

    private fun <T> EncryptedCacheEntity.decode(serializer: KSerializer<T>): CachedSnapshot<T>? {
        cachedDecodeHit(this, serializer)?.let { return it }
        val plain = cipher.decrypt(cipherText) ?: return null
        val decoded = runCatching { json.decodeFromString(serializer, plain) }.getOrNull()
            ?: return null
        val snapshot = CachedSnapshot<T>(decoded, updatedAtMillis)
        putDecodeCache(
            key = cacheKey,
            entry = DecodedCacheEntry(
                ownerAuth = ownerAuth,
                cipherText = cipherText,
                updatedAtMillis = updatedAtMillis,
                serializer = serializer,
                snapshot = snapshot,
            ),
        )
        return snapshot
    }

    private fun putDecodeCache(key: String, entry: DecodedCacheEntry) {
        if (decodeCache.size >= MAX_DECODE_CACHE_ENTRIES && !decodeCache.containsKey(key)) {
            decodeCache.clear()
        }
        decodeCache[key] = entry
    }

    private fun evictOwnerFromDecodeCache(ownerAuth: String) {
        val it = decodeCache.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value.ownerAuth == ownerAuth) it.remove()
        }
    }

    companion object {
        const val OWNER_PUBLIC = "PUBLIC"
        const val KEY_ZF_SCHEDULE_OWNER = "zf_schedule_owner_v1"
        private const val OWNER_VERSION_PREFIX = "v1:"
        private const val MAX_DECODE_CACHE_ENTRIES = 128

        private val ZF_OWNER_REGEX = Regex("^[0-9a-f]{64}$")
        private val zfOwnershipMutex = Mutex()

        internal fun isValidZfScheduleOwner(owner: String): Boolean = ZF_OWNER_REGEX.matches(owner)
    }
}
