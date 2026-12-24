package com.japt.pocket.v2.feature.home

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandIn
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkOut
import androidx.compose.animation.core.snap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.hyperSpringPress
import com.japt.pocket.v2.core.designsystem.opaqueCardColor
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.core.navigation.AppDestination

/**
 * 首页 Hero 下方四个快捷入口的稳定标识。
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
    const val SLOT_COUNT = 4

    val default: List<HomeQuickAction> = listOf(
        HomeQuickAction.FREE_ROOM,
        HomeQuickAction.GRADES,
        HomeQuickAction.LEAVE,
        HomeQuickAction.COUNTDOWN,
    )

    /**
     * 始终返回四个互不重复的入口。旧版本/新版本删除某项或数据损坏时，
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
     * 若目标已经在另一个位置，则两个位置互换，保证四项始终不重复。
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

@Composable
fun MinimalQuickRow(
    items: List<HomeQuickAction>,
    onSelect: (AppDestination) -> Unit,
    onReplace: (index: Int, action: HomeQuickAction) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    var editing by rememberSaveable { mutableStateOf(false) }
    var replacingIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    val columns = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f) 2 else 4
    val current = remember(items) { HomeQuickActions.normalize(items) }
    val reduceMotion = rememberReduceMotion()
    val headerEnter = if (reduceMotion) {
        snap<Float>()
    } else {
        AppMotion.enterSpec<Float>()
    }
    val headerExpand = if (reduceMotion) {
        snap<IntSize>()
    } else {
        AppMotion.enterSpec<IntSize>()
    }
    val headerExit = if (reduceMotion) snap<Float>() else AppMotion.exitSpec<Float>()
    val headerShrink = if (reduceMotion) snap<IntSize>() else AppMotion.exitSpec<IntSize>()

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AnimatedVisibility(
            visible = editing,
            enter = fadeIn(animationSpec = headerEnter) + expandIn(animationSpec = headerExpand),
            exit = shrinkOut(animationSpec = headerShrink) + fadeOut(animationSpec = headerExit),
            label = "quickEditHeader",
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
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
                        text = "点按入口进行替换，已使用的功能会与当前位置互换",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = {
                        replacingIndex = null
                        editing = false
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("完成", fontWeight = FontWeight.SemiBold)
                }
            }
        }

        current.chunked(columns).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                rowItems.forEachIndexed { columnIndex, item ->
                    val index = current.indexOf(item).takeIf { it >= 0 } ?: columnIndex
                    QuickShortcutTile(
                        item = item,
                        editing = editing,
                        orderIndex = index,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (editing) replacingIndex = index else onSelect(item.destination)
                        },
                        onLongClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            editing = true
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(columns - rowItems.size) { Spacer(Modifier.weight(1f)) }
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuickShortcutTile(
    item: HomeQuickAction,
    editing: Boolean,
    orderIndex: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tileInteraction = remember { MutableInteractionSource() }
    val shape = MaterialTheme.shapes.large
    Surface(
        shape = shape,
        color = if (editing) {
            MaterialTheme.colorScheme.primaryContainer
                .copy(alpha = 0.55f)
                .opaqueCardColor(MaterialTheme.colorScheme.surface)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        tonalElevation = 0.dp,
        shadowElevation = if (editing) AppElevation.ControlFocused else AppElevation.Card,
        modifier = modifier
            .hyperSpringPress(tileInteraction)
            .combinedClickable(
                interactionSource = tileInteraction,
                indication = null,
                onClickLabel = if (editing) "替换${item.label}" else item.label,
                onLongClickLabel = "编辑快捷功能",
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 14.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(AppRadii.Nested))
                    .background(
                        if (editing) MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
                        else MaterialTheme.colorScheme.primaryContainer,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                MorphIcon(
                    icon = item.icon,
                    // 下方可见标题已向可点击父节点提供名称，装饰图标不再重复朗读。
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    size = 21.dp,
                    interactionSource = tileInteraction,
                )
                QuickEditBadge(
                    visible = editing,
                    orderIndex = orderIndex,
                    modifier = Modifier.align(Alignment.TopEnd),
                )
            }
            Text(
                text = item.label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
                text = "选择要放到这个位置的功能；已使用的功能会与当前位置互换。",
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
