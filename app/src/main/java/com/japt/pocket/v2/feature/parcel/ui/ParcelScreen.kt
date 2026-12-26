package com.japt.pocket.v2.feature.parcel.ui

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor
import com.japt.pocket.v2.core.designsystem.appTopBarColors
import com.japt.pocket.v2.core.designsystem.liquidGlassTopBar

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.japt.pocket.v2.core.designsystem.HyperInlineAction
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.aggapp.core.model.CodeType
import com.aggapp.core.model.ExpressDetail
import com.aggapp.core.model.ExpressItem
import com.aggapp.core.model.ExpressStatus
import com.aggapp.core.model.IdentityCode
import com.aggapp.core.model.Platform
import com.aggapp.core.model.PickupCode
import com.aggapp.core.model.TrackPoint
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.ExpressiveSectionHeader
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.domain.parcel.ParcelErrorKind
import com.japt.pocket.v2.domain.parcel.ParcelFailure
import com.japt.pocket.v2.domain.parcel.ParcelFilter
import com.japt.pocket.v2.domain.parcel.ParcelPickupPolicy
import com.japt.pocket.v2.feature.parcel.ParcelCounts
import com.japt.pocket.v2.feature.parcel.ParcelDetailUi
import com.japt.pocket.v2.feature.parcel.ParcelIdentityUi
import com.japt.pocket.v2.feature.parcel.ParcelPickupUi
import com.japt.pocket.v2.feature.parcel.ParcelPlatformState
import com.japt.pocket.v2.feature.parcel.ParcelUiState
import com.japt.pocket.v2.feature.parcel.ParcelViewModel
import com.japt.pocket.v2.feature.parcel.auth.ParcelLoginHost
import com.japt.pocket.v2.feature.parcel.auth.ParcelLoginViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max

/** 四个平台的品牌识别色，仅用于徽标和很淡的局部底色；其余全部走应用动态主题。 */
private data class ParcelBrand(val color: Color, val capability: String)

private fun brandOf(platform: Platform): ParcelBrand = when (platform) {
    Platform.PDD -> ParcelBrand(Color(0xFFE02E24), "扫码 / 短信登录 · 列表与取件码")
    Platform.TAOBAO -> ParcelBrand(Color(0xFFFF6200), "短信登录 · 列表与取件码")
    Platform.JD -> ParcelBrand(Color(0xFFC81623), "仅取件身份码")
    Platform.SF -> ParcelBrand(Color(0xFF30343B), "校园待取 · 列表与取件码")
}

private val parcelTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.CHINA).withZone(ZoneId.systemDefault())
private val parcelDeadlineFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MM月dd日 HH:mm", Locale.CHINA).withZone(ZoneId.systemDefault())

private fun formatTime(timestamp: Long): String =
    parcelTimeFormatter.format(Instant.ofEpochMilli(timestamp))

private fun formatDeadline(timestamp: Long): String =
    parcelDeadlineFormatter.format(Instant.ofEpochMilli(timestamp))

private fun relativeUpdate(timestamp: Long?, now: Long): String {
    if (timestamp == null) return "尚未同步"
    val diff = max(0L, now - timestamp)
    return when {
        diff < 60_000L -> "刚刚更新"
        diff < 3_600_000L -> "${diff / 60_000L} 分钟前"
        diff < 86_400_000L -> "${diff / 3_600_000L} 小时前"
        else -> formatTime(timestamp)
    }
}

private fun statusLabel(status: ExpressStatus): String = when (status) {
    ExpressStatus.WAIT_PICKUP -> "待取件"
    ExpressStatus.IN_TRANSIT -> "运输中"
    ExpressStatus.PICKED -> "已签收"
    ExpressStatus.TIMEOUT -> "已超时"
    ExpressStatus.UNKNOWN -> "运输中"
}

private fun statusRank(status: ExpressStatus): Int = when (status) {
    ExpressStatus.WAIT_PICKUP -> 0
    ExpressStatus.IN_TRANSIT -> 1
    ExpressStatus.UNKNOWN -> 2
    ExpressStatus.PICKED -> 3
    ExpressStatus.TIMEOUT -> 4
}

