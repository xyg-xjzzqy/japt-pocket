package com.japt.pocket.v2.data.portal

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.json.JsonTree
import com.japt.pocket.v2.core.json.JsonTree.hasAny
import com.japt.pocket.v2.core.json.JsonTree.textOf
import com.japt.pocket.v2.data.bpm.BpmClient
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.domain.auth.AuthKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
enum class AffairTab(val label: String) {
    APPLY("我的申请"),
    TODO("待我办理"),
    DONE("已办结"),
}

@Serializable
data class PortalAffairItem(
    val id: String,
    val orunId: String = "",
    val processId: String = "",
    val title: String,
    val category: String = "",
    val status: String = "",
    val currentNode: String = "",
    val handler: String = "",
    val timeText: String = "",
    val tab: AffairTab = AffairTab.APPLY,
)

@Serializable
data class PortalFlowStep(
    val nodeName: String,
    val operator: String = "",
    val action: String = "",
    val timeText: String = "",
    val comment: String = "",
)

@Serializable
data class PortalAffairSnapshot(
    val items: List<PortalAffairItem> = emptyList(),
)

/**
 * 解析智慧门户 `api/uppcard/affairCenter/queryApplyItems` / `queryTodoItems` / `queryDoneItems`
 * 以及 `queryFlowRecord` 返回的真实审批事项与流转轨迹。
 */
object PortalAffairParser {

    private val TITLE_KEYS = arrayOf(
        "title", "subject", "affairName", "processName", "flowName", "taskName", "workName", "name",
    )
    private val ID_KEYS = arrayOf("orunId", "docUnid", "docunId", "instanceId", "taskId", "id", "runId", "processInstanceId")
    private val STATUS_KEYS = arrayOf("statusName", "stateName", "status", "flowStatus", "wfStatus", "state")
    private val NODE_KEYS = arrayOf("currentNodeName", "nodeName", "stepName", "taskNodeName", "activityName")
    private val HANDLER_KEYS = arrayOf("currentUserName", "handlerName", "assigneeName", "nextUserName", "dealer", "creatorName", "applyUserName", "applyUser")
    private val TIME_KEYS = arrayOf("arriveTime", "applyTime", "createTime", "startTime", "updateTime", "finishTime", "submitTime", "time", "date")
    private val CAT_KEYS = arrayOf("affairTypeName", "typeName", "appName", "categoryName", "deptName", "sourceName", "processName")

    fun parseItems(data: JsonElement?, tab: AffairTab): List<PortalAffairItem> {
        return parseItemsStrict(data, tab).orEmpty()
    }

    /**
     * 严格解析：非空行里没有任何可识别审批项时返回 null，而不是伪装成“0 条”。
     * 只有明确的空数组或带分页信息的零条结果才返回空列表。
     */
    fun parseItemsStrict(data: JsonElement?, tab: AffairTab): List<PortalAffairItem>? {
        if (data == null) return null
        val rows = JsonTree.pickRows(data) { obj -> obj.hasAny(*TITLE_KEYS) }
        val hasAnyRows = JsonTree.pickRows(data) { true }.isNotEmpty()
        val seen = linkedSetOf<String>()
        val parsed = rows.mapNotNull { obj ->
            val title = obj.textOf(*TITLE_KEYS)?.trim().orEmpty()
            if (title.isBlank()) return@mapNotNull null
            val orunId = obj.textOf("orunId", "docUnid", "instanceId", "runId").orEmpty()
            val id = obj.textOf(*ID_KEYS).orEmpty().ifBlank { "${tab.name}_${title.hashCode()}" }
            if (!seen.add("$id|$title")) return@mapNotNull null
            PortalAffairItem(
                id = id,
                orunId = orunId,
                processId = obj.textOf("processId", "wfProcessId", "flowId").orEmpty(),
                title = title,
                category = obj.textOf(*CAT_KEYS).orEmpty(),
                status = normalizeStatus(obj.textOf(*STATUS_KEYS).orEmpty(), tab),
                currentNode = obj.textOf(*NODE_KEYS).orEmpty(),
                handler = obj.textOf(*HANDLER_KEYS).orEmpty(),
                timeText = obj.textOf(*TIME_KEYS).orEmpty().take(19),
                tab = tab,
            )
        }
        if (parsed.isNotEmpty()) return parsed
        if (hasAnyRows) return null
        return if (isEmptyCollection(data)) emptyList() else null
    }

