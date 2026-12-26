package com.japt.pocket.v2.feature.navigation

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.LiquidGlassPresets
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.isLiquidGlass
import com.japt.pocket.v2.core.designsystem.liquidGlassBackdrop
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/** 非经典底栏浮在页面之上时，滚动内容需要预留的额外底部空间（不含系统导航栏）。 */
internal val NonClassicBottomBarOverlayHeight = 92.dp

private val DockMaxHeight = 64.dp
private val DockMaxItemWidth = 84.dp
private val DockMaxWidth = 344.dp
private val DockTopPadding = 8.dp
private val DockBottomPadding = 10.dp
private val DockSidePadding = 12.dp
private val DockInset = 4.dp
private val DockIconSize = 23.dp

/** 深色悬浮底栏上的主题强调色适当提亮，保证 11sp 选中标签仍有足够对比度。 */
internal fun dockSelectedContentColor(dark: Boolean, primary: Color): Color =
    if (dark) lerp(primary, Color.White, 0.30f) else primary

/** 未选中项统一跟随 onSurface；深色模式略收一点透明度，避免比选中项更抢眼。 */
internal fun dockUnselectedContentColor(dark: Boolean, onSurface: Color): Color =
    onSurface.copy(alpha = if (dark) 0.80f else 0.88f)

internal data class DockGeometry(
    val cellWidth: Dp,
    val dockWidth: Dp,
)

/** 整条胶囊与内部四格等宽项使用同一套尺寸，保证首尾留白与各项宽度完全对称。 */
internal fun computeDockGeometry(availableWidth: Dp, tabCount: Int): DockGeometry {
    require(tabCount > 0) { "tabCount must be positive" }
    val cellWidth = minOf(
        DockMaxItemWidth,
        (DockMaxWidth - DockInset * 2) / tabCount,
        (availableWidth - DockInset * 2) / tabCount,
    )
    return DockGeometry(
        cellWidth = cellWidth,
        dockWidth = cellWidth * tabCount + DockInset * 2,
    )
}

/** 拖动时越过半格才按最近项吸附；不足半格且没有明显甩动时回到手指按下的项。 */
internal const val DockDragSwitchDistance = 0.5f

/** 甩动速度阈值，单位为“格/秒”；以格归一化，不依赖屏幕密度或格子像素宽度。 */
internal const val DockDragFlingVelocity = 3f

/** 拖出首尾格时的阻尼系数，越界距离被压缩到 18%，避免选中片被拖出胶囊。 */
internal const val DockDragEdgeDamping = 0.18f

/**
 * 根据手指按下时的横坐标定位实际按下的导航项。
 * [touchX] 以物理最左格左边缘为原点（已扣除胶囊内边距），每格等宽 [cellWidthPx]。
 * 返回的是 [TopLevelTab] 的逻辑序号；RTL 下 Row 的顺序会镜像，因此最左格是最后一项。
 */
internal fun dockTouchCellIndex(
    touchX: Float,
    cellWidthPx: Float,
    lastIndex: Int,
    rtl: Boolean = false,
): Int {
    require(cellWidthPx > 0f) { "cellWidthPx must be positive" }
    require(lastIndex >= 0) { "lastIndex must not be negative" }
    val visualIndex = floor(touchX / cellWidthPx).toInt().coerceIn(0, lastIndex)
    return if (rtl) lastIndex - visualIndex else visualIndex
}

/**
 * 拖动过程中的选中片逻辑位置（单位：格，沿导航项序号方向）。
 * 这是指示片完成“当前项 → 触摸项”交接后的跟手位置，从 [touchIndex] 起算。
 * [dragTravelPx] 是相对按下点的横向位移，格内严格 1:1 跟手，首尾之外按
 * [DockDragEdgeDamping] 阻尼。[rtl] 为 true 时，向左的物理位移对应逻辑序号增大。
 */
