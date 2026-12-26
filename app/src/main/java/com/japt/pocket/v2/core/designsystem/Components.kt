package com.japt.pocket.v2.core.designsystem

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Velocity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

object RelativeTime {
    private const val MINUTE_MILLIS = 60_000L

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

    /** 距下一个整分钟边界的毫秒数；恰好位于整分钟时返回 60_000，避免零延迟空转。 */
    internal fun millisUntilNextMinute(nowMillis: Long): Long =
        MINUTE_MILLIS - Math.floorMod(nowMillis, MINUTE_MILLIS)

    /** 新鲜度徽标的纯格式化逻辑：相对时间与“刚更新”不重复加前缀。 */
    fun formatFreshness(
        updatedAtMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        prefix: String = "更新于 ",
    ): String {
        if (updatedAtMillis <= 0L) return "尚未同步"
        val age = formatAge(updatedAtMillis, nowMillis)
        return if (age == "刚刚更新") age else "$prefix$age"
    }
}

/**
 * 先立即报告当前时间，再对齐到每个整分钟边界。只负责前台收集时的定时，
 * 由 [rememberMinuteNowMillis] 绑定生命周期，进入后台即取消，不产生后台唤醒。
 */
internal fun minuteTickerFlow(nowMillis: () -> Long = System::currentTimeMillis): Flow<Long> = flow {
    while (true) {
        val now = nowMillis()
        emit(now)
        delay(RelativeTime.millisUntilNextMinute(now))
    }
}

/**
 * 仅当所属页面至少处于 STARTED（屏幕可见）时按整分钟更新当前时间；停止/销毁时取消定时。
 * 回到可见状态会立即重新取时并重算，避免后台期间留下过期相对时间或后台耗电。
 */
@Composable
fun rememberMinuteNowMillis(): Long {
    val ticker = remember { minuteTickerFlow() }
    val initialNow = remember { System.currentTimeMillis() }
    val now by ticker.collectAsStateWithLifecycle(initialValue = initialNow)
    return now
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
            animationSpec = AppMotion.settleSpec(),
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
            shadowElevation = AppElevation.Floating,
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
                style = MaterialTheme.typography.headlineMedium.balancedHeading().copy(
                    fontSize = 28.sp,
                    lineHeight = 34.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.4).sp,
                ),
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
val CorporateButtonShape = RoundedCornerShape(AppRadii.Control)

/** 物理弹簧按压：按下 90ms 内即时收紧，松手沿物理弹簧自然停稳；液态玻璃下叠加跟手按压柔光。 */
fun Modifier.hyperSpringPress(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.98f,
    shape: Shape = RoundedCornerShape(AppRadii.Card),
): Modifier = composed {
    val reduceMotion = rememberReduceMotion()
    if (reduceMotion) return@composed this
    val glass = isLiquidGlass
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = if (pressed) AppMotion.feedbackSpec() else AppMotion.fastSpatial(),
        label = "miuix_press_scale",
    )
    val scaleModifier = this.graphicsLayer {
        scaleX = scale
        scaleY = if (glass && pressed) scale * 0.992f else scale
    }
    if (glass) {
        scaleModifier.liquidPressGlow(interactionSource = interactionSource, shape = shape)
    } else {
        scaleModifier
    }
}

/**
 * 原生精工容器：
 * - 默认原生精工模式：使用纯白/深炭表面 + 0.5dp 极细描边分层（彻底告别模糊灰影的 AI 卡片感）；
 * - 液态玻璃模式：自动切换为半透明玻璃面 + 定向高光边。
 */
@Composable
fun PrecisionSurface(
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.large,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    hairlineColor: Color = MaterialTheme.colorScheme.outlineVariant,
    showHairline: Boolean = true,
    onClick: (() -> Unit)? = null,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable () -> Unit,
) {
    val glass = isLiquidGlass
    val resolvedContainer = if (glass) {
        Color.Transparent
    } else {
        containerColor.opaqueCardColor(MaterialTheme.colorScheme.surface)
    }
    val border = if (!glass && showHairline) BorderStroke(0.5.dp, hairlineColor) else null
    val glassMod = if (glass) {
        Modifier.liquidGlassSurface(
            shape = shape,
            containerColor = containerColor,
            spec = LiquidGlassPresets.GlassCard,
            cornerRadius = AppRadii.Card,
        )
    } else {
        Modifier
    }
    if (onClick != null) {
        val interaction = interactionSource ?: remember { MutableInteractionSource() }
        Surface(
            onClick = onClick,
            modifier = modifier
                .then(glassMod)
                .hyperSpringPress(interaction, shape = shape),
            shape = shape,
            color = resolvedContainer,
            contentColor = contentColor,
            border = border,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            interactionSource = interaction,
            content = content,
        )
    } else {
        Surface(
            modifier = modifier.then(glassMod),
            shape = shape,
            color = resolvedContainer,
            contentColor = contentColor,
            border = border,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            content = content,
        )
    }
}

/**
 * 图标右上角微角标宿主（支持数字胶囊或状态圆点，带 1.5dp 底色镂空环，让角标与图标干净分层）。
 */