    fun parseFlowRecord(data: JsonElement?): List<PortalFlowStep> {
        return parseFlowRecordStrict(data).orEmpty()
    }

    fun parseFlowRecordStrict(data: JsonElement?): List<PortalFlowStep>? {
        if (data == null) return null
        val rows = JsonTree.pickRows(data) { obj ->
            obj.hasAny("nodeName", "stepName", "taskName", "activityName", "currentNodeName", "operatorName", "userName", "handlerName")
        }
        val hasAnyRows = JsonTree.pickRows(data) { true }.isNotEmpty()
        val parsed = rows.mapNotNull { obj ->
            val node = obj.textOf("nodeName", "stepName", "taskName", "activityName", "currentNodeName").orEmpty()
            val operator = obj.textOf("operatorName", "userName", "handlerName", "assigneeName", "approver", "dealUserName").orEmpty()
            if (node.isBlank() && operator.isBlank()) return@mapNotNull null
            PortalFlowStep(
                nodeName = node.ifBlank { "流程环节" },
                operator = operator,
                action = obj.textOf("actionName", "dealResult", "result", "statusName", "stateName", "operation").orEmpty(),
                timeText = obj.textOf("dealTime", "endTime", "finishTime", "createTime", "operateTime", "time").orEmpty().take(19),
                comment = obj.textOf("remark", "opinion", "comment", "approveOpinion", "dealOpinion").orEmpty(),
            )
        }
        if (parsed.isNotEmpty()) return parsed
        if (hasAnyRows) return null
        return if (isEmptyCollection(data)) emptyList() else null
    }