private fun trackingTail(trackingNo: String?): String? {
    val value = trackingNo?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return if (value.length <= 4) value else value.takeLast(4)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ParcelScreen(
    onBack: () -> Unit,
    viewModel: ParcelViewModel = hiltViewModel(),
    loginViewModel: ParcelLoginViewModel = hiltViewModel(),
) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var showPlatformPicker by remember { mutableStateOf(false) }
    var pendingLogout by remember { mutableStateOf<Platform?>(null) }
    val now = System.currentTimeMillis()

    LifecycleResumeEffect(viewModel) {
        viewModel.refreshIfStale()
        // 停留在此页时每 30 秒检查一次：有已过期数据就静默补齐，不必等切后台或手动点刷新。
        val ticker = scope.launch {
            while (isActive) {
                delay(ParcelViewModel.AUTO_RESUME_MAX_AGE_MS)
                viewModel.refreshIfStale()
            }
        }
        onPauseOrDispose { ticker.cancel() }
    }

    LaunchedEffect(ui.message?.id) {
        val msg = ui.message ?: return@LaunchedEffect
        viewModel.dismissMessage()
        snackbarHost.currentSnackbarData?.dismiss()
        snackbarHost.showSnackbar(msg.text, duration = SnackbarDuration.Short)
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        topBar = {
            TopAppBar(
                modifier = Modifier.liquidGlassTopBar(),
                colors = appTopBarColors(),
                title = {
                    Text(
                        text = "取快递",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                },
                navigationIcon = {
                    AppleGlassBackButton(onBack)
                },
                actions = {
                    IconButton(onClick = { showPlatformPicker = true }) {
                        MorphIcon(AppIcons.Add, contentDescription = "登录快递账号")
                    }
                    IconButton(
                        onClick = { viewModel.refresh(force = true) },
                        enabled = ui.listPlatformsLoggedIn.isNotEmpty() && !ui.loading,
                    ) {
                        if (ui.loading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            MorphIcon(AppIcons.Refresh, contentDescription = "刷新包裹")
                        }
                    }
                },
            )
        },
        snackbarHost = {
            AppleCenterHudHost(snackbarHost)
        },
    ) { innerPadding ->
        ParcelContent(
            ui = ui,
            now = now,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            onOpenPicker = { showPlatformPicker = true },
            onOpenLogin = { platform -> loginViewModel.openLogin(platform) },
            onRequestLogout = { platform -> pendingLogout = platform },
            onRefresh = { viewModel.refresh(force = true) },
            onSelectFilter = viewModel::selectFilter,
            onLoadDetail = viewModel::loadDetail,
            onRequestPickupCode = viewModel::requestPickupCode,
            onRequestIdentityCode = viewModel::requestIdentityCode,
            onCopyCode = { code, label ->
                clipboard.setText(AnnotatedString(code))
                scope.launch {
                    snackbarHost.currentSnackbarData?.dismiss()
                    snackbarHost.showSnackbar("$label 已复制", duration = SnackbarDuration.Short)
                }
            },
        )
    }

    if (showPlatformPicker) {
        ParcelPlatformPickerDialog(
            ui = ui,
            authBusy = false,
            onPick = { platform ->
                showPlatformPicker = false
                loginViewModel.openLogin(platform)
            },
            onDismiss = { showPlatformPicker = false },
        )
    }

    pendingLogout?.let { platform ->
        AlertDialog(
            onDismissRequest = { pendingLogout = null },
            title = { Text("退出${platform.label}账号？") },
            text = {
                Text("将清除本机${platform.label}登录状态与包裹缓存，不影响其他账号。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingLogout = null
                        loginViewModel.logout(platform)
                    },
                ) { Text("退出登录") }
            },
            dismissButton = {
                TextButton(onClick = { pendingLogout = null }) { Text("取消") }
            },
        )
    }

    ui.detail?.let { detail ->
        ParcelDetailDialog(
            state = detail,
            onDismiss = viewModel::dismissDetail,
            onCopyCode = { code ->
                clipboard.setText(AnnotatedString(code))
                scope.launch { snackbarHost.showSnackbar("取件码已复制") }
            },
        )
    }

    ui.identityCode?.let { identity ->
        ParcelIdentityDialog(
            state = identity,
            onRefresh = { viewModel.requestIdentityCode(identity.platform) },
            onDismiss = viewModel::dismissIdentityCode,
        )
    }

    ui.pickupCode?.let { pickup ->
        ParcelPickupDialog(
            state = pickup,
            onRefresh = { viewModel.requestPickupCode(pickup.item) },
            onDismiss = viewModel::dismissPickupCode,
            onCopyCode = { code ->
                clipboard.setText(AnnotatedString(code))
                scope.launch {
                    snackbarHost.currentSnackbarData?.dismiss()
                    snackbarHost.showSnackbar("取件码已复制", duration = SnackbarDuration.Short)
                }
            },
        )
    }

    ParcelLoginHost(
        viewModel = loginViewModel,
        onMessage = { message ->
            loginViewModel.consumeMessage()
            scope.launch {
                snackbarHost.currentSnackbarData?.dismiss()
                snackbarHost.showSnackbar(message, duration = SnackbarDuration.Short)
            }
        },
    )
}

