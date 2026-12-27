package com.japt.pocket.v2.feature.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.AppRadii
import com.japt.pocket.v2.core.designsystem.HyperTextField
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.domain.chat.ChatPinnedMessage
import com.japt.pocket.v2.domain.chat.ChatReaction
import com.japt.pocket.v2.domain.chat.ChatReplyPreview

internal val TELEGRAM_QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🔥")

internal data class TelegramChatColors(
    val isDark: Boolean,
    val canvasBg: Color,
    val canvasPattern: Color,
    val topBarBg: Color,
    val outgoingBubble: Color,
    val outgoingText: Color,
    val outgoingMeta: Color,
    val outgoingQuoteBg: Color,
    val outgoingQuoteBar: Color,
    val incomingBubble: Color,
    val incomingText: Color,
    val incomingMeta: Color,
    val incomingQuoteBg: Color,
    val incomingQuoteBar: Color,
    val datePillBg: Color,
    val datePillText: Color,
    val highlightOverlay: Color,
    val selectedRowBg: Color,
    val reactionBg: Color,
    val reactionActiveBg: Color,
    val reactionText: Color,
    val reactionActiveText: Color,
    val onlineDot: Color,
    val senderPalette: List<Color>,
)

@Composable
internal fun rememberTelegramChatColors(): TelegramChatColors {
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.5f
    val accent = scheme.primary
    return remember(isDark, accent) {
        if (isDark) {
            TelegramChatColors(
                isDark = true,
                canvasBg = Color(0xFF0E1621),
                canvasPattern = Color(0xFF5A7A9C).copy(alpha = 0.09f),
                topBarBg = Color(0xFF17212B),
                outgoingBubble = Color(0xFF2B5278),
                outgoingText = Color(0xFFF5F8FC),
                outgoingMeta = Color(0xFFB5CCE2),
                outgoingQuoteBg = Color.White.copy(alpha = 0.11f),
                outgoingQuoteBar = Color(0xFF6AB2F2),
                incomingBubble = Color(0xFF182533),
                incomingText = Color(0xFFF5F5F7),
                incomingMeta = Color(0xFF7D8E9E),
                incomingQuoteBg = Color(0xFF6AB2F2).copy(alpha = 0.14f),
                incomingQuoteBar = Color(0xFF6AB2F2),
                datePillBg = Color(0xFF182533).copy(alpha = 0.88f),
                datePillText = Color(0xFFD6E2EE),
                highlightOverlay = Color(0xFF6AB2F2).copy(alpha = 0.22f),
                selectedRowBg = Color(0xFF6AB2F2).copy(alpha = 0.16f),
                reactionBg = Color(0xFF1F3042),
                reactionActiveBg = Color(0xFF34679A),
                reactionText = Color(0xFFE5EDF5),
                reactionActiveText = Color.White,
                onlineDot = Color(0xFF34C759),
                senderPalette = listOf(
                    Color(0xFF6AB2F2),
                    Color(0xFFFF7B7B),
                    Color(0xFF5FD48B),
                    Color(0xFFF6B756),
                    Color(0xFFC09BFF),
                    Color(0xFF5CD6E5),
                ),
            )
        } else {
            TelegramChatColors(
                isDark = false,
                canvasBg = Color(0xFFEBF2F9),
                canvasPattern = Color(0xFF7B9AB8).copy(alpha = 0.13f),
                topBarBg = Color.White,
                outgoingBubble = accent,
                outgoingText = Color.White,
                outgoingMeta = Color.White.copy(alpha = 0.78f),
                outgoingQuoteBg = Color.White.copy(alpha = 0.16f),
                outgoingQuoteBar = Color.White.copy(alpha = 0.90f),
                incomingBubble = Color.White,
                incomingText = Color(0xFF1D1D1F),
                incomingMeta = Color(0xFF86868B),
                incomingQuoteBg = accent.copy(alpha = 0.08f),
                incomingQuoteBar = accent,
                datePillBg = Color(0xFF1E344B).copy(alpha = 0.24f),
                datePillText = Color.White,
                highlightOverlay = accent.copy(alpha = 0.16f),
                selectedRowBg = accent.copy(alpha = 0.12f),
                reactionBg = Color.White.copy(alpha = 0.94f),
                reactionActiveBg = accent,
                reactionText = Color(0xFF1D1D1F),
                reactionActiveText = Color.White,
                onlineDot = Color(0xFF34C759),
                senderPalette = listOf(
                    Color(0xFF1E7CE8),
                    Color(0xFFD94848),
                    Color(0xFF169C53),
                    Color(0xFFD97706),
                    Color(0xFF7C3AED),
                    Color(0xFF0891B2),
                ),
            )
        }
    }
}

