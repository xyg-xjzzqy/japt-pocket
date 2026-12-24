package com.japt.pocket.v2.data.chat

import com.japt.pocket.v2.domain.chat.ChatMessage
import com.japt.pocket.v2.domain.chat.ChatUser
import kotlinx.serialization.Serializable

/** 仅数据层内部使用；ViewModel 对外只接触领域层的 ChatException 系列。 */
internal class ChatHttpException(
    val statusCode: Int,
    message: String,
) : java.io.IOException(message)

internal interface ChatEnvelope {
    val ok: Boolean
    val error: String?
}

@Serializable
internal data class ChatLoginRequest(
    val password: String,
    val deviceId: String,
    val nickname: String? = null,
)

@Serializable
internal data class ChatLoginResponse(
    override val ok: Boolean = false,
    val token: String? = null,
    val expiresAt: Long = 0L,
    val user: ChatUser? = null,
    override val error: String? = null,
) : ChatEnvelope

@Serializable
internal data class ChatMessagesResponse(
    override val ok: Boolean = false,
    val messages: List<ChatMessage> = emptyList(),
    val online: Int = 0,
    val serverTime: Long = 0L,
    override val error: String? = null,
) : ChatEnvelope

@Serializable
internal data class ChatSendRequest(
    val text: String,
    val clientId: String,
)

@Serializable
internal data class ChatSendResponse(
    override val ok: Boolean = false,
    val message: ChatMessage? = null,
    override val error: String? = null,
) : ChatEnvelope

@Serializable
internal data class ChatNicknameRequest(val nickname: String)

@Serializable
internal data class ChatUserResponse(
    override val ok: Boolean = false,
    val user: ChatUser? = null,
    override val error: String? = null,
) : ChatEnvelope

@Serializable
internal data class ChatOkResponse(
    override val ok: Boolean = false,
    override val error: String? = null,
) : ChatEnvelope

@Serializable
internal data class ChatErrorResponse(
    override val ok: Boolean = false,
    override val error: String? = null,
) : ChatEnvelope
