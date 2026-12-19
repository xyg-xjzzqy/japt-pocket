package com.japt.pocket.v2.data.volunteer

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import kotlinx.coroutines.CancellationException

/** 团委接口 envelope 判定：业务失败必须上抛；会话失效单独区分，绝不降级成“未报名/空列表”。 */
internal object VolunteerResponsePolicy {
    fun failureOf(
        success: Boolean,
        needsRelogin: Boolean,
        httpCode: Int,
        message: String,
        fallback: String,
    ): AppError? = when {
        needsRelogin -> AppError.ReLoginRequired("校园业务会话已失效，请重新连接统一身份认证")
        !success -> AppError.Server(httpCode, message.ifBlank { fallback })
        else -> null
    }
}

internal data class VolunteerHoursOutcome(
    val summary: Result<VolunteerDurationSummary>,
    val records: Result<List<VolunteerRecord>>,
) {
    val summarySucceeded: Boolean get() = summary.isSuccess
    val recordsSucceeded: Boolean get() = records.isSuccess
    val fullySucceeded: Boolean get() = summarySucceeded && recordsSucceeded
}

/** 志愿时长页的“双接口”合并策略：成功项可更新，失败项保留旧值且绝不推进新鲜时间戳。 */
internal object VolunteerHoursPolicy {

    fun combine(
        summary: Result<VolunteerDurationSummary>,
        records: Result<List<VolunteerRecord>>,
    ): VolunteerHoursOutcome {
        summary.exceptionOrNull()?.let { if (it is CancellationException) throw it }
        records.exceptionOrNull()?.let { if (it is CancellationException) throw it }
        return VolunteerHoursOutcome(summary = summary, records = records)
    }

    fun errorMessage(outcome: VolunteerHoursOutcome): String? {
        val parts = ArrayList<String>(2)
        outcome.summary.exceptionOrNull()?.let { parts += "志愿时长统计刷新失败：${it.toUserMessage()}" }
        outcome.records.exceptionOrNull()?.let { parts += "志愿记录刷新失败：${it.toUserMessage()}" }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("；")
    }

    fun requiresLogin(outcome: VolunteerHoursOutcome): Boolean =
        listOfNotNull(outcome.summary.exceptionOrNull(), outcome.records.exceptionOrNull())
            .any { it is AppError.ReLoginRequired }
}

internal object VolunteerRequestPolicy {
    fun isCurrent(
        requestSeq: Long,
        activeSeq: Long,
        requestedTab: Int,
        activeTab: Int,
        requestEpoch: Long,
        currentEpoch: Long,
    ): Boolean =
        requestSeq == activeSeq &&
            requestedTab == activeTab &&
            requestEpoch == currentEpoch
}
