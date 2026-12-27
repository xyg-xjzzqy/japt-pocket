package com.japt.pocket.v2.data.chat

import com.japt.pocket.v2.domain.chat.ChatMessage
import com.japt.pocket.v2.domain.chat.ChatPinnedMessage
import com.japt.pocket.v2.domain.chat.ChatUser
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 聊天接口共用的容错解码配置；真实服务会省略字段或返回 null。 */
internal val chatJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    encodeDefaults = false
    explicitNulls = false
}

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
internal data class ChatAccessRequest(
    val studentId: String,
    val deviceId: String,
    val casTicket: String,
)

@Serializable
internal data class ChatDeleteAccountRequest(
    val studentId: String,
    val casTicket: String,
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
internal data class ChatAccessApplicationResponse(
    val id: Long = 0L,
    @SerialName("student_id") val studentId: String = "",
    val status: String = "none",
    @SerialName("created_at") val createdAt: Long = 0L,
    @SerialName("updated_at") val updatedAt: Long = 0L,
    // 待审核申请的 reviewed_at 必为 null；不能声明成非空 Long。
    @SerialName("reviewed_at") val reviewedAt: Long? = null,
    @SerialName("reviewed_by") val reviewedBy: String? = null,
    @SerialName("reject_reason") val rejectReason: String? = null,
    val blacklisted: Boolean = false,
)

@Serializable
internal data class ChatAccessResponse(
    override val ok: Boolean = false,
    val status: String = "none",
    val canChat: Boolean = false,
    val message: String? = null,
    val application: ChatAccessApplicationResponse? = null,
    override val error: String? = null,
) : ChatEnvelope

@Serializable
internal data class ChatMessagesResponse(
    override val ok: Boolean = false,
    val messages: List<ChatMessage> = emptyList(),
    val online: Int = 0,
    val serverTime: Long = 0L,
    val me: ChatUser? = null,
    val resetEpoch: Long = 0L,
    val pinnedMessage: ChatPinnedMessage? = null,
    override val error: String? = null,
) : ChatEnvelope

@Serializable
internal data class ChatSendRequest(
    val text: String,
    val clientId: String,
    val replyToId: Long? = null,
    val msgType: String = "text",
    val mediaId: String? = null,
)

@Serializable
internal data class ChatMediaDto(
    val id: String = "",
    val mime: String = "",
    val sizeBytes: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val kind: String = "image",
)

@Serializable
internal data class ChatMediaUploadResponse(
    override val ok: Boolean = false,
    val media: ChatMediaDto? = null,
    override val error: String? = null,
) : ChatEnvelope

@Serializable
internal data class ChatEditRequest(
    val text: String,
)

@Serializable
internal data class ChatReactionRequest(
    val emoji: String,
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
internal data class ChatAvatarRequest(val avatar: String)

@Serializable
internal data class ChatUserResponse(
    override val ok: Boolean = false,
    val user: ChatUser? = null,
    override val error: String? = null,
) : ChatEnvelope

@Serializable
internal data class ChatUsersResponse(
    override val ok: Boolean = false,
    val users: List<ChatUser> = emptyList(),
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

@Serializable
data class ServerExamBatchDto(
    val id: Long = 0L,
    val term: String = "",
    val filename: String = "",
    val rowCount: Int = 0,
    val classCount: Int = 0,
    val uploadedBy: String = "",
    val uploadedAt: Long = 0L,
)

@Serializable
data class ServerExamClassDto(
    val className: String = "",
    val classKey: String = "",
    val examCount: Int = 0,
)

@Serializable
data class ServerExamEntryDto(
    val sourceKey: String = "",
    val className: String = "",
    val classKey: String = "",
    val studentCount: String = "",
    val courseName: String = "",
    val teacher: String = "",
    val examDate: String = "",
    val weekNo: String = "",
    val weekday: String = "",
    val timeRange: String = "",
    val startTime: String = "",
    val roomPrimary: String = "",
    val roomSecondary: String = "",
    val location: String = "",
    val note: String = "",
)

@Serializable
internal data class ServerExamClassesResponse(
    override val ok: Boolean = false,
    val batch: ServerExamBatchDto? = null,
    val classes: List<ServerExamClassDto> = emptyList(),
    override val error: String? = null,
) : ChatEnvelope

@Serializable
internal data class ServerExamQueryResponse(
    override val ok: Boolean = false,
    val batch: ServerExamBatchDto? = null,
    val requestedClassName: String = "",
    val matchedClassName: String = "",
    val matchedClassKey: String = "",
    val matchedByStudentId: Boolean = false,
    val exams: List<ServerExamEntryDto> = emptyList(),
    override val error: String? = null,
) : ChatEnvelope

@Serializable
data class ServerAnnouncementDto(
    val id: Long = 0L,
    val title: String = "",
    val content: String = "",
    val level: String = "info",
    val pinned: Boolean = false,
    val active: Boolean = true,
    val actionLabel: String = "",
    val actionUrl: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

@Serializable
internal data class ServerAnnouncementsResponse(
    override val ok: Boolean = false,
    val serverTime: Long = 0L,
    val announcements: List<ServerAnnouncementDto> = emptyList(),
    override val error: String? = null,
) : ChatEnvelope

data class ServerExamClassesPayload(
    val batch: ServerExamBatchDto?,
    val classes: List<ServerExamClassDto>,
)

data class ServerExamQueryPayload(
    val batch: ServerExamBatchDto?,
    val requestedClassName: String,
    val matchedClassName: String,
    val matchedClassKey: String,
    val matchedByStudentId: Boolean,
    val exams: List<ServerExamEntryDto>,
)
