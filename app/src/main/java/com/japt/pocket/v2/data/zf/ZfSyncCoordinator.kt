package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.auth.AuthAccountInfo
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.db.ScheduleDao
import com.japt.pocket.v2.data.schedule.ScheduleRepository
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.core.error.AppError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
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
    private val scheduleDao: ScheduleDao,
) {
    private val syncMutex = Mutex()
    private val ownershipScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    /**
     * AuthSession 在“改变 epoch/清缓存”和“publish 新 accountInfo”之间存在极短窗口。
     * Unconfined 收集器在 StateFlow publish 时同步记录该次发布的 epoch 组合；currentScope 只接受
     * 与最近一次发布完全一致的组合，因此不能利用这个窗口用旧 token/旧提示开启新写入。
     * 协调器是 @Singleton，生命周期与进程一致，不需要在每次同步后取消收集器。
     */
    @Volatile
    private var publishedIdentity: PublishedIdentity? = null

    init {
        ownershipScope.launch {
            authSession.accountInfo.collect { info ->
                publishedIdentity = PublishedIdentity(
                    info = info,
                    owner = zfAccountOwner(info),
                    casAccountEpoch = authSession.currentCasAccountEpoch(),
                    zfAccountEpoch = authSession.currentZfAccountEpoch(),
                )
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeCalendar(): Flow<CachedSnapshot<ZfCalendarInfo>?> =
        observeOwnerScoped(KEY_CALENDAR, ZfCalendarInfo.serializer())

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeProfile(): Flow<CachedSnapshot<ZfStudentProfile>?> =
        observeOwnerScoped(KEY_PROFILE, ZfStudentProfile.serializer())

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeEnrolledCourses(): Flow<CachedSnapshot<ZfEnrolledCoursesSnapshot>?> =
        observeOwnerScoped(KEY_ENROLLED, ZfEnrolledCoursesSnapshot.serializer())

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeAcademicStatus(): Flow<CachedSnapshot<ZfAcademicStatusSnapshot>?> =
        observeOwnerScoped(KEY_STATUS, ZfAcademicStatusSnapshot.serializer())

    /** 未登录/无账号提示时只发 null，绝不以旧的全局 key 作为回退。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> observeOwnerScoped(
        baseKey: String,
        serializer: kotlinx.serialization.KSerializer<T>,
    ): Flow<CachedSnapshot<T>?> =
        authSession.accountInfo.flatMapLatest { info ->
            val owner = zfAccountOwner(info)
            if (owner == null) {
                flowOf(null)
            } else {
                cacheStore.observe(ownerScopedKey(baseKey, owner), serializer)
            }
        }

    private fun currentScope(): ZfAccountScope? {
        repeat(3) {
            val info = authSession.accountInfo.value
            val published = publishedIdentity ?: return null
            val owner = zfAccountOwner(info) ?: return null
            val casEpoch = authSession.currentCasAccountEpoch()
            val zfEpoch = authSession.currentZfAccountEpoch()
            if (
                info.zfConnected &&
                published.info == info &&
                published.owner == owner &&
                published.casAccountEpoch == casEpoch &&
                published.zfAccountEpoch == zfEpoch &&
                authSession.accountInfo.value == info
            ) {
                return ZfAccountScope(owner, casEpoch, zfEpoch)
            }
        }
        return null
    }

    /**
     * 全量同步课表、官方校历与学籍摘要；若用户已在某非空学期手动选定其他学期，可传 [preferredSemester]。
     */
    suspend fun syncScheduleAndCalendar(
        preferredSemester: Semester? = null,
        forceProfileRefresh: Boolean = false,
    ): ZfScheduleSyncResult = syncMutex.withLock {
        val scope = currentScope() ?: throw accountChanged()
        scope.requireCurrent()
        val active = scheduleRepository.ensureBootstrap()
        scope.requireCurrent()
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

        // 2. 网络阶段：校历、课表（以及强制刷新时的学籍）并发拉取并校验；任何失败都不会触碰 Room 或缓存。
        val cachedProfile = cacheStore.get(scope.cacheKey(KEY_PROFILE), ZfStudentProfile.serializer())?.value
        val (calendar, rawKb, prefetchedDetailProfile) = coroutineScope {
            val calendarTask = async {
                capture { zfClient.fetchOfficialCalendar(target.xnm, target.xqm) }.getOrNull()
                    ?.takeIf { ZfSyncPolicy.calendarMatchesTarget(it, target) }
            }
            val kbTask = async { zfClient.fetchKb(target.xnm, target.xqm) }
            val profileTask = if (forceProfileRefresh) {
                async { capture { zfClient.fetchStudentProfile() }.getOrNull() }
            } else {
                null
            }
            Triple(calendarTask.await(), kbTask.await(), profileTask?.await())
        }
        val parsedKb = ZfScheduleParser.parseChecked(rawKb)
        val entries = when (parsedKb) {
            is ZfRowsResult.Data -> parsedKb.value
            is ZfRowsResult.Failure -> throw AppError.Parse(parsedKb.message)
        }

        // 3. 从课表响应 xsxx 提取学生元数据，并按需补全 N100801 学院/学籍状态
        val kbProfile = ZfAcademicParser.parseStudentProfileFromKbJson(rawKb)
        var mergedProfile = when {
            kbProfile != null && cachedProfile != null -> kbProfile.mergeWith(cachedProfile)
            kbProfile != null -> kbProfile
            else -> cachedProfile
        }
        val detailProfile = when {
            forceProfileRefresh -> prefetchedDetailProfile
            mergedProfile == null || mergedProfile.college.isBlank() ->
                capture { zfClient.fetchStudentProfile() }.getOrNull()
            else -> null
        }
        if (detailProfile != null) {
            mergedProfile = if (mergedProfile != null) {
                detailProfile.mergeWith(mergedProfile)
            } else {
                detailProfile
            }
        }

        // 4. 写入阶段：只校准/新建目标学期；新学期 isActive=false，旧 active 与旧学期课程不被改名、删除或覆盖。
        // 账号代次校验、换号清理和后续 Room/cache 写入在同一把归属锁内；账号已变则整段放弃，不返回旧账号结果。
        val now = System.currentTimeMillis()
        lateinit var targetSemester: Semester
        var savedCount = 0
        cacheStore.withZfScheduleOwner(scope.owner, validate = scope::requireCurrent) {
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
            targetSemester = if (plan.isNew && entries.isEmpty()) {
                plan.semester
            } else if (plan.isNew || plan.changed) {
                val savedId = scheduleRepository.saveImportedSemester(plan.semester)
                plan.semester.copy(id = if (plan.semester.id > 0L) plan.semester.id else savedId)
            } else {
                plan.semester
            }

            // 仅当拿到非空课表时才按 semesterId+source 原子替换目标学期的教务课程；空响应/网络失败不清空任何旧课表。
            savedCount = if (entries.isNotEmpty()) {
                scheduleRepository.replaceImportedCourses(
                    courses = entries.map { it.toCourse(Course.SOURCE_ZF) },
                    source = Course.SOURCE_ZF,
                    semesterId = targetSemester.id,
                )
            } else {
                0
            }
            scope.requireCurrent()

            if (calendar != null) {
                cacheStore.put(scope.cacheKey(KEY_CALENDAR), AuthKind.ZF, calendar, ZfCalendarInfo.serializer(), now)
            }
            if (mergedProfile != null && mergedProfile.hasAcademicInfo) {
                cacheStore.put(
                    scope.cacheKey(KEY_PROFILE),
                    AuthKind.ZF,
                    mergedProfile,
                    ZfStudentProfile.serializer(),
                    now,
                )
            }
            scope.requireCurrent()
        }
        scope.requireCurrent()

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
        val scope = currentScope() ?: return
        val owned = cacheStore.zfScheduleOwner() == scope.owner
        scope.requireCurrent()
        // 只有“当前账号明确拥有的 ZF 课程”才算已有课表；旧版无 owner 的残留、其他 owner 的数据、
        // 手工课程以及旧全局缓存 key 都不能让自动同步跳过。
        val hasCourses = owned && scheduleDao.countCoursesBySource(Course.SOURCE_ZF) > 0
        val hasCalendar = owned && cacheStore.get(scope.cacheKey(KEY_CALENDAR), ZfCalendarInfo.serializer()) != null
        val hasProfile = owned && cacheStore.get(scope.cacheKey(KEY_PROFILE), ZfStudentProfile.serializer()) != null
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
        val scope = currentScope() ?: throw accountChanged()
        scope.requireCurrent()
        val active = scheduleRepository.ensureBootstrap()
        scope.requireCurrent()
        // 教务当前学期无法识别时不得回落本地 active：否则会把旧学期的选课清单错写成新数据。
        val activeTerm = capture { zfClient.fetchActiveTerm() }.getOrElse { throw it }
            ?: throw AppError.Parse("无法识别教务当前学期，已保留原有校历、选课与学业状态，请稍后重试。")
        if (!ZfSyncPolicy.isRecognizableLiveTerm(activeTerm)) {
            throw AppError.Parse("教务当前学期格式无法识别，已保留原有校历、选课与学业状态，请稍后重试。")
        }
        val target = ZfSyncPolicy.resolveTarget(activeTerm, active, ZfGradeParser.currentAcademicYear(LocalDate.now()))
        val cached = cacheStore.get(scope.cacheKey(KEY_PROFILE), ZfStudentProfile.serializer())?.value
        // 5 路独立教务只读查询并发拉取（6 RTT → 2 RTT），所有写入仍在归属锁与代次校验下串行提交。
        val (cal, detail, enrolledRes, evalRes, warnRes) = coroutineScope {
            val calTask = async {
                capture { zfClient.fetchOfficialCalendar(target.xnm, target.xqm) }.getOrNull()
                    ?.takeIf { ZfSyncPolicy.calendarMatchesTarget(it, target) }
            }
            val detailTask = async { capture { zfClient.fetchStudentProfile() }.getOrNull() }
            val enrolledTask = async { capture { zfClient.fetchEnrolledCourses(target.xnm, target.xqm) } }
            val evalTask = async { capture { zfClient.fetchEvalPendingCount() } }
            val warnTask = async { capture { zfClient.fetchAcademicWarnings() } }
            AcademicFetchBundle(
                calendar = calTask.await(),
                profile = detailTask.await(),
                enrolled = enrolledTask.await(),
                eval = evalTask.await(),
                warnings = warnTask.await(),
            )
        }
        val merged = when {
            detail != null && cached != null -> detail.mergeWith(cached)
            detail != null -> detail
            else -> cached
        }
        val now = System.currentTimeMillis()

        cacheStore.withZfScheduleOwner(scope.owner, validate = scope::requireCurrent) {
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
            scope.requireCurrent()

            if (cal != null) {
                cacheStore.put(scope.cacheKey(KEY_CALENDAR), AuthKind.ZF, cal, ZfCalendarInfo.serializer(), now)
            }
            if (detail != null && merged != null && merged.hasAcademicInfo) {
                cacheStore.put(scope.cacheKey(KEY_PROFILE), AuthKind.ZF, merged, ZfStudentProfile.serializer(), now)
            }
            if (enrolledRes.isSuccess) {
                val enrolled = enrolledRes.getOrNull().orEmpty()
                cacheStore.put(
                    scope.cacheKey(KEY_ENROLLED),
                    AuthKind.ZF,
                    ZfEnrolledCoursesSnapshot(xnm = target.xnm, xqm = target.xqm, courses = enrolled),
                    ZfEnrolledCoursesSnapshot.serializer(),
                    now,
                )
            }

            val cachedStatus = cacheStore.get(scope.cacheKey(KEY_STATUS), ZfAcademicStatusSnapshot.serializer())?.value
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
                cacheStore.put(
                    scope.cacheKey(KEY_STATUS),
                    AuthKind.ZF,
                    mergedStatus,
                    ZfAcademicStatusSnapshot.serializer(),
                    now,
                )
            }
            scope.requireCurrent()
        }
        scope.requireCurrent()

        // 选课/评教/预警任一失败（含会话失效/业务失败/非法响应）都在其它成功项提交后向上抛出，
        // 界面显示错误；失败项保留旧缓存且对应 checked 标志为 false，绝不当作“无数据/0 条”。
        listOfNotNull(
            enrolledRes.exceptionOrNull(),
            evalRes.exceptionOrNull(),
            warnRes.exceptionOrNull(),
        ).firstOrNull()?.let { throw it }
        scope.requireCurrent()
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

    private fun accountChanged(): CancellationException =
        CancellationException("教务账号已切换或退出，本次同步已取消。")

    private data class AcademicFetchBundle(
        val calendar: ZfCalendarInfo?,
        val profile: ZfStudentProfile?,
        val enrolled: Result<List<ZfEnrolledCourse>>,
        val eval: Result<Int>,
        val warnings: Result<List<String>>,
    )

    private data class PublishedIdentity(
        val info: AuthAccountInfo,
        val owner: String?,
        val casAccountEpoch: Long,
        val zfAccountEpoch: Long,
    )

    /** 一次同步启动时捕获的账号归属：稳定 owner 指纹 + CAS/ZF 两个单调账号代次。 */
    private inner class ZfAccountScope(
        val owner: String,
        private val casAccountEpoch: Long,
        private val zfAccountEpoch: Long,
    ) {
        fun cacheKey(baseKey: String): String = ownerScopedKey(baseKey, owner)

        fun requireCurrent() {
            val info = authSession.accountInfo.value
            if (!info.zfConnected || zfAccountOwner(info) != owner) throw accountChanged()
            val casEpoch = authSession.currentCasAccountEpoch()
            val zfEpoch = authSession.currentZfAccountEpoch()
            val published = publishedIdentity
            if (
                authSession.accountInfo.value != info ||
                casEpoch != casAccountEpoch ||
                zfEpoch != zfAccountEpoch ||
                published == null ||
                published.info != info ||
                published.owner != owner ||
                published.casAccountEpoch != casAccountEpoch ||
                published.zfAccountEpoch != zfAccountEpoch
            ) {
                throw accountChanged()
            }
        }
    }

    companion object {
        const val KEY_CALENDAR = "zf_official_calendar_v2"
        const val KEY_PROFILE = "zf_student_profile_v2"
        const val KEY_ENROLLED = "zf_enrolled_courses_v2"
        const val KEY_STATUS = "zf_academic_status_v2"
    }
}

/**
 * 仅用教务账号提示的稳定 SHA-256 指纹作为存储归属，不在 cache key/DB 中放明文账号。
 * 优先使用 ZF 自身账号（教务直登可能独立于 CAS），缺失时才回退到已绑定的 CAS 账号提示。
 */
internal fun zfAccountOwner(info: AuthAccountInfo): String? {
    if (!info.zfConnected) return null
    val account = info.zfAccountHint?.trim()?.takeIf { it.isNotEmpty() }
        ?: info.casAccountHint?.trim()?.takeIf { it.isNotEmpty() }
        ?: return null
    val digest = MessageDigest.getInstance("SHA-256").digest(account.lowercase().toByteArray(Charsets.UTF_8))
    val hex = "0123456789abcdef"
    return buildString(digest.size * 2) {
        digest.forEach { byte ->
            val value = byte.toInt() and 0xff
            append(hex[value ushr 4])
            append(hex[value and 0x0f])
        }
    }
}

internal fun ownerScopedKey(baseKey: String, owner: String): String = "$baseKey#$owner"
