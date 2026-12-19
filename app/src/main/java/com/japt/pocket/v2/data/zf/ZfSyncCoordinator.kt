package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.schedule.ScheduleRepository
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.core.error.AppError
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
    /** 接口明确成功返回了空课表（区别于空响应/登录失效/结构异常），此时保留旧课表不清空。 */
    val emptyConfirmed: Boolean = false,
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
        val active = scheduleRepository.ensureBootstrap()
        // preferredSemester 只是界面上的 active 快照；数据库 active 才是权威，不能被当作“教务目标学期”。

        // 1. 目标学期 = 教务真实当前学期（与本地 active 分离）。识别不到当前学期时直接失败，
        //    绝不能回落到本地旧 active 后把它当作目标去覆盖。
        val liveTerm = capture { zfClient.fetchActiveTerm() }.getOrElse { throw it }
            ?: throw AppError.Parse("无法识别教务当前学期，已保留本地课表与当前学期，请稍后重试。")
        if (!ZfSyncPolicy.isRecognizableLiveTerm(liveTerm)) {
            throw AppError.Parse("教务当前学期格式无法识别，已保留本地课表与当前学期，请稍后重试。")
        }
        val target = ZfSyncPolicy.resolveTarget(
            liveTerm = liveTerm,
            active = active,
            fallbackYear = ZfGradeParser.currentAcademicYear(LocalDate.now()),
        )

        // 2. 网络阶段：校历、课表、学籍全部先拉取并校验；这一步任何失败都不会触碰 Room 或缓存。
        val calendar = capture { zfClient.fetchOfficialCalendar(target.xnm, target.xqm) }.getOrNull()
            ?.takeIf { ZfSyncPolicy.calendarMatchesTarget(it, target) }
        val rawKb = zfClient.fetchKb(target.xnm, target.xqm)
        val parsedKb = ZfScheduleParser.parseChecked(rawKb)
        val entries = when (parsedKb) {
            is ZfRowsResult.Data -> parsedKb.value
            is ZfRowsResult.Failure -> throw AppError.Parse(parsedKb.message)
        }

        // 3. 从课表响应 xsxx 提取学生元数据，并按需补全 N100801 学院/学籍状态
        val kbProfile = ZfAcademicParser.parseStudentProfileFromKbJson(rawKb)
        val cachedProfile = cacheStore.get(KEY_PROFILE, ZfStudentProfile.serializer())?.value
        var mergedProfile = when {
            kbProfile != null && cachedProfile != null -> kbProfile.mergeWith(cachedProfile)
            kbProfile != null -> kbProfile
            else -> cachedProfile
        }
        if (forceProfileRefresh || mergedProfile == null || mergedProfile.college.isBlank()) {
            val detailProfile = capture { zfClient.fetchStudentProfile() }.getOrNull()
            if (detailProfile != null) {
                mergedProfile = if (mergedProfile != null) {
                    detailProfile.mergeWith(mergedProfile)
                } else {
                    detailProfile
                }
            }
        }

        // 4. 写入阶段：只校准/新建目标学期；新学期 isActive=false，旧 active 与旧学期课程不被改名、删除或覆盖。
        val existing = scheduleRepository.semesters.firstOrNull().orEmpty()
        val currentActive = existing.firstOrNull { it.isActive } ?: active
        val plan = ZfSyncPolicy.reconcile(
            existing = existing,
            active = currentActive,
            target = target,
            calendar = calendar,
            today = LocalDate.now(),
        )
        // 真实空课表时不要凭空创建一个没有课程的新学期；已有目标学期仍可用校历校准周数/日期。
        val targetSemester = if (plan.isNew && entries.isEmpty()) {
            plan.semester
        } else if (plan.isNew || plan.changed) {
            val savedId = scheduleRepository.saveImportedSemester(plan.semester)
            plan.semester.copy(id = if (plan.semester.id > 0L) plan.semester.id else savedId)
        } else {
            plan.semester
        }

        // 仅当拿到非空课表时才按 semesterId+source 原子替换目标学期的教务课程；空响应/网络失败不清空任何旧课表。
        val savedCount = if (entries.isNotEmpty()) {
            scheduleRepository.replaceImportedCourses(
                courses = entries.map { it.toCourse(Course.SOURCE_ZF) },
                source = Course.SOURCE_ZF,
                semesterId = targetSemester.id,
            )
        } else {
            0
        }

        val now = System.currentTimeMillis()
        if (calendar != null) {
            cacheStore.put(KEY_CALENDAR, AuthKind.ZF, calendar, ZfCalendarInfo.serializer(), now)
        }
        if (mergedProfile != null && mergedProfile.hasAcademicInfo) {
            cacheStore.put(KEY_PROFILE, AuthKind.ZF, mergedProfile, ZfStudentProfile.serializer(), now)
        }

        ZfScheduleSyncResult(
            courseCount = savedCount,
            semester = targetSemester,
            calendar = calendar,
            profile = mergedProfile,
            emptyConfirmed = entries.isEmpty(),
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
        val active = scheduleRepository.ensureBootstrap()
        // 教务当前学期无法识别时不得回落本地 active：否则会把旧学期的选课清单错写成新数据。
        val activeTerm = capture { zfClient.fetchActiveTerm() }.getOrElse { throw it }
            ?: throw AppError.Parse("无法识别教务当前学期，已保留原有校历、选课与学业状态，请稍后重试。")
        if (!ZfSyncPolicy.isRecognizableLiveTerm(activeTerm)) {
            throw AppError.Parse("教务当前学期格式无法识别，已保留原有校历、选课与学业状态，请稍后重试。")
        }
        val target = ZfSyncPolicy.resolveTarget(activeTerm, active, ZfGradeParser.currentAcademicYear(LocalDate.now()))
        val cached = cacheStore.get(KEY_PROFILE, ZfStudentProfile.serializer())?.value
        val cal = capture { zfClient.fetchOfficialCalendar(target.xnm, target.xqm) }.getOrNull()
            ?.takeIf { ZfSyncPolicy.calendarMatchesTarget(it, target) }
        val detail = capture { zfClient.fetchStudentProfile() }.getOrNull()
        val merged = when {
            detail != null && cached != null -> detail.mergeWith(cached)
            detail != null -> detail
            else -> cached
        }

        // 官方校历只校准“目标学期”（可能是尚未激活的新学期/旧学期），绝不改当前 active 的归属。
        if (cal != null) {
            val existing = scheduleRepository.semesters.firstOrNull().orEmpty()
            val currentActive = existing.firstOrNull { it.isActive } ?: active
            val plan = ZfSyncPolicy.reconcile(
                existing = existing,
                active = currentActive,
                target = target,
                calendar = cal,
                today = LocalDate.now(),
            )
            if (plan.isNew || plan.changed) {
                scheduleRepository.saveImportedSemester(plan.semester)
            }
        }

        // 本期选课清单（N255010 JSON）：只有接口明确成功才写入；失败保留旧快照，稍后向界面抛错。
        val enrolledRes = capture { zfClient.fetchEnrolledCourses(target.xnm, target.xqm) }
        // 评教任务与学业预警（N401605 / N105505 JSON）：分别记录是否真正校验成功，失败不伪造 0/无预警。
        val evalRes = capture { zfClient.fetchEvalPendingCount() }
        val warnRes = capture { zfClient.fetchAcademicWarnings() }
        val now = System.currentTimeMillis()

        if (cal != null) {
            cacheStore.put(KEY_CALENDAR, AuthKind.ZF, cal, ZfCalendarInfo.serializer(), now)
        }
        if (detail != null && merged != null && merged.hasAcademicInfo) {
            cacheStore.put(KEY_PROFILE, AuthKind.ZF, merged, ZfStudentProfile.serializer(), now)
        }
        if (enrolledRes.isSuccess) {
            val enrolled = enrolledRes.getOrNull().orEmpty()
            cacheStore.put(
                KEY_ENROLLED,
                AuthKind.ZF,
                ZfEnrolledCoursesSnapshot(xnm = target.xnm, xqm = target.xqm, courses = enrolled),
                ZfEnrolledCoursesSnapshot.serializer(),
                now,
            )
        }

        val cachedStatus = cacheStore.get(KEY_STATUS, ZfAcademicStatusSnapshot.serializer())?.value
        val evalOk = evalRes.isSuccess
        val warnOk = warnRes.isSuccess
        if (evalOk || warnOk || cachedStatus != null) {
            val evalCount = if (evalOk) evalRes.getOrNull() ?: 0 else cachedStatus?.evalPendingCount ?: 0
            val warnings = if (warnOk) warnRes.getOrNull().orEmpty() else cachedStatus?.warnings.orEmpty()
            val mergedStatus = ZfAcademicStatusSnapshot(
                evalPendingCount = evalCount,
                evalChecked = evalOk,
                warningCount = if (warnOk) warnings.size else cachedStatus?.warningCount ?: 0,
                warnings = warnings,
                warningChecked = warnOk,
            )
            cacheStore.put(KEY_STATUS, AuthKind.ZF, mergedStatus, ZfAcademicStatusSnapshot.serializer(), now)
        }

        // 选课/评教/预警任一失败（含会话失效/业务失败/非法响应）都在其它成功项提交后向上抛出，
        // 界面显示错误；失败项保留旧缓存且对应 checked 标志为 false，绝不当作“无数据/0 条”。
        listOfNotNull(
            enrolledRes.exceptionOrNull(),
            evalRes.exceptionOrNull(),
            warnRes.exceptionOrNull(),
        ).firstOrNull()?.let { throw it }
        cal to merged
    }

    /** runCatching 会吞掉协程取消；这里只捕获业务/网络异常，取消始终向上传播且不进入写入阶段。 */
    private suspend fun <T> capture(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    companion object {
        const val KEY_CALENDAR = "zf_official_calendar_v2"
        const val KEY_PROFILE = "zf_student_profile_v2"
        const val KEY_ENROLLED = "zf_enrolled_courses_v2"
        const val KEY_STATUS = "zf_academic_status_v2"
    }
}
