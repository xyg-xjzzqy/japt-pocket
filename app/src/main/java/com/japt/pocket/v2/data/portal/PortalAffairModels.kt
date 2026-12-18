package com.japt.pocket.v2.data.portal

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.json.JsonTree
import com.japt.pocket.v2.core.json.JsonTree.hasAny
import com.japt.pocket.v2.core.json.JsonTree.textOf
import com.japt.pocket.v2.data.bpm.BpmClient
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.domain.auth.AuthKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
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
    private val ID_KEYS = arrayOf("orunId", "docUnid", "instanceId", "taskId", "id", "runId", "processInstanceId")
    private val STATUS_KEYS = arrayOf("statusName", "stateName", "status", "flowStatus", "wfStatus", "state")
    private val NODE_KEYS = arrayOf("currentNodeName", "nodeName", "stepName", "taskNodeName", "activityName")
    private val HANDLER_KEYS = arrayOf("currentUserName", "handlerName", "assigneeName", "nextUserName", "dealer", "creatorName", "applyUserName")
    private val TIME_KEYS = arrayOf("applyTime", "createTime", "startTime", "updateTime", "finishTime", "submitTime", "time", "date")
    private val CAT_KEYS = arrayOf("affairTypeName", "typeName", "appName", "categoryName", "deptName", "sourceName")

    fun parseItems(data: JsonElement?, tab: AffairTab): List<PortalAffairItem> {
        if (data == null) return emptyList()
        val rows = JsonTree.pickRows(data) { obj -> obj.hasAny(*TITLE_KEYS) }
        val seen = linkedSetOf<String>()
        return rows.mapNotNull { obj ->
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
    }

    fun parseFlowRecord(data: JsonElement?): List<PortalFlowStep> {
        if (data == null) return emptyList()
        val rows = JsonTree.pickRows(data) { obj ->
            obj.hasAny("nodeName", "stepName", "taskName", "activityName", "currentNodeName", "operatorName", "userName", "handlerName")
        }
        return rows.mapNotNull { obj ->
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
) {
    fun observe(tab: AffairTab): Flow<CachedSnapshot<PortalAffairSnapshot>?> =
        cacheStore.observe(cacheKey(tab), PortalAffairSnapshot.serializer())

    suspend fun refresh(tab: AffairTab): List<PortalAffairItem> {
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
        val params = mapOf("pageNum" to "1", "pageSize" to "30")
        var lastRelogin = false
        var best = emptyList<PortalAffairItem>()

        for (ep in endpoints) {
            val env = try {
                val g = portalClient.get(ep, params)
                if (g.httpCode == 405 || (!g.success && g.data == null)) {
                    runCatching { portalClient.post(ep, """{"pageNum":1,"pageSize":30}""") }.getOrDefault(g)
                } else {
                    g
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                throw e
            } catch (_: Throwable) {
                continue
            }
            if (env.statusCode == PortalClient.RELOGIN_CODE) {
                lastRelogin = true
                continue
            }
            if (env.success && env.data != null) {
                val parsed = PortalAffairParser.parseItems(env.data, tab)
                if (parsed.isNotEmpty()) {
                    best = parsed
                    break
                }
            }
        }
        // 双源兜底：若智慧门户事务中心未返回列表，自动探测事务中心 BPM 原生任务接口
        if (best.isEmpty()) {
            val bpmData = runCatching { bpmClient.fetchTasksJson(tab.name) }.getOrNull()
            if (bpmData != null) {
                best = PortalAffairParser.parseItems(bpmData, tab)
            }
        }
        if (best.isEmpty() && lastRelogin) {
            throw AppError.ReLoginRequired("统一身份认证已失效，请重新连接校园账号")
        }
        cacheStore.put(cacheKey(tab), AuthKind.CAS, PortalAffairSnapshot(best), PortalAffairSnapshot.serializer())
        return best
    }

    suspend fun fetchFlowRecord(item: PortalAffairItem): List<PortalFlowStep> {
        val id = item.orunId.ifBlank { item.id }
        if (id.isBlank()) return emptyList()
        val params = buildMap {
            put("orunId", id)
            put("docUnid", id)
            if (item.processId.isNotBlank()) put("processId", item.processId)
        }
        val endpoints = listOf(
            "api/uppcard/affairCenter/queryFlowRecord",
            "api/uppflow/process/queryFlowRecord",
        )
        for (ep in endpoints) {
            val env = runCatching { portalClient.get(ep, params) }.getOrNull() ?: continue
            if (env.success && env.data != null) {
                val steps = PortalAffairParser.parseFlowRecord(env.data)
                if (steps.isNotEmpty()) return steps
            }
        }
        val bpmHist = runCatching { bpmClient.fetchFlowHistoryJson(id, item.processId) }.getOrNull()
        if (bpmHist != null) {
            val steps = PortalAffairParser.parseFlowRecord(bpmHist)
            if (steps.isNotEmpty()) return steps
        }
        return emptyList()
    }

    private fun cacheKey(tab: AffairTab) = "portal_affairs_${tab.name.lowercase()}"
}
