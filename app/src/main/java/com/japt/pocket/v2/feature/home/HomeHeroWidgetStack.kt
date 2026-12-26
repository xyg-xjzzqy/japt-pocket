package com.japt.pocket.v2.feature.home

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.snap
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.LiquidGlassPresets
import com.japt.pocket.v2.core.designsystem.isLiquidGlass
import com.japt.pocket.v2.core.designsystem.ios3dSurfaceDepth
import com.japt.pocket.v2.core.designsystem.liquidGlassAmbientBackdrop
import com.kyant.capsule.ContinuousRoundedRectangle
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.hyperSpringPress
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.CourseSession
import com.japt.pocket.v2.core.time.CampusTime
import java.time.Duration
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue
import kotlin.math.exp
import kotlin.math.ln

/** 首页 Hero 小组件堆叠统一的最小高度，避免状态卡与下一节课卡切换时高度跳动。 */
internal val HomeHeroCardMinHeight = 172.dp

/** 首页 Hero 课程卡的昼夜主题；不包含傍晚/晚霞效果。目前默认使用 [NextClassHeroPalette.Day]。 */
internal enum class HomeHeroPeriod { DAY, NIGHT }

/**
 * “下一节”卡片的完整视觉参数。
 *
 * 插画与文字颜色都从这一层读取，后续接入白天/夜晚切换时只需按本地时间选择对应调色板，
 * 不需要改动卡片布局或 Canvas 绘制逻辑。
 */
internal data class NextClassHeroPalette(
    val backgroundStart: Color,
    val backgroundEnd: Color,
    val glow: Color,
    val tower: Color,
    val towerShade: Color,
    val cloud: Color,
    val bird: Color,
    val capsuleFill: Color,
    val capsuleBorder: Color,
) {
    companion object {
        val Day = NextClassHeroPalette(
            backgroundStart = Color(0xFF145FCC),
            backgroundEnd = Color(0xFF2472D4),
            glow = Color(0xFF8FD4FF),
            tower = Color(0xFFBCE7FF),
            towerShade = Color(0xFF95D3FF),
            cloud = Color(0xFFDDF4FF),
            bird = Color(0xFFE2F4FF),
            capsuleFill = Color(0xFF0A3A86).copy(alpha = 0.44f),
            capsuleBorder = Color.White.copy(alpha = 0.30f),
        )
        val Night = NextClassHeroPalette(
            backgroundStart = Color(0xFF122B5E),
            backgroundEnd = Color(0xFF28509A),
            glow = Color(0xFF79A4E8),
            tower = Color(0xFF6D98D9),
            towerShade = Color(0xFF4C76BC),
            cloud = Color(0xFFB5C9F0),
            bird = Color(0xFFBED2F4),
            capsuleFill = Color(0xFF081936).copy(alpha = 0.42f),
            capsuleBorder = Color.White.copy(alpha = 0.24f),
        )

        fun of(period: HomeHeroPeriod): NextClassHeroPalette = when (period) {
            HomeHeroPeriod.DAY -> Day
            HomeHeroPeriod.NIGHT -> Night
        }
    }
}

internal enum class HomeHeroWidgetKind { CAMPUS_STATUS, NEXT_CLASS }

/** 状态卡固定存在；只有今天还有待上的下一节课时才追加课程卡，避免出现误导性的占位“下一节”。 */
internal fun homeHeroWidgetPages(next: CourseSession?): List<HomeHeroWidgetKind> = buildList {
    add(HomeHeroWidgetKind.CAMPUS_STATUS)
    if (next != null) add(HomeHeroWidgetKind.NEXT_CLASS)
}

/**
 * 旧的“下一节/空课表”焦点卡是否仍应保留。
 *
 * 仅在已登录、顶部堆叠确实接管了“下一节”且当前没有正在上的课时才让位；正在上课的信息
 * 不在新增的下一节课卡片里，因此必须继续由旧卡展示，不能因为后面还有课就丢失。
 */
