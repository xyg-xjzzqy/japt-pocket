package com.japt.pocket.v2.data.portal

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.domain.auth.AuthKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

data class PortalRefreshReport(
    val snapshot: PortalOverviewSnapshot,
    val updatedAtMillis: Long,
    val failures: List<String>,
    val requiresLogin: Boolean,
    val succeededCount: Int = 0,
)

@Singleton
class PortalRepository @Inject constructor(
    private val client: PortalClient,
    private val cacheStore: EncryptedCacheStore,
) {
    fun observeOverview(): Flow<CachedSnapshot<PortalOverviewSnapshot>?> =
        cacheStore.observe(KEY_OVERVIEW, PortalOverviewSnapshot.serializer())

    fun observeCampusCard(): Flow<CachedSnapshot<CampusCardSnapshot>?> =
        cacheStore.observe(KEY_CARD, CampusCardSnapshot.serializer())

    fun resetSession() = client.resetSession()

    /**
     * 并发拉取智慧门户 9 路校园速览数据；各源独立容错，仅覆盖本次成功返回的字段，
     * 合并后加密落盘，同时同步刷新一卡通余额快照。
     */
    suspend fun refreshOverview(): PortalRefreshReport = coroutineScope {
        val previous = cacheStore.get(KEY_OVERVIEW, PortalOverviewSnapshot.serializer())?.value
            ?: PortalOverviewSnapshot()

        val profileSource = fetch(
            label = "个人资料",
            call = { client.get("api/uppschedule/schedule/global/getDefaultSetting") },
            parse = PortalOverviewParser::profile,
        )
        val userId = (profileSource as? PortalSource.Ready)?.value?.userId
            ?.takeIf { it.isNotBlank() }
            ?: previous.profile?.userId.orEmpty()
        val today = LocalDate.now().toString()
        val gate = Semaphore(MAX_CONCURRENT_REQUESTS)

        val todoTask = async {
            gate.withPermit {
                fetch(
                    label = "待办",
                    call = { client.get("api/uppexcard/ext/myPending/getData", mapOf("flowOrWork" to "flow")) },
                    parse = PortalOverviewParser::todo,
                )
            }
        }
        val scheduleTask = async {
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
        val weatherTask = async {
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
        val academicTask = async {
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
        val borrowedTask = async {
            if (userId.isBlank()) {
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
            if (userId.isBlank()) {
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
            gate.withPermit {
                fetch(
                    label = "未读邮件",
                    call = { client.get("api/uppexcard/ext/getMailInfo/getData") },
                    parse = PortalOverviewParser::mail,
                )
            }
        }
        val noticeTasks = NOTICE_COLUMNS.map { col ->
            col to async {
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

        val todo = todoTask.await()
        val schedule = scheduleTask.await()
        val weather = weatherTask.await()
        val academic = academicTask.await()
        val borrowed = borrowedTask.await()
        val balance = balanceTask.await()
        val mail = mailTask.await()
        val noticeResults = noticeTasks.map { (col, task) -> col to task.await() }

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
        val failures = corePairs.mapNotNull { (label, src) ->
            if (src is PortalSource.Failed) label else null
        } + noticeResults.mapNotNull { (col, src) ->
            if (src is PortalSource.Failed) col.label else null
        }
        val succeededCount = corePairs.count { (_, src) -> src is PortalSource.Ready } +
            noticeResults.count { (_, src) -> src is PortalSource.Ready }
        val requiresLogin = corePairs.any { (_, src) -> src is PortalSource.Failed && src.needsLogin } ||
            noticeResults.any { (_, src) -> src is PortalSource.Failed && src.needsLogin }

        val now = System.currentTimeMillis()
        if (merged.hasAnyData) {
            cacheStore.put(KEY_OVERVIEW, AuthKind.CAS, merged, PortalOverviewSnapshot.serializer(), now)
            if (merged.cardBalance != null) {
                val prevCard = cacheStore.get(KEY_CARD, CampusCardSnapshot.serializer())?.value
                cacheStore.put(
                    KEY_CARD,
                    AuthKind.CAS,
                    CampusCardSnapshot(
                        balance = merged.cardBalance,
                        userName = merged.profile?.displayName ?: prevCard?.userName.orEmpty(),
                        userId = merged.profile?.userId ?: prevCard?.userId.orEmpty(),
                        sections = prevCard?.sections.orEmpty(),
                        source = prevCard?.source?.ifBlank { "YKT/YKTYE" } ?: "YKT/YKTYE",
                        yktBalanceRaw = merged.cardBalance,
                        diagnostic = prevCard?.diagnostic.orEmpty(),
                    ),
                    CampusCardSnapshot.serializer(),
                    now,
                )
            }
        }

        PortalRefreshReport(
            snapshot = merged,
            updatedAtMillis = now,
            failures = failures.distinct(),
            requiresLogin = requiresLogin,
            succeededCount = succeededCount,
        )
    }

    /**
     * 刷新一卡通页：
     * 1. 直连已实测的 `YKT/YKTYE` 余额接口；
     * 2. 同时尝试 `iPass/getIpassDetail/` 专用详情接口；
     * 3. 若专用详情为空，再按 `getPageByUserAndUrl?url=yktxq` 里的卡片 ID 探测门户卡片内容接口；
     * 4. 生成不含令牌与敏感凭据的接口诊断文本，方便辨别「门户原样返回 0」与「读取异常」。
     */
    suspend fun refreshCampusCard(): CampusCardSnapshot = coroutineScope {
        val prevCard = cacheStore.get(KEY_CARD, CampusCardSnapshot.serializer())?.value
            ?: CampusCardSnapshot()
        val diagLines = mutableListOf<String>()

        val profileSource = fetch(
            label = "个人资料",
            call = { client.get("api/uppschedule/schedule/global/getDefaultSetting") },
            parse = PortalOverviewParser::profile,
        )
        if (profileSource is PortalSource.Failed && profileSource.needsLogin) {
            throw AppError.ReLoginRequired("统一身份认证已失效，请重新登录")
        }
        val profile = (profileSource as? PortalSource.Ready)?.value
        val userId = profile?.userId?.takeIf { it.isNotBlank() } ?: prevCard.userId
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
                    val env = if (isPost) client.post(path) else client.get(path)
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

        val yktBalance = (yktResult as? PortalSource.Ready)?.value
        val detailBalance = PortalOverviewParser.extractBalanceFromSections(detailSections)
        val effectiveBalance = when {
            yktBalance != null && yktBalance > 0.0 -> yktBalance
            detailBalance != null && detailBalance > 0.0 -> detailBalance
            yktBalance != null -> yktBalance
            detailBalance != null -> detailBalance
            else -> prevCard.balance
        }
        val source = when {
            detailBalance != null && detailBalance > 0.0 && (yktBalance == null || yktBalance == 0.0) ->
                detailSourceName.ifBlank { "门户明细" }
            yktBalance != null -> "YKT/YKTYE"
            detailSourceName.isNotBlank() -> detailSourceName
            else -> prevCard.source
        }

        val updated = CampusCardSnapshot(
            balance = effectiveBalance,
            userName = profile?.displayName ?: prevCard.userName,
            userId = userId,
            sections = detailSections.ifEmpty { prevCard.sections },
            source = source,
            yktBalanceRaw = yktBalance ?: prevCard.yktBalanceRaw,
            diagnostic = diagLines.joinToString("\n"),
        )
        if (updated.balance == null && updated.sections.isEmpty() && yktResult is PortalSource.Failed) {
            throw AppError.Server(0, yktResult.message)
        }
        cacheStore.put(KEY_CARD, AuthKind.CAS, updated, CampusCardSnapshot.serializer())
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
