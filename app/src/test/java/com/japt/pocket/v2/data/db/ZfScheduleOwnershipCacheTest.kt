package com.japt.pocket.v2.data.db

import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.data.zf.ZfStudentProfile
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.Course
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ZfScheduleOwnershipCacheTest {

    private class FakeCipher : TextCipher {
        override fun encrypt(plainText: String): String = "ENC:$plainText"
        override fun decrypt(cipherText: String): String? =
            if (cipherText.startsWith("ENC:")) cipherText.removePrefix("ENC:") else null
    }

    private class InMemoryCacheDao : EncryptedCacheDao {
        val map = MutableStateFlow<Map<String, EncryptedCacheEntity>>(emptyMap())

        override fun observe(key: String): Flow<EncryptedCacheEntity?> = map.map { it[key] }
        override suspend fun get(key: String): EncryptedCacheEntity? = map.value[key]
        override suspend fun upsert(entity: EncryptedCacheEntity) {
            map.value = map.value + (entity.cacheKey to entity)
        }
        override suspend fun delete(key: String) {
            map.value = map.value - key
        }
        override suspend fun deleteByOwner(ownerAuth: String) {
            map.value = map.value.filterValues { it.ownerAuth != ownerAuth }
        }
        override suspend fun deleteAll() {
            map.value = emptyMap()
        }
        override fun observeCount(): Flow<Int> =
            map.map { entries -> entries.keys.count { it != EncryptedCacheStore.KEY_ZF_SCHEDULE_OWNER } }
    }

    /** 只模拟归属清理用到的课表/课程操作，足以验证 SQL 语义对应的保留规则。 */
    private class RecordingScheduleDao : ScheduleDao {
        val semesters = linkedMapOf<Long, SemesterEntity>()
        val courses = linkedMapOf<Long, CourseEntity>()
        private var nextSemesterId = 100L

        fun seedSemester(id: Long, name: String) {
            semesters[id] = SemesterEntity(id, name, 2, "2025-09-01", 18, isActive = false)
        }

        fun seedCourse(id: Long, semesterId: Long, source: String) {
            courses[id] = CourseEntity(
                id = id,
                name = "course-$id",
                teacher = "",
                room = "",
                campus = "",
                colorArgb = 0,
                note = "",
                credit = 1f,
                day = 1,
                sections = listOf(1),
                weeks = setOf(1),
                semesterId = semesterId,
                timeTableId = 1,
                source = source,
                updatedAt = 0,
            )
        }

        override fun observeSemesters(): Flow<List<SemesterEntity>> =
            MutableStateFlow(semesters.values.toList())

        override fun observeActiveSemester(): Flow<SemesterEntity?> =
            MutableStateFlow(semesters.values.firstOrNull { it.isActive })

        override suspend fun activeSemester(): SemesterEntity? = semesters.values.firstOrNull { it.isActive }

        override suspend fun semesterCount(): Int = semesters.size

        override suspend fun upsertSemester(entity: SemesterEntity): Long {
            val id = if (entity.id > 0L) entity.id else nextSemesterId++
            semesters[id] = entity.copy(id = id)
            return id
        }

        override suspend fun clearActiveSemester() {
            semesters.replaceAll { _, value -> value.copy(isActive = false) }
        }

        override suspend fun activateSemester(id: Long) {
            semesters[id] = semesters.getValue(id).copy(isActive = true)
        }

        override suspend fun deleteSemester(id: Long) {
            semesters.remove(id)
        }

        override fun observeTimeTables(): Flow<List<TimeTableEntity>> = MutableStateFlow(emptyList())
        override suspend fun timeTableCount(): Int = 0
        override suspend fun upsertTimeTable(entity: TimeTableEntity): Long = entity.id
        override suspend fun deleteTimeTable(id: Long) = Unit

        override fun observeCourses(semesterId: Long): Flow<List<CourseEntity>> =
            MutableStateFlow(courses.values.filter { it.semesterId == semesterId })

        override suspend fun upsertCourse(entity: CourseEntity): Long = entity.id
        override suspend fun upsertCourses(list: List<CourseEntity>) = Unit
        override suspend fun deleteCourse(id: Long) {
            courses.remove(id)
        }

        override suspend fun deleteCoursesBySource(semesterId: Long, source: String) {
            courses.values.removeAll { it.semesterId == semesterId && it.source == source }
        }

        override suspend fun countCoursesBySource(source: String): Int = courses.values.count { it.source == source }

        override suspend fun semesterIdsWithSource(source: String): List<Long> =
            courses.values.filter { it.source == source }.map { it.semesterId }.distinct()

        override suspend fun deleteAllCoursesBySource(source: String) {
            courses.values.removeAll { it.source == source }
        }

        override suspend fun deleteEmptySemesters(ids: List<Long>) {
            val affected = ids.toSet()
            val occupied = courses.values.map { it.semesterId }.toSet()
            semesters.keys.removeAll { it in affected && it !in occupied }
        }
    }

    private val ownerA = "a".repeat(64)
    private val ownerB = "b".repeat(64)

    @Test
    fun legacyUnownedScheduleIsPurgedOnAttachWithoutTouchingManualCourses() = runTest {
        val cacheDao = InMemoryCacheDao()
        val scheduleDao = RecordingScheduleDao()
        val store = EncryptedCacheStore(cacheDao, FakeCipher(), Json)
        scheduleDao.seedSemester(1, "mixed")
        scheduleDao.seedSemester(2, "zf-only")
        scheduleDao.seedSemester(3, "manual-only")
        scheduleDao.seedCourse(10, 1, Course.SOURCE_ZF)
        scheduleDao.seedCourse(11, 1, "manual")
        scheduleDao.seedCourse(12, 2, Course.SOURCE_ZF)
        scheduleDao.seedCourse(13, 3, "manual")

        // 模拟升级后首次挂载：没有 owner 标记的 ZF 课程是上一位/未知账号遗留，不可展示也不可保留。
        store.attachScheduleOwnership(scheduleDao)

        assertNull(store.zfScheduleOwner())
        assertEquals(setOf(1L, 3L), scheduleDao.semesters.keys)
        assertEquals(setOf(11L, 13L), scheduleDao.courses.keys)
        assertEquals(0, scheduleDao.countCoursesBySource(Course.SOURCE_ZF))
    }

    @Test
    fun sameOwnerRefreshKeepsDataButForeignOwnerAndSignOutPurgeOnlyImportedCourses() = runTest {
        val cacheDao = InMemoryCacheDao()
        val scheduleDao = RecordingScheduleDao()
        val store = EncryptedCacheStore(cacheDao, FakeCipher(), Json)

        // 先有同一 owner 的明确标记，再挂载：不应触发“无主数据”清理。
        store.withZfScheduleOwner(ownerA) { Unit }
        store.attachScheduleOwnership(scheduleDao)
        scheduleDao.seedSemester(1, "zf-only")
        scheduleDao.seedSemester(2, "mixed")
        scheduleDao.seedCourse(10, 1, Course.SOURCE_ZF)
        scheduleDao.seedCourse(11, 2, Course.SOURCE_ZF)
        scheduleDao.seedCourse(12, 2, "manual")
        store.put("profile#$ownerA", AuthKind.ZF, ZfStudentProfile(name = "A"), ZfStudentProfile.serializer())

        // 同账号正常刷新/再次进入写入阶段不得误删。
        store.withZfScheduleOwner(ownerA) {
            store.put("profile#$ownerA", AuthKind.ZF, ZfStudentProfile(name = "A2"), ZfStudentProfile.serializer())
        }
        assertEquals(setOf(10L, 11L, 12L), scheduleDao.courses.keys)
        assertEquals(setOf(1L, 2L), scheduleDao.semesters.keys)
        assertEquals("A2", store.get("profile#$ownerA", ZfStudentProfile.serializer())?.value?.name)

        // 换号：旧 owner 的 scoped cache 与 Room 导入课程都被清除；手工课程和含手工课的学期保留。
        store.withZfScheduleOwner(ownerB) {
            store.put("profile#$ownerB", AuthKind.ZF, ZfStudentProfile(name = "B"), ZfStudentProfile.serializer())
        }
        assertEquals(ownerB, store.zfScheduleOwner())
        assertNull(store.get("profile#$ownerA", ZfStudentProfile.serializer()))
        assertNotNull(store.get("profile#$ownerB", ZfStudentProfile.serializer()))
        assertEquals(setOf(12L), scheduleDao.courses.keys)
        assertEquals(setOf(2L), scheduleDao.semesters.keys)

        // 退出教务：清掉 owner 标记、ZF 值和剩余 ZF 课程，但手工课程继续保留。
        store.clearOwner(AuthKind.ZF)
        assertNull(store.zfScheduleOwner())
        assertNull(store.get("profile#$ownerB", ZfStudentProfile.serializer()))
        assertEquals(setOf(12L), scheduleDao.courses.keys)
        assertEquals(setOf(2L), scheduleDao.semesters.keys)
    }

    @Test
    fun ownerMarkerIsInvalidatedIfKeyIsClearedDirectly() = runTest {
        val store = EncryptedCacheStore(InMemoryCacheDao(), FakeCipher(), Json)
        store.withZfScheduleOwner(ownerA) { Unit }
        store.clearKey(EncryptedCacheStore.KEY_ZF_SCHEDULE_OWNER)
        assertNull(store.zfScheduleOwner())
    }

    @Test
    fun corruptOrWronglyScopedOwnerMarkerIsNotTrustedOnAttach() = runTest {
        val cacheDao = InMemoryCacheDao()
        val scheduleDao = RecordingScheduleDao()
        val store = EncryptedCacheStore(cacheDao, FakeCipher(), Json)
        scheduleDao.seedSemester(1, "legacy-zf")
        scheduleDao.seedCourse(10, 1, Course.SOURCE_ZF)
        // 行存在但归属类型错误、密文也不合法：不可被当作当前账号的 owner。
        cacheDao.upsert(
            EncryptedCacheEntity(
                cacheKey = EncryptedCacheStore.KEY_ZF_SCHEDULE_OWNER,
                ownerAuth = AuthKind.CAS.name,
                cipherText = "not-a-valid-owner",
                updatedAtMillis = 0,
            ),
        )

        store.attachScheduleOwnership(scheduleDao)

        assertNull(store.zfScheduleOwner())
        assertNull(cacheDao.map.value[EncryptedCacheStore.KEY_ZF_SCHEDULE_OWNER])
        assertTrue(scheduleDao.courses.isEmpty())
        assertTrue(scheduleDao.semesters.isEmpty())
    }

    @Test
    fun invalidOwnerCannotBeWritten() = runTest {
        val store = EncryptedCacheStore(InMemoryCacheDao(), FakeCipher(), Json)
        try {
            store.withZfScheduleOwner("plain-student-id") { fail("block must not run") }
            fail("plaintext account must be rejected as owner")
        } catch (_: IllegalArgumentException) {
            assertTrue(store.zfScheduleOwner() == null)
        }
    }
}
