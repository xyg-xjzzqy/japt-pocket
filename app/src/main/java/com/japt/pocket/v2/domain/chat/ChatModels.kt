package com.japt.pocket.v2.domain.chat

import kotlinx.serialization.Serializable

@Serializable
data class ChatUser(
    val id: String,
    val nickname: String,
)

@Serializable
data class ChatMessage(
    val id: Long,
    val senderId: String,
    val senderName: String,
    val text: String,
    val sentAt: Long,
)

data class ChatMessagesPage(
    val messages: List<ChatMessage> = emptyList(),
    val online: Int = 0,
    val serverTime: Long = 0L,
)

data class ChatSession(
    val token: String,
    val userId: String,
    val nickname: String,
)

/** 可直接展示给用户的聊天错误；底层网络异常由数据层转换。 */
open class ChatException(message: String) : Exception(message)

/** 服务端返回 401，或本机已经没有可用聊天会话。 */
class ChatAuthExpiredException(
    message: String = "聊天登录状态已失效，请在设置中重新开启",
) : ChatException(message)

/**
 * 请求发出后会话已被关闭或替换为新 token。
 * 旧结果必须静默丢弃，不能污染新会话，也不能停止新会话的轮询。
 */
class ChatStaleSessionException : ChatException("聊天会话已更新")