internal fun keepLegacyClassFocusCard(
    focus: HomeCourseFocus,
    authReady: Boolean,
    showByPolicy: Boolean,
): Boolean {
    val nextClassPromotedToHero = authReady && focus.next != null && focus.ongoing == null
    return showByPolicy && !nextClassPromotedToHero
}

/** 旧横向翻页的透明度曲线；保留供已发布的视觉参数测试继续约束，不参与当前纵向堆叠。 */
internal fun homeHeroPageAlpha(distanceFraction: Float): Float =
    1f - distanceFraction.absoluteValue.coerceIn(0f, 1f) * 0.78f

/** 拖过一整页后最多保留的弹性过冲，让首尾衔接时仍有柔软的跟手感。 */
internal const val HomeHeroDeckMaximumOvershoot = 0.08f

/** 循环堆叠的邻居索引：越过末页回到首页，越过首页回到末页。 */
internal fun homeHeroDeckLoopedIndex(currentIndex: Int, delta: Int, pageCount: Int): Int {
    if (pageCount <= 0) return 0
    return Math.floorMod(currentIndex + delta, pageCount)
}

/** 根据拖动距离与松手速度判断目标方向；+1 为下一张，-1 为上一张，0 为回到当前页。 */
internal fun homeHeroDeckSettleDirection(fraction: Float, velocityY: Float): Int {
    return when {
        fraction > 0.18f || (velocityY < -760f && fraction > 0.02f) -> 1
        fraction < -0.18f || (velocityY > 760f && fraction < -0.02f) -> -1
        else -> 0
    }
}

/** 松手后的落位方案：回弹到哪个进度、是否换到相邻卡片、是否需要补间。 */
internal data class HomeHeroDeckSettlePlan(
    val targetFraction: Float,
    val pageDelta: Int,
    val animated: Boolean,
)

/**
 * 把拖动距离与松手速度换算成落位方案。
 *
 * 方向仍由 [homeHeroDeckSettleDirection] 的阈值决定；减少动态效果时只取消补间，
 * 该换的卡片仍直接换页，该回正的进度仍直接回正。
 */
internal fun homeHeroDeckSettlePlan(
    fraction: Float,
    velocityY: Float,
    reduceMotion: Boolean,
    pageCount: Int,
): HomeHeroDeckSettlePlan {
    if (pageCount <= 1) return HomeHeroDeckSettlePlan(0f, 0, animated = false)
    val direction = homeHeroDeckSettleDirection(fraction, velocityY)
    if (reduceMotion) return HomeHeroDeckSettlePlan(direction.toFloat(), direction, animated = false)
    if (direction == 0) return HomeHeroDeckSettlePlan(0f, 0, animated = fraction != 0f)
    val target = direction.toFloat()
    return HomeHeroDeckSettlePlan(target, direction, animated = fraction != target)
}

/**
 * 把手指的原始纵向位移转换为卡片进度。+1 表示已滑到下一张，-1 表示上一张。
 * 卡片循环排列，因此首尾不再存在阻力边界；超过一整页后仅保留很轻的饱和过冲。
 */
@Suppress("UNUSED_PARAMETER")
internal fun homeHeroDeckDragFraction(rawFraction: Float, selectedIndex: Int, pageCount: Int): Float {
    if (pageCount <= 1) return 0f
    val magnitude = rawFraction.absoluteValue
    if (magnitude <= 1f) return rawFraction
    val sign = if (rawFraction < 0f) -1f else 1f
    val overshoot = 1f - exp((-(magnitude - 1f) * 1.5f).toDouble()).toFloat()
    return sign * (1f + HomeHeroDeckMaximumOvershoot * overshoot)
}

/** 中断回弹后从当前可见进度反推原始拖动量，避免再次按下时卡片瞬移。 */
@Suppress("UNUSED_PARAMETER")
internal fun homeHeroDeckRawFraction(fraction: Float, selectedIndex: Int, pageCount: Int): Float {
    if (pageCount <= 1) return 0f
    val magnitude = fraction.absoluteValue
    if (magnitude <= 1f) return fraction
    val sign = if (fraction < 0f) -1f else 1f
    val ratio = ((magnitude - 1f) / HomeHeroDeckMaximumOvershoot).coerceIn(0f, 0.98f)
    return sign * (1f - ln((1f - ratio).toDouble()).toFloat() / 1.5f)
}

