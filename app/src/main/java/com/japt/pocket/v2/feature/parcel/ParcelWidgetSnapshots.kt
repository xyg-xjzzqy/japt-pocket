package com.japt.pocket.v2.feature.parcel

import com.aggapp.core.model.ExpressStatus
import com.japt.pocket.v2.data.widget.PARCEL_WIDGET_PICKUP_TTL_MS
import com.japt.pocket.v2.data.widget.ParcelWidgetItem
import com.japt.pocket.v2.data.widget.ParcelWidgetSnapshot

/**
 * 把取快递页状态投影为桌面组件使用的脱敏快照。
 *
 * 这里只做业务字段选择，不持有 Android Context，也不直接刷新 AppWidget；
 * 未完成初始化时返回 null，避免冷启动尚未读出本地凭据就把桌面旧数据误清空。
 */
object ParcelWidgetSnapshots {
    private const val MAX_ITEMS = 3

    fun build(state: ParcelUiState, nowMs: Long): ParcelWidgetSnapshot? {
        if (!state.initialized) return null
        if (!state.hasAnyLoggedIn) return ParcelWidgetSnapshot(updatedAtMs = nowMs)
        // 登录已失效的平台不能用旧列表与旧取件码伪装成有效数据；只发布仍有效的平台。
        val usablePlatforms = state.platforms.values
            .filter { it.loggedIn && !it.needRelogin }
            .map { it.platform }
            .toSet()
        val usableItems = state.allItems.filter { it.platform in usablePlatforms }
        val needsAttention = state.platforms.values.any { it.loggedIn && it.needRelogin }
        val waiting = usableItems.filter { it.status == ExpressStatus.WAIT_PICKUP }
        val transit = usableItems.filter {
            it.status == ExpressStatus.IN_TRANSIT || it.status == ExpressStatus.UNKNOWN
        }
        val fetchedAtByPlatform = state.platforms.mapValues { (_, ps) -> ps.updatedAt ?: 0L }
        fun isFresh(item: com.aggapp.core.model.ExpressItem): Boolean {
            val fetchedAt = fetchedAtByPlatform[item.platform] ?: 0L
            return fetchedAt > 0L && fetchedAt <= nowMs &&
                nowMs - fetchedAt <= PARCEL_WIDGET_PICKUP_TTL_MS
        }
        // 待取优先，但任何平台刷新都不能给别的平台的旧码续期：先放仍新鲜的待取/在途，
        // 再放待隐藏的旧项占位；真正的码是否展示由组件按每项自己的时间再次校验。
        val freshWaiting = waiting.filter(::isFresh)
        val freshTransit = transit.filter(::isFresh)
        val stale = (waiting + transit).filterNot(::isFresh)
        val primary = freshWaiting + freshTransit + stale
        return ParcelWidgetSnapshot(
            updatedAtMs = state.lastRefreshAt ?: nowMs,
            waitingCount = waiting.size,
            transitCount = transit.size,
            needsAttention = needsAttention,
            items = primary.take(MAX_ITEMS).map { item ->
                ParcelWidgetItem(
                    platformLabel = item.platform.label,
                    station = item.station.trim(),
                    pickupCode = item.pickupCode?.trim()?.takeIf { it.isNotEmpty() },
                    inTransit = item.status != ExpressStatus.WAIT_PICKUP,
                    updatedAtMs = fetchedAtByPlatform[item.platform] ?: 0L,
                )
            },
        )
    }
}
