package com.japt.pocket.v2.feature.parcel.data

import com.aggapp.core.model.Credential
import com.aggapp.core.model.ExpressDetail
import com.aggapp.core.model.ExpressItem
import com.aggapp.core.model.IdentityCode
import com.aggapp.core.model.PickupCode
import com.aggapp.core.model.Platform
import com.aggapp.platform.api.PlatformAdapter
import com.japt.pocket.v2.domain.controlplane.ControlPlaneGateway
import com.japt.pocket.v2.domain.controlplane.ControlPlaneModuleIds
import com.japt.pocket.v2.domain.controlplane.ModuleWriteBlockedException
import com.japt.pocket.v2.domain.parcel.ParcelCapabilities
import com.japt.pocket.v2.domain.parcel.ParcelErrorKind
import com.japt.pocket.v2.domain.parcel.ParcelErrorPolicy
import com.japt.pocket.v2.domain.parcel.ParcelFailure
import com.japt.pocket.v2.domain.parcel.ParcelListBatch
import com.japt.pocket.v2.domain.parcel.ParcelListBatchSource
import com.japt.pocket.v2.domain.parcel.ParcelListMetadata
import com.japt.pocket.v2.domain.parcel.ParcelMergePolicy
import com.japt.pocket.v2.domain.parcel.ParcelPickupPolicy
import com.japt.pocket.v2.domain.parcel.ParcelResult
import com.japt.pocket.v2.domain.parcel.ParcelTimeouts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 取快递数据仓库：只做薄封装 + 统一超时 + 错误分类，不缓存业务数据
 * （内存旧数据保留由 ViewModel 负责），不修改任何后端适配器。
 *
 * 约定：所有 suspend 方法都不抛业务异常，返回 [ParcelResult]；仅当调用方协程被取消时透传 CancellationException。
 * 绝不打印、记录或回传任何响应体、Cookie、token、手机号；失败只保留白名单分类与中文文案。
 */
