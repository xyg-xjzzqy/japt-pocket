package com.japt.pocket.v2.feature.charging

import com.japt.pocket.v2.core.designsystem.AppCenterHudBus
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import com.japt.pocket.v2.core.designsystem.AppRadii
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.isLiquidGlass
import com.japt.pocket.v2.core.designsystem.ios3dSurfaceDepth
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.HyperInlineAction
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.hyperSpringPress
import com.japt.pocket.v2.domain.charging.ChargingOutletStatus
import com.japt.pocket.v2.domain.charging.ChargingStation
import com.japt.pocket.v2.domain.charging.OutletAvailability
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChargingScreen(
    onBack: () -> Unit,
    viewModel: ChargingViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var onlyAvailable by rememberSaveable { mutableStateOf(false) }
    var confirmStart by remember { mutableStateOf<ChargingOutletStatus?>(null) }
    var confirmStop by remember { mutableStateOf<ChargingOutletStatus?>(null) }
    var confirmLogout by remember { mutableStateOf(false) }
    var showRechargeGuide by remember { mutableStateOf(false) }

    LaunchedEffect(state.selectedStation?.id) {
        confirmStart = null
        confirmStop = null
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result.values.any { it } || context.hasChargingLocationPermission()
        if (granted) {
            viewModel.useMyLocation()
        } else {
            viewModel.onLocationPermissionDenied()
        }
    }

    val filteredStations = remember(state.stations, searchQuery, onlyAvailable) {
        val keyword = searchQuery.trim()
        state.stations.filter { station ->
            val matchesAvailability = !onlyAvailable || station.freeCount > 0
            val matchesKeyword = keyword.isBlank() ||
                station.name.contains(keyword, ignoreCase = true) ||
                station.address.orEmpty().contains(keyword, ignoreCase = true)
            matchesAvailability && matchesKeyword
        }
    }

    // 账号退出或过期时立即关闭未提交的启停确认框，避免旧账号弹窗误提交。
    LaunchedEffect(state.loggedIn) {
        if (!state.loggedIn) {
            confirmStart = null
            confirmStop = null
        }
    }

    // 从官方地图切回应用或从后台恢复时，如果列表数据已经超过 30 秒则静默补刷。
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.refreshIfStale()
        }
    }

    // 插座详情打开且应用可见期间每 15 秒更新一次占用状态与充电功率；退后台、关闭即暂停。
    LaunchedEffect(state.selectedStation?.id, lifecycleOwner) {
        if (state.selectedStation == null) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.refreshOutlets()
            while (true) {
                delay(ChargingViewModel.OUTLET_POLL_MS)
                viewModel.refreshOutlets()
            }
        }
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("闪开充电", fontWeight = FontWeight.SemiBold)
                        state.lastUpdatedAt?.let { timestamp ->
                            Text(
                                text = "附近站点更新于 ${formatClock(timestamp)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                navigationIcon = {
                    AppleGlassBackButton(onBack)
                },
                actions = {
                    IconButton(
                        onClick = viewModel::refresh,
                        enabled = !state.loading && !state.refreshing,
                    ) {
                        if (state.loading || state.refreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            MorphIcon(AppIcons.Refresh, contentDescription = "刷新附近电站")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = appScaffoldContainerColor()),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "account") {
                ChargingAccountCard(
                    state = state,
                    onLogin = viewModel::openLogin,
                    onRefreshAccount = viewModel::refreshAccount,
                    onRecharge = { showRechargeGuide = true },
                    onLogoutRequest = { confirmLogout = true },
                )
            }

            item(key = "hero") {
                ChargingHero(
                    total = state.total,
                    stationCount = state.stations.size,
                    usingMyLocation = state.usingMyLocation,
                    locating = state.locating,
                    locationMessage = state.locationMessage,
                    onLocate = {
                        if (context.hasChargingLocationPermission()) {
                            viewModel.useMyLocation()
                        } else {
                            permissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                )
                            )
                        }
                    },
                    onBackToCampus = viewModel::useCampusLocation,
                )
            }

            if (state.selectedStation == null &&
                (state.actionBusy || state.pendingAction != null ||
                    state.actionError != null || state.actionMessage != null)
            ) {
                // 弹层关闭后写操作仍在后台提交：在页面级保留进度与最终结果，避免静默丢失或误以为可以重试。
                item(key = "charging_action_banner") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(AppRadii.Container),
                        color = if (state.actionError != null) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            when {
                                state.actionBusy -> {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = if (state.startingOutletNo != null) {
                                            "正在启动充电，请稍候…"
                                        } else {
                                            "正在停止充电，请稍候…"
                                        },
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                                state.pendingAction != null -> {
                                    val pending = state.pendingAction
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (pending?.accepted == true) {
                                                "${pending.message}。请重新查询对应插座的最新状态，确认前已锁定启动和停止。"
                                            } else {
                                                "${pending?.message}。结果尚未确认，请重新查询插座状态后再操作。"
                                            },
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            HyperInlineAction(
                                                onClick = viewModel::recheckPendingAction,
                                                enabled = !state.recheckingPending,
                                                containerColor = Color.Transparent,
                                                contentColor = MaterialTheme.colorScheme.primary,
                                                textStyle = MaterialTheme.typography.labelMedium,
                                            ) {
                                                Text(if (state.recheckingPending) "查询中…" else "查询结果", maxLines = 1, softWrap = false)
                                            }
                                            if (pending != null && pending.canUnlockManually()) {
                                                HyperInlineAction(
                                                    onClick = viewModel::dismissPendingActionManually,
                                                    enabled = !state.recheckingPending,
                                                    containerColor = Color.Transparent,
                                                    contentColor = MaterialTheme.colorScheme.error,
                                                    textStyle = MaterialTheme.typography.labelMedium,
                                                ) {
                                                    Text("手动解锁", maxLines = 1, softWrap = false)
                                                }
                                            }
                                        }
                                    }
                                }
                                state.actionError != null -> {
                                    Text(
                                        text = state.actionError.orEmpty(),
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                    HyperInlineAction(
                                        onClick = viewModel::clearActionFeedback,
                                        containerColor = Color.Transparent,
                                        contentColor = MaterialTheme.colorScheme.primary,
                                        textStyle = MaterialTheme.typography.labelMedium,
                                    ) {
                                        Text("知道了", maxLines = 1, softWrap = false)
                                    }
                                }
                                else -> {
                                    Text(
                                        text = state.actionMessage.orEmpty(),
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    HyperInlineAction(
                                        onClick = viewModel::clearActionFeedback,
                                        containerColor = Color.Transparent,
                                        contentColor = MaterialTheme.colorScheme.primary,
                                        textStyle = MaterialTheme.typography.labelMedium,
                                    ) {
                                        Text("知道了", maxLines = 1, softWrap = false)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "search") {
                HyperTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("搜索站点名称或地址") },
                    leadingIcon = { MorphIcon(AppIcons.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                MorphIcon(AppIcons.Close, contentDescription = "清空搜索")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(AppRadii.Card),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboardController?.hide() }),
                )
            }

            item(key = "filters") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = onlyAvailable,
                        onClick = { onlyAvailable = !onlyAvailable },
                        label = { Text("仅看有空闲插座") },
                        leadingIcon = if (onlyAvailable) {
                            { MorphIcon(AppIcons.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null,
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                    )
                    if (searchQuery.isNotBlank() || onlyAvailable) {
                        Text(
                            text = "筛选出 ${filteredStations.size} 个",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (state.error != null && state.stations.isNotEmpty() && !state.loadingMoreFailed) {
                item(key = "inline_error") {
                    InlineError(
                        message = state.error.orEmpty(),
                        retryText = "重试",
                        onRetry = viewModel::refresh,
                    )
                }
            }

            when {
                state.loading && state.stations.isEmpty() -> {
                    item(key = "loading") {
                        Column(
                            modifier = Modifier.fillMaxWidth().height(260.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(14.dp))
                            Text(
                                text = "正在寻找附近电站…",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }

                state.error != null && state.stations.isEmpty() -> {
                    item(key = "full_error") {
                        FullState(
                            title = "附近电站暂时加载失败",
                            message = state.error.orEmpty(),
                            actionText = "重新加载",
                            onAction = viewModel::refresh,
                            iconIsWarning = true,
                        )
                    }
                }

                state.stations.isEmpty() -> {
                    item(key = "empty") {
                        FullState(
                            title = "附近暂时没有找到电站",
                            message = if (state.usingMyLocation) {
                                "可以回到吉职校园附近，或稍后再试。"
                            } else {
                                "校园周边暂时没有可展示的闪开电站，可点右上角稍后重试。"
                            },
                            actionText = if (state.usingMyLocation) "查看校园附近" else "重新加载",
                            onAction = if (state.usingMyLocation) viewModel::useCampusLocation else viewModel::refresh,
                        )
                    }
                }

                filteredStations.isEmpty() -> {
                    item(key = "filtered_empty") {
                        FullState(
                            title = "没有符合条件的电站",
                            message = "换一个关键词，或取消“仅看有空闲插座”试试。",
                            actionText = "清除筛选",
                            onAction = {
                                searchQuery = ""
                                onlyAvailable = false
                            },
                        )
                    }
                }

                else -> {
                    items(filteredStations, key = { it.id }) { station ->
                        StationCard(
                            station = station,
                            onClick = { viewModel.openStation(station) },
                            modifier = Modifier.animateItem(),
                        )
                    }

                    item(key = "footer") {
                        when {
                            state.loadingMore -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "正在加载更多电站…",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }

                            state.loadingMoreFailed -> {
                                InlineError(
                                    message = state.error ?: "加载更多失败",
                                    retryText = "重试加载",
                                    onRetry = viewModel::loadMore,
                                )
                            }

                            state.canLoadMore -> {
                                TextButton(
                                    onClick = viewModel::loadMore,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("加载更多电站（已显示 ${state.stations.size} / ${state.total}）")
                                }
                            }

                            else -> {
                                Text(
                                    text = "已显示全部 ${state.stations.size} 个站点",
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }
            }

            item(key = "notice") {
                Text(
                    text = "状态以现场设备为准 · 充值请前往闪开小程序",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                )
            }
        }
    }

    state.selectedStation?.let { station ->
        ModalBottomSheet(
            onDismissRequest = viewModel::closeStation,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            StationOutletSheet(
                station = station,
                outlets = state.outlets,
                loading = state.outletsLoading,
                refreshing = state.outletsRefreshing,
                error = state.outletsError,
                updatedAt = state.outletsUpdatedAt,
                loggedIn = state.loggedIn,
                accountMobile = state.accountMobile,
                startingOutletNo = state.startingOutletNo,
                stoppingRecordId = state.stoppingRecordId,
                actionMessage = state.actionMessage,
                actionError = state.actionError,
                actionLocked = state.actionLocked,
                pendingAction = state.pendingAction,
                recheckingPending = state.recheckingPending,
                onRefresh = viewModel::refreshOutlets,
                onRecheckPending = viewModel::recheckPendingAction,
                onUnlockPending = viewModel::dismissPendingActionManually,
                onNavigate = { openStationInMap(context, station) },
                onLogin = viewModel::openLogin,
                onStart = { confirmStart = it },
                onStop = { confirmStop = it },
                onDismissActionFeedback = viewModel::clearActionFeedback,
            )
        }
    }

    state.login.takeIf { it.visible }?.let { login ->
        ChargingLoginDialog(
            login = login,
            mobileHint = state.accountMobile,
            onDismiss = viewModel::dismissLogin,
            onRefreshCaptcha = viewModel::refreshCaptcha,
            onVerifySlider = viewModel::verifySlider,
            onRequestSms = viewModel::requestSmsCode,
            onLogin = viewModel::loginWithSms,
        )
    }

    confirmStart?.let { outlet ->
        val feeLine = outlet.billingFeeText?.takeIf { it.isNotBlank() }?.let { "\n资费：$it" }.orEmpty()
        val balLine = state.accountBalanceYuan?.let { "\n余额：¥${formatMoney(it)}" }.orEmpty()
        ChargingConfirmDialog(
            title = "启动充电？",
            message = "插座：${outlet.name.ifBlank { "插座 ${outlet.serialNo}" }}$feeLine$balLine\n\n确认后将发送启动指令并开始计费，请先插好充电器。",
            confirmText = "确认启动",
            busy = state.actionLocked,
            onConfirm = {
                if (!state.actionLocked) {
                    confirmStart = null
                    viewModel.confirmStartCharging(outlet.outletNo)
                }
            },
            onDismiss = { confirmStart = null },
        )
    }

    confirmStop?.let { outlet ->
        ChargingConfirmDialog(
            title = "停止充电？",
            message = "插座：${outlet.name.ifBlank { "插座 ${outlet.serialNo}" }}\n\n确认后将结束充电，请待断电后再拔插头。",
            confirmText = "确认停止",
            busy = state.actionLocked,
            destructive = true,
            onConfirm = {
                if (!state.actionLocked) {
                    confirmStop = null
                    viewModel.confirmStopCharging(outlet.outletNo)
                }
            },
            onDismiss = { confirmStop = null },
        )
    }

    if (confirmLogout) {
        ChargingConfirmDialog(
            title = "退出闪开账号？",
            message = "将清除本机闪开登录信息，不影响其他账号。",
            confirmText = "退出登录",
            busy = false,
            destructive = true,
            onConfirm = {
                confirmLogout = false
                viewModel.logout()
            },
            onDismiss = { confirmLogout = false },
        )
    }

    if (showRechargeGuide) {
        ChargingRechargeDialog(
            onOpenWeChat = {
                if (openWeChatForOfficialRecharge(context)) {
                    showRechargeGuide = false
                    viewModel.onRechargeOpened()
                }
            },
            onCopyName = { copyOfficialChargingMiniProgramName(context) },
            onDismiss = { showRechargeGuide = false },
        )
    }
}

@Composable
private fun ChargingHero(
    total: Int,
    stationCount: Int,
    usingMyLocation: Boolean,
    locating: Boolean,
    locationMessage: String?,
    onLocate: () -> Unit,
    onBackToCampus: () -> Unit,
) {
    val heroShape = RoundedCornerShape(AppRadii.Modal)
    val stageBg = if (total > 0) Color(0xFF0071E3) else Color(0xFF1D1D1F)
    Surface(
        shape = heroShape,
        color = stageBg,
        contentColor = Color.White,
        shadowElevation = 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .ios3dSurfaceDepth(shape = heroShape, elevation = 4.dp),
    ) {
        Box(
            modifier = Modifier.padding(20.dp),
        ) {
            MorphIcon(
                icon = AppIcons.Bolt,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.09f),
                modifier = Modifier
                    .size(136.dp)
                    .align(Alignment.TopEnd)
                    .offset(x = 28.dp, y = (-20).dp),
            )
            Column(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.16f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MorphIcon(
                            AppIcons.Bolt,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "闪开充电 · 附近电站",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "校园满电，出行更轻",
                    color = Color.White,
                    fontSize = 24.sp,
                    lineHeight = 30.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    text = if (total > 0) {
                        "附近 $total 个站点 · 已展示 $stationCount 个，点开查看实时空位"
                    } else {
                        "查看附近闪开电站与实时空闲插座"
                    },
                    color = Color.White.copy(alpha = 0.88f),
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(16.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        onClick = onLocate,
                        enabled = !locating,
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.18f),
                        tonalElevation = 0.dp,
                        shadowElevation = 0.dp,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (locating) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
                                    color = Color.White,
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                MorphIcon(
                                    AppIcons.LocationOn,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = when {
                                    locating -> "正在定位…"
                                    usingMyLocation -> "重新定位"
                                    else -> "使用我的定位"
                                },
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                    if (usingMyLocation) {
                        Surface(
                            onClick = onBackToCampus,
                            shape = CircleShape,
                            color = Color.White.copy(alpha = 0.12f),
                        ) {
                            Text(
                                text = "回到校园附近",
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
                if (!locationMessage.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(AppRadii.Control),
                        color = Color.Black.copy(alpha = 0.16f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = locationMessage,
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StationCard(
    station: ChargingStation,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasFree = station.freeCount > 0
    val dark = isSystemInDarkTheme()
    val cardInteraction = remember { MutableInteractionSource() }
    PrecisionSurface(
        onClick = onClick,
        shape = RoundedCornerShape(AppRadii.Modal),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        interactionSource = cardInteraction,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(42.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MorphIcon(
                            AppIcons.Bolt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = station.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = station.address?.takeIf { it.isNotBlank() } ?: "点击查看实时插座状态",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Surface(
                    shape = CircleShape,
                    color = if (hasFree) {
                        if (dark) Color(0xFF14532D) else Color(0xFFDCFCE7)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (hasFree) {
                                        if (dark) Color(0xFF86EFAC) else Color(0xFF16A34A)
                                    } else {
                                        MaterialTheme.colorScheme.outline
                                    }
                                ),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = if (hasFree) "空闲 ${station.freeCount}" else "暂无空位",
                            color = if (hasFree) {
                                if (dark) Color(0xFFBBF7D0) else Color(0xFF166534)
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                station.distanceMeters?.let { distance ->
                    MorphIcon(
                        AppIcons.LocationOn,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = formatDistance(distance),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(12.dp))
                }
                Text(
                    text = if (hasFree) "点击查看插座功率与空位" else "点击查看插座充电进度",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                MorphIcon(
                    AppIcons.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun InlineError(
    message: String,
    retryText: String,
    onRetry: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(AppRadii.Card),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MorphIcon(
                AppIcons.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRetry) {
                Text(retryText)
            }
        }
    }
}

@Composable
private fun FullState(
    title: String,
    message: String,
    actionText: String,
    onAction: () -> Unit,
    iconIsWarning: Boolean = false,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 52.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.size(64.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                MorphIcon(
                    icon = if (iconIsWarning) AppIcons.Warning else AppIcons.Bolt,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onAction, shape = RoundedCornerShape(AppRadii.Nested)) {
            Text(actionText)
        }
    }
}

@Composable
private fun StationOutletSheet(
    station: ChargingStation,
    outlets: List<ChargingOutletStatus>,
    loading: Boolean,
    refreshing: Boolean,
    error: String?,
    updatedAt: Long?,
    loggedIn: Boolean,
    accountMobile: String?,
    startingOutletNo: String?,
    stoppingRecordId: Long?,
    actionMessage: String?,
    actionError: String?,
    actionLocked: Boolean,
    pendingAction: PendingChargingAction?,
    recheckingPending: Boolean,
    onRefresh: () -> Unit,
    onRecheckPending: () -> Unit,
    onUnlockPending: () -> Unit,
    onNavigate: () -> Unit,
    onLogin: () -> Unit,
    onStart: (ChargingOutletStatus) -> Unit,
    onStop: (ChargingOutletStatus) -> Unit,
    onDismissActionFeedback: () -> Unit,
) {
    val availableCount = outlets.count { it.availability == OutletAvailability.AVAILABLE }
    val occupiedCount = outlets.count { it.availability == OutletAvailability.OCCUPIED }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = station.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                if (!station.address.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = station.address,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Surface(
                onClick = onRefresh,
                enabled = !loading && !refreshing,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (loading || refreshing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        MorphIcon(
                            AppIcons.Refresh,
                            contentDescription = "刷新插座状态",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onNavigate,
                shape = RoundedCornerShape(AppRadii.Nested),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                MorphIcon(AppIcons.Explore, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("地图导航")
            }
            Column(modifier = Modifier.weight(1f)) {
                if (!loading && outlets.isNotEmpty()) {
                    Text(
                        text = "空闲 $availableCount · 充电中 $occupiedCount",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (updatedAt != null) {
                    Text(
                        text = "刚刚更新 ${formatClock(updatedAt)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (loggedIn) {
                "当前账号 ${maskChargingMobile(accountMobile)}"
            } else {
                "登录后可直接在下方启动或停止充电"
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (error != null && outlets.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            InlineError(message = error, retryText = "重试", onRetry = onRefresh)
        }
        if (!actionError.isNullOrBlank()) {
            Spacer(Modifier.height(10.dp))
            InlineError(message = actionError, retryText = "知道了", onRetry = onDismissActionFeedback)
        }
        if (!actionMessage.isNullOrBlank()) {
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(AppRadii.Container),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MorphIcon(
                        AppIcons.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = actionMessage,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismissActionFeedback) { Text("知道了") }
                }
            }
        }
        if (pendingAction != null) {
            // pendingAction 与 actionLocked 同时存在时展示结果待确认，写按钮在下方保持禁用。
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(AppRadii.Container),
                color = MaterialTheme.colorScheme.tertiaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Text(
                        text = if (pendingAction.accepted) {
                            "${pendingAction.message}。等待官方插座状态确认；确认前不会再次启动或停止。"
                        } else {
                            "${pendingAction.message}。结果待确认，请刷新官方插座状态后再操作。"
                        },
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = onRecheckPending, enabled = !recheckingPending) {
                            Text(if (recheckingPending) "查询中…" else "查询结果")
                        }
                        if (pendingAction.canUnlockManually()) {
                            TextButton(onClick = onUnlockPending, enabled = !recheckingPending) {
                                Text("手动解锁", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        when {
            loading && outlets.isEmpty() -> {
                Column(
                    modifier = Modifier.fillMaxWidth().height(220.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "正在读取每个插座的实时状态…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            error != null && outlets.isEmpty() -> {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "插座状态读取失败",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = onRefresh, shape = RoundedCornerShape(AppRadii.Nested)) {
                        Text("重新查询")
                    }
                }
            }

            outlets.isEmpty() -> {
                Text(
                    text = "暂未查到该站点的插座信息，可稍后刷新。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    textAlign = TextAlign.Center,
                )
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 410.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(outlets, key = { it.outletNo }) { outlet ->
                        OutletStatusRow(
                            outlet = outlet,
                            loggedIn = loggedIn,
                            actionLocked = actionLocked,
                            starting = startingOutletNo == outlet.outletNo,
                            stopping = outlet.recordId != null && stoppingRecordId == outlet.recordId,
                            onLogin = onLogin,
                            onStart = { onStart(outlet) },
                            onStop = { onStop(outlet) },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = "实时数据仅供参考 · 充值请前往闪开微信小程序",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun OutletStatusRow(
    outlet: ChargingOutletStatus,
    loggedIn: Boolean,
    actionLocked: Boolean,
    starting: Boolean,
    stopping: Boolean,
    onLogin: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val dark = isSystemInDarkTheme()
    val (container, content, label) = when (outlet.availability) {
        OutletAvailability.AVAILABLE -> Triple(
            if (dark) Color(0xFF14532D) else Color(0xFFDCFCE7),
            if (dark) Color(0xFFBBF7D0) else Color(0xFF166534),
            "空闲",
        )

        OutletAvailability.OCCUPIED -> Triple(
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
            "充电中",
        )

        OutletAvailability.UNKNOWN -> Triple(
            MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurfaceVariant,
            "状态未知",
        )
    }
    PrecisionSurface(
        shape = RoundedCornerShape(AppRadii.Container),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = CircleShape,
                    color = content.copy(alpha = 0.12f),
                    modifier = Modifier.size(36.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MorphIcon(
                            AppIcons.Bolt,
                            contentDescription = null,
                            tint = content,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = outlet.name.ifBlank { "插座 ${outlet.serialNo}" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (outlet.hardwareOnline == false) {
                        Text(
                            text = "设备可能离线，状态仅供参考",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                if (outlet.availability == OutletAvailability.AVAILABLE) {
                    HyperInlineAction(
                        onClick = { if (loggedIn) onStart() else onLogin() },
                        enabled = !actionLocked,
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
                        textStyle = MaterialTheme.typography.labelMedium,
                    ) {
                        if (starting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("启动中…", maxLines = 1, softWrap = false)
                        } else {
                            MorphIcon(AppIcons.Bolt, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (loggedIn) "启动充电" else "登录充电",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                } else {
                    Surface(shape = CircleShape, color = container) {
                        Text(
                            text = label,
                            color = content,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }
            if (outlet.availability == OutletAvailability.OCCUPIED) {
                val details = buildList {
                    outlet.usedMinutes?.let { add("已充 $it 分钟") }
                    outlet.usedFeeYuan?.let { add("已产生电费 ¥${formatMoney(it)}") }
                    outlet.powerText?.takeIf { it.isNotBlank() }?.let { add(it) }
                    outlet.billingFeeText?.takeIf { it.isNotBlank() }?.let { add(it) }
                }
                if (details.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = details.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                outlet.chargingBeginTime?.takeIf { it.isNotBlank() }?.let { begin ->
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "开始充电 $begin",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (loggedIn && outlet.availability == OutletAvailability.OCCUPIED && outlet.isCurrentUserCharging) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "这项充电订单属于当前闪开账号",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(6.dp))
                HyperSecondaryButton(
                    onClick = onStop,
                    enabled = !actionLocked && outlet.recordId != null,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(AppRadii.Nested),
                    contentColor = MaterialTheme.colorScheme.error,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    if (stopping) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.width(7.dp))
                        Text("正在提交停止指令…")
                    } else {
                        Text(if (outlet.recordId != null) "停止充电" else "未找到订单编号，请刷新后再试")
                    }
                }
            }
        }
    }
}

private fun Context.hasChargingLocationPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

private fun formatClock(timestamp: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timestamp))

private fun formatDistance(meters: Int): String =
    if (meters < 1000) "$meters m" else String.format(Locale.CHINA, "%.1f km", meters / 1000.0)

private fun formatMoney(value: Double): String =
    String.format(Locale.CHINA, "%.2f", value)

private fun openStationInMap(context: Context, station: ChargingStation) {
    val point = station.locationWgs84
    val uri = if (point != null) {
        // geo: 是 opaque URI；不能用 Uri.fromParts（会把逗号和问号一起编码，导致地图无法解析坐标）。
        val coordinates = String.format(
            Locale.US,
            "%.6f,%.6f",
            point.latitude,
            point.longitude,
        )
        Uri.parse("geo:$coordinates?q=$coordinates(${Uri.encode(station.name)})")
    } else {
        Uri.parse("geo:0,0?q=${Uri.encode(station.name)}")
    }
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        val fallback = Uri.parse("https://uri.amap.com/search?keyword=${Uri.encode("吉安 ${station.name}")}")
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, fallback).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            AppCenterHudBus.show("没有找到可用的地图应用")
        }
    }
}
