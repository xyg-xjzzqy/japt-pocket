package com.japt.pocket.v2.data.schedule

import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.db.ScheduleDao
import com.japt.pocket.v2.data.db.toDomain
import com.japt.pocket.v2.data.db.toEntity
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.ScheduleDefaults
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.domain.schedule.TimeTable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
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
    /** 串行化“初始化/保存学期/切换 active/删除学期”，避免用户切换与教务导入交错时互相覆盖 active 标志。 */
    private val semesterMutex = Mutex()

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

    suspend fun ensureBootstrap(today: LocalDate = CampusTime.today()): Semester = semesterMutex.withLock {
        if (dao.timeTableCount() == 0) {
            dao.upsertTimeTable(ScheduleDefaults.defaultTimeTable().toEntity())
        }
        val existing = dao.activeSemester()
        if (existing != null) return existing.toDomain()
        val created = ScheduleDefaults.defaultSemester(today)
        val id = dao.upsertSemester(created.toEntity())
        created.copy(id = id)
    }

    suspend fun saveSemester(semester: Semester): Long = semesterMutex.withLock {
        val id = dao.upsertSemester(semester.toEntity())
        if (semester.isActive) dao.setActiveSemester(id)
        id
    }

    /**
     * 导入同步专用：只写入学期元数据，绝不改变“当前 active 学期”的用户选择。
     * 只有该学期本来就是当前 active 时才保留 isActive=true；新学期/旧学期一律保持非 active。
     * （与 saveSemester 的区别：后者是用户在学期管理页显式保存/切换 active 的入口。）
     */
    suspend fun saveImportedSemester(semester: Semester): Long = semesterMutex.withLock {
        val currentActiveId = dao.activeSemester()?.id
        val shouldStayActive = when {
            semester.id > 0L -> currentActiveId == semester.id
            else -> currentActiveId == null && semester.isActive
        }
        val id = dao.upsertSemester(semester.copy(isActive = shouldStayActive).toEntity())
        if (semester.id > 0L) semester.id else id
    }

    suspend fun setActiveSemester(id: Long) = semesterMutex.withLock { dao.setActiveSemester(id) }
    suspend fun deleteSemester(id: Long) = semesterMutex.withLock { dao.deleteSemester(id) }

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

    data class ScheduleBackupData(
        val semesters: List<Semester>,
        val timeTables: List<TimeTable>,
        val courses: List<Course>,
    )

    suspend fun exportBackupData(): ScheduleBackupData {
        val allSemesters = semesters.first()
        val allTables = timeTables.first()
        val allCourses = allSemesters.flatMap { sem -> observeCourses(sem.id).first() }
        return ScheduleBackupData(
            semesters = allSemesters,
            timeTables = allTables,
            courses = allCourses,
        )
    }

    /**
     * 从离线备份恢复课表：将原 source="zf" 课程标记为 "backup"，确保换机或未登教务时即可直接离线查看。
     */
    suspend fun restoreBackupData(
        semesters: List<Semester>,
        timeTables: List<TimeTable>,
        courses: List<Course>,
    ): Int = semesterMutex.withLock {
        if (timeTables.isNotEmpty()) {
            timeTables.forEach { table -> dao.upsertTimeTable(table.toEntity()) }
        }
        val semesterIdMap = LinkedHashMap<Long, Long>()
        var activeNewId: Long? = null
        for (sem in semesters) {
            val newId = dao.upsertSemester(sem.copy(id = 0L, isActive = false).toEntity())
            semesterIdMap[sem.id] = newId
            if (sem.isActive && activeNewId == null) activeNewId = newId
        }
        val fallbackSemesterId = activeNewId ?: semesterIdMap.values.firstOrNull() ?: run {
            val existing = dao.activeSemester()?.id
            existing ?: dao.upsertSemester(ScheduleDefaults.defaultSemester(CampusTime.today()).toEntity())
        }
        activeNewId?.let { dao.setActiveSemester(it) }
        val now = System.currentTimeMillis()
        var restored = 0
        for (course in courses) {
            val mappedSem = semesterIdMap[course.semesterId] ?: fallbackSemesterId
            val safeSource = if (course.source == "zf" || course.source.isBlank()) "backup" else course.source
            dao.upsertCourse(
                course.copy(
                    id = 0L,
                    semesterId = mappedSem,
                    source = safeSource,
                    updatedAt = now,
                ).toEntity(),
            )
            restored++
        }
        restored
    }
}
