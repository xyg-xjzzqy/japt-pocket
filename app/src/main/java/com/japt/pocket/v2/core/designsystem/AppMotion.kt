package com.japt.pocket.v2.core.designsystem

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import kotlin.math.PI
import kotlin.math.sin

/**
 * 吉通的统一生物运动语言。
 *
 * 交互不是机械的“起点到终点”，而像有质量的肢体运动：
 * 1. 节奏：有方向性的运动先反向蓄力，再快速出发、缓慢收势；
 * 2. 轻重分层：按键/数字等即时反馈最轻重，提示与常规控件 300ms，大面板 750ms；
 * 3. 错峰：同组元素按顺序逐拍出现，每拍 30–60ms，超过上限后合流，避免长列表拖沓；
 * 4. 跟随：附属信息不抢拍，比主运动晚半个主拍出现；
 * 5. 即时响应：按压、拖动与滑动轨道必须直接跟手，反馈不超过 100ms；
 * 6. 回弹克制：落位最多越过目标约 7%，只允许一个可见波峰，然后停稳。
 *
 * 手势跟手位移不走补间；只在抬手落位、程序切换、点击跳转时使用本规则。
 * 所有时长均为单次有限动画的时长。持续旋转（刷新/扫码）与呼吸光晕是状态指示，不是出场节奏。
 */
object AppMotion {
    /** 即时反馈：让手指与界面之间的反馈延迟低于可感知的 100ms 门槛。 */
    const val FEEDBACK_MS: Int = 90

    /** 轻提示、图标变形、输入状态、常规页面切换。 */
    const val LIGHT_MS: Int = 300

    /** 大面积面板、全屏滤镜与需要完整叙事的重点转场。 */
    const val LARGE_PANEL_MS: Int = 750

    /** 页面转场与常规内容过渡时长：克制利落，不拖沓。 */
    const val NAV_MS: Int = 240

    /** 面板展开/折叠、状态切换与颜色过渡时长。 */
    const val PANEL_MS: Int = 220

    /** 一组元素相邻两拍的间隔；处于用户给定的 30–60ms 生物节拍范围内。 */
    const val STAGGER_STEP_MS: Int = 45

    /** 长列表只错峰前几项，其余与末拍合流，不积累额外等待。 */
    const val MAX_STAGGER_STEPS: Int = 6

    /** 单次落位允许越过目标的相对幅度。 */
    const val REBOUND_OVERSHOOT: Float = 0.07f
    /** 单位单瓣的数值峰值；用它把 [REBOUND_OVERSHOOT] 换算成曲线增益。 */
    private const val UNIT_LOBE_PEAK: Float = 0.06905377f

    /**
     * 先蓄力（短暂反向位移）再快速前进、缓缓停下。
     * 负值控制点只用于位移/旋转/缩放等可双向表达的量；淡入淡出仍沿用该节奏，
     * alpha 在 [0,1] 之外的微弱负拍会被平台自然钳制，表现为“先稳住再出现”。
     */
    val OrganicEase: Easing = CubicBezierEasing(0.34f, -0.07f, 0.16f, 1f)

    /** 跟手反馈：直接、轻快，无反向预备，保证 90ms 内已看见响应。 */
    val ResponsiveEase: Easing = CubicBezierEasing(0.12f, 0f, 0.08f, 1f)

    /** 附属信息：更缓的起步、更稳的收势，比主运动晚半拍却不抢戏。 */
    val FollowEase: Easing = CubicBezierEasing(0.18f, 0f, 0.22f, 1f)

