package com.japt.pocket.v2.data.notice

import com.japt.pocket.v2.core.error.AppError
import kotlinx.coroutines.CancellationException

internal sealed interface NoticeRefreshOutcome {
    val items: List<NoticeItem>

    data class Complete(override val items: List<NoticeItem>) : NoticeRefreshOutcome
    data class Partial(
        override val items: List<NoticeItem>,
        val failedChannels: List<String>,
        val firstError: Throwable,
    ) : NoticeRefreshOutcome

    data class Failed(val error: Throwable, override val items: List<NoticeItem> = emptyList()) : NoticeRefreshOutcome
}

/** “全部”频道只拿到部分栏目时抛出；调用方必须保留旧缓存并展示失败，不能把它当完整新鲜列表。 */
internal class NoticeRefreshException(
    val partialItems: List<NoticeItem>,
    val failedChannels: List<String>,
    cause: Throwable,
) : Exception(
    "部分栏目刷新失败（${failedChannels.joinToString("、")}），已保留上次的完整内容，请稍后重试",
    cause,
)

internal object NoticeRefreshPolicy {

    fun merge(
        channelNames: List<String>,
        results: List<Result<List<NoticeItem>>>,
    ): NoticeRefreshOutcome {
        // 取消不是业务失败：必须原样传播，不能合并成“部分成功/空结果”。
        results.forEach { r ->
            val e = r.exceptionOrNull()
            if (e is CancellationException) throw e
        }
        val successes = ArrayList<List<NoticeItem>>()
        val failedNames = ArrayList<String>()
        var firstError: Throwable? = null
        results.forEachIndexed { index, result ->
            result.fold(
                onSuccess = { successes += it },
                onFailure = { e ->
                    failedNames += channelNames.getOrElse(index) { "栏目${index + 1}" }
                    if (firstError == null) firstError = e
                },
            )
        }
        val merged = mergeItems(successes)
        return when {
            failedNames.isEmpty() -> if (merged.isEmpty()) {
                OutcomeFactory.emptyParse()
            } else {
                NoticeRefreshOutcome.Complete(merged)
            }
            successes.isEmpty() -> NoticeRefreshOutcome.Failed(firstError ?: AppError.Parse("公告刷新失败"))
            else -> NoticeRefreshOutcome.Partial(merged, failedNames, firstError ?: AppError.Parse("部分栏目刷新失败"))
        }
    }

    fun mergeItems(groups: List<List<NoticeItem>>): List<NoticeItem> =
        groups.flatten()
            .sortedByDescending { it.dateKey }
            .distinctBy { it.id }
            .distinctBy { it.title.trim() }

    fun shouldReplaceCache(outcome: NoticeRefreshOutcome): Boolean =
        outcome is NoticeRefreshOutcome.Complete && outcome.items.isNotEmpty()

    private object OutcomeFactory {
        fun emptyParse(): NoticeRefreshOutcome =
            NoticeRefreshOutcome.Failed(AppError.Parse("该栏目页暂未能解析出公告列表"))
    }
}
