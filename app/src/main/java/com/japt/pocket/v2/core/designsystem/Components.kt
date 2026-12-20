package com.japt.pocket.v2.core.designsystem

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Velocity

object RelativeTime {
    fun formatAge(updatedAtMillis: Long, nowMillis: Long = System.currentTimeMillis()): String {
        if (updatedAtMillis <= 0L) return "尚未同步"
        val diffMs = (nowMillis - updatedAtMillis).coerceAtLeast(0L)
        val minutes = diffMs / 60_000L
        return when {
            minutes < 1L -> "刚刚更新"
            minutes < 60L -> "${minutes} 分钟前"
            minutes < 24 * 60L -> "${minutes / 60L} 小时前"
            else -> "${minutes / (24 * 60L)} 天前"
        }
    }
}

/**
 * 跟手的轻量下拉刷新容器。
 *
 * 不使用 Material3 PullToRefreshBox 的 0.5 折减与内部动画状态：手指下拉阶段直接由
 * NestedScrollConnection 驱动指示器，松手后用无回弹 spring 吸附或收回。列表本身不位移，
 * 也不加覆盖式 pointerInput，因此不会截断 LazyColumn / verticalScroll / 横滑 / 输入焦点。
 *
 * loading 版本用于暂未改造成 Job 归属的页面：只有观察到“等待确认期间 loading 由 false 变 true”
 * 才进入持续旋转；无任何请求时最多在顶部静态停留一个很短的确认窗口便回弹，绝不假转圈。
 * 能在刷新期间再次下拉的页面应改用 [onRefreshJob] 重载，由真实 Job 的生命周期驱动。
 *
 * @param enabled 为 false 时完全不消费下拉（如未登录、无数据来源、表单有未保存修改）。
 * @param respectStatusBarInsets 容器贴屏幕顶（如首页）时置 true，指示器锚点会避开状态栏。
 */
@Composable
fun HyperPullToRefreshBox(
    loading: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    respectStatusBarInsets: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    HyperPullToRefreshHost(
        loading = loading,
        onRefresh = onRefresh,
        onRefreshJob = null,
        modifier = modifier,
        enabled = enabled,
        respectStatusBarInsets = respectStatusBarInsets,
        content = content,
    )
}

/**
 * Job 归属版本：onRefreshJob 返回 null 表示本次没有真实请求（未登录、无来源、已有任务被合流等），
 * 容器立即平滑收回、不旋转；返回 Job 后持续旋转到该 Job 真正完成（成功、失败或取消都经 join 收尾）。
 * 再次下拉可合流正在进行的请求，旧任务完成事件不会收起新请求的指示器。
 */
@Composable
fun HyperPullToRefreshBox(
    onRefreshJob: () -> Job?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    respectStatusBarInsets: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    HyperPullToRefreshHost(
        loading = false,
        onRefresh = {},
        onRefreshJob = onRefreshJob,
        modifier = modifier,
        enabled = enabled,
        respectStatusBarInsets = respectStatusBarInsets,
        content = content,
    )
}