internal fun TelegramChatColors.senderNameColor(senderId: String): Color =
    senderPalette[(senderId.hashCode() and Int.MAX_VALUE) % senderPalette.size]

internal fun telegramBubbleShape(
    outgoing: Boolean,
    isFirstInGroup: Boolean,
    isLastInGroup: Boolean,
): Shape {
    val outer = AppRadii.Card
    val inner = AppRadii.Fine
    val tail = AppRadii.Micro
    return if (outgoing) {
        RoundedCornerShape(
            topStart = outer,
            topEnd = if (isFirstInGroup) outer else inner,
            bottomEnd = if (isLastInGroup) tail else inner,
            bottomStart = outer,
        )
    } else {
        RoundedCornerShape(
            topStart = if (isFirstInGroup) outer else inner,
            topEnd = outer,
            bottomEnd = outer,
            bottomStart = if (isLastInGroup) tail else inner,
        )
    }
}

/**
 * Telegram 风格柔和几何微纹画布：零位图资源开销，浅色清雅淡蓝灰、深色午夜深蓝。
 */
@Composable
internal fun TelegramChatCanvasBackground(
    colors: TelegramChatColors,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.background(colors.canvasBg)) {
        val stepX = 76.dp.toPx()
        val stepY = 76.dp.toPx()
        val stroke = Stroke(width = 1.2.dp.toPx())
        val dotR = 2.dp.toPx()
        val pillW = 16.dp.toPx()
        val pillH = 11.dp.toPx()
        val pillRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
        val cols = (size.width / stepX).toInt() + 2
        val rows = (size.height / stepY).toInt() + 2
        for (r in 0 until rows) {
            val offsetX = if (r % 2 == 0) 0f else stepX * 0.5f
            val cy = r * stepY + 26.dp.toPx()
            for (c in 0 until cols) {
                val cx = c * stepX + offsetX + 20.dp.toPx()
                when ((r * 3 + c) % 4) {
                    0 -> drawRoundRect(
                        color = colors.canvasPattern,
                        topLeft = Offset(cx - pillW / 2f, cy - pillH / 2f),
                        size = Size(pillW, pillH),
                        cornerRadius = pillRadius,
                        style = stroke,
                    )
                    1 -> drawCircle(
                        color = colors.canvasPattern,
                        radius = 6.dp.toPx(),
                        center = Offset(cx, cy),
                        style = stroke,
                    )
                    2 -> {
                        val arm = 4.5.dp.toPx()
                        drawLine(
                            color = colors.canvasPattern,
                            start = Offset(cx - arm, cy),
                            end = Offset(cx + arm, cy),
                            strokeWidth = 1.2.dp.toPx(),
                        )
                        drawLine(
                            color = colors.canvasPattern,
                            start = Offset(cx, cy - arm),
                            end = Offset(cx, cy + arm),
                            strokeWidth = 1.2.dp.toPx(),
                        )
                    }
                    else -> drawCircle(
                        color = colors.canvasPattern,
                        radius = dotR,
                        center = Offset(cx, cy),
                    )
                }
            }
        }
    }
}

