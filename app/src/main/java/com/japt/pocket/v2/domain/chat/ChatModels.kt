package com.japt.pocket.v2.domain.chat

import kotlinx.serialization.Serializable

@Serializable
data class ChatUser(
    val id: String,
    val nickname: String,
    val avatar: String = "",
    val avatarVersion: Int = 0,
    val mutedUntil: Long = 0L,
)

@Serializable
data class ChatReplyPreview(
    val id: Long,
    val senderName: String = "",
    val text: String = "",
)

@Serializable
data class ChatReaction(
    val emoji: String,
    val count: Int = 1,
    val me: Boolean = false,
)

@Serializable
data class ChatPinnedMessage(
    val id: Long,
    val senderName: String = "",
    val text: String = "",
)

@Serializable
data class ChatUploadedMedia(
    val id: String,
    val mime: String,
    val width: Int = 0,
    val height: Int = 0,
    val kind: String = "image",
)

@Serializable
data class ChatMessage(
    val id: Long,
    val senderId: String,
    val senderName: String,
    val text: String,
    val sentAt: Long,
    val revision: Long = 0L,
    val recalled: Boolean = false,
    val recalledAt: Long? = null,
    val recalledBy: String? = null,
    val senderAvatarVersion: Int = 0,
    val replyTo: ChatReplyPreview? = null,
    val editedAt: Long? = null,
    val reactions: List<ChatReaction> = emptyList(),
    val msgType: String = "text",
    val mediaId: String? = null,
    val mediaMime: String = "",
    val mediaWidth: Int = 0,
    val mediaHeight: Int = 0,
)

data class ChatMessagesPage(
    val messages: List<ChatMessage> = emptyList(),
    val online: Int = 0,
    val serverTime: Long = 0L,
    val me: ChatUser? = null,
    val resetEpoch: Long = 0L,
    val pinnedMessage: ChatPinnedMessage? = null,
)

data class ChatSession(
    val token: String,
    val userId: String,
    val nickname: String,
)

/** 聊天开通状态只反映服务端审批结果，本地设置不能自行把状态改为已开通。 */
enum class ChatAccessStatus {
    NONE,
    PENDING,
    APPROVED,
    REJECTED,
    BLACKLISTED,
}

data class ChatAccessState(
    val status: ChatAccessStatus = ChatAccessStatus.NONE,
    val canChat: Boolean = false,
    val message: String = "",
    val rejectReason: String? = null,
    val reviewedBy: String? = null,
    val appliedAt: Long = 0L,
    val reviewedAt: Long = 0L,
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