@Composable
private fun ParcelContent(
    ui: ParcelUiState,
    now: Long,
    modifier: Modifier = Modifier,
    onOpenPicker: () -> Unit,
    onOpenLogin: (Platform) -> Unit,
    onRequestLogout: (Platform) -> Unit,
    onRefresh: () -> Unit,
    onSelectFilter: (ParcelFilter) -> Unit,
    onLoadDetail: (ExpressItem) -> Unit,
    onRequestPickupCode: (ExpressItem) -> Unit,
    onRequestIdentityCode: (Platform) -> Unit,
    onCopyCode: (String, String) -> Unit,
) {
    val platformStates = remember(ui.platforms) { Platform.entries.mapNotNull { ui.platforms[it] } }
    val displayItems = remember(ui.items) {
        ui.items.sortedWith(
            compareBy<ExpressItem> { statusRank(it.status) }
                .thenByDescending { it.arrivedAt ?: Long.MIN_VALUE }
                .thenBy { it.station },
        )
    }
    val loggedListPlatforms = platformStates.filter { it.loggedIn && it.supportsList }
    val anyLoaded = loggedListPlatforms.any { it.loadedOnce }
    val anyLoading = loggedListPlatforms.any { it.loading }
    val firstLoad = ui.initialized && anyLoading && !anyLoaded && displayItems.isEmpty()
    val hasErrors = ui.errors.isNotEmpty()
    val jdNotice = platformStates.any { it.loggedIn && !it.supportsList }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = AppSpacing.PageBottom),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "hero") {
            if (!ui.initialized) {
                ParcelHeroSkeleton()
            } else {
                ParcelHeroCard(
                    ui = ui,
                    now = now,
                    onOpenPicker = onOpenPicker,
                    onRefresh = onRefresh,
                )
            }
        }

        if (ui.initialized) {
            item(key = "accounts_header") {
                ExpressiveSectionHeader(title = "快递账号", trailingText = "独立登录 · 互不影响")
            }
            item(key = "accounts") {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(platformStates, key = { it.platform.name }) { ps ->
                        ParcelAccountCard(
                            state = ps,
                            onOpenLogin = { onOpenLogin(ps.platform) },
                            onShowIdentity = { onRequestIdentityCode(ps.platform) },
                            onLogout = { onRequestLogout(ps.platform) },
                        )
                    }
                }
            }

            platformStates.filter { it.error != null }.forEach { ps ->
                item(key = "error_${ps.platform.name}") {
                    ParcelErrorBanner(
                        failure = ps.error,
                        onRetry = {
                            if (ps.needRelogin || ps.error?.kind == ParcelErrorKind.NEED_RELOGIN) {
                                onOpenLogin(ps.platform)
                            } else {
                                onRefresh()
                            }
                        },
                        retryLabel = if (ps.needRelogin || ps.error?.kind == ParcelErrorKind.NEED_RELOGIN) "重新登录" else "重试",
                    )
                }
            }

            if (jdNotice) {
                item(key = "jd_notice") {
                    PrecisionSurface(
                        shape = RoundedCornerShape(AppRadii.Hero),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = AppSpacing.CardPadding, vertical = 14.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            PlatformBadge(Platform.JD, size = 32.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "京东仅支持取件身份码",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "包裹列表、物流与取件码请以京东快递官方小程序为准；点账号卡片上的“身份码”即可出示。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            item(key = "filters") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ParcelFilter.entries.forEach { filter ->
                        ParcelFilterPill(
                            filter = filter,
                            count = ui.counts.forFilter(filter),
                            selected = ui.selectedFilter == filter,
                            onClick = { onSelectFilter(filter) },
                        )
                    }
                }
            }

            if (firstLoad || !ui.initialized) {
                item(key = "loading") {
                    ParcelLoadingCard()
                }
            } else if (displayItems.isNotEmpty()) {
                item(key = "list_header") {
                    ExpressiveSectionHeader(
                        title = if (ui.selectedFilter == ParcelFilter.ALL) "全部包裹" else ui.selectedFilter.label,
                        trailingText = if (ui.loading) "正在同步…" else "${displayItems.size} 件",
                    )
                }
                items(displayItems, key = { "${it.platform.name}_${it.id}_${it.trackingNo ?: ""}" }) { item ->
                    val ps = ui.platforms[item.platform]
                    ParcelCard(
                        item = item,
                        state = ps,
                        now = now,
                        onDetail = { onLoadDetail(item) },
                        onPickupCode = { onRequestPickupCode(item) },
                        onCopyCode = { code -> onCopyCode(code, "取件码") },
                    )
                }
            } else if (loggedListPlatforms.isNotEmpty() || hasErrors) {
                item(key = "empty") {
                    if (loggedListPlatforms.isEmpty()) {
                        // 只有错误、没有任何可同步账号时的兜底；错误横幅已经给出可操作项。
                        Spacer(Modifier.height(4.dp))
                    } else {
                        ParcelEmptyState(
                            filter = ui.selectedFilter,
                            total = ui.counts.total,
                            anyLoaded = anyLoaded,
                            hasErrors = hasErrors,
                            anyLoading = anyLoading,
                            onShowAll = { onSelectFilter(ParcelFilter.ALL) },
                            onRefresh = onRefresh,
                        )
                    }
                }
            }
        }
    }
}


