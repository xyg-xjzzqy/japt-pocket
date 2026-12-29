package com.japt.pocket.v2.feature.qzxy

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import com.japt.pocket.v2.core.designsystem.AppRadii
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import com.japt.pocket.v2.core.designsystem.copyPlainText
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
import com.japt.pocket.v2.core.designsystem.HyperInlineAction
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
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
import com.japt.pocket.v2.core.usage.ActiveRunDetection
import com.japt.pocket.v2.core.usage.ActiveRunObservation
import com.japt.pocket.v2.core.usage.StopConfirmationEvidence
import com.japt.pocket.v2.core.usage.activeProbeDelayMs
import com.japt.pocket.v2.core.usage.advanceStopEvidence
import com.japt.pocket.v2.core.usage.resumeStopEvidence
import com.japt.pocket.v2.data.qzxy.NearbyBleDevice
import com.japt.pocket.v2.data.qzxy.QzxyActiveOrder
import com.japt.pocket.v2.data.qzxy.QzxyBlePending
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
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
    val candidateExpiresAtMillis: Long? = null,
    val dryerPickerDevice: QzxyDevice? = null,
    val dryerModes: List<QzxyDryerMode> = emptyList(),
    val autoDetection: ActiveRunDetection = ActiveRunDetection(),
    val error: String? = null,
    val message: String? = null,
)