/** 新卡片从背后浮到前景时先快后缓的淡入曲线，和离开卡片的平滑淡出交叉衔接。 */
internal fun homeHeroDeckEnterEase(progress: Float): Float {
    val remaining = 1f - progress.coerceIn(0f, 1f)
    return 1f - remaining * remaining * remaining
}

/** 离开卡片时先保持清晰、再随位移柔和淡出，避免手指刚拖动时文字就发灰。 */
internal fun homeHeroDeckExitAlpha(progress: Float): Float {
    val clamped = progress.absoluteValue.coerceIn(0f, 1f)
    return 1f - clamped * clamped * (3f - 2f * clamped)
}

/**
 * 入场卡片的倾斜角（度）。
 *
 * 拖动中段轻微反向倾斜，随后平滑回正；在 [fraction] 到达 ±1（即新旧卡片交换索引）时
 * 角度、缩放、位移和透明度都已与静止态完全一致，避免最后一帧突然“弹正”的跳变。
 */
internal fun homeHeroDeckIncomingRotation(fraction: Float): Float {
    val clamped = fraction.coerceIn(-1f, 1f)
    val remaining = 1f - clamped.absoluteValue.coerceIn(0f, 1f)
    return -clamped * 3f * remaining * remaining
}

internal fun nextClassCountdownLabel(minutesUntilStart: Long?): String = when {
    minutesUntilStart == null -> "时间待定"
    minutesUntilStart <= 0L -> "即将上课"
    minutesUntilStart < 60L -> "${minutesUntilStart} 分钟后"
    minutesUntilStart % 60L == 0L -> "${minutesUntilStart / 60L} 小时后"
    else -> "${minutesUntilStart / 60L} 小时 ${minutesUntilStart % 60L} 分后"
}

internal fun CourseSession.nextClassTimeLabel(): String {
    val startLabel = start?.toString()?.take(5).orEmpty()
    val endLabel = end?.toString()?.take(5).orEmpty()
    val range = listOf(startLabel, endLabel)
        .filter { it.isNotBlank() }
        .joinToString(" – ")
    if (range.isNotBlank()) return range
    val sorted = sections.sorted()
    return when {
        sorted.isEmpty() -> "上课时间待定"
        sorted.size == 1 -> "第 ${sorted.first()} 节"
        else -> "第 ${sorted.first()}-${sorted.last()} 节"
    }
}

/**
 * 首页顶部小组件堆叠。
 *
 * 状态卡与下一节课卡像桌面小组件一样上下堆叠并循环切换：上滑把当前卡轻轻抬起送走，
 * 下一张从背后放大并淡入；下滑则反向回到上一张，首页再向下、末页再向上都会无缝绕回。
 * 松手时先按速度判定方向，再用统一的落位曲线完成克制的单峰回弹。所有页面始终同时
 * 参与测量，高度取较大值并由统一最小高度兜底，避免切换时页面跳动。
 */
