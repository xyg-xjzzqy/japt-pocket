package com.japt.pocket.v2.data.wanxiao

/**
 * 完美校园短信验证码的一次性 pending 状态（纯 JVM 可测）。
 *
 * 并发约束：每次发起发送请求都会拿到单调递增的 [SmsRequestTicket]；只有比已提交序号更新的
 * 请求才允许写入 pending，因此「先发起的慢请求」晚到不会覆盖「后发起并已完成的新验证码」。
 * 登出/换号调用 [clear] 推进代次，之后所有旧票据的 [commit] 都会被拒绝。
 */
internal data class SmsPendingCode(
    val phone: String,
    val sessionId: String,
    val appKey: String,
    val createdAtMillis: Long,
    /** 成功受理本次发码的登录域名；短信登录优先回到同一域名，避免跨网关会话不一致。 */
    val endpointHost: String = WanxiaoSmsProtocol.AUTH_PRIMARY_HOST,
)

internal data class SmsRequestTicket(
    val seq: Long,
    val generation: Long,
)

internal class SmsPendingStore(
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMillis: Long = 10 * 60_000L,
) {
    private var pending: SmsPendingCode? = null
    private var nextSeq: Long = 0L
    private var committedSeq: Long = 0L
    private var generation: Long = 0L

    @Synchronized
    fun beginRequest(): SmsRequestTicket {
        nextSeq += 1L
        return SmsRequestTicket(seq = nextSeq, generation = generation)
    }

    /** 返回值 false 表示票据已过期（登出/换号）或被更新的请求取代；两种情况下都不得覆盖 pending。 */
    @Synchronized
    fun commit(
        ticket: SmsRequestTicket,
        phone: String,
        sessionId: String,
        appKey: String,
        endpointHost: String = WanxiaoSmsProtocol.AUTH_PRIMARY_HOST,
    ): Boolean {
        if (ticket.generation != generation || ticket.seq < committedSeq) return false
        committedSeq = ticket.seq
        pending = SmsPendingCode(
            phone = phone,
            sessionId = sessionId,
            appKey = appKey,
            createdAtMillis = clock(),
            endpointHost = endpointHost,
        )
        return true
    }

    @Synchronized
    fun usable(phone: String): SmsPendingCode? {
        val current = pending ?: return null
        if (current.phone != phone) return null
        val age = clock() - current.createdAtMillis
        if (age < 0L || age > ttlMillis) return null
        return current
    }

    @Synchronized
    fun clear() {
        generation += 1L
        committedSeq = nextSeq
        pending = null
    }

    @Synchronized
    fun clearAndAdvance(): Long {
        clear()
        return generation
    }
}

/** 短信重发倒计时：按绝对截止时间计算，跨午夜/退后台都不会卡死或提前归零。 */
object SmsCooldown {
    const val DEFAULT_SECONDS: Int = 60

    fun deadlineAfter(nowMillis: Long, durationSeconds: Int = DEFAULT_SECONDS): Long =
        nowMillis + durationSeconds.coerceAtLeast(0).toLong() * 1_000L

    fun remainingMillis(deadlineMillis: Long, nowMillis: Long): Long =
        (deadlineMillis - nowMillis).coerceAtLeast(0L)

    fun remainingSeconds(deadlineMillis: Long, nowMillis: Long): Int {
        val ms = remainingMillis(deadlineMillis, nowMillis)
        return ((ms + 999L) / 1_000L).toInt()
    }
}