@Composable
fun IconMicroBadge(
    modifier: Modifier = Modifier,
    badgeText: String? = null,
    badgeColor: Color = MaterialTheme.colorScheme.primary,
    badgeContentColor: Color = MaterialTheme.colorScheme.onPrimary,
    showDot: Boolean = false,
    dotColor: Color = MaterialTheme.colorScheme.tertiary,
    cutoutColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier = modifier, contentAlignment = Alignment.TopEnd) {
        content()
        if (!badgeText.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .offset(x = 5.dp, y = (-5).dp)
                    .clip(CircleShape)
                    .background(badgeColor)
                    .border(1.5.dp, cutoutColor, CircleShape)
                    .padding(horizontal = 5.dp, vertical = 1.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = badgeText,
                    color = badgeContentColor,
                    fontSize = 9.5.sp,
                    lineHeight = 11.sp,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        } else if (showDot) {
            Box(
                modifier = Modifier
                    .offset(x = 2.dp, y = (-2).dp)
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(dotColor)
                    .border(1.5.dp, cutoutColor, CircleShape),
            )
        }
    }
}

/**
 * 原生精工大圆角卡片（0.5dp 极细描边分层 + 充足内边距；液态玻璃模式自动切为半透明玻璃面）。
 */
@Composable
fun BentoCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    elevation: Dp = AppElevation.Card,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = MaterialTheme.shapes.large
    val glass = isLiquidGlass
    val resolvedContainerColor = if (glass) {
        Color.Transparent
    } else {
        containerColor.opaqueCardColor(MaterialTheme.colorScheme.surface)
    }
    val resolvedBorder = if (!glass) {
        BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
    } else {
        null
    }
    val resolvedElevation = if (glass || elevation <= AppElevation.Card) 0.dp else elevation
    val contentSurfaceModifier = if (glass) {
        Modifier
            .liquidGlassSurface(
                shape = shape,
                containerColor = containerColor,
                spec = LiquidGlassPresets.GlassCard,
                cornerRadius = AppRadii.Card,
            )
            .padding(AppSpacing.CardPadding)
    } else {
        Modifier.padding(AppSpacing.CardPadding)
    }
    if (onClick != null) {
        val interactionSource = remember { MutableInteractionSource() }
        Surface(
            onClick = onClick,
            modifier = modifier.hyperSpringPress(interactionSource, shape = shape),
            shape = shape,
            color = resolvedContainerColor,
            contentColor = contentColor,
            border = resolvedBorder,
            tonalElevation = 0.dp,
            shadowElevation = resolvedElevation,
            interactionSource = interactionSource,
        ) {
            Column(
                modifier = contentSurfaceModifier,
                content = content,
            )
        }
    } else {
        Surface(
            modifier = modifier,
            shape = shape,
            color = resolvedContainerColor,
            contentColor = contentColor,
            border = resolvedBorder,
            tonalElevation = 0.dp,
            shadowElevation = resolvedElevation,
        ) {
            Column(
                modifier = contentSurfaceModifier,
                content = content,
            )
        }
    }
}

@Composable
fun ExpressiveSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailingText: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (!trailingText.isNullOrBlank()) {
            Text(
                text = trailingText,
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
    showDot: Boolean = false,
    dotColor: Color = contentColor,
) {
    Surface(
        modifier = modifier,
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(AppRadii.Pill),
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
                maxLines = 1,
                softWrap = false,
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
        val nowMillis = rememberMinuteNowMillis()
        RelativeTime.formatFreshness(updatedAtMillis, nowMillis, prefix)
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
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (primaryLabel != null && onPrimary != null) {
                    Button(onClick = onPrimary, shape = CorporateButtonShape) { Text(primaryLabel) }
                }
                if (secondaryLabel != null && onSecondary != null) {
                    HyperSecondaryButton(onClick = onSecondary, shape = CorporateButtonShape) { Text(secondaryLabel) }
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
                    shape = RoundedCornerShape(AppRadii.Nested),
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MorphIcon(icon, contentDescription = null, size = 24.dp, active = true)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                if (message.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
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
    val base = MaterialTheme.colorScheme.surfaceContainerHighest
    if (rememberReduceMotion()) {
        // 静态回退不创建无限过渡，仍保留与普通骨架一致的占位底色。
        return Brush.linearGradient(
            colors = listOf(base, base),
            start = Offset.Zero,
            end = Offset(1f, 1f),
        )
    }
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
    shape: Shape = RoundedCornerShape(AppRadii.Badge),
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
        ShimmerBox(modifier = Modifier.fillMaxWidth(0.55f).height(34.dp), shape = RoundedCornerShape(AppRadii.Control), brush = brush)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ShimmerBox(modifier = Modifier.width(84.dp).height(24.dp), shape = RoundedCornerShape(AppRadii.Pill), brush = brush)
            ShimmerBox(modifier = Modifier.width(68.dp).height(24.dp), shape = RoundedCornerShape(AppRadii.Pill), brush = brush)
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
                        shape = RoundedCornerShape(AppRadii.Control),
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
        animationSpec = AppMotion.feedbackSpec(durationMillis = durationMillis),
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
    if (rememberReduceMotion()) {
        // 保留外框占位与实心圆点表达“进行中”，仅去掉缩放扩散的无限动画。
        Box(
            modifier = modifier.size(size * 2),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(size)
                    .clip(CircleShape)
                    .background(color),
            )
        }
        return
    }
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
