package com.japt.pocket.v2.data.library

/**
 * 账号级请求门闩：每次账号/连接状态变化都递增 generation，旧协程即使晚到也无法匹配。
 * 放在 data/library 下供图书馆与物流两个模块共用，避免触碰 core/network。
 */
class AccountEpochGuard<E : Any>(
    initialEpoch: E? = null,
    initiallyActive: Boolean = false,
) {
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
