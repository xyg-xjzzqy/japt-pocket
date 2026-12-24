package com.japt.pocket.v2.feature.parcel

import com.aggapp.core.model.ExpressDetail
import com.aggapp.core.model.ExpressItem
import com.aggapp.core.model.ExpressStatus
import com.aggapp.core.model.IdentityCode
import com.aggapp.core.model.Platform
import com.japt.pocket.v2.domain.parcel.ParcelCapabilities
import com.japt.pocket.v2.domain.parcel.ParcelErrorKind
import com.japt.pocket.v2.domain.parcel.ParcelFailure
import com.japt.pocket.v2.domain.parcel.ParcelFilter
import com.japt.pocket.v2.domain.parcel.ParcelMergePolicy

/** 全量（未过滤）精确状态计数 + 各 tab 计数。 */
data class ParcelCounts(
    val total: Int = 0,
    val waitPickup: Int = 0,
    val inTransit: Int = 0,
    val picked: Int = 0,
    val timeout: Int = 0,
    val unknown: Int = 0,
) {
    fun of(status: ExpressStatus): Int = when (status) {
        ExpressStatus.WAIT_PICKUP -> waitPickup
        ExpressStatus.IN_TRANSIT -> inTransit
        ExpressStatus.PICKED -> picked
        ExpressStatus.TIMEOUT -> timeout
        ExpressStatus.UNKNOWN -> unknown
    }

    fun forFilter(filter: ParcelFilter): Int = when (filter) {
        ParcelFilter.WAIT_PICKUP -> waitPickup
        ParcelFilter.IN_TRANSIT -> inTransit + unknown
        ParcelFilter.PICKED -> picked + timeout
        ParcelFilter.ALL -> total
    }

    companion object {
        fun from(items: List<ExpressItem>): ParcelCounts {
            var wait = 0
            var transit = 0
            var picked = 0
            var timeout = 0
            var unknown = 0
            for (item in items) {
                when (item.status) {
                    ExpressStatus.WAIT_PICKUP -> wait++
                    ExpressStatus.IN_TRANSIT -> transit++
                    ExpressStatus.PICKED -> picked++
                    ExpressStatus.TIMEOUT -> timeout++
                    ExpressStatus.UNKNOWN -> unknown++
                }
            }
            return ParcelCounts(
                total = items.size,
                waitPickup = wait,
                inTransit = transit,
                picked = picked,
                timeout = timeout,
                unknown = unknown,
            )
        }
    }
}

/** 单平台状态：失败时保留上一次成功的 items/updatedAt，仅新增 error（及可能的 needRelogin）。 */
data class ParcelPlatformState(
    val platform: Platform,
    val loggedIn: Boolean = false,
    val supportsList: Boolean = false,
    val supportsDetail: Boolean = false,
    val supportsIdentityCode: Boolean = true,
    val supportsPickupCode: Boolean = false,
    /** 顺丰详情为“可尝试、null 回退摘要”的尽力而为模式。 */
    val detailIsBestEffort: Boolean = false,
    val loading: Boolean = false,
    /** 该平台最近一次成功拉取的列表（已去重）；刷新失败不会清空。 */
    val items: List<ExpressItem> = emptyList(),
    /** 是否至少成功完成过一次列表刷新（成功空列表才允许显示“暂无包裹”）。 */
    val loadedOnce: Boolean = false,
    val updatedAt: Long? = null,
    val error: ParcelFailure? = null,
    val needRelogin: Boolean = false,
) {
    /** 京东等无列表能力的平台：UI 应展示能力边界说明，而不是空列表。 */
    val listUnsupported: Boolean get() = !supportsList

    /** 已成功加载且确实为空（区别于未加载、失败、无能力）。 */
    val isEmptySuccess: Boolean get() = supportsList && loggedIn && loadedOnce && items.isEmpty()
}

/** 按能力矩阵构建一个平台的初始状态。 */
fun platformState(platform: Platform, loggedIn: Boolean = false): ParcelPlatformState {
    val cap = ParcelCapabilities.of(platform)
    return ParcelPlatformState(
        platform = platform,
        loggedIn = loggedIn,
        supportsList = cap.supportsExpressList,
        supportsDetail = cap.supportsDetail,
        supportsIdentityCode = cap.supportsIdentityCode,
        supportsPickupCode = cap.supportsPickupCode,
        detailIsBestEffort = cap.detailIsBestEffort,
    )
}

/** 四平台固定顺序（PDD、TAOBAO、JD、SF）的初始状态表。 */
fun defaultPlatformStates(): Map<Platform, ParcelPlatformState> =
    Platform.entries.associateWith { platformState(it) }

/** 详情弹窗状态：detail==null 且 fallbackToSummary==true 时，UI 用 item 既有字段渲染摘要。 */
data class ParcelDetailUi(
    val item: ExpressItem,
    val loading: Boolean = true,
    val detail: ExpressDetail? = null,
    val fallbackToSummary: Boolean = false,
    val notice: String? = null,
)

