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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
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

    suspend fun refresh(): MessageCenterSnapshot = coroutineScope {
        val epoch = authSession.currentCasAccountEpoch()
        val msgTask = async { captureOutcome { fetchMessages() } }
        val todoTask = async { captureOutcome { fetchUnifiedTodos() } }
        when (val merged = MessageCenterRefreshPolicy.merge(msgTask.await(), todoTask.await())) {
            is MessageRefreshMerge.Success -> {
                // 只有消息与待办都成功才整体替换缓存；失败/部分失败绝不写旧值混充新鲜数据。
                cacheMutex.withLock {
                    if (epoch == authSession.currentCasAccountEpoch()) {
                        cacheStore.put(CACHE_KEY, AuthKind.CAS, merged.snapshot, MessageCenterSnapshot.serializer())
                    }
                }
                merged.snapshot
            }
            is MessageRefreshMerge.Failure -> throw merged.error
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
        updateCache(epoch) { cur ->
            cur.copy(todos = cur.todos.map { if (it.id == itemId) it.copy(isRead = true) else it })
        }
    }

    private suspend fun fetchMessages(): List<PortalMessageItem> {
        val env = portalClient.get(
            "api/uppmessage/message/queryUserMessagePage",
            messagePageParams(pageNum = 1, pageSize = 30),
        )
        if (env.statusCode == PortalClient.RELOGIN_CODE) {
            throw AppError.ReLoginRequired("统一身份认证已失效，请重新连接校园账号")
        }
        if (!env.success || env.data == null) {
            throw AppError.Server(env.httpCode, env.message.ifBlank { "加载校内消息失败" })
        }
        return MessageCenterParser.parseMessages(env.data)
    }

    private suspend fun fetchUnifiedTodos(): List<UnifiedTodoItem> {
        val body = buildJsonObject {
            put("pageNum", 1)
            put("pageSize", 30)
            put("status", "0")
        }.toString()
        val env = portalClient.postQuery("api/uppcard/unifiedtodo/queryItemDataPage", body)
        if (env.statusCode == PortalClient.RELOGIN_CODE) {
            throw AppError.ReLoginRequired("统一身份认证已失效，请重新连接校园账号")
        }
        if (!env.success || env.data == null) {
            throw AppError.Server(env.httpCode, env.message.ifBlank { "加载统一待办失败" })
        }
        return MessageCenterParser.parseTodos(env.data)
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

        /**
         * 门户消息中心实际发送的分页条件。服务端要求把筛选/排序开关一并带上，
         * 只传 pageNum/pageSize 会被判为参数不完整而返回业务失败。
         */
        internal fun messagePageParams(
            pageNum: Int,
            pageSize: Int,
            messageTypeId: String = "",
            keyword: String? = null,
            sorter: String = "",
            unreadOnly: Boolean = false,
            readStoreOnly: Boolean = false,
            readTodayOnly: Boolean = false,
        ): Map<String, String> = buildMap {
            put("sorter", sorter)
            if (keyword != null) put("keyword", keyword)
            put("unreadOnly", unreadOnly.toString())
            put("readStoreOnly", readStoreOnly.toString())
            put("readTodayOnly", readTodayOnly.toString())
            put("pageNum", pageNum.toString())
            put("pageSize", pageSize.toString())
            put("messageTypeId", messageTypeId)
        }

        internal const val MARK_ALL_READ_BODY = "{\"messageTypeId\":\"\"}"
    }
}

object MessageCenterParser {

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
            val id = obj.textOf("itemId", "id", "taskId", "orunId", "docUnid").orEmpty()
                .ifBlank { title.hashCode().toString() }
            if (!seen.add("$id|$title")) return@mapNotNull null
            val url = obj.textOf("mobileUrl", "pcUrl", "itemUrl", "url", "linkUrl").orEmpty()
            val processId = obj.textOf("processId", "wfProcessId", "flowId").orEmpty()
                .ifBlank { ServiceHallParser.extractProcessId(url) }
            val readRaw = obj.textOf("isRead", "readFlag", "readStatus").orEmpty().lowercase()
            UnifiedTodoItem(
                id = id,
                title = title,
                sourceApp = obj.textOf("appName", "sourceName", "sysName", "typeName").orEmpty(),
                sender = obj.textOf("senderName", "creatorName", "applyUserName", "handlerName").orEmpty(),
                status = obj.textOf("statusName", "stateName", "status").orEmpty().ifBlank { "待办理" },
                timeText = obj.textOf("createTime", "receiveTime", "applyTime", "updateTime").orEmpty().take(19),
                isRead = readRaw in setOf("1", "true", "已读"),
                url = url,
                processId = processId,
            )
        }
    }
}
