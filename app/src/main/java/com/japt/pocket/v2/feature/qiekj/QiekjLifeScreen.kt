package com.japt.pocket.v2.feature.qiekj

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.recharge.CampusRechargeLauncher
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.ExpressiveSectionHeader
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.LivePulseDot
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.rememberCopyMorphTrigger
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.qiekj.QiekjAccountInfo
import com.japt.pocket.v2.data.qiekj.QiekjActiveRun
import com.japt.pocket.v2.data.qiekj.QiekjCachedSnapshot
import com.japt.pocket.v2.data.qiekj.QiekjCategory
import com.japt.pocket.v2.data.qiekj.QiekjDevice
import com.japt.pocket.v2.data.qiekj.QiekjOrderItem
import com.japt.pocket.v2.data.qiekj.QiekjRepository
import com.japt.pocket.v2.data.qiekj.QiekjSigner
import com.japt.pocket.v2.data.qiekj.QiekjSkuOption
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class QiekjUiState(
    val loggedIn: Boolean = false,
    val snapshot: QiekjCachedSnapshot = QiekjCachedSnapshot(),
    val loading: Boolean = false,
    val busy: Boolean = false,
    val activeRun: QiekjActiveRun? = null,
    val pendingPayOrderNo: String? = null,
    val inspectingDevice: QiekjDevice? = null,
    val inspectingSkus: List<QiekjSkuOption> = emptyList(),
    val error: String? = null,
    val message: String? = null,
)

private data class QiekjVolatile(
    val loading: Boolean = false,
    val busy: Boolean = false,
    val activeRun: QiekjActiveRun? = null,
    val pendingPayOrderNo: String? = null,
    val inspectingDevice: QiekjDevice? = null,
    val inspectingSkus: List<QiekjSkuOption> = emptyList(),
    val error: String? = null,
    val message: String? = null,
)

