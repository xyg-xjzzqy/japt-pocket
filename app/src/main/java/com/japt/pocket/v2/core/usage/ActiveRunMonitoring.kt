package com.japt.pocket.v2.core.usage

/** 一次只读设备状态探测得到的证据；UNKNOWN 绝不等同于已经停止。 */
enum class ActiveRunObservation {
    RUNNING,
    STOPPED,
    UNKNOWN,
}

/** 供用水页面展示的只读探测状态；activeKey 用于阻止上一台设备的结果污染新订单。 */
data class ActiveRunDetection(
    val activeKey: String? = null,
    val checking: Boolean = false,
    val confirmedStopped: Boolean = false,
    val lastObservation: ActiveRunObservation? = null,
    val lastCheckedAtMillis: Long? = null,
)

internal data class StopConfirmationEvidence(
    val consecutiveStopped: Int = 0,
    val confirmedStopped: Boolean = false,
)

/**
 * 只有连续两次独立探测都明确返回 STOPPED 才确认设备已关闭。
 * 确认前，RUNNING 或 UNKNOWN 都会打断连续证据；确认后，UNKNOWN 不清除结论，
 * 但明确的 RUNNING 必须撤销确认，避免设备被重新启动后界面仍停留在“已停止”。
 */
internal fun advanceStopEvidence(
    previous: StopConfirmationEvidence,
    observation: ActiveRunObservation,
    requiredConfirmations: Int = 2,
): StopConfirmationEvidence {
    val required = requiredConfirmations.coerceAtLeast(1)
    if (observation == ActiveRunObservation.UNKNOWN) {
        return if (previous.confirmedStopped) previous else StopConfirmationEvidence()
    }
    if (observation == ActiveRunObservation.RUNNING) return StopConfirmationEvidence()
    val count = (previous.consecutiveStopped + 1).coerceAtMost(required)
    return StopConfirmationEvidence(
        consecutiveStopped = count,
        confirmedStopped = count >= required,
    )
}

/** 回到前台时只恢复同一活跃单的已确认结论；后续探测仍须继续，不能把它当成终态。 */
internal fun resumeStopEvidence(
    detection: ActiveRunDetection,
    activeKey: String?,
    requiredConfirmations: Int = 2,
): StopConfirmationEvidence {
    if (activeKey == null || detection.activeKey != activeKey || !detection.confirmedStopped) {
        return StopConfirmationEvidence()
    }
    val required = requiredConfirmations.coerceAtLeast(1)
    return StopConfirmationEvidence(consecutiveStopped = required, confirmedStopped = true)
}

internal fun activeProbeDelayMs(observation: ActiveRunObservation, consecutiveUnknowns: Int): Long {
    if (observation != ActiveRunObservation.UNKNOWN) return 4_000L
    val exp = consecutiveUnknowns.coerceIn(1, 3)
    return (4_000L shl exp).coerceAtMost(30_000L)
}