@Composable
private fun HyperPullToRefreshHost(
    loading: Boolean,
    onRefresh: () -> Unit,
    onRefreshJob: (() -> Job?)?,
    modifier: Modifier,
    enabled: Boolean,
    respectStatusBarInsets: Boolean,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val triggerPx = with(density) { 64.dp.toPx() }
    val machine = remember(triggerPx) { HyperRefreshState(triggerDistance = triggerPx) }
    val pull = remember(machine) { mutableFloatStateOf(0f) }
    val phaseState = remember(machine) { mutableStateOf(HyperRefreshState.Phase.Idle) }
    val requestState = remember(machine) { mutableLongStateOf(0L) }
    var animationGeneration by remember(machine) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val jobMode = onRefreshJob != null
    val currentEnabled = rememberUpdatedState(enabled && (jobMode || !loading))
    val currentRefresh = rememberUpdatedState(onRefresh)
    val currentRefreshJob = rememberUpdatedState(onRefreshJob)

    fun publishState() {
        pull.floatValue = machine.pullDistance
        phaseState.value = machine.phase
        requestState.longValue = machine.activeRequestId
    }

    fun launchSettleAnimation() {
        animationGeneration += 1
    }

    val connection = remember(machine) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y >= 0f) return Offset.Zero
                val consumed = machine.onReverseDrag(available.y)
                if (consumed == 0f) return Offset.Zero
                publishState()
                return Offset(0f, consumed)
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
                if (!currentEnabled.value) return Offset.Zero
                val accepted = machine.onPull(available.y)
                if (accepted == 0f) return Offset.Zero
                publishState()
                return Offset(0f, accepted)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                when (val release = machine.onRelease()) {
                    HyperRefreshState.Release.None -> Unit
                    HyperRefreshState.Release.Retract -> {
                        publishState()
                        launchSettleAnimation()
                    }
                    is HyperRefreshState.Release.AwaitRefresh -> {
                        val requestId = release.requestId
                        if (jobMode) {
                            // 回调只负责启动/合流真实请求；null 表示没有任何请求可绑定。
                            val job = runCatching { currentRefreshJob.value?.invoke() }.getOrNull()
                            if (job == null || !machine.onJobAccepted(requestId)) {
                                machine.onJobUnavailable(requestId)
                                publishState()
                                launchSettleAnimation()
                            } else {
                                publishState()
                                launchSettleAnimation()
                                scope.launch {
                                    job.join()
                                    // join 正常返回代表成功/失败/取消都已终结；这里不读业务结果，只做归属校验。
                                    if (machine.onJobFinished(requestId)) {
                                        publishState()
                                        launchSettleAnimation()
                                    }
                                }
                            }
                        } else {
                            runCatching { currentRefresh.value() }
                            publishState()
                            launchSettleAnimation()
                        }
                    }
                }
                return Velocity.Zero
            }
        }
    }

    // Legacy loading 归属：只接受等待确认阶段真实出现的 true；仅 Refreshing 阶段的 false 才能收起。
    LaunchedEffect(loading, jobMode) {
        if (jobMode) return@LaunchedEffect
        if (loading) {
            if (machine.onLoadingStarted()) publishState()
        } else if (machine.onLoadingFinished()) {
            publishState()
            launchSettleAnimation()
        }
    }

    val uiPhase = phaseState.value
    val uiRequestId = requestState.longValue
    // 只清理“松手后根本没启动 loading”的悬空静态指示器，并不模拟刷新、更不会进入 Refreshing。
    LaunchedEffect(uiPhase, uiRequestId, jobMode) {
        if (!jobMode && uiPhase == HyperRefreshState.Phase.AwaitingRefresh) {
            delay(CONFIRMATION_TIMEOUT_MS)
            if (machine.onConfirmationTimeout(uiRequestId)) {
                publishState()
                launchSettleAnimation()
            }
        }
    }

    LaunchedEffect(animationGeneration) {
        if (animationGeneration == 0) return@LaunchedEffect
        val target = machine.animationTarget() ?: return@LaunchedEffect
        animate(
            initialValue = pull.floatValue,
            targetValue = target,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        ) { value, _ ->
            machine.onAnimationFrame(value)
            pull.floatValue = value
        }
        machine.onAnimationFrame(target)
        if (machine.onRetractFinished()) {
            publishState()
        }
    }

    val topInset = if (respectStatusBarInsets) {
        WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    } else {
        0.dp
    }
    val indicatorSize = 40.dp
    val indicatorSizePx = with(density) { indicatorSize.toPx() }
    val topInsetPx = with(density) { topInset.toPx() }
    val edgeGapPx = with(density) { 4.dp.toPx() }
    val fadeDistance = triggerPx * HyperRefreshState.DEFAULT_DRAG_SCALE * 0.35f

    Box(
        modifier = modifier
            .nestedScroll(connection)
            .clipToBounds(),
    ) {
        content()
        Surface(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .graphicsLayer {
                    val offset = machine.visualOffset
                    translationY = topInsetPx + edgeGapPx - indicatorSizePx + offset
                    val alpha = when (machine.phase) {
                        HyperRefreshState.Phase.Idle -> 0f
                        HyperRefreshState.Phase.AwaitingRefresh,
                        HyperRefreshState.Phase.Refreshing -> 1f
                        else -> (offset / fadeDistance).coerceIn(0f, 1f)
                    }
                    this.alpha = alpha
                    val scale = 0.86f + 0.14f * machine.dragProgress
                    scaleX = scale
                    scaleY = scale
                }
                .size(indicatorSize),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
            shadowElevation = 3.dp,
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (uiPhase == HyperRefreshState.Phase.Refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.5.dp,
                        trackColor = Color.Transparent,
                    )
                } else {
                    val progress = when (uiPhase) {
                        HyperRefreshState.Phase.AwaitingRefresh -> 1f
                        else -> machine.dragProgress
                    }
                    CircularProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.size(22.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.5.dp,
                        trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                        strokeCap = StrokeCap.Round,
                    )
                }
            }
        }
    }
}

