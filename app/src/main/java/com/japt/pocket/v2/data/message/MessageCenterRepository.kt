package com.japt.pocket.v2.data.message

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.json.JsonTree
import com.japt.pocket.v2.core.json.JsonTree.hasAny
import com.japt.pocket.v2.core.json.JsonTree.textOf
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.hall.ServiceHallParser
import com.japt.pocket.v2.data.portal.PortalClient
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.domain.auth.AuthKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 智慧门户校内消息（`api/uppmessage/message/...`）与统一待办（`api/uppcard/unifiedtodo/...`）仓库。
 */
@Singleton
class MessageCenterRepository @Inject constructor(
    private val portalClient: PortalClient,
    private val cacheStore: EncryptedCacheStore,
    private val authSession: AuthSessionController,
) {
    private val cacheMutex = Mutex()

    fun observeSnapshot(): Flow<CachedSnapshot<MessageCenterSnapshot>?> =
        cacheStore.observe(CACHE_KEY, MessageCenterSnapshot.serializer())

    suspend fun refresh(): MessageCenterRefreshResult = coroutineScope {
        val epoch = authSession.currentCasAccountEpoch()
        val msgTask = async { captureOutcome { fetchMessages() } }
        val todoTask = async { captureOutcome { fetchUnifiedTodos() } }
        val countTask = async { captureOutcome { fetchAffairCounts() } }
        val messages = msgTask.await()
        val todos = todoTask.await()
        val counts = countTask.await()

        cacheMutex.withLock {
            // get 会切换到 IO 调度器挂起；读缓存前后都核对账号代次，旧账号结果不得写入新账号缓存。
            if (epoch != authSession.currentCasAccountEpoch()) {
                return@withLock MessageCenterRefreshPolicy.merge(null, messages, todos, counts)
                    .copy(snapshot = null)
            }
            val previous = cacheStore.get(CACHE_KEY, MessageCenterSnapshot.serializer())?.value
            if (epoch != authSession.currentCasAccountEpoch()) {
                return@withLock MessageCenterRefreshPolicy.merge(null, messages, todos, counts)
                    .copy(snapshot = null)
            }
            val merged = MessageCenterRefreshPolicy.merge(previous, messages, todos, counts)
            if (merged.snapshot != null) {
                cacheStore.put(CACHE_KEY, AuthKind.CAS, merged.snapshot, MessageCenterSnapshot.serializer())
            }
            merged
        }
    }

    suspend fun fetchMessageDetail(item: PortalMessageItem): PortalMessageItem {
        val epoch = authSession.currentCasAccountEpoch()
        val env = portalClient.get("api/uppmessage/message/queryMessageDetail/${item.id}")
        if (env.statusCode == PortalClient.RELOGIN_CODE) {
            throw AppError.ReLoginRequired("统一身份认证已失效，请重新连接校园账号")
        }
        if (!env.success) {
            throw AppError.Server(env.httpCode, env.message.ifBlank { "加载消息详情失败" })
        }
        val data = env.data as? JsonObject ?: throw AppError.Parse("消息详情返回格式异常")
        val detail = MessageCenterParser.parseMessageDetail(data, item).copy(isRead = true)
        updateCache(epoch) { cur ->
            cur.copy(messages = cur.messages.map { if (it.id == detail.id) detail else it })
        }
        return detail
    }

    suspend fun markAllMessagesRead(): String {
        val epoch = authSession.currentCasAccountEpoch()
        // 与门户消息中心“全部已读”请求一致：messageTypeId 为空表示全部类型。
        val env = portalClient.post(
            "api/uppmessage/message/quickMarkRead",
            MARK_ALL_READ_BODY,
        )
        if (env.statusCode == PortalClient.RELOGIN_CODE) {
            throw AppError.ReLoginRequired("统一身份认证已失效，请重新连接校园账号")
        }
        if (!env.success) {
            throw AppError.Server(env.httpCode, env.message.ifBlank { "全部标记已读失败，本地未读状态未修改" })
        }
        // 门户网关可能外层 success=true，但 data 明确返回业务失败；此时绝不能清掉本地未读状态。
        if (MessageCenterParser.isExplicitBusinessFailure(env.data)) {
            throw AppError.Server(env.httpCode, "全部标记已读失败，本地未读状态未修改")
        }
        updateCache(epoch) { cur ->
            cur.copy(messages = cur.messages.map { it.copy(isRead = true) })
        }
        return env.message.ifBlank { "已将全部消息标记为已读" }
    }

    suspend fun markTodoRead(itemId: String) {
        if (itemId.isBlank()) return
        val epoch = authSession.currentCasAccountEpoch()
        val env = portalClient.get(
            "api/uppcard/unifiedtodo/readItem",
            mapOf("itemId" to itemId, "id" to itemId),
        )
        if (env.statusCode == PortalClient.RELOGIN_CODE) {
            throw AppError.ReLoginRequired("统一身份认证已失效，请重新连接校园账号")
        }
        if (!env.success) {
            throw AppError.Server(env.httpCode, env.message.ifBlank { "待办标记已读失败，状态未修改" })
        }
        if (MessageCenterParser.isExplicitBusinessFailure(env.data)) {
            throw AppError.Server(env.httpCode, "待办标记已读失败，状态未修改")
        }
        updateCache(epoch) { cur ->
            cur.copy(todos = cur.todos.map { if (it.id == itemId) it.copy(isRead = true) else it })
        }
    }

    private suspend fun fetchMessages(): List<PortalMessageItem> {
        var last: PortalClient.Envelope? = null
        for ((_, params) in MESSAGE_QUERY_VARIANTS) {
            val env = portalClient.get("api/uppmessage/message/queryUserMessagePage", params)
            if (env.statusCode == PortalClient.RELOGIN_CODE) {
                throw AppError.ReLoginRequired("统一身份认证已失效，请重新连接校园账号")
            }
            if (env.success && env.data != null) {
                return MessageCenterParser.parseMessages(env.data)
            }
            last = env
        }
        val env = last
        throw AppError.Server(
            env?.httpCode ?: 200,
            MessageCenterErrorPolicy.serviceUnavailableMessage(
                "校内消息服务暂时不可用，请稍后重试；不影响待办与事务审批",
                env,
            ),
        )
    }

    private suspend fun fetchUnifiedTodos(): List<UnifiedTodoItem> {
        var last: PortalClient.Envelope? = null
        var sawBusinessFailure = false
        for (body in TODO_QUERY_BODIES) {
            val env = portalClient.postQuery("api/uppcard/unifiedtodo/queryItemDataPage", body)
            if (env.statusCode == PortalClient.RELOGIN_CODE) {
                throw AppError.ReLoginRequired("统一身份认证已失效，请重新连接校园账号")
            }
            if (!env.success || env.data == null) {
                last = env
                continue
            }
            // 有些网关把业务失败包装成 meta.success=true + data.success=false；
            // 这种响应不是“零条待办”，必须保留失败语义，避免把旧待办清空。
            if (MessageCenterParser.isExplicitBusinessFailure(env.data)) {
                last = env
                sawBusinessFailure = true
                continue
            }
            return MessageCenterParser.parseTodos(env.data)
        }
        if (sawBusinessFailure) {
            throw AppError.Server(last?.httpCode ?: 200, "统一待办服务暂时不可用，请稍后重试")
        }
        val env = last
        throw AppError.Server(
            env?.httpCode ?: 200,
            MessageCenterErrorPolicy.serviceUnavailableMessage(
                "服务暂时不可用，请稍后重试",
                env,
            ),
        )
    }

    private suspend fun fetchAffairCounts(): AffairCounts {
        val env = portalClient.get(
            "api/uppcard/affairCenter/queryTabItems",
            mapOf("isCount" to "1"),
        )
        if (env.statusCode == PortalClient.RELOGIN_CODE) {
            throw AppError.ReLoginRequired("统一身份认证已失效，请重新连接校园账号")
        }
        if (!env.success || env.data == null) {
            throw AppError.Server(
                env.httpCode,
                MessageCenterErrorPolicy.serviceUnavailableMessage(
                    "服务暂时不可用，请稍后重试",
                    env,
                ),
            )
        }
        return MessageCenterParser.parseAffairCounts(env.data)
            ?: throw AppError.Parse("事务中心计数返回格式异常")
    }

    private suspend fun updateCache(
        expectedEpoch: Long,
        transform: (MessageCenterSnapshot) -> MessageCenterSnapshot,
    ) {
        cacheMutex.withLock {
            if (expectedEpoch != authSession.currentCasAccountEpoch()) return@withLock
            val cur = cacheStore.get(CACHE_KEY, MessageCenterSnapshot.serializer())?.value
                ?: MessageCenterSnapshot()
            // get 会切换到 IO 调度器挂起；恢复后再次核对账号代次，防止旧账号结果写入新账号缓存。
            if (expectedEpoch != authSession.currentCasAccountEpoch()) return@withLock
            cacheStore.put(CACHE_KEY, AuthKind.CAS, transform(cur), MessageCenterSnapshot.serializer())
        }
    }

    private suspend fun <T> captureOutcome(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    companion object {
        const val CACHE_KEY = "portal_message_center_v1"

        internal val MESSAGE_QUERY_VARIANTS: List<Pair<String, Map<String, String>>> = listOf(
            "official" to mapOf(
                "sorter" to "",
                "unreadOnly" to "false",
                "readStoreOnly" to "false",
                "readTodayOnly" to "false",
                "pageNum" to "1",
                "pageSize" to "20",
                "messageTypeId" to "",
            ),
            "full" to messagePageParams(pageNum = 1, pageSize = 30),
            "minimal" to mapOf("pageNum" to "1", "pageSize" to "30", "unreadOnly" to "false"),
            "brief-page" to mapOf("pageNum" to "1", "pageSize" to "30"),
        )

        /**
         * 门户消息中心实际发送的分页条件。keyword 即使没有搜索词也必须发送空串，
         * 这与门户消息页的初始请求保持一致。
         */
        internal fun messagePageParams(
            pageNum: Int,
            pageSize: Int,
            messageTypeId: String = "",
            keyword: String = "",
            sorter: String = "",
            unreadOnly: Boolean = false,
            readStoreOnly: Boolean = false,
            readTodayOnly: Boolean = false,
        ): Map<String, String> = buildMap {
            put("sorter", sorter)
            put("keyword", keyword)
            put("unreadOnly", unreadOnly.toString())
            put("readStoreOnly", readStoreOnly.toString())
            put("readTodayOnly", readTodayOnly.toString())
            put("pageNum", pageNum.toString())
            put("pageSize", pageSize.toString())
            put("messageTypeId", messageTypeId)
        }

        internal const val MARK_ALL_READ_BODY = "{\"messageTypeId\":\"\"}"

        /**
         * 门户统一待办页分页条件。保留原有字段与默认值，确保旧服务端仍可解析。
         */
        internal val TODO_PAGE_BODY: String = buildJsonObject {
            put("pageNum", 1)
            put("pageSize", 30)
            put("status", "0")
        }.toString()

        /**
         * 门户统一待办页首次加载时由 getSelItems 的默认筛选项生成：
         * 类型=我的待办(myTodo)、状态=待办(todo)、来源=办事大厅(swzx)。
         * 后端要求 condition 为这种单引号 JSON 文本，而不是空串。
         */
        internal const val DEFAULT_TODO_CONDITION =
            "{'type':'mytodo','status':'todo','origin':'swzx'}"

        internal val TODO_CONDITION_PAGE_BODY: String = buildJsonObject {
            put("pageNum", 1)
            put("pageSize", 30)
            put("status", "0")
            put("condition", DEFAULT_TODO_CONDITION)
        }.toString()

        internal val TODO_QUERY_BODIES: List<String> = listOf(
            TODO_PAGE_BODY,
            TODO_CONDITION_PAGE_BODY,
        )
    }
}

object MessageCenterParser {

    /** 识别包在 HTTP/meta 成功外层的业务失败；成功空列表不受影响。 */
    fun isExplicitBusinessFailure(data: JsonElement?): Boolean {
        val obj = data as? JsonObject ?: return false
        fun badFlag(value: JsonElement?): Boolean {
            val text = (value as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
                ?.trim()?.lowercase() ?: return false
            return text == "false" || text == "0"
        }
        if (obj.containsKey("success") && badFlag(obj["success"])) return true
        val meta = obj["meta"] as? JsonObject
        if (meta != null && meta.containsKey("success") && badFlag(meta["success"])) return true
        val code = (obj["code"] ?: obj["statusCode"] ?: meta?.get("code") ?: meta?.get("statusCode"))
            as? kotlinx.serialization.json.JsonPrimitive
        if (code != null) {
            val n = code.contentOrNull?.trim()?.toIntOrNull()
                ?: return true
            if (n != 0 && n != 200) return true
        }
        return false
    }

    /**
     * 解析 `queryTabItems?isCount=1` 的官方数组：
     * `[{ "tabId": "todo", "count": 0 }, ...]`。
     * 只采用服务端真实返回且非负的计数，缺失项保持 null，不把未知写成 0。
     */
    fun parseAffairCounts(data: JsonElement?): AffairCounts? {
        val rows = when (data) {
            is List<*> -> data
            is JsonArray -> data
            is JsonObject -> {
                val inner = data["data"] ?: data["list"] ?: data["records"]
                when (inner) {
                    is JsonArray -> inner
                    else -> null
                }
            }
            else -> null
        } ?: return null
        var todo: Int? = null
        var apply: Int? = null
        var done: Int? = null
        rows.forEach { element ->
            val obj = element as? JsonObject ?: return@forEach
            val tab = obj.textOf("tabId", "tab", "type", "code", "name")?.trim()?.lowercase()
                ?: return@forEach
            val raw = (obj["count"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
                ?.trim() ?: return@forEach
            val n = raw.toIntOrNull()?.takeIf { it >= 0 } ?: return@forEach
            when (tab) {
                "todo" -> todo = n
                "apply" -> apply = n
                "done" -> done = n
            }
        }
        return AffairCounts(todo = todo, apply = apply, done = done).takeIf { it.hasAny }
    }

    fun parseMessages(data: JsonElement?): List<PortalMessageItem> {
        if (data == null) return emptyList()
        val rows = JsonTree.pickRows(data) { obj ->
            obj.hasAny("messageTitle", "title", "messageContent", "content")
        }
        val seen = linkedSetOf<String>()
        return rows.mapNotNull { obj ->
            val title = obj.textOf("messageTitle", "title", "subject")?.trim().orEmpty()
            val rawContent = obj.textOf("messageContent", "content", "summary", "body").orEmpty()
            val cleanContent = ServiceHallParser.stripHtml(rawContent)
            if (title.isBlank() && cleanContent.isBlank()) return@mapNotNull null
            val id = obj.textOf("messageId", "id", "msgId").orEmpty()
                .ifBlank { "${title}_${cleanContent.take(24)}".hashCode().toString() }
            if (!seen.add(id)) return@mapNotNull null
            val readRaw = obj.textOf("readStatus", "isRead", "readFlag", "status").orEmpty().lowercase()
            val isRead = readRaw in setOf("1", "true", "read", "已读")
            PortalMessageItem(
                id = id,
                title = title.ifBlank { cleanContent.take(36) },
                content = cleanContent,
                sender = obj.textOf("senderName", "sendUserName", "fromUserName", "sourceName", "deptName").orEmpty(),
                typeName = obj.textOf("messageTypeName", "typeName", "categoryName").orEmpty(),
                timeText = obj.textOf("createTime", "sendTime", "publishTime", "updateTime").orEmpty().take(19),
                isRead = isRead,
                url = obj.textOf("messageUrl", "pcUrl", "mobileUrl", "url").orEmpty(),
            )
        }
    }

    fun parseMessageDetail(data: JsonElement?, fallback: PortalMessageItem): PortalMessageItem {
        val obj = data as? JsonObject ?: return fallback
        val content = obj.textOf("messageContent", "content", "body", "detail")
            ?.let(ServiceHallParser::stripHtml)
            .orEmpty()
        val title = obj.textOf("messageTitle", "title", "subject").orEmpty()
        val sender = obj.textOf("senderName", "sendUserName", "fromUserName", "sourceName").orEmpty()
        val timeText = obj.textOf("createTime", "sendTime", "publishTime").orEmpty().take(19)
        val url = obj.textOf("messageUrl", "pcUrl", "mobileUrl", "url").orEmpty()
        return fallback.copy(
            title = title.ifBlank { fallback.title },
            content = content.ifBlank { fallback.content },
            sender = sender.ifBlank { fallback.sender },
            timeText = timeText.ifBlank { fallback.timeText },
            url = url.ifBlank { fallback.url },
            isRead = true,
        )
    }

    fun parseTodos(data: JsonElement?): List<UnifiedTodoItem> {
        if (data == null) return emptyList()
        val rows = JsonTree.pickRows(data) { obj ->
            obj.hasAny("title", "subject", "itemTitle", "taskName", "workName", "affairName")
        }
        val seen = linkedSetOf<String>()
        return rows.mapNotNull { obj ->
            val title = obj.textOf("itemTitle", "title", "subject", "taskName", "workName", "affairName")?.trim().orEmpty()
            if (title.isBlank()) return@mapNotNull null
            val id = obj.textOf("itemId", "id", "taskId", "orunId", "docUnId", "docunId").orEmpty()
                .ifBlank { title.hashCode().toString() }
            if (!seen.add("$id|$title")) return@mapNotNull null
            val url = obj.textOf("mobileUrl", "pcUrl", "itemUrl", "url", "linkUrl", "link").orEmpty()
            val processId = obj.textOf("processId", "wfProcessId", "flowId").orEmpty()
                .ifBlank { ServiceHallParser.extractProcessId(url) }
            val readRaw = obj.textOf("isRead", "readFlag", "readStatus").orEmpty().lowercase()
            UnifiedTodoItem(
                id = id,
                title = title,
                sourceApp = obj.textOf("appName", "sourceName", "sysName", "typeName").orEmpty(),
                sender = obj.textOf("senderName", "creatorName", "applyUserName", "applyUser", "handlerName").orEmpty(),
                status = obj.textOf("statusName", "stateName", "status").orEmpty().ifBlank { "待办理" },
                timeText = obj.textOf("createTime", "receiveTime", "arriveTime", "applyTime", "updateTime").orEmpty().take(19),
                isRead = readRaw in setOf("1", "true", "已读"),
                url = url,
                processId = processId,
            )
        }
    }
}
