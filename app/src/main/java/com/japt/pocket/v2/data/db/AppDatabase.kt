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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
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

    @Query("SELECT COUNT(*) FROM encrypted_cache")
    fun observeCount(): Flow<Int>
}

@Dao
interface ScheduleDao {
    @Query("SELECT * FROM semesters ORDER BY name DESC, term DESC")
    fun observeSemesters(): Flow<List<SemesterEntity>>

    @Query("SELECT * FROM semesters WHERE isActive = 1 ORDER BY id LIMIT 1")
    fun observeActiveSemester(): Flow<SemesterEntity?>

    @Query("SELECT * FROM semesters WHERE isActive = 1 ORDER BY id LIMIT 1")
    suspend fun activeSemester(): SemesterEntity?

    @Query("SELECT COUNT(*) FROM semesters")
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

    @Query("SELECT * FROM courses WHERE semesterId = :semesterId")
    fun observeCourses(semesterId: Long): Flow<List<CourseEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCourse(entity: CourseEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCourses(list: List<CourseEntity>)

    @Query("DELETE FROM courses WHERE id = :id")
    suspend fun deleteCourse(id: Long)

    @Query("DELETE FROM courses WHERE semesterId = :semesterId AND source = :source")
    suspend fun deleteCoursesBySource(semesterId: Long, source: String)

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
    exportSchema = false,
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
    fun observeEntryCount(): Flow<Int> = dao.observeCount()

    fun <T> observe(key: String, serializer: KSerializer<T>): Flow<CachedSnapshot<T>?> =
        dao.observe(key)
            .map { entity -> entity?.decode(serializer) }
            .flowOn(Dispatchers.Default)

    suspend fun <T> get(key: String, serializer: KSerializer<T>): CachedSnapshot<T>? =
        withContext(Dispatchers.Default) {
            dao.get(key)?.decode(serializer)
        }

    suspend fun <T> put(
        key: String,
        owner: AuthKind?,
        value: T,
        serializer: KSerializer<T>,
        nowMillis: Long = System.currentTimeMillis(),
    ) = withContext(Dispatchers.Default) {
        val raw = json.encodeToString(serializer, value)
        val encrypted = cipher.encrypt(raw)
        dao.upsert(
            EncryptedCacheEntity(
                cacheKey = key,
                ownerAuth = owner?.name ?: OWNER_PUBLIC,
                cipherText = encrypted,
                updatedAtMillis = nowMillis,
            ),
        )
    }

    suspend fun clearKey(key: String) = dao.delete(key)
    suspend fun clearOwner(owner: AuthKind) = dao.deleteByOwner(owner.name)
    suspend fun clearAll() = dao.deleteAll()

    private fun <T> EncryptedCacheEntity.decode(serializer: KSerializer<T>): CachedSnapshot<T>? {
        val plain = cipher.decrypt(cipherText) ?: return null
        val decoded = runCatching { json.decodeFromString(serializer, plain) }.getOrNull()
            ?: return null
        return CachedSnapshot(decoded, updatedAtMillis)
    }

    companion object {
        const val OWNER_PUBLIC = "PUBLIC"
    }
}
