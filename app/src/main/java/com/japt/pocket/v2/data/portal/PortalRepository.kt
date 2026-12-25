package com.japt.pocket.v2.data.portal

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.domain.auth.AuthKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

private data class PreviousRead<T>(
    val snapshot: CachedSnapshot<T>?,
    /** 本进程内已经在本账号代次成功读取过个人资料，缓存与当前账号代次的绑定可信。 */
    val sameEpochTrusted: Boolean,
)

@Singleton
class PortalRepository @Inject constructor(
    private val client: PortalClient,
    private val cacheStore: EncryptedCacheStore,
    private val auth: AuthSessionController,
) {
    private val stateLock = Any()
    private val commitMutex = Mutex()
    private val requestGate = PortalRequestGate()

    /** 本进程最后一次绑定到门户缓存的 CAS 账号代次。 */
    private var knownEpoch: Long? = null

    /** 在本进程内成功读到新鲜个人资料的 (账号代次, 学号)；换号即清空。 */
    private var verifiedProfile: Pair<Long, String>? = null

    fun observeOverview(): Flow<CachedSnapshot<PortalOverviewSnapshot>?> =
        observeScoped(KEY_OVERVIEW, PortalOverviewSnapshot.serializer())

    fun observeCampusCard(): Flow<CachedSnapshot<CampusCardSnapshot>?> =
        observeScoped(KEY_CARD, CampusCardSnapshot.serializer())

    fun resetSession() = client.resetSession()

    /**
     * 观察流按 CAS 账号代次与登录账号标识双重隔离：账号代次变化后只接受该时刻之后写入的缓存；
     * 冷启动则核对快照写入时记录的账号标识。旧账号的持久化快照即使尚未被清理，也不会被新账号页面观察到。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> observeScoped(key: String, serializer: KSerializer<T>): Flow<CachedSnapshot<T>?> =
        combine(
            auth.casAccountEpoch,
            auth.accountInfo
                .map { it.initialized to it.casAccountHint?.trim().orEmpty() }
                .distinctUntilChanged(),
        ) { epoch, (initialized, ownerKey) -> Triple(epoch, initialized, ownerKey) }
            .scan<Triple<Long, Boolean, String>, PortalCacheScope?>(null) { previous, (epoch, initialized, ownerKey) ->
                PortalCachePolicy.nextScope(
                    previous = previous,
                    epoch = epoch,
                    initialized = initialized,
                    ownerKey = ownerKey,
                    now = System.currentTimeMillis(),
                )
            }
            .distinctUntilChanged()
            .flatMapLatest { scope ->
                if (scope == null) {
                    flowOf(null)
                } else {
                    combine(
                        cacheStore.observe(key, serializer),
                        cacheStore.observe(KEY_CACHE_OWNER, String.serializer()),
                    ) { snapshot, owner ->
                        snapshot?.takeIf {
                            PortalCachePolicy.allows(scope, it.updatedAtMillis, owner?.value)
                        }
                    }
                }
            }

    private fun sameEpoch(epoch: Long): Boolean =
        PortalOverviewPolicy.isSameAccountEpoch(epoch, auth.currentCasAccountEpoch())

    private fun portalOwnerKey(): String =
        auth.accountInfo.value.casAccountHint?.trim().orEmpty()

    /**
     * 绑定当前账号代次；若发现进程内发生过退出/换号，立即清掉旧账号的概览与一卡通缓存。
     * 返回本进程是否已经有当前代次的新鲜个人资料作为可信绑定。
     */
    private suspend fun bindEpoch(epoch: Long): Boolean {
        var clearOldAccountCache = false
        synchronized(stateLock) {
            if (!sameEpoch(epoch)) portalAccountChanged()
            val known = knownEpoch
            when {
                known == null -> knownEpoch = epoch
                known != epoch -> {
                    knownEpoch = epoch
                    verifiedProfile = null
                    clearOldAccountCache = true
                }
            }
        }
        if (clearOldAccountCache) {
            if (!sameEpoch(epoch)) portalAccountChanged()
            cacheStore.clearKey(KEY_OVERVIEW)
            cacheStore.clearKey(KEY_CARD)
            cacheStore.clearKey(KEY_CACHE_OWNER)
            if (!sameEpoch(epoch)) portalAccountChanged()
        }
        return synchronized(stateLock) { verifiedProfile?.first == epoch }
    }

    private fun markProfileVerified(epoch: Long, userId: String) {
        synchronized(stateLock) {
            if (knownEpoch == epoch && sameEpoch(epoch)) {
                verifiedProfile = epoch to userId
            }
        }
    }

    private suspend fun <T> readPrevious(
        key: String,
        serializer: KSerializer<T>,
        epoch: Long,
    ): PreviousRead<T> {
        val sameEpochTrusted = bindEpoch(epoch)
        val cached = cacheStore.get(key, serializer)
        if (!sameEpoch(epoch)) portalAccountChanged()
        return PreviousRead(cached, sameEpochTrusted)
    }

    /** 仅在库中仍是本次写入的那一份（值与时间戳都一致）时才回滚，绝不误删新账号随后写入的数据。 */
    private suspend fun <T> rollbackIfOwn(
        key: String,
        serializer: KSerializer<T>,
        writtenValue: T,
        writtenAt: Long,
    ) = withContext(NonCancellable) {
        val current = runCatching { cacheStore.get(key, serializer) }.getOrNull() ?: return@withContext
        if (current.updatedAtMillis == writtenAt && current.value == writtenValue) {
            runCatching { cacheStore.clearKey(key) }
        }
    }

    /**
     * 并发拉取智慧门户 9 路校园速览数据；各源独立容错，仅覆盖本次成功返回的字段。
     *
     * 会话安全：
     * - 发起网络前记录 CAS 账号代次与同账号请求序号；返回、合并、落盘前都必须仍属于同一代次，
     *   退出/换号后的旧响应直接按取消丢弃，绝不写回 KEY_OVERVIEW/KEY_CARD，也不返回给调用方；
     * - 同账号并发刷新时较早请求的迟到响应不得覆盖较新请求；
     * - 旧快照只允许在同一账号可信时作为失败字段的回填，冷启动通过学号与新鲜资料交叉核对。
     *
     * 新鲜度语义：只有全部来源本次都成功（含服务端明确的空列表）才整份落盘并推进 updatedAt；
     * 部分失败只在本进程返回“新鲜字段 + 上一份可信旧字段”，报告标记 stale/partial 且保留旧时间戳；
     * 全部失败保留上一份可信旧快照并标记 stale，不把旧数据重新写成“刚刚更新”。
     */
    suspend fun refreshOverview(onlySources: Set<String>? = null): PortalRefreshReport = coroutineScope {
        val epoch = auth.currentCasAccountEpoch()
        val ticket = synchronized(stateLock) { requestGate.startOverview() }
        val previousRead = readPrevious(KEY_OVERVIEW, PortalOverviewSnapshot.serializer(), epoch)
        val cachedPrevious = previousRead.snapshot
        val targetFilter = onlySources?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()?.takeIf { it.isNotEmpty() }
        fun shouldFetch(label: String): Boolean = targetFilter == null || label in targetFilter

        val profileSource = if (shouldFetch("个人资料")) {
            fetch(
                label = "个人资料",
                call = { client.get("api/uppschedule/schedule/global/getDefaultSetting") },
                parse = PortalOverviewParser::profile,
            )
        } else {
            PortalSource.Ready(cachedPrevious?.value?.profile)
        }
        if (!sameEpoch(epoch)) portalAccountChanged()
        val freshProfile = (profileSource as? PortalSource.Ready)?.value
        if (freshProfile != null && shouldFetch("个人资料")) markProfileVerified(epoch, freshProfile.userId)

        val previousTrusted = targetFilter != null || PortalOverviewPolicy.canReusePrevious(
            sameEpochTrusted = previousRead.sameEpochTrusted,
            hasFreshProfile = freshProfile != null,
            previousProfileUserId = cachedPrevious?.value?.profile?.userId,
            freshProfileUserId = freshProfile?.userId,
        )
        val previous = if (previousTrusted) cachedPrevious?.value ?: PortalOverviewSnapshot() else PortalOverviewSnapshot()
        val previousUpdatedAt = if (previousTrusted) cachedPrevious?.updatedAtMillis ?: 0L else 0L
        val userId = PortalOverviewPolicy.resolveQueryUserId(
            freshProfileUserId = freshProfile?.userId,
            previousProfileUserId = previous.profile?.userId,
            previousTrusted = previousTrusted,
        )
        val today = LocalDate.now().toString()
        val gate = Semaphore(MAX_CONCURRENT_REQUESTS)

        val todoTask = async {
            if (!shouldFetch("待办")) {
                PortalSource.Ready(previous.todo)
            } else {
                gate.withPermit {
                    fetch(
                        label = "待办",
                        call = { client.get("api/uppexcard/ext/myPending/getData", mapOf("flowOrWork" to "flow")) },
                        parse = PortalOverviewParser::todo,
                    )
                }
            }
        }
        val scheduleTask = async {
            if (!shouldFetch("今日日程")) {
                PortalSource.Ready(previous.schedule)
            } else {
                gate.withPermit {
                    fetch(
                        label = "今日日程",
                        call = {
                            client.get(
                                "api/uppschedule/schedule",
                                mapOf("date" to today, "pageNum" to "1", "pageSize" to "0"),
                            )
                        },
                        parse = PortalOverviewParser::schedule,
                    )
                }
            }
        }
        val weatherTask = async {
            if (!shouldFetch("天气")) {
                PortalSource.Ready(previous.weather)
            } else {
                gate.withPermit {
                    fetch(
                        label = "天气",
                        call = {
                            client.get(
                                "api/uppexcard/ext/weatherCenter/getData",
                                mapOf("city" to SchoolConfig.PORTAL_WEATHER_CITY),
                            )
                        },
                        parse = PortalOverviewParser::weather,
                    )
                }
            }
        }
        val academicTask = async {
            if (!shouldFetch("教学周")) {
                PortalSource.Ready(previous.academicCalendar)
            } else {
                gate.withPermit {
                    val primary = fetch(
                        label = "教学周",
                        call = {
                            client.get(
                                "api/uppcard/kbsz/queryAWeekSchedule",
                                mapOf("cardId" to SchoolConfig.PORTAL_TIMETABLE_CARD_ID, "results" to ""),
                            )
                        },
                        parse = PortalOverviewParser::academicCalendar,
                    )
                    if (primary is PortalSource.Ready) {
                        primary
                    } else {
                        fetch(
                            label = "教学周",
                            call = { client.get("api/upp/config/querySemesterInfo", mapOf("1" to "1")) },
                            parse = PortalOverviewParser::academicCalendar,
                            retryOnce = false,
                        )
                    }
                }
            }
        }
        val borrowedTask = async {
            if (!shouldFetch("在借图书")) {
                PortalSource.Ready(previous.borrowedBooks)
            } else if (userId.isBlank()) {
                PortalSource.Failed("需先读取用户信息")
            } else {
                gate.withPermit {
                    fetch(
                        label = "在借图书",
                        call = { client.get("api/uppexcard/ext/dynamicData/TSG/TSJYTJ", mapOf("loginUserId" to userId)) },
                        parse = PortalOverviewParser::borrowedBooks,
                    )
                }
            }
        }
        val balanceTask = async {
            if (!shouldFetch("一卡通")) {
                PortalSource.Ready(previous.cardBalance)
            } else if (userId.isBlank()) {
                PortalSource.Failed("需先读取用户信息")
            } else {
                gate.withPermit {
                    fetch(
                        label = "一卡通",
                        call = { client.get("api/uppexcard/ext/dynamicData/YKT/YKTYE", mapOf("loginUserId" to userId)) },
                        parse = PortalOverviewParser::cardBalance,
                    )
                }
            }
        }
        val mailTask = async {
            if (!shouldFetch("未读邮件")) {
                PortalSource.Ready(previous.mail)
            } else {
                gate.withPermit {
                    fetch(
                        label = "未读邮件",
                        call = { client.get("api/uppexcard/ext/getMailInfo/getData") },
                        parse = PortalOverviewParser::mail,
                    )
                }
            }
        }
        val noticeTasks = NOTICE_COLUMNS.map { col ->
            col to async {
                if (!shouldFetch(col.label)) {
                    PortalSource.Ready(previous.notices.orEmpty().filter { it.column == col.label })
                } else {
                    gate.withPermit {
                        fetch(
                            label = col.label,
                            call = {
                                client.get(
                                    "api/uppinfo/infoCenter/querySimpleInfoCenter",
                                    mapOf(
                                        "pageNum" to "1",
                                        "pageSize" to "5",
                                        "columnIds" to col.id,
                                        "columnType" to "",
                                        "showNewDate" to "0",
                                    ),
                                )
                            },
                            parse = { PortalOverviewParser.notices(it, col.label) },
                        )
                    }
                }
            }
        }

        val todo = todoTask.await()
        val schedule = scheduleTask.await()
        val weather = weatherTask.await()
        val academic = academicTask.await()
        val borrowed = borrowedTask.await()
        val balance = balanceTask.await()
        val mail = mailTask.await()
        val noticeResults = noticeTasks.map { (col, task) -> col to task.await() }

        // 所有网络请求都已返回：合并/写盘前再次核对账号代次，旧账号结果直接按取消丢弃。
        if (!sameEpoch(epoch)) portalAccountChanged()

        val noticeList = noticeResults
            .mapNotNull { (_, res) -> (res as? PortalSource.Ready)?.value }
            .flatten()
            .take(MAX_NOTICES)
            .takeIf { noticeResults.any { (_, res) -> res is PortalSource.Ready } }

        val merged = PortalOverviewSnapshot(
            profile = (profileSource as? PortalSource.Ready)?.value ?: previous.profile,
            todo = (todo as? PortalSource.Ready)?.value ?: previous.todo,
            schedule = (schedule as? PortalSource.Ready)?.value ?: previous.schedule,
            weather = (weather as? PortalSource.Ready)?.value ?: previous.weather,
            notices = noticeList ?: previous.notices,
            borrowedBooks = (borrowed as? PortalSource.Ready)?.value ?: previous.borrowedBooks,
            cardBalance = (balance as? PortalSource.Ready)?.value ?: previous.cardBalance,
            mail = (mail as? PortalSource.Ready)?.value ?: previous.mail,
            academicCalendar = (academic as? PortalSource.Ready)?.value ?: previous.academicCalendar,
        )

        val corePairs: List<Pair<String, PortalSource<*>>> = listOf(
            "个人资料" to profileSource,
            "待办" to todo,
            "今日日程" to schedule,
            "天气" to weather,
            "教学周" to academic,
            "在借图书" to borrowed,
            "一卡通" to balance,
            "未读邮件" to mail,
        )
        val failures = (corePairs.mapNotNull { (label, src) ->
            if (src is PortalSource.Failed) label else null
        } + noticeResults.mapNotNull { (col, src) ->
            if (src is PortalSource.Failed) col.label else null
        }).distinct()
        val succeededCount = corePairs.count { (_, src) -> src is PortalSource.Ready } +
            noticeResults.count { (_, src) -> src is PortalSource.Ready }
        val totalCount = corePairs.size + noticeResults.size
        val requiresLogin = corePairs.any { (_, src) -> src is PortalSource.Failed && src.needsLogin } ||
            noticeResults.any { (_, src) -> src is PortalSource.Failed && src.needsLogin }

        var overviewWritten = false
        var writtenCard: CampusCardSnapshot? = null
        var committedAt = previousUpdatedAt

        val persistAllowed = PortalOverviewPolicy.shouldPersist(
            failures = failures,
            succeededCount = succeededCount,
            totalCount = totalCount,
            requiresLogin = requiresLogin,
        )

        if (persistAllowed) {
            commitMutex.withLock {
                val allowed = synchronized(stateLock) {
                    sameEpoch(epoch) && requestGate.canCommitOverview(ticket)
                }
                if (!sameEpoch(epoch)) portalAccountChanged()
                if (!allowed) portalRefreshSuperseded()
                val now = System.currentTimeMillis()
                cacheStore.put(KEY_OVERVIEW, AuthKind.CAS, merged, PortalOverviewSnapshot.serializer(), now)
                overviewWritten = true
                committedAt = now
                if (!sameEpoch(epoch)) {
                    rollbackIfOwn(KEY_OVERVIEW, PortalOverviewSnapshot.serializer(), merged, now)
                    overviewWritten = false
                    portalAccountChanged()
                }
                try {
                    // 先写快照再写账号标识；观察流只有在两者匹配时才放行，冷启动也能挡住上一账号的旧缓存。
                    cacheStore.put(
                        KEY_CACHE_OWNER,
                        AuthKind.CAS,
                        portalOwnerKey(),
                        String.serializer(),
                        now,
                    )
                    if (merged.cardBalance != null) {
                        val cardAllowed = synchronized(stateLock) {
                            sameEpoch(epoch) && requestGate.canCommitCard(ticket)
                        }
                        if (cardAllowed) {
                            val prevCard = cacheStore.get(KEY_CARD, CampusCardSnapshot.serializer())?.value
                            if (!sameEpoch(epoch)) {
                                rollbackIfOwn(KEY_OVERVIEW, PortalOverviewSnapshot.serializer(), merged, now)
                                overviewWritten = false
                                portalAccountChanged()
                            }
                            val card = CampusCardSnapshot(
                                balance = merged.cardBalance,
                                userName = merged.profile?.displayName ?: prevCard?.userName.orEmpty(),
                                userId = merged.profile?.userId ?: prevCard?.userId.orEmpty(),
                                sections = prevCard?.sections.orEmpty(),
                                source = prevCard?.source?.ifBlank { "YKT/YKTYE" } ?: "YKT/YKTYE",
                                yktBalanceRaw = merged.cardBalance,
                                diagnostic = prevCard?.diagnostic.orEmpty(),
                            )
                            cacheStore.put(KEY_CARD, AuthKind.CAS, card, CampusCardSnapshot.serializer(), now)
                            writtenCard = card
                        }
                    }
                } catch (e: Throwable) {
                    writtenCard?.let { rollbackIfOwn(KEY_CARD, CampusCardSnapshot.serializer(), it, now) }
                    if (overviewWritten) {
                        rollbackIfOwn(KEY_OVERVIEW, PortalOverviewSnapshot.serializer(), merged, now)
                    }
                    throw e
                }
                if (!sameEpoch(epoch)) {
                    writtenCard?.let { rollbackIfOwn(KEY_CARD, CampusCardSnapshot.serializer(), it, now) }
                    if (overviewWritten) {
                        rollbackIfOwn(KEY_OVERVIEW, PortalOverviewSnapshot.serializer(), merged, now)
                    }
                    portalAccountChanged()
                }
            }
        }

        // 落盘锁释放后到真正返回前仍有极窄窗口：再核对一次代次，若已换号则回滚本次写入并丢弃结果。
        if (overviewWritten && !sameEpoch(epoch)) {
            writtenCard?.let { rollbackIfOwn(KEY_CARD, CampusCardSnapshot.serializer(), it, committedAt) }
            rollbackIfOwn(KEY_OVERVIEW, PortalOverviewSnapshot.serializer(), merged, committedAt)
            portalAccountChanged()
        }
        // 部分失败不落盘、无需进提交锁；但若期间已有更新的同账号请求，旧响应同样不得回传给调用方。
        if (!synchronized(stateLock) { requestGate.canCommitOverview(ticket) }) portalRefreshSuperseded()

        PortalOverviewPolicy.buildReport(
            merged = merged,
            previousUpdatedAt = previousUpdatedAt,
            now = committedAt,
            failures = failures,
            requiresLogin = requiresLogin,
            succeededCount = succeededCount,
            totalCount = totalCount,
            persisted = overviewWritten,
        )
    }

    /**
     * 刷新一卡通页：
     * 1. 直连已实测的 `YKT/YKTYE` 余额接口；
     * 2. 同时尝试 `iPass/getIpassDetail/` 专用详情接口；
     * 3. 若专用详情为空，再按 `getPageByUserAndUrl?url=yktxq` 里的卡片 ID 探测门户卡片内容接口；
     * 4. 生成不含令牌与敏感凭据的接口诊断文本，方便辨别「门户原样返回 0」与「读取异常」。
     *
     * 会话安全：与概览共用账号代次和写卡请求序号；换号/退出后旧结果不得写回或返回。
     * 新鲜度：只把本次真正取到的余额/明细写入快照，不再用上一账号或上一份旧值填充后标成最新；
     * 本次没有任何新鲜数据时直接报错并保留原缓存（旧时间戳）。
     */
    suspend fun refreshCampusCard(): CampusCardSnapshot = coroutineScope {
        val epoch = auth.currentCasAccountEpoch()
        val ticket = synchronized(stateLock) { requestGate.startCardRefresh() }
        val previousRead = readPrevious(KEY_CARD, CampusCardSnapshot.serializer(), epoch)
        val cachedPrevious = previousRead.snapshot
        val diagLines = mutableListOf<String>()

        val profileSource = fetch(
            label = "个人资料",
            call = { client.get("api/uppschedule/schedule/global/getDefaultSetting") },
            parse = PortalOverviewParser::profile,
        )
        if (!sameEpoch(epoch)) portalAccountChanged()
        if (profileSource is PortalSource.Failed && profileSource.needsLogin) {
            throw AppError.ReLoginRequired("统一身份认证已失效，请重新登录")
        }
        val freshProfile = (profileSource as? PortalSource.Ready)?.value
        if (freshProfile != null) markProfileVerified(epoch, freshProfile.userId)

        val previousTrusted = PortalOverviewPolicy.canReusePrevious(
            sameEpochTrusted = previousRead.sameEpochTrusted,
            hasFreshProfile = freshProfile != null,
            previousProfileUserId = cachedPrevious?.value?.userId,
            freshProfileUserId = freshProfile?.userId,
        )
        val prevCard = if (previousTrusted) cachedPrevious?.value ?: CampusCardSnapshot() else CampusCardSnapshot()
        val userId = PortalOverviewPolicy.resolveQueryUserId(
            freshProfileUserId = freshProfile?.userId,
            previousProfileUserId = prevCard.userId,
            previousTrusted = previousTrusted,
        )
        diagLines += "用户信息：" + if (userId.isNotBlank()) "已获取（尾号 ${userId.takeLast(4)}）" else "未获取到 userId"

        val yktResult = if (userId.isBlank()) {
            diagLines += "YKT/YKTYE：跳过（缺少 userId）"
            PortalSource.Failed("未能读取用户编号")
        } else {
            try {
                val env = client.get("api/uppexcard/ext/dynamicData/YKT/YKTYE", mapOf("loginUserId" to userId))
                val parsed = if (env.success && env.data != null && env.data !is JsonPrimitive) {
                    PortalOverviewParser.cardBalance(env.data)
                } else {
                    null
                }
                diagLines += buildString {
                    append("GET YKT/YKTYE -> HTTP ${env.httpCode} meta=${env.statusCode} success=${env.success}")
                    if (parsed != null) {
                        append(" 余额=${"%.2f".format(parsed)}")
                    } else {
                        append(" 未解析出余额")
                        if (env.message.isNotBlank()) append("（${env.message.take(60)}）")
                    }
                }
                when {
                    env.statusCode == PortalClient.RELOGIN_CODE ->
                        PortalSource.Failed("登录状态已失效，请重新登录", needsLogin = true)
                    parsed != null -> PortalSource.Ready(parsed)
                    !env.success -> PortalSource.Failed(env.message.ifBlank { "门户余额接口暂不可用" })
                    else -> PortalSource.Failed("门户 YKT/YKTYE 返回空列表或无余额字段")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                diagLines += "GET YKT/YKTYE -> 异常：${e.toUserMessage()}"
                PortalSource.Failed(e.toUserMessage(), needsLogin = e is AppError.ReLoginRequired)
            }
        }
        if (yktResult is PortalSource.Failed && yktResult.needsLogin) {
            if (!sameEpoch(epoch)) portalAccountChanged()
            throw AppError.ReLoginRequired("统一身份认证已失效，请重新登录")
        }

        var detailSourceName = ""
        var detailSections = emptyList<CardSection>()

        runCatching {
            val env = client.get("api/uppexcard/iPass/getIpassDetail/")
            val secs = if (env.success && env.statusCode != PortalClient.RELOGIN_CODE && env.data != null && env.data !is JsonPrimitive) {
                PortalOverviewParser.genericCardSections(env.data)
            } else {
                emptyList()
            }
            diagLines += "GET iPass/getIpassDetail/ -> HTTP ${env.httpCode} meta=${env.statusCode} 段落=${secs.size}"
            if (secs.isNotEmpty()) {
                detailSections = secs
                detailSourceName = "iPass/getIpassDetail"
            }
        }.onFailure { e ->
            if (e is CancellationException) throw e
            diagLines += "GET iPass/getIpassDetail/ -> 异常：${e.toUserMessage()}"
        }

        if (detailSections.isEmpty()) {
            runCatching {
                val pageEnv = client.get("api/upp/pages/getPageByUserAndUrl", mapOf("url" to "yktxq"))
                val refs = if (pageEnv.success && pageEnv.data != null && pageEnv.data !is JsonPrimitive) {
                    PortalOverviewParser.extractYktxqCardRefs(pageEnv.data)
                } else {
                    emptyList()
                }
                diagLines += "GET getPageByUserAndUrl?url=yktxq -> HTTP ${pageEnv.httpCode} 卡片数=${refs.size}"

                val candidates = buildList {
                    refs.take(2).forEach { (areaKey, cardId) ->
                        if (areaKey.isNotBlank()) add(false to "api/upp/contentDisplay/queryAppointCard/$areaKey")
                        if (cardId.isNotBlank() && cardId != areaKey) add(false to "api/upp/contentDisplay/queryAppointCard/$cardId")
                        if (cardId.isNotBlank()) add(true to "api/upp/cardFrontlist/getCard/$cardId")
                    }
                }.take(4)

                var consecutiveRelogin = 0
                for ((isPost, path) in candidates) {
                    // getCard 虽以 POST 发送，但语义是只读查询，允许按幂等查询策略重试。
                    val env = if (isPost) client.postQuery(path) else client.get(path)
                    val relogin = env.statusCode == PortalClient.RELOGIN_CODE
                    val secs = if (!relogin && env.success && env.data != null && env.data !is JsonPrimitive) {
                        PortalOverviewParser.genericCardSections(env.data)
                    } else {
                        emptyList()
                    }
                    diagLines += "${if (isPost) "POST" else "GET"} ${path.substringAfter("api/upp/")} -> HTTP ${env.httpCode} meta=${env.statusCode} 段落=${secs.size}"
                    if (secs.isNotEmpty()) {
                        detailSections = secs
                        detailSourceName = path.substringAfter("api/upp/")
                        break
                    }
                    consecutiveRelogin = if (relogin) consecutiveRelogin + 1 else 0
                    if (consecutiveRelogin >= 2) break
                }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                diagLines += "yktxq 卡片探测异常：${e.toUserMessage()}"
            }
        }

        if (!sameEpoch(epoch)) portalAccountChanged()

        val yktBalance = (yktResult as? PortalSource.Ready)?.value
        val detailBalance = PortalOverviewParser.extractBalanceFromSections(detailSections)
        val hasFreshCardData = yktBalance != null || detailBalance != null || detailSections.isNotEmpty()
        if (!hasFreshCardData) {
            // 没有任何本次新鲜数据：不写缓存、不把旧余额重新标成最新，让页面显式看到失败。
            val message = (yktResult as? PortalSource.Failed)?.message ?: "未能读取一卡通数据"
            throw AppError.Server(0, message)
        }
        val effectiveBalance = when {
            yktBalance != null && yktBalance > 0.0 -> yktBalance
            detailBalance != null && detailBalance > 0.0 -> detailBalance
            yktBalance != null -> yktBalance
            else -> detailBalance
        }
        val source = when {
            detailBalance != null && detailBalance > 0.0 && (yktBalance == null || yktBalance == 0.0) ->
                detailSourceName.ifBlank { "门户明细" }
            yktBalance != null -> "YKT/YKTYE"
            detailSourceName.isNotBlank() -> detailSourceName
            detailSections.isNotEmpty() -> "门户明细"
            else -> ""
        }

        val updated = CampusCardSnapshot(
            balance = effectiveBalance,
            userName = freshProfile?.displayName ?: prevCard.userName,
            userId = userId,
            sections = detailSections,
            source = source,
            yktBalanceRaw = yktBalance,
            diagnostic = diagLines.joinToString("\n"),
        )

        var writtenAt = 0L
        var written = false
        commitMutex.withLock {
            val allowed = synchronized(stateLock) {
                sameEpoch(epoch) && requestGate.canCommitCard(ticket)
            }
            if (!sameEpoch(epoch)) portalAccountChanged()
            if (!allowed) portalRefreshSuperseded()
            val now = System.currentTimeMillis()
            cacheStore.put(KEY_CARD, AuthKind.CAS, updated, CampusCardSnapshot.serializer(), now)
            written = true
            writtenAt = now
            try {
                cacheStore.put(
                    KEY_CACHE_OWNER,
                    AuthKind.CAS,
                    portalOwnerKey(),
                    String.serializer(),
                    now,
                )
            } catch (e: Throwable) {
                rollbackIfOwn(KEY_CARD, CampusCardSnapshot.serializer(), updated, now)
                written = false
                throw e
            }
            if (!sameEpoch(epoch)) {
                rollbackIfOwn(KEY_CARD, CampusCardSnapshot.serializer(), updated, now)
                written = false
                portalAccountChanged()
            }
        }
        if (written && !sameEpoch(epoch)) {
            rollbackIfOwn(KEY_CARD, CampusCardSnapshot.serializer(), updated, writtenAt)
            portalAccountChanged()
        }
        updated
    }

    private suspend fun <T> fetch(
        label: String,
        call: suspend () -> PortalClient.Envelope,
        parse: (JsonElement) -> T?,
        retryOnce: Boolean = true,
    ): PortalSource<T> {
        val first = fetchOnce(label, call, parse)
        if (!retryOnce || first !is PortalSource.Failed || first.needsLogin) return first
        delay(SILENT_RETRY_DELAY_MS)
        return fetchOnce(label, call, parse)
    }

    private suspend fun <T> fetchOnce(
        label: String,
        call: suspend () -> PortalClient.Envelope,
        parse: (JsonElement) -> T?,
    ): PortalSource<T> = try {
        val env = call()
        when {
            env.statusCode == PortalClient.RELOGIN_CODE ->
                PortalSource.Failed("登录状态已失效，请重新登录", needsLogin = true)
            !env.success ->
                PortalSource.Failed(env.message.ifBlank { "${label}暂时不可用" })
            env.data == null || env.data is JsonPrimitive ->
                PortalSource.Failed("门户未返回${label}数据")
            else ->
                parse(env.data)?.let { PortalSource.Ready(it) }
                    ?: PortalSource.Failed("${label}数据格式有变化")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        PortalSource.Failed(
            message = e.toUserMessage(),
            needsLogin = e is AppError.ReLoginRequired,
        )
    }

    private data class NoticeColumn(val label: String, val id: String)

    companion object {
        const val KEY_OVERVIEW = "portal_overview_v2"
        const val KEY_CARD = "campus_card_v2"
        private const val KEY_CACHE_OWNER = "portal_cache_owner_v1"
        private const val MAX_NOTICES = 8
        private const val MAX_CONCURRENT_REQUESTS = 3
        private const val SILENT_RETRY_DELAY_MS = 700L
        private val NOTICE_COLUMNS = listOf(
            NoticeColumn("学院要闻", "6b45e9f0358a4580867035e706d9d214"),
            NoticeColumn("团学动态", "0698dc4177694d29a4f11c21d3b1a011"),
            NoticeColumn("学工动态", "bcfb79ee0751402aabacb2d4a74c98f8"),
        )
    }
}