@Composable
internal fun HomeHeroWidgetStack(
    state: HomeUiState,
    onOpenAcademic: () -> Unit,
    onOpenLogin: (AuthKind) -> Unit,
    onOpenCampusCard: () -> Unit,
    onOpenSchedule: () -> Unit,
) {
    val pages = remember(state.courseFocus.next) { homeHeroWidgetPages(state.courseFocus.next) }
    var selectedIndex by remember(pages.size) { mutableIntStateOf(0) }
    var dragFraction by remember(pages.size) { mutableFloatStateOf(0f) }
    var deckHeightPx by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val settleJob = remember { arrayOfNulls<Job>(1) }
    val reduceMotion = rememberReduceMotion()
    val currentReduceMotion by rememberUpdatedState(reduceMotion)

    DisposableEffect(pages.size) {
        onDispose {
            settleJob[0]?.cancel()
            settleJob[0] = null
        }
    }

    LaunchedEffect(pages.size) {
        selectedIndex = selectedIndex.coerceIn(0, pages.lastIndex.coerceAtLeast(0))
        dragFraction = 0f
    }

    LaunchedEffect(reduceMotion) {
        if (reduceMotion && settleJob[0]?.isActive == true) {
            settleJob[0]?.cancel()
            settleJob[0] = null
            dragFraction = 0f
        }
    }

    fun jumpDeck(direction: Int) {
        if (pages.size <= 1 || direction == 0) return
        settleJob[0]?.cancel()
        settleJob[0] = null
        dragFraction = 0f
        selectedIndex = homeHeroDeckLoopedIndex(selectedIndex, direction, pages.size)
    }

    suspend fun settleDeck(velocityY: Float) {
        val plan = homeHeroDeckSettlePlan(
            fraction = dragFraction,
            velocityY = velocityY,
            reduceMotion = currentReduceMotion,
            pageCount = pages.size,
        )
        if (plan.animated) {
            animate(
                initialValue = dragFraction,
                targetValue = plan.targetFraction,
                animationSpec = AppMotion.settleSpec<Float>(),
            ) { value, _ ->
                dragFraction = if (plan.pageDelta != 0) value.coerceIn(-1.12f, 1.12f) else value
            }
        }
        // 落位：同页则回正；换页则先对齐整页进度，再原子交换索引，避免末帧跳变。
        dragFraction = plan.targetFraction
        if (plan.pageDelta != 0) {
            selectedIndex = homeHeroDeckLoopedIndex(selectedIndex, plan.pageDelta, pages.size)
        }
        dragFraction = 0f
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                // 两张卡片共享同一实际高度：内容较多的那张决定牌堆高度，另一张拉伸铺满。
                // 这样后面的卡片不会从前面较矮卡片的底部露出一截。
                .height(IntrinsicSize.Max)
                .padding(bottom = if (pages.size > 1) 12.dp else 0.dp)
                .onSizeChanged { deckHeightPx = it.height.toFloat() }
                .then(
                    if (pages.size > 1) {
                        Modifier.semantics {
                            customActions = listOf(
                                CustomAccessibilityAction("上一张小组件卡片") {
                                    jumpDeck(-1)
                                    true
                                },
                                CustomAccessibilityAction("下一张小组件卡片") {
                                    jumpDeck(1)
                                    true
                                },
                            )
                        }
                    } else {
                        Modifier
                    },
                )
                .pointerInput(pages.size) {
                    if (pages.size <= 1) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val touchSlop = awaitVerticalTouchSlopOrCancellation(down.id) { change, _ ->
                            change.consume()
                        } ?: return@awaitEachGesture
                        settleJob[0]?.cancel()
                        val currentSelected = selectedIndex
                        val dragDistancePx = (deckHeightPx * 0.86f).coerceAtLeast(1f)
                        var rawFraction = homeHeroDeckRawFraction(
                            fraction = dragFraction,
                            selectedIndex = currentSelected,
                            pageCount = pages.size,
                        )
                        val velocityTracker = VelocityTracker()
                        velocityTracker.addPointerInputChange(touchSlop)
                        drag(touchSlop.id) { change ->
                            velocityTracker.addPointerInputChange(change)
                            val deltaY = change.positionChange().y
                            change.consume()
                            // 手指上推（deltaY < 0）前往下一张，因此进度取反。
                            rawFraction -= deltaY / dragDistancePx
                            dragFraction = homeHeroDeckDragFraction(
                                rawFraction = rawFraction,
                                selectedIndex = currentSelected,
                                pageCount = pages.size,
                            )
                        }
                        val velocityY = velocityTracker.calculateVelocity().y
                        settleJob[0] = scope.launch { settleDeck(velocityY) }
                    }
                },
        ) {
            val incomingIndex = homeHeroDeckLoopedIndex(
                currentIndex = selectedIndex,
                delta = if (dragFraction < 0f) -1 else 1,
                pageCount = pages.size,
            )
            pages.forEachIndexed { page, kind ->
                key(kind) {
                    val isCurrent = page == selectedIndex
                    val isIncoming = !isCurrent && page == incomingIndex
                    val pxHeight = deckHeightPx
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(
                                when {
                                    isCurrent -> 2f
                                    isIncoming -> 1f
                                    else -> 0f
                                },
                            )
                            .graphicsLayer {
                                val fraction = dragFraction
                                when {
                                    isCurrent -> {
                                        val progress = fraction.absoluteValue.coerceIn(0f, 1f)
                                        val scale = 1f - progress * 0.055f
                                        translationY = -fraction * pxHeight * 0.78f
                                        scaleX = scale
                                        scaleY = scale
                                        rotationZ = fraction.coerceIn(-1f, 1f) * 1.25f
                                        alpha = homeHeroDeckExitAlpha(progress)
                                    }
                                    isIncoming -> {
                                        val eased = homeHeroDeckEnterEase(fraction.absoluteValue)
                                        val scale = 0.93f + 0.07f * eased
                                        alpha = 0.58f + 0.42f * eased
                                        scaleX = scale
                                        scaleY = scale
                                        rotationZ = homeHeroDeckIncomingRotation(fraction)
                                        // 静止时略向上收在正面卡片后面；不要向下偏移，否则会从底边探头。
                                        translationY = -(1f - eased) * 6.dp.toPx()
                                    }
                                    else -> {
                                        alpha = 0f
                                        translationY = 0f
                                    }
                                }
                            }
                            .then(
                                if (isCurrent) {
                                    Modifier
                                } else {
                                    Modifier.clearAndSetSemantics { }
                                },
                            ),
                    ) {
                        when (kind) {
                            HomeHeroWidgetKind.CAMPUS_STATUS -> CampusHeroStatusCard(
                                state = state,
                                onOpenAcademic = onOpenAcademic,
                                onOpenLogin = onOpenLogin,
                                onOpenCampusCard = onOpenCampusCard,
                                modifier = Modifier.fillMaxSize(),
                            )
                            HomeHeroWidgetKind.NEXT_CLASS -> {
                                state.courseFocus.next?.let { next ->
                                    NextClassHeroCard(
                                        course = next,
                                        clockTickMillis = state.clockTickMillis,
                                        onClick = onOpenSchedule,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (pages.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clearAndSetSemantics { },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(pages.size) { index ->
                    val active = selectedIndex == index
                    val indicatorWidth by animateDpAsState(
                        targetValue = if (active) 20.dp else 6.dp,
                        animationSpec = if (reduceMotion) {
                            snap()
                        } else {
                            AppMotion.followSpec<Dp>()
                        },
                        label = "heroIndicatorWidth",
                    )
                    val indicatorColor by animateColorAsState(
                        targetValue = if (active) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.88f)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.24f)
                        },
                        animationSpec = if (reduceMotion) snap() else AppMotion.followSpec<Color>(),
                        label = "heroIndicatorColor",
                    )
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 2.dp)
                            .width(indicatorWidth)
                            .height(5.dp)
                            .clip(CircleShape)
                            .background(indicatorColor),
                    )
                }
            }
        }
    }
}

