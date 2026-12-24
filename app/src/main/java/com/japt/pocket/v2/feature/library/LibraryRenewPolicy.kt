package com.japt.pocket.v2.feature.library

/**
 * 一条在借记录的续借阶段。只要仍在该 map 中，对应按钮就必须保持禁用：
 * - [SUBMITTING]：非幂等的续借写请求在途；
 * - [REFRESHING]：服务端已确认成功，正在等待续借后的在借列表快照；
 * - [AWAITING_SYNC]：接口没有给出确定结果或续借后的同步失败，需等一次新的成功同步再解锁。
 */
enum class LibRenewalPhase {
    SUBMITTING,
    REFRESHING,
    AWAITING_SYNC,
}

/** 纯状态机：只描述续借锁的生命周期，不发起网络请求，也不做自动重试。 */
data class LibRenewalState(
    val phases: Map<String, LibRenewalPhase> = emptyMap(),
) {
    /** 同一 key 已有任何阶段的锁时拒绝再次进入，覆盖连点、并发点击和刷新期间重复提交。 */
    fun begin(key: String): LibRenewalState? =
        if (key in phases) null else copy(phases = phases + (key to LibRenewalPhase.SUBMITTING))

    /**
     * 续借写请求结束后的状态：
     * - true：仍需一次续借后的刷新，保持锁定；
     * - false：服务端明确拒绝，可解锁让用户修改选择；
     * - null：结果待核对，不自动重试，也不立即解锁，等待新的列表同步。
     */
    fun onRenewResult(key: String, ok: Boolean?): LibRenewalState = when {
        key !in phases -> this
        ok == true -> copy(phases = phases + (key to LibRenewalPhase.REFRESHING))
        ok == false -> copy(phases = phases - key)
        else -> copy(phases = phases + (key to LibRenewalPhase.AWAITING_SYNC))
    }

    /** 写请求异常/被取消时，请求可能已经到达服务端；保守地保持锁定直到成功同步。 */
    fun onRenewUncertain(key: String): LibRenewalState =
        if (key in phases) copy(phases = phases + (key to LibRenewalPhase.AWAITING_SYNC)) else this

    /** 续借后的刷新完成：成功反映服务端后解锁，失败则转入待同步状态而不是放开重复续借。 */
    fun onRenewSyncSettled(key: String, refreshed: Boolean): LibRenewalState = when {
        key !in phases -> this
        refreshed -> copy(phases = phases - key)
        else -> copy(phases = phases + (key to LibRenewalPhase.AWAITING_SYNC))
    }

    /**
     * 只清理由本次刷新开始前就已处于 [LibRenewalPhase.AWAITING_SYNC] 的记录。
     * 在续借结果返回前启动的旧刷新不包含本次结果，不能用它来错误解锁。
     */
    fun onRefreshSucceeded(reconciledKeys: Set<String>): LibRenewalState {
        if (reconciledKeys.isEmpty()) return this
        val remaining = phases.filterNot { (key, phase) ->
            phase == LibRenewalPhase.AWAITING_SYNC && key in reconciledKeys
        }
        return if (remaining.size == phases.size) this else copy(phases = remaining)
    }

    fun awaitingSyncKeys(): Set<String> =
        phases.filterValues { it == LibRenewalPhase.AWAITING_SYNC }.keys
}

enum class LibRenewalRefreshPlan {
    /** 没有刷新在途：立即发起一次续借后的新刷新。 */
    START_FRESH,

    /** 已有刷新在途：先等它结束，再发起（或接管）一次新的刷新，不能把 null 当完成。 */
    WAIT_THEN_START_FRESH,
}

fun planLibRenewalRefresh(hasRefreshInFlight: Boolean): LibRenewalRefreshPlan =
    if (hasRefreshInFlight) LibRenewalRefreshPlan.WAIT_THEN_START_FRESH else LibRenewalRefreshPlan.START_FRESH
