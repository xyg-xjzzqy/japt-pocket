package com.japt.pocket.v2.data.message

import com.japt.pocket.v2.core.error.AppError
import kotlinx.coroutines.CancellationException

internal sealed interface MessageRefreshMerge {
    data class Success(val snapshot: MessageCenterSnapshot) : MessageRefreshMerge
    data class Failure(val error: Throwable) : MessageRefreshMerge
}

/**
 * 消息列表与统一待办必须同时成功才算完整刷新：
 * - 任一业务/网络失败都返回 Failure，不拿旧值拼成“成功快照”；
 * - 会话失效优先于普通失败，交给页面提示重新登录；
 * - CancellationException 原样抛出，不能被当成普通失败吞掉。
 */
internal object MessageCenterRefreshPolicy {
    fun merge(
        messages: Result<List<PortalMessageItem>>,
        todos: Result<List<UnifiedTodoItem>>,
    ): MessageRefreshMerge {
        val errors = listOfNotNull(messages.exceptionOrNull(), todos.exceptionOrNull())
        errors.firstOrNull { it is CancellationException }?.let { throw it }
        errors.firstOrNull { it is AppError.ReLoginRequired }?.let { return MessageRefreshMerge.Failure(it) }
        errors.firstOrNull()?.let { return MessageRefreshMerge.Failure(it) }
        return MessageRefreshMerge.Success(
            MessageCenterSnapshot(
                messages = messages.getOrThrow(),
                todos = todos.getOrThrow(),
            ),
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