@HiltViewModel
class QiekjLifeViewModel @Inject constructor(
    private val repo: QiekjRepository,
) : ViewModel() {

    private val volatile = MutableStateFlow(QiekjVolatile())

    val state: StateFlow<QiekjUiState> = combine(
        repo.loggedIn,
        repo.observeSnapshot(),
        volatile,
    ) { loggedIn, snapshot, v ->
        QiekjUiState(
            loggedIn = loggedIn,
            snapshot = snapshot,
            loading = v.loading,
            busy = v.busy,
            activeRun = v.activeRun,
            pendingPayOrderNo = v.pendingPayOrderNo,
            inspectingDevice = v.inspectingDevice,
            inspectingSkus = v.inspectingSkus,
            error = v.error,
            message = v.message,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = QiekjUiState(),
    )

    init {
        viewModelScope.launch {
            delay(220L)
            if (repo.loggedIn.value) refresh()
        }
    }

    fun consumeMessage() = volatile.update { it.copy(message = null) }
    fun clearPendingPayOrder() = volatile.update { it.copy(pendingPayOrderNo = null) }
    fun dismissSkuPicker() = volatile.update { it.copy(inspectingDevice = null, inspectingSkus = emptyList()) }
    fun currentToken(): String? = repo.currentToken()

    fun notifyMessage(msg: String) = volatile.update { it.copy(message = msg) }

    fun sendSms(phone: String, onSent: () -> Unit) {
        if (volatile.value.busy) return
        viewModelScope.launch {
            volatile.update { it.copy(busy = true, error = null) }
            try {
                repo.sendSmsCode(phone)
                volatile.update { it.copy(busy = false, message = "胖乖验证码已发送，请查收短信") }
                onSent()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(busy = false, error = e.toUserMessage()) }
            }
        }
    }

    fun loginSms(phone: String, code: String) {
        if (volatile.value.busy) return
        viewModelScope.launch {
            volatile.update { it.copy(busy = true, error = null) }
            try {
                repo.loginWithSms(phone, code)
                volatile.update { it.copy(busy = false, message = "已登录胖乖生活，正在同步账号与设备") }
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(busy = false, error = e.toUserMessage()) }
            }
        }
    }

    fun importToken(raw: String) {
        val parsed = QiekjSigner.parseScanInput(raw)
        val clean = (parsed.loginToken ?: raw).trim()
        if (clean.length < 8) {
            volatile.update { it.copy(error = "请输入有效的胖乖登录 Token 或扫描迁移二维码") }
            return
        }
        repo.saveToken(clean)
        volatile.update { it.copy(error = null, message = "已导入登录 Token，正在同步账号数据") }
        refresh()
    }

    fun logout() {
        repo.logout()
        volatile.update {
            QiekjVolatile(message = "已退出胖乖生活账号")
        }
    }

    fun refresh() {
        if (!repo.loggedIn.value) return
        viewModelScope.launch {
            volatile.update { it.copy(loading = true, error = null) }
            try {
                repo.refreshDashboard()
                volatile.update { it.copy(loading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(loading = false, error = e.toUserMessage()) }
            }
        }
    }

    fun dailySignIn() {
        if (volatile.value.busy) return
        viewModelScope.launch {
            volatile.update { it.copy(busy = true, error = null) }
            try {
                val msg = repo.doDailySignIn()
                volatile.update { it.copy(busy = false, message = msg) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(busy = false, error = e.toUserMessage()) }
            }
        }
    }

    fun scanAndAdd(raw: String) {
        val parsed = QiekjSigner.parseScanInput(raw)
        if (!parsed.loginToken.isNullOrBlank()) {
            importToken(raw)
            return
        }
        if (!repo.loggedIn.value) {
            volatile.update { it.copy(error = "请先登录胖乖账号或导入 Token 后再扫码添加设备") }
            return
        }
        viewModelScope.launch {
            volatile.update { it.copy(busy = true, error = null) }
            try {
                val dev = repo.scanAndAddDevice(raw)
                volatile.update { it.copy(busy = false, message = "已收藏设备：${dev.goodsName}") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(busy = false, error = e.toUserMessage()) }
            }
        }
    }

    fun removeDevice(goodsId: String) {
        viewModelScope.launch {
            repo.removeDevice(goodsId)
            volatile.update { it.copy(message = "已从常用列表移除该设备") }
        }
    }

    fun openDeviceControl(device: QiekjDevice) {
        viewModelScope.launch {
            volatile.update { it.copy(busy = true, error = null) }
            try {
                val (enriched, skus) = repo.inspectDevice(device)
                if (skus.isEmpty()) {
                    volatile.update { it.copy(busy = false, error = "未获取到该设备可用套餐，请确认设备在线") }
                } else {
                    volatile.update {
                        it.copy(
                            busy = false,
                            inspectingDevice = enriched,
                            inspectingSkus = skus,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(busy = false, error = e.toUserMessage()) }
            }
        }
    }

    fun startDevice(device: QiekjDevice, sku: QiekjSkuOption) {
        viewModelScope.launch {
            volatile.update { it.copy(busy = true, error = null, inspectingDevice = null, inspectingSkus = emptyList()) }
            try {
                if (device.category.isPrepay) {
                    val outcome = repo.startPrepayDevice(device, sku)
                    if (outcome.paidAndStarted) {
                        volatile.update {
                            it.copy(
                                busy = false,
                                pendingPayOrderNo = null,
                                message = "已扣款并启动 ${device.goodsName}（订单 ${outcome.orderNo}）",
                            )
                        }
                        refresh()
                    } else {
                        volatile.update {
                            it.copy(
                                busy = false,
                                pendingPayOrderNo = outcome.orderNo,
                                message = "余额不足以自动扣款，请点击下方按钮用支付宝直付该订单",
                            )
                        }
                    }
                } else {
                    val run = repo.startWaterOrShower(device, sku)
                    volatile.update {
                        it.copy(
                            busy = false,
                            activeRun = run,
                            message = "已解锁 ${device.goodsName}，用完后请及时点击结束出水",
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(busy = false, error = e.toUserMessage()) }
            }
        }
    }

    fun stopActiveWaterOrShower() {
        if (volatile.value.busy) return
        val run = volatile.value.activeRun ?: return
        viewModelScope.launch {
            volatile.update { it.copy(busy = true, error = null) }
            try {
                repo.stopWaterOrShower(run)
                volatile.update {
                    it.copy(
                        busy = false,
                        activeRun = null,
                        message = "已发送结束出水指令，账单即将同步",
                    )
                }
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(busy = false, error = e.toUserMessage()) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QiekjLifeScreen(
    scannedRaw: String?,
    onConsumeScan: () -> Unit,
    onOpenScan: () -> Unit,
    onBack: () -> Unit,
    viewModel: QiekjLifeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var pendingRechargeRefresh by remember { mutableStateOf(false) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    var showActiveExitDialog by remember { mutableStateOf(false) }

    fun attemptBack() {
        if (state.activeRun != null) showActiveExitDialog = true else onBack()
    }

    BackHandler(enabled = state.activeRun != null) {
        showActiveExitDialog = true
    }

    LifecycleResumeEffect(pendingRechargeRefresh) {
        if (pendingRechargeRefresh) {
            pendingRechargeRefresh = false
            viewModel.clearPendingPayOrder()
            viewModel.refresh()
        }
        onPauseOrDispose { }
    }

    LaunchedEffect(state.message) {
        val m = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        viewModel.consumeMessage()
    }

    LaunchedEffect(scannedRaw) {
        if (!scannedRaw.isNullOrBlank()) {
            viewModel.scanAndAdd(scannedRaw)
            onConsumeScan()
        }
    }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text("退出胖乖生活账号？") },
            text = { Text("将清除本地保存的胖乖登录状态，下次使用需要重新登录。") },
            confirmButton = {
                Button(
                    onClick = {
                        showLogoutDialog = false
                        viewModel.logout()
                    },
                ) {
                    Text("确认退出")
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) { Text("取消") }
            },
        )
    }

    if (showActiveExitDialog) {
        AlertDialog(
            onDismissRequest = { showActiveExitDialog = false },
            title = { Text("当前设备正在运行中") },
            text = { Text("直接离开页面可能会丢失当前设备的结束出水控制按钮，建议先结束设备再返回。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showActiveExitDialog = false
                        onBack()
                    },
                ) {
                    Text("仍要离开")
                }
            },
            dismissButton = {
                Button(onClick = { showActiveExitDialog = false }) { Text("留在此页") }
            },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("胖乖生活") },
                navigationIcon = {
                    IconButton(onClick = ::attemptBack) {
                        MorphIcon(AppIcons.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (state.loggedIn) {
                        IconButton(onClick = onOpenScan) {
                            MorphIcon(AppIcons.QrCodeScanner, contentDescription = "扫码添加设备", size = 20.dp)
                        }
                        TextButton(onClick = { showLogoutDialog = true }) { Text("退出") }
                    }
                },
            )
        },
    ) { padding ->
        HyperPullToRefreshBox(
            loading = state.loading,
            onRefresh = viewModel::refresh,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                state.error?.takeIf { it.isNotBlank() }?.let { errMsg ->
                    item(key = "err") {
                        ErrorStateCard(
                            title = "胖乖生活提示",
                            message = errMsg,
                        )
                    }
                }

                if (!state.loggedIn) {
                    item(key = "login") {
                        QiekjLoginCard(
                            busy = state.busy,
                            onSendSms = viewModel::sendSms,
                            onLoginSms = viewModel::loginSms,
                            onImportToken = viewModel::importToken,
                            onOpenScan = onOpenScan,
                        )
                    }
                } else {
                    state.activeRun?.let { active ->
                        item(key = "active_run") {
                            QiekjActiveRunCard(
                                run = active,
                                busy = state.busy,
                                onStop = viewModel::stopActiveWaterOrShower,
                            )
                        }
                    }

                    state.pendingPayOrderNo?.let { orderNo ->
                        item(key = "pending_order_pay") {
                            BentoCard(
                                modifier = Modifier.fillMaxWidth(),
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ) {
                                Text("订单待支付", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "订单号 $orderNo 已创建，可一键直达胖乖支付宝小程序完成付款并启动设备。",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Spacer(Modifier.height(10.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = {
                                            val res = CampusRechargeLauncher.launchQiekjRecharge(context, orderNo = orderNo)
                                            if (res.launched) pendingRechargeRefresh = true
                                            viewModel.notifyMessage(res.message)
                                        },
                                    ) {
                                        MorphIcon(AppIcons.AddCard, contentDescription = null, size = 16.dp)
                                        Spacer(Modifier.width(5.dp))
                                        Text("支付宝直付该订单")
                                    }
                                    TextButton(onClick = viewModel::clearPendingPayOrder) { Text("忽略") }
                                }
                            }
                        }
                    }

                    item(key = "account") {
                        QiekjAccountCard(
                            account = state.snapshot.account,
                            busy = state.busy,
                            onSignIn = viewModel::dailySignIn,
                            onRecharge = {
                                val res = CampusRechargeLauncher.launchQiekjRecharge(context)
                                if (res.launched) pendingRechargeRefresh = true
                                viewModel.notifyMessage(res.message)
                            },
                            onCopyToken = {
                                val tk = viewModel.currentToken()
                                if (!tk.isNullOrBlank()) {
                                    val cm = context.getSystemService(ClipboardManager::class.java)
                                    cm?.setPrimaryClip(ClipData.newPlainText("qiekj_token", "qiekj-login:1|$tk"))
                                    viewModel.notifyMessage("已复制胖乖登录迁移码，可在其他设备导入")
                                }
                            },
                        )
                    }

                    item(key = "dev_hdr") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(modifier = Modifier.weight(1f)) {
                                ExpressiveSectionHeader(title = "常用与最近设备（${state.snapshot.devices.size}）")
                            }
                            TextButton(onClick = onOpenScan) {
                                MorphIcon(AppIcons.QrCodeScanner, contentDescription = null, size = 16.dp)
                                Spacer(Modifier.width(4.dp))
                                Text("扫码添加")
                            }
                        }
                    }

                    if (state.snapshot.devices.isEmpty()) {
                        item(key = "no_dev") {
                            EmptyStateCard(
                                icon = AppIcons.LocalLaundry,
                                title = "还没有收藏胖乖设备",
                                message = "扫描饮水机、淋浴、洗衣机或吹风机上的胖乖二维码，或手动输入 SN 即可收藏并一键启停。",
                                actionLabel = "扫码添加设备",
                                onAction = onOpenScan,
                            )
                        }
                    } else {
                        items(state.snapshot.devices, key = { it.goodsId }) { dev ->
                            QiekjDeviceCard(
                                device = dev,
                                busy = state.busy,
                                isRunning = state.activeRun?.device?.goodsId == dev.goodsId,
                                onControl = { viewModel.openDeviceControl(dev) },
                                onRemove = { viewModel.removeDevice(dev.goodsId) },
                            )
                        }
                    }

                    if (state.snapshot.orders.isNotEmpty()) {
                        item(key = "ord_hdr") {
                            ExpressiveSectionHeader(title = "最近云端订单（${state.snapshot.orders.size}）")
                        }
                        item(key = "ord_list") {
                            QiekjOrdersCard(orders = state.snapshot.orders.take(15))
                        }
                    }
                }
            }
        }
    }

    // 套餐选择与启停确认 Sheet
    state.inspectingDevice?.let { dev ->
        ModalBottomSheet(onDismissRequest = viewModel::dismissSkuPicker) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(dev.goodsName, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    StatusPill(
                        text = dev.category.labelZh,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                if (dev.locationLabel.isNotBlank()) {
                    Text(dev.locationLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    text = if (dev.category.isPrepay) {
                        "预付费设备：点击档位后自动创建订单并尝试使用小票/账户余额支付启动。"
                    } else {
                        "后付费解锁：点击档位立即出水/淋浴，使用结束后请点击顶部「结束出水」。"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                state.inspectingSkus.forEach { sku ->
                    Surface(
                        onClick = { if (!state.busy) viewModel.startDevice(dev, sku) },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(sku.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                if (sku.durationLabel.isNotBlank()) {
                                    Text(
                                        text = sku.durationLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Text(
                                text = "¥${sku.priceYuan}",
                                style = MaterialTheme.typography.titleMedium.tabular(),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(10.dp))
                            StatusPill(
                                text = if (dev.category.isPrepay) "支付启动" else "立即解锁",
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun QiekjLoginCard(
    busy: Boolean,
    onSendSms: (String, () -> Unit) -> Unit,
    onLoginSms: (String, String) -> Unit,
    onImportToken: (String) -> Unit,
    onOpenScan: () -> Unit,
) {
    var useTokenMode by remember { mutableStateOf(false) }
    var phone by remember { mutableStateOf("") }
    var smsCode by remember { mutableStateOf("") }
    var tokenInput by remember { mutableStateOf("") }
    var cooldown by remember { mutableIntStateOf(0) }

    LaunchedEffect(cooldown) {
        if (cooldown > 0) {
            delay(1_000L)
            cooldown -= 1
        }
    }

    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Text("登录胖乖生活", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            text = "登录后可扫码启停饮水、淋浴、洗衣和吹风设备，并查看账单与签到。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !useTokenMode,
                onClick = { useTokenMode = false },
                label = { Text("短信验证码登录") },
            )
            FilterChip(
                selected = useTokenMode,
                onClick = { useTokenMode = true },
                label = { Text("导入 Token") },
            )
        }
        Spacer(Modifier.height(12.dp))

        if (!useTokenMode) {
            OutlinedTextField(
                value = phone,
                onValueChange = { phone = it.filter(Char::isDigit).take(11) },
                label = { Text("11 位手机号") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = smsCode,
                    onValueChange = { smsCode = it.filter(Char::isDigit).take(6) },
                    label = { Text("短信验证码") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { onSendSms(phone) { cooldown = 60 } },
                    enabled = !busy && cooldown == 0 && phone.length == 11,
                ) {
                    Text(if (cooldown > 0) "${cooldown}s" else "获取验证码")
                }
            }
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = { onLoginSms(phone, smsCode) },
                enabled = !busy && phone.length == 11 && smsCode.length >= 4,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(8.dp))
                    Text("正在登录…")
                } else {
                    Text("登录胖乖生活")
                }
            }
        } else {
            OutlinedTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = { Text("Token 或迁移码（qiekj-login:1|...）") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = onOpenScan,
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    MorphIcon(AppIcons.QrCodeScanner, contentDescription = null, size = 16.dp)
                    Spacer(Modifier.width(4.dp))
                    Text("扫登录码")
                }
                Button(
                    onClick = { onImportToken(tokenInput) },
                    enabled = !busy && tokenInput.trim().length >= 8,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("保存并同步")
                }
            }
        }
    }
}

@Composable
private fun QiekjActiveRunCard(
    run: QiekjActiveRun,
    busy: Boolean,
    onStop: () -> Unit,
) {
    var elapsedSec by remember(run.startedAtMillis) {
        mutableLongStateOf(((System.currentTimeMillis() - run.startedAtMillis) / 1000L).coerceAtLeast(0L))
    }
    LaunchedEffect(run.startedAtMillis) {
        while (true) {
            delay(1_000L)
            elapsedSec = ((System.currentTimeMillis() - run.startedAtMillis) / 1000L).coerceAtLeast(0L)
        }
    }
    val mm = elapsedSec / 60L
    val ss = elapsedSec % 60L

    BentoCard(
        modifier = Modifier.fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LivePulseDot(color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(run.device.goodsName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = "${run.device.category.labelZh}已解锁 · 计费运行中",
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            Text(
                text = "%02d:%02d".format(mm, ss),
                style = MaterialTheme.typography.headlineSmall.tabular(),
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.height(14.dp))
        Button(
            onClick = onStop,
            enabled = !busy,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onError)
                Spacer(Modifier.width(8.dp))
                Text("正在结束…")
            } else {
                Text("结束出水")
            }
        }
    }
}

@Composable
private fun QiekjAccountCard(
    account: QiekjAccountInfo,
    busy: Boolean,
    onSignIn: () -> Unit,
    onRecharge: () -> Unit,
    onCopyToken: () -> Unit,
) {
    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = account.userName.ifBlank { account.phone.ifBlank { "胖乖生活账号" } },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                val sub = listOf(account.campusName, account.phone)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString(" · ")
                if (sub.isNotBlank()) {
                    Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (account.signedInToday) {
                StatusPill(
                    text = "今日已签",
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            } else {
                FilledTonalButton(
                    onClick = onSignIn,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text("每日签到", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                MetricCol(label = "账户余额", value = "¥${account.balanceYuan}", accent = true, modifier = Modifier.weight(1f))
                MetricCol(label = "小票余额", value = "¥${account.tokenCoin}", accent = false, modifier = Modifier.weight(1f))
                MetricCol(label = "胖乖积分", value = account.integral, accent = false, modifier = Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val (tokenCopied, markTokenCopied) = rememberCopyMorphTrigger()
            TextButton(onClick = {
                onCopyToken()
                markTokenCopied()
            }) {
                MorphIcon(
                    icon = if (tokenCopied) AppIcons.Check else AppIcons.ContentCopy,
                    contentDescription = null,
                    size = 15.dp,
                )
                Spacer(Modifier.width(4.dp))
                Text(if (tokenCopied) "已复制" else "复制迁移码", style = MaterialTheme.typography.labelMedium)
            }
            Button(
                onClick = onRecharge,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) {
                MorphIcon(AppIcons.AddCard, contentDescription = null, size = 16.dp)
                Spacer(Modifier.width(5.dp))
                Text("支付宝充值", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun MetricCol(
    label: String,
    value: String,
    accent: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.Start) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.tabular(),
            fontWeight = FontWeight.Bold,
            color = if (accent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun QiekjDeviceCard(
    device: QiekjDevice,
    busy: Boolean,
    isRunning: Boolean,
    onControl: () -> Unit,
    onRemove: () -> Unit,
) {
    val (icon, tint) = categoryVisual(device.category)
    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = tint.copy(alpha = 0.12f),
                contentColor = tint,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    MorphIcon(icon, contentDescription = null, size = 21.dp, active = isRunning)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = device.goodsName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    StatusPill(
                        text = device.category.labelZh,
                        containerColor = tint.copy(alpha = 0.12f),
                        contentColor = tint,
                    )
                }
                if (device.locationLabel.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = device.locationLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = onRemove, enabled = !busy && !isRunning) {
                MorphIcon(
                    AppIcons.Delete,
                    contentDescription = "移除设备",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    size = 18.dp,
                )
            }
            Spacer(Modifier.width(4.dp))
            Button(
                onClick = onControl,
                enabled = !busy && !isRunning,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    text = when {
                        isRunning -> "运行中"
                        device.category.isPrepay -> "选档"
                        else -> "启停"
                    },
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
private fun QiekjOrdersCard(orders: List<QiekjOrderItem>) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            orders.forEachIndexed { idx, item ->
                if (idx > 0) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = listOf(item.machineName, item.functionName)
                                .filter { it.isNotBlank() }
                                .joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (item.createTime.isNotBlank()) {
                            Text(
                                text = item.createTime,
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "-¥${item.payPrice}",
                        style = MaterialTheme.typography.titleSmall.tabular(),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

private fun categoryVisual(category: QiekjCategory): Pair<MorphGlyph, Color> = when (category) {
    QiekjCategory.WATER -> AppIcons.WaterDrop to Color(0xFF0284C7)
    QiekjCategory.SHOWER -> AppIcons.Shower to Color(0xFF0EA5E9)
    QiekjCategory.WASH, QiekjCategory.SHOE, QiekjCategory.DRYER -> AppIcons.LocalLaundry to Color(0xFF2563EB)
    QiekjCategory.HAIR, QiekjCategory.CHARGE -> AppIcons.Bolt to Color(0xFFEA580C)
    QiekjCategory.OTHER -> AppIcons.Explore to Color(0xFF475569)
}
