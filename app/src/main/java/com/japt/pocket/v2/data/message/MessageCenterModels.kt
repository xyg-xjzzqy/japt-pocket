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
) {
    val unreadCount: Int get() = messages.count { !it.isRead }
}