internal fun dockDragPosition(
    touchIndex: Int,
    dragTravelPx: Float,
    cellWidthPx: Float,
    lastIndex: Int,
    rtl: Boolean = false,
): Float {
    require(cellWidthPx > 0f) { "cellWidthPx must be positive" }
    require(lastIndex >= 0) { "lastIndex must not be negative" }
    val anchor = touchIndex.coerceIn(0, lastIndex).toFloat()
    val logicalTravelPx = if (rtl) -dragTravelPx else dragTravelPx
    val raw = anchor + logicalTravelPx / cellWidthPx
    return when {
        raw < 0f -> raw * DockDragEdgeDamping
        raw > lastIndex.toFloat() -> lastIndex + (raw - lastIndex) * DockDragEdgeDamping
        else -> raw
    }
}

/** 逻辑选中位置映射到胶囊内的物理槽位；RTL 下序号越大越靠左。 */
internal fun dockVisualPosition(logicalPosition: Float, lastIndex: Int, rtl: Boolean): Float {
    require(lastIndex >= 0) { "lastIndex must not be negative" }
    return if (rtl) lastIndex - logicalPosition else logicalPosition
}

/**
 * 按下阶段占交接动画的前 60%：先把指示片从当前所在位置平稳送到手指按下的格；
 * 到达后再用余下 40% 平滑汇入已产生的拖拽位移，最后 1:1 跟手。
 * 因而快速起拖时不会跳过触摸项，也不会在交接结束的那一帧突然跳到手指下方。
 */
internal const val DockHandoffTravelFraction = 0.6f

/**
 * 导航指示片的“先交接、后跟手”轨迹。
 * [startVisual] 是按下瞬间的当前位置，[anchor] 是触摸项，[followPosition] 是
 * [dockDragPosition] 算出的跟手位置，[progress] 为整段交接动画的线性进度。
 * 进度 0 → [DockHandoffTravelFraction] 始终朝 [anchor] 移动且不受横向位移影响；
 * 到达锚点后才开始吸收已累积的位移，进度到 1 后由调用方直接使用 [followPosition]。
 */
internal fun dockHandoffPosition(
    startVisual: Float,
    anchor: Float,
    followPosition: Float,
    progress: Float,
): Float {
    val t = if (progress.isFinite()) progress.coerceIn(0f, 1f) else if (progress > 0f) 1f else 0f
    if (t <= DockHandoffTravelFraction) {
        val transfer = t / DockHandoffTravelFraction
        return startVisual + (anchor - startVisual) * transfer
    }
    val follow = (t - DockHandoffTravelFraction) / (1f - DockHandoffTravelFraction)
    return anchor + (followPosition - anchor) * follow
}

/** 一次从真实 ACTION_DOWN 开始的手势会话；由动画协程与指针协程共同读取，均运行在主线程。 */
private class DockPointerSession(
    val epoch: Int,
    val touchIndex: Int,
    val startVisual: Float,
) {
    var transferProgress: Float = 0f
    var travelPx: Float = 0f
    var lastHapticIndex: Int = touchIndex
    var pointerUpWithoutDrag: Boolean = false
    var released: Boolean = false
}

/**
 * 松手后的目标格，始终以手指实际按下的 [touchIndex] 为基准：
 * 1. 相对触摸格位移超过半格：吸附到 [position] 最近的格（连续拖过多格也能落到对应格）；
 * 2. 位移不足但速度达到 [DockDragFlingVelocity]：沿甩动方向切到相邻格；
 * 3. 位移和速度都不足：回弹到触摸格，而不是旧的选中页。
 * [velocity] 单位为格/秒，向右（序号增大）为正。
 */
internal fun dockDragReleaseTarget(
    touchIndex: Int,
    position: Float,
    velocity: Float,
    lastIndex: Int,
): Int {
    require(lastIndex >= 0) { "lastIndex must not be negative" }
    val anchor = touchIndex.coerceIn(0, lastIndex)
    val displacement = position - anchor
    if (abs(displacement) > DockDragSwitchDistance) {
        return position.roundToInt().coerceIn(0, lastIndex)
    }
    if (abs(velocity) >= DockDragFlingVelocity) {
        val step = if (velocity > 0f) 1 else -1
        val adjacent = anchor + step
        if (adjacent in 0..lastIndex) return adjacent
    }
    return anchor
}

