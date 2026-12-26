package com.japt.pocket.v2.feature.home

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandIn
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.math.tanh
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.IconMicroBadge
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.hyperSpringPress
import com.japt.pocket.v2.core.designsystem.opaqueCardColor
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.core.navigation.AppDestination

/**
 * 首页 Hero 下方两排快捷入口的稳定标识。
 *
 * [key] 会写入本地偏好，改名会丢失用户旧配置；界面文案可以随时调整。
 */
enum class HomeQuickAction(
    val key: String,
    val label: String,
    val icon: MorphGlyph,
    val destination: AppDestination,
) {
    FREE_ROOM("free_room", "空教室", AppIcons.MeetingRoom, AppDestination.FreeRoom),
    GRADES("grades", "查成绩", AppIcons.Grade, AppDestination.Grades),
    LEAVE("leave", "请假", AppIcons.EventNote, AppDestination.Leave(0)),
    COUNTDOWN("countdown", "倒计时", AppIcons.Timer, AppDestination.Countdown),
    ACADEMIC("academic", "校历选课", AppIcons.CalendarMonthFilled, AppDestination.Academic),
    PARCEL("parcel", "取快递", AppIcons.Parcel, AppDestination.Parcel),
    ELECTRICITY("electricity", "宿舍电费", AppIcons.Bolt, AppDestination.Electricity),
    QZXY_WATER("qzxy_water", "趣智热水", AppIcons.Shower, AppDestination.QzxyWater),
    QIEKJ_LIFE("qiekj_life", "胖乖生活", AppIcons.LocalLaundry, AppDestination.QiekjLife),
    CAMPUS_CODE("campus_code", "吉职码", AppIcons.QrCode, AppDestination.CampusCode),
    CAMPUS_CARD("campus_card", "校园卡", AppIcons.AccountBalanceWallet, AppDestination.CampusCard),
    LOGISTICS_REPAIR("logistics_repair", "后勤报修", AppIcons.Build, AppDestination.Logistics(0)),
    LOGISTICS_LOST("logistics_lost", "失物二手", AppIcons.Storefront, AppDestination.Logistics(2)),
    LIBRARY("library", "图书馆", AppIcons.MenuBook, AppDestination.Library),
    CAMPUS_GUIDE("campus_guide", "校园指南", AppIcons.Explore, AppDestination.CampusGuide),
    SERVICE_HALL("service_hall", "办事大厅", AppIcons.HallService, AppDestination.ServiceHall),
    MESSAGE_CENTER("message_center", "消息待办", AppIcons.MarkEmailUnread, AppDestination.MessageCenter),
    VOLUNTEER("volunteer", "志愿服务", AppIcons.VolunteerHeart, AppDestination.Volunteer),
    NOTICE("notice", "通知公告", AppIcons.Campaign, AppDestination.Notice()),
}

/** 快捷入口的解析、持久化与替换规则；与 Compose 解耦，便于单测。 */
object HomeQuickActions {
    const val ROW_COUNT = 2
    const val DEFAULT_COLUMNS = 4
    const val SLOT_COUNT = ROW_COUNT * DEFAULT_COLUMNS

    /** 第一排保留原有四个入口，第二排放日常高频功能；旧版只保存过四项时自动补齐后四项。 */
    val default: List<HomeQuickAction> = listOf(
        HomeQuickAction.FREE_ROOM,
        HomeQuickAction.GRADES,
        HomeQuickAction.LEAVE,
        HomeQuickAction.COUNTDOWN,
        HomeQuickAction.PARCEL,
        HomeQuickAction.ELECTRICITY,
        HomeQuickAction.CAMPUS_CARD,
        HomeQuickAction.LIBRARY,
    )

    /**
     * 始终返回 [SLOT_COUNT] 个互不重复的入口。旧版本/新版本删除某项或数据损坏时，
     * 保留仍有效的顺序，并用默认入口补齐空位，而不是整组回退。
     */
    fun normalize(input: List<HomeQuickAction>): List<HomeQuickAction> {
        val result = ArrayList<HomeQuickAction>(SLOT_COUNT)
        for (item in input) {
            if (result.size >= SLOT_COUNT) break
            if (item !in result) result += item
        }
        for (item in default) {
            if (result.size >= SLOT_COUNT) break
            if (item !in result) result += item
        }
        return result
    }