@Composable
private fun ParcelHeroSkeleton() {
    PrecisionSurface(
        modifier = Modifier
            .fillMaxWidth()
            .height(164.dp),
        shape = RoundedCornerShape(AppRadii.Sheet),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {}
}

@Composable
private fun ParcelHeroCard(
    ui: ParcelUiState,
    now: Long,
    onOpenPicker: () -> Unit,
    onRefresh: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val loggedList = ui.listPlatformsLoggedIn
    val hasList = loggedList.isNotEmpty()
    val latestUpdate = loggedList.mapNotNull { ui.platforms[it]?.updatedAt }.maxOrNull()

    PrecisionSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(AppRadii.Sheet),
        containerColor = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer,
    ) {
        Column(modifier = Modifier.padding(AppSpacing.CardPadding)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    if (!ui.hasAnyLoggedIn) {
                        Text(
                            text = "取件，一处就够",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.ExtraBold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "四个平台的包裹各自登录、集中查看。账号凭据仅加密保存在本机。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onPrimaryContainer.copy(alpha = 0.82f),
                        )
                    } else if (hasList) {
                        Text(
                            text = "待取件",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.onPrimaryContainer.copy(alpha = 0.8f),
                        )
                        Row {
                            Text(
                                text = ui.counts.waitPickup.toString(),
                                style = MaterialTheme.typography.displayMedium,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.alignByBaseline(),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "件",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.alignByBaseline(),
                            )
                        }
                    } else {
                        Text(
                            text = "取件身份码",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.ExtraBold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "当前账号仅提供取件身份码，不展示包裹列表。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onPrimaryContainer.copy(alpha = 0.82f),
                        )
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = colors.onPrimaryContainer.copy(alpha = 0.10f),
                    contentColor = colors.onPrimaryContainer,
                    modifier = Modifier.size(58.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MorphIcon(AppIcons.Parcel, contentDescription = null, size = 31.dp)
                    }
                }
            }

            if (!ui.hasAnyLoggedIn) {
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = onOpenPicker,
                    shape = CircleShape,
                ) {
                    Text("登录快递账号", fontWeight = FontWeight.SemiBold)
                }
            } else if (hasList) {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = colors.onPrimaryContainer.copy(alpha = 0.12f))
                Spacer(Modifier.height(12.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    HeroStat(
                        label = "运输中",
                        value = (ui.counts.inTransit + ui.counts.unknown).toString(),
                        modifier = Modifier.weight(1f),
                    )
                    HeroStat(
                        label = "已签收",
                        value = (ui.counts.picked + ui.counts.timeout).toString(),
                        modifier = Modifier.weight(1f),
                    )
                    HeroStat(
                        label = "同步状态",
                        value = relativeUpdate(latestUpdate, now),
                        modifier = Modifier.weight(1.35f),
                    )
                }
            } else {
                Spacer(Modifier.height(12.dp))
                TextButton(
                    onClick = onRefresh,
                    enabled = !ui.loading,
                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                        contentColor = colors.onPrimaryContainer,
                    ),
                ) {
                    Text(if (ui.loading) "同步中…" else "检查登录状态")
                }
            }
        }
    }
}

@Composable
private fun HeroStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f),
            maxLines = 1,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ParcelAccountCard(
    state: ParcelPlatformState,
    onOpenLogin: () -> Unit,
    onShowIdentity: () -> Unit,
    onLogout: () -> Unit,
) {
    val brand = brandOf(state.platform)
    val colors = MaterialTheme.colorScheme
    val statusText = when {
        !state.loggedIn -> "未登录"
        state.needRelogin -> "登录态已失效"
        state.loading -> "正在同步…"
        else -> "已登录"
    }
    val statusColor = when {
        !state.loggedIn -> colors.onSurfaceVariant
        state.needRelogin -> colors.error
        state.loading -> colors.primary
        else -> colors.primary
    }

    PrecisionSurface(
        modifier = Modifier.width(168.dp),
        shape = RoundedCornerShape(AppRadii.Artwork),
        containerColor = colors.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlatformBadge(state.platform, size = 34.dp)
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.platform.label,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = brand.capability,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 16.sp,
            )
            Spacer(Modifier.height(10.dp))
            if (!state.loggedIn) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .clip(CircleShape)
                        .background(brand.color.copy(alpha = 0.14f))
                        .clickable(role = Role.Button, onClick = onOpenLogin)
                        .semantics { contentDescription = "登录${state.platform.label}" },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "登录",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = if (brand.color == Color(0xFF30343B)) colors.onSurface else brand.color,
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (state.needRelogin) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(36.dp)
                                .clip(CircleShape)
                                .background(colors.errorContainer)
                                .clickable(role = Role.Button, onClick = onOpenLogin)
                                .semantics { contentDescription = "重新登录${state.platform.label}" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "重登",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onErrorContainer,
                            )
                        }
                        // 顺丰身份码基于永久静态段本地离线生成，即使列表会话过期也保留一键出示入口。
                        if (state.platform == Platform.SF && state.supportsIdentityCode) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .clip(CircleShape)
                                    .background(colors.primary.copy(alpha = 0.12f))
                                    .clickable(role = Role.Button, onClick = onShowIdentity)
                                    .semantics { contentDescription = "${state.platform.label}取件身份码" },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "身份码",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primary,
                                    maxLines = 1,
                                )
                            }
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(36.dp)
                                .clip(CircleShape)
                                .background(colors.primary.copy(alpha = 0.12f))
                                .clickable(
                                    enabled = state.supportsIdentityCode,
                                    role = Role.Button,
                                    onClick = onShowIdentity,
                                )
                                .semantics { contentDescription = "${state.platform.label}取件身份码" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "身份码",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primary,
                                maxLines = 1,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .height(36.dp)
                            .clip(CircleShape)
                            .background(colors.surfaceContainerHighest)
                            .clickable(role = Role.Button, onClick = onLogout)
                            .semantics { contentDescription = "退出${state.platform.label}" }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "退出",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ParcelFilterPill(
    filter: ParcelFilter,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) colors.primary else colors.surfaceContainerHigh,
        contentColor = if (selected) colors.onPrimary else colors.onSurfaceVariant,
        modifier = Modifier.semantics { contentDescription = "${filter.label}，$count 件" },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = filter.label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
            )
            Spacer(Modifier.width(6.dp))
            Surface(
                shape = CircleShape,
                color = if (selected) colors.onPrimary.copy(alpha = 0.18f) else colors.surfaceContainerHighest,
                contentColor = if (selected) colors.onPrimary else colors.onSurfaceVariant,
            ) {
                Text(
                    text = count.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                )
            }
        }
    }
}

