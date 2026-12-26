package com.japt.pocket.v2.feature.chat

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenProfileSettings: () -> Unit,
    viewModel: ChatViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val reduceMotion = rememberReduceMotion()
    var initialPositioned by remember { mutableStateOf(false) }
    // 入场错峰序号：同一批新到的消息拿 0,1,2… 连续序号，已在屏上的消息保持原序号。
    val entranceTracker = remember { ChatEntranceTracker() }
    val entranceOrders = entranceTracker.resolve(state.messages)
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.startPolling()
                Lifecycle.Event.ON_STOP -> viewModel.stopPolling()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            viewModel.startPolling()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.stopPolling()
        }
    }

    LaunchedEffect(state.sendError) {
        val message = state.sendError ?: return@LaunchedEffect
        try {
            snackbar.showSnackbar(message)
        } finally {
            viewModel.dismissSendError()
        }
    }

    LaunchedEffect(state.actionError) {
        val message = state.actionError ?: return@LaunchedEffect
        try {
            snackbar.showSnackbar(message)
        } finally {
            viewModel.dismissActionError()
        }
    }

    LaunchedEffect(state.messages.isEmpty(), state.messages.size) {
        if (state.messages.isEmpty()) {
            initialPositioned = false
            return@LaunchedEffect
        }
        if (!initialPositioned) {
            // LazyColumn 还包含频道介绍卡，等首帧完成布局后直接定位到真正的最后一项。
            val count = snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it > 0 }
            listState.scrollToItem(count - 1)
            initialPositioned = true
            return@LaunchedEffect
        }
        val info = listState.layoutInfo
        val count = info.totalItemsCount
        if (count == 0) return@LaunchedEffect
        val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
        val nearBottom = lastVisible >= count - 3
        if (nearBottom || state.messages.lastOrNull()?.outgoing == true) {
            listState.animateScrollToItem(count - 1)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = appScaffoldContainerColor(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { AppleCenterHudHost(snackbar) },
        topBar = {
            ChatTopBar(
                online = state.online,
                refreshing = state.refreshing,
                enabled = !state.authExpired,
                onBack = onBack,
                onRefresh = viewModel::refreshNow,
                onOpenProfileSettings = onOpenProfileSettings,
            )
        },
        bottomBar = {
            if (!state.authExpired) {
                Column {
                    if (state.muted) ChatMutedBanner(state.mutedUntil)
                    ChatComposer(
                        value = state.input,
                        onValueChange = viewModel::onInputChange,
                        onSend = viewModel::sendMessage,
                        enabled = !state.muted,
                        muted = state.muted,
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (state.authExpired) {
                ChatExpiredState(
                    message = state.loadError ?: "聊天登录状态已失效，请在设置中重新开启",
                    onOpenSettings = onOpenSettings,
                    onBack = onBack,
                )
            } else {
                AnimatedVisibility(
                    visible = state.loadError != null && state.messages.isNotEmpty(),
                    enter = fadeIn(
                        animationSpec = if (reduceMotion) snap<Float>() else AppMotion.enterSpec<Float>(),
                    ),
                    exit = fadeOut(
                        animationSpec = if (reduceMotion) snap<Float>() else AppMotion.exitSpec<Float>(),
                    ),
                ) {
                    ChatLoadErrorBanner(
                        message = state.loadError.orEmpty(),
                        onRetry = viewModel::retryLoad,
                    )
                }

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        state.initialLoading && state.messages.isEmpty() -> ChatLoadingState()
                        state.loadError != null && state.messages.isEmpty() -> ChatErrorState(
                            message = state.loadError.orEmpty(),
                            onRetry = viewModel::retryLoad,
                            onBack = onBack,
                        )
                        state.messages.isEmpty() -> ChatEmptyState()
                        else -> LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(top = 10.dp, bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            item("channel-intro") { ChannelIntroCard() }
                            itemsIndexed(
                                items = state.messages,
                                key = { _, message -> message.clientId },
                            ) { index, message ->
                                val previous = state.messages.getOrNull(index - 1)
                                val showTime = previous == null || message.sentAt - previous.sentAt > TIME_GAP_MS
                                ChatMessageItem(
                                    message = message,
                                    showTime = showTime,
                                    staggerIndex = entranceOrders[message.clientId] ?: 0,
                                    avatar = if (message.outgoing) {
                                        state.avatar
                                    } else {
                                        state.profiles[message.senderId]?.avatar.orEmpty()
                                    },
                                    recalling = message.serverId in state.recallingIds,
                                    onRetry = { viewModel.retryMessage(message.clientId) },
                                    onRecall = { viewModel.recallMessage(message.clientId) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatTopBar(
    online: Int,
    refreshing: Boolean,
    enabled: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenProfileSettings: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val reduceMotion = rememberReduceMotion()
    Surface(color = colors.background) {
        Column(modifier = Modifier.statusBarsPadding()) {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Column {
                        Text("聊天室", fontWeight = FontWeight.Bold)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(if (online > 0) colors.primary else colors.outline),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = if (online > 0) "$online 人在线" else "暂无人在线",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                },
                navigationIcon = {
                    AppleGlassBackButton(onBack)
                },
                actions = {
                    if (enabled) {
                        if (refreshing) {
                            Box(
                                modifier = Modifier.size(48.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            }
                        } else {
                            IconButton(onClick = onRefresh) {
                                MorphIcon(AppIcons.Refresh, contentDescription = "刷新消息")
                            }
                        }
                        IconButton(onClick = onOpenProfileSettings) {
                            MorphIcon(AppIcons.Settings, contentDescription = "聊天资料设置")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
            )
            AnimatedVisibility(
                visible = refreshing,
                enter = fadeIn(
                    animationSpec = if (reduceMotion) snap<Float>() else AppMotion.enterSpec<Float>(),
                ),
                exit = fadeOut(
                    animationSpec = if (reduceMotion) snap<Float>() else AppMotion.exitSpec<Float>(),
                ),
            ) {
                androidx.compose.material3.LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = colors.primary,
                )
            }
        }
    }
}

@Composable
private fun ChannelIntroCard() {
    PrecisionSurface(
        shape = RoundedCornerShape(AppRadii.Card),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.padding(horizontal = 14.dp).fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MorphIcon(
                    AppIcons.Forum,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    size = 18.dp,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("公共聊天室", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "轻松交流，友善发言 · 请勿发送账号密码等敏感信息",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ChatMessageItem(
    message: ChatUiMessage,
    showTime: Boolean,
    staggerIndex: Int,
    avatar: String,
    recalling: Boolean,
    onRetry: () -> Unit,
    onRecall: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val reduceMotion = rememberReduceMotion()
    // 首帧记为未入场，随后触发一次入场；开启减少动态时直接落在终态。
    var entered by remember(message.clientId) { mutableStateOf(reduceMotion) }
    LaunchedEffect(message.clientId) { entered = true }
    val leadDelayMs = if (reduceMotion) 0 else AppMotion.staggerDelayMs(staggerIndex)
    val bodyProgress by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = if (reduceMotion) snap() else AppMotion.enterSpec(delayMillis = leadDelayMs),
        label = "chat_message_enter",
    )
    // 时间胶囊、昵称与送达状态是气泡的附属信息：跟随主拍，再晚 150ms 用 followSpec 落位。
    val metaProgress by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = if (reduceMotion) {
            snap()
        } else {
            AppMotion.followSpec(delayMillis = leadDelayMs + AppMotion.followDelayMs())
        },
        label = "chat_message_meta",
    )
    val bodyMotion = Modifier.graphicsLayer {
        alpha = bodyProgress.coerceIn(0f, 1f)
        translationY = (1f - bodyProgress) * 10.dp.toPx()
    }
    val metaMotion = Modifier.graphicsLayer {
        alpha = metaProgress.coerceIn(0f, 1f)
        translationY = (1f - metaProgress) * 4.dp.toPx()
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        if (showTime) {
            Box(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).then(metaMotion),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = CircleShape,
                    color = colors.surfaceContainerHigh.copy(alpha = 0.78f),
                ) {
                    Text(
                        formatChatTime(message.sentAt),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
        if (message.recalled) {
            Box(
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).then(metaMotion),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = CircleShape,
                    color = colors.surfaceContainerHigh.copy(alpha = 0.72f),
                ) {
                    Text(
                        if (message.outgoing) "你撤回了一条消息" else "${message.senderName} 撤回了一条消息",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            return
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).then(bodyMotion),
            horizontalArrangement = if (message.outgoing) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.Top,
        ) {
            if (!message.outgoing) {
                ChatAvatar(name = message.senderName, seed = message.senderId, outgoing = false, avatar = avatar)
                Spacer(Modifier.width(8.dp))
            }
            Column(
                modifier = Modifier.widthIn(max = 286.dp),
                horizontalAlignment = if (message.outgoing) Alignment.End else Alignment.Start,
            ) {
                if (!message.outgoing) {
                    Text(
                        message.senderName,
                        modifier = Modifier.padding(start = 4.dp, bottom = 3.dp).then(metaMotion),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val failed = message.delivery == ChatDelivery.Failed
                Surface(
                    shape = if (message.outgoing) {
                        RoundedCornerShape(18.dp, 18.dp, 5.dp, 18.dp)
                    } else {
                        RoundedCornerShape(18.dp, 18.dp, 18.dp, 5.dp)
                    },
                    color = if (failed) {
                        colors.errorContainer.copy(alpha = 0.72f)
                    } else if (message.outgoing) {
                        colors.primary
                    } else {
                        colors.surfaceContainerHigh
                    },
                    contentColor = if (failed) {
                        colors.onErrorContainer
                    } else if (message.outgoing) {
                        colors.onPrimary
                    } else {
                        colors.onSurface
                    },
                    modifier = Modifier.clickable(enabled = failed, onClick = onRetry),
                ) {
                    Text(
                        text = message.text,
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
                        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                    )
                }
                if (message.outgoing && message.delivery != ChatDelivery.Sent) {
                    Spacer(Modifier.height(3.dp))
                    if (message.delivery == ChatDelivery.Sending) {
                        Text(
                            "发送中…",
                            modifier = metaMotion,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                    } else {
                        Row(
                            modifier = metaMotion.then(Modifier.clickable(onClick = onRetry)),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MorphIcon(
                                AppIcons.Warning,
                                contentDescription = null,
                                tint = colors.error,
                                size = 13.dp,
                            )
                            Spacer(Modifier.width(3.dp))
                            Text(
                                "发送失败 · 点击重试",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.error,
                            )
                        }
                    }
                } else if (message.outgoing && message.delivery == ChatDelivery.Sent) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        if (recalling) "撤回中…" else "撤回",
                        modifier = metaMotion
                            .clickable(enabled = !recalling, onClick = onRecall)
                            .padding(horizontal = 3.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            if (message.outgoing) {
                Spacer(Modifier.width(8.dp))
                ChatAvatar(name = message.senderName, seed = message.senderId, outgoing = true, avatar = avatar)
            }
        }
    }
}

@Composable
internal fun ChatAvatar(
    name: String,
    seed: String,
    outgoing: Boolean,
    avatar: String = "",
    size: Dp = 34.dp,
) {
    val colors = MaterialTheme.colorScheme
    val bitmap = remember(avatar) { ChatAvatarBitmaps.load(avatar) }
    val styles = remember(colors) {
        listOf(
            colors.primaryContainer to colors.onPrimaryContainer,
            colors.secondaryContainer to colors.onSecondaryContainer,
            colors.tertiaryContainer to colors.onTertiaryContainer,
            colors.surfaceContainerHighest to colors.onSurfaceVariant,
        )
    }
    val pair = if (outgoing) colors.primary to colors.onPrimary
    else styles[(seed.hashCode() and Int.MAX_VALUE) % styles.size]
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(pair.first),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = "$name 的头像",
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Text(
                text = name.trim().take(1).ifEmpty { "聊" },
                color = pair.second,
                style = if (size.value >= 56f) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

private object ChatAvatarBitmaps {
    private val cache = object : LruCache<String, ImageBitmap>(64) {}

    fun load(dataUrl: String): ImageBitmap? {
        if (dataUrl.isBlank()) return null
        cache.get(dataUrl)?.let { return it }
        if (chatAvatarError(dataUrl) != null) return null
        val comma = dataUrl.indexOf(',')
        if (comma < 0) return null
        return runCatching {
            val bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT)
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching null
            bitmap.asImageBitmap().also { cache.put(dataUrl, it) }
        }.getOrNull()
    }
}

@Composable
private fun ChatMutedBanner(mutedUntil: Long) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MorphIcon(AppIcons.Lock, contentDescription = null, size = 16.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                "你已被禁言，预计 ${formatMuteUntil(mutedUntil)} 解除，暂时无法发送消息",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun ChatComposer(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    enabled: Boolean,
    muted: Boolean,
) {
    val reduceMotion = rememberReduceMotion()
    PrecisionSurface(
        shape = RoundedCornerShape(topStart = AppRadii.Card, topEnd = AppRadii.Card),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(start = 12.dp, end = 12.dp, top = 9.dp, bottom = 9.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HyperTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.weight(1f),
                    enabled = enabled,
                    placeholder = { Text(if (muted) "禁言期间无法发言" else "说点什么…") },
                    maxLines = 4,
                    shape = RoundedCornerShape(AppRadii.Artwork),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (enabled && value.isNotBlank()) onSend() }),
                )
                FilledIconButton(
                    onClick = onSend,
                    enabled = enabled && value.isNotBlank(),
                    modifier = Modifier.padding(bottom = 4.dp).size(48.dp),
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                ) {
                    MorphIcon(AppIcons.Send, contentDescription = "发送消息", size = 21.dp)
                }
            }
            AnimatedVisibility(
                visible = value.length >= 420,
                enter = fadeIn(
                    animationSpec = if (reduceMotion) snap<Float>() else AppMotion.enterSpec<Float>(),
                ) + expandVertically(
                    animationSpec = if (reduceMotion) snap<IntSize>() else AppMotion.enterSpec<IntSize>(),
                ),
                exit = fadeOut(
                    animationSpec = if (reduceMotion) snap<Float>() else AppMotion.exitSpec<Float>(),
                ) + shrinkVertically(
                    animationSpec = if (reduceMotion) snap<IntSize>() else AppMotion.exitSpec<IntSize>(),
                ),
            ) {
                Text(
                    "${value.length}/500",
                    modifier = Modifier.padding(start = 8.dp, top = 3.dp).fillMaxWidth(),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (value.length >= 500) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ChatLoadingState() {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(30.dp), strokeWidth = 3.dp)
        Spacer(Modifier.height(12.dp))
        Text("正在连接聊天室…", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ChatEmptyState() {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(68.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            MorphIcon(
                AppIcons.Forum,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                size = 32.dp,
                active = true,
            )
        }
        Spacer(Modifier.height(16.dp))
        Text("还没有消息", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(5.dp))
        Text(
            "来发第一条消息，和大家打个招呼吧",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ChatErrorState(message: String, onRetry: () -> Unit, onBack: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        MorphIcon(
            AppIcons.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            size = 38.dp,
        )
        Spacer(Modifier.height(12.dp))
        Text("消息加载失败", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onRetry) {
                MorphIcon(AppIcons.Refresh, contentDescription = null, size = 17.dp)
                Spacer(Modifier.width(6.dp))
                Text("重试")
            }
            TextButton(onClick = onBack) { Text("返回") }
        }
    }
}

@Composable
private fun ChatExpiredState(message: String, onOpenSettings: () -> Unit, onBack: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(68.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.errorContainer),
            contentAlignment = Alignment.Center,
        ) {
            MorphIcon(
                AppIcons.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                size = 31.dp,
            )
        }
        Spacer(Modifier.height(16.dp))
        Text("聊天已断开", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(18.dp))
        Button(onClick = onOpenSettings) { Text("前往设置重新开启") }
        TextButton(onClick = onBack) { Text("返回工具") }
    }
}

@Composable
private fun ChatLoadErrorBanner(message: String, onRetry: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = RoundedCornerShape(AppRadii.Container),
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MorphIcon(AppIcons.ErrorOutline, contentDescription = null, size = 17.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                "刷新失败：$message",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = onRetry) { Text("重试") }
        }
    }
}

private const val TIME_GAP_MS = 5 * 60 * 1000L

/**
 * 记录每条消息在本页面首次出现时的入场序号。
 * 同一批新到的消息拿到 0,1,2… 连续序号用于错峰，已在屏上的消息保持原序号；
 * 被移除的消息不再保留记录。纯内存簿记，不参与业务状态。
 */
private class ChatEntranceTracker {
    private val seen = HashSet<String>()
    private val orders = HashMap<String, Int>()

    fun resolve(messages: List<ChatUiMessage>): Map<String, Int> {
        var next = 0
        val active = HashSet<String>(messages.size)
        for (message in messages) {
            val id = message.clientId
            active.add(id)
            if (seen.add(id)) {
                orders[id] = next
                next += 1
            }
        }
        seen.retainAll(active)
        orders.keys.retainAll(active)
        return orders
    }
}

private fun formatChatTime(epochMillis: Long): String {
    val zone = ZoneId.systemDefault()
    val time = Instant.ofEpochMilli(epochMillis).atZone(zone)
    val today = LocalDate.now(zone)
    val timePart = time.format(DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault()))
    return when (time.toLocalDate()) {
        today -> timePart
        today.minusDays(1) -> "昨天 $timePart"
        else -> {
            val date = time.format(DateTimeFormatter.ofPattern("M月d日", Locale.getDefault()))
            if (time.year == today.year) "$date $timePart" else "${time.year}年$date $timePart"
        }
    }
}

private fun formatMuteUntil(epochMillis: Long): String {
    val zone = ZoneId.systemDefault()
    val time = Instant.ofEpochMilli(epochMillis).atZone(zone)
    val today = LocalDate.now(zone)
    val clock = time.format(DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault()))
    return when (time.toLocalDate()) {
        today -> "今天 $clock"
        today.plusDays(1) -> "明天 $clock"
        else -> "${time.monthValue}月${time.dayOfMonth}日 $clock"
    }
}
