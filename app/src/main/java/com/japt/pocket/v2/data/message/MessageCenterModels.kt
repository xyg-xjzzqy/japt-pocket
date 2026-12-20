package com.japt.pocket.v2.data.message

import kotlinx.serialization.Serializable

@Serializable
data class PortalMessageItem(
    val id: String,
    val title: String,
    val content: String = "",
    val sender: String = "",
    val typeName: String = "",
    val timeText: String = "",
    val isRead: Boolean = false,
    val url: String = "",
)

@Serializable
data class UnifiedTodoItem(
    val id: String,
    val title: String,
    val sourceApp: String = "",
    val sender: String = "",
    val status: String = "",
    val timeText: String = "",
    val isRead: Boolean = false,
    val url: String = "",
    val processId: String = "",
)

@Serializable
data class MessageCenterSnapshot(
    val messages: List<PortalMessageItem> = emptyList(),
    val todos: List<UnifiedTodoItem> = emptyList(),
    /**
     * 事务中心 `queryTabItems?isCount=1` 返回的官方计数。
     * 列表服务暂不可用时仍可展示真实的服务端数量；旧缓存缺少该字段时按未知（null）处理。
     */
    val affairCounts: AffairCounts = AffairCounts(),
) {
    val unreadCount: Int get() = messages.count { !it.isRead }
}

@Serializable
data class AffairCounts(
    val todo: Int? = null,
    val apply: Int? = null,
    val done: Int? = null,
) {
    val hasAny: Boolean get() = todo != null || apply != null || done != null

    fun forTab(tab: com.japt.pocket.v2.data.portal.AffairTab): Int? = when (tab) {
        com.japt.pocket.v2.data.portal.AffairTab.TODO -> todo
        com.japt.pocket.v2.data.portal.AffairTab.APPLY -> apply
        com.japt.pocket.v2.data.portal.AffairTab.DONE -> done
    }
}

/**
 * 一次刷新的分区结果：成功的数据源已合并进 [snapshot]（失败的分区沿用上次缓存），
 * 失败分区仅在这里报告，不再让某一个上游 500 拖垮整页其他可用数据。
 */
data class MessageCenterRefreshResult(
    val snapshot: MessageCenterSnapshot? = null,
    val messagesError: Throwable? = null,
    val todosError: Throwable? = null,
    val countsError: Throwable? = null,
)
