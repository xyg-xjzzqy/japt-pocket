package com.japt.pocket.v2.data.schedule

import com.japt.pocket.v2.data.db.ScheduleDao
import com.japt.pocket.v2.data.db.toDomain
import com.japt.pocket.v2.data.db.toEntity
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.ScheduleDefaults
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.domain.schedule.TimeTable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ScheduleRepository @Inject constructor(
    private val dao: ScheduleDao,
) {
    private val bootMutex = Mutex()

    val semesters: Flow<List<Semester>> =
        dao.observeSemesters().map { list -> list.map { it.toDomain() } }

    val activeSemester: Flow<Semester?> =
        dao.observeActiveSemester().map { it?.toDomain() }

    val timeTables: Flow<List<TimeTable>> =
        dao.observeTimeTables().map { list -> list.map { it.toDomain() } }

    @OptIn(ExperimentalCoroutinesApi::class)
    val activeCourses: Flow<List<Course>> =
        activeSemester.flatMapLatest { semester ->
            if (semester == null) flowOf(emptyList()) else observeCourses(semester.id)
        }

    fun observeCourses(semesterId: Long): Flow<List<Course>> =
        dao.observeCourses(semesterId).map { list -> list.map { it.toDomain() } }

    suspend fun ensureBootstrap(today: LocalDate = LocalDate.now()): Semester = bootMutex.withLock {
        if (dao.timeTableCount() == 0) {
            dao.upsertTimeTable(ScheduleDefaults.defaultTimeTable().toEntity())
        }
        val existing = dao.activeSemester()
        if (existing != null) return existing.toDomain()
        val created = ScheduleDefaults.defaultSemester(today)
        val id = dao.upsertSemester(created.toEntity())
        created.copy(id = id)
    }

    suspend fun saveSemester(semester: Semester): Long {
        val id = dao.upsertSemester(semester.toEntity())
        if (semester.isActive) dao.setActiveSemester(id)
        return id
    }

    suspend fun setActiveSemester(id: Long) = dao.setActiveSemester(id)
    suspend fun deleteSemester(id: Long) = dao.deleteSemester(id)

    suspend fun saveTimeTable(table: TimeTable): Long = dao.upsertTimeTable(table.toEntity())
    suspend fun deleteTimeTable(id: Long) = dao.deleteTimeTable(id)

    suspend fun saveCourse(course: Course): Long {
        val semesterId = if (course.semesterId > 0L) course.semesterId else ensureBootstrap().id
        return dao.upsertCourse(
            course.copy(semesterId = semesterId, updatedAt = System.currentTimeMillis()).toEntity(),
        )
    }

    suspend fun deleteCourse(id: Long) = dao.deleteCourse(id)

    suspend fun replaceImportedCourses(
        courses: List<Course>,
        source: String,
        semesterId: Long? = null,
    ): Int {
        val targetSemesterId = semesterId ?: ensureBootstrap().id
        val now = System.currentTimeMillis()
        val entities = courses.map {
            it.copy(
                id = 0L,
                semesterId = targetSemesterId,
                source = source,
                updatedAt = now,
            ).toEntity()
        }
        dao.replaceBySource(targetSemesterId, source, entities)
        return entities.size
    }
}
