package com.japt.pocket.v2.feature.home

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.core.navigation.LocalBottomBarOverlayPadding

/**
 * 首页布局编辑页：纵向拖动卡片右侧手柄排序，点眼睛显示/隐藏，所有修改即时生效并自动保存。
 */
@Composable
fun HomeLayoutEditorScreen(
    layout: HomeLayout,
    onMove: (HomeSection, Int) -> Unit,
    onToggleVisibility: (HomeSection) -> Unit,
    onReset: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeLayout = remember(layout) { layout.normalized() }
    val listState = rememberLazyListState()
    val reduceMotion = rememberReduceMotion()
    val haptics = LocalHapticFeedback.current
    val latestOrder by rememberUpdatedState(safeLayout.order)
    val currentOnMove by rememberUpdatedState(onMove)
    var draggedSection by remember { mutableStateOf<HomeSection?>(null) }
    var dragAccumulator by remember { mutableFloatStateOf(0f) }
    val visibleCount = safeLayout.order.count { it !in safeLayout.hidden }
    val isDefault = safeLayout == HomeLayout()

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "编辑首页",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "按住右侧手柄上下拖动排序，点眼睛显示或隐藏",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FilledTonalButton(onClick = onDone) {
                MorphIcon(
                    icon = AppIcons.Check,
                    contentDescription = null,
                    size = 17.dp,
                )
                Spacer(Modifier.width(5.dp))
                Text("完成", fontWeight = FontWeight.SemiBold)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "已显示 $visibleCount / ${safeLayout.order.size} 个卡片 · 修改自动保存",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onReset,
                enabled = !isDefault,
            ) {
                MorphIcon(
                    icon = AppIcons.Refresh,
                    contentDescription = null,
                    size = 16.dp,
                    tint = if (isDefault) {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                )
                Spacer(Modifier.width(4.dp))
                Text("恢复默认")
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 4.dp,
                bottom = 28.dp + LocalBottomBarOverlayPadding.current,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(
                items = safeLayout.order,
                key = { _, section -> section.key },
            ) { index, section ->
                val isHidden = section in safeLayout.hidden
                val isDragging = draggedSection == section
                val itemMotion = if (reduceMotion) {
                    Modifier
                } else {
                    Modifier.animateItem(
                        fadeInSpec = AppMotion.enterSpec<Float>(),
                        placementSpec = AppMotion.settleSpec<IntOffset>(),
                        fadeOutSpec = AppMotion.exitSpec<Float>(),
                    )
                }
                val containerColor = when {
                    isDragging -> MaterialTheme.colorScheme.primaryContainer
                    isHidden -> MaterialTheme.colorScheme.surfaceContainerLowest
                    else -> MaterialTheme.colorScheme.surfaceContainerLow
                }

                Surface(
                    shape = RoundedCornerShape(AppRadii.Hero),
                    color = containerColor,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    shadowElevation = if (isDragging) 8.dp else AppElevation.Card,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(itemMotion)
                        .graphicsLayer {
                            val scale = if (isDragging) 1.018f else 1f
                            scaleX = scale
                            scaleY = scale
                        },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 84.dp)
                            .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = if (isHidden) {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            },
                            contentColor = if (isHidden) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = (index + 1).toString(),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                MorphIcon(
                                    icon = section.icon,
                                    contentDescription = null,
                                    size = 18.dp,
                                    tint = if (isHidden) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                    active = !isHidden,
                                )
                                Text(
                                    text = section.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (isHidden) {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ) {
                                        Text(
                                            text = "已隐藏",
                                            fontSize = 10.sp,
                                            lineHeight = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = section.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        IconButton(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onToggleVisibility(section)
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            MorphIcon(
                                icon = if (isHidden) AppIcons.VisibilityOff else AppIcons.Visibility,
                                contentDescription = if (isHidden) "显示${section.title}" else "隐藏${section.title}",
                                size = 20.dp,
                                tint = if (isHidden) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(AppRadii.Nested))
                                .background(
                                    if (isDragging) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f)
                                    },
                                )
                                .semantics {
                                    contentDescription = "拖动${section.title}调整顺序"
                                    customActions = buildList {
                                        if (index > 0) {
                                            add(
                                                CustomAccessibilityAction("上移${section.title}") {
                                                    currentOnMove(section, index - 1)
                                                    true
                                                },
                                            )
                                        }
                                        if (index < latestOrder.lastIndex) {
                                            add(
                                                CustomAccessibilityAction("下移${section.title}") {
                                                    currentOnMove(section, index + 1)
                                                    true
                                                },
                                            )
                                        }
                                    }
                                }
                                .pointerInput(section) {
                                    detectDragGestures(
                                        onDragStart = {
                                            draggedSection = section
                                            dragAccumulator = 0f
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            dragAccumulator += dragAmount.y
                                            val order = latestOrder
                                            val from = order.indexOf(section)
                                            if (from < 0) return@detectDragGestures
                                            val rowSize = listState.layoutInfo.visibleItemsInfo
                                                .firstOrNull { it.key == section.key }
                                                ?.size
                                                ?.toFloat()
                                                ?: 1f
                                            val threshold = (rowSize * 0.46f).coerceAtLeast(1f)
                                            if (dragAccumulator > threshold && from < order.lastIndex) {
                                                currentOnMove(section, from + 1)
                                                dragAccumulator = 0f
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            } else if (dragAccumulator < -threshold && from > 0) {
                                                currentOnMove(section, from - 1)
                                                dragAccumulator = 0f
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                        },
                                        onDragEnd = {
                                            draggedSection = null
                                            dragAccumulator = 0f
                                        },
                                        onDragCancel = {
                                            draggedSection = null
                                            dragAccumulator = 0f
                                        },
                                    )
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            val dotColor = if (isDragging) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                            }
                            Canvas(modifier = Modifier.size(20.dp)) {
                                val unit = size.minDimension / 20f
                                val columns = listOf(6f, 14f)
                                val rows = listOf(4f, 10f, 16f)
                                columns.forEach { cx ->
                                    rows.forEach { cy ->
                                        drawCircle(
                                            color = dotColor,
                                            radius = 1.65f * unit,
                                            center = Offset(cx * unit, cy * unit),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
