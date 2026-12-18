package com.japt.pocket.v2.data.message

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.json.JsonTree
import com.japt.pocket.v2.core.json.JsonTree.hasAny
import com.japt.pocket.v2.core.json.JsonTree.textOf
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.hall.ServiceHallParser
import com.japt.pocket.v2.data.portal.PortalClient
import com.japt.pocket.v2.domain.auth.AuthKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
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
) {
    fun observeSnapshot(): Flow<CachedSnapshot<MessageCenterSnapshot>?> =
        cacheStore.observe(CACHE_KEY, MessageCenterSnapshot.serializer())

    suspend fun refresh(): MessageCenterSnapshot = coroutineScope {
        val prev = cacheStore.get(CACHE_KEY, MessageCenterSnapshot.serializer())?.value
            ?: MessageCenterSnapshot()

        val msgTask = async { fetchMessages() }
        val todoTask = async { fetchUnifiedTodos() }

        val (messages, msgRelogin) = msgTask.await()
        val (todos, todoRelogin) = todoTask.await()
        if (messages == null && todos == null && (msgRelogin || todoRelogin)) {
            throw AppError.ReLoginRequired("统一身份认证已失效，请重新连接校园账号")
        }

        val merged = MessageCenterSnapshot(
            messages = messages ?: prev.messages,
            todos = todos ?: prev.todos,
        )
        cacheStore.put(CACHE_KEY, AuthKind.CAS, merged, MessageCenterSnapshot.serializer())
        merged
    }

    suspend fun fetchMessageDetail(item: PortalMessageItem): PortalMessageItem {
        val env = runCatching {
            portalClient.get("api/uppmessage/message/queryMessageDetail/${item.id}")
        }.getOrNull() ?: return item
        if (!env.success || env.data == null) return item
        val detail = MessageCenterParser.parseMessageDetail(env.data, item)
        updateCache { cur ->
            cur.copy(messages = cur.messages.map { if (it.id == detail.id) detail.copy(isRead = true) else it })
        }
        return detail.copy(isRead = true)
    }

    suspend fun markAllMessagesRead(): String {
        val env = portalClient.post("api/uppmessage/message/quickMarkRead", "{}")
        if (env.statusCode == PortalClient.RELOGIN_CODE) {
            throw AppError.ReLoginRequired("统一身份认证已失效，请重新连接校园账号")
        }
        updateCache { cur ->
            cur.copy(messages = cur.messages.map { it.copy(isRead = true) })
        }
        return env.message.ifBlank { "已将全部消息标记为已读" }
    }

    suspend fun markTodoRead(itemId: String) {
        runCatching {
            portalClient.get(
                "api/uppcard/unifiedtodo/readItem",
                mapOf("itemId" to itemId, "id" to itemId),
            )
        }
        updateCache { cur ->
            cur.copy(todos = cur.todos.map { if (it.id == itemId) it.copy(isRead = true) else it })
        }
    }

    private suspend fun fetchMessages(): Pair<List<PortalMessageItem>?, Boolean> {
        return try {
            val env = portalClient.get(
                "api/uppmessage/message/queryUserMessagePage",
                mapOf("pageNum" to "1", "pageSize" to "30"),
            )
            when {
                env.statusCode == PortalClient.RELOGIN_CODE -> null to true
                env.success && env.data != null -> MessageCenterParser.parseMessages(env.data) to false
                else -> null to false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError.ReLoginRequired) {
            null to true
        } catch (_: Throwable) {
            null to false
        }
    }

    private suspend fun fetchUnifiedTodos(): Pair<List<UnifiedTodoItem>?, Boolean> {
        return try {
            val body = buildJsonObject {
                put("pageNum", 1)
                put("pageSize", 30)
                put("status", "0")
            }.toString()
            val env = portalClient.post("api/uppcard/unifiedtodo/queryItemDataPage", body)
            when {
                env.statusCode == PortalClient.RELOGIN_CODE -> null to true
                env.success && env.data != null -> MessageCenterParser.parseTodos(env.data) to false
                else -> null to false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError.ReLoginRequired) {
            null to true
        } catch (_: Throwable) {
            null to false
        }
    }

    private suspend fun updateCache(transform: (MessageCenterSnapshot) -> MessageCenterSnapshot) {
        val cur = cacheStore.get(CACHE_KEY, MessageCenterSnapshot.serializer())?.value
            ?: MessageCenterSnapshot()
        cacheStore.put(CACHE_KEY, AuthKind.CAS, transform(cur), MessageCenterSnapshot.serializer())
    }

    companion object {
        const val CACHE_KEY = "portal_message_center_v1"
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
