package com.japt.pocket.v2.data.message

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.portal.PortalClient
import kotlinx.coroutines.CancellationException

/**
 * 消息、统一待办、事务计数三个来源各自提交结果。
 *
 * - 某个来源成功（包括真实的空列表）只更新该来源；失败来源沿用上一次缓存，不伪装成空/新数据。
 * - 所有来源都失败时不写缓存，只把各自错误交给页面展示。
 * - 会话失效优先于普通失败，交给页面统一提示重新登录。
 * - CancellationException 原样抛出，不能被当成普通失败吞掉。
 */
internal object MessageCenterRefreshPolicy {
    fun merge(
        previous: MessageCenterSnapshot?,
        messages: Result<List<PortalMessageItem>>,
        todos: Result<List<UnifiedTodoItem>>,
        counts: Result<AffairCounts>,
    ): MessageCenterRefreshResult {
        val errors = listOfNotNull(
            messages.exceptionOrNull(),
            todos.exceptionOrNull(),
            counts.exceptionOrNull(),
        )
        errors.firstOrNull { it is CancellationException }?.let { throw it }
        errors.firstOrNull { it is AppError.ReLoginRequired }?.let { throw it }

        val anySucceeded = messages.isSuccess || todos.isSuccess || counts.isSuccess
        val base = previous ?: MessageCenterSnapshot()
        val snapshot = if (anySucceeded) {
            MessageCenterSnapshot(
                messages = messages.getOrNull() ?: base.messages,
                todos = todos.getOrNull() ?: base.todos,
                affairCounts = counts.getOrNull() ?: base.affairCounts,
            )
        } else {
            null
        }
        return MessageCenterRefreshResult(
            snapshot = snapshot,
            messagesError = messages.exceptionOrNull(),
            todosError = todos.exceptionOrNull(),
            countsError = counts.exceptionOrNull(),
        )
    }
}

internal object MessageCenterRequestPolicy {
    fun isCurrent(
        requestSeq: Long,
        activeSeq: Long,
        requestEpoch: Long,
        currentEpoch: Long,
    ): Boolean = requestSeq == activeSeq && requestEpoch == currentEpoch

    fun isCurrentTab(
        requestSeq: Long,
        activeSeq: Long,
        requestEpoch: Long,
        currentEpoch: Long,
        requestedTab: String,
        activeTab: String,
    ): Boolean = isCurrent(requestSeq, activeSeq, requestEpoch, currentEpoch) && requestedTab == activeTab

    fun acceptsDetail(
        requestSeq: Long,
        activeSeq: Long,
        requestEpoch: Long,
        currentEpoch: Long,
        requestedMessageId: String,
        selectedMessageId: String?,
    ): Boolean = isCurrent(requestSeq, activeSeq, requestEpoch, currentEpoch) && selectedMessageId == requestedMessageId
}

/**
 * 门户各子服务可能独立故障：消息接口对有效会话返回上游 401/500 时，原样透传
 * “未授权”会被误认为当前账号登录失效，或者只显示无意义的 “false”。
 * 这里只对明确的服务端异常换成可理解、不误导的提示；真实业务提示仍保留。
 */
internal object MessageCenterErrorPolicy {
    fun serviceUnavailableMessage(fallback: String, env: PortalClient.Envelope?): String {
        if (env == null) return fallback
        val raw = env.message.trim()
        val upstreamCode = env.statusCode ?: 0
        val unavailable = env.httpCode in setOf(401, 403) || env.httpCode >= 500 ||
            upstreamCode in setOf(401, 403) || upstreamCode >= 500 ||
            raw.isBlank() || raw.equals("false", ignoreCase = true) ||
            raw.equals("null", ignoreCase = true) ||
            raw.contains("未授权") || raw.contains("unauthorized", ignoreCase = true) ||
            raw.contains("forbidden", ignoreCase = true)
        return if (unavailable) fallback else raw
    }

    /** 页面已经按“消息 / 待办明细 / 待办数量”分区标注，不再重复叠加“学校服务返回错误”。 */
    fun userMessage(error: Throwable): String = when (error) {
        is AppError.Server -> error.message?.trim()?.takeIf { it.isNotEmpty() }
            ?: "学校服务暂时不可用，请稍后重试。"
        else -> error.toUserMessage()
    }
}
