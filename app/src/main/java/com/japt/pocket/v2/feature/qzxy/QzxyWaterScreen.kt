package com.japt.pocket.v2.feature.qzxy

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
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
import com.japt.pocket.v2.core.designsystem.MorphCopyIconButton
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.core.qr.QrDecoder
import com.japt.pocket.v2.data.qzxy.NearbyBleDevice
import com.japt.pocket.v2.data.qzxy.QzxyActiveOrder
import com.japt.pocket.v2.data.qzxy.QzxyBleScanner
import com.japt.pocket.v2.data.qzxy.QzxyBleStartResult
import com.japt.pocket.v2.data.qzxy.QzxyDevice
import com.japt.pocket.v2.data.qzxy.QzxyDryerMode
import com.japt.pocket.v2.data.qzxy.QzxyRepository
import com.japt.pocket.v2.data.qzxy.QzxySession
import com.japt.pocket.v2.data.qzxy.QzxyWalletSnapshot
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class QzxyUiState(
    val session: QzxySession = QzxySession(),
    val wallet: QzxyWalletSnapshot = QzxyWalletSnapshot(),
    val savedDevices: List<QzxyDevice> = emptyList(),
    val nearbyDevices: List<NearbyBleDevice> = emptyList(),
    val bleScanning: Boolean = false,
    val activeOrder: QzxyActiveOrder? = null,
    val loading: Boolean = false,
    val busy: Boolean = false,
    val busyLabel: String? = null,
    val occupiedPrompt: QzxyBleStartResult.Occupied? = null,
    val candidateUseCode: String? = null,
    val candidateRemainTimes: Int? = null,
    val dryerPickerDevice: QzxyDevice? = null,
    val dryerModes: List<QzxyDryerMode> = emptyList(),
    val error: String? = null,
    val message: String? = null,
)

private data class QzxyVolatile(
    val loading: Boolean = false,
    val busy: Boolean = false,
    val busyLabel: String? = null,
    val occupiedPrompt: QzxyBleStartResult.Occupied? = null,
    val candidateUseCode: String? = null,
    val candidateRemainTimes: Int? = null,
    val dryerPickerDevice: QzxyDevice? = null,
    val dryerModes: List<QzxyDryerMode> = emptyList(),
    val error: String? = null,
    val message: String? = null,
)

