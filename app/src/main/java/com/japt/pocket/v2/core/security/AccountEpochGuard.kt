package com.japt.pocket.v2.core.security

/**
 * 账号级请求门闩：每次账号/连接状态变化都递增 generation，旧协程即使晚到也无法匹配。
 * 作为与业务无关的并发门闩，放在 core.security 供图书馆、物流及其他账号级模块共用。
 */
class AccountEpochGuard<E : Any>(
    initialEpoch: E? = null,
    initiallyActive: Boolean = false,
) {
    @ConsistentCopyVisibility
    data class Token<E : Any> internal constructor(
        val generation: Long,
        val epoch: E?,
        val active: Boolean,
    )

    private var generation: Long = 0L
    private var epoch: E? = initialEpoch
    private var active: Boolean = initiallyActive && initialEpoch != null

    @Synchronized
    fun reset(newEpoch: E?, activeNow: Boolean): Token<E> {
        generation += 1
        epoch = newEpoch
        active = activeNow && newEpoch != null
        return Token(generation, epoch, active)
    }

    @Synchronized
    fun capture(): Token<E> = Token(generation, epoch, active)

    @Synchronized
    fun isCurrent(token: Token<E>): Boolean =
        token.active && active && token.generation == generation && token.epoch == epoch

    @Synchronized
    fun currentEpoch(): E? = if (active) epoch else null
}
