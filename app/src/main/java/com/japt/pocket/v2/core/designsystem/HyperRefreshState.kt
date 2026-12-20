package com.japt.pocket.v2.core.designsystem

/**
 * 下拉刷新手势/生命周期的纯 Kotlin 状态机（不依赖 Compose / Android，可在 JVM 单测中直接验证）。
 *
 * 关键约束：
 * - 距离单位由调用方决定（Compose 传 px）；[triggerDistance] 是手指实际下拉的触发阈值；
 * - 拖动时视觉位移按 [dragScale] 阻尼，超过阈值后按 [overpullScale] 进一步阻尼，避免无限拉伸；
 * - 只有松手时越过阈值才发一次刷新请求；未达阈值直接进入回弹；
 * - 刷新态只由真实 loading=true 或真实 Job 接受而进入，绝不为“看起来像在刷新”而定时旋转；
 * - 每个请求有单调递增的 requestId，旧任务完成/超时都不能关闭后来者的指示器。
 */
class HyperRefreshState(
    val triggerDistance: Float,
    val dragScale: Float = DEFAULT_DRAG_SCALE,
    val overpullScale: Float = DEFAULT_OVERPULL_SCALE,
    maxOverscrollFraction: Float = DEFAULT_MAX_OVERSCROLL_FRACTION,
) {
    enum class Phase {
        /** 无下拉，不拦截列表滚动。 */
        Idle,
        /** 手指正在下拉（或下拉后反向回推）。 */
        Dragging,
        /** 松手后正在回弹/收回，动画仍在进行。 */
        Releasing,
        /** 已越过阈值并发出请求，但还没观察到真实 loading=true / 真实 Job。 */
        AwaitingRefresh,
        /** 真实请求仍在执行，指示器保持并旋转。 */
        Refreshing,
    }

    sealed interface Release {
        data object None : Release
        data object Retract : Release
        data class AwaitRefresh(val requestId: Long) : Release
    }

    init {
        require(triggerDistance > 0f) { "triggerDistance must be > 0" }
        require(dragScale in 0f..1f) { "dragScale must be in 0..1" }
        require(overpullScale >= 0f) { "overpullScale must be >= 0" }
        require(maxOverscrollFraction >= 0f) { "maxOverscrollFraction must be >= 0" }
    }

    /** 内部/动画使用的原始下拉距离（手指位移单位）。 */
    var pullDistance: Float = 0f
        private set

    var phase: Phase = Phase.Idle
        private set

    /** 当前（或最近一次）请求的编号；仅在 [Phase.AwaitingRefresh]/[Phase.Refreshing] 有效。 */
    var activeRequestId: Long = 0L
        private set

    private var nextRequestId: Long = 0L
    private val maxPullDistance: Float = triggerDistance * (1f + maxOverscrollFraction)

    /** 实际绘制位移：拖动阶段约 1:1 的 85%，超过阈值后进一步阻尼。 */
    val visualOffset: Float
        get() = when {
            pullDistance <= triggerDistance -> (pullDistance * dragScale).coerceAtLeast(0f)
            else -> triggerDistance * dragScale +
                ((pullDistance - triggerDistance).coerceAtMost(maxPullDistance - triggerDistance) * overpullScale)
        }

    /** 0..1，用于绘制拖动进度环；阈值处恰为 1。 */
    val dragProgress: Float
        get() = (pullDistance / triggerDistance).coerceIn(0f, 1f)

    /** 回弹/吸附动画的目标原始距离；Idle/Dragging 无动画。 */
    fun animationTarget(): Float? = when (phase) {
        Phase.Releasing -> 0f
        Phase.AwaitingRefresh, Phase.Refreshing -> triggerDistance
        Phase.Idle, Phase.Dragging -> null
    }

    /**
     * 嵌套滚动在子列表到顶后仍有向下可用位移时调用（deltaY > 0）。
     * @return 实际消费的向下位移（原始手指 px），供 NestedScrollConnection 返回。
     */
    fun onPull(deltaY: Float): Float {
        if (deltaY <= 0f) return 0f
        if (phase != Phase.Idle && phase != Phase.Dragging) return 0f
        val old = pullDistance
        val next = (old + deltaY).coerceAtMost(maxPullDistance)
        val accepted = next - old
        if (accepted > 0f) {
            pullDistance = next
            phase = Phase.Dragging
        }
        return accepted
    }

    /**
     * 手指尚未抬起、反向向上推回时调用（deltaY < 0）。
     * @return 消费的负向位移；为 0 时不消费，剩余位移交给列表。
     */
    fun onReverseDrag(deltaY: Float): Float {
        if (deltaY >= 0f || phase != Phase.Dragging || pullDistance <= 0f) return 0f
        val old = pullDistance
        val next = (old + deltaY).coerceAtLeast(0f)
        pullDistance = next
        if (next <= 0f) {
            phase = Phase.Idle
        }
        return next - old // 负数
    }

    /** 手指抬起（NestedScrollConnection.onPreFling）时结算一次。 */
    fun onRelease(): Release {
        if (phase != Phase.Dragging) return Release.None
        return if (pullDistance >= triggerDistance) {
            activeRequestId = ++nextRequestId
            phase = Phase.AwaitingRefresh
            Release.AwaitRefresh(activeRequestId)
        } else {
            phase = Phase.Releasing
            Release.Retract
        }
    }

    /**
     * Job 模式：onRefreshJob 返回了真实的、尚未取消的 Job，才允许持续旋转。
     * @return true 表示进入 Refreshing。
     */
    fun onJobAccepted(requestId: Long): Boolean {
        if (phase != Phase.AwaitingRefresh || requestId != activeRequestId) return false
        phase = Phase.Refreshing
        return true
    }

    /**
     * Job 模式：onRefreshJob 返回 null（未登录/无来源/已有任务等没有新请求）。
     * 不进入 Refreshing，立即安排缩回。
     * @return true 表示状态已转为 Releasing，调用方需要启动回弹动画。
     */
    fun onJobUnavailable(requestId: Long): Boolean {
        if (phase != Phase.AwaitingRefresh || requestId != activeRequestId) return false
        phase = Phase.Releasing
        return true
    }

    /**
     * Legacy loading 模式：仅在等待确认期间观察到 loading=true 才进入 Refreshing。
     * 已在刷新时的重复 true、Idle 时的后台 true 都忽略。
     */
    fun onLoadingStarted(): Boolean {
        if (phase != Phase.AwaitingRefresh) return false
        phase = Phase.Refreshing
        return true
    }

    /**
     * Legacy loading 模式：仅 Refreshing 阶段观察到 loading=false 才缩回。
     * 返回 true 表示需要启动回弹动画。
     */
    fun onLoadingFinished(): Boolean {
        if (phase != Phase.Refreshing) return false
        phase = Phase.Releasing
        return true
    }

    /** Legacy loading 模式：发出 onRefresh 后在确认窗口内从未出现 loading=true，视为没有请求。 */
    fun onConfirmationTimeout(requestId: Long): Boolean {
        if (phase != Phase.AwaitingRefresh || requestId != activeRequestId) return false
        phase = Phase.Releasing
        return true
    }

    /**
     * Job 模式：当前真实 Job 结束（成功、失败或取消都由 Job.join 返回）。
     * 旧请求的 id 不匹配或当前不在 Refreshing 时返回 false，不得收起新请求。
     */
    fun onJobFinished(requestId: Long): Boolean {
        if (phase != Phase.Refreshing || requestId != activeRequestId) return false
        phase = Phase.Releasing
        return true
    }

    /** 动画每帧写回原始下拉距离。仅在动画阶段生效，不能干扰新的手势。 */
    fun onAnimationFrame(value: Float) {
        if (phase == Phase.Releasing || phase == Phase.AwaitingRefresh || phase == Phase.Refreshing) {
            pullDistance = value.coerceIn(0f, maxPullDistance)
        }
    }

    /** 回弹动画正常结束后回到 Idle。 */
    fun onRetractFinished(): Boolean {
        if (phase != Phase.Releasing) return false
        pullDistance = 0f
        phase = Phase.Idle
        return true
    }

    companion object {
        const val DEFAULT_DRAG_SCALE = 0.85f
        const val DEFAULT_OVERPULL_SCALE = 0.30f
        const val DEFAULT_MAX_OVERSCROLL_FRACTION = 1.5f
    }
}