    fun decode(raw: String?): List<HomeQuickAction> {
        if (raw.isNullOrBlank()) return default
        val byKey = HomeQuickAction.entries.associateBy { it.key }
        return normalize(raw.split(',').mapNotNull { byKey[it.trim()] })
    }

    fun encode(items: List<HomeQuickAction>): String =
        normalize(items).joinToString(",") { it.key }

    /**
     * 将 [index] 位置替换为 [replacement]。
     * 若目标已经在另一个位置，则两个位置互换，保证八个位置始终不重复。
     */
    fun replace(
        current: List<HomeQuickAction>,
        index: Int,
        replacement: HomeQuickAction,
    ): List<HomeQuickAction> {
        val normalized = normalize(current)
        if (index !in normalized.indices) return normalized
        val existingIndex = normalized.indexOf(replacement)
        if (existingIndex == index) return normalized
        return normalized.toMutableList().also { result ->
            val displaced = result[index]
            result[index] = replacement
            if (existingIndex >= 0) result[existingIndex] = displaced
        }
    }
}

/**
 * 编辑角标属于依附在图标上的叠层：跟随头部晚半拍出现，同组再按 45ms/拍渐次亮起，
 * 最多错峰 6 拍，长列表末尾不会累积额外等待。
 */
internal fun quickEditBadgeEnterDelayMs(index: Int): Int =
    AppMotion.followDelayMs() + AppMotion.staggerDelayMs(index)

/**
 * 根据水平拖动进度与松手速度决定最终展开或收起态：
 * - 轻快右滑直接展开，轻快左滑直接收起；
 * - 慢速跟手拖动按磁滞阈值（展开 28% / 收起 72%）落位，避免误触抖动。
 */
internal fun resolveQuickRowExpandTarget(
    progress: Float,
    velocityPxPerSec: Float,
    currentExpanded: Boolean,
    flingThresholdPx: Float,
): Boolean {
    if (velocityPxPerSec > flingThresholdPx) return true
    if (velocityPxPerSec < -flingThresholdPx) return false
    val clamped = progress.coerceIn(0f, 1f)
    return if (currentExpanded) clamped > 0.72f else clamped >= 0.28f
}

