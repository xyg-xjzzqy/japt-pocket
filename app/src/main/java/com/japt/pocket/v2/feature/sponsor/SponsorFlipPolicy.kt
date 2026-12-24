package com.japt.pocket.v2.feature.sponsor

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.round

/** 赞助卡片的两面；正面微信、背面支付宝。 */
enum class SponsorFace {
    WECHAT,
    ALIPAY,
}

/**
 * 双面 3D 翻卡的纯几何与释放判定。
 *
 * 旋转角不做 0°/180° 状态跳变，而是连续累计：每转过半圈就自然换到另一面。
 * 这样手指拖动时卡片可以跟到任意角度，提交后也能无缝继续向同一方向翻到下一面。
 */
object SponsorFlipPolicy {
    const val HalfTurnDegrees = 180f
    const val CommitAngleDegrees = 70f
    const val FlingVelocityDegreesPerSecond = 300f
    /** X 轴只负责倾斜质感，始终是 Y 轴运动的有界从属量，不参与翻面判定。 */
    const val MaxTiltXDegrees = 12f
    private const val TiltSaturationDegrees = 90f

    /** 当前朝向观察者的一面；±90° 正好是侧立边，按下一面处理。 */
    fun faceAt(rotationY: Float): SponsorFace {
        val halfTurns = floor(((rotationY + HalfTurnDegrees / 2f) / HalfTurnDegrees).toDouble()).toInt()
        return if (Math.floorMod(halfTurns, 2) == 0) SponsorFace.WECHAT else SponsorFace.ALIPAY
    }

    /**
     * 从某一静止朝向开始拖动时，手指横向位移到 rotationY 增量的方向系数。
     *
     * 卡片背面多套了一层 rotationY = 180° 的内容层，两层透视叠加后正反面的可见
     * 转向相反：微信正面向右拖应让 rotationY 增加，支付宝背面向右拖则必须减小。
     * 因此方向由起始静止面决定，不能再对两面共用同一个符号。
     */
    fun rotationDirectionFor(startRotation: Float): Float =
        if (faceAt(nearestRestRotation(startRotation)) == SponsorFace.WECHAT) 1f else -1f

    /**
     * 一次手势最多翻一面；横向拖满整个卡宽对应 180°。
     *
     * 正反面使用各自的物理方向约定，让两面都朝手指滑动的方向转动。
     */
    fun dragRotation(
        startRotation: Float,
        horizontalDistancePx: Float,
        cardWidthPx: Float,
    ): Float {
        if (!cardWidthPx.isFinite() || cardWidthPx <= 0f || !horizontalDistancePx.isFinite()) {
            return startRotation
        }
        val degrees = rotationDirectionFor(startRotation) *
            horizontalDistancePx / cardWidthPx * HalfTurnDegrees
        return startRotation + degrees.coerceIn(-HalfTurnDegrees, HalfTurnDegrees)
    }

    /**
     * 从 [startRotation] 开始的横向跟手姿态附带的 X 轴角度。
     *
     * 角度在 ±[MaxTiltXDegrees] 内，把常规翻面行程的前 90° 平滑映射到边界；
     * 不读取也不修改 releaseTarget，所以无论倾斜多大都不会变成纵向翻页。
     */
    fun rotationXForDrag(startRotation: Float, draggedRotation: Float): Float {
        if (!startRotation.isFinite() || !draggedRotation.isFinite()) return 0f
        val delta = (draggedRotation - startRotation).coerceIn(-HalfTurnDegrees, HalfTurnDegrees)
        return MaxTiltXDegrees * (delta / TiltSaturationDegrees).coerceIn(-1f, 1f)
    }

    /**
     * 松手落点：转过阈值或朝拖动方向甩动足够快则翻到另一面，否则回弹到手势开始时的朝向。
     * @return 一个新的 180° 整数倍角度。
     */
    fun releaseTarget(
        startRotation: Float,
        draggedRotation: Float,
        horizontalVelocityPxPerSecond: Float,
        cardWidthPx: Float,
    ): Float {
        if (!cardWidthPx.isFinite() || cardWidthPx <= 0f) return nearestRestRotation(startRotation)
        val delta = (draggedRotation - startRotation).coerceIn(-HalfTurnDegrees, HalfTurnDegrees)
        if (abs(delta) < 0.01f) return nearestRestRotation(startRotation)
        val direction = if (delta > 0f) 1f else -1f
        val velocityDegrees = if (horizontalVelocityPxPerSecond.isFinite()) {
            // 手指速度是屏幕坐标；换算到 rotationY 空间时与 dragRotation 保持同一方向约定。
            rotationDirectionFor(startRotation) *
                horizontalVelocityPxPerSecond / cardWidthPx * HalfTurnDegrees
        } else {
            0f
        }
        val byAngle = abs(delta) >= CommitAngleDegrees
        val byFling = velocityDegrees * direction >= FlingVelocityDegreesPerSecond
        return if (byAngle || byFling) {
            nearestRestRotation(startRotation) + direction * HalfTurnDegrees
        } else {
            nearestRestRotation(startRotation)
        }
    }

    fun nearestRestRotation(rotationY: Float): Float {
        if (!rotationY.isFinite()) return 0f
        return round(rotationY / HalfTurnDegrees) * HalfTurnDegrees
    }

    /** 点击切换时沿当前方向继续翻到下一面，不突然改写当前角度。 */
    fun nextFaceTarget(currentRotation: Float): Float = nearestRestRotation(currentRotation) + HalfTurnDegrees
}

/**
 * 只统计松手前 [horizonMillis] 内的采样，避免“先快速拖动、停住再松手”被旧速度误判为甩动。
 */
internal class SponsorVelocityTracker(
    private val horizonMillis: Long = 100L,
    private val maxSamples: Int = 32,
) {
    private data class Sample(val timeMillis: Long, val xPx: Float)

    private val samples = ArrayDeque<Sample>()

    init {
        require(horizonMillis > 0L) { "horizonMillis must be positive" }
        require(maxSamples >= 2) { "maxSamples must be at least 2" }
    }

    fun addSample(timeMillis: Long, xPx: Float) {
        if (samples.isNotEmpty()) {
            val last = samples.last()
            when {
                timeMillis < last.timeMillis -> samples.clear()
                timeMillis == last.timeMillis -> samples.removeLast()
            }
        }
        samples.addLast(Sample(timeMillis, xPx))
        while (samples.size > maxSamples) samples.removeFirst()
    }

    fun velocityPxPerSecond(atTimeMillis: Long): Float {
        val cutoff = atTimeMillis - horizonMillis
        var first: Sample? = null
        var last: Sample? = null
        for (sample in samples) {
            if (sample.timeMillis in cutoff..atTimeMillis) {
                if (first == null) first = sample
                last = sample
            }
        }
        val start = first ?: return 0f
        val end = last ?: return 0f
        val elapsedMillis = end.timeMillis - start.timeMillis
        if (elapsedMillis <= 0L) return 0f
        return (end.xPx - start.xPx) * 1000f / elapsedMillis.toFloat()
    }
}