/** 身份码弹窗状态：expired==true 时 code 已清空、remainingSeconds==0，需用户重新获取。 */
data class ParcelIdentityUi(
    val platform: Platform,
    val loading: Boolean = true,
    val code: IdentityCode? = null,
    val expireAt: Long? = null,
    /** 剩余秒数（向上取整）；null 表示平台未给出有效期，不做倒计时。 */
    val remainingSeconds: Int? = null,
    val expired: Boolean = false,
    val error: String? = null,
)

/** 取件码弹窗状态：code 为空且 loading==false 时展示 notice。 */
data class ParcelPickupUi(
    val item: ExpressItem,
    val loading: Boolean = true,
    val code: String? = null,
    val qrContent: String? = null,
    /** true 表示直接取自卡片列表字段（含顺丰校园件），未额外请求平台。 */
    val fromCache: Boolean = false,
    val notice: String? = null,
)

/** 一次性提示（Snackbar）：id 单调递增，UI 可用作 key 避免相同文案不重复弹出。 */
data class ParcelMessage(
    val id: Long,
    val text: String,
    val platform: Platform? = null,
    val kind: ParcelErrorKind? = null,
)

/**
 * 取快递页不可变状态。
 * 顶层 items/counts/errors/loading 等均由 platforms + selectedFilter 派生（见 [reduced]）。
 */
data class ParcelUiState(
    /** 是否已完成首次本地凭据读取（此前 UI 可显示骨架屏，避免闪“未登录”）。 */
    val initialized: Boolean = false,
    /** 任一平台正在刷新。 */
    val loading: Boolean = false,
    /** 正在刷新的平台集合。 */
    val refreshingPlatforms: Set<Platform> = emptySet(),
    /** 四平台固定顺序；每平台独立保存登录态、能力、加载、列表、错误。 */
    val platforms: Map<Platform, ParcelPlatformState> = defaultPlatformStates(),
    /** 已去重的全部平台包裹（不受 tab 过滤影响）。 */
    val allItems: List<ExpressItem> = emptyList(),
    /** 当前选中 tab 过滤后的列表，UI 直接渲染。 */
    val items: List<ExpressItem> = emptyList(),
    val counts: ParcelCounts = ParcelCounts(),
    val selectedFilter: ParcelFilter = ParcelFilter.WAIT_PICKUP,
    /** 各平台最近一次列表刷新失败（= platforms[p].error，便于卡片逐条展示）。 */
    val errors: Map<Platform, ParcelFailure> = emptyMap(),
    /** 凭据需重新登录的平台（会话健康检查或本次请求判定的并集）。 */
    val expiredCredentialPlatforms: Set<Platform> = emptySet(),
    val detail: ParcelDetailUi? = null,
    val identityCode: ParcelIdentityUi? = null,
    val pickupCode: ParcelPickupUi? = null,
    val message: ParcelMessage? = null,
    /** 最近一次有平台成功刷新的时间。 */
    val lastRefreshAt: Long? = null,
    /** 限频后的全局冷却剩余秒数（仅用于提示与跳过自动刷新；手动 refresh(force=true) 可立即重试）。 */
    val cooldownRemainingSeconds: Int = 0,
) {
    val loggedInPlatforms: Set<Platform>
        get() = platforms.values.filter { it.loggedIn }.map { it.platform }.toSet()

    /** 已登录且有列表能力的平台（自动刷新/手动刷新目标）。 */
    val listPlatformsLoggedIn: List<Platform>
        get() = platforms.values.filter { it.loggedIn && it.supportsList }.map { it.platform }

    val hasAnyLoggedIn: Boolean
        get() = platforms.values.any { it.loggedIn }
}

/**
 * 由各平台列表与当前过滤条件重算派生字段。纯函数，ViewModel 每次改动平台/过滤条件后调用。
 */
fun ParcelUiState.reduced(): ParcelUiState {
    val ordered = Platform.entries.associateWith { p -> platforms[p] ?: platformState(p) }
    val merged = ParcelMergePolicy.dedupe(Platform.entries.flatMap { ordered.getValue(it).items })
    return copy(
        platforms = ordered,
        allItems = merged,
        items = ParcelMergePolicy.filter(merged, selectedFilter),
        counts = ParcelCounts.from(merged),
        loading = ordered.values.any { it.loading },
        refreshingPlatforms = ordered.values.filter { it.loading }.map { it.platform }.toSet(),
        errors = ordered.values.mapNotNull { ps -> ps.error?.let { ps.platform to it } }.toMap(),
        expiredCredentialPlatforms = ordered.values
            .filter { it.loggedIn && it.needRelogin }
            .map { it.platform }
            .toSet(),
    )
}