private data class QzxyVolatile(
    val loading: Boolean = false,
    val busy: Boolean = false,
    val busyLabel: String? = null,
    val occupiedPrompt: QzxyBleStartResult.Occupied? = null,
    val candidateCode: QzxyCandidateCode? = null,
    val dryerPickerDevice: QzxyDevice? = null,
    val dryerModes: List<QzxyDryerMode> = emptyList(),
    val autoDetection: ActiveRunDetection = ActiveRunDetection(),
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
    private val foreground = MutableStateFlow(false)
    private val monitorRestart = MutableStateFlow(0L)
    private val jobsLock = Any()
    @Volatile
    private var accountGeneration = 0L
    @Volatile
    private var loginGeneration = 0L
    private val accountJobs = mutableSetOf<Job>()
    @Volatile
    private var loginJob: Job? = null
    @Volatile
    private var refreshJob: Job? = null
    private val operationGate = QzxyOperationGate()
    private var candidateTimerJob: Job? = null
    private var candidateVersion = 0L
    /** 进程内单调时钟；生命周期不依赖墙上时间，单测可替换为可控时钟。 */
    internal var monotonicClockMillis: () -> Long = { System.nanoTime() / 1_000_000L }

    private data class AccountToken(val local: Long, val repoEpoch: Long)

    private fun isCurrent(token: AccountToken): Boolean =
        token.local == accountGeneration &&
            token.repoEpoch == repo.accountEpochSnapshot() &&
            repo.session.value.isLoggedIn

    /** 只追踪账号级任务；退出时在下一事件循环之前取消，token 同时拦住不响应取消的阻塞网络调用。 */
    private fun launchAccountJob(block: suspend (AccountToken) -> Unit): Job? {
        synchronized(jobsLock) {
            if (!repo.session.value.isLoggedIn) return null
            val token = AccountToken(accountGeneration, repo.accountEpochSnapshot())
            val job = viewModelScope.launch(start = CoroutineStart.LAZY) { block(token) }
            accountJobs.add(job)
            job.invokeOnCompletion { synchronized(jobsLock) { accountJobs.remove(job) } }
            job.start()
            return job
        }
    }

    private fun launchLogin(block: suspend (Long) -> Unit) {
        if (volatile.value.busy) return
        volatile.update { it.copy(busy = true, error = null) }
        val generation = loginGeneration
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                block(generation)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (generation == loginGeneration) {
                    volatile.update { it.copy(busy = false, error = e.toUserMessage()) }
                }
            }
        }
        loginJob = job
        job.invokeOnCompletion {
            synchronized(jobsLock) {
                if (loginJob === job) loginJob = null
            }
        }
        job.start()
    }

    /**
     * 释放水控操作票据并原子地清忙碌态。返回 false 表示票据早已释放/被退出清除，
     * 迟到的旧协程不得再改写 UI 的 busy、错误或提示。
     */
    private fun finishOperation(
        ticket: Long,
        transform: (QzxyVolatile) -> QzxyVolatile = { it },
    ): Boolean = synchronized(operationGate) {
        // 与 logout 的 clear/清 UI 共用同一把锁：不能在退出清空之后把旧提示或错误写回来。
        if (!operationGate.isOwner(ticket)) return@synchronized false
        volatile.update { state ->
            transform(state).copy(busy = false, busyLabel = null)
        }
        operationGate.release(ticket)
        true
    }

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
            candidateUseCode = v.candidateCode?.code,
            candidateRemainTimes = v.candidateCode?.remainTimes,
            candidateExpiresAtMillis = v.candidateCode?.expiresAtMillis,
            dryerPickerDevice = v.dryerPickerDevice,
            dryerModes = v.dryerModes,
            autoDetection = v.autoDetection,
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
        monitorActiveRun()
    }

    private fun activeMonitorKey(active: QzxyActiveOrder): String = listOf(
        if (active.viaBle) "ble" else "cloud",
        active.orderNo,
        active.startedAtMillis.toString(),
        active.device.macPlain,
        active.device.snCode,
    ).joinToString("|")

    fun setForeground(visible: Boolean) {
        if (foreground.value == visible) return
        foreground.value = visible
        if (!visible && !volatile.value.autoDetection.confirmedStopped) {
            volatile.update { it.copy(autoDetection = ActiveRunDetection()) }
        }
    }

    /**
     * 只在页面可见、账号仍当前且没有手动操作在途时做只读探测。
     * 两次明确“已停止”才确认；超时/解析失败/待确认蓝牙订单均不会当作停止。
     */
    private fun monitorActiveRun() {
        viewModelScope.launch {
            combine(
                repo.session,
                repo.observeActiveOrder(),
                foreground,
                monitorRestart,
            ) { session, active, visible, _ -> Triple(session, active, visible) }
                .collectLatest { (session, active, visible) ->
                if (!session.isLoggedIn || active == null) {
                    volatile.update { it.copy(autoDetection = ActiveRunDetection()) }
                    return@collectLatest
                }
                val key = activeMonitorKey(active)
                if (!visible) {
                    // 退到后台只暂停探测；已连续确认的“设备已停止”必须保留到用户回来核对。
                    val retained = volatile.value.autoDetection.takeIf {
                        it.confirmedStopped && it.activeKey == key
                    }
                    volatile.update { it.copy(autoDetection = retained ?: ActiveRunDetection(activeKey = key)) }
                    return@collectLatest
                }
                val token = AccountToken(accountGeneration, repo.accountEpochSnapshot())
                if (!isCurrent(token) || (active.viaBle && active.blePending != QzxyBlePending.NONE) ||
                    (!active.viaBle && active.orderNo.isBlank())
                ) {
                    volatile.update { it.copy(autoDetection = ActiveRunDetection(activeKey = key)) }
                    return@collectLatest
                }
                // 退后台前已确认的结论先恢复展示，但仍继续只读探测，以发现设备重新启动。
                var evidence = resumeStopEvidence(volatile.value.autoDetection, key)
                var consecutiveUnknowns = 0
                while (isCurrent(token) && volatile.value.autoDetection.activeKey.let { it == null || it == key }) {
                    if (volatile.value.busy) {
                        evidence = StopConfirmationEvidence()
                        volatile.update { it.copy(autoDetection = ActiveRunDetection(activeKey = key)) }
                        delay(500L)
                        continue
                    }
                    volatile.update { state ->
                        state.copy(
                            autoDetection = ActiveRunDetection(
                                activeKey = key,
                                checking = true,
                                confirmedStopped = evidence.confirmedStopped,
                                lastObservation = state.autoDetection.lastObservation,
                                lastCheckedAtMillis = state.autoDetection.lastCheckedAtMillis,
                            ),
                        )
                    }
                    val observation = try {
                        repo.probeActiveOrder(active)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        ActiveRunObservation.UNKNOWN
                    }
                    if (!isCurrent(token)) break
                    evidence = advanceStopEvidence(evidence, observation)
                    consecutiveUnknowns = if (observation == ActiveRunObservation.UNKNOWN) consecutiveUnknowns + 1 else 0
                    volatile.update { state ->
                        if (state.autoDetection.activeKey != key) {
                            state
                        } else {
                            state.copy(
                                autoDetection = ActiveRunDetection(
                                    activeKey = key,
                                    checking = false,
                                    confirmedStopped = evidence.confirmedStopped,
                                    lastObservation = observation,
                                    lastCheckedAtMillis = System.currentTimeMillis(),
                                ),
                            )
                        }
                    }
                    delay(activeProbeDelayMs(observation, consecutiveUnknowns))
                }
            }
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
        launchAccountJob { token ->
            repo.clearLocalActiveOrder()
            if (isCurrent(token)) volatile.update { it.copy(message = "已清除本机进行中状态") }
        }
    }

    fun sendSms(phone: String, onSent: () -> Unit) {
        if (volatile.value.busy) return
        val generation = loginGeneration
        volatile.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                repo.sendSmsCode(phone, typeId = 3)
                if (generation != loginGeneration) return@launch
                volatile.update { it.copy(busy = false, message = "验证码已发送，请查收短信") }
                onSent()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (generation == loginGeneration) {
                    volatile.update { it.copy(busy = false, error = e.toUserMessage()) }
                }
            }
        }
    }

    fun loginSms(phone: String, code: String) {
        if (volatile.value.busy || loginJob?.isActive == true) return
        launchLogin { generation ->
            repo.loginWithSms(phone, code)
            if (generation == loginGeneration) {
                volatile.update { it.copy(busy = false, message = "趣智校园登录成功") }
                refreshAll()
            }
        }
    }

    fun loginPassword(phone: String, password: String) {
        if (volatile.value.busy || loginJob?.isActive == true) return
        launchLogin { generation ->
            repo.loginWithPassword(phone, password)
            if (generation == loginGeneration) {
                volatile.update { it.copy(busy = false, message = "趣智校园登录成功") }
                refreshAll()
            }
        }
    }

    fun logout() {
        val revokedEpoch: Long
        val localGeneration: Long
        synchronized(operationGate) {
            operationGate.clear()
            candidateVersion++
            candidateTimerJob?.cancel()
            candidateTimerJob = null
            // 与旧操作收尾互斥；旧协程拿不到票据后不能再写消息、错误或 busy。
            volatile.value = QzxyVolatile()
        }
        synchronized(jobsLock) {
            accountGeneration++
            loginGeneration++
            localGeneration = accountGeneration
            revokedEpoch = repo.invalidateSessionNow()
            accountJobs.toList().forEach { it.cancel() }
            accountJobs.clear()
            loginJob?.cancel()
            loginJob = null
            refreshJob?.cancel()
            refreshJob = null
        }
        bleScanner.stopScan()
        viewModelScope.launch {
            runCatching { repo.completeLogout(revokedEpoch) }
            if (localGeneration == accountGeneration) {
                volatile.update { it.copy(message = "已退出趣智账号") }
            }
        }
    }

    fun notifyMessage(msg: String) = volatile.update { it.copy(message = msg) }

    /** 返回本次真实钱包/账单刷新的 Job；未登录或已有请求在途时不产生任务。 */
    fun refreshAll(): Job? {
        synchronized(jobsLock) {
            if (!repo.session.value.isLoggedIn || refreshJob?.isActive == true) return null
            val job = launchAccountJob { token ->
                if (!isCurrent(token)) return@launchAccountJob
                volatile.update { it.copy(loading = true, error = null) }
                try {
                    repo.refreshWalletAndBills()
                    if (isCurrent(token)) volatile.update { it.copy(loading = false) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (isCurrent(token)) volatile.update { it.copy(loading = false, error = e.toUserMessage()) }
                }
            } ?: return null
            refreshJob = job
            job.invokeOnCompletion {
                synchronized(jobsLock) { if (refreshJob === job) refreshJob = null }
            }
            return job
        }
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
        if (!repo.session.value.isLoggedIn) return
        val ticket = operationGate.begin() ?: return
        volatile.update { it.copy(busy = true, error = null) }
        val job = launchAccountJob { token ->
            if (!isCurrent(token)) return@launchAccountJob
            try {
                val dev = repo.lookupAndSaveDevice(mac)
                if (isCurrent(token)) {
                    finishOperation(ticket) { it.copy(message = "已添加设备：${dev.deviceName}") }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isCurrent(token)) finishOperation(ticket) { it.copy(error = e.toUserMessage()) }
            } finally {
                if (isCurrent(token)) finishOperation(ticket)
            }
        }
        if (job == null) finishOperation(ticket)
    }

    fun removeDevice(macPlain: String) {
        launchAccountJob { token ->
            if (isCurrent(token)) repo.removeSavedDevice(macPlain)
        }
    }

    fun toggleDeviceBle(macPlain: String, useBle: Boolean) {
        launchAccountJob { token ->
            if (isCurrent(token)) repo.toggleDeviceBleMode(macPlain, useBle)
        }
    }

    fun requestStartDevice(device: QzxyDevice) {
        if (!repo.session.value.isLoggedIn) return
        if (device.isHairDryer && !device.isBle) {
            val ticket = operationGate.begin() ?: return
            volatile.update {
                it.copy(busy = true, busyLabel = "正在查询烘干套餐…", error = null)
            }
            val job = launchAccountJob { token ->
                try {
                    val modes = repo.fetchDryerModes(device)
                    if (!isCurrent(token)) return@launchAccountJob
                    if (modes.isEmpty()) {
                        // 查询套餐结束即释放加载态；否则 startNow 的 busy 防重入会把页面永久锁死。
                        if (finishOperation(ticket)) startNow(device, modeId = null)
                    } else {
                        finishOperation(ticket) {
                            it.copy(dryerPickerDevice = device, dryerModes = modes)
                        }
                    }
                } catch (e: CancellationException) {
                    if (isCurrent(token)) finishOperation(ticket)
                    throw e
                } catch (e: Throwable) {
                    if (isCurrent(token)) {
                        finishOperation(ticket) { it.copy(error = e.toUserMessage()) }
                    }
                }
            }
            if (job == null) finishOperation(ticket)
        } else {
            startNow(device, modeId = null)
        }
    }

    fun startNow(device: QzxyDevice, modeId: Int? = null) {
        if (!repo.session.value.isLoggedIn) return
        val ticket = operationGate.begin() ?: return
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
        val job = launchAccountJob { token ->
            try {
                if (device.isBle) {
                    when (
                        val res = repo.startBleMeter(device) { step ->
                            if (isCurrent(token) && operationGate.isOwner(ticket)) {
                                volatile.update { it.copy(busyLabel = step) }
                            }
                        }
                    ) {
                        is QzxyBleStartResult.Started -> {
                            if (!isCurrent(token)) return@launchAccountJob
                            finishOperation(ticket) {
                                it.copy(
                                    message = if (res.resumed) {
                                        "已恢复进行中的蓝牙用水，可随时停止结算"
                                    } else {
                                        "蓝牙水表已开阀，正在计费"
                                    },
                                )
                            }
                        }
                        is QzxyBleStartResult.Recovered -> {
                            if (!isCurrent(token)) return@launchAccountJob
                            if (finishOperation(ticket) { it.copy(message = res.message) }) refreshAll()
                        }
                        is QzxyBleStartResult.Occupied -> {
                            if (!isCurrent(token)) return@launchAccountJob
                            finishOperation(ticket) { it.copy(occupiedPrompt = res) }
                        }
                        is QzxyBleStartResult.Pending -> {
                            // 开阀应答未知：仓库已把订单保存为待确认；这里只释放忙碌并提示，绝不显示为“已开阀/正在计费”。
                            if (!isCurrent(token)) return@launchAccountJob
                            finishOperation(ticket) { it.copy(message = res.message) }
                        }
                    }
                } else {
                    repo.startCloudDevice(device, modeId = modeId)
                    if (!isCurrent(token)) return@launchAccountJob
                    finishOperation(ticket) {
                        it.copy(message = "已开启 ${device.deviceName}")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isCurrent(token)) {
                    finishOperation(ticket) { it.copy(error = e.toUserMessage()) }
                }
            } finally {
                if (isCurrent(token)) finishOperation(ticket)
            }
        }
        if (job == null) finishOperation(ticket)
    }

    fun stopActive() {
        if (!repo.session.value.isLoggedIn) return
        val active = state.value.activeOrder ?: return
        val ticket = operationGate.begin() ?: return
        volatile.update {
            it.copy(
                busy = true,
                busyLabel = if (active.viaBle) "正在连接水表关阀…" else "正在关闭并查询结算…",
                error = null,
                autoDetection = it.autoDetection.copy(checking = false, confirmedStopped = false),
            )
        }
        // 手动停止即使失败，也强制重启侦测；不能因为旧循环已结束而退回“计费运行中”。
        monitorRestart.update { it + 1L }
        val job = launchAccountJob { token ->
            try {
                val msg = if (active.viaBle) {
                    val settle = repo.stopBleMeter(active) { step ->
                        if (isCurrent(token) && operationGate.isOwner(ticket)) {
                            volatile.update { it.copy(busyLabel = step) }
                        }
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
                if (!isCurrent(token)) return@launchAccountJob
                if (finishOperation(ticket) { it.copy(message = msg) }) refreshAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isCurrent(token)) {
                    finishOperation(ticket) { it.copy(error = e.toUserMessage()) }
                }
            } finally {
                if (isCurrent(token)) finishOperation(ticket)
            }
        }
        if (job == null) finishOperation(ticket)
    }

    fun forceStopOccupied(device: QzxyDevice) {
        if (!repo.session.value.isLoggedIn) return
        val ticket = operationGate.begin() ?: return
        volatile.update {
            it.copy(
                busy = true,
                busyLabel = "正在连接水表关阀…",
                occupiedPrompt = null,
                error = null,
            )
        }
        val job = launchAccountJob { token ->
            try {
                val settle = repo.forceStopOccupiedBleMeter(device) { step ->
                    if (isCurrent(token) && operationGate.isOwner(ticket)) {
                        volatile.update { it.copy(busyLabel = step) }
                    }
                }
                if (!isCurrent(token)) return@launchAccountJob
                val baseMsg = formatBleSettleMessage(settle)
                val suffix = if (settle.recordCleared) "，现在可重新一键开水" else "；请靠近水表重试清理，勿重复关阀"
                if (finishOperation(ticket) {
                        it.copy(message = "$baseMsg$suffix")
                    }
                ) {
                    refreshAll()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isCurrent(token)) {
                    finishOperation(ticket) { it.copy(error = e.toUserMessage()) }
                }
            } finally {
                if (isCurrent(token)) finishOperation(ticket)
            }
        }
        if (job == null) finishOperation(ticket)
    }

    /**
     * 待确认蓝牙订单的主动核对（「刷新水表状态」）。
     * 只根据水表可信状态恢复：确认正在出水→转进行中；确认结算→结算清卡；确认未启动→作废清卡；
     * 未知/失败一律保持待确认，绝不作废订单或替用户结束出水。
     */
    fun refreshPendingBle() {
        if (!repo.session.value.isLoggedIn) return
        val active = state.value.activeOrder
            ?.takeIf { it.viaBle && it.blePending != QzxyBlePending.NONE }
            ?: return
        val ticket = operationGate.begin() ?: return
        volatile.update {
            it.copy(
                busy = true,
                busyLabel = "正在连接水表核对状态…",
                error = null,
            )
        }
        val job = launchAccountJob { token ->
            try {
                val res = repo.reconcileBleActiveOrder(active) { step ->
                    if (isCurrent(token) && operationGate.isOwner(ticket)) {
                        volatile.update { it.copy(busyLabel = step) }
                    }
                }
                if (!isCurrent(token)) return@launchAccountJob
                if (finishOperation(ticket) { it.copy(message = res.message) }) refreshAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isCurrent(token)) {
                    finishOperation(ticket) { it.copy(error = e.toUserMessage()) }
                }
            } finally {
                if (isCurrent(token)) finishOperation(ticket)
            }
        }
        if (job == null) finishOperation(ticket)
    }

    private fun formatBleSettleMessage(settle: QzxyRepository.BleSettleOutcome): String = when {
        !settle.recordCleared ->
            "水表已关阀，但本地记录清理未确认；已保留进行中状态，请靠近水表重试并核对账单，切勿重复结算"
        settle.costYuan != null ->
            "已关闭并结算，本次消费 ¥${"%.2f".format(settle.costYuan)}"
        else ->
            "已关闭水表，消费金额将在账单中同步"
    }

    private fun clearCandidateCode(refreshRemaining: Boolean) {
        candidateVersion++
        candidateTimerJob?.cancel()
        candidateTimerJob = null
        volatile.update { state ->
            if (state.candidateCode == null) state else state.copy(candidateCode = null)
        }
        if (refreshRemaining) refreshAll()
    }

    /** Sheet 打开/回到前台时主动校时，避免进程延迟计时晚到期间短暂显示/领取过期码。 */
    fun pruneExpiredCandidateCode() {
        val candidate = volatile.value.candidateCode ?: return
        if (!candidate.isActiveAt(monotonicClockMillis())) {
            clearCandidateCode(refreshRemaining = true)
        }
    }

    private fun installCandidateCode(code: String, remain: Int?) {
        val candidate = issueQzxyCandidateCode(code, remain, monotonicClockMillis())
        volatile.update { it.copy(candidateCode = candidate) }
        val version = ++candidateVersion
        candidateTimerJob?.cancel()
        candidateTimerJob = viewModelScope.launch {
            while (true) {
                val remaining = candidate.remainingValidityMs(monotonicClockMillis())
                if (remaining <= 0L) {
                    val stillCurrent = version == candidateVersion &&
                        volatile.value.candidateCode == candidate
                    if (stillCurrent) {
                        volatile.update { it.copy(candidateCode = null) }
                        candidateTimerJob = null
                        // 服务端钱包里的“剩余换码次数”也同步更新；旧候选码不会复活。
                        refreshAll()
                    }
                    return@launch
                }
                delay(remaining)
            }
        }
    }

    fun generateCandidateCode() {
        if (!repo.session.value.isLoggedIn) return
        val ticket = operationGate.begin() ?: return
        volatile.update { it.copy(busy = true, error = null) }
        val job = launchAccountJob { token ->
            try {
                val (code, remain) = repo.generateCandidateUseCode()
                if (!isCurrent(token)) return@launchAccountJob
                finishOperation(ticket)
                installCandidateCode(code, remain)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isCurrent(token)) finishOperation(ticket) { it.copy(error = e.toUserMessage()) }
            } finally {
                if (isCurrent(token)) finishOperation(ticket)
            }
        }
        if (job == null) finishOperation(ticket)
    }

    fun commitCandidateCode() {
        if (!repo.session.value.isLoggedIn) return
        val candidate = volatile.value.candidateCode ?: return
        if (!candidate.isActiveAt(monotonicClockMillis())) {
            clearCandidateCode(refreshRemaining = true)
            return
        }
        val ticket = operationGate.begin() ?: return
        val code = candidate.code
        volatile.update { it.copy(busy = true, error = null) }
        val job = launchAccountJob { token ->
            try {
                repo.commitUseCode(code)
                if (!isCurrent(token)) return@launchAccountJob
                clearCandidateCode(refreshRemaining = false)
                if (finishOperation(ticket) { it.copy(message = "新使用码已正式生效") }) refreshAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isCurrent(token)) {
                    // 确认失败期间若已到期，立即撤下候选码并重查余量；仍有效则保留供重试。
                    if (!candidate.isActiveAt(monotonicClockMillis())) clearCandidateCode(refreshRemaining = true)
                    finishOperation(ticket) { it.copy(error = e.toUserMessage()) }
                }
            } finally {
                if (isCurrent(token)) finishOperation(ticket)
            }
        }
        if (job == null) finishOperation(ticket)
    }

    fun toggleUseCode(enable: Boolean) {
        if (!repo.session.value.isLoggedIn) return
        val ticket = operationGate.begin() ?: return
        volatile.update { it.copy(busy = true, error = null) }
        val job = launchAccountJob { token ->
            try {
                repo.toggleUseCode(enable)
                if (!isCurrent(token)) return@launchAccountJob
                if (finishOperation(ticket) { it.copy(message = if (enable) "已开启使用码" else "已关闭使用码") }) {
                    refreshAll()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isCurrent(token)) finishOperation(ticket) { it.copy(error = e.toUserMessage()) }
            } finally {
                if (isCurrent(token)) finishOperation(ticket)
            }
        }
        if (job == null) finishOperation(ticket)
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
    var confirmDryerStart by remember { mutableStateOf<Pair<QzxyDevice, QzxyDryerMode>?>(null) }

    fun attemptBack() {
        if (state.activeOrder != null) showActiveExitDialog = true else onBack()
    }

    BackHandler(enabled = state.activeOrder != null) {
        showActiveExitDialog = true
    }

    LifecycleResumeEffect(pendingRechargeRefresh) {
        viewModel.setForeground(true)
        // 后台期间单调计时仍包含系统休眠，回到前台先校时再展示/允许确认。
        viewModel.pruneExpiredCandidateCode()
        if (pendingRechargeRefresh) {
            pendingRechargeRefresh = false
            viewModel.refreshAll()
        }
        onPauseOrDispose { viewModel.setForeground(false) }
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
        } else {
            viewModel.notifyMessage("未授予蓝牙权限，无法连接蓝牙水表")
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

    LaunchedEffect(showUseCodeSheet) {
        if (showUseCodeSheet) viewModel.pruneExpiredCandidateCode()
    }

    DisposableEffect(Unit) {
        onDispose { viewModel.stopBleScan() }
    }

    if (showLogoutDialog) {
        val hasActive = state.activeOrder != null
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text(if (hasActive) "存在未结算订单，暂不可退出" else "退出趣智校园账号？") },
            text = {
                Text(
                    if (hasActive) {
                        "当前有正在使用或待确认的水表订单，直接退出会导致无法结算或退还预扣款。请先停止用水并结算，或在确认水表已关闭后手动清除卡片。"
                    } else {
                        "将清除本地保存的趣智登录状态，下次使用热水需要重新登录。"
                    },
                )
            },
            confirmButton = {
                if (!hasActive) {
                    Button(
                        onClick = {
                            showLogoutDialog = false
                            viewModel.logout()
                        },
                    ) {
                        Text("确认退出")
                    }
                } else {
                    Button(onClick = { showLogoutDialog = false }) {
                        Text("知道了")
                    }
                }
            },
            dismissButton = if (!hasActive) {
                { TextButton(onClick = { showLogoutDialog = false }) { Text("取消") } }
            } else {
                null
            },
        )
    }

    confirmDryerStart?.let { (dryer, mode) ->
        AlertDialog(
            onDismissRequest = { confirmDryerStart = null },
            title = { Text("确认扣款并启动吹风机？") },
            text = {
                Text(
                    "设备：${dryer.deviceName}\n套餐：${mode.modeName}${if (mode.durationMinutes.isNotBlank()) "（约 ${mode.durationMinutes} 分钟）" else ""}\n金额：¥${"%.2f".format(mode.priceYuan)}",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDryerStart = null
                        viewModel.startNow(dryer, modeId = mode.modeId)
                    },
                ) {
                    Text("确认支付启动")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDryerStart = null }) { Text("取消") }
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

    val clearDialogHasPendingBle = state.activeOrder?.blePending?.let { it != QzxyBlePending.NONE } == true
    if (showClearLocalOrderDialog) {
        AlertDialog(
            onDismissRequest = { showClearLocalOrderDialog = false },
            title = { Text("仅清除本机进行中状态？") },
            text = {
                Text(
                    if (clearDialogHasPendingBle) {
                        "当前蓝牙订单结果仍待确认：此操作只会移除本页卡片，不会向水表关阀，不会作废或结算订单。仅在水表已通过其他方式确认关闭时使用；否则请先点「刷新水表状态」。"
                    } else {
                        "此操作只会移除本页显示的计时卡片，不会向水表发送关阀指令。仅在确认水表已通过按键或其他方式关闭时使用。"
                    },
                )
            },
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
        containerColor = appScaffoldContainerColor(),
        snackbarHost = { AppleCenterHudHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("趣智热水") },
                navigationIcon = {
                    AppleGlassBackButton(::attemptBack)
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
                                detection = state.autoDetection.takeIf {
                                    it.activeKey == listOf(
                                        if (active.viaBle) "ble" else "cloud",
                                        active.orderNo,
                                        active.startedAtMillis.toString(),
                                        active.device.macPlain,
                                        active.device.snCode,
                                    ).joinToString("|")
                                } ?: ActiveRunDetection(),
                                onStop = {
                                    if (active.viaBle) withBlePermission { viewModel.stopActive() }
                                    else viewModel.stopActive()
                                },
                                onRefreshState = { withBlePermission { viewModel.refreshPendingBle() } },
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
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            HyperSecondaryButton(
                                onClick = onOpenScan,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            ) {
                                MorphIcon(AppIcons.QrCodeScanner, contentDescription = null, size = 16.dp)
                                Spacer(Modifier.width(4.dp))
                                Text("扫码绑定", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }
                            HyperSecondaryButton(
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
                                Text("附近蓝牙", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }
                            HyperSecondaryButton(
                                onClick = { showUseCodeSheet = true },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            ) {
                                MorphIcon(AppIcons.Key, contentDescription = null, size = 16.dp)
                                Spacer(Modifier.width(4.dp))
                                Text("使用码", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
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
                            val isRunning = state.activeOrder?.device?.macPlain == dev.macPlain
                            val blockedByOther = state.activeOrder != null && !isRunning
                            QzxyDeviceCard(
                                device = dev,
                                busy = state.busy || blockedByOther,
                                isRunning = isRunning,
                                onStart = {
                                    if (dev.isBle) withBlePermission { viewModel.requestStartDevice(dev) }
                                    else viewModel.requestStartDevice(dev)
                                },
                                onToggleBle = { useBle -> viewModel.toggleDeviceBle(dev.macPlain, useBle) },
                                onRemove = { viewModel.removeDevice(dev.macPlain) },
                            )
                        }
                    }

                    // 近期用水账单（合并为单卡分组列表，避免每条账单套独立大卡片造成视觉稀疏）
                    if (state.wallet.bills.isNotEmpty()) {
                        item(key = "bills_group") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                ExpressiveSectionHeader(title = "近期消费账单（${state.wallet.bills.size}）")
                                val bills = state.wallet.bills.take(20)
                                BentoCard(modifier = Modifier.fillMaxWidth()) {
                                    bills.forEachIndexed { idx, bill ->
                                        if (idx > 0) {
                                            HorizontalDivider(
                                                modifier = Modifier.padding(vertical = 10.dp),
                                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                            )
                                        }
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
                        HyperInlineAction(
                            onClick = viewModel::startBleScan,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.primary,
                        ) {
                            Text("重新扫描")
                        }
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
                            shape = RoundedCornerShape(AppRadii.Nested),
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
                                onCopy = { context.copyPlainText("use_code", code) },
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
                    HyperSecondaryButton(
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
                        onClick = { confirmDryerStart = dryer to m },
                        shape = RoundedCornerShape(AppRadii.Nested),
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
        HyperTextField(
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
                HyperTextField(
                    value = smsCode,
                    onValueChange = { smsCode = it.filter(Char::isDigit).take(6) },
                    label = { Text("短信验证码") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                HyperSecondaryButton(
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
            HyperTextField(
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
    detection: ActiveRunDetection,
    onStop: () -> Unit,
    onRefreshState: () -> Unit,
    onClearLocal: () -> Unit,
) {
    var elapsedSec by remember(active.startedAtMillis) {
        mutableLongStateOf(((System.currentTimeMillis() - active.startedAtMillis) / 1000L).coerceAtLeast(0L))
    }
    val pending = active.blePending
    val autoStopped = detection.confirmedStopped && pending == QzxyBlePending.NONE
    LaunchedEffect(active.startedAtMillis, autoStopped) {
        if (autoStopped) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            elapsedSec = ((System.currentTimeMillis() - active.startedAtMillis) / 1000L).coerceAtLeast(0L)
        }
    }
    val mm = elapsedSec / 60L
    val ss = elapsedSec % 60L
    val pendingHint: String? = when (pending) {
        QzxyBlePending.NONE -> null
        QzxyBlePending.START_UNCONFIRMED ->
            "未收到水表开阀应答，水表可能已开始出水。请靠近水表刷新状态；若正在出水，可直接停止用水并结算。"
        QzxyBlePending.STOP_UNCONFIRMED ->
            "未收到水表关阀应答，水表可能仍在出水。请靠近水表刷新状态，或重新停止用水并结算。"
        QzxyBlePending.START_AND_STOP_UNCONFIRMED ->
            "开阀与关阀均未收到水表确认，水表可能仍在出水。请靠近水表刷新状态，或重新停止用水并结算。"
    }
    val subtitle = when {
        autoStopped -> "已检测到设备关闭 · 请手动核对并结算"
        pending == QzxyBlePending.START_UNCONFIRMED -> "开阀结果待确认（可能已出水）"
        pending == QzxyBlePending.STOP_UNCONFIRMED -> "关阀结果待确认（可能仍在出水）"
        pending == QzxyBlePending.START_AND_STOP_UNCONFIRMED -> "开/关阀结果待确认（可能仍在出水）"
        pending != QzxyBlePending.NONE -> "结果待确认"
        active.viaBle -> "蓝牙水表使用中（已保存进度）"
        else -> "正在用水中"
    }
    val detectionNote = when {
        autoStopped -> ""
        detection.checking -> " · 正在自动检测…"
        detection.lastObservation == ActiveRunObservation.UNKNOWN -> " · 检测暂不可用，稍后重试"
        detection.lastObservation == ActiveRunObservation.RUNNING -> " · 自动检测已开启"
        else -> ""
    }

    BentoCard(
        modifier = Modifier.fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (autoStopped) {
                MorphIcon(
                    icon = AppIcons.CheckCircle,
                    contentDescription = "设备已停止",
                    tint = MaterialTheme.colorScheme.primary,
                    size = 18.dp,
                    active = false,
                )
            } else {
                LivePulseDot(color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(active.device.deviceName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = subtitle + detectionNote,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = when {
                    pendingHint != null -> "待确认"
                    autoStopped -> "已停止"
                    else -> "%02d:%02d".format(mm, ss)
                },
                style = if (pendingHint != null || autoStopped) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall.tabular(),
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
            )
        }
        if (pendingHint != null) {
            Spacer(Modifier.height(10.dp))
            Text(pendingHint, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(12.dp))
            if (busy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(busyLabel ?: "正在核对水表状态…", style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onRefreshState,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("刷新状态", maxLines = 1, softWrap = false)
                }
                HyperSecondaryButton(
                    onClick = onStop,
                    enabled = !busy,
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("停止并结算", maxLines = 1, softWrap = false)
                }
            }
        } else {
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
                    Text(if (autoStopped) "核对并结算本次用水" else "停止用水并结算")
                }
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
                Text(if (autoStopped) "已完成核对？清除卡片" else "已在别处关闭？清除卡片", style = MaterialTheme.typography.labelSmall)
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
                shape = RoundedCornerShape(AppRadii.Control),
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