@Composable
fun MinimalQuickRow(
    items: List<HomeQuickAction>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (AppDestination) -> Unit,
    onReplace: (index: Int, action: HomeQuickAction) -> Unit,
    badges: Map<HomeQuickAction, String> = emptyMap(),
    alertDots: Set<HomeQuickAction> = emptySet(),
) {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var editing by rememberSaveable { mutableStateOf(false) }
    var replacingIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    val columns = if (density.fontScale >= 1.5f) 2 else 4
    val current = remember(items) { HomeQuickActions.normalize(items) }
    val rows = remember(current, columns) { current.chunked(columns) }
    val hasExtraRows = rows.size > 1
    val showExtraRows = (expanded || editing) && hasExtraRows
    val reduceMotion = rememberReduceMotion()
    val headerEnter = if (reduceMotion) snap<Float>() else AppMotion.panelSpec<Float>()
    val headerExpand = if (reduceMotion) snap<IntSize>() else AppMotion.panelSpec<IntSize>()
    val headerExit = if (reduceMotion) snap<Float>() else AppMotion.panelSpec<Float>(180)
    val headerShrink = if (reduceMotion) snap<IntSize>() else AppMotion.panelSpec<IntSize>(180)

    val expandProgress = remember { Animatable(if (showExtraRows) 1f else 0f) }
    val dragRubberX = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }

    val dragSpanPx = with(density) { 108.dp.toPx() }
    val flingThresholdPx = with(density) { 260.dp.toPx() }
    val maxRubberPx = with(density) { 9.dp.toPx() }
    val expandSpring = remember {
        spring<Float>(
            dampingRatio = 0.88f,
            stiffness = Spring.StiffnessMediumLow,
        )
    }
    val rubberSpring = remember {
        spring<Float>(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        )
    }

    LaunchedEffect(showExtraRows, reduceMotion) {
        if (dragging) return@LaunchedEffect
        val target = if (showExtraRows) 1f else 0f
        if (reduceMotion) {
            expandProgress.snapTo(target)
        } else {
            expandProgress.animateTo(target, animationSpec = expandSpring)
        }
    }

    val draggableState = rememberDraggableState { delta ->
        if (!hasExtraRows || editing) return@rememberDraggableState
        val rawNext = expandProgress.value + (delta / dragSpanPx)
        val clamped = rawNext.coerceIn(0f, 1f)
        val overPull = rawNext - clamped
        scope.launch {
            expandProgress.snapTo(clamped)
            // 仅在两端越界时施加极轻的阻尼位移，拖动区间内直接驱动第二排跟手展开。
            if (overPull != 0f) {
                val nextRubber = (dragRubberX.value + overPull * dragSpanPx * 0.25f)
                    .coerceIn(-maxRubberPx * 2f, maxRubberPx * 2f)
                dragRubberX.snapTo(nextRubber)
            } else if (dragRubberX.value != 0f) {
                dragRubberX.snapTo(0f)
            }
        }
    }

    PrecisionSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        containerColor = if (editing) {
            MaterialTheme.colorScheme.primaryContainer
                .copy(alpha = 0.35f)
                .opaqueCardColor(MaterialTheme.colorScheme.surfaceContainerLow)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp)
                .draggable(
                    state = draggableState,
                    orientation = Orientation.Horizontal,
                    enabled = hasExtraRows && !editing,
                    onDragStarted = { dragging = true },
                    onDragStopped = { velocity ->
                        dragging = false
                        val targetExpanded = resolveQuickRowExpandTarget(
                            progress = expandProgress.value,
                            velocityPxPerSec = velocity,
                            currentExpanded = expanded,
                            flingThresholdPx = flingThresholdPx,
                        )
                        if (targetExpanded != expanded) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onExpandedChange(targetExpanded)
                        }
                        val targetValue = if (targetExpanded) 1f else 0f
                        val initialVelocity = (velocity / dragSpanPx).coerceIn(-5f, 5f)
                        scope.launch {
                            if (reduceMotion) {
                                expandProgress.snapTo(targetValue)
                            } else {
                                expandProgress.animateTo(
                                    targetValue = targetValue,
                                    initialVelocity = initialVelocity,
                                    animationSpec = expandSpring,
                                )
                            }
                        }
                        scope.launch {
                            if (reduceMotion) {
                                dragRubberX.snapTo(0f)
                            } else {
                                dragRubberX.animateTo(0f, animationSpec = rubberSpring)
                            }
                        }
                    },
                ),
        ) {
            AnimatedVisibility(
                visible = editing,
                enter = fadeIn(animationSpec = headerEnter) + expandIn(animationSpec = headerExpand),
                exit = shrinkOut(animationSpec = headerShrink) + fadeOut(animationSpec = headerExit),
                label = "quickEditHeader",
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 4.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "编辑快捷功能",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "点按入口替换位置",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = {
                            replacingIndex = null
                            editing = false
                        },
                        contentPadding = PaddingValues(start = 10.dp, top = 4.dp, end = 4.dp, bottom = 4.dp),
                    ) {
                        Text("完成", fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            // 第一排始终展示；阻尼微位移只读 graphicsLayer，不触发重组。
            rows.firstOrNull()?.let { firstRow ->
                QuickActionTileRow(
                    rowItems = firstRow,
                    rowOffset = 0,
                    columns = columns,
                    editing = editing,
                    badges = badges,
                    alertDots = alertDots,
                    onClickItem = { index, item ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (editing) replacingIndex = index else onSelect(item.destination)
                    },
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        editing = true
                    },
                    modifier = Modifier.graphicsLayer {
                        val raw = dragRubberX.value
                        translationX = if (raw == 0f) 0f else (tanh((raw / maxRubberPx).toDouble()) * maxRubberPx).toFloat()
                    },
                )
            }

            // 第二排常驻组合树并由 Layout + graphicsLayer 驱动高度与透明度，消除 AnimatedVisibility 重建卡顿。
            if (hasExtraRows) {
                val extraRows = remember(rows) { rows.drop(1) }
                val topGapPx = with(density) { 8.dp.roundToPx() }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer { clip = expandProgress.value < 0.995f },
                ) {
                    Layout(
                        content = {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                extraRows.forEachIndexed { idx, rowItems ->
                                    QuickActionTileRow(
                                        rowItems = rowItems,
                                        rowOffset = (idx + 1) * columns,
                                        columns = columns,
                                        editing = editing,
                                        badges = badges,
                                        alertDots = alertDots,
                                        onClickItem = { index, item ->
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            if (editing) replacingIndex = index else onSelect(item.destination)
                                        },
                                        onLongClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            editing = true
                                        },
                                    )
                                }
                            }
                        },
                    ) { measurables, constraints ->
                        val p = expandProgress.value.coerceIn(0f, 1f)
                        if (p <= 0.002f) {
                            layout(constraints.maxWidth, 0) {}
                        } else {
                            val placeable = measurables.first().measure(constraints)
                            val fullHeight = placeable.height + topGapPx
                            val currentHeight = (fullHeight * p).roundToInt().coerceAtLeast(0)
                            layout(placeable.width, currentHeight) {
                                val yOffset = topGapPx - ((fullHeight * (1f - p)) * 0.45f).roundToInt()
                                placeable.placeWithLayer(0, yOffset) {
                                    alpha = ((p - 0.1f) / 0.9f).coerceIn(0f, 1f)
                                    val scale = 0.95f + 0.05f * p
                                    scaleX = scale
                                    scaleY = scale
                                    transformOrigin = TransformOrigin(0.5f, 0f)
                                }
                            }
                        }
                    }
                }

                if (!editing) {
                    val activeColor = MaterialTheme.colorScheme.primary
                    val inactiveColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)
                    val toggleDesc = if (expanded) "左滑或轻点收起第二排快捷应用" else "右滑或轻点展开第二排快捷应用"
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .semantics { contentDescription = toggleDesc }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Button,
                            ) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onExpandedChange(!expanded)
                            }
                            .padding(vertical = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.size(width = 30.dp, height = 4.dp)) {
                            val p = expandProgress.value.coerceIn(0f, 1f)
                            val dotD = size.height
                            val pillW = size.width - dotD - 5.dp.toPx()
                            val gap = 5.dp.toPx()
                            val radius = CornerRadius(dotD / 2f, dotD / 2f)
                            val leftW = pillW + (dotD - pillW) * p
                            val rightW = dotD + (pillW - dotD) * p
                            val leftColor = androidx.compose.ui.graphics.lerp(activeColor, inactiveColor, p)
                            val rightColor = androidx.compose.ui.graphics.lerp(inactiveColor, activeColor, p)
                            drawRoundRect(
                                color = leftColor,
                                topLeft = Offset.Zero,
                                size = Size(leftW, dotD),
                                cornerRadius = radius,
                            )
                            drawRoundRect(
                                color = rightColor,
                                topLeft = Offset(leftW + gap, 0f),
                                size = Size(rightW, dotD),
                                cornerRadius = radius,
                            )
                        }
                    }
                }
            }
        }
    }

    val index = replacingIndex
    if (index != null && index in current.indices) {
        QuickActionPickerSheet(
            current = current,
            replacingIndex = index,
            columns = columns,
            onDismiss = { replacingIndex = null },
            onPick = { action ->
                onReplace(index, action)
                replacingIndex = null
            },
        )
    }
}

