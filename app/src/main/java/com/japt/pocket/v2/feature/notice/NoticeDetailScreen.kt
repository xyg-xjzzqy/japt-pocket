package com.japt.pocket.v2.feature.notice

import com.japt.pocket.v2.core.designsystem.AppRadii
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandIn
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.MorphCopyIconButton
import com.japt.pocket.v2.core.designsystem.MorphIcon
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.LoadingStateCard
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.notice.NoticeBlock
import com.japt.pocket.v2.data.notice.NoticeDetail
import com.japt.pocket.v2.data.notice.NoticeRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed interface NoticeDetailState {
    data object Loading : NoticeDetailState
    data class Ready(val detail: NoticeDetail) : NoticeDetailState
    data class Error(val message: String) : NoticeDetailState
}

@HiltViewModel
class NoticeDetailViewModel @Inject constructor(
    private val authSession: AuthSessionController,
    private val repo: NoticeRepository,
) : ViewModel() {

    private val _state = MutableStateFlow<NoticeDetailState>(NoticeDetailState.Loading)
    val state: StateFlow<NoticeDetailState> = _state.asStateFlow()
    private var loadJob: Job? = null
    private var loadSeq = 0L
    private var lastAccountEpoch = authSession.currentCasAccountEpoch()
    private var lastUrl: String? = null

    init {
        viewModelScope.launch {
            authSession.casAccountEpoch.collect { epoch ->
                if (epoch != lastAccountEpoch) {
                    lastAccountEpoch = epoch
                    val url = lastUrl
                    if (url != null) {
                        load(url)
                    } else {
                        loadSeq++
                        loadJob?.cancel()
                        _state.value = NoticeDetailState.Loading
                    }
                }
            }
        }
    }

    fun load(url: String) {
        lastUrl = url
        loadJob?.cancel()
        val seq = ++loadSeq
        val epoch = authSession.currentCasAccountEpoch()
        _state.value = NoticeDetailState.Loading
        loadJob = viewModelScope.launch {
            try {
                val detail = repo.fetchDetail(url)
                if (isCurrentLoad(seq, epoch)) _state.value = NoticeDetailState.Ready(detail)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isCurrentLoad(seq, epoch)) _state.value = NoticeDetailState.Error(e.toUserMessage())
            }
        }
    }

    private fun isCurrentLoad(seq: Long, epoch: Long): Boolean =
        seq == loadSeq && epoch == authSession.currentCasAccountEpoch()

    suspend fun loadImageBitmap(imageUrl: String): ImageBitmap? {
        val bytes = repo.fetchImageBytes(imageUrl) ?: return null
        return withContext(Dispatchers.Default) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 1440 || bounds.outHeight / sample > 2400) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
            }.getOrNull()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoticeDetailScreen(
    url: String,
    initialTitle: String,
    onBack: () -> Unit,
    viewModel: NoticeDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val reduceMotion = rememberReduceMotion()
    var showDiag by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    val viewportHeightPx = with(LocalDensity.current) {
        LocalConfiguration.current.screenHeightDp.dp.roundToPx()
    }

    fun openExternal() {
        runCatching { uriHandler.openUri(url) }.onFailure {
            scope.launch { snackbar.showSnackbar("未能调起系统浏览器，已建议复制链接打开") }
        }
    }

    LaunchedEffect(url) { viewModel.load(url) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("公告详情") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        MorphIcon(AppIcons.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = ::openExternal) {
                        MorphIcon(AppIcons.OpenInNew, contentDescription = "在系统浏览器打开原文", size = 20.dp)
                    }
                    MorphCopyIconButton(
                        onCopy = {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("notice_url", url))
                            scope.launch { snackbar.showSnackbar("已复制公告链接") }
                        },
                        contentDescription = "复制公告链接",
                        iconSize = 20.dp,
                    )
                    IconButton(onClick = { viewModel.load(url) }) {
                        MorphIcon(
                            AppIcons.Refresh,
                            contentDescription = "重新加载",
                            size = 20.dp,
                            spinning = state is NoticeDetailState.Loading,
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(scrollState)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (val s = state) {
                NoticeDetailState.Loading -> {
                    if (initialTitle.isNotBlank()) {
                        Text(initialTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                    LoadingStateCard("正在加载公告正文…")
                }
                is NoticeDetailState.Error -> {
                    ErrorStateCard(
                        title = "正文加载失败",
                        message = s.message,
                        primaryLabel = "重试",
                        onPrimary = { viewModel.load(url) },
                        secondaryLabel = "浏览器打开",
                        onSecondary = ::openExternal,
                    )
                }
                is NoticeDetailState.Ready -> {
                    val detail = s.detail
                    val displayTitle = if (detail.isEmpty && initialTitle.isNotBlank()) {
                        initialTitle
                    } else {
                        detail.title.ifBlank { initialTitle }
                    }
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = displayTitle,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        val meta = listOf(detail.origin, detail.date).filter { it.isNotBlank() }.joinToString(" · ")
                        if (meta.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (detail.blocks.isNotEmpty()) {
                            Spacer(Modifier.height(14.dp))
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                            Spacer(Modifier.height(14.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                detail.blocks.forEach { block ->
                                    when (block) {
                                        is NoticeBlock.Paragraph -> Text(
                                            text = block.text,
                                            style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp),
                                        )
                                        is NoticeBlock.Link -> HyperSecondaryButton(
                                            onClick = { runCatching { uriHandler.openUri(block.url) } },
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            MorphIcon(AppIcons.AttachFile, contentDescription = null, size = 18.dp)
                                            Spacer(Modifier.width(6.dp))
                                            Text(block.text)
                                        }
                                        is NoticeBlock.Image -> NativeInlineNoticeImage(
                                            imageUrl = block.url,
                                            alt = block.alt,
                                            loadBitmap = viewModel::loadImageBitmap,
                                            scrollState = scrollState,
                                            viewportHeightPx = viewportHeightPx,
                                        )
                                        is NoticeBlock.Table -> NativeNoticeTable(rows = block.rows)
                                        is NoticeBlock.Unsupported -> BentoCard(
                                            modifier = Modifier.fillMaxWidth(),
                                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                        ) {
                                            Text(block.label, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        } else {
                            Spacer(Modifier.height(14.dp))
                            Text(
                                text = "该公告暂未提取到常规正文段落（可能是外链跳转、扫描版 PDF 或特殊网页模板），可直接用系统浏览器查看原文。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(14.dp))
                            Button(
                                onClick = ::openExternal,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                MorphIcon(AppIcons.OpenInNew, contentDescription = null, size = 18.dp)
                                Spacer(Modifier.width(6.dp))
                                Text("在系统浏览器打开原文")
                            }
                            if (detail.diagnostic.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(AppRadii.Badge))
                                        .clickable { showDiag = !showDiag }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = if (showDiag) "收起解析诊断" else "查看解析诊断",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    MorphIcon(
                                        icon = if (showDiag) AppIcons.ExpandLess else AppIcons.ExpandMore,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        size = 16.dp,
                                    )
                                }
                                AnimatedVisibility(
                                    visible = showDiag,
                                    enter = fadeIn(animationSpec = if (reduceMotion) snap() else AppMotion.followSpec()) +
                                        expandIn(animationSpec = if (reduceMotion) snap() else AppMotion.followSpec()),
                                    exit = fadeOut(animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec()) +
                                        shrinkOut(animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec()),
                                ) {
                                    Text(
                                        text = detail.diagnostic,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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

@Composable
private fun NativeInlineNoticeImage(
    imageUrl: String,
    alt: String,
    loadBitmap: suspend (String) -> ImageBitmap?,
    scrollState: ScrollState,
    viewportHeightPx: Int,
) {
    var loading by remember(imageUrl) { mutableStateOf(true) }
    var bitmap by remember(imageUrl) { mutableStateOf<ImageBitmap?>(null) }
    var contentTopPx by remember(imageUrl) { mutableIntStateOf(0) }
    var contentHeightPx by remember(imageUrl) { mutableIntStateOf(0) }
    // 长公告可能包含十几张大图。正文是普通滚动 Column，图片离开视口后必须释放位图，
    // 只保留视口上下各一屏的预取，否则每张 1440x2400 的位图会一直累计到 OOM。
    val nearViewport by remember(scrollState, imageUrl) {
        derivedStateOf {
            contentHeightPx > 0 &&
                contentTopPx + contentHeightPx >= scrollState.value - viewportHeightPx &&
                contentTopPx <= scrollState.value + viewportHeightPx * 2
        }
    }

    LaunchedEffect(imageUrl, nearViewport) {
        if (!nearViewport) {
            bitmap = null
            loading = false
            return@LaunchedEffect
        }
        loading = true
        bitmap = loadBitmap(imageUrl)
        loading = false
    }

    Surface(
        shadowElevation = AppElevation.Card,
        shape = RoundedCornerShape(AppRadii.Container),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coordinates ->
                contentTopPx = (coordinates.positionInRoot().y + scrollState.value).toInt()
                contentHeightPx = coordinates.size.height
            },
    ) {
        when {
            !nearViewport -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "配图将在滚动到此处时加载",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            loading -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        "正在加载配图…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            else -> {
                val loadedBitmap = bitmap
                if (loadedBitmap != null) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Image(
                            bitmap = loadedBitmap,
                            contentDescription = alt.ifBlank { "公告配图" },
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 80.dp, max = 560.dp)
                                .clip(RoundedCornerShape(AppRadii.Container)),
                        )
                        if (alt.isNotBlank()) {
                            Text(
                                text = alt,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                } else {
                    Text(
                        text = alt.ifBlank { "图片加载失败" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun NativeNoticeTable(rows: List<List<String>>) {
    val colCount = rows.maxOfOrNull { it.size } ?: return
    if (colCount == 0) return
    val cellMinWidth = if (colCount <= 3) 108.dp else 92.dp
    Surface(
        shape = RoundedCornerShape(AppRadii.Nested),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            rows.forEachIndexed { rowIdx, row ->
                val isHeader = rowIdx == 0 && rows.size > 1
                Row(
                    modifier = Modifier
                        .background(
                            if (isHeader) {
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                        )
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (c in 0 until colCount) {
                        val value = row.getOrElse(c) { "" }
                        Text(
                            text = value.ifBlank { "—" },
                            style = if (isHeader) {
                                MaterialTheme.typography.labelMedium
                            } else {
                                MaterialTheme.typography.bodySmall
                            },
                            fontWeight = if (isHeader) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isHeader) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier
                                .widthIn(min = cellMinWidth, max = 220.dp)
                                .padding(horizontal = 4.dp),
                        )
                    }
                }
                if (rowIdx < rows.lastIndex) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                }
            }
        }
    }
}
