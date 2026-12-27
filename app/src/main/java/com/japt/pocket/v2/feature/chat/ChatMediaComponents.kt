package com.japt.pocket.v2.feature.chat

import android.graphics.BitmapFactory
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppRadii
import com.japt.pocket.v2.core.designsystem.MorphIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val TELEGRAM_EMOJI_STICKERS = listOf(
    "😀", "😂", "🤣", "🥹", "😍", "🥳",
    "😎", "🤔", "🫡", "😭", "😱", "🤯",
    "😡", "🥺", "🙏", "👍", "👎", "❤️",
    "🔥", "🎉", "✨", "💯", "☕", "🚀",
)

/**
 * 依据原图宽高与最大/最小盒子尺寸，算出严格满足边界约束的精确展示宽高（Dp）。
 * 彻底避免 widthIn/heightIn + aspectRatio 约束冲突导致的测量溢出与行间重叠。
 */
internal fun computeChatMediaBoxSize(
    mediaWidth: Int,
    mediaHeight: Int,
    maxWidthDp: Float,
    maxHeightDp: Float,
    minWidthDp: Float = 88f,
    minHeightDp: Float = 88f,
    defaultRatio: Float = 4f / 3f,
): Pair<Dp, Dp> {
    val rawRatio = if (mediaWidth > 0 && mediaHeight > 0) {
        mediaWidth.toFloat() / mediaHeight.toFloat()
    } else {
        defaultRatio
    }
    val minRatio = (minWidthDp / maxHeightDp).coerceAtLeast(0.5f)
    val maxRatio = (maxWidthDp / minHeightDp).coerceAtMost(2.2f)
    val ratio = rawRatio.coerceIn(minRatio, maxRatio)
    val widthFromHeight = maxHeightDp * ratio
    val (w, h) = if (widthFromHeight <= maxWidthDp) {
        widthFromHeight to maxHeightDp
    } else {
        maxWidthDp to (maxWidthDp / ratio)
    }
    return w.coerceIn(minWidthDp, maxWidthDp).dp to h.coerceIn(minHeightDp, maxHeightDp).dp
}

private sealed interface DecodedChatVisual {
    data object Loading : DecodedChatVisual
    data object Unavailable : DecodedChatVisual
    data class Static(val bitmap: ImageBitmap) : DecodedChatVisual
    data class Animated(val drawable: Drawable) : DecodedChatVisual
}

/**
 * 渲染聊天室服务端图片 / GIF 动图：
 * 先查内存 LruCache，再查磁盘 cacheDir/chat_media，未命中再通过带鉴权的 [loadMedia] 拉取。
 */
@Composable
internal fun ChatRemoteMediaView(
    mediaId: String,
    mediaMime: String,
    loadMedia: suspend (String) -> Pair<ByteArray, String>?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    fitCenter: Boolean = false,
) {
    val context = LocalContext.current
    var visual by remember(mediaId) { mutableStateOf<DecodedChatVisual>(DecodedChatVisual.Loading) }

    LaunchedEffect(mediaId) {
        val cached = ChatMediaCache.getMemory(mediaId)
            ?: withContext(Dispatchers.IO) { ChatMediaCache.get(context, mediaId) }
        val resolved = cached ?: loadMedia(mediaId)?.also { (bytes, mime) ->
            withContext(Dispatchers.IO) { ChatMediaCache.put(context, mediaId, bytes, mime) }
        }
        if (resolved == null || resolved.first.isEmpty()) {
            visual = DecodedChatVisual.Unavailable
            return@LaunchedEffect
        }
        val (bytes, resolvedMime) = resolved
        val isGif = isGifBytes(bytes) || resolvedMime == "image/gif" || mediaMime == "image/gif"
        visual = withContext(Dispatchers.IO) {
            if (isGif) {
                val drawable = decodeChatDrawable(bytes)
                if (drawable != null) DecodedChatVisual.Animated(drawable)
                else DecodedChatVisual.Unavailable
            } else {
                val bmp = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
                if (bmp != null) DecodedChatVisual.Static(bmp)
                else DecodedChatVisual.Unavailable
            }
        }
    }

    ChatDecodedVisualBox(
        visual = visual,
        contentScale = contentScale,
        fitCenter = fitCenter,
        modifier = modifier,
    )
}