@Composable
private fun NextClassHeroCard(
    course: CourseSession,
    clockTickMillis: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    palette: NextClassHeroPalette = NextClassHeroPalette.Day,
) {
    val now = remember(clockTickMillis) { CampusTime.localTimeAt(clockTickMillis) }
    val minutesUntilStart = remember(course, now) {
        course.start?.let { start ->
            Duration.between(now, start).toMinutes()
        }
    }
    val countdownLabel = nextClassCountdownLabel(minutesUntilStart)
    val timeLabel = course.nextClassTimeLabel()
    val roomLabel = course.course.room.ifBlank { "教室待定" }
    val courseName = course.course.name.ifBlank { "未命名课程" }
    val interaction = remember { MutableInteractionSource() }

    val glass = isLiquidGlass
    val heroShape = remember { ContinuousRoundedRectangle(26.dp) }
    Surface(
        onClick = onClick,
        shape = heroShape,
        color = Color.Transparent,
        contentColor = Color.White,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        interactionSource = interaction,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = HomeHeroCardMinHeight)
            .hyperSpringPress(interaction, shape = heroShape)
            .ios3dSurfaceDepth(
                shape = heroShape,
                elevation = 16.dp,
                glowColor = palette.backgroundStart,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .heightIn(min = HomeHeroCardMinHeight)
                .then(
                    if (glass) {
                        Modifier.liquidGlassAmbientBackdrop(
                            shape = heroShape,
                            spec = LiquidGlassPresets.GlassHero,
                            tintColor = palette.backgroundStart.copy(alpha = 0.72f),
                        )
                    } else {
                        Modifier.background(
                            Brush.linearGradient(
                                colors = listOf(palette.backgroundStart, palette.backgroundEnd),
                            ),
                        )
                    },
                ),
        ) {
            // 右上柔和光晕只参与背景层次，不拦截点击也不进入语义树。
            Canvas(
                modifier = Modifier
                    .matchParentSize()
                    .clearAndSetSemantics { },
            ) {
                if (size.width <= 0f || size.height <= 0f) return@Canvas
                // 光晕贴近右下角插画背后，避开右上倒计时胶囊，保证白色小字的对比度。
                val center = Offset(size.width * 0.88f, size.height * 0.74f)
                val radius = size.width * 0.45f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            palette.glow.copy(alpha = 0.22f),
                            palette.glow.copy(alpha = 0.05f),
                            Color.Transparent,
                        ),
                        center = center,
                        radius = radius,
                    ),
                    radius = radius,
                    center = center,
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .heightIn(min = HomeHeroCardMinHeight)
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        MorphIcon(
                            icon = AppIcons.Schedule,
                            contentDescription = null,
                            tint = Color.White,
                            size = 15.dp,
                        )
                        Text(
                            text = "下一节",
                            color = Color.White,
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    CountdownCapsule(label = countdownLabel, palette = palette)
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = courseName,
                            color = Color.White,
                            fontSize = 21.sp,
                            lineHeight = 27.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(10.dp))
                        NextClassMetaRow(icon = AppIcons.Schedule, text = timeLabel)
                        Spacer(Modifier.height(6.dp))
                        NextClassMetaRow(icon = AppIcons.LocationOn, text = roomLabel)
                    }
                    CampusClockTowerIllustration(
                        palette = palette,
                        modifier = Modifier
                            .width(112.dp)
                            .height(102.dp)
                            .clearAndSetSemantics { },
                    )
                }
            }
        }
    }
}

