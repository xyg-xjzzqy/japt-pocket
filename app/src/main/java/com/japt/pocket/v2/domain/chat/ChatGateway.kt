package com.japt.pocket.v2.domain.chat

/**
 * 聊天领域端口。界面不感知 HTTP、令牌持久化或客户端生成设备的细节；
 * [expectedToken] 用于丢弃跨会话的迟到响应，实现方不得把旧 token 的结果发布到新会话。
 */
interface ChatGateway {
    fun currentSession(): ChatSession?
    suspend fun enable(password: String, nickname: String?): ChatUser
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
    ): ChatMessage

    suspend fun updateNickname(nickname: String, expectedToken: String? = null): ChatUser
}
