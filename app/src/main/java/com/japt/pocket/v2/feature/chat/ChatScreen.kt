package com.japt.pocket.v2.feature.chat

import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.japt.pocket.v2.core.designsystem.AppCenterHudBus
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.AppRadii
import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.copyPlainText
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    val context = LocalContext.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val reduceMotion = rememberReduceMotion()
    val tgColors = rememberTelegramChatColors()

    var initialPositioned by remember { mutableStateOf(false) }
    var contextMenuTarget by remember { mutableStateOf<ChatUiMessage?>(null) }
    var lightboxTarget by remember { mutableStateOf<ChatUiMessage?>(null) }
    var recallConfirmTarget by remember { mutableStateOf<ChatUiMessage?>(null) }
    var deleteStickerTarget by remember { mutableStateOf<FavoriteSticker?>(null) }
    var confirmBatchRecall by remember { mutableStateOf(false) }
    var stickerPanelOpen by remember { mutableStateOf(false) }
    var favoriteStickers by remember { mutableStateOf<List<FavoriteSticker>>(emptyList()) }
    var unseenIncomingCount by remember { mutableIntStateOf(0) }
    var lastSeenMessageCount by remember { mutableIntStateOf(0) }
    var searchMatchCursor by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        favoriteStickers = withContext(Dispatchers.IO) {
            ChatFavoriteStickerStore.loadAll(context)
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val encoded = runCatching {
                withContext(Dispatchers.IO) {
                    encodeChatMedia(context.contentResolver, uri, forSticker = false)
                }
            }
            encoded.fold(
                onSuccess = { media ->
                    viewModel.sendMediaBytes(
                        bytes = media.bytes,
                        mime = media.mime,
                        width = media.width,
                        height = media.height,
                        kind = "image",
                        onUploadedMediaId = { mediaId ->
                            scope.launch(Dispatchers.IO) {
                                ChatMediaCache.put(context, mediaId, media.bytes, media.mime)
                            }
                        },
                    )
                },
                onFailure = { err ->
                    AppCenterHudBus.show(err.message ?: "无法读取所选图片")
                },
            )
        }
    }

    val stickerImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val imported = runCatching {
                withContext(Dispatchers.IO) {
                    val media = encodeChatMedia(context.contentResolver, uri, forSticker = true)
                    ChatFavoriteStickerStore.addFromBytes(
                        context = context,
                        bytes = media.bytes,
                        mime = media.mime,
                        width = media.width,
                        height = media.height,
                    )
                    ChatFavoriteStickerStore.loadAll(context)
                }
            }
            imported.fold(
                onSuccess = { updated ->
                    favoriteStickers = updated
                    AppCenterHudBus.show("已添加到我的表情包")
                },
                onFailure = { err ->
                    AppCenterHudBus.show(err.message ?: "导入表情包失败")
                },
            )
        }
    }

    fun openContextMenu(message: ChatUiMessage) {
        keyboardController?.hide()
        focusManager.clearFocus(force = true)
        stickerPanelOpen = false
        contextMenuTarget = message
    }

    fun saveMessageAsSticker(message: ChatUiMessage) {
        val mediaId = message.mediaId ?: return
        scope.launch {
            val saved = runCatching {
                val cached = ChatMediaCache.getMemory(mediaId)
                    ?: withContext(Dispatchers.IO) { ChatMediaCache.get(context, mediaId) }
                    ?: viewModel.loadMedia(mediaId)?.also { (b, m) ->
                        withContext(Dispatchers.IO) { ChatMediaCache.put(context, mediaId, b, m) }
                    }
                    ?: error("图片尚未加载完成，请稍后重试")
                withContext(Dispatchers.IO) {
                    ChatFavoriteStickerStore.addFromBytes(
                        context = context,
                        bytes = cached.first,
                        mime = cached.second,
                        width = message.mediaWidth,
                        height = message.mediaHeight,
                        mediaId = mediaId,
                    )
                    ChatFavoriteStickerStore.loadAll(context)
                }
            }
            saved.fold(
                onSuccess = { updated ->
                    favoriteStickers = updated
                    AppCenterHudBus.show("已存为表情包")
                },
                onFailure = { err ->
                    AppCenterHudBus.show(err.message ?: "保存表情包失败")
                },
            )
        }
    }

    val entranceTracker = remember { ChatEntranceTracker() }
    val entranceOrders = entranceTracker.resolve(state.messages)

    val isNearBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            if (total == 0) true
            else (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= total - 3
        }
    }

    val searchMatches = remember(state.messages, state.searchQuery, state.searchActive) {
        val q = state.searchQuery.trim()
        if (!state.searchActive || q.isEmpty()) emptyList()
        else state.messages.mapIndexedNotNull { idx, msg ->
            if (!msg.recalled && (msg.text.contains(q, ignoreCase = true) || msg.senderName.contains(q, ignoreCase = true))) {
                idx to msg
            } else null
        }
    }

    fun jumpToMessageByServerId(serverId: Long) {
        val idx = state.messages.indexOfFirst { it.serverId == serverId }
        if (idx >= 0) {
            scope.launch {
                // LazyColumn 第 0 项为频道欢迎卡，所以消息索引 + 1
                listState.animateScrollToItem((idx + 1).coerceAtLeast(0))
            }
            viewModel.highlightMessage(serverId)
        } else {
            AppCenterHudBus.show("该消息较早，不在当前加载范围内")
        }
    }

    LaunchedEffect(searchMatches) {
        if (searchMatches.isNotEmpty()) {
            val lastIdx = searchMatches.lastIndex
            searchMatchCursor = lastIdx
            val (msgIdx, msg) = searchMatches[lastIdx]
            listState.animateScrollToItem(msgIdx + 1)
            msg.serverId?.let(viewModel::highlightMessage)
        } else {
            searchMatchCursor = 0
        }
    }

    // ── 修复 Bug 1：输入法、表情面板、回复条或多行输入导致列表视口缩小时，同步上移同等像素，避免遮挡最新消息 ──
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val viewportHeight by remember { derivedStateOf { listState.layoutInfo.viewportSize.height } }
    var prevViewportHeight by remember { mutableIntStateOf(0) }
    var stickToBottomForIme by remember { mutableStateOf(true) }

    LaunchedEffect(isNearBottom, imeBottomPx, stickerPanelOpen) {
        if (imeBottomPx == 0 && !stickerPanelOpen) {
            stickToBottomForIme = isNearBottom
        }
    }

    LaunchedEffect(viewportHeight) {
        if (prevViewportHeight > 0 && viewportHeight in 1 until prevViewportHeight && state.messages.isNotEmpty()) {
            val delta = (prevViewportHeight - viewportHeight).toFloat()
            listState.scrollBy(delta)
            if (stickToBottomForIme) {
                val total = listState.layoutInfo.totalItemsCount
                if (total > 0) {
                    listState.scrollToItem(total - 1)
                    listState.scrollBy(10_000f)
                }
            }
        }
        prevViewportHeight = viewportHeight
    }

    BackHandler(enabled = stickerPanelOpen || state.selectionMode || state.searchActive || state.editingMessage != null) {
        when {
            stickerPanelOpen -> stickerPanelOpen = false
            state.selectionMode -> viewModel.clearSelection()
            state.searchActive -> viewModel.closeSearch()
            state.editingMessage != null -> viewModel.cancelEdit()
        }
    }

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

    LaunchedEffect(isNearBottom) {
        if (isNearBottom) unseenIncomingCount = 0
    }

    LaunchedEffect(state.messages.isEmpty(), state.messages.size) {
        if (state.messages.isEmpty()) {
            initialPositioned = false
            lastSeenMessageCount = 0
            unseenIncomingCount = 0
            return@LaunchedEffect
        }
        if (!initialPositioned) {
            val count = snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it > 0 }
            listState.scrollToItem(count - 1)
            listState.scrollBy(10_000f)
            initialPositioned = true
            lastSeenMessageCount = state.messages.size
            unseenIncomingCount = 0
            return@LaunchedEffect
        }
        val delta = (state.messages.size - lastSeenMessageCount).coerceAtLeast(0)
        lastSeenMessageCount = state.messages.size
        val count = listState.layoutInfo.totalItemsCount
        if (count == 0) return@LaunchedEffect
        if (isNearBottom || state.messages.lastOrNull()?.outgoing == true) {
            unseenIncomingCount = 0
            listState.animateScrollToItem(count - 1)
            listState.scrollBy(10_000f)
        } else if (delta > 0) {
            unseenIncomingCount += delta
        }
    }

    val selectedOwnCount = remember(state.selectedClientIds, state.messages) {
        state.messages.count {
            it.clientId in state.selectedClientIds &&
                it.outgoing && !it.recalled && it.serverId != null && it.delivery == ChatDelivery.Sent
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = tgColors.canvasBg,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { AppleCenterHudHost(snackbar) },
            topBar = {
                Column {
                    when {
                        state.selectionMode -> TelegramSelectionTopBar(
                            selectedCount = state.selectedClientIds.size,
                            canRecallSelected = selectedOwnCount > 0,
                            colors = tgColors,
                            onCopySelected = {
                                val chosen = state.messages.filter {
                                    it.clientId in state.selectedClientIds && !it.recalled
                                }
                                val joined = if (chosen.size == 1) {
                                    chosen.first().text
                                } else {
                                    chosen.joinToString("\n") { "${it.senderName}: ${it.text}" }
                                }
                                if (joined.isNotBlank()) {
                                    context.copyPlainText("chat_messages", joined)
                                    AppCenterHudBus.show("已复制 ${chosen.size} 条消息")
                                }
                                viewModel.clearSelection()
                            },
                            onRecallSelected = { confirmBatchRecall = true },
                            onClearSelection = viewModel::clearSelection,
                        )
                        state.searchActive -> TelegramSearchTopBar(
                            query = state.searchQuery,
                            matchIndex = searchMatchCursor,
                            matchCount = searchMatches.size,
                            colors = tgColors,
                            onQueryChange = viewModel::onSearchQueryChange,
                            onPrevMatch = {
                                if (searchMatches.isNotEmpty()) {
                                    val next = if (searchMatchCursor <= 0) searchMatches.lastIndex else searchMatchCursor - 1
                                    searchMatchCursor = next
                                    val (msgIdx, msg) = searchMatches[next]
                                    scope.launch { listState.animateScrollToItem(msgIdx + 1) }
                                    msg.serverId?.let(viewModel::highlightMessage)
                                }
                            },
                            onNextMatch = {
                                if (searchMatches.isNotEmpty()) {
                                    val next = (searchMatchCursor + 1) % searchMatches.size
                                    searchMatchCursor = next
                                    val (msgIdx, msg) = searchMatches[next]
                                    scope.launch { listState.animateScrollToItem(msgIdx + 1) }
                                    msg.serverId?.let(viewModel::highlightMessage)
                                }
                            },
                            onClose = viewModel::closeSearch,
                        )
                        else -> ChatTopBar(
                            online = state.online,
                            refreshing = state.refreshing,
                            enabled = !state.authExpired,
                            colors = tgColors,
                            onBack = onBack,
                            onSearch = viewModel::toggleSearch,
                            onRefresh = viewModel::refreshNow,
                            onOpenProfileSettings = onOpenProfileSettings,
                        )
                    }
                    if (!state.authExpired && !state.selectionMode && !state.searchActive) {
                        state.pinnedMessage?.let { pinned ->
                            TelegramPinnedBanner(
                                pinned = pinned,
                                colors = tgColors,
                                onClick = { jumpToMessageByServerId(pinned.id) },
                            )
                        }
                    }
                }
            },
            bottomBar = {
                if (!state.authExpired && !state.selectionMode) {
                    Column {
                        if (state.muted) ChatMutedBanner(state.mutedUntil)
                        ChatComposer(
                            value = state.input,
                            replyingTo = state.replyingTo,
                            editingMessage = state.editingMessage,
                            uploadingMedia = state.uploadingMedia,
                            stickerPanelOpen = stickerPanelOpen,
                            colors = tgColors,
                            onValueChange = viewModel::onInputChange,
                            onInputFocused = { stickerPanelOpen = false },
                            onToggleStickerPanel = {
                                val next = !stickerPanelOpen
                                if (next) {
                                    keyboardController?.hide()
                                    focusManager.clearFocus(force = true)
                                }
                                stickerPanelOpen = next
                            },
                            onPickPhoto = {
                                stickerPanelOpen = false
                                photoPickerLauncher.launch("image/*")
                            },
                            onCancelContext = {
                                if (state.editingMessage != null) viewModel.cancelEdit()
                                else viewModel.cancelReply()
                            },
                            onSend = viewModel::sendMessage,
                            enabled = !state.muted,
                            muted = state.muted,
                        )
                        AnimatedVisibility(
                            visible = stickerPanelOpen && !state.muted,
                            enter = fadeIn(if (reduceMotion) snap() else AppMotion.enterSpec()) +
                                expandVertically(if (reduceMotion) snap() else AppMotion.enterSpec<IntSize>()),
                            exit = fadeOut(if (reduceMotion) snap() else AppMotion.exitSpec()) +
                                shrinkVertically(if (reduceMotion) snap() else AppMotion.exitSpec<IntSize>()),
                        ) {
                            TelegramStickerPanel(
                                favoriteStickers = favoriteStickers,
                                colors = tgColors,
                                onSendEmojiSticker = { emoji ->
                                    viewModel.sendEmojiSticker(emoji)
                                },
                                onSendFavoriteSticker = { sticker ->
                                    viewModel.sendFavoriteSticker(
                                        existingMediaId = sticker.mediaId,
                                        bytesProvider = { ChatFavoriteStickerStore.readBytes(context, sticker) },
                                        mime = sticker.mime,
                                        width = sticker.width,
                                        height = sticker.height,
                                        onMediaIdReady = { newMediaId ->
                                            scope.launch(Dispatchers.IO) {
                                                ChatFavoriteStickerStore.updateMediaId(context, sticker.id, newMediaId)
                                                ChatFavoriteStickerStore.readBytes(context, sticker)?.let { b ->
                                                    ChatMediaCache.put(context, newMediaId, b, sticker.mime)
                                                }
                                                val refreshed = ChatFavoriteStickerStore.loadAll(context)
                                                withContext(Dispatchers.Main) { favoriteStickers = refreshed }
                                            }
                                        },
                                    )
                                },
                                onImportSticker = {
                                    stickerImportLauncher.launch("image/*")
                                },
                                onDeleteFavoriteSticker = { sticker ->
                                    deleteStickerTarget = sticker
                                },
                            )
                        }
                    }
                }
            },
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                TelegramChatCanvasBackground(
                    colors = tgColors,
                    modifier = Modifier.matchParentSize(),
                )

                Column(modifier = Modifier.fillMaxSize()) {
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
                                animationSpec = if (reduceMotion) snap() else AppMotion.enterSpec(),
                            ),
                            exit = fadeOut(
                                animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec(),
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
                                ) {
                                    item("channel-intro") { ChannelIntroCard(tgColors) }
                                    itemsIndexed(
                                        items = state.messages,
                                        key = { _, message -> message.clientId },
                                    ) { index, message ->
                                        val previous = state.messages.getOrNull(index - 1)
                                        val next = state.messages.getOrNull(index + 1)
                                        val showDatePill = previous == null || !isSameChatDay(previous.sentAt, message.sentAt)
                                        val groupedWithPrev = previous != null &&
                                            !showDatePill &&
                                            !previous.recalled && !message.recalled &&
                                            previous.senderId == message.senderId &&
                                            (message.sentAt - previous.sentAt) <= GROUP_GAP_MS
                                        val groupedWithNext = next != null &&
                                            isSameChatDay(message.sentAt, next.sentAt) &&
                                            !next.recalled && !message.recalled &&
                                            next.senderId == message.senderId &&
                                            (next.sentAt - message.sentAt) <= GROUP_GAP_MS

                                        TelegramMessageRow(
                                            message = message,
                                            showDatePill = showDatePill,
                                            isFirstInGroup = !groupedWithPrev,
                                            isLastInGroup = !groupedWithNext,
                                            staggerIndex = entranceOrders[message.clientId] ?: 0,
                                            avatar = if (message.outgoing) {
                                                state.avatar
                                            } else {
                                                state.profiles[message.senderId]?.avatar.orEmpty()
                                            },
                                            colors = tgColors,
                                            selectionMode = state.selectionMode,
                                            selected = message.clientId in state.selectedClientIds,
                                            highlighted = message.serverId != null && message.serverId == state.highlightedServerId,
                                            recalling = message.serverId in state.recallingIds,
                                            loadMedia = viewModel::loadMedia,
                                            onTap = {
                                                when {
                                                    state.selectionMode -> viewModel.toggleSelect(message.clientId)
                                                    message.delivery == ChatDelivery.Failed -> viewModel.retryMessage(message.clientId)
                                                    !message.recalled && message.isMedia -> {
                                                        keyboardController?.hide()
                                                        focusManager.clearFocus(force = true)
                                                        stickerPanelOpen = false
                                                        lightboxTarget = message
                                                    }
                                                    !message.recalled -> {
                                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        openContextMenu(message)
                                                    }
                                                }
                                            },
                                            onLongPress = {
                                                if (!message.recalled) {
                                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    if (state.selectionMode) {
                                                        viewModel.toggleSelect(message.clientId)
                                                    } else {
                                                        openContextMenu(message)
                                                    }
                                                }
                                            },
                                            onSwipeReply = { viewModel.startReply(message) },
                                            onReplyQuoteClick = { replyId -> jumpToMessageByServerId(replyId) },
                                            onReactionClick = { emoji -> viewModel.toggleReaction(message.clientId, emoji) },
                                            onAvatarClick = {
                                                if (!message.outgoing && !state.selectionMode) {
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    viewModel.mentionUser(message.senderName)
                                                }
                                            },
                                        )
                                    }
                                }
                            }

                            TelegramScrollToBottomFab(
                                visible = !isNearBottom && state.messages.isNotEmpty(),
                                unreadCount = unseenIncomingCount,
                                colors = tgColors,
                                onClick = {
                                    unseenIncomingCount = 0
                                    val count = listState.layoutInfo.totalItemsCount
                                    if (count > 0) {
                                        scope.launch { listState.animateScrollToItem(count - 1) }
                                    }
                                },
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(end = 14.dp, bottom = 14.dp),
                            )
                        }
                    }
                }
            }
        }

        // 全屏图片 / 表情包灯箱预览
        lightboxTarget?.let { target ->
            val liveMessage = state.messages.firstOrNull { it.clientId == target.clientId } ?: target
            if (liveMessage.recalled || !liveMessage.isMedia) {
                lightboxTarget = null
            } else {
                TelegramImageLightbox(
                    message = liveMessage,
                    loadMedia = viewModel::loadMedia,
                    onSaveAsSticker = { saveMessageAsSticker(liveMessage) },
                    onDismiss = { lightboxTarget = null },
                )
            }
        }

        // Telegram 标志性长按消息浮层（快捷表情回应条 + 聚焦气泡 + 功能菜单）
        contextMenuTarget?.let { target ->
            val liveMessage = state.messages.firstOrNull { it.clientId == target.clientId } ?: target
            if (liveMessage.recalled) {
                contextMenuTarget = null
            } else {
                TelegramMessageContextOverlay(
                    message = liveMessage,
                    colors = tgColors,
                    loadMedia = viewModel::loadMedia,
                    onReact = { emoji -> viewModel.toggleReaction(liveMessage.clientId, emoji) },
                    onReply = { viewModel.startReply(liveMessage) },
                    onCopy = {
                        context.copyPlainText("chat_message", liveMessage.text)
                        AppCenterHudBus.show("已复制消息内容")
                    },
                    onSaveAsSticker = { saveMessageAsSticker(liveMessage) },
                    onMention = { viewModel.mentionUser(liveMessage.senderName) },
                    onEdit = { viewModel.startEdit(liveMessage) },
                    onMultiSelect = { viewModel.enterMultiSelect(liveMessage.clientId) },
                    onRecall = { recallConfirmTarget = liveMessage },
                    onDismiss = { contextMenuTarget = null },
                )
            }
        }

        deleteStickerTarget?.let { sticker ->
            AlertDialog(
                onDismissRequest = { deleteStickerTarget = null },
                title = { Text("移除这个表情包？") },
                text = { Text("仅会从你的「我的表情包」列表中移除，不影响聊天记录中已发出的表情。") },
                confirmButton = {
                    Button(
                        onClick = {
                            deleteStickerTarget = null
                            scope.launch {
                                val next = withContext(Dispatchers.IO) {
                                    ChatFavoriteStickerStore.remove(context, sticker.id)
                                }
                                favoriteStickers = next
                                AppCenterHudBus.show("已移除表情包")
                            }
                        },
                    ) { Text("确认移除") }
                },
                dismissButton = {
                    TextButton(onClick = { deleteStickerTarget = null }) { Text("取消") }
                },
            )
        }

        recallConfirmTarget?.let { target ->
            AlertDialog(
                onDismissRequest = { recallConfirmTarget = null },
                title = { Text("撤回这条消息？") },
                text = { Text("撤回后所有人将不再看到这条消息的内容。") },
                confirmButton = {
                    Button(
                        onClick = {
                            val id = target.clientId
                            recallConfirmTarget = null
                            viewModel.recallMessage(id)
                        },
                    ) { Text("确认撤回") }
                },
                dismissButton = {
                    TextButton(onClick = { recallConfirmTarget = null }) { Text("取消") }
                },
            )
        }

        if (confirmBatchRecall) {
            AlertDialog(
                onDismissRequest = { confirmBatchRecall = false },
                title = { Text("撤回选中的 $selectedOwnCount 条消息？") },
                text = { Text("仅会撤回你本人发出的消息，撤回后不可恢复。") },
                confirmButton = {
                    Button(
                        onClick = {
                            confirmBatchRecall = false
                            viewModel.recallSelectedMessages()
                        },
                    ) { Text("确认撤回") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmBatchRecall = false }) { Text("取消") }
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatTopBar(
    online: Int,
    refreshing: Boolean,
    enabled: Boolean,
    colors: TelegramChatColors,
    onBack: () -> Unit,
    onSearch: () -> Unit,
    onRefresh: () -> Unit,
    onOpenProfileSettings: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val reduceMotion = rememberReduceMotion()
    Surface(color = colors.topBarBg, shadowElevation = AppElevation.Card) {
        Column(modifier = Modifier.statusBarsPadding()) {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(scheme.primary),
                            contentAlignment = Alignment.Center,
                        ) {
                            MorphIcon(
                                AppIcons.Forum,
                                contentDescription = null,
                                tint = Color.White,
                                size = 19.dp,
                            )
                        }
                        Column {
                            Text(
                                text = "吉通聊天室",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(if (online > 0) colors.onlineDot else scheme.outline),
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = if (online > 0) "$online 人在线" else "暂无人在线",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (online > 0) scheme.primary else scheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                },
                navigationIcon = {
                    AppleGlassBackButton(onBack)
                },
                actions = {
                    if (enabled) {
                        IconButton(onClick = onSearch) {
                            MorphIcon(AppIcons.Search, contentDescription = "搜索聊天记录")
                        }
                        if (refreshing) {
                            Box(
                                modifier = Modifier.size(44.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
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
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.topBarBg),
            )
            AnimatedVisibility(
                visible = refreshing,
                enter = fadeIn(animationSpec = if (reduceMotion) snap() else AppMotion.enterSpec()),
                exit = fadeOut(animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec()),
            ) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = scheme.primary,
                )
            }
        }
    }
}

@Composable
private fun ChannelIntroCard(colors: TelegramChatColors) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(AppRadii.Container),
            color = colors.datePillBg,
        ) {
            Text(
                text = "友善发言 · 左滑消息快捷回复 · 长按消息弹出更多功能",
                style = MaterialTheme.typography.labelSmall,
                color = colors.datePillText,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TelegramMessageRow(
    message: ChatUiMessage,
    showDatePill: Boolean,
    isFirstInGroup: Boolean,
    isLastInGroup: Boolean,
    staggerIndex: Int,
    avatar: String,
    colors: TelegramChatColors,
    selectionMode: Boolean,
    selected: Boolean,
    highlighted: Boolean,
    recalling: Boolean,
    loadMedia: suspend (String) -> Pair<ByteArray, String>?,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onSwipeReply: () -> Unit,
    onReplyQuoteClick: (Long) -> Unit,
    onReactionClick: (String) -> Unit,
    onAvatarClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val reduceMotion = rememberReduceMotion()

    var entered by remember(message.clientId) { mutableStateOf(reduceMotion) }
    LaunchedEffect(message.clientId) { entered = true }
    val leadDelayMs = if (reduceMotion) 0 else AppMotion.staggerDelayMs(staggerIndex)
    val bodyProgress by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = if (reduceMotion) snap() else AppMotion.enterSpec(delayMillis = leadDelayMs),
        label = "tg_msg_enter",
    )

    val swipeOffset = remember(message.clientId) { Animatable(0f) }
    val maxSwipePx = with(density) { 64.dp.toPx() }
    val triggerSwipePx = with(density) { 44.dp.toPx() }
    var swipeTriggered by remember(message.clientId) { mutableStateOf(false) }

    val rowOverlayColor by animateColorAsState(
        targetValue = when {
            selected -> colors.selectedRowBg
            highlighted -> colors.highlightOverlay
            else -> Color.Transparent
        },
        label = "tg_row_highlight",
    )

    val topSpacing = when {
        showDatePill -> 8.dp
        isFirstInGroup -> 8.dp
        message.isMedia || message.isEmojiSticker -> 6.dp
        else -> 2.dp
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = topSpacing)
            .background(rowOverlayColor),
    ) {
        if (showDatePill) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = CircleShape,
                    color = colors.datePillBg,
                ) {
                    Text(
                        text = formatTelegramDateHeader(message.sentAt),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = colors.datePillText,
                    )
                }
            }
        }

        if (message.recalled) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = CircleShape,
                    color = colors.datePillBg,
                ) {
                    Text(
                        text = if (message.outgoing) "你撤回了一条消息" else "${message.senderName} 撤回了一条消息",
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.datePillText,
                    )
                }
            }
            return
        }

        val canSwipe = !selectionMode && message.delivery == ChatDelivery.Sent && message.serverId != null
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (canSwipe) {
                        Modifier.pointerInput(message.clientId, selectionMode) {
                            detectHorizontalDragGestures(
                                onDragStart = { swipeTriggered = false },
                                onDragEnd = {
                                    if (swipeTriggered) onSwipeReply()
                                    swipeTriggered = false
                                    scope.launch {
                                        swipeOffset.animateTo(
                                            0f,
                                            animationSpec = if (reduceMotion) snap() else AppMotion.settleSpec(),
                                        )
                                    }
                                },
                                onDragCancel = {
                                    swipeTriggered = false
                                    scope.launch {
                                        swipeOffset.animateTo(
                                            0f,
                                            animationSpec = if (reduceMotion) snap() else AppMotion.settleSpec(),
                                        )
                                    }
                                },
                                onHorizontalDrag = { _, dragAmount ->
                                    val next = (swipeOffset.value + dragAmount).coerceIn(-maxSwipePx, 0f)
                                    if (!swipeTriggered && next <= -triggerSwipePx) {
                                        swipeTriggered = true
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                    scope.launch { swipeOffset.snapTo(next) }
                                },
                            )
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            // 左滑快捷回复指示圆钮
            val swipeFrac = ((-swipeOffset.value) / triggerSwipePx).coerceIn(0f, 1f)
            if (swipeFrac > 0.05f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 14.dp)
                        .size(30.dp)
                        .graphicsLayer {
                            alpha = swipeFrac
                            val sc = 0.6f + 0.4f * swipeFrac
                            scaleX = sc
                            scaleY = sc
                        }
                        .clip(CircleShape)
                        .background(scheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    MorphIcon(AppIcons.Forum, contentDescription = null, tint = Color.White, size = 15.dp)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        alpha = bodyProgress.coerceIn(0f, 1f)
                        translationY = (1f - bodyProgress) * 8.dp.toPx()
                        translationX = swipeOffset.value
                    }
                    .padding(horizontal = 10.dp, vertical = 1.dp),
                horizontalArrangement = if (message.outgoing) Arrangement.End else Arrangement.Start,
                verticalAlignment = Alignment.Bottom,
            ) {
                if (selectionMode) {
                    Box(
                        modifier = Modifier
                            .padding(end = 8.dp, bottom = 6.dp)
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(if (selected) scheme.primary else colors.datePillBg)
                            .clickable(onClick = onTap),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) {
                            MorphIcon(AppIcons.Check, contentDescription = "已选中", tint = Color.White, size = 14.dp)
                        }
                    }
                }

                if (!message.outgoing) {
                    if (isLastInGroup) {
                        Box(modifier = Modifier.clickable(onClick = onAvatarClick)) {
                            ChatAvatar(
                                name = message.senderName,
                                seed = message.senderId,
                                outgoing = false,
                                avatar = avatar,
                                size = 34.dp,
                            )
                        }
                    } else {
                        Spacer(Modifier.width(34.dp))
                    }
                    Spacer(Modifier.width(7.dp))
                }

                Column(
                    modifier = Modifier.widthIn(max = 288.dp),
                    horizontalAlignment = if (message.outgoing) Alignment.End else Alignment.Start,
                ) {
                    val failed = message.delivery == ChatDelivery.Failed
                    val bubbleShape = telegramBubbleShape(
                        outgoing = message.outgoing,
                        isFirstInGroup = isFirstInGroup,
                        isLastInGroup = isLastInGroup,
                    )
                    val bubbleBg = when {
                        failed -> scheme.errorContainer
                        message.outgoing -> colors.outgoingBubble
                        else -> colors.incomingBubble
                    }
                    val bubbleFg = when {
                        failed -> scheme.onErrorContainer
                        message.outgoing -> colors.outgoingText
                        else -> colors.incomingText
                    }
                    val metaFg = when {
                        failed -> scheme.error
                        message.outgoing -> colors.outgoingMeta
                        else -> colors.incomingMeta
                    }

                    when {
                        // 1. 大表情贴纸：Telegram 无气泡大号展示 + 紧凑底部时间胶囊
                        message.isEmojiSticker -> {
                            Column(
                                horizontalAlignment = if (message.outgoing) Alignment.End else Alignment.Start,
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(AppRadii.Card))
                                    .combinedClickable(onClick = onTap, onLongClick = onLongPress)
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            ) {
                                if (!message.outgoing && isFirstInGroup) {
                                    Text(
                                        text = message.senderName,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.senderNameColor(message.senderId),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                message.replyTo?.let { reply ->
                                    TelegramReplyQuoteBox(
                                        reply = reply,
                                        outgoing = message.outgoing,
                                        colors = colors,
                                        onClick = { onReplyQuoteClick(reply.id) },
                                    )
                                }
                                Text(
                                    text = message.text,
                                    fontSize = 56.sp,
                                    lineHeight = 62.sp,
                                )
                                Surface(
                                    shape = CircleShape,
                                    color = colors.datePillBg,
                                ) {
                                    MessageMetaInlineRow(
                                        message = message,
                                        recalling = recalling,
                                        metaFg = colors.datePillText,
                                        errorColor = scheme.error,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                        // 2. 自定义表情包（静图 / GIF 动图）：精准按原图比例显示、无背景框、零溢出
                        message.msgType == "sticker" && !message.mediaId.isNullOrBlank() -> {
                            val (stkW, stkH) = computeChatMediaBoxSize(
                                mediaWidth = message.mediaWidth,
                                mediaHeight = message.mediaHeight,
                                maxWidthDp = 156f,
                                maxHeightDp = 172f,
                                minWidthDp = 88f,
                                minHeightDp = 88f,
                                defaultRatio = 1f,
                            )
                            Column(
                                horizontalAlignment = if (message.outgoing) Alignment.End else Alignment.Start,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (!message.outgoing && isFirstInGroup) {
                                    Text(
                                        text = message.senderName,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.senderNameColor(message.senderId),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                message.replyTo?.let { reply ->
                                    TelegramReplyQuoteBox(
                                        reply = reply,
                                        outgoing = message.outgoing,
                                        colors = colors,
                                        onClick = { onReplyQuoteClick(reply.id) },
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .size(width = stkW, height = stkH)
                                        .clip(RoundedCornerShape(AppRadii.Card))
                                        .combinedClickable(onClick = onTap, onLongClick = onLongPress),
                                ) {
                                    ChatRemoteMediaView(
                                        mediaId = message.mediaId,
                                        mediaMime = message.mediaMime,
                                        loadMedia = loadMedia,
                                        contentScale = ContentScale.Fit,
                                        fitCenter = true,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    Surface(
                                        shape = CircleShape,
                                        color = Color.Black.copy(alpha = 0.48f),
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(6.dp),
                                    ) {
                                        MessageMetaInlineRow(
                                            message = message,
                                            recalling = recalling,
                                            metaFg = Color.White,
                                            errorColor = scheme.error,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                        }
                        // 3. 图片消息（静态图 / GIF 动图）：纯图片无边框直出圆角图，按原图比例精准缩放
                        message.msgType == "image" && !message.mediaId.isNullOrBlank() -> {
                            val (imgW, imgH) = computeChatMediaBoxSize(
                                mediaWidth = message.mediaWidth,
                                mediaHeight = message.mediaHeight,
                                maxWidthDp = 236f,
                                maxHeightDp = 280f,
                                minWidthDp = 120f,
                                minHeightDp = 120f,
                                defaultRatio = 4f / 3f,
                            )
                            val hasWrapperChrome = message.text.isNotBlank() ||
                                message.replyTo != null ||
                                (!message.outgoing && isFirstInGroup)
                            if (!hasWrapperChrome) {
                                Surface(
                                    shape = bubbleShape,
                                    color = Color.Transparent,
                                    shadowElevation = if (colors.isDark) 0.dp else 1.dp,
                                    modifier = Modifier
                                        .size(width = imgW, height = imgH)
                                        .clip(bubbleShape)
                                        .combinedClickable(onClick = onTap, onLongClick = onLongPress),
                                ) {
                                    Box(modifier = Modifier.fillMaxSize()) {
                                        ChatRemoteMediaView(
                                            mediaId = message.mediaId,
                                            mediaMime = message.mediaMime,
                                            loadMedia = loadMedia,
                                            contentScale = ContentScale.Crop,
                                            fitCenter = false,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                        Surface(
                                            shape = CircleShape,
                                            color = Color.Black.copy(alpha = 0.50f),
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .padding(6.dp),
                                        ) {
                                            MessageMetaInlineRow(
                                                message = message,
                                                recalling = recalling,
                                                metaFg = Color.White,
                                                errorColor = scheme.error,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                            } else {
                                Surface(
                                    shape = bubbleShape,
                                    color = bubbleBg,
                                    contentColor = bubbleFg,
                                    shadowElevation = if (colors.isDark) 0.dp else 1.dp,
                                    modifier = Modifier
                                        .width(imgW)
                                        .clip(bubbleShape)
                                        .combinedClickable(onClick = onTap, onLongClick = onLongPress),
                                ) {
                                    Column {
                                        if (!message.outgoing && isFirstInGroup) {
                                            Text(
                                                text = message.senderName,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.senderNameColor(message.senderId),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 4.dp),
                                            )
                                        }
                                        message.replyTo?.let { reply ->
                                            Box(modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)) {
                                                TelegramReplyQuoteBox(
                                                    reply = reply,
                                                    outgoing = message.outgoing,
                                                    colors = colors,
                                                    onClick = { onReplyQuoteClick(reply.id) },
                                                )
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .size(width = imgW, height = imgH),
                                        ) {
                                            ChatRemoteMediaView(
                                                mediaId = message.mediaId,
                                                mediaMime = message.mediaMime,
                                                loadMedia = loadMedia,
                                                contentScale = ContentScale.Crop,
                                                fitCenter = false,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                            if (message.text.isBlank()) {
                                                Surface(
                                                    shape = CircleShape,
                                                    color = Color.Black.copy(alpha = 0.50f),
                                                    modifier = Modifier
                                                        .align(Alignment.BottomEnd)
                                                        .padding(6.dp),
                                                ) {
                                                    MessageMetaInlineRow(
                                                        message = message,
                                                        recalling = recalling,
                                                        metaFg = Color.White,
                                                        errorColor = scheme.error,
                                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }
                                        }
                                        if (message.text.isNotBlank()) {
                                            Column(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                Text(
                                                    text = message.text,
                                                    style = MaterialTheme.typography.bodyMedium.copy(
                                                        fontSize = 15.sp,
                                                        lineHeight = 21.sp,
                                                    ),
                                                )
                                                MessageMetaInlineRow(
                                                    message = message,
                                                    recalling = recalling,
                                                    metaFg = metaFg,
                                                    errorColor = scheme.error,
                                                    modifier = Modifier.align(Alignment.End),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        // 4. 普通文本气泡
                        else -> {
                            Surface(
                                shape = bubbleShape,
                                color = bubbleBg,
                                contentColor = bubbleFg,
                                shadowElevation = if (colors.isDark) 0.dp else 1.dp,
                                modifier = Modifier
                                    .clip(bubbleShape)
                                    .combinedClickable(
                                        onClick = onTap,
                                        onLongClick = onLongPress,
                                    ),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    if (!message.outgoing && isFirstInGroup) {
                                        Text(
                                            text = message.senderName,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.senderNameColor(message.senderId),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }

                                    message.replyTo?.let { reply ->
                                        TelegramReplyQuoteBox(
                                            reply = reply,
                                            outgoing = message.outgoing,
                                            colors = colors,
                                            onClick = { onReplyQuoteClick(reply.id) },
                                        )
                                    }

                                    Text(
                                        text = message.text,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontSize = 15.sp,
                                            lineHeight = 21.sp,
                                        ),
                                    )

                                    MessageMetaInlineRow(
                                        message = message,
                                        recalling = recalling,
                                        metaFg = metaFg,
                                        errorColor = scheme.error,
                                        modifier = Modifier.align(Alignment.End),
                                    )
                                }
                            }
                        }
                    }

                    if (failed) {
                        Text(
                            text = "发送失败 · 点气泡重试",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.error,
                            modifier = Modifier
                                .padding(top = 3.dp, end = 4.dp)
                                .clickable(onClick = onTap),
                        )
                    }

                    TelegramReactionChipsRow(
                        reactions = message.reactions,
                        outgoing = message.outgoing,
                        colors = colors,
                        onToggle = onReactionClick,
                    )
                }
            }
        }
    }
}

@Composable
private fun MessageMetaInlineRow(
    message: ChatUiMessage,
    recalling: Boolean,
    metaFg: Color,
    errorColor: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (recalling) {
            Text(
                text = "撤回中…",
                fontSize = 10.sp,
                lineHeight = 12.sp,
                color = metaFg,
            )
        } else if (message.editedAt != null) {
            Text(
                text = "已编辑",
                fontSize = 10.sp,
                lineHeight = 12.sp,
                color = metaFg,
            )
        }
        Text(
            text = formatTelegramClock(message.sentAt),
            fontSize = 10.sp,
            lineHeight = 12.sp,
            color = metaFg,
        )
        if (message.outgoing) {
            when (message.delivery) {
                ChatDelivery.Sending -> MorphIcon(
                    AppIcons.Refresh,
                    contentDescription = "发送中",
                    tint = metaFg,
                    size = 12.dp,
                )
                ChatDelivery.Sent -> MorphIcon(
                    AppIcons.DoneAll,
                    contentDescription = "已送达",
                    tint = metaFg,
                    size = 13.dp,
                )
                ChatDelivery.Failed -> MorphIcon(
                    AppIcons.Warning,
                    contentDescription = "发送失败，点击重试",
                    tint = errorColor,
                    size = 13.dp,
                )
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
    val tgColors = rememberTelegramChatColors()
    val bitmap = remember(avatar) { ChatAvatarBitmaps.load(avatar) }
    val bg = if (outgoing) MaterialTheme.colorScheme.primary else tgColors.senderNameColor(seed)
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(bg),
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
                color = Color.White,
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
    replyingTo: ChatUiMessage?,
    editingMessage: ChatUiMessage?,
    uploadingMedia: Boolean,
    stickerPanelOpen: Boolean,
    colors: TelegramChatColors,
    onValueChange: (String) -> Unit,
    onInputFocused: () -> Unit,
    onToggleStickerPanel: () -> Unit,
    onPickPhoto: () -> Unit,
    onCancelContext: () -> Unit,
    onSend: () -> Unit,
    enabled: Boolean,
    muted: Boolean,
) {
    val reduceMotion = rememberReduceMotion()
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = colors.topBarBg,
        shadowElevation = AppElevation.Floating,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.then(
                if (stickerPanelOpen) Modifier
                else Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
            ),
        ) {
            TelegramComposerContextStrip(
                replyingTo = replyingTo,
                editingMessage = editingMessage,
                onCancel = onCancelContext,
            )
            Column(
                modifier = Modifier.padding(start = 6.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = onToggleStickerPanel,
                        enabled = enabled && editingMessage == null,
                        modifier = Modifier.padding(bottom = 2.dp).size(42.dp),
                    ) {
                        MorphIcon(
                            icon = AppIcons.Smile,
                            contentDescription = "表情与表情包",
                            tint = if (stickerPanelOpen) scheme.primary else scheme.onSurfaceVariant,
                            active = stickerPanelOpen,
                            size = 22.dp,
                        )
                    }
                    HyperTextField(
                        value = value,
                        onValueChange = onValueChange,
                        modifier = Modifier
                            .weight(1f)
                            .onFocusChanged { focusState ->
                                if (focusState.isFocused) onInputFocused()
                            },
                        enabled = enabled,
                        placeholder = {
                            Text(
                                when {
                                    muted -> "禁言期间无法发言"
                                    editingMessage != null -> "修改消息内容…"
                                    replyingTo != null -> "回复 ${replyingTo.senderName}…"
                                    else -> "消息"
                                },
                            )
                        },
                        maxLines = 5,
                        shape = RoundedCornerShape(AppRadii.Artwork),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { if (enabled && value.isNotBlank()) onSend() }),
                    )
                    if (editingMessage == null) {
                        if (uploadingMedia) {
                            Box(
                                modifier = Modifier.padding(bottom = 2.dp).size(42.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.2.dp,
                                    color = scheme.primary,
                                )
                            }
                        } else {
                            IconButton(
                                onClick = onPickPhoto,
                                enabled = enabled,
                                modifier = Modifier.padding(bottom = 2.dp).size(42.dp),
                            ) {
                                MorphIcon(
                                    icon = AppIcons.PhotoLibrary,
                                    contentDescription = "发送图片或动图",
                                    tint = scheme.onSurfaceVariant,
                                    size = 21.dp,
                                )
                            }
                        }
                    }
                    FilledIconButton(
                        onClick = onSend,
                        enabled = enabled && value.isNotBlank(),
                        modifier = Modifier.padding(bottom = 2.dp).size(42.dp),
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = scheme.primary,
                            contentColor = Color.White,
                            disabledContainerColor = scheme.surfaceContainerHighest,
                            disabledContentColor = scheme.onSurfaceVariant,
                        ),
                    ) {
                        MorphIcon(
                            icon = if (editingMessage != null) AppIcons.Check else AppIcons.Send,
                            contentDescription = if (editingMessage != null) "保存编辑" else "发送消息",
                            size = 19.dp,
                        )
                    }
                }
                AnimatedVisibility(
                    visible = value.length >= 420,
                    enter = fadeIn(animationSpec = if (reduceMotion) snap() else AppMotion.enterSpec()) +
                        expandVertically(animationSpec = if (reduceMotion) snap() else AppMotion.enterSpec<IntSize>()),
                    exit = fadeOut(animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec()) +
                        shrinkVertically(animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec<IntSize>()),
                ) {
                    Text(
                        "${value.length}/500",
                        modifier = Modifier.padding(start = 8.dp, top = 3.dp).fillMaxWidth(),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (value.length >= 500) scheme.error
                        else scheme.onSurfaceVariant,
                    )
                }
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

private const val GROUP_GAP_MS = 2 * 60 * 1000L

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

private fun isSameChatDay(aMillis: Long, bMillis: Long): Boolean {
    val zone = ZoneId.systemDefault()
    return Instant.ofEpochMilli(aMillis).atZone(zone).toLocalDate() ==
        Instant.ofEpochMilli(bMillis).atZone(zone).toLocalDate()
}

private fun formatTelegramDateHeader(epochMillis: Long): String {
    val zone = ZoneId.systemDefault()
    val date = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    return when (date) {
        today -> "今天"
        today.minusDays(1) -> "昨天"
        else -> {
            val md = date.format(DateTimeFormatter.ofPattern("M月d日", Locale.getDefault()))
            if (date.year == today.year) md else "${date.year}年$md"
        }
    }
}

private fun formatTelegramClock(epochMillis: Long): String =
    Instant.ofEpochMilli(epochMillis)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault()))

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
