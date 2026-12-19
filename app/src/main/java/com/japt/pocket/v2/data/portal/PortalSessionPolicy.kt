package com.japt.pocket.v2.data.portal

import kotlinx.coroutines.CancellationException

/** 门户异步结果所属的 CAS 账号已经切换/退出：旧结果必须整体丢弃，不能落盘也不能返回。 */
internal fun portalAccountChanged(): Nothing =
    throw CancellationException("CAS 账号已切换或退出，丢弃旧账号的门户刷新结果")

/** 同账号内已有更新的刷新请求：旧请求即使稍后返回也不得覆盖新请求或回传给调用方。 */
internal fun portalRefreshSuperseded(): Nothing =
    throw CancellationException("已有更新的门户刷新请求，丢弃较早的响应")

/**
 * 门户刷新/落盘的纯逻辑门闩（无 Android 依赖，可纯 JVM 回归）。
 * - ticket 只增不减：后发起的刷新拥有更大的 ticket；
 * - overview 写 KEY_OVERVIEW 必须仍是最新 overview 请求；
 * - KEY_CARD 同时会被 overview 与 campusCard 写，只有 ticket 不小于最新写卡请求才允许落盘。
 */
internal class PortalRequestGate {
    private var sequence = 0L
    private var latestOverviewTicket = 0L
    private var latestCardWriterTicket = 0L

    fun startOverview(): Long {
        val ticket = ++sequence
        latestOverviewTicket = ticket
        if (ticket > latestCardWriterTicket) latestCardWriterTicket = ticket
        return ticket
    }

    fun startCardRefresh(): Long {
        val ticket = ++sequence
        if (ticket > latestCardWriterTicket) latestCardWriterTicket = ticket
        return ticket
    }

    fun canCommitOverview(ticket: Long): Boolean = ticket == latestOverviewTicket

    fun canCommitCard(ticket: Long): Boolean = ticket >= latestCardWriterTicket
}

internal object PortalOverviewPolicy {
    fun isSameAccountEpoch(startEpoch: Long, currentEpoch: Long): Boolean = startEpoch == currentEpoch

    /**
     * 上一次快照能否作为失败字段的回填来源。
     *
     * @param sameEpochTrusted 本进程内已在本账号代次成功读到过个人资料（因此缓存已按本代次隔离）
     * @param hasFreshProfile 本次刷新是否成功拿到个人资料
     * @param previousProfileUserId 旧快照里的学号（可能为空）
     * @param freshProfileUserId 本次个人资料里的学号（可能为空）
     *
     * 冷启动（进程刚启动、内存里没有代次绑定）时，持久化缓存只能靠学号与本次新鲜资料交叉核对；
     * 无法核对时宁可丢弃旧值，也不把可能是上一账号的余额/课表回填给当前账号。
     */
    fun canReusePrevious(
        sameEpochTrusted: Boolean,
        hasFreshProfile: Boolean,
        previousProfileUserId: String?,
        freshProfileUserId: String?,
    ): Boolean {
        val previousId = previousProfileUserId?.trim().orEmpty()
        val freshId = freshProfileUserId?.trim().orEmpty()
        if (sameEpochTrusted) {
            if (!hasFreshProfile) return true
            if (previousId.isBlank() || freshId.isBlank()) return true
            return previousId == freshId
        }
        if (!hasFreshProfile || freshId.isBlank()) return false
        return previousId == freshId
    }

    /**
     * 在借图书/一卡通查询使用的 userId：优先本次新鲜资料；仅当旧快照被判定为同一账号可信时才回退，
     * 避免退出/换号后拿旧账号学号去查当前会话。
     */
    fun resolveQueryUserId(
        freshProfileUserId: String?,
        previousProfileUserId: String?,
        previousTrusted: Boolean,
    ): String {
        val fresh = freshProfileUserId?.trim().orEmpty()
        if (fresh.isNotBlank()) return fresh
        if (!previousTrusted) return ""
        return previousProfileUserId?.trim().orEmpty()
    }

    /**
     * 只有全部来源都成功（真实成功，包括服务端明确的空列表）才允许覆盖整份加密快照并刷新时间戳；
     * 任一来源失败或需要重登时保留上一份完整快照与旧时间戳，由报告显式标记 stale/partial。
     */
    fun shouldPersist(
        failures: List<String>,
        succeededCount: Int,
        totalCount: Int,
        requiresLogin: Boolean,
    ): Boolean = totalCount > 0 &&
        failures.isEmpty() &&
        succeededCount == totalCount &&
        !requiresLogin

    fun buildReport(
        merged: PortalOverviewSnapshot,
        previousUpdatedAt: Long,
        now: Long,
        failures: List<String>,
        requiresLogin: Boolean,
        succeededCount: Int,
        totalCount: Int,
        persisted: Boolean,
    ): PortalRefreshReport {
        // 全部来源明确成功即为新鲜结果；服务端返回的真实空数据同样应覆盖旧缓存并刷新时间。
        val freshComplete = shouldPersist(failures, succeededCount, totalCount, requiresLogin)
        return PortalRefreshReport(
            snapshot = merged,
            updatedAtMillis = if (freshComplete) now else previousUpdatedAt,
            failures = failures,
            requiresLogin = requiresLogin,
            succeededCount = succeededCount,
            totalCount = totalCount,
            persisted = persisted && freshComplete,
        )
    }
}

/**
 * 持久化缓存观察范围：除了进程内的账号代次外，还绑定 CAS 登录账号标识。
 * 冷启动时账号代次从 0 重新开始，单靠代次无法识别上一进程留下的另一账号缓存。
 */
internal data class PortalCacheScope(
    val epoch: Long,
    val acceptedSinceMillis: Long,
    val coldStartOnly: Boolean,
    val initialized: Boolean,
    val ownerKey: String,
)

internal object PortalCachePolicy {
    /**
     * 首次观察某个代次只能靠落盘时写入的账号标识校验（冷启动）；
     * 本进程内观察到代次变化后，则只接受该变化时刻之后写入且属于当前账号的缓存。
     */
    fun nextScope(
        previous: PortalCacheScope?,
        epoch: Long,
        initialized: Boolean,
        ownerKey: String,
        now: Long,
    ): PortalCacheScope = when {
        previous == null -> PortalCacheScope(
            epoch = epoch,
            acceptedSinceMillis = 0L,
            coldStartOnly = true,
            initialized = initialized,
            ownerKey = ownerKey,
        )
        previous.epoch == epoch -> previous.copy(initialized = initialized, ownerKey = ownerKey)
        else -> PortalCacheScope(
            epoch = epoch,
            acceptedSinceMillis = now,
            coldStartOnly = false,
            initialized = initialized,
            ownerKey = ownerKey,
        )
    }

    fun allows(
        scope: PortalCacheScope,
        snapshotUpdatedAtMillis: Long,
        storedOwnerKey: String?,
    ): Boolean {
        if (!scope.initialized || scope.ownerKey.isBlank()) return false
        if (storedOwnerKey != scope.ownerKey) return false
        if (scope.coldStartOnly) return true
        return snapshotUpdatedAtMillis >= scope.acceptedSinceMillis
    }
}