/** 松手后等待业务状态把 loading 置 true 的最大确认窗口；不参与旋转时长。 */
private const val CONFIRMATION_TIMEOUT_MS = 600L

/** Miuix 大号左对齐页面头栏：充足留白、干净简约。 */
@Composable
fun HyperPageHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 28.sp,
                lineHeight = 34.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.4).sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        trailing?.invoke()
    }
}

/** Miuix 按钮与输入框通用 12dp 圆润圆角。 */
val CorporateButtonShape = RoundedCornerShape(12.dp)

/** 轻盈按压微反馈：active 缩小至 0.98，150ms ease-out。 */
fun Modifier.hyperSpringPress(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.98f,
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
        label = "miuix_press_scale",
    )
    this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** Miuix 纯白无描边无阴影大圆角卡片（18dp 圆角 + 充足内边距）。 */
@Composable
fun BentoCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    border: BorderStroke? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = MaterialTheme.shapes.large
    val colors = CardDefaults.cardColors(
        containerColor = containerColor,
        contentColor = contentColor,
    )
    val elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    if (onClick != null) {
        val interactionSource = remember { MutableInteractionSource() }
        Card(
            onClick = onClick,
            modifier = modifier.hyperSpringPress(interactionSource),
            shape = shape,
            colors = colors,
            border = border,
            elevation = elevation,
            interactionSource = interactionSource,
        ) {
            Column(
                modifier = Modifier.padding(AppSpacing.CardPadding),
                content = content,
            )
        }
    } else {
        Card(
            modifier = modifier,
            shape = shape,
            colors = colors,
            border = border,
            elevation = elevation,
        ) {
            Column(
                modifier = Modifier.padding(AppSpacing.CardPadding),
                content = content,
            )
        }
    }
}

@Composable
fun ExpressiveSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

@Composable
fun StatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    icon: MorphGlyph? = null,
    border: BorderStroke? = null,
    showDot: Boolean = false,
    dotColor: Color = contentColor,
) {
    Surface(
        modifier = modifier,
        color = containerColor,
        contentColor = contentColor,
        border = border,
        shape = RoundedCornerShape(999.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (icon != null) {
                MorphIcon(icon, contentDescription = null, size = 13.dp)
            } else if (showDot) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
fun FreshnessBadge(
    updatedAtMillis: Long,
    modifier: Modifier = Modifier,
    prefix: String = "更新于 ",
) {
    val label = if (updatedAtMillis <= 0L) {
        "尚未同步"
    } else {
        val age = RelativeTime.formatAge(updatedAtMillis)
        if (age == "刚刚更新") age else "$prefix$age"
    }
    StatusPill(
        text = label,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
        icon = AppIcons.Schedule,
    )
}

@Composable
fun LoadingStateCard(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
) {
    BentoCard(
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp,
            )
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (!subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
fun ErrorStateCard(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    primaryLabel: String? = null,
    onPrimary: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    BentoCard(
        modifier = modifier.fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MorphIcon(AppIcons.ErrorOutline, contentDescription = null, size = 19.dp)
            Spacer(Modifier.width(8.dp))
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(6.dp))
        Text(message, style = MaterialTheme.typography.bodyMedium)
        if (primaryLabel != null || secondaryLabel != null) {
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (primaryLabel != null && onPrimary != null) {
                    Button(onClick = onPrimary, shape = CorporateButtonShape) { Text(primaryLabel) }
                }
                if (secondaryLabel != null && onSecondary != null) {
                    OutlinedButton(onClick = onSecondary, shape = CorporateButtonShape) { Text(secondaryLabel) }
                }
            }
        }
    }
}

@Composable
fun EmptyStateCard(
    icon: MorphGlyph,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    BentoCard(
        modifier = modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(vertical = 12.dp),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.primary,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MorphIcon(icon, contentDescription = null, size = 24.dp, active = true)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (actionLabel != null && onAction != null) {
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = onAction, shape = CorporateButtonShape) { Text(actionLabel) }
                }
            }
        }
    }
}

