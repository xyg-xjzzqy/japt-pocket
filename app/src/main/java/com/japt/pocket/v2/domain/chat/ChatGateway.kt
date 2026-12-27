package com.japt.pocket.v2.domain.chat

/**
 * 聊天领域端口。界面不感知 HTTP、令牌持久化或客户端生成设备的细节；
 * [expectedToken] 用于丢弃跨会话的迟到响应，实现方不得把旧 token 的结果发布到新会话。
 */
interface ChatGateway {
    fun currentSession(): ChatSession?

    /** 以当前校园账号的学号向服务端提交开通申请，审批与黑名单判断均在服务端完成。 */
    suspend fun applyAccess(studentId: String): ChatAccessState

    /** 查询服务端最新申请状态；[ChatAccessState.canChat] 同时校验审批与设备绑定。 */
    suspend fun accessStatus(studentId: String): ChatAccessState

    /** 仅对已审批且未列入黑名单的学号签发聊天会话。 */
    suspend fun enterAccess(studentId: String): ChatUser

    /**
     * 永久删除当前统一身份认证学号对应的聊天账号、申请、消息和会话。
     * 实现必须经服务端校验身份；黑名单与审核记录不随账号删除而消失。
     */
    suspend fun deleteAccount(studentId: String)

    suspend fun disable()

    suspend fun listMessages(
        afterId: Long?,
        limit: Int = 100,
        expectedToken: String? = null,
    ): ChatMessagesPage

    suspend fun sendMessage(
        text: String,
        clientId: String,
        expectedToken: String? = null,
        replyToId: Long? = null,
        msgType: String = "text",
        mediaId: String? = null,
    ): ChatMessage

    suspend fun uploadMedia(
        bytes: ByteArray,
        mime: String,
        width: Int,
        height: Int,
        kind: String = "image",
        expectedToken: String? = null,
    ): ChatUploadedMedia

    suspend fun fetchMediaBytes(
        mediaId: String,
        expectedToken: String? = null,
    ): Pair<ByteArray, String>

    suspend fun recallMessage(messageId: Long, expectedToken: String? = null): ChatMessage

    suspend fun editMessage(
        messageId: Long,
        text: String,
        expectedToken: String? = null,
    ): ChatMessage

    suspend fun toggleReaction(
        messageId: Long,
        emoji: String,
        expectedToken: String? = null,
    ): ChatMessage

    suspend fun updateNickname(nickname: String, expectedToken: String? = null): ChatUser

    /** [avatar] 为经过压缩的 data URL；空字符串表示恢复默认头像。 */
    suspend fun updateAvatar(avatar: String, expectedToken: String? = null): ChatUser

    suspend fun listUsers(userIds: Set<String>, expectedToken: String? = null): List<ChatUser>
}