@Singleton
class ParcelRepository internal constructor(
    private val adaptersProvider: () -> Map<Platform, PlatformAdapter>,
    private val controlPlane: ControlPlaneGateway = ControlPlaneGateway.PASS_THROUGH,
) {
    @Inject
    constructor(
        registry: PlatformRegistry,
        controlPlane: ControlPlaneGateway,
    ) : this({ registry.adapters }, controlPlane)

    /** 仅供单测注入假适配器；生产由 Hilt 走上面的 PlatformRegistry 构造。 */
    internal constructor(adapters: Map<Platform, PlatformAdapter>) : this({ adapters }, ControlPlaneGateway.PASS_THROUGH)

    private val adapters: Map<Platform, PlatformAdapter> get() = adaptersProvider()

    fun capabilities(platform: Platform): ParcelCapabilities = ParcelCapabilities.of(platform)

    fun supportsExpressList(platform: Platform): Boolean =
        ParcelCapabilities.of(platform).supportsExpressList

    /** 仅返回当前实际注册了适配器的平台（固定顺序 PDD、TAOBAO、JD、SF，跳过缺失项）。 */
    fun availablePlatforms(): List<Platform> =
        Platform.entries.filter { adapters.containsKey(it) }

    /**
     * 拉取单平台包裹列表（自动翻页聚合）。
     * 无列表能力的平台（JD）返回 [ParcelErrorKind.UNSUPPORTED]，绝不以空列表伪装成功。
     * 单页失败即整体失败并保留旧数据；PDD 自动翻页耗时较长，单独给 45s 预算。
     */
    suspend fun fetchExpressList(platform: Platform, credential: Credential): ParcelResult<List<ExpressItem>> {
        val cap = ParcelCapabilities.of(platform)
        if (!cap.supportsExpressList) {
            return ParcelResult.Failure(ParcelFailure(platform, ParcelErrorKind.UNSUPPORTED))
        }
        if (!credential.isUsableFor(platform)) {
            return ParcelResult.Failure(ParcelFailure(platform, ParcelErrorKind.NEED_RELOGIN))
        }
        return when (val r = execute(platform, ParcelTimeouts.list(platform)) { adapter ->
            fetchAllPages(platform, adapter, credential)
        }) {
            is ParcelResult.Failure -> r
            is ParcelResult.Success -> {
                val batch = r.value
                ParcelResult.Success(
                    ParcelMergePolicy.dedupe(batch.items).map { normalize(platform, it) },
                    ParcelListMetadata(
                        pagesFetched = batch.pagesFetched,
                        truncated = batch.truncated,
                    ),
                )
            }
        }
    }

    /**
     * 拉取单个包裹详情。
     * JD 不支持 → UNSUPPORTED；SF 尽力而为，适配器捕获异常后返回 null，这里统一归一为 Success(null)，
     * 由 ViewModel/UI 回退到卡片摘要；PDD/TAOBAO 返回 null 也归一为 Success(null)。
     */
    suspend fun fetchDetail(
        platform: Platform,
        credential: Credential,
        item: ExpressItem,
    ): ParcelResult<ExpressDetail?> {
        val cap = ParcelCapabilities.of(platform)
        if (!cap.supportsDetail && !cap.detailIsBestEffort) {
            return ParcelResult.Failure(ParcelFailure(platform, ParcelErrorKind.UNSUPPORTED))
        }
        if (!credential.isUsableFor(platform)) {
            return ParcelResult.Failure(ParcelFailure(platform, ParcelErrorKind.NEED_RELOGIN))
        }
        return execute(platform, ParcelTimeouts.detail(platform)) { adapter -> adapter.fetchDetail(credential, item) }
    }

    /**
     * 获取身份码（四平台均支持；内部会选择刷新/展示已缓存的码，并受平台自身最小刷新间隔限制）。
     */
    suspend fun fetchIdentityCode(platform: Platform, credential: Credential): ParcelResult<IdentityCode> {
        if (!ParcelCapabilities.of(platform).supportsIdentityCode) {
            return ParcelResult.Failure(ParcelFailure(platform, ParcelErrorKind.UNSUPPORTED))
        }
        if (!credential.isUsableFor(platform)) {
            return ParcelResult.Failure(ParcelFailure(platform, ParcelErrorKind.NEED_RELOGIN))
        }
        return execute(platform, ParcelTimeouts.IDENTITY_MS) { adapter -> adapter.fetchIdentityCode(credential) }
    }

    /**
     * 查询单个包裹的取件码。PDD/TAOBAO 支持；SF 仅校园模版可尝试（其余返回 null）；
     * JD 不支持 → UNSUPPORTED。返回 null 表示平台没有给出可用取件码，由调用方提示。
     */
    suspend fun fetchPickupCode(platform: Platform, credential: Credential, item: ExpressItem): ParcelResult<PickupCode?> {
        if (!ParcelCapabilities.of(platform).supportsPickupCode) {
            return ParcelResult.Failure(ParcelFailure(platform, ParcelErrorKind.UNSUPPORTED))
        }
        if (!credential.isUsableFor(platform)) {
            return ParcelResult.Failure(ParcelFailure(platform, ParcelErrorKind.NEED_RELOGIN))
        }
        val result = execute(platform, ParcelTimeouts.pickupCode(platform)) { adapter ->
            adapter.fetchPickupCode(credential, item.id)
        }
        return when (result) {
            is ParcelResult.Failure -> result
            is ParcelResult.Success -> {
                val value = result.value
                // 平台提示（如“取件码已过期”）不是取件码，但需要交给上层展示为 notice；
                // 只有既不是真码、也不是可展示提示的掩码/空串才在数据层折叠为 null。
                if (value == null || (
                        ParcelPickupPolicy.usableCode(value.code) == null &&
                            ParcelPickupPolicy.unavailableNotice(value.code) == null
                        )
                ) {
                    ParcelResult.Success(null)
                } else {
                    ParcelResult.Success(value)
                }
            }
        }
    }

    /**
     * 手动健康检查：仅由 ViewModel 的显式检查调用，绝不参与首页自动刷新。
     * 返回 true=会话仍有效；false=已知失效；Failure=检查本身失败（网络/解析等，不代表失效）。
     */
    suspend fun checkAlive(platform: Platform, credential: Credential): ParcelResult<Boolean> {
        if (!credential.isUsableFor(platform)) {
            return ParcelResult.Failure(ParcelFailure(platform, ParcelErrorKind.NEED_RELOGIN))
        }
        // 部分适配器的 checkAlive 会对“登录失效”直接抛 NeedRelogin，这属于确定失效而非检查失败。
        return when (val alive = execute(platform, ParcelTimeouts.ALIVE_MS) { adapter -> adapter.checkAlive(credential) }) {
            is ParcelResult.Success -> ParcelResult.Success(alive.value)
            is ParcelResult.Failure ->
                if (alive.error.kind == ParcelErrorKind.NEED_RELOGIN) ParcelResult.Success(false) else alive
        }
    }

    private fun moduleIdFor(platform: Platform): String = when (platform) {
        Platform.PDD -> ControlPlaneModuleIds.PARCEL_PDD
        Platform.TAOBAO -> ControlPlaneModuleIds.PARCEL_TAOBAO
        Platform.JD -> ControlPlaneModuleIds.PARCEL_JD
        Platform.SF -> ControlPlaneModuleIds.PARCEL_SF
    }

    /**
     * 带超时的统一执行壳：适配器抛出的业务异常在此分类；超时转为 TIMEOUT；
     * 调用方取消原样透传，避免把取消误报成错误。
     */
    private suspend fun <T> execute(
        platform: Platform,
        timeoutMillis: Long,
        block: suspend (PlatformAdapter) -> T,
    ): ParcelResult<T> {
        val policy = controlPlane.policyFor(moduleIdFor(platform))
        if (policy.isRouteBlocked) {
            return ParcelResult.Failure(
                ParcelFailure(
                    platform = platform,
                    kind = ParcelErrorKind.UNSUPPORTED,
                    overrideMessage = ModuleWriteBlockedException.buildBlockedMessage(policy),
                ),
            )
        }
        val adapter = adapters[platform]
            ?: return ParcelResult.Failure(ParcelFailure(platform, ParcelErrorKind.UNSUPPORTED))
        return try {
            ParcelResult.Success(withTimeout(timeoutMillis) { block(adapter) })
        } catch (e: TimeoutCancellationException) {
            ParcelResult.Failure(ParcelErrorPolicy.classify(platform, e))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ParcelResult.Failure(ParcelErrorPolicy.classify(platform, e))
        }
    }

    /**
     * 翻页聚合：优先使用适配器自有的完整批次（拼多多需在同一批次内独立合并两个数据源，
     * 避免网点已取列表被通用去重误判为“下一页无新增”）。普通适配器从第 1 页逐页请求，
     * 直到空页、不足一页或整页没有新键；任一页失败仍由 [execute] 整体分类，不降级成残缺成功。
     */
    private suspend fun fetchAllPages(
        platform: Platform,
        adapter: PlatformAdapter,
        credential: Credential,
    ): ParcelListBatch {
        if (adapter is ParcelListBatchSource) {
            return adapter.fetchExpressListBatch(credential)
        }
        val maxPages = MAX_PAGES
        val out = ArrayList<ExpressItem>()
        val seenKeys = HashSet<String>()
        var page = 1
        var pagesFetched = 0
        var truncated = false
        while (page <= maxPages) {
            val current = adapter.fetchExpressList(credential, page)
            pagesFetched++
            if (current.isEmpty()) return ParcelListBatch(out, pagesFetched)
            // 后端若忽略 page 参数重复返回同一页，立即停止，避免白白翻满 20 页。
            var addedNew = false
            for (item in current) {
                val key = ParcelMergePolicy.keyOf(item) ?: continue
                if (seenKeys.add(key)) {
                    addedNew = true
                    out.add(item)
                }
            }
            if (!addedNew) return ParcelListBatch(out, pagesFetched)
            if (current.size < pageSizeHint(platform)) return ParcelListBatch(out, pagesFetched)
            page++
        }
        // 只有“第 MAX_PAGES 页仍是满页且全员新增”才会走到这里；明确标记不完整，调用方不得当成全集。
        if (pagesFetched >= maxPages && page > maxPages) truncated = true
        return ParcelListBatch(out, pagesFetched, truncated)
    }

    /** 仅用于判断“是否可能还有下一页”的页大小提示。 */
    private fun pageSizeHint(platform: Platform): Int = when (platform) {
        Platform.PDD -> PDD_PAGE_HINT
        else -> 10
    }

    /** 兜底归一化：补齐平台字段并清理不可用的脱敏取件码占位（***）。 */
    private fun normalize(platform: Platform, item: ExpressItem): ExpressItem {
        val code = ParcelPickupPolicy.usableCode(item.pickupCode)
        val fixed = when {
            item.platform != platform -> item.copy(platform = platform)
            else -> item
        }
        return if (code == item.pickupCode) fixed else fixed.copy(pickupCode = code, pickupCodeSource = null)
    }

    private companion object {
        /** 通用适配器（淘宝/顺丰）的安全上限；拼多多的上限由适配器内部批次独立管理。 */
        const val MAX_PAGES = 100

        /** 拼多多每页 20 条。 */
        const val PDD_PAGE_HINT = 20
    }
}

/** 凭据必须是该平台的且 token 非空，否则视为需要重新登录。 */
internal fun Credential.isUsableFor(platform: Platform): Boolean =
    this.platform == platform && token.isNotBlank()