@Composable
internal fun TelegramPinnedBanner(
    pinned: ChatPinnedMessage,
    colors: TelegramChatColors,
    onClick: () -> Unit,
) {
    Surface(
        color = colors.topBarBg,
        shadowElevation = AppElevation.Card,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .height(30.dp)
                        .clip(RoundedCornerShape(AppRadii.Pill))
                        .background(MaterialTheme.colorScheme.primary),
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "置顶消息",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                    Text(
                        text = if (pinned.senderName.isNotBlank()) "${pinned.senderName}: ${pinned.text}" else pinned.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TelegramSelectionTopBar(
    selectedCount: Int,
    canRecallSelected: Boolean,
    colors: TelegramChatColors,
    onCopySelected: () -> Unit,
    onRecallSelected: () -> Unit,
    onClearSelection: () -> Unit,
) {
    Surface(color = colors.topBarBg, shadowElevation = AppElevation.Card) {
        Column(modifier = Modifier.statusBarsPadding()) {
            TopAppBar(
                windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
                title = {
                    Text(
                        text = "已选 $selectedCount 条",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onClearSelection) {
                        MorphIcon(AppIcons.Close, contentDescription = "取消多选")
                    }
                },
                actions = {
                    IconButton(onClick = onCopySelected) {
                        MorphIcon(AppIcons.ContentCopy, contentDescription = "复制已选消息")
                    }
                    if (canRecallSelected) {
                        IconButton(onClick = onRecallSelected) {
                            MorphIcon(
                                AppIcons.Delete,
                                contentDescription = "撤回已选消息",
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.topBarBg),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TelegramSearchTopBar(
    query: String,
    matchIndex: Int,
    matchCount: Int,
    colors: TelegramChatColors,
    onQueryChange: (String) -> Unit,
    onPrevMatch: () -> Unit,
    onNextMatch: () -> Unit,
    onClose: () -> Unit,
) {
    Surface(color = colors.topBarBg, shadowElevation = AppElevation.Card) {
        Row(
            modifier = Modifier
                .statusBarsPadding()
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(onClick = onClose) {
                MorphIcon(AppIcons.ArrowBack, contentDescription = "关闭搜索")
            }
            HyperTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("搜索聊天记录…") },
                singleLine = true,
                shape = RoundedCornerShape(AppRadii.Pill),
                modifier = Modifier.weight(1f),
            )
            if (query.isNotBlank()) {
                Text(
                    text = if (matchCount > 0) "${matchIndex + 1}/$matchCount" else "0/0",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                IconButton(onClick = onPrevMatch, enabled = matchCount > 0) {
                    MorphIcon(AppIcons.ExpandLess, contentDescription = "上一条匹配")
                }
                IconButton(onClick = onNextMatch, enabled = matchCount > 0) {
                    MorphIcon(AppIcons.ExpandMore, contentDescription = "下一条匹配")
                }
            }
        }
    }
}

@Composable
internal fun TelegramReplyQuoteBox(
    reply: ChatReplyPreview,
    outgoing: Boolean,
    colors: TelegramChatColors,
    onClick: () -> Unit,
) {
    val bg = if (outgoing) colors.outgoingQuoteBg else colors.incomingQuoteBg
    val bar = if (outgoing) colors.outgoingQuoteBar else colors.incomingQuoteBar
    val titleColor = if (outgoing) Color.White else colors.incomingQuoteBar
    val bodyColor = if (outgoing) Color.White.copy(alpha = 0.84f) else colors.incomingText.copy(alpha = 0.78f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(AppRadii.Fine))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(2.5.dp)
                .height(28.dp)
                .clip(RoundedCornerShape(AppRadii.Pill))
                .background(bar),
        )
        Spacer(Modifier.width(7.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = reply.senderName.ifBlank { "原消息" },
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = reply.text.ifBlank { "查看原消息" },
                style = MaterialTheme.typography.labelSmall,
                color = bodyColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TelegramReactionChipsRow(
    reactions: List<ChatReaction>,
    outgoing: Boolean,
    colors: TelegramChatColors,
    onToggle: (String) -> Unit,
) {
    if (reactions.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp, if (outgoing) Alignment.End else Alignment.Start),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.padding(top = 4.dp),
    ) {
        reactions.forEach { reaction ->
            val bg = if (reaction.me) colors.reactionActiveBg else colors.reactionBg
            val fg = if (reaction.me) colors.reactionActiveText else colors.reactionText
            Surface(
                shape = RoundedCornerShape(AppRadii.Pill),
                color = bg,
                shadowElevation = if (reaction.me) 1.dp else 0.5.dp,
                modifier = Modifier
                    .clip(RoundedCornerShape(AppRadii.Pill))
                    .clickable { onToggle(reaction.emoji) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(text = reaction.emoji, fontSize = 13.sp)
                    Text(
                        text = reaction.count.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = fg,
                    )
                }
            }
        }
    }
}

@Composable
internal fun TelegramComposerContextStrip(
    replyingTo: ChatUiMessage?,
    editingMessage: ChatUiMessage?,
    onCancel: () -> Unit,
) {
    val active = replyingTo != null || editingMessage != null
    val reduceMotion = rememberReduceMotion()
    AnimatedVisibility(
        visible = active,
        enter = fadeIn(if (reduceMotion) snap() else AppMotion.enterSpec()) +
            expandVertically(if (reduceMotion) snap() else AppMotion.enterSpec<IntSize>()),
        exit = fadeOut(if (reduceMotion) snap() else AppMotion.exitSpec()) +
            shrinkVertically(if (reduceMotion) snap() else AppMotion.exitSpec<IntSize>()),
    ) {
        val isEdit = editingMessage != null
        val title = if (isEdit) "编辑消息" else "回复 ${replyingTo?.senderName.orEmpty()}"
        val preview = if (isEdit) {
            editingMessage?.text.orEmpty()
        } else {
            when (replyingTo?.msgType) {
                "image" -> if (replyingTo.text.isNotBlank()) "[图片] ${replyingTo.text}" else "[图片]"
                "sticker" -> if (replyingTo.text.isNotBlank()) "[表情包] ${replyingTo.text}" else "[表情包]"
                else -> replyingTo?.text.orEmpty()
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(30.dp)
                    .clip(RoundedCornerShape(AppRadii.Pill))
                    .background(MaterialTheme.colorScheme.primary),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onCancel) {
                MorphIcon(AppIcons.Close, contentDescription = "取消", size = 18.dp)
            }
        }
    }
}

@Composable
internal fun TelegramScrollToBottomFab(
    visible: Boolean,
    unreadCount: Int,
    colors: TelegramChatColors,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = rememberReduceMotion()
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(if (reduceMotion) snap() else AppMotion.enterSpec()) +
            scaleIn(if (reduceMotion) snap() else AppMotion.enterSpec(), initialScale = 0.82f),
        exit = fadeOut(if (reduceMotion) snap() else AppMotion.exitSpec()) +
            scaleOut(if (reduceMotion) snap() else AppMotion.exitSpec(), targetScale = 0.82f),
        modifier = modifier,
    ) {
        Box(contentAlignment = Alignment.TopCenter) {
            Surface(
                onClick = onClick,
                shape = CircleShape,
                color = colors.topBarBg,
                contentColor = MaterialTheme.colorScheme.onSurface,
                shadowElevation = AppElevation.Floating,
                modifier = Modifier.padding(top = if (unreadCount > 0) 10.dp else 0.dp).size(42.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    MorphIcon(AppIcons.ExpandMore, contentDescription = "回到底部", size = 22.dp)
                }
            }
            if (unreadCount > 0) {
                Surface(
                    shape = RoundedCornerShape(AppRadii.Pill),
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = Color.White,
                ) {
                    Text(
                        text = if (unreadCount > 99) "99+" else unreadCount.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

/**
 * Telegram 标志性长按消息浮层：
 * 暗色蒙层聚焦当前气泡 + 上方悬浮快捷表情回应条 + 下方圆角功能菜单（回复 / 复制 / @提及 / 编辑 / 多选 / 撤回）。
 */
@Composable
internal fun TelegramMessageContextOverlay(
    message: ChatUiMessage,
    colors: TelegramChatColors,
    loadMedia: suspend (String) -> Pair<ByteArray, String>?,
    onReact: (String) -> Unit,
    onReply: () -> Unit,
    onCopy: () -> Unit,
    onSaveAsSticker: () -> Unit,
    onMention: () -> Unit,
    onEdit: () -> Unit,
    onMultiSelect: () -> Unit,
    onRecall: () -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val haptics = LocalHapticFeedback.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val reduceMotion = rememberReduceMotion()
    var shown by remember(message.clientId) { mutableStateOf(reduceMotion) }
    LaunchedEffect(message.clientId) {
        // 打开长按功能菜单时立即收起输入法并清除焦点，避免键盘遮挡菜单
        keyboardController?.hide()
        focusManager.clearFocus(force = true)
        shown = true
    }
    val anim by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = if (reduceMotion) snap() else AppMotion.enterSpec(),
        label = "tg_context_overlay",
    )
    val myReactions = remember(message.reactions) {
        message.reactions.filter { it.me }.mapTo(HashSet()) { it.emoji }
    }
    val canEditOrRecall = message.outgoing && message.delivery == ChatDelivery.Sent && message.serverId != null
    val canReplyOrReact = message.delivery == ChatDelivery.Sent && message.serverId != null

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.52f * anim))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp)
                .graphicsLayer {
                    alpha = anim
                    val s = 0.92f + 0.08f * anim
                    scaleX = s
                    scaleY = s
                },
            horizontalAlignment = if (message.outgoing) Alignment.End else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 1. 顶部快捷表情回应浮条
            if (canReplyOrReact) {
                Surface(
                    shape = RoundedCornerShape(AppRadii.Pill),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shadowElevation = AppElevation.Floating,
                    modifier = Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TELEGRAM_QUICK_REACTIONS.forEach { emoji ->
                            val reacted = emoji in myReactions
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (reacted) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                        else Color.Transparent,
                                    )
                                    .clickable {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onReact(emoji)
                                        onDismiss()
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(text = emoji, fontSize = 22.sp)
                            }
                        }
                    }
                }
            }

            // 2. 聚焦高亮的原消息预览（区分文本 / 大表情 / 图片与表情包）
            when {
                message.isEmojiSticker -> {
                    Text(
                        text = message.text,
                        fontSize = 56.sp,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                message.isMedia && !message.mediaId.isNullOrBlank() -> {
                    Surface(
                        shape = RoundedCornerShape(AppRadii.Card),
                        color = Color.Transparent,
                        shadowElevation = AppElevation.Floating,
                        modifier = Modifier
                            .size(148.dp)
                            .clip(RoundedCornerShape(AppRadii.Card))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {},
                            ),
                    ) {
                        ChatRemoteMediaView(
                            mediaId = message.mediaId,
                            mediaMime = message.mediaMime,
                            loadMedia = loadMedia,
                            fitCenter = message.msgType == "sticker",
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                else -> {
                    Surface(
                        shape = telegramBubbleShape(outgoing = message.outgoing, isFirstInGroup = true, isLastInGroup = true),
                        color = if (message.outgoing) colors.outgoingBubble else colors.incomingBubble,
                        contentColor = if (message.outgoing) colors.outgoingText else colors.incomingText,
                        shadowElevation = AppElevation.Floating,
                        modifier = Modifier
                            .widthIn(max = 286.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {},
                            ),
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp)) {
                            if (!message.outgoing) {
                                Text(
                                    text = message.senderName,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.senderNameColor(message.senderId),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                            }
                            Text(
                                text = message.text,
                                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp),
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // 3. Telegram 风格功能菜单
            Surface(
                shape = RoundedCornerShape(AppRadii.Hero),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                shadowElevation = AppElevation.Floating,
                modifier = Modifier
                    .widthIn(min = 216.dp, max = 256.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    if (canReplyOrReact) {
                        TelegramMenuActionRow(
                            icon = AppIcons.Forum,
                            label = "回复",
                            onClick = {
                                onDismiss()
                                onReply()
                            },
                        )
                    }
                    if (message.isMedia) {
                        TelegramMenuActionRow(
                            icon = AppIcons.Star,
                            label = "存为表情包",
                            onClick = {
                                onDismiss()
                                onSaveAsSticker()
                            },
                        )
                    }
                    if (message.text.isNotBlank()) {
                        TelegramMenuActionRow(
                            icon = AppIcons.ContentCopy,
                            label = "复制",
                            onClick = {
                                onDismiss()
                                onCopy()
                            },
                        )
                    }
                    if (!message.outgoing) {
                        TelegramMenuActionRow(
                            icon = AppIcons.PersonOutline,
                            label = "@提及 ${message.senderName}",
                            onClick = {
                                onDismiss()
                                onMention()
                            },
                        )
                    }
                    if (canEditOrRecall && message.isText) {
                        TelegramMenuActionRow(
                            icon = AppIcons.Edit,
                            label = "编辑",
                            onClick = {
                                onDismiss()
                                onEdit()
                            },
                        )
                    }
                    TelegramMenuActionRow(
                        icon = AppIcons.CheckCircle,
                        label = "多选",
                        onClick = {
                            onDismiss()
                            onMultiSelect()
                        },
                    )
                    if (canEditOrRecall) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                        )
                        TelegramMenuActionRow(
                            icon = AppIcons.Delete,
                            label = "撤回消息",
                            tint = MaterialTheme.colorScheme.error,
                            onClick = {
                                onDismiss()
                                onRecall()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TelegramMenuActionRow(
    icon: MorphGlyph,
    label: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MorphIcon(icon = icon, contentDescription = null, tint = tint, size = 19.dp)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