    /** 识别网关把业务失败包在 HTTP/meta 成功外层的情况。 */
    fun isBusinessFailure(data: JsonElement?): Boolean {
        val obj = data as? JsonObject ?: return false
        fun badFlag(v: JsonElement?): Boolean {
            val t = (v as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() ?: return false
            return t == "false" || t == "0"
        }
        if (obj.containsKey("success") && badFlag(obj["success"])) return true
        val meta = obj["meta"] as? JsonObject
        if (meta != null && meta.containsKey("success") && badFlag(meta["success"])) return true
        val code = (obj["code"] ?: obj["statusCode"] ?: meta?.get("code") ?: meta?.get("statusCode")) as? JsonPrimitive
        if (code != null) {
            val text = code.contentOrNull?.trim().orEmpty()
            val n = text.toIntOrNull()
            if (n == null && text.isNotEmpty()) return true
            if (n != null && n != 0 && n != 200) return true
        }
        return false
    }

    private fun isEmptyCollection(node: JsonElement): Boolean = when (node) {
        is JsonArray -> node.isEmpty() || node.any { isEmptyCollection(it) }
        is JsonObject -> node.values.any { isEmptyCollection(it) } || declaresZeroTotal(node)
        else -> false
    }

    private fun declaresZeroTotal(obj: JsonObject): Boolean {
        val totalKeys = listOf("total", "realTotal", "count")
        val present = totalKeys.mapNotNull { k -> obj[k] as? JsonPrimitive }
        if (present.isEmpty()) return false
        return present.all { it.contentOrNull?.trim()?.toIntOrNull() == 0 }
    }

    private fun normalizeStatus(raw: String, tab: AffairTab): String {
        val t = raw.trim()
        if (t.isEmpty()) {
            return when (tab) {
                AffairTab.APPLY -> "办理中"
                AffairTab.TODO -> "待办理"
                AffairTab.DONE -> "已办结"
            }
        }
        return when (t.lowercase()) {
            "1", "running", "doing", "in_progress" -> "审批中"
            "2", "done", "finished", "completed", "end" -> "已办结"
            "3", "rejected", "back", "returned" -> "已退回"
            "4", "cancelled", "withdrawn", "revoke" -> "已撤回"
            "0", "todo", "pending" -> "待办理"
            else -> t
        }
    }
}

@Singleton
class PortalAffairRepository @Inject constructor(
    private val portalClient: PortalClient,
    private val bpmClient: BpmClient,
    private val cacheStore: EncryptedCacheStore,
    private val auth: AuthSessionController,
) {
    // 事务缓存没有额外的账号字段，且 EncryptedCacheStore.put 会切到 IO 调度器挂起。
    // 串行化提交，并在落盘前后都核对发起请求时的 CAS 账号代次；若写盘途中换号，
    // 只回滚本次仍未被覆盖的写入，绝不误删新账号随后落盘的数据。
    private val commitMutex = Mutex()
    private var lastCommitAtMillis = 0L

    private fun sameEpoch(epoch: Long): Boolean =
        PortalOverviewPolicy.isSameAccountEpoch(epoch, auth.currentCasAccountEpoch())

    private fun ensureSameEpoch(epoch: Long) {
        if (!sameEpoch(epoch)) portalAccountChanged()
    }

    fun observe(tab: AffairTab): Flow<CachedSnapshot<PortalAffairSnapshot>?> =
        cacheStore.observe(cacheKey(tab), PortalAffairSnapshot.serializer())

    /**
     * 仅当前账号代次仍有效时写事务缓存。put 返回后若代次已变化，在提交互斥锁内回滚本次写入，
     * 然后按旧请求取消处理。新账号的写入只能等本临界区退出后开始，因此不会被旧回滚误删。
     */
    private suspend fun commitSnapshot(tab: AffairTab, epoch: Long, items: List<PortalAffairItem>) {
        commitMutex.withLock {
            withContext(NonCancellable) {
                ensureSameEpoch(epoch)
                val key = cacheKey(tab)
                val snapshot = PortalAffairSnapshot(items)
                // 同毫秒内的两次写入也必须有不同时间戳，回滚时才能准确识别“本次写入”。
                val writtenAt = maxOf(System.currentTimeMillis(), lastCommitAtMillis + 1L)
                lastCommitAtMillis = writtenAt
                cacheStore.put(key, AuthKind.CAS, snapshot, PortalAffairSnapshot.serializer(), writtenAt)
                if (!sameEpoch(epoch)) {
                    val current = runCatching {
                        cacheStore.get(key, PortalAffairSnapshot.serializer())
                    }.getOrNull()
                    if (current?.updatedAtMillis == writtenAt && current.value == snapshot) {
                        runCatching { cacheStore.clearKey(key) }
                    }
                    portalAccountChanged()
                }
            }
            // 调用方被取消（例如更新的同账号刷新）时不得把旧结果继续交给上层。
            currentCoroutineContext().ensureActive()
        }
    }

    suspend fun refresh(tab: AffairTab): List<PortalAffairItem> {
        val epoch = auth.currentCasAccountEpoch()
        ensureSameEpoch(epoch)
        val endpoints = when (tab) {
            AffairTab.APPLY -> listOf(
                "api/uppcard/affairCenter/queryApplyItems",
                "api/uppcard/affairCenter/queryDoingItems",
                "api/uppflow/process/queryFlowItems",
            )
            AffairTab.TODO -> listOf(
                "api/uppcard/affairCenter/queryTodoItems",
                "api/uppcard/affairCenter/queryReadItems",
            )
            AffairTab.DONE -> listOf(
                "api/uppcard/affairCenter/queryDoneItems",
                "api/uppcard/affairCenter/queryReadedItems",
            )
        }
        var lastError: Throwable? = null
        for (ep in endpoints) {
            for (params in paramVariants(tab)) {
                val env = try {
                    portalClient.get(ep, params)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AppError.ReLoginRequired) {
                    ensureSameEpoch(epoch)
                    throw e
                } catch (e: Throwable) {
                    lastError = e
                    ensureSameEpoch(epoch)
                    continue
                }
                ensureSameEpoch(epoch)
                if (env.statusCode == PortalClient.RELOGIN_CODE) {
                    throw AppError.ReLoginRequired("统一身份认证已失效，请重新连接校园账号")
                }
                if (!env.success || env.data == null) {
                    lastError = AppError.Server(env.httpCode, env.message.ifBlank { "加载事务审批失败" })
                    continue
                }
                if (PortalAffairParser.isBusinessFailure(env.data)) {
                    lastError = AppError.Server(env.httpCode, env.message.ifBlank { "事务审批服务暂时不可用，请稍后重试" })
                    continue
                }
                val parsed = PortalAffairParser.parseItemsStrict(env.data, tab)
                if (parsed != null) {
                    commitSnapshot(tab, epoch, parsed)
                    return parsed
                }
                lastError = AppError.Parse("事务审批返回格式异常")
            }
        }

        // 仅在门户全部失败（不是明确的真实空列表）时，尝试独立的 BPM 原生任务作为只读兜底。
        val bpmData = try {
            bpmClient.fetchTasksJson(tab.name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError.ReLoginRequired) {
            ensureSameEpoch(epoch)
            throw e
        } catch (e: Throwable) {
            lastError = lastError ?: e
            ensureSameEpoch(epoch)
            null
        }
        ensureSameEpoch(epoch)
        if (bpmData != null && !PortalAffairParser.isBusinessFailure(bpmData)) {
            val parsed = PortalAffairParser.parseItemsStrict(bpmData, tab)
            if (!parsed.isNullOrEmpty()) {
                commitSnapshot(tab, epoch, parsed)
                return parsed
            }
        }
        // 全部来源失败：保留旧缓存并向上抛错，不再写入空快照冒充“没有待办”。
        ensureSameEpoch(epoch)
        throw lastError ?: AppError.Server(200, "事务审批服务暂时不可用，请稍后重试")
    }

    suspend fun fetchFlowRecord(item: PortalAffairItem): List<PortalFlowStep> {
        val epoch = auth.currentCasAccountEpoch()
        ensureSameEpoch(epoch)
        val id = item.orunId.ifBlank { item.id }
        if (id.isBlank()) throw AppError.Parse("审批记录标识缺失")
        val params = buildMap {
            put("orunId", id)
            put("docUnid", id)
            if (item.processId.isNotBlank()) put("processId", item.processId)
        }
        val endpoints = listOf(
            "api/uppcard/affairCenter/queryFlowRecord",
            "api/uppflow/process/queryFlowRecord",
        )
        var lastError: Throwable? = null
        for (ep in endpoints) {
            val env = try {
                portalClient.get(ep, params)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                ensureSameEpoch(epoch)
                throw e
            } catch (e: Throwable) {
                lastError = e
                ensureSameEpoch(epoch)
                continue
            }
            ensureSameEpoch(epoch)
            if (env.statusCode == PortalClient.RELOGIN_CODE) {
                throw AppError.ReLoginRequired("统一身份认证已失效，请重新连接校园账号")
            }
            if (!env.success || env.data == null) {
                lastError = AppError.Server(env.httpCode, env.message.ifBlank { "加载审批进度失败" })
                continue
            }
            if (PortalAffairParser.isBusinessFailure(env.data)) {
                lastError = AppError.Server(env.httpCode, env.message.ifBlank { "审批进度服务暂时不可用，请稍后重试" })
                continue
            }
            val steps = PortalAffairParser.parseFlowRecordStrict(env.data)
            if (steps != null) {
                ensureSameEpoch(epoch)
                return steps
            }
            lastError = AppError.Parse("审批进度返回格式异常")
        }
        val bpmHist = try {
            bpmClient.fetchFlowHistoryJson(id, item.processId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError.ReLoginRequired) {
            ensureSameEpoch(epoch)
            throw e
        } catch (e: Throwable) {
            lastError = lastError ?: e
            ensureSameEpoch(epoch)
            null
        }
        ensureSameEpoch(epoch)
        if (bpmHist != null && !PortalAffairParser.isBusinessFailure(bpmHist)) {
            val strict = PortalAffairParser.parseFlowRecordStrict(bpmHist)
            if (strict != null) {
                ensureSameEpoch(epoch)
                return strict
            }
        }
        ensureSameEpoch(epoch)
        throw lastError ?: AppError.Server(200, "审批进度暂时无法获取，请稍后重试")
    }

    private fun paramVariants(tab: AffairTab): List<Map<String, String>> {
        val official = linkedMapOf(
            "groupType" to when (tab) {
                AffairTab.APPLY -> "applyTime"
                AffairTab.TODO -> "arriveTime"
                AffairTab.DONE -> "endTime"
            },
            "emergency" to "",
            "isRead" to "",
            "isUrge" to "",
            "applyStartime" to "",
            "applyEndtime" to "",
            "arriveStartime" to "",
            "arriveEndtime" to "",
            "foldList" to "",
        )
        if (tab != AffairTab.TODO) official["isDone"] = ""
        official["pageSize"] = "30"
        official["pageNum"] = "1"
        val legacy = mapOf("pageNum" to "1", "pageSize" to "30")
        return listOf(official, legacy)
    }

    private fun cacheKey(tab: AffairTab) = "portal_affairs_${tab.name.lowercase()}"
}