@Composable
private fun CountdownCapsule(
    label: String,
    palette: NextClassHeroPalette,
) {
    Surface(
        shape = CircleShape,
        color = palette.capsuleFill,
        contentColor = Color.White,
        tonalElevation = 0.dp,
        // 半透明计时胶囊直接叠在渐变插画上，投影会透成一块脏色；保持纯平面。
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(Color.White),
            )
            Text(
                text = label,
                color = Color.White,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun NextClassMetaRow(
    icon: MorphGlyph,
    text: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        MorphIcon(
            icon = icon,
            contentDescription = null,
            tint = Color.White,
            size = 15.dp,
        )
        Text(
            text = text,
            color = Color.White,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 扁平化校园钟楼插画：浅蓝钟楼为主体，叠放云朵与三只飞鸟；全部在独立画布内绘制，
 * 不会越过右侧留白遮挡课程文字。后续更换时段只需传入另一套 [NextClassHeroPalette]。
 */
@Composable
private fun CampusClockTowerIllustration(
    palette: NextClassHeroPalette,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        // 背后的柔和光斑，让浅蓝插画在蓝色渐变上仍然清晰。
        val haloCenter = Offset(w * 0.62f, h * 0.42f)
        val haloRadius = w * 0.58f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(palette.glow.copy(alpha = 0.26f), Color.Transparent),
                center = haloCenter,
                radius = haloRadius,
            ),
            radius = haloRadius,
            center = haloCenter,
        )

        // 远处的缓坡，仅用大块低对比色面收住底部。
        val hill = Path().apply {
            moveTo(0f, h)
            lineTo(0f, h * 0.86f)
            quadraticTo(w * 0.28f, h * 0.72f, w * 0.58f, h * 0.84f)
            quadraticTo(w * 0.82f, h * 0.93f, w, h * 0.80f)
            lineTo(w, h)
            close()
        }
        drawPath(hill, palette.glow.copy(alpha = 0.18f))

        drawFlatCloud(
            centerX = w * 0.22f,
            baseY = h * 0.36f,
            width = w * 0.34f,
            color = palette.cloud.copy(alpha = 0.30f),
        )
        drawFlatCloud(
            centerX = w * 0.83f,
            baseY = h * 0.27f,
            width = w * 0.28f,
            color = palette.cloud.copy(alpha = 0.24f),
        )

        val cx = w * 0.58f
        val baseY = h * 0.95f
        val towerWidth = w * 0.25f
        val towerHeight = h * 0.60f
        val topY = baseY - towerHeight

        // 右侧矮裙楼，给主钟楼一个稳定的台阶轮廓。
        drawRoundRect(
            color = palette.towerShade,
            topLeft = Offset(cx + towerWidth * 0.34f, baseY - h * 0.29f),
            size = Size(w * 0.28f, h * 0.29f),
            cornerRadius = CornerRadius(w * 0.035f),
        )
        val wingRoof = Path().apply {
            moveTo(cx + towerWidth * 0.27f, baseY - h * 0.29f)
            lineTo(cx + towerWidth * 0.76f, baseY - h * 0.42f)
            lineTo(cx + towerWidth * 1.10f, baseY - h * 0.29f)
            close()
        }
        drawPath(wingRoof, palette.tower.copy(alpha = 0.90f))

        // 主塔身与左侧受光面。
        drawRoundRect(
            color = palette.tower,
            topLeft = Offset(cx - towerWidth / 2f, topY),
            size = Size(towerWidth, towerHeight),
            cornerRadius = CornerRadius(w * 0.03f),
        )
        drawRoundRect(
            color = Color.White.copy(alpha = 0.14f),
            topLeft = Offset(cx - towerWidth * 0.36f, topY + towerHeight * 0.03f),
            size = Size(towerWidth * 0.16f, towerHeight * 0.90f),
            cornerRadius = CornerRadius(w * 0.01f),
        )

        // 尖顶与顶端的圆形风向标。
        val roof = Path().apply {
            moveTo(cx - towerWidth * 0.62f, topY + 2f)
            lineTo(cx, topY - h * 0.14f)
            lineTo(cx + towerWidth * 0.62f, topY + 2f)
            close()
        }
        drawPath(roof, palette.towerShade)
        drawLine(
            color = palette.tower,
            start = Offset(cx, topY - h * 0.13f),
            end = Offset(cx, topY - h * 0.21f),
            strokeWidth = w * 0.022f,
            cap = StrokeCap.Round,
        )
        drawCircle(
            color = palette.cloud.copy(alpha = 0.92f),
            radius = w * 0.026f,
            center = Offset(cx, topY - h * 0.22f),
        )

        // 白色表盘与两枚简化指针。
        val clockCenter = Offset(cx, topY + towerHeight * 0.26f)
        val clockRadius = towerWidth * 0.35f
        drawCircle(
            color = palette.cloud.copy(alpha = 0.96f),
            radius = clockRadius,
            center = clockCenter,
        )
        drawCircle(
            color = palette.backgroundStart.copy(alpha = 0.50f),
            radius = clockRadius,
            center = clockCenter,
            style = Stroke(width = w * 0.014f),
        )
        drawLine(
            color = palette.backgroundStart.copy(alpha = 0.62f),
            start = clockCenter,
            end = Offset(clockCenter.x, clockCenter.y - clockRadius * 0.56f),
            strokeWidth = w * 0.020f,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = palette.backgroundStart.copy(alpha = 0.62f),
            start = clockCenter,
            end = Offset(clockCenter.x + clockRadius * 0.38f, clockCenter.y + clockRadius * 0.08f),
            strokeWidth = w * 0.020f,
            cap = StrokeCap.Round,
        )
        drawCircle(
            color = palette.backgroundStart.copy(alpha = 0.62f),
            radius = w * 0.017f,
            center = clockCenter,
        )

        // 两扇细长拱窗，保持扁平简约。
        drawRoundRect(
            color = palette.backgroundStart.copy(alpha = 0.28f),
            topLeft = Offset(cx - towerWidth * 0.18f, topY + towerHeight * 0.50f),
            size = Size(towerWidth * 0.14f, towerHeight * 0.17f),
            cornerRadius = CornerRadius(towerWidth * 0.07f),
        )
        drawRoundRect(
            color = palette.backgroundStart.copy(alpha = 0.28f),
            topLeft = Offset(cx + towerWidth * 0.06f, topY + towerHeight * 0.50f),
            size = Size(towerWidth * 0.14f, towerHeight * 0.17f),
            cornerRadius = CornerRadius(towerWidth * 0.07f),
        )

        // 台阶底座。
        drawRoundRect(
            color = palette.towerShade,
            topLeft = Offset(cx - towerWidth * 0.70f, baseY - h * 0.025f),
            size = Size(towerWidth * 1.40f, h * 0.05f),
            cornerRadius = CornerRadius(w * 0.022f),
        )

        // 前景云朵压在塔脚，制造前后层次。
        drawFlatCloud(
            centerX = w * 0.18f,
            baseY = h * 0.82f,
            width = w * 0.37f,
            color = palette.cloud.copy(alpha = 0.38f),
        )
        drawFlatCloud(
            centerX = w * 0.88f,
            baseY = h * 0.72f,
            width = w * 0.30f,
            color = palette.cloud.copy(alpha = 0.28f),
        )

        drawFlyingBird(
            center = Offset(w * 0.25f, h * 0.17f),
            span = w * 0.13f,
            color = palette.bird.copy(alpha = 0.88f),
            strokeWidth = w * 0.024f,
        )
        drawFlyingBird(
            center = Offset(w * 0.41f, h * 0.10f),
            span = w * 0.09f,
            color = palette.bird.copy(alpha = 0.78f),
            strokeWidth = w * 0.021f,
        )
        drawFlyingBird(
            center = Offset(w * 0.82f, h * 0.52f),
            span = w * 0.10f,
            color = palette.bird.copy(alpha = 0.76f),
            strokeWidth = w * 0.021f,
        )
    }
}

private fun DrawScope.drawFlatCloud(
    centerX: Float,
    baseY: Float,
    width: Float,
    color: Color,
) {
    val baseHeight = width * 0.26f
    drawRoundRect(
        color = color,
        topLeft = Offset(centerX - width * 0.50f, baseY),
        size = Size(width, baseHeight),
        cornerRadius = CornerRadius(baseHeight / 2f),
    )
    drawCircle(color, radius = width * 0.22f, center = Offset(centerX - width * 0.15f, baseY + width * 0.02f))
    drawCircle(color, radius = width * 0.30f, center = Offset(centerX + width * 0.05f, baseY - width * 0.07f))
    drawCircle(color, radius = width * 0.18f, center = Offset(centerX + width * 0.28f, baseY + width * 0.04f))
}

private fun DrawScope.drawFlyingBird(
    center: Offset,
    span: Float,
    color: Color,
    strokeWidth: Float,
) {
    val path = Path().apply {
        moveTo(center.x - span / 2f, center.y)
        quadraticTo(center.x - span * 0.22f, center.y - span * 0.34f, center.x, center.y)
        quadraticTo(center.x + span * 0.22f, center.y - span * 0.34f, center.x + span / 2f, center.y)
    }
    drawPath(
        path = path,
        color = color,
        style = Stroke(
            width = strokeWidth,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        ),
    )
}