@HiltViewModel
class QzxyWaterViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val repo: QzxyRepository,
) : ViewModel() {

    private val bleScanner = QzxyBleScanner(context)
    private val volatile = MutableStateFlow(QzxyVolatile())
    private var refreshJob: Job? = null

    val state: StateFlow<QzxyUiState> = combine(
        repo.session,
        repo.observeWallet(),
        combine(repo.observeSavedDevices(), repo.observeActiveOrder()) { d, a -> d to a },
        combine(bleScanner.devices, bleScanner.scanning) { d, s -> d to s },
        volatile,
    ) { session, wallet, (devices, activeOrder), (nearby, scanning), v ->
        QzxyUiState(
            session = session,
            wallet = wallet ?: QzxyWalletSnapshot(),
            savedDevices = devices,
            nearbyDevices = nearby,
            bleScanning = scanning,
            activeOrder = activeOrder,
            loading = v.loading,
            busy = v.busy,
            busyLabel = v.busyLabel,
            occupiedPrompt = v.occupiedPrompt,
            candidateUseCode = v.candidateUseCode,
            candidateRemainTimes = v.candidateRemainTimes,
            dryerPickerDevice = v.dryerPickerDevice,
            dryerModes = v.dryerModes,
            error = v.error,
            message = v.message,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = QzxyUiState(),
    )

    init {
        viewModelScope.launch {
            delay(220L)
            if (repo.session.value.isLoggedIn) refreshAll()
        }
    }

    override fun onCleared() {
        bleScanner.stopScan()
        super.onCleared()
    }

    fun consumeMessage() = volatile.update { it.copy(message = null) }
    fun dismissDryerPicker() = volatile.update { it.copy(dryerPickerDevice = null, dryerModes = emptyList()) }
    fun dismissOccupiedPrompt() = volatile.update { it.copy(occupiedPrompt = null) }

    fun clearLocalActiveOrder() {
        viewModelScope.launch {
            repo.clearLocalActiveOrder()
            volatile.update { it.copy(message = "已清除本机进行中状态") }
        }
    }

    fun sendSms(phone: String, onSent: () -> Unit) {
        if (volatile.value.busy) return
        viewModelScope.launch {
            volatile.update { it.copy(busy = true, error = null) }
            try {
                repo.sendSmsCode(phone, typeId = 3)
                volatile.update { it.copy(busy = false, message = "验证码已发送，请查收短信") }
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
                volatile.update { it.copy(busy = false, message = "趣智校园登录成功") }
                refreshAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(busy = false, error = e.toUserMessage()) }
            }
        }
    }

    fun loginPassword(phone: String, password: String) {
        if (volatile.value.busy) return
        viewModelScope.launch {
            volatile.update { it.copy(busy = true, error = null) }
            try {
                repo.loginWithPassword(phone, password)
                volatile.update { it.copy(busy = false, message = "趣智校园登录成功") }
                refreshAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(busy = false, error = e.toUserMessage()) }
            }
        }
    }

    fun logout() {
        bleScanner.stopScan()
        refreshJob?.cancel()
        refreshJob = null
        viewModelScope.launch {
            repo.logout()
            volatile.update { QzxyVolatile(message = "已退出趣智账号") }
        }
    }

    fun notifyMessage(msg: String) = volatile.update { it.copy(message = msg) }

    /** 返回本次真实钱包/账单刷新的 Job；未登录或已有请求在途时不产生任务。 */
    fun refreshAll(): Job? {
        if (!repo.session.value.isLoggedIn || refreshJob?.isActive == true) return null
        val job = viewModelScope.launch {
            volatile.update { it.copy(loading = true, error = null) }
            try {
                repo.refreshWalletAndBills()
                volatile.update { it.copy(loading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(loading = false, error = e.toUserMessage()) }
            }
        }
        refreshJob = job
        return job
    }

    fun startBleScan() {
        bleScanner.startScan().onFailure { err ->
            volatile.update { it.copy(error = err.message ?: "启动蓝牙扫描失败") }
        }
    }

    fun stopBleScan() = bleScanner.stopScan()

    fun bindByRaw(raw: String) {
        val mac = QrDecoder.parseQzxyMac(raw)
        if (mac == null) {
            volatile.update { it.copy(error = "未从二维码中识别到 12 位趣智设备 MAC") }
            return
        }
        viewModelScope.launch {
            volatile.update { it.copy(busy = true, error = null) }
            try {
                val dev = repo.lookupAndSaveDevice(mac)
                volatile.update { it.copy(busy = false, message = "已添加设备：${dev.deviceName}") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(busy = false, error = e.toUserMessage()) }
            }
        }
    }

    fun removeDevice(macPlain: String) {
        viewModelScope.launch { repo.removeSavedDevice(macPlain) }
    }

    fun toggleDeviceBle(macPlain: String, useBle: Boolean) {
        viewModelScope.launch { repo.toggleDeviceBleMode(macPlain, useBle) }
    }

    fun requestStartDevice(device: QzxyDevice) {
        if (volatile.value.busy) return
        if (device.isHairDryer && !device.isBle) {
            volatile.update {
                it.copy(busy = true, busyLabel = "正在查询烘干套餐…", error = null)
            }
            viewModelScope.launch {
                try {
                    val modes = repo.fetchDryerModes(device)
                    if (modes.isEmpty()) {
                        // 查询套餐结束即释放加载态；否则 startNow 的 busy 防重入会把页面永久锁死。
                        volatile.update { it.copy(busy = false, busyLabel = null) }
                        startNow(device, modeId = null)
                    } else {
                        volatile.update {
                            it.copy(busy = false, busyLabel = null, dryerPickerDevice = device, dryerModes = modes)
                        }
                    }
                } catch (e: CancellationException) {
                    if (volatile.value.busy) volatile.update { it.copy(busy = false, busyLabel = null) }
                    throw e
                } catch (e: Throwable) {
                    volatile.update { it.copy(busy = false, busyLabel = null, error = e.toUserMessage()) }
                }
            }
        } else {
            startNow(device, modeId = null)
        }
    }

    fun startNow(device: QzxyDevice, modeId: Int? = null) {
        if (volatile.value.busy) return
        // 在启动协程前同步占位，防止连点/套餐弹窗重复发起开阀；后续无论结果如何都由 finally 释放。
        volatile.update {
            it.copy(
                busy = true,
                busyLabel = if (device.isBle) "正在连接蓝牙水表…" else "正在开启设备…",
                error = null,
                occupiedPrompt = null,
                dryerPickerDevice = null,
                dryerModes = emptyList(),
            )
        }
        viewModelScope.launch {
            try {
                if (device.isBle) {
                    when (
                        val res = repo.startBleMeter(device) { step ->
                            volatile.update { it.copy(busyLabel = step) }
                        }
                    ) {
                        is QzxyBleStartResult.Started -> {
                            volatile.update {
                                it.copy(
                                    busy = false,
                                    busyLabel = null,
                                    message = if (res.resumed) {
                                        "已恢复进行中的蓝牙用水，可随时停止结算"
                                    } else {
                                        "蓝牙水表已开阀，正在计费"
                                    },
                                )
                            }
                        }
                        is QzxyBleStartResult.Recovered -> {
                            volatile.update { it.copy(busy = false, busyLabel = null, message = res.message) }
                            refreshAll()
                        }
                        is QzxyBleStartResult.Occupied -> {
                            volatile.update { it.copy(busy = false, busyLabel = null, occupiedPrompt = res) }
                        }
                    }
                } else {
                    repo.startCloudDevice(device, modeId = modeId)
                    volatile.update {
                        it.copy(
                            busy = false,
                            busyLabel = null,
                            message = "已开启 ${device.deviceName}",
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(busy = false, busyLabel = null, error = e.toUserMessage()) }
            } finally {
                if (volatile.value.busy) volatile.update { it.copy(busy = false, busyLabel = null) }
            }
        }
    }

    fun stopActive() {
        if (volatile.value.busy) return
        val active = state.value.activeOrder ?: return
        volatile.update {
            it.copy(
                busy = true,
                busyLabel = if (active.viaBle) "正在连接水表关阀…" else "正在关闭并查询结算…",
                error = null,
            )
        }
        viewModelScope.launch {
            try {
                val msg = if (active.viaBle) {
                    val settle = repo.stopBleMeter(active) { step ->
                        volatile.update { it.copy(busyLabel = step) }
                    }
                    formatBleSettleMessage(settle)
                } else {
                    val costYuan = repo.stopCloudDevice(active)
                    if (costYuan != null) {
                        "已关闭并结算，本次消费 ¥${"%.2f".format(costYuan)}"
                    } else {
                        "已关闭设备，消费金额将在账单中同步"
                    }
                }
                volatile.update { it.copy(busy = false, busyLabel = null, message = msg) }
                refreshAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(busy = false, busyLabel = null, error = e.toUserMessage()) }
            } finally {
                if (volatile.value.busy) volatile.update { it.copy(busy = false, busyLabel = null) }
            }
        }
    }

    fun forceStopOccupied(device: QzxyDevice) {
        if (volatile.value.busy) return
        volatile.update {
            it.copy(
                busy = true,
                busyLabel = "正在连接水表关阀…",
                occupiedPrompt = null,
                error = null,
            )
        }
        viewModelScope.launch {
            try {
                val settle = repo.forceStopOccupiedBleMeter(device) { step ->
                    volatile.update { it.copy(busyLabel = step) }
                }
                val baseMsg = formatBleSettleMessage(settle)
                val suffix = if (settle.recordCleared) "，现在可重新一键开水" else "；请靠近水表重试清理，勿重复关阀"
                volatile.update {
                    it.copy(
                        busy = false,
                        busyLabel = null,
                        message = "$baseMsg$suffix",
                    )
                }
                refreshAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(busy = false, busyLabel = null, error = e.toUserMessage()) }
            } finally {
                if (volatile.value.busy) volatile.update { it.copy(busy = false, busyLabel = null) }
            }
        }
    }

    private fun formatBleSettleMessage(settle: QzxyRepository.BleSettleOutcome): String = when {
        !settle.recordCleared ->
            "水表已关阀，但本地记录清理未确认；已保留进行中状态，请靠近水表重试并核对账单，切勿重复结算"
        settle.costYuan != null ->
            "已关闭并结算，本次消费 ¥${"%.2f".format(settle.costYuan)}"
        else ->
            "已关闭水表，消费金额将在账单中同步"
    }

    fun generateCandidateCode() {
        if (volatile.value.busy) return
        viewModelScope.launch {
            volatile.update { it.copy(busy = true, error = null) }
            try {
                val (code, remain) = repo.generateCandidateUseCode()
                volatile.update {
                    it.copy(busy = false, candidateUseCode = code, candidateRemainTimes = remain)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(busy = false, error = e.toUserMessage()) }
            }
        }
    }

    fun commitCandidateCode() {
        if (volatile.value.busy) return
        val code = volatile.value.candidateUseCode ?: return
        viewModelScope.launch {
            volatile.update { it.copy(busy = true, error = null) }
            try {
                repo.commitUseCode(code)
                volatile.update { it.copy(busy = false, candidateUseCode = null, message = "新使用码已正式生效") }
                refreshAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(busy = false, error = e.toUserMessage()) }
            }
        }
    }

    fun toggleUseCode(enable: Boolean) {
        if (volatile.value.busy) return
        viewModelScope.launch {
            volatile.update { it.copy(busy = true, error = null) }
            try {
                repo.toggleUseCode(enable)
                volatile.update { it.copy(busy = false, message = if (enable) "已开启使用码" else "已关闭使用码") }
                refreshAll()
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
fun QzxyWaterScreen(
    scannedRaw: String?,
    onConsumeScan: () -> Unit,
    onOpenScan: () -> Unit,
    onBack: () -> Unit,
    viewModel: QzxyWaterViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var showBleSheet by remember { mutableStateOf(false) }
    var showUseCodeSheet by remember { mutableStateOf(false) }
    var pendingBleAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingRechargeRefresh by remember { mutableStateOf(false) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    var showActiveExitDialog by remember { mutableStateOf(false) }
    var showClearLocalOrderDialog by remember { mutableStateOf(false) }

    fun attemptBack() {
        if (state.activeOrder != null) showActiveExitDialog = true else onBack()
    }

    BackHandler(enabled = state.activeOrder != null) {
        showActiveExitDialog = true
    }

    LifecycleResumeEffect(pendingRechargeRefresh) {
        if (pendingRechargeRefresh) {
            pendingRechargeRefresh = false
            viewModel.refreshAll()
        }
        onPauseOrDispose { }
    }

    fun hasBlePermissions(): Boolean {
        val scan = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        val conn = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        return scan && conn
    }

    val blePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { res ->
        if (res.values.all { it }) {
            pendingBleAction?.invoke()
        }
        pendingBleAction = null
    }

    fun withBlePermission(action: () -> Unit) {
        if (hasBlePermissions()) {
            action()
        } else {
            pendingBleAction = action
            blePermLauncher.launch(
                arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT),
            )
        }
    }

    LaunchedEffect(state.message) {
        val m = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        viewModel.consumeMessage()
    }

    LaunchedEffect(scannedRaw) {
        if (!scannedRaw.isNullOrBlank()) {
            viewModel.bindByRaw(scannedRaw)
            onConsumeScan()
        }
    }

    DisposableEffect(Unit) {
        onDispose { viewModel.stopBleScan() }
    }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text("退出趣智校园账号？") },
            text = { Text("将清除本地保存的趣智登录状态，下次使用热水需要重新登录。") },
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
            title = { Text("当前正在出水计费中") },
            text = { Text("离开后进行中卡片仍会保存在本页，回来即可继续停止并结算；建议洗完后直接点「停止用水并结算」。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showActiveExitDialog = false
                        onBack()
                    },
                ) {
                    Text("暂时离开")
                }
            },
            dismissButton = {
                Button(onClick = { showActiveExitDialog = false }) { Text("留在此页") }
            },
        )
    }

    state.occupiedPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = viewModel::dismissOccupiedPrompt,
            title = { Text("水表当前正在出水中") },
            text = {
                Text(
                    "${prompt.message}\n\n如果这是你自己刚才未关闭的水表，或前一位同学忘关水，可以点击「直接关水结算」；如果是他人正在洗澡，请点击取消。",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        withBlePermission { viewModel.forceStopOccupied(prompt.device) }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("直接关水结算")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissOccupiedPrompt) { Text("取消") }
            },
        )
    }

    if (showClearLocalOrderDialog) {
        AlertDialog(
            onDismissRequest = { showClearLocalOrderDialog = false },
            title = { Text("仅清除本机进行中状态？") },
            text = { Text("此操作只会移除本页显示的计时卡片，不会向水表发送关阀指令。仅在确认水表已通过按键或其他方式关闭时使用。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearLocalOrderDialog = false
                        viewModel.clearLocalActiveOrder()
                    },
                ) {
                    Text("确认清除")
                }
            },
            dismissButton = {
                Button(onClick = { showClearLocalOrderDialog = false }) { Text("取消") }
            },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("趣智热水") },
                navigationIcon = {
                    IconButton(onClick = ::attemptBack) {
                        MorphIcon(AppIcons.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (state.session.isLoggedIn) {
                        IconButton(onClick = onOpenScan) {
                            MorphIcon(AppIcons.QrCodeScanner, contentDescription = "扫码绑定设备", size = 20.dp)
                        }
                        TextButton(onClick = { showLogoutDialog = true }) { Text("退出") }
                    }
                },
            )
        },
    ) { padding ->
        HyperPullToRefreshBox(
            onRefreshJob = { viewModel.refreshAll() },
            enabled = state.session.isLoggedIn,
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
                state.busyLabel?.takeIf { state.busy && it.isNotBlank() }?.let { step ->
                    item(key = "ble_progress") {
                        BentoCard(
                            modifier = Modifier.fillMaxWidth(),
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                Text(
                                    text = step,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }

                state.error?.takeIf { it.isNotBlank() }?.let { errMsg ->
                    item(key = "err") {
                        ErrorStateCard(
                            title = "趣智校园提示",
                            message = errMsg,
                        )
                    }
                }

                if (!state.session.isLoggedIn) {
                    item(key = "login") {
                        QzxyLoginCard(
                            busy = state.busy,
                            onSendSms = viewModel::sendSms,
                            onLoginSms = viewModel::loginSms,
                            onLoginPassword = viewModel::loginPassword,
                        )
                    }
                } else {
                    // 正在用水/吹风实时计时控制卡
                    state.activeOrder?.let { active ->
                        item(key = "active_order") {
                            QzxyActiveOrderCard(
                                active = active,
                                busy = state.busy,
                                busyLabel = state.busyLabel,
                                onStop = {
                                    if (active.viaBle) withBlePermission { viewModel.stopActive() }
                                    else viewModel.stopActive()
                                },
                                onClearLocal = { showClearLocalOrderDialog = true },
                            )
                        }
                    }

                    // 钱包 + 一卡通真实余额卡片
                    item(key = "wallet") {
                        QzxyAccountCard(
                            session = state.session,
                            wallet = state.wallet,
                            onRecharge = {
                                val res = CampusRechargeLauncher.launchQzxyRecharge(
                                    context = context,
                                    phoneHint = state.session.telephone,
                                    preferWechat = false,
                                )
                                if (res.launched) pendingRechargeRefresh = true
                                viewModel.notifyMessage(res.message)
                            },
                            onRechargeWechat = {
                                val res = CampusRechargeLauncher.launchQzxyRecharge(
                                    context = context,
                                    phoneHint = state.session.telephone,
                                    preferWechat = true,
                                )
                                if (res.launched) pendingRechargeRefresh = true
                                viewModel.notifyMessage(res.message)
                            },
                        )
                    }

                    // 快捷操作栏：扫码绑定 / 扫描附近蓝牙 / 8位使用码
                    item(key = "actions") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = onOpenScan,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            ) {
                                MorphIcon(AppIcons.QrCodeScanner, contentDescription = null, size = 16.dp)
                                Spacer(Modifier.width(4.dp))
                                Text("扫码绑定", style = MaterialTheme.typography.labelMedium)
                            }
                            OutlinedButton(
                                onClick = {
                                    withBlePermission {
                                        showBleSheet = true
                                        viewModel.startBleScan()
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            ) {
                                MorphIcon(AppIcons.Bluetooth, contentDescription = null, size = 16.dp)
                                Spacer(Modifier.width(4.dp))
                                Text("附近蓝牙", style = MaterialTheme.typography.labelMedium)
                            }
                            OutlinedButton(
                                onClick = { showUseCodeSheet = true },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            ) {
                                MorphIcon(AppIcons.Key, contentDescription = null, size = 16.dp)
                                Spacer(Modifier.width(4.dp))
                                Text("使用码", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    // 我的常用设备
                    item(key = "dev_hdr") {
                        ExpressiveSectionHeader(title = "常用设备（${state.savedDevices.size}）")
                    }
                    if (state.savedDevices.isEmpty()) {
                        item(key = "no_dev") {
                            EmptyStateCard(
                                icon = AppIcons.Shower,
                                title = "还没有绑定热水或饮水设备",
                                message = "点上方「附近蓝牙」自动发现宿舍花洒，或点「扫码绑定」扫设备贴纸即可永久收藏。",
                                actionLabel = "扫描附近蓝牙设备",
                                onAction = {
                                    withBlePermission {
                                        showBleSheet = true
                                        viewModel.startBleScan()
                                    }
                                },
                            )
                        }
                    } else {
                        items(state.savedDevices, key = { it.macPlain }) { dev ->
                            QzxyDeviceCard(
                                device = dev,
                                busy = state.busy,
                                isRunning = state.activeOrder?.device?.macPlain == dev.macPlain,
                                onStart = {
                                    if (dev.isBle) withBlePermission { viewModel.requestStartDevice(dev) }
                                    else viewModel.requestStartDevice(dev)
                                },
                                onToggleBle = { useBle -> viewModel.toggleDeviceBle(dev.macPlain, useBle) },
                                onRemove = { viewModel.removeDevice(dev.macPlain) },
                            )
                        }
                    }

                    // 近期用水账单
                    if (state.wallet.bills.isNotEmpty()) {
                        item(key = "bill_hdr") {
                            ExpressiveSectionHeader(title = "近期消费账单（${state.wallet.bills.size}）")
                        }
                        items(state.wallet.bills.take(20), key = { "${it.orderId}_${it.consumeDate}" }) { bill ->
                            BentoCard(modifier = Modifier.fillMaxWidth()) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = bill.description,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = bill.consumeDate,
                                            style = MaterialTheme.typography.labelSmall.tabular(),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "-¥${bill.consumeMoneyYuan}",
                                        style = MaterialTheme.typography.titleSmall.tabular(),
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 附近蓝牙设备 BottomSheet
    if (showBleSheet) {
        ModalBottomSheet(
            onDismissRequest = {
                viewModel.stopBleScan()
                showBleSheet = false
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("附近趣智设备", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    if (state.bleScanning) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        TextButton(onClick = viewModel::startBleScan) { Text("重新扫描") }
                    }
                }
                Text(
                    "按蓝牙信号强弱实时排序，点击即可查询并收藏到常用设备。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.nearbyDevices.isEmpty()) {
                    Text(
                        if (state.bleScanning) "正在搜寻附近的 KLCXKJ-Water 设备…" else "未发现附近趣智蓝牙设备，请靠近花洒或检查蓝牙开关。",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 18.dp),
                    )
                } else {
                    state.nearbyDevices.take(12).forEach { nb ->
                        Surface(
                            onClick = {
                                viewModel.stopBleScan()
                                showBleSheet = false
                                viewModel.bindByRaw(nb.macPlain)
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(nb.bleName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    Text(nb.macColon, style = MaterialTheme.typography.labelSmall.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                StatusPill(
                                    text = "${nb.rssi} dBm",
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    // 8 位物理键盘使用码管理 Sheet
    if (showUseCodeSheet) {
        val uc = state.wallet.useCode
        ModalBottomSheet(onDismissRequest = { showUseCodeSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("物理键盘使用码", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "不带手机时可直接在热水器按键上输入 8 位使用码开水。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BentoCard(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = uc?.useCode?.ifBlank { "暂未领取" } ?: "暂未领取",
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 2.sp,
                                style = MaterialTheme.typography.headlineMedium.tabular(),
                                color = MaterialTheme.colorScheme.primary,
                            )
                            uc?.startTime?.takeIf { it.isNotBlank() }?.let { start ->
                                Text("生效于 $start", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        uc?.useCode?.takeIf { it.isNotBlank() }?.let { code ->
                            MorphCopyIconButton(
                                onCopy = {
                                    val cm = context.getSystemService(ClipboardManager::class.java)
                                    cm?.setPrimaryClip(ClipData.newPlainText("use_code", code))
                                },
                                contentDescription = "复制使用码",
                                iconSize = 20.dp,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("启用使用码", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(
                            checked = uc?.enabled == true,
                            onCheckedChange = { viewModel.toggleUseCode(it) },
                            enabled = !state.busy && !uc?.useCode.isNullOrBlank(),
                        )
                    }
                }

                state.candidateUseCode?.takeIf { it.isNotBlank() }?.let { candCode ->
                    BentoCard(
                        modifier = Modifier.fillMaxWidth(),
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ) {
                        Text("候选新使用码（尚未生效，3 分钟内有效）", style = MaterialTheme.typography.labelSmall)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = candCode,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.sp,
                            style = MaterialTheme.typography.headlineSmall.tabular(),
                        )
                        state.candidateRemainTimes?.let { r ->
                            Text("今日还可预览换码 $r 次", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = viewModel::generateCandidateCode,
                        enabled = !state.busy,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) { Text("换一个") }
                    Button(
                        onClick = viewModel::commitCandidateCode,
                        enabled = !state.busy && !state.candidateUseCode.isNullOrBlank(),
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) { Text("确认领取") }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    // 联网吹风机套餐选择 Sheet
    state.dryerPickerDevice?.let { dryer ->
        ModalBottomSheet(onDismissRequest = viewModel::dismissDryerPicker) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("选择吹风套餐", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(dryer.deviceName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                state.dryerModes.forEach { m ->
                    Surface(
                        onClick = { viewModel.startNow(dryer, modeId = m.modeId) },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(m.modeName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                if (m.durationMinutes.isNotBlank()) {
                                    Text("约 ${m.durationMinutes} 分钟", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Text(
                                text = "¥${"%.2f".format(m.priceYuan)}",
                                style = MaterialTheme.typography.titleMedium.tabular(),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QzxyLoginCard(
    busy: Boolean,
    onSendSms: (String, () -> Unit) -> Unit,
    onLoginSms: (String, String) -> Unit,
    onLoginPassword: (String, String) -> Unit,
) {
    var smsMode by remember { mutableStateOf(true) }
    var phone by remember { mutableStateOf("") }
    var smsCode by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var countdown by remember { mutableIntStateOf(0) }

    LaunchedEffect(countdown) {
        if (countdown > 0) {
            delay(1_000L)
            countdown--
        }
    }

    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Text("登录趣智校园", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            "支持控制热水器、直饮水、联网吹风机，以及查看余额和消费账单。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(selected = smsMode, onClick = { smsMode = true }, label = { Text("验证码登录") })
            FilterChip(selected = !smsMode, onClick = { smsMode = false }, label = { Text("密码登录") })
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = phone,
            onValueChange = { phone = it.filter(Char::isDigit).take(11) },
            label = { Text("趣智手机号") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        if (smsMode) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = smsCode,
                    onValueChange = { smsCode = it.filter(Char::isDigit).take(6) },
                    label = { Text("短信验证码") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { onSendSms(phone) { countdown = 60 } },
                    enabled = !busy && phone.length == 11 && countdown == 0,
                ) {
                    Text(if (countdown > 0) "${countdown}s" else "发验证码")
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
                }
                Text("登录趣智校园")
            }
        } else {
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("趣智账号密码") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = { onLoginPassword(phone, password) },
                enabled = !busy && phone.length == 11 && password.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(8.dp))
                }
                Text("密码登录")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QzxyAccountCard(
    session: QzxySession,
    wallet: QzxyWalletSnapshot,
    onRecharge: () -> Unit,
    onRechargeWechat: () -> Unit,
) {
    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = session.displayName.ifBlank { session.telephone },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                if (session.schoolName.isNotBlank()) {
                    Text(session.schoolName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (wallet.campusSigned) {
                StatusPill(
                    text = "已签一卡通免密",
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                Text("趣智钱包余额", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    text = wallet.walletYuan?.let { "¥${"%.2f".format(it)}" } ?: "--",
                    style = MaterialTheme.typography.headlineSmall.tabular(),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (wallet.campusCardYuan != null) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("一卡通余额（趣智同步）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        text = "¥${"%.2f".format(wallet.campusCardYuan)}",
                        style = MaterialTheme.typography.headlineSmall.tabular(),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TextButton(
                onClick = onRechargeWechat,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Text("微信充值", style = MaterialTheme.typography.labelLarge)
            }
            Button(
                onClick = onRecharge,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) {
                MorphIcon(AppIcons.AddCard, contentDescription = null, size = 16.dp)
                Spacer(Modifier.width(5.dp))
                Text("支付宝充值", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun QzxyActiveOrderCard(
    active: QzxyActiveOrder,
    busy: Boolean,
    busyLabel: String?,
    onStop: () -> Unit,
    onClearLocal: () -> Unit,
) {
    var elapsedSec by remember(active.startedAtMillis) {
        mutableLongStateOf(((System.currentTimeMillis() - active.startedAtMillis) / 1000L).coerceAtLeast(0L))
    }
    LaunchedEffect(active.startedAtMillis) {
        while (true) {
            delay(1_000L)
            elapsedSec = ((System.currentTimeMillis() - active.startedAtMillis) / 1000L).coerceAtLeast(0L)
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
                Text(active.device.deviceName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = if (active.viaBle) "蓝牙水表使用中（已保存进度）" else "正在用水中",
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
                Text(busyLabel ?: "正在关闭并结算…")
            } else {
                Text("停止用水并结算")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                onClick = onClearLocal,
                enabled = !busy,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text("已在别处关闭？清除卡片", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QzxyDeviceCard(
    device: QzxyDevice,
    busy: Boolean,
    isRunning: Boolean,
    onStart: () -> Unit,
    onToggleBle: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    MorphIcon(
                        icon = when {
                            device.isHairDryer -> AppIcons.Bolt
                            device.isDrinkingWater -> AppIcons.WaterDrop
                            else -> AppIcons.Shower
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        size = 20.dp,
                        active = isRunning,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(device.deviceName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("MAC ${device.macPlain}", style = MaterialTheme.typography.labelSmall.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onRemove) {
                MorphIcon(AppIcons.Delete, contentDescription = "移除设备", tint = MaterialTheme.colorScheme.onSurfaceVariant, size = 18.dp)
            }
        }
        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
        Spacer(Modifier.height(10.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = device.isBle,
                onClick = { onToggleBle(!device.isBle) },
                label = { Text(if (device.isBle) "蓝牙模式" else "联网模式", style = MaterialTheme.typography.labelSmall) },
                leadingIcon = if (device.isBle) {
                    { MorphIcon(AppIcons.Bluetooth, contentDescription = null, size = 14.dp) }
                } else {
                    null
                },
            )
            Button(
                onClick = onStart,
                enabled = !busy && !isRunning,
            ) {
                Text(
                    when {
                        isRunning -> "使用中"
                        device.isHairDryer -> "选套餐"
                        device.isDrinkingWater -> "开启饮水"
                        else -> "一键开水"
                    },
                )
            }
        }
    }
}
