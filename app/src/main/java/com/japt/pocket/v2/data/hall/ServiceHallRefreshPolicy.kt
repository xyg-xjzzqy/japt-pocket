package com.japt.pocket.v2.data.hall

import com.japt.pocket.v2.core.error.AppError
import kotlinx.coroutines.CancellationException

sealed interface ServiceHallRefreshOutcome {
    data class Complete(val snapshot: ServiceHallSnapshot) : ServiceHallRefreshOutcome
    data class Partial(
        val snapshot: ServiceHallSnapshot,
        val failedSources: List<String>,
        val firstError: Throwable,
    ) : ServiceHallRefreshOutcome

    data class Failed(val error: Throwable) : ServiceHallRefreshOutcome
}

class ServiceHallRefreshException(
    val failedSources: List<String>,
    cause: Throwable,
) : Exception("部分数据源刷新失败（${failedSources.joinToString("、")}），已保留上次内容", cause)

/**
 * 多源刷新合并规则：
 * - 某源成功但返回空列表/空批次，是权威的新结果，直接覆盖旧值（绝不再 ifEmpty 回退旧数据）；
 * - 某源失败才保留该源的旧值，并标记为部分失败，不写缓存、不推进新鲜时间戳；
 * - 全部失败或任一源要求重新登录 => Failed（普通失败时不拿旧数据冒充刷新成功）；
 * - 取消异常必须原样传播。
 */
internal object ServiceHallRefreshPolicy {

    fun merge(
        prev: ServiceHallSnapshot,
        categories: Result<List<ServiceHallCategory>>,
        flowApps: Result<List<ServiceHallApp>>,
        systemApps: Result<List<ServiceHallApp>>,
        holidayLcid: Result<String>,
        holidayBatches: Result<List<HolidayBatch>>,
        fallbackLcid: String,
    ): ServiceHallRefreshOutcome {
        val failures = ArrayList<Pair<String, Throwable>>()
        fun record(name: String, result: Result<*>) {
            val error = result.exceptionOrNull() ?: return
            if (error is CancellationException) throw error
            failures += name to error
        }
        record("办事流程分类", categories)
        record("办事流程", flowApps)
        record("校内应用", systemApps)
        record("节假日流程配置", holidayLcid)
        record("节假日批次", holidayBatches)

        failures.firstOrNull { it.second is AppError.ReLoginRequired }?.let {
            return ServiceHallRefreshOutcome.Failed(it.second)
        }
        if (failures.size == 5) {
            return ServiceHallRefreshOutcome.Failed(failures.first().second)
        }

        val freshLcid = holidayLcid.getOrNull()?.ifBlank { fallbackLcid }
        val snapshot = ServiceHallSnapshot(
            flowCategories = categories.getOrElse { prev.flowCategories },
            flowApps = flowApps.getOrElse { prev.flowApps },
            systemApps = systemApps.getOrElse { prev.systemApps },
            holidayBatches = holidayBatches.getOrElse { prev.holidayBatches },
            holidayProcessId = freshLcid ?: prev.holidayProcessId.ifBlank { fallbackLcid },
        )
        return if (failures.isEmpty()) {
            ServiceHallRefreshOutcome.Complete(snapshot)
        } else {
            ServiceHallRefreshOutcome.Partial(
                snapshot = snapshot,
                failedSources = failures.map { it.first },
                firstError = failures.first().second,
            )
        }
    }
}