/** 拖动切页后到导航状态追上之前，用一次性的目标覆盖防止选中片先弹回旧页。 */
internal data class DockDragCommit(
    val targetOrdinal: Int,
    val fromOrdinal: Int,
)

/** 导航状态尚未更新时沿用拖动提交的目标；一旦 selectedOrdinal 离开旧值就交还给导航状态。 */
internal fun dockSettleTarget(selectedOrdinal: Int, commit: DockDragCommit?): Int =
    if (commit != null && selectedOrdinal == commit.fromOrdinal) {
        commit.targetOrdinal
    } else {
        selectedOrdinal
    }

/**
 * 只统计松手前一小段时间内的位移，得到当前释放速度而不是历史最大速度。
 * 快速拖一下后停住再松手时，旧的移动采样会滑出时间窗，结果回到 0，从而回弹而不误判甩动。
 */
internal class DockDragVelocityTracker(
    private val horizonMillis: Long = 100L,
    private val maxSamples: Int = 32,
) {
    private data class Sample(val timeMillis: Long, val xPx: Float)

    private val samples = ArrayDeque<Sample>()

    init {
        require(horizonMillis > 0L) { "horizonMillis must be positive" }
        require(maxSamples >= 2) { "maxSamples must be at least 2" }
    }

    fun clear() {
        samples.clear()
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

    /** 返回 [atTimeMillis] 时刻的释放速度，单位 px/s；时间窗内不足两个有效采样时返回 0。 */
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

/**
 * 动画代次屏障：手势一旦接管，旧弹簧的剩余帧即使还没被重组取消也不能再写选中片位置。
 * 普通对象是刻意的，代次要同步生效，不能等下一帧重组。
 */
private class DockAnimationGate {
    var epoch: Int = 0
}

/** 只有仍属于当前代次、且手势没有接管时，弹簧帧才允许写入选中片。 */
internal fun shouldApplyDockAnimation(
    callbackEpoch: Int,
    currentEpoch: Int,
    dragging: Boolean,
): Boolean = !dragging && callbackEpoch == currentEpoch

/** 拖动松手时的切换判断；选中项必须由调用方传入当前值，而不是手势开始时的旧快照。 */
internal fun shouldSwitchAfterDockDrag(targetIndex: Int, currentSelectedIndex: Int): Boolean =
    targetIndex != currentSelectedIndex

/** 拖动过程中当前最靠近的图标序号；每跨入一个新格只触发一次反馈。 */
internal fun dockDragHoverIndex(position: Float, lastIndex: Int): Int =
    position.roundToInt().coerceIn(0, lastIndex)

/**
 * 悬浮胶囊导航栏。
 *
 * 整条是一枚居中浮起的主题化胶囊，使用不透明的主题表面色，不叠加玻璃高光、光晕或透明材。
 * 选中的是内部一块随主题取色的指示片，图标与标签同时常显，只有选中项使用主题强调色。
 *
 * 跟手来自交互：拖动时选中片跟手并随速度横向伸展、纵向略压扁，松手后吸附到最近项；
 * 点击切换时由低阻尼弹簧带过冲滑到目标，途经时轻微拉长，带一点柔和的弹性。
 * 每次拖过一个新的图标格都会给一次轻触反馈，松手落位不重复震动。
 */
@Composable
internal fun JaptBottomBar(
    currentDestination: NavDestination?,
    onTabClick: (TopLevelTab, Boolean) -> Unit,
    onDragSelect: (TopLevelTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tabs = TopLevelTab.entries
    val selectedTab = tabs.firstOrNull { tab ->
        currentDestination?.hierarchy?.any { it.hasRoute(tab.destination::class) } == true
    } ?: TopLevelTab.HOME
    val selectedOrdinal = selectedTab.ordinal
    val colors = MaterialTheme.colorScheme
    val glass = isLiquidGlass
    // 使用画布亮度判断，而不是固定色值；自定义主题、动态取色和手动深色模式都会经过同一配色入口。
    val dark = colors.background.luminance() < 0.5f
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val haptics = LocalHapticFeedback.current
    val fontScale = density.fontScale.coerceAtLeast(0.01f)
    // 导航项高度固定 64dp：小字号跟随系统放大，但给超大字体设上限，避免标签挤出胶囊。
    val effectiveFontScale = fontScale.coerceIn(1f, 1.25f)
    val labelSize = (11f * effectiveFontScale / fontScale).sp
    val labelLineHeight = (14f * effectiveFontScale / fontScale).sp

    // 选中片的目标位置是项序号；拖动过程中直接更新该值，松手/切换后由弹簧收敛。
    var position by remember { mutableFloatStateOf(selectedOrdinal.toFloat()) }
    var stretch by remember { mutableFloatStateOf(1f) }
    var dragging by remember { mutableStateOf(false) }
    var settleTick by remember { mutableIntStateOf(0) }
    var pendingDragCommit by remember { mutableStateOf<DockDragCommit?>(null) }
    val animationGate = remember { DockAnimationGate() }
    val scope = rememberCoroutineScope()
    var handoffJob by remember { mutableStateOf<Job?>(null) }
    val latestOnDragSelect by rememberUpdatedState(onDragSelect)
    // pointerInput 的协程不会因普通参数变化而重启；必须主动读取最新的选中项，
    // 否则从后面的 Tab 拖回初始 Tab(0) 时会因旧的 selectedOrdinal 而漏发切换。
    val currentSelectedOrdinal by rememberUpdatedState(selectedOrdinal)

    LaunchedEffect(selectedOrdinal, settleTick, dragging) {
        if (dragging) return@LaunchedEffect
        // 手势开始时递增代次；旧弹簧即使还有一帧在途，也不能把选中片从触摸项拉回旧页。
        val epoch = animationGate.epoch
        val commit = pendingDragCommit
        if (commit != null && selectedOrdinal != commit.fromOrdinal) {
            // 导航状态已经离开拖动起点，临时覆盖完成使命；不在这里读取旧值做第二次动画。
            pendingDragCommit = null
        }
        val target = dockSettleTarget(selectedOrdinal = selectedOrdinal, commit = commit).toFloat()
        if (abs(position - target) > 0.001f) {
            animate(
                initialValue = position,
                targetValue = target,
                animationSpec = AppMotion.defaultSpatial(),
            ) { value, velocity ->
                if (shouldApplyDockAnimation(epoch, animationGate.epoch, dragging)) {
                    position = value
                    val jelly = maxOf(abs(velocity) * 0.022f, abs(target - value) * 0.11f)
                    stretch = 1f + jelly.coerceIn(0f, 0.16f)
                }
            }
        }
        if (shouldApplyDockAnimation(epoch, animationGate.epoch, dragging)) {
            position = target
            stretch = 1f
        }
    }

    val capsule = CircleShape

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(
                start = DockSidePadding,
                end = DockSidePadding,
                top = DockTopPadding,
                bottom = DockBottomPadding,
            ),
        contentAlignment = Alignment.Center,
    ) {
        val inset = DockInset
        // 四项严格等宽；在常见 360dp 宽屏上铺满两侧 12dp 留白，更宽的屏幕上封顶 344dp。
        val geometry = computeDockGeometry(maxWidth, tabs.size)
        val cellWidth = geometry.cellWidth
        val cellWidthPx = with(density) { cellWidth.toPx() }.coerceAtLeast(1f)
        val insetPx = with(density) { inset.toPx() }
        val dockWidth = geometry.dockWidth
        val indicatorWidth = cellWidth
        val indicatorHeight = DockMaxHeight - inset * 2
        val shape = capsule

        val bodyBrush = Brush.verticalGradient(
            listOf(colors.surfaceContainerLowest, colors.surfaceContainerLow),
        )
        val indicatorBrush = Brush.verticalGradient(
            listOf(
                colors.primary.copy(alpha = 0.15f),
                colors.primary.copy(alpha = 0.09f),
            ),
        )
        val shadowColor = Color.Black.copy(
            alpha = when {
                glass -> 0.16f
                dark -> 0.30f
                else -> 0.09f
            },
        )
        val hairlineRimColor = colors.outlineVariant

        Box(
            modifier = Modifier
                .width(dockWidth)
                .height(DockMaxHeight)
                .shadow(
                    elevation = if (glass) 12.dp else 6.dp,
                    shape = shape,
                    clip = false,
                    ambientColor = shadowColor,
                    spotColor = shadowColor,
                )
                .clip(shape)
                .then(
                    if (glass) {
                        Modifier.liquidGlassBackdrop(
                            shape = shape,
                            spec = LiquidGlassPresets.FloatingDock,
                        )
                    } else {
                        Modifier
                            .background(bodyBrush, shape)
                            .drawWithContent {
                                drawContent()
                                val strokePx = 0.75.dp.toPx()
                                val radius = size.height / 2f
                                drawRoundRect(
                                    color = hairlineRimColor,
                                    cornerRadius = CornerRadius(radius, radius),
                                    style = Stroke(width = strokePx),
                                )
                            }
                    },
                )
                // 在同一个手势识别器里先记下真实 ACTION_DOWN，再识别水平拖动：
                // 触摸格只在这里确定一次，后续重组、导航切换和阈值内的位移都不会改写它。
                .pointerInput(tabs.size, cellWidthPx, insetPx, rtl) {
                    val lastIndex = tabs.lastIndex
                    val rtlSign = if (rtl) -1f else 1f
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val downX = down.position.x
                        val downTimeMillis = down.uptimeMillis
                        val startIndex = dockTouchCellIndex(
                            touchX = downX - insetPx,
                            cellWidthPx = cellWidthPx,
                            lastIndex = lastIndex,
                            rtl = rtl,
                        )
                        // ACTION_DOWN 就把指示片所有权交给这次触摸：作废在途的点击弹簧，
                        // 但从它此刻真正显示的位置出发，绝不先瞬移到触摸项。
                        handoffJob?.cancel()
                        handoffJob = null
                        val handoffEpoch = animationGate.epoch + 1
                        animationGate.epoch = handoffEpoch
                        pendingDragCommit = null
                        dragging = true
                        stretch = 1f
                        val anchor = startIndex.toFloat()
                        val startVisual = position
                        val session = DockPointerSession(
                            epoch = handoffEpoch,
                            touchIndex = startIndex,
                            startVisual = startVisual,
                        )
                        val anchorDistance = abs(anchor - startVisual)
                        session.transferProgress = if (anchorDistance <= 0.001f) 1f else 0f

                        fun followPosition(travelPx: Float): Float = dockDragPosition(
                            touchIndex = startIndex,
                            dragTravelPx = travelPx,
                            cellWidthPx = cellWidthPx,
                            lastIndex = lastIndex,
                            rtl = rtl,
                        )

                        if (session.transferProgress < 1f) {
                            handoffJob = scope.launch {
                                // 前 60% 独立完成“当前项 → 按下项”的交接，此时忽略手指位移；
                                // 之后才把交接期间已经累积的拖拽平滑汇入，末帧与跟手位置重合。
                                // 这里用无反向预备的跟随曲线：按下后只朝触摸项出发，不先往反方向蓄力。
                                animate(
                                    initialValue = 0f,
                                    targetValue = 1f,
                                    animationSpec = AppMotion.followSpec(
                                        leadDurationMs = AppMotion.LIGHT_MS,
                                        delayMillis = 0,
                                    ),
                                ) { progress, velocity ->
                                    if (session.epoch == animationGate.epoch && !session.released) {
                                        session.transferProgress = progress
                                        val follow = followPosition(session.travelPx)
                                        position = dockHandoffPosition(
                                            startVisual = startVisual,
                                            anchor = anchor,
                                            followPosition = follow,
                                            progress = progress,
                                        )
                                        val transferSpeed =
                                            abs(velocity) * anchorDistance / DockHandoffTravelFraction
                                        stretch = 1f + min(0.10f, transferSpeed * 0.020f)
                                    }
                                }
                                if (session.epoch == animationGate.epoch && !session.released) {
                                    session.transferProgress = 1f
                                    val follow = followPosition(session.travelPx)
                                    position = follow
                                    stretch = 1f
                                    val hoveredIndex = dockDragHoverIndex(follow, lastIndex)
                                    if (hoveredIndex != session.lastHapticIndex) {
                                        session.lastHapticIndex = hoveredIndex
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    // 长按后原地松手时，交接可能先于 ACTION_UP 完成；等抬手再释放锁。
                                    if (session.pointerUpWithoutDrag) {
                                        dragging = false
                                        handoffJob = null
                                        settleTick++
                                    }
                                }
                            }
                        }

                        val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
                            change.consume()
                        } ?: run {
                            // 没形成横向拖动：让交接动画自然到达触摸项。若是点击，导航状态会
                            // 在抬手时更新；若被父级取消，则由弹簧从当前位置退回原页。
                            session.pointerUpWithoutDrag = true
                            if (session.transferProgress >= 1f && !session.released) {
                                animationGate.epoch++
                                handoffJob?.cancel()
                                handoffJob = null
                                dragging = false
                                settleTick++
                            }
                            return@awaitEachGesture
                        }
                        val velocityTracker = DockDragVelocityTracker()
                        velocityTracker.addSample(downTimeMillis, downX)
                        var lastX = downX
                        var dragHandled = false
                        try {
                            fun updateDrag(timeMillis: Long, x: Float) {
                                lastX = x
                                val travelPx = x - downX
                                session.travelPx = travelPx
                                val follow = followPosition(travelPx)
                                if (session.transferProgress < 1f) {
                                    // 交接未完成时位移先累积，不抢着移动指示片，也绝不跳帧。
                                    position = dockHandoffPosition(
                                        startVisual = startVisual,
                                        anchor = anchor,
                                        followPosition = follow,
                                        progress = session.transferProgress,
                                    )
                                } else {
                                    position = follow
                                    val velocityCellsPerSecond =
                                        velocityTracker.velocityPxPerSecond(timeMillis) * rtlSign / cellWidthPx
                                    stretch = 1f + min(0.22f, abs(velocityCellsPerSecond) * 0.035f)
                                    val hoveredIndex = dockDragHoverIndex(position, lastIndex)
                                    if (hoveredIndex != session.lastHapticIndex) {
                                        session.lastHapticIndex = hoveredIndex
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                }
                            }

                            velocityTracker.addSample(drag.uptimeMillis, drag.position.x)
                            updateDrag(drag.uptimeMillis, drag.position.x)
                            val released = horizontalDrag(drag.id) { change ->
                                change.consume()
                                velocityTracker.addSample(change.uptimeMillis, change.position.x)
                                updateDrag(change.uptimeMillis, change.position.x)
                            }
                            if (released) {
                                // 以实际松手时刻结算速度：快速拖一下后停住再松手不会被误判成甩动。
                                val releaseTimeMillis = SystemClock.uptimeMillis()
                                velocityTracker.addSample(releaseTimeMillis, lastX)
                                val releaseVelocityCells =
                                    velocityTracker.velocityPxPerSecond(releaseTimeMillis) * rtlSign / cellWidthPx
                                // 距离判定采用手指对应的原始跟手位置，而不是仍处于交接阶段的视觉位置。
                                val releasePosition = followPosition(lastX - downX)
                                val targetIndex = dockDragReleaseTarget(
                                    touchIndex = startIndex,
                                    position = releasePosition,
                                    velocity = releaseVelocityCells,
                                    lastIndex = lastIndex,
                                )
                                val switchesPage =
                                    shouldSwitchAfterDockDrag(targetIndex, currentSelectedOrdinal)
                                if (switchesPage) {
                                    // 正常拖动时跨入目标格已经震过；仅在极短的异常落位下补一次。
                                    if (targetIndex != session.lastHapticIndex) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    // 先写入一次性目标，再通知导航，避免状态追赶的那一帧先弹回旧页。
                                    pendingDragCommit = DockDragCommit(
                                        targetOrdinal = targetIndex,
                                        fromOrdinal = currentSelectedOrdinal,
                                    )
                                } else {
                                    pendingDragCommit = null
                                }
                                // 手势结束：停掉交接帧，由原有低阻尼回弹从当前视觉位置收敛到目标。
                                session.released = true
                                handoffJob?.cancel()
                                handoffJob = null
                                animationGate.epoch++
                                dragging = false
                                if (switchesPage) latestOnDragSelect(tabs[targetIndex])
                            } else {
                                // 取消（例如被系统手势/父级拦截）不提交目标，当前页位置由弹簧恢复。
                                session.released = true
                                handoffJob?.cancel()
                                handoffJob = null
                                animationGate.epoch++
                                dragging = false
                            }
                            settleTick++
                            dragHandled = true
                        } finally {
                            if (!dragHandled) {
                                // pointerInput 重建/协程取消也要释放拖动锁，不能让底栏停在半拖状态。
                                session.released = true
                                handoffJob?.cancel()
                                handoffJob = null
                                animationGate.epoch++
                                dragging = false
                                settleTick++
                            }
                        }
                    }
                },
        ) {
            // 液态玻璃下为凸面透镜折射指示胶囊；简约模式下为淡主题色半透明片。
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            x = (insetPx + cellWidthPx * dockVisualPosition(position, tabs.lastIndex, rtl)).roundToInt(),
                            y = insetPx.roundToInt(),
                        )
                    }
                    .width(indicatorWidth)
                    .height(indicatorHeight)
                    .graphicsLayer {
                        scaleX = stretch
                        scaleY = 1f - (stretch - 1f) * 0.42f
                        transformOrigin = TransformOrigin.Center
                    }
                    .clip(capsule)
                    .then(
                        if (glass) {
                            Modifier.liquidGlassBackdrop(
                                shape = capsule,
                                spec = LiquidGlassPresets.DockLensPill,
                                tintColor = colors.primary.copy(alpha = if (dark) 0.22f else 0.14f),
                            )
                        } else {
                            Modifier.background(indicatorBrush, capsule)
                        },
                    ),
            )

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    // 与选中片共用同一组内缩后的四等分格子，首尾选中时图标与选中片才同心。
                    // 之前直接按整条胶囊四等分，选中片在首项偏右、末项偏左，视觉宽度不一致。
                    .padding(horizontal = inset)
                    .selectableGroup(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs.forEach { tab ->
                    val selected = tab == selectedTab
                    val interactionSource = remember(tab) { MutableInteractionSource() }
                    val pressed by interactionSource.collectIsPressedAsState()
                    val pressScale by animateFloatAsState(
                        targetValue = if (pressed) 1.10f else 1f,
                        animationSpec = if (pressed) AppMotion.feedbackSpec() else AppMotion.fastSpatial(),
                        label = "dockTabPress",
                    )
                    val contentColor by animateColorAsState(
                        targetValue = when {
                            selected -> dockSelectedContentColor(dark = dark, primary = colors.primary)
                            else -> dockUnselectedContentColor(dark = dark, onSurface = colors.onSurface)
                        },
                        animationSpec = AppMotion.fastEffects(),
                        label = "dockTabContent",
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .selectable(
                                selected = selected,
                                interactionSource = interactionSource,
                                indication = null,
                                enabled = true,
                                role = Role.Tab,
                                onClick = { onTabClick(tab, selected) },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            Box(
                                modifier = Modifier.size(DockIconSize + 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                // 按压时的柔和光晕：只放大图标并透出一圈极淡的主题色，不改变布局。
                                Box(
                                    modifier = Modifier
                                        .size(DockIconSize + 8.dp)
                                        .graphicsLayer {
                                            alpha = if (pressed) 1f else 0f
                                            scaleX = 0.84f + 0.16f * pressScale
                                            scaleY = 0.84f + 0.16f * pressScale
                                        }
                                        .background(
                                            colors.primary.copy(alpha = 0.12f),
                                            CircleShape,
                                        ),
                                )
                                MorphIcon(
                                    icon = tab.iconProvider(selected),
                                    contentDescription = null,
                                    size = DockIconSize,
                                    active = selected,
                                    tint = contentColor,
                                    modifier = Modifier.graphicsLayer {
                                        scaleX = pressScale
                                        scaleY = if (pressed) 0.93f * pressScale else pressScale
                                    },
                                )
                            }
                            Spacer(Modifier.height(1.dp))
                            Text(
                                text = tab.label,
                                color = contentColor,
                                fontSize = labelSize,
                                lineHeight = labelLineHeight,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}
