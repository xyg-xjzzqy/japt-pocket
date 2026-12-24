package com.japt.pocket.v2.feature.qzxy

/**
 * 水控写操作/扫码绑定的单飞闸门。
 *
 * 只有当前票据的持有者可以释放忙碌态；旧协程即使晚到、重复执行 finally，
 * 也不能清掉后来操作持有的状态。调用方仍须配合账号代次与原仓库代次校验。
 */
internal class QzxyOperationGate {
    private var nextId = 0L
    private var activeId: Long? = null

    @Synchronized
    fun begin(): Long? {
        if (activeId != null) return null
        nextId += 1L
        activeId = nextId
        return nextId
    }

    @Synchronized
    fun isOwner(ticket: Long): Boolean = activeId == ticket

    @Synchronized
    fun release(ticket: Long): Boolean {
        if (activeId != ticket) return false
        activeId = null
        return true
    }

    @Synchronized
    fun clear() {
        activeId = null
    }
}

internal const val QZXY_CANDIDATE_CODE_TTL_MILLIS = 3 * 60 * 1000L

/** 候选使用码只保存服务端回包时的余量；到期后不得继续领取或重新展示旧码。 */
internal data class QzxyCandidateCode(
    val code: String,
    val remainTimes: Int?,
    val issuedAtMillis: Long,
    val expiresAtMillis: Long,
) {
    fun isActiveAt(nowMillis: Long): Boolean = nowMillis < expiresAtMillis

    fun remainingValidityMs(nowMillis: Long): Long =
        (expiresAtMillis - nowMillis).coerceAtLeast(0L)
}

internal fun issueQzxyCandidateCode(
    code: String,
    remainTimes: Int?,
    nowMillis: Long,
    ttlMillis: Long = QZXY_CANDIDATE_CODE_TTL_MILLIS,
): QzxyCandidateCode {
    require(ttlMillis > 0L) { "候选使用码有效期必须为正数" }
    return QzxyCandidateCode(
        code = code,
        remainTimes = remainTimes,
        issuedAtMillis = nowMillis,
        expiresAtMillis = nowMillis + ttlMillis,
    )
}