/**
 * 渲染本地表情包文件（支持静态图与 GIF 动图）。
 */
@Composable
internal fun ChatLocalStickerView(
    sticker: FavoriteSticker,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var visual by remember(sticker.id) { mutableStateOf<DecodedChatVisual>(DecodedChatVisual.Loading) }

    LaunchedEffect(sticker.id) {
        visual = withContext(Dispatchers.IO) {
            val bytes = ChatFavoriteStickerStore.readBytes(context, sticker)
                ?: return@withContext DecodedChatVisual.Unavailable
            val isGif = isGifBytes(bytes) || sticker.mime == "image/gif"
            if (isGif) {
                val drawable = decodeChatDrawable(bytes)
                if (drawable != null) DecodedChatVisual.Animated(drawable)
                else DecodedChatVisual.Unavailable
            } else {
                val bmp = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
                if (bmp != null) DecodedChatVisual.Static(bmp)
                else DecodedChatVisual.Unavailable
            }
        }
    }

    ChatDecodedVisualBox(
        visual = visual,
        contentScale = ContentScale.Fit,
        fitCenter = true,
        modifier = modifier,
    )
}

@Composable
private fun ChatDecodedVisualBox(
    visual: DecodedChatVisual,
    contentScale: ContentScale,
    fitCenter: Boolean,
    modifier: Modifier = Modifier,
) {
    val showPlaceholderBg = visual is DecodedChatVisual.Loading || visual is DecodedChatVisual.Unavailable
    Box(
        modifier = if (showPlaceholderBg) {
            modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f))
        } else {
            modifier
        },
        contentAlignment = Alignment.Center,
    ) {
        when (visual) {
            DecodedChatVisual.Loading -> {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            DecodedChatVisual.Unavailable -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(8.dp),
                ) {
                    MorphIcon(
                        AppIcons.PhotoLibrary,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        size = 20.dp,
                    )
                    Text(
                        text = "图片已过期",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            is DecodedChatVisual.Static -> {
                Image(
                    bitmap = visual.bitmap,
                    contentDescription = "聊天图片",
                    contentScale = contentScale,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            is DecodedChatVisual.Animated -> {
                AndroidView(
                    factory = { ctx ->
                        ImageView(ctx).apply {
                            scaleType = if (fitCenter) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
                            adjustViewBounds = false
                            clipToOutline = true
                        }
                    },
                    update = { view ->
                        view.scaleType = if (fitCenter) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
                        if (view.drawable !== visual.drawable) {
                            view.setImageDrawable(visual.drawable)
                        }
                        (visual.drawable as? Animatable)?.let { anim ->
                            if (!anim.isRunning) anim.start()
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/**
 * 双标签表情面板：
 * - Tab 0：大表情贴纸（24 个无气泡大号表情，一键发送）
 * - Tab 1：我的表情包（支持相册导入静图/GIF 动图 + 聊天内一键“存为表情包”，点击发送、长按删除）
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TelegramStickerPanel(
    favoriteStickers: List<FavoriteSticker>,
    colors: TelegramChatColors,
    onSendEmojiSticker: (String) -> Unit,
    onSendFavoriteSticker: (FavoriteSticker) -> Unit,
    onImportSticker: () -> Unit,
    onDeleteFavoriteSticker: (FavoriteSticker) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    var activeTab by remember { mutableIntStateOf(0) }
    val scheme = MaterialTheme.colorScheme

    Surface(
        color = colors.topBarBg,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.45f))
            // 顶部紧凑双标签栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StickerPanelTabPill(
                    label = "大表情",
                    selected = activeTab == 0,
                    onClick = { activeTab = 0 },
                )
                StickerPanelTabPill(
                    label = if (favoriteStickers.isEmpty()) "我的表情包" else "我的表情包 (${favoriteStickers.size})",
                    selected = activeTab == 1,
                    onClick = { activeTab = 1 },
                )
                Spacer(Modifier.weight(1f))
                if (activeTab == 1) {
                    Text(
                        text = "长按可移除",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }

            if (activeTab == 0) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(6),
                    contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 2.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(228.dp),
                ) {
                    items(TELEGRAM_EMOJI_STICKERS, key = { it }) { emoji ->
                        Box(
                            modifier = Modifier
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(AppRadii.Container))
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSendEmojiSticker(emoji)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(text = emoji, fontSize = 30.sp)
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(228.dp),
                ) {
                    item(key = "add-sticker") {
                        Surface(
                            onClick = onImportSticker,
                            shape = RoundedCornerShape(AppRadii.Container),
                            color = scheme.primary.copy(alpha = 0.10f),
                            modifier = Modifier.aspectRatio(1f),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                MorphIcon(
                                    AppIcons.Add,
                                    contentDescription = "添加表情包",
                                    tint = scheme.primary,
                                    size = 24.dp,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "添加",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = scheme.primary,
                                )
                            }
                        }
                    }
                    items(favoriteStickers, key = { it.id }) { sticker ->
                        Box(
                            modifier = Modifier
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(AppRadii.Container))
                                .combinedClickable(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onSendFavoriteSticker(sticker)
                                    },
                                    onLongClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onDeleteFavoriteSticker(sticker)
                                    },
                                ),
                        ) {
                            ChatLocalStickerView(
                                sticker = sticker,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StickerPanelTabPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(AppRadii.Pill),
        color = if (selected) scheme.primary else scheme.surfaceContainerHigh,
        contentColor = if (selected) Color.White else scheme.onSurfaceVariant,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            maxLines = 1,
        )
    }
}

/**
 * Telegram 风格全屏图片/表情包预览灯箱：支持双指缩放、双击还原、底部信息栏与一键“存为表情包”。
 */
@Composable
internal fun TelegramImageLightbox(
    message: ChatUiMessage,
    loadMedia: suspend (String) -> Pair<ByteArray, String>?,
    onSaveAsSticker: () -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val mediaId = message.mediaId ?: return
    var scale by remember(mediaId) { mutableFloatStateOf(1f) }
    var offset by remember(mediaId) { mutableStateOf(Offset.Zero) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.94f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(mediaId) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 4f)
                        scale = nextScale
                        offset = if (nextScale > 1.02f) offset + pan else Offset.Zero
                    }
                }
                .pointerInput(mediaId) {
                    detectTapGestures(
                        onTap = { onDismiss() },
                        onDoubleTap = {
                            if (scale > 1.2f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2.2f
                            }
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            ChatRemoteMediaView(
                mediaId = mediaId,
                mediaMime = message.mediaMime,
                loadMedia = loadMedia,
                contentScale = ContentScale.Fit,
                fitCenter = true,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            )
        }

        // 顶部栏：关闭 + 发送者 + 一键存为表情包
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp)
                .align(Alignment.TopCenter),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onDismiss) {
                MorphIcon(
                    AppIcons.Close,
                    contentDescription = "关闭预览",
                    tint = Color.White,
                    size = 22.dp,
                )
            }
            Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
                Text(
                    text = message.senderName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (message.text.isNotBlank()) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Surface(
                onClick = onSaveAsSticker,
                shape = RoundedCornerShape(AppRadii.Pill),
                color = Color.White.copy(alpha = 0.16f),
                contentColor = Color.White,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    MorphIcon(AppIcons.Star, contentDescription = null, tint = Color.White, size = 16.dp)
                    Text(
                        text = "存为表情包",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}
