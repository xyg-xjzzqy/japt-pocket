package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.schedule.ScheduleRepository
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.Semester
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

data class ZfScheduleSyncResult(
    val courseCount: Int,
    val semester: Semester,
    val calendar: ZfCalendarInfo?,
    val profile: ZfStudentProfile?,
)

/**
 * 正方教务统一同步协调器（单例互斥防重复并发）：
 * 一键双登或教务直登成功后，自动协同拉取：
 * 1. 学校当前真实学年/学期 (`N2151`)
 * 2. 官方校历开学/结课日与周数 (`Y210501`) -> 自动校准本地课表当前周次
 * 3. 本学期全部课程 + 实践课 (`xskbcx_cxXsKb.html`) -> 写入 Room 离线课表
 * 4. 公开学籍元数据 (`xsxx` + `N100801`) -> 加密缓存供「校历与学业」及「我的」展示
 */
@Singleton
class ZfSyncCoordinator @Inject constructor(
    private val zfClient: ZfClient,
    private val scheduleRepository: ScheduleRepository,
    private val cacheStore: EncryptedCacheStore,
    private val authSession: AuthSessionController,
) {
    private val syncMutex = Mutex()

    fun observeCalendar(): Flow<CachedSnapshot<ZfCalendarInfo>?> =
        cacheStore.observe(KEY_CALENDAR, ZfCalendarInfo.serializer())

    fun observeProfile(): Flow<CachedSnapshot<ZfStudentProfile>?> =
        cacheStore.observe(KEY_PROFILE, ZfStudentProfile.serializer())

    fun observeEnrolledCourses(): Flow<CachedSnapshot<ZfEnrolledCoursesSnapshot>?> =
        cacheStore.observe(KEY_ENROLLED, ZfEnrolledCoursesSnapshot.serializer())

    fun observeAcademicStatus(): Flow<CachedSnapshot<ZfAcademicStatusSnapshot>?> =
        cacheStore.observe(KEY_STATUS, ZfAcademicStatusSnapshot.serializer())

    /**
     * 全量同步课表、官方校历与学籍摘要；若用户已在某非空学期手动选定其他学期，可传 [preferredSemester]。
     */
    suspend fun syncScheduleAndCalendar(
        preferredSemester: Semester? = null,
        forceProfileRefresh: Boolean = false,
    ): ZfScheduleSyncResult = syncMutex.withLock {
        val baseSemester = preferredSemester ?: scheduleRepository.ensureBootstrap()

        // 1. 优先读学校真实当前学期；若读取失败则回落本地学期或按日期推算
        val liveTerm = runCatching { zfClient.fetchActiveTerm() }.getOrNull()
        val xnm = liveTerm?.first
            ?: baseSemester.name.substringBefore('-').takeIf { it.length == 4 && it.all(Char::isDigit) }
            ?: LocalDate.now().let { if (it.monthValue >= 9) it.year else it.year - 1 }.toString()
        val xqm = liveTerm?.second
            ?: Semester.xqmBitFromTerm(baseSemester.term).toString()

        // 2. 拉取官方校历（ksrq / jsrq / skrq）并自动校准当前激活学期的起止周次
        val calendar = runCatching { zfClient.fetchOfficialCalendar(xnm, xqm) }.getOrNull()
        val now = System.currentTimeMillis()
        if (calendar != null) {
            cacheStore.put(KEY_CALENDAR, AuthKind.ZF, calendar, ZfCalendarInfo.serializer(), now)
        }

        val calibratedSemester = calibrateSemester(baseSemester, xnm, xqm, calendar)

        // 3. 拉取真实课表（含常规课程与实践课 sjkList）
        val rawKb = zfClient.fetchKb(xnm, xqm)
        val entries = ZfScheduleParser.parse(rawKb)
        val savedCount = if (entries.isNotEmpty()) {
            scheduleRepository.replaceImportedCourses(
                courses = entries.map { it.toCourse(Course.SOURCE_ZF) },
                source = Course.SOURCE_ZF,
                semesterId = calibratedSemester.id,
            )
        } else {
            0
        }

        // 4. 从课表响应 xsxx 提取学生元数据，并按需补全 N100801 学院/学籍状态
        val kbProfile = ZfAcademicParser.parseStudentProfileFromKbJson(rawKb)
        val cachedProfile = cacheStore.get(KEY_PROFILE, ZfStudentProfile.serializer())?.value
        var mergedProfile = when {
            kbProfile != null && cachedProfile != null -> kbProfile.mergeWith(cachedProfile)
            kbProfile != null -> kbProfile
            else -> cachedProfile
        }
        if (forceProfileRefresh || mergedProfile == null || mergedProfile.college.isBlank()) {
            val detailProfile = runCatching { zfClient.fetchStudentProfile() }.getOrNull()
            if (detailProfile != null) {
                mergedProfile = if (mergedProfile != null) {
                    detailProfile.mergeWith(mergedProfile)
                } else {
                    detailProfile
                }
            }
        }
        if (mergedProfile != null && mergedProfile.hasAcademicInfo) {
            cacheStore.put(KEY_PROFILE, AuthKind.ZF, mergedProfile, ZfStudentProfile.serializer(), now)
        }

        ZfScheduleSyncResult(
            courseCount = savedCount,
            semester = calibratedSemester,
            calendar = calendar,
            profile = mergedProfile,
        )
    }

    /** 供首页后台无感预同步：仅在已连教务且尚无本地课表或校历时自动执行。 */
    suspend fun autoSyncIfEmpty() {
        if (!authSession.isConnected(AuthKind.ZF)) return
        val hasCourses = !scheduleRepository.activeCourses.firstOrNull().isNullOrEmpty()
        val hasCalendar = cacheStore.get(KEY_CALENDAR, ZfCalendarInfo.serializer()) != null
        val hasProfile = cacheStore.get(KEY_PROFILE, ZfStudentProfile.serializer()) != null
        if (hasCourses && hasCalendar && hasProfile) return
        try {
            if (!hasCourses) {
                syncScheduleAndCalendar(forceProfileRefresh = !hasProfile)
            } else {
                refreshAcademicOnly()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // 首页静默预拉取不弹窗干扰
        }
    }

    /** 刷新官方校历、本学期选课清单（N255010）、个人学籍档案（N100801）以及预警与评教状态（N105505/N401605）。 */
    suspend fun refreshAcademicOnly(): Pair<ZfCalendarInfo?, ZfStudentProfile?> = syncMutex.withLock {
        val activeTerm = runCatching { zfClient.fetchActiveTerm() }.getOrNull()
        val fallbackTerm = ZfGradeParser.currentSemester()
        val xnm = activeTerm?.first ?: fallbackTerm.xnm
        val xqm = activeTerm?.second ?: fallbackTerm.xqm
        val cal = runCatching { zfClient.fetchOfficialCalendar(xnm, xqm) }.getOrNull()
        val now = System.currentTimeMillis()
        if (cal != null) {
            cacheStore.put(KEY_CALENDAR, AuthKind.ZF, cal, ZfCalendarInfo.serializer(), now)
            val currentSem = scheduleRepository.ensureBootstrap()
            calibrateSemester(currentSem, cal.xnm, cal.xqm, cal)
        }
        val detail = runCatching { zfClient.fetchStudentProfile() }.getOrNull()
        val cached = cacheStore.get(KEY_PROFILE, ZfStudentProfile.serializer())?.value
        val merged = when {
            detail != null && cached != null -> detail.mergeWith(cached)
            detail != null -> detail
            else -> cached
        }
        if (merged != null && merged.hasAcademicInfo) {
            cacheStore.put(KEY_PROFILE, AuthKind.ZF, merged, ZfStudentProfile.serializer(), now)
        }

        // 本期选课清单（N255010 JSON）
        val enrolled = zfClient.fetchEnrolledCourses(xnm, xqm)
        cacheStore.put(
            KEY_ENROLLED,
            AuthKind.ZF,
            ZfEnrolledCoursesSnapshot(xnm = xnm, xqm = xqm, courses = enrolled),
            ZfEnrolledCoursesSnapshot.serializer(),
            now,
        )

        // 评教任务与学业预警（N401605 / N105505 JSON）
        val evalRes = runCatching { zfClient.fetchEvalPendingCount() }
        val warnRes = runCatching { zfClient.fetchAcademicWarnings() }
        val warnings = warnRes.getOrDefault(emptyList())
        cacheStore.put(
            KEY_STATUS,
            AuthKind.ZF,
            ZfAcademicStatusSnapshot(
                evalPendingCount = evalRes.getOrDefault(0),
                evalChecked = evalRes.isSuccess,
                warningCount = warnings.size,
                warnings = warnings,
                warningChecked = warnRes.isSuccess,
            ),
            ZfAcademicStatusSnapshot.serializer(),
            now,
        )

        cal to merged
    }

    private suspend fun calibrateSemester(
        current: Semester,
        xnm: String,
        xqm: String,
        cal: ZfCalendarInfo?,
    ): Semester {
        val yearInt = xnm.toIntOrNull()
        val targetName = if (yearInt != null) "$yearInt-${yearInt + 1}" else current.name
        val targetTerm = Semester.termFromXqmBit(xqm.toIntOrNull() ?: Semester.xqmBitFromTerm(current.term))
        val targetStart = cal?.startDate?.takeIf { it.isNotBlank() } ?: current.startDate
        val targetWeeks = cal?.totalWeeks?.takeIf { it in 1..30 } ?: current.totalWeeks
        val updated = current.copy(
            name = targetName,
            term = targetTerm,
            startDate = targetStart,
            totalWeeks = targetWeeks,
            isActive = true,
        )
        return if (updated != current) {
            val savedId = scheduleRepository.saveSemester(updated)
            updated.copy(id = if (updated.id > 0L) updated.id else savedId)
        } else {
            current
        }
    }

    companion object {
        const val KEY_CALENDAR = "zf_official_calendar_v2"
        const val KEY_PROFILE = "zf_student_profile_v2"
        const val KEY_ENROLLED = "zf_enrolled_courses_v2"
        const val KEY_STATUS = "zf_academic_status_v2"
    }
}
