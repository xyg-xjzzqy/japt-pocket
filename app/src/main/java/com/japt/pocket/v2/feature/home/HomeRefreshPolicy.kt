package com.japt.pocket.v2.feature.home

import com.japt.pocket.v2.core.error.SyncFailureCategory
import com.japt.pocket.v2.core.error.SyncFailureInfo
import com.japt.pocket.v2.data.portal.PortalOverviewSnapshot
import com.japt.pocket.v2.data.portal.PortalRefreshReport

/** CAS 登录态变化分类：同账号静默续签 vs 退出/换号。 */
internal enum class CasSessionChange {
    None,
    SessionRotated,
    AccountChanged,
}

/**
 * 首页刷新状态（纯数据，无 Android 依赖）。
 * overviewOverride 承载最近一次本进程刷新的显式结果（包括部分失败时的新鲜字段 + 旧字段），
 * 避免只能依赖缓存 Flow 而把旧缓存/旧时间戳当成最新。
 */
internal data class HomeRefreshStatus(
    val refreshing: Boolean = false,
    val requiresCasLogin: Boolean = false,
    val globalError: String? = null,
    val overviewOverride: PortalOverviewSnapshot? = null,
    val overviewOverrideAt: Long = 0L,
    val overviewStale: Boolean = false,
    val overviewPartial: Boolean = false,
    val overviewFailures: List<String> = emptyList(),
    val failureCategory: SyncFailureCategory? = null,
    val isOffline: Boolean = false,
    val zfDegradedInfo: SyncFailureInfo? = null,
)

internal data class HomeRefreshOutcome(
    val requiresCasLogin: Boolean,
    val globalError: String?,
    val stale: Boolean,
    val partial: Boolean,
    val failedSources: List<String>,
    val canHeal: Boolean,
    val failureCategory: SyncFailureCategory? = null,
)

internal object HomeRefreshPolicy {
    /**
     * 只有本代次刷新协程仍是最新、且 CAS 账号代次未变化时才允许写入 HomeViewModel 状态。
     * 旧账号/旧 job 的迟到结果与 finally 都过不了这道门。
     */
    fun canPublish(
        capturedGeneration: Long,
        currentGeneration: Long,
        capturedEpoch: Long,
        currentEpoch: Long,
    ): Boolean = capturedGeneration == currentGeneration && capturedEpoch == currentEpoch

    fun classifyCasChange(
        previousVersion: Long,
        newVersion: Long,
        previousEpoch: Long?,
        newEpoch: Long,
    ): CasSessionChange {
        if (previousEpoch != null && previousEpoch != newEpoch) return CasSessionChange.AccountChanged
        // 首次观察到登录态（含冷启动恢复的已连接会话）也视作一次会话起点，必须拉起首轮刷新。
        if (previousVersion == Long.MIN_VALUE) return CasSessionChange.SessionRotated
        if (previousVersion != newVersion) return CasSessionChange.SessionRotated
        return CasSessionChange.None
    }

    /** 退出/换号后必须非静默重启（清空旧展示并显示加载）；同账号静默续签仅在已有缓存时静默刷新。 */
    fun silentOnRestart(change: CasSessionChange, hasCachedOverview: Boolean): Boolean =
        when (change) {
            CasSessionChange.AccountChanged -> false
            CasSessionChange.SessionRotated, CasSessionChange.None -> hasCachedOverview
        }

    fun classifyReportFailures(report: PortalRefreshReport): SyncFailureCategory? {
        if (report.requiresLogin) return SyncFailureCategory.SESSION_EXPIRED
        if (report.failures.isEmpty()) return null
        val joined = report.failures.joinToString(" ")
        val lower = joined.lowercase()
        return when {
            "登录" in joined || "过期" in joined || "失效" in joined -> SyncFailureCategory.SESSION_EXPIRED
            "解析" in joined || "格式" in joined || "服务返回" in joined || "html" in lower -> SyncFailureCategory.API_CHANGED
            "网络" in joined || "超时" in joined || "不可达" in joined || "连接" in joined -> SyncFailureCategory.NETWORK
            else -> SyncFailureCategory.NETWORK
        }
    }

    fun outcomeForReport(
        report: PortalRefreshReport,
        hasAnyVisibleData: Boolean,
        silent: Boolean,
    ): HomeRefreshOutcome {
        val hasVisible = report.snapshot.hasAnyData || hasAnyVisibleData
        val category = classifyReportFailures(report)
        return HomeRefreshOutcome(
            requiresCasLogin = report.requiresLogin,
            globalError = if (report.succeededCount == 0 && !hasVisible && !report.requiresLogin && !silent) {
                "校园门户暂时无法连接，下拉即可重试"
            } else {
                null
            },
            stale = report.stale,
            partial = report.partialFailure,
            failedSources = report.failures,
            canHeal = !silent && report.failures.isNotEmpty() && !report.requiresLogin,
            failureCategory = category,
        )
    }

    fun statusAfterReport(
        current: HomeRefreshStatus,
        report: PortalRefreshReport,
        outcome: HomeRefreshOutcome,
    ): HomeRefreshStatus = current.copy(
        refreshing = false,
        requiresCasLogin = outcome.requiresCasLogin,
        globalError = outcome.globalError,
        overviewOverride = report.snapshot,
        overviewOverrideAt = report.updatedAtMillis,
        overviewStale = outcome.stale,
        overviewPartial = outcome.partial,
        overviewFailures = outcome.failedSources,
        failureCategory = outcome.failureCategory,
        isOffline = false,
    )

    fun outcomeForThrowable(
        message: String,
        hasAnyVisibleData: Boolean,
        silent: Boolean,
        requiresLogin: Boolean = false,
        failureCategory: SyncFailureCategory? = null,
    ): HomeRefreshOutcome = HomeRefreshOutcome(
        requiresCasLogin = requiresLogin,
        globalError = if (!hasAnyVisibleData && !silent) message else null,
        stale = true,
        partial = false,
        failedSources = listOf(message),
        canHeal = false,
        failureCategory = failureCategory ?: if (requiresLogin) {
            SyncFailureCategory.SESSION_EXPIRED
        } else {
            SyncFailureCategory.UNKNOWN
        },
    )

    fun statusAfterThrowable(
        current: HomeRefreshStatus,
        message: String,
        hasAnyVisibleData: Boolean,
        silent: Boolean,
        requiresLogin: Boolean = false,
        failureCategory: SyncFailureCategory? = null,
    ): HomeRefreshStatus {
        val outcome = outcomeForThrowable(
            message = message,
            hasAnyVisibleData = hasAnyVisibleData,
            silent = silent,
            requiresLogin = requiresLogin,
            failureCategory = failureCategory,
        )
        return current.copy(
            refreshing = false,
            requiresCasLogin = outcome.requiresCasLogin,
            globalError = outcome.globalError,
            overviewStale = outcome.stale,
            overviewPartial = outcome.partial,
            overviewFailures = outcome.failedSources,
            failureCategory = outcome.failureCategory,
        )
    }
}