@Composable
private fun ParcelErrorBanner(
    failure: ParcelFailure?,
    onRetry: () -> Unit,
    retryLabel: String,
) {
    if (failure == null) return
    val colors = MaterialTheme.colorScheme
    PrecisionSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(AppRadii.Hero),
        containerColor = colors.errorContainer,
        contentColor = colors.onErrorContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MorphIcon(AppIcons.ErrorOutline, contentDescription = null, size = 20.dp)
            Spacer(Modifier.width(9.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = failure.platform.label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = failure.message,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = onRetry,
                colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                    contentColor = colors.onErrorContainer,
                ),
            ) {
                Text(retryLabel, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun ParcelLoadingCard() {
    PrecisionSurface(
        modifier = Modifier
            .fillMaxWidth()
            .height(148.dp),
        shape = RoundedCornerShape(AppRadii.Modal),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
            Spacer(Modifier.height(12.dp))
            Text(
                text = "正在同步包裹…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ParcelEmptyState(
    filter: ParcelFilter,
    total: Int,
    anyLoaded: Boolean,
    hasErrors: Boolean,
    anyLoading: Boolean,
    onShowAll: () -> Unit,
    onRefresh: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val title: String
    val body: String
    when {
        hasErrors && !anyLoaded -> {
            title = "暂时无法获取包裹"
            body = "请检查上方提示，稍后重试。已有缓存不会被清空。"
        }
        !anyLoaded && anyLoading -> {
            title = "正在同步包裹"
            body = "各平台完成后会逐一显示。"
        }
        total > 0 && filter != ParcelFilter.ALL -> {
            title = "“${filter.label}”里暂时没有包裹"
            body = "其他分类还有 $total 件包裹。"
        }
        hasErrors -> {
            title = "部分平台暂未同步"
            body = "以上是当前已成功获取的结果，稍后可以再试一次。"
        }
        else -> {
            title = "当前没有包裹"
            body = if (filter == ParcelFilter.WAIT_PICKUP) "有新的待取件时会出现在这里。" else "切换到其他分类看看。"
        }
    }
    PrecisionSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(AppRadii.Modal),
        containerColor = colors.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                shape = CircleShape,
                color = colors.surfaceContainerHigh,
                contentColor = colors.onSurfaceVariant,
                modifier = Modifier.size(54.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    MorphIcon(AppIcons.Parcel, contentDescription = null, size = 28.dp)
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            if (total > 0 && filter != ParcelFilter.ALL) {
                HyperSecondaryButton(onClick = onShowAll, shape = CircleShape) { Text("查看全部") }
            } else if (anyLoaded && !anyLoading) {
                TextButton(onClick = onRefresh) { Text("刷新看看") }
            }
        }
    }
}

@Composable
private fun ParcelCard(
    item: ExpressItem,
    state: ParcelPlatformState?,
    now: Long,
    onDetail: () -> Unit,
    onPickupCode: () -> Unit,
    onCopyCode: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val brand = brandOf(item.platform)
    val code = ParcelPickupPolicy.usableCode(item.pickupCode)
    val supportsPickup = state?.supportsPickupCode == true
    val supportsDetail = state?.supportsDetail == true || state?.detailIsBestEffort == true
    val tail = trackingTail(item.trackingNo)
    val waiting = item.status == ExpressStatus.WAIT_PICKUP
    val statusTint = when (item.status) {
        ExpressStatus.WAIT_PICKUP -> colors.primary
        ExpressStatus.IN_TRANSIT, ExpressStatus.UNKNOWN -> colors.tertiary
        ExpressStatus.PICKED -> colors.onSurfaceVariant
        ExpressStatus.TIMEOUT -> colors.error
    }

    PrecisionSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(AppRadii.Modal),
        containerColor = colors.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlatformBadge(item.platform, size = 36.dp)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.station.ifBlank { "${item.platform.label}快递" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!item.stationAddress.isNullOrBlank()) {
                        Text(
                            text = item.stationAddress,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Surface(
                    shape = CircleShape,
                    color = statusTint.copy(alpha = 0.12f),
                    contentColor = statusTint,
                ) {
                    Text(
                        text = statusLabel(item.status),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        maxLines = 1,
                    )
                }
            }

            if (!item.summary.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = item.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (waiting && code != null) {
                Spacer(Modifier.height(12.dp))
                Surface(
                    onClick = onPickupCode,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(AppRadii.Card),
                    color = brand.color.copy(alpha = 0.085f),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "取件码 · 点击出示条码",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                            )
                            Text(
                                text = code,
                                style = MaterialTheme.typography.headlineMedium,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 1.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { onCopyCode(code) }) {
                            MorphIcon(AppIcons.ContentCopy, contentDescription = "复制取件码")
                        }
                    }
                }
            }

            val meta = buildList {
                if (tail != null) add("运单尾号 $tail")
                item.arrivedAt?.let { add("${formatTime(it)} 到达") }
            }
            if (meta.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = meta.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            item.fetchDeadline?.let { deadline ->
                Spacer(Modifier.height(4.dp))
                val overdue = waiting && deadline < now
                Text(
                    text = if (overdue) "已超过取件期限，请尽快联系驿站" else "请于 ${formatDeadline(deadline)} 前取件",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (overdue) colors.error else colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (supportsDetail || (waiting && supportsPickup)) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (waiting && supportsPickup) {
                        HyperInlineAction(
                            onClick = onPickupCode,
                            containerColor = Color.Transparent,
                            contentColor = MaterialTheme.colorScheme.primary,
                        ) {
                            Text(if (code == null) "获取取件码" else "出示条码")
                        }
                    }
                    if (supportsDetail) {
                        HyperInlineAction(
                            onClick = onDetail,
                            containerColor = Color.Transparent,
                            contentColor = MaterialTheme.colorScheme.primary,
                        ) {
                            Text("查看详情")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlatformBadge(platform: Platform, size: Dp = 36.dp) {
    val brand = brandOf(platform)
    val initial = when (platform) {
        Platform.PDD -> "拼"
        Platform.TAOBAO -> "淘"
        Platform.JD -> "京"
        Platform.SF -> "顺"
    }
    Surface(
        modifier = Modifier.size(size),
        shape = RoundedCornerShape(size * 0.30f),
        color = brand.color,
        contentColor = Color.White,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = initial,
                style = if (size >= 34.dp) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
            )
        }
    }
}

@Composable
private fun ParcelPlatformPickerDialog(
    ui: ParcelUiState,
    authBusy: Boolean,
    onPick: (Platform) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("登录快递账号", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(2.dp))
                Text(
                    "各平台独立登录；验证码与验证页面由平台官方提供。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Platform.entries.forEach { platform ->
                    val ps = ui.platforms[platform]
                    val brand = brandOf(platform)
                    Surface(
                        onClick = { onPick(platform) },
                        enabled = !authBusy,
                        shape = RoundedCornerShape(AppRadii.Container),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PlatformBadge(platform, size = 36.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = platform.label,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    if (ps?.loggedIn == true) {
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = if (ps.needRelogin) "需重新登录" else "已登录",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (ps.needRelogin) MaterialTheme.colorScheme.error else brand.color,
                                        )
                                    }
                                }
                                Text(
                                    text = brand.capability,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = if (ps?.loggedIn == true) "重新登录" else "登录",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

@Composable
private fun ParcelDetailDialog(
    state: ParcelDetailUi,
    onDismiss: () -> Unit,
    onCopyCode: (String) -> Unit,
) {
    val item = state.item
    val colors = MaterialTheme.colorScheme
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 36.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
                    .heightIn(max = 760.dp),
                shape = RoundedCornerShape(AppRadii.Sheet),
                color = colors.surface,
                tonalElevation = 3.dp,
            ) {
                Column {
                    Row(
                        modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 12.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlatformBadge(item.platform, size = 38.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "物流详情",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = buildString {
                                    append(item.platform.label)
                                    trackingTail(item.trackingNo)?.let { append(" · 运单尾号 ").append(it) }
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = onDismiss) {
                            MorphIcon(AppIcons.Close, contentDescription = "关闭")
                        }
                    }
                    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                    ) {
                        when {
                            state.loading -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 44.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(30.dp), strokeWidth = 3.dp)
                                    Spacer(Modifier.height(12.dp))
                                    Text(
                                        text = "正在查询物流…",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                            else -> {
                                state.notice?.takeIf { it.isNotBlank() }?.let { notice ->
                                    Surface(
                                        shape = RoundedCornerShape(AppRadii.Container),
                                        color = colors.surfaceContainerHigh,
                                    ) {
                                        Text(
                                            text = notice,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        )
                                    }
                                    Spacer(Modifier.height(12.dp))
                                }
                                val detail = state.detail
                                if (detail != null) {
                                    DetailContent(detail)
                                } else {
                                    SummaryFallback(item, onCopyCode)
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = onDismiss) { Text("关闭") }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailContent(detail: ExpressDetail) {
    val colors = MaterialTheme.colorScheme
    if (!detail.goodsName.isNullOrBlank()) {
        Text(
            text = detail.goodsName,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))
    }
    if (!detail.statusDesc.isNullOrBlank()) {
        Surface(
            shape = RoundedCornerShape(AppRadii.Nested),
            color = colors.primaryContainer,
            contentColor = colors.onPrimaryContainer,
        ) {
            Text(
                text = detail.statusDesc,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
    }
    val info = buildList {
        detail.courier?.takeIf { it.isNotBlank() }?.let { add("快递公司" to it) }
        detail.fromTo?.takeIf { it.isNotBlank() }?.let { add("运输路线" to it) }
        detail.trackingNo.takeIf { it.isNotBlank() }?.let { add("运单号" to it) }
        detail.sender?.takeIf { it.isNotBlank() }?.let { add("寄件人" to it) }
        detail.receiver?.takeIf { it.isNotBlank() }?.let { add("收件人" to it) }
    }
    if (info.isNotEmpty()) {
        Surface(
            shape = RoundedCornerShape(AppRadii.Card),
            color = colors.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                info.forEach { (label, value) ->
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.width(72.dp),
                        )
                        Text(
                            text = value,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
    }
    if (detail.tracks.isNotEmpty()) {
        Text(
            text = "物流轨迹",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(8.dp))
        detail.tracks.forEachIndexed { index, track ->
            TrackRow(track = track, latest = index == 0, last = index == detail.tracks.lastIndex)
        }
    } else {
        Text(
            text = "暂时没有更多物流节点。",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun TrackRow(track: TrackPoint, latest: Boolean, last: Boolean) {
    val colors = MaterialTheme.colorScheme
    val dotColor = if (latest) colors.primary else colors.outline
    Row(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.width(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 5.dp)
                    .size(if (latest) 10.dp else 8.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            if (!last) {
                Box(
                    modifier = Modifier
                        .width(1.5.dp)
                        .height(38.dp)
                        .background(colors.outlineVariant),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            if (!track.opTime.isNullOrBlank()) {
                Text(
                    text = track.opTime,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (latest) colors.primary else colors.onSurfaceVariant,
                    fontWeight = if (latest) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
            val text = listOfNotNull(
                track.description?.takeIf { it.isNotBlank() },
                track.opName?.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            if (text.isNotBlank()) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (latest) colors.onSurface else colors.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun SummaryFallback(item: ExpressItem, onCopyCode: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val code = ParcelPickupPolicy.usableCode(item.pickupCode)
    Text(
        text = "包裹摘要",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
    )
    Spacer(Modifier.height(8.dp))
    Surface(
        shape = RoundedCornerShape(AppRadii.Card),
        color = colors.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SummaryRow("驿站", item.station.ifBlank { "${item.platform.label}快递" })
            item.stationAddress?.takeIf { it.isNotBlank() }?.let { SummaryRow("地址", it) }
            SummaryRow("状态", statusLabel(item.status))
            if (!item.summary.isNullOrBlank()) SummaryRow("物品", item.summary)
            item.trackingNo?.takeIf { it.isNotBlank() }?.let { SummaryRow("运单号", it) }
            item.arrivedAt?.let { SummaryRow("到达时间", formatTime(it)) }
            item.fetchDeadline?.let { SummaryRow("取件期限", formatDeadline(it)) }
        }
    }
    if (code != null) {
        Spacer(Modifier.height(12.dp))
        Surface(
            shape = RoundedCornerShape(AppRadii.Card),
            color = colors.primaryContainer,
            contentColor = colors.onPrimaryContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("取件码", style = MaterialTheme.typography.labelSmall)
                    Text(
                        text = code,
                        style = MaterialTheme.typography.headlineMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.ExtraBold,
                    )
                }
                IconButton(onClick = { onCopyCode(code) }) {
                    MorphIcon(AppIcons.ContentCopy, contentDescription = "复制取件码")
                }
            }
        }
    }
}

@Composable
private fun SummaryRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(76.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ParcelIdentityDialog(
    state: ParcelIdentityUi,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val brand = brandOf(state.platform)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp),
                shape = RoundedCornerShape(AppRadii.Sheet),
                color = colors.surface,
                tonalElevation = 3.dp,
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlatformBadge(state.platform, size = 36.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${state.platform.label}取件身份码",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "请向驿站工作人员出示",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = onDismiss) {
                            MorphIcon(AppIcons.Close, contentDescription = "关闭")
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    when {
                        state.loading -> {
                            Box(
                                modifier = Modifier.height(232.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
                                    Spacer(Modifier.height(12.dp))
                                    Text(
                                        text = "正在生成身份码…",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        state.code != null -> {
                            val code = state.code
                            Surface(
                                shape = RoundedCornerShape(AppRadii.Hero),
                                color = Color.White,
                                modifier = Modifier
                                    .widthIn(max = if (code.type == CodeType.QR) 268.dp else 380.dp)
                                    .fillMaxWidth(),
                            ) {
                                Box(
                                    modifier = Modifier.padding(10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (code.type == CodeType.IMAGE_URL) {
                                        Text(
                                            text = "该平台返回的是图片身份码，当前版本暂不支持展示，请使用官方 App。",
                                            color = Color(0xFF30343B),
                                            style = MaterialTheme.typography.bodySmall,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.padding(16.dp),
                                        )
                                    } else {
                                        ParcelBarcode(
                                            code = code,
                                            modifier = Modifier.fillMaxWidth(),
                                            description = "${state.platform.label}取件身份码条形码",
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            val countdown = when {
                                state.expired -> "身份码已过期，请重新获取"
                                state.remainingSeconds != null -> {
                                    val sec = max(0, state.remainingSeconds)
                                    "有效剩余 %02d:%02d".format(sec / 60, sec % 60)
                                }
                                else -> "请在官方有效期内使用"
                            }
                            Text(
                                text = countdown,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (state.expired) colors.error else colors.onSurfaceVariant,
                            )
                        }
                        else -> {
                            Box(
                                modifier = Modifier.height(200.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    MorphIcon(
                                        AppIcons.ErrorOutline,
                                        contentDescription = null,
                                        size = 34.dp,
                                        tint = colors.error,
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        text = state.error ?: "身份码暂时不可用，请重新获取。",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        HyperSecondaryButton(
                            onClick = onRefresh,
                            enabled = !state.loading,
                            modifier = Modifier.weight(1f),
                            shape = CircleShape,
                        ) {
                            Text("重新获取")
                        }
                        Button(
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f),
                            shape = CircleShape,
                        ) {
                            Text("关闭")
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "身份码由${state.platform.label}官方生成，请勿转发或截图保存。",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun ParcelPickupDialog(
    state: ParcelPickupUi,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    onCopyCode: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val item = state.item
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp),
                shape = RoundedCornerShape(AppRadii.Sheet),
                color = colors.surface,
                tonalElevation = 3.dp,
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlatformBadge(item.platform, size = 36.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "取件码",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = item.station.ifBlank { "${item.platform.label}快递" },
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = onDismiss) {
                            MorphIcon(AppIcons.Close, contentDescription = "关闭")
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    when {
                        state.loading -> {
                            Box(
                                modifier = Modifier.height(190.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
                                    Spacer(Modifier.height(12.dp))
                                    Text(
                                        text = "正在获取取件码…",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        state.code != null -> {
                            Text(
                                text = if (state.fromCache) "列表缓存取件码" else "请向驿站出示取件条形码",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(10.dp))
                            ParcelBarcode(
                                code = IdentityCode(
                                    platform = item.platform,
                                    type = CodeType.BARCODE,
                                    content = state.code,
                                    expireAt = null,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                                description = "${item.platform.label}取件码条形码",
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = state.code,
                                style = MaterialTheme.typography.headlineMedium,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 2.sp,
                                textAlign = TextAlign.Center,
                                color = colors.onSurface,
                            )
                        }
                        else -> {
                            Box(
                                modifier = Modifier.height(150.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    MorphIcon(
                                        AppIcons.Info,
                                        contentDescription = null,
                                        size = 32.dp,
                                        tint = colors.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        text = state.notice ?: "暂时无法获取取件码，请以驿站短信或官方小程序为准。",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                    state.notice?.takeIf { it.isNotBlank() && state.code != null }?.let { notice ->
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = notice,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (state.code != null) {
                            Button(
                                onClick = { onCopyCode(state.code) },
                                modifier = Modifier.weight(1f),
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            ) {
                                MorphIcon(AppIcons.ContentCopy, contentDescription = null, size = 16.dp)
                                Spacer(Modifier.width(5.dp))
                                Text("复制取件码", maxLines = 1, softWrap = false)
                            }
                        } else {
                            HyperSecondaryButton(
                                onClick = onRefresh,
                                enabled = !state.loading,
                                modifier = Modifier.weight(1f),
                                shape = CircleShape,
                            ) {
                                Text("重新获取")
                            }
                        }
                        HyperSecondaryButton(
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f),
                            shape = CircleShape,
                        ) {
                            Text("关闭")
                        }
                    }
                    if (state.code != null && !state.loading) {
                        Spacer(Modifier.height(2.dp))
                        TextButton(onClick = onRefresh, enabled = !state.fromCache) {
                            Text(if (state.fromCache) "已显示列表缓存" else "重新向平台获取")
                        }
                    }
                }
            }
        }
    }
}