@Composable
private fun QuickActionTileRow(
    rowItems: List<HomeQuickAction>,
    rowOffset: Int,
    columns: Int,
    editing: Boolean,
    badges: Map<HomeQuickAction, String>,
    alertDots: Set<HomeQuickAction>,
    onClickItem: (index: Int, item: HomeQuickAction) -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        rowItems.forEachIndexed { colIndex, item ->
            val index = rowOffset + colIndex
            QuickShortcutTile(
                item = item,
                editing = editing,
                orderIndex = index,
                badgeText = if (editing) null else badges[item],
                showAlertDot = !editing && item in alertDots,
                onClick = { onClickItem(index, item) },
                onLongClick = onLongClick,
                modifier = Modifier.weight(1f),
            )
        }
        repeat(columns - rowItems.size) { Spacer(Modifier.weight(1f)) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuickShortcutTile(
    item: HomeQuickAction,
    editing: Boolean,
    orderIndex: Int,
    badgeText: String?,
    showAlertDot: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tileInteraction = remember { MutableInteractionSource() }
    Column(
        modifier = modifier
            .hyperSpringPress(tileInteraction)
            .clip(RoundedCornerShape(AppRadii.Control))
            .combinedClickable(
                interactionSource = tileInteraction,
                indication = null,
                onClickLabel = if (editing) "替换${item.label}" else item.label,
                onLongClickLabel = "编辑快捷功能",
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        IconMicroBadge(
            badgeText = badgeText,
            showDot = showAlertDot,
            dotColor = MaterialTheme.colorScheme.error,
            cutoutColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(AppRadii.Nested))
                    .background(
                        if (editing) {
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
                        } else {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.78f)
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                MorphIcon(
                    icon = item.icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    size = 21.dp,
                    active = true,
                    duotoneFillAlpha = 0.16f,
                    interactionSource = tileInteraction,
                )
                QuickEditBadge(
                    visible = editing,
                    orderIndex = orderIndex,
                    modifier = Modifier.align(Alignment.TopEnd),
                )
            }
        }
        Text(
            text = item.label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 编辑态角标：独立成非 ColumnScope 的叠层入口，避免被外层 Column 的展开动画重载吸附。
 * 静止时尺寸、对齐与颜色与旧实现一致；仅在进入/退出编辑态时使用统一的跟随与落差曲线。
 */
@Composable
private fun QuickEditBadge(
    visible: Boolean,
    orderIndex: Int,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = rememberReduceMotion()
    val enterDelayMs = quickEditBadgeEnterDelayMs(orderIndex)
    val enter = if (reduceMotion) {
        snap<Float>()
    } else {
        AppMotion.followSpec<Float>(delayMillis = enterDelayMs)
    }
    val exit = if (reduceMotion) snap<Float>() else AppMotion.exitSpec<Float>()
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(animationSpec = enter) + scaleIn(animationSpec = enter, initialScale = 0.6f),
        exit = fadeOut(animationSpec = exit) + scaleOut(animationSpec = exit, targetScale = 0.6f),
        label = "quickEditBadge",
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(3.dp).size(17.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                MorphIcon(
                    icon = AppIcons.Edit,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    size = 10.dp,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickActionPickerSheet(
    current: List<HomeQuickAction>,
    replacingIndex: Int,
    columns: Int,
    onDismiss: () -> Unit,
    onPick: (HomeQuickAction) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = "替换快捷功能",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "点选要放入该位置的功能",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 410.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                items(
                    items = HomeQuickAction.entries,
                    key = { it.key },
                ) { action ->
                    val isCurrent = current.getOrNull(replacingIndex) == action
                    val usedAt = current.indexOf(action)
                    val usedElsewhere = usedAt >= 0 && usedAt != replacingIndex
                    Surface(
                        onClick = { onPick(action) },
                        shape = RoundedCornerShape(AppRadii.Card),
                        color = if (isCurrent) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        tonalElevation = 0.dp,
                        shadowElevation = if (isCurrent) AppElevation.ControlFocused else AppElevation.Card,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 100.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(AppRadii.Control))
                                    .background(
                                        if (isCurrent) MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
                                        else MaterialTheme.colorScheme.primaryContainer,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                MorphIcon(
                                    icon = action.icon,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    size = 19.dp,
                                )
                            }
                            Text(
                                text = action.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = when {
                                    isCurrent -> "当前"
                                    usedElsewhere -> "互换"
                                    else -> " "
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}