    /** Apple Style 丝滑减速曲线：cubic-bezier(0.25, 0.1, 0.25, 1.0)，克制优雅零浮夸回弹。 */
    val AppleEase: Easing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1.0f)

    /** Apple Style 标准过渡补间（默认 500ms 丝滑减速，交互按压可用 260ms）。 */
    fun <T> appleSpec(durationMillis: Int = 500): TweenSpec<T> = tween(
        durationMillis = durationMillis.coerceAtLeast(0),
        easing = AppleEase,
    )

    /** Material 3 强调减速曲线：零反向回拉，起手即动、收势干脆，适合页面转场与面板展开。 */
    val SmoothEase: Easing = AppleEase

    /** 单峰克制回弹：快速接近目标，越过最多约 7%，再平滑收回到精确目标。 */
    val RestrainedReboundEase: Easing = Easing { progress -> restrainedRebound(progress) }

    /**
     * 一组元素中的第 [index] 个应等待的主拍。负索引按首项处理；
     * 超出 [maxSteps] 后合流，而不是让列表末尾越来越慢。
     */
    fun staggerDelayMs(
        index: Int,
        stepMs: Int = STAGGER_STEP_MS,
        maxSteps: Int = MAX_STAGGER_STEPS,
    ): Int {
        require(stepMs in 30..60) { "stagger step must stay in the biological 30..60ms range" }
        require(maxSteps >= 0) { "maxSteps must be non-negative" }
        return index.coerceAtLeast(0).coerceAtMost(maxSteps) * stepMs
    }

    /** 跟随者比领动者晚半拍（主拍的一半）起步。 */
    fun followDelayMs(leadDurationMs: Int = LIGHT_MS): Int = (leadDurationMs.coerceAtLeast(0) / 2)

    /** 轻提示的有机入场：预备 -> 快出 -> 慢收。 */
    fun <T> enterSpec(
        durationMillis: Int = LIGHT_MS,
        delayMillis: Int = 0,
    ): TweenSpec<T> = tween(
        durationMillis = durationMillis.coerceAtLeast(0),
        delayMillis = delayMillis.coerceAtLeast(0),
        easing = OrganicEase,
    )

    /** 大面板入场：更长的呼吸与收势，不允许机械地匀速平移。 */
    fun <T> largePanelEnter(delayMillis: Int = 0): TweenSpec<T> =
        enterSpec(durationMillis = LARGE_PANEL_MS, delayMillis = delayMillis)

    /** 附属元素跟随主拍：默认晚主拍半拍，用自己的缓曲线安静落位。 */
    fun <T> followSpec(
        leadDurationMs: Int = LIGHT_MS,
        delayMillis: Int = followDelayMs(leadDurationMs),
    ): TweenSpec<T> = tween(
        durationMillis = leadDurationMs.coerceAtLeast(0),
        delayMillis = delayMillis.coerceAtLeast(0),
        easing = FollowEase,
    )

    /** 出入场同拍，不制造两套互相打架的节奏。 */
    fun <T> exitSpec(
        durationMillis: Int = LIGHT_MS,
        delayMillis: Int = 0,
    ): TweenSpec<T> = enterSpec(durationMillis, delayMillis)

    /** 按下、焦点等即时反馈：不超过 90ms，不使用会拖慢反馈的预备拍。 */
    fun <T> feedbackSpec(
        delayMillis: Int = 0,
        durationMillis: Int = FEEDBACK_MS,
    ): TweenSpec<T> = tween(
        durationMillis = durationMillis.coerceIn(0, FEEDBACK_MS),
        delayMillis = delayMillis.coerceAtLeast(0),
        easing = ResponsiveEase,
    )

    /** 页面转场位移：零延迟、零反向蓄力，跟手干脆。 */
    fun <T> navSlideSpec(durationMillis: Int = NAV_MS): TweenSpec<T> = tween(
        durationMillis = durationMillis.coerceAtLeast(0),
        easing = SmoothEase,
    )

    /** 页面入场淡入：立即开始淡入，避免转场前段出现短暂空白闪烁。 */
    fun <T> navFadeInSpec(): TweenSpec<T> = tween(
        durationMillis = 170,
        easing = SmoothEase,
    )

    /** 页面退场淡出：干脆收尾，不与新页面叠加拖影。 */
    fun <T> navFadeOutSpec(): TweenSpec<T> = tween(
        durationMillis = 130,
        easing = SmoothEase,
    )

    /** 卡片/区块展开收起、页签切换、控件聚焦态过渡。 */
    fun <T> panelSpec(durationMillis: Int = PANEL_MS): TweenSpec<T> = tween(
        durationMillis = durationMillis.coerceAtLeast(0),
        easing = SmoothEase,
    )

    /** 松手落位/点击切换：只允许一次克制的过冲，然后静止。 */
    fun <T> settleSpec(
        durationMillis: Int = LIGHT_MS,
        delayMillis: Int = 0,
    ): TweenSpec<T> = tween(
        durationMillis = durationMillis.coerceAtLeast(0),
        delayMillis = delayMillis.coerceAtLeast(0),
        easing = RestrainedReboundEase,
    )

    // ── 5 档物理弹簧体系（参考 Mochi Compose / Material 3 Expressive 物理节奏） ──

    /** 快捷空间弹簧：按压弹回、开关、小标签切换，干脆利落带微弹。 */
    fun <T> fastSpatial(visibilityThreshold: T? = null): SpringSpec<T> = spring(
        dampingRatio = 0.80f,
        stiffness = 920f,
        visibilityThreshold = visibilityThreshold,
    )

    /** 常规空间弹簧：卡片展开、胶囊指示片跟手落位、面板位移。 */
    fun <T> defaultSpatial(visibilityThreshold: T? = null): SpringSpec<T> = spring(
        dampingRatio = 0.86f,
        stiffness = 520f,
        visibilityThreshold = visibilityThreshold,
    )

    /** 舒缓空间弹簧：大面板与舒缓位移。 */
    fun <T> slowSpatial(visibilityThreshold: T? = null): SpringSpec<T> = spring(
        dampingRatio = 0.92f,
        stiffness = 340f,
        visibilityThreshold = visibilityThreshold,
    )

    /** 二级页推拉空间弹簧：高阻尼干脆推入，约 260ms 落位，无拖尾回弹。 */
    fun <T> pushSpatial(visibilityThreshold: T? = null): SpringSpec<T> = spring(
        dampingRatio = 0.95f,
        stiffness = 460f,
        visibilityThreshold = visibilityThreshold,
    )

    /** 快捷效果弹簧（无过冲）：透明度、按压柔光显隐、高亮色。 */
    fun <T> fastEffects(visibilityThreshold: T? = null): SpringSpec<T> = spring(
        dampingRatio = 1.0f,
        stiffness = 1400f,
        visibilityThreshold = visibilityThreshold,
    )

    /** 常规效果弹簧（无过冲）：柔和淡入淡出、底色与玻璃质感切换。 */
    fun <T> defaultEffects(visibilityThreshold: T? = null): SpringSpec<T> = spring(
        dampingRatio = 1.0f,
        stiffness = 680f,
        visibilityThreshold = visibilityThreshold,
    )

    /**
     * 纯函数回弹曲线，供 Compose easing 与 JVM 属性测试共同使用。
     *
     * 基础项 `1-(1-t)^4` 体现“先快后慢”；单瓣 `t(1-t)^2 sin(pi t)` 在终点附近的值为 0，
     * 且两侧导数平滑归零，因此只形成一个高于 1 的波峰，收势时不会反方向再颤动。
     * 默认峰值约为 1.070，即 7% 过冲，落在 5%–10% 的克制范围内。
     */
    fun restrainedRebound(progress: Float): Float {
        if (!progress.isFinite()) return if (progress > 0f) 1f else 0f
        val t = progress.coerceIn(0f, 1f)
        if (t == 0f || t == 1f) return t
        val settle = 1.0 - Math.pow((1.0 - t).toDouble(), 4.0)
        val singleLobe = t * (1f - t) * (1f - t) * sin(PI * t).toFloat()
        return (settle + singleLobe * (REBOUND_OVERSHOOT / UNIT_LOBE_PEAK)).toFloat()
    }
}