/** 旗舰级微光骨架屏画刷（自动适配 Material You 浅色与深色模式）。 */
@Composable
fun rememberShimmerBrush(): Brush {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val progress by transition.animateFloat(
        initialValue = -300f,
        targetValue = 1100f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1150, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmer_offset",
    )
    val base = MaterialTheme.colorScheme.surfaceContainerHighest
    val highlight = MaterialTheme.colorScheme.surfaceContainerLowest
    return Brush.linearGradient(
        colors = listOf(base, highlight, base),
        start = Offset(progress - 260f, 0f),
        end = Offset(progress, 260f),
    )
}

@Composable
fun ShimmerBox(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(10.dp),
    brush: Brush = rememberShimmerBrush(),
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(brush),
    )
}

@Composable
fun SkeletonHeroCard(modifier: Modifier = Modifier) {
    val brush = rememberShimmerBrush()
    BentoCard(
        modifier = modifier.fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        ShimmerBox(modifier = Modifier.fillMaxWidth(0.38f).height(14.dp), brush = brush)
        Spacer(Modifier.height(14.dp))
        ShimmerBox(modifier = Modifier.fillMaxWidth(0.55f).height(34.dp), shape = RoundedCornerShape(12.dp), brush = brush)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ShimmerBox(modifier = Modifier.width(84.dp).height(24.dp), shape = RoundedCornerShape(999.dp), brush = brush)
            ShimmerBox(modifier = Modifier.width(68.dp).height(24.dp), shape = RoundedCornerShape(999.dp), brush = brush)
        }
    }
}

@Composable
fun SkeletonListItems(
    modifier: Modifier = Modifier,
    count: Int = 4,
) {
    val brush = rememberShimmerBrush()
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        repeat(count) { idx ->
            BentoCard(
                modifier = Modifier.fillMaxWidth(),
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ShimmerBox(
                            modifier = Modifier
                                .fillMaxWidth(if (idx % 2 == 0) 0.78f else 0.62f)
                                .height(16.dp),
                            brush = brush,
                        )
                        ShimmerBox(
                            modifier = Modifier
                                .fillMaxWidth(if (idx % 2 == 0) 0.52f else 0.44f)
                                .height(12.dp),
                            brush = brush,
                        )
                    }
                    ShimmerBox(
                        modifier = Modifier.width(52.dp).height(28.dp),
                        shape = RoundedCornerShape(12.dp),
                        brush = brush,
                    )
                }
            }
        }
    }
}

/** 平滑数字滚动组件（用于余额、绩点、均分、温度等等宽数字指标，严控 ≤200ms）。 */
@Composable
fun AnimatedNumberText(
    targetValue: Double,
    formatter: (Double) -> String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = LocalContentColor.current,
    fontWeight: FontWeight? = null,
    durationMillis: Int = 180,
) {
    val animated by animateFloatAsState(
        targetValue = targetValue.toFloat(),
        animationSpec = tween(durationMillis = durationMillis, easing = FastOutSlowInEasing),
        label = "animated_number",
    )
    Text(
        text = formatter(animated.toDouble()),
        style = style.tabular(),
        color = color,
        fontWeight = fontWeight,
        modifier = modifier,
    )
}

/** 呼吸态实时圆点（用于正在上课等实时进行中状态）。 */
@Composable
fun LivePulseDot(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    size: Dp = 10.dp,
) {
    val transition = rememberInfiniteTransition(label = "live_pulse")
    val ringScale by transition.animateFloat(
        initialValue = 1f,
        targetValue = 2.1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1300, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse_scale",
    )
    val ringAlpha by transition.animateFloat(
        initialValue = 0.55f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1300, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse_alpha",
    )
    Box(
        modifier = modifier.size(size * 2),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer {
                    scaleX = ringScale
                    scaleY = ringScale
                    alpha = ringAlpha
                }
                .clip(CircleShape)
                .background(color),
        )
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(color),
        )
    }
}
