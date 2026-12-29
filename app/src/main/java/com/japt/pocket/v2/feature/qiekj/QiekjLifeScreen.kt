package com.japt.pocket.v2.feature.qiekj

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.activity.compose.BackHandler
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
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperInlineAction
import com.japt.pocket.v2.core.designsystem.HyperTextField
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
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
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
import com.japt.pocket.v2.core.usage.ActiveRunDetection
import com.japt.pocket.v2.core.usage.ActiveRunObservation
import com.japt.pocket.v2.core.usage.StopConfirmationEvidence
import com.japt.pocket.v2.core.usage.activeProbeDelayMs
import com.japt.pocket.v2.core.usage.advanceStopEvidence
import com.japt.pocket.v2.core.usage.resumeStopEvidence
import com.japt.pocket.v2.data.qiekj.QiekjAccountInfo
import com.japt.pocket.v2.data.qiekj.QiekjActiveRun
import com.japt.pocket.v2.data.qiekj.QiekjCachedSnapshot
import com.japt.pocket.v2.data.qiekj.QiekjCategory
import com.japt.pocket.v2.data.qiekj.QiekjDevice
import com.japt.pocket.v2.data.qiekj.QiekjInspectResult
import com.japt.pocket.v2.data.qiekj.QiekjOrderItem
import com.japt.pocket.v2.data.qiekj.QiekjOperationLogic
import com.japt.pocket.v2.data.qiekj.QiekjPaymentStatus
import com.japt.pocket.v2.data.qiekj.QiekjPendingPrepay
import com.japt.pocket.v2.data.qiekj.QiekjRepository
import com.japt.pocket.v2.data.qiekj.QiekjSigner
import com.japt.pocket.v2.data.qiekj.QiekjSkuOption
import com.japt.pocket.v2.data.qiekj.QiekjStopStatus
import com.japt.pocket.v2.data.qiekj.QiekjWaterStopResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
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

data class QiekjUiState(
    val loggedIn: Boolean = false,
    val snapshot: QiekjCachedSnapshot = QiekjCachedSnapshot(),
    val loading: Boolean = false,
    val busy: Boolean = false,
    val busyLabel: String? = null,
    val activeRun: QiekjActiveRun? = null,
    val pendingPayOrderNo: String? = null,
    val pendingPayStatus: QiekjPaymentStatus? = null,
    val pendingPayMessage: String? = null,
    val unpaidOrder: QiekjInspectResult.UnpaidOrder? = null,
    val inspectingDevice: QiekjDevice? = null,
    val inspectingSkus: List<QiekjSkuOption> = emptyList(),
    val autoDetection: ActiveRunDetection = ActiveRunDetection(),
    val error: String? = null,
    val message: String? = null,
)

private data class QiekjVolatile(
    val loading: Boolean = false,
    val busy: Boolean = false,
    val busyLabel: String? = null,
    val pendingPayOrderNo: String? = null,
    val pendingPayStatus: QiekjPaymentStatus? = null,
    val pendingPayMessage: String? = null,
    val unpaidOrder: QiekjInspectResult.UnpaidOrder? = null,
    val inspectingDevice: QiekjDevice? = null,
    val inspectingSkus: List<QiekjSkuOption> = emptyList(),
    val autoDetection: ActiveRunDetection = ActiveRunDetection(),
    val error: String? = null,
    val message: String? = null,
)

private fun qiekjActiveMonitorKey(run: QiekjActiveRun?): String? = run?.let {
    listOf(
        it.device.category.code,
        it.skuId,
        it.orderNo,
        it.startedAtMillis.toString(),
        it.device.goodsId,
        it.device.sn,
        it.ownerFingerprint,
    ).joinToString("|")
}

@HiltViewModel
class QiekjLifeViewModel @Inject constructor(
    private val repo: QiekjRepository,
) : ViewModel() {

    private val volatile = MutableStateFlow(QiekjVolatile())
    private val foreground = MutableStateFlow(false)
    private val monitorRestart = MutableStateFlow(0L)
    private var refreshJob: Job? = null
    /** 自动对账出现异常后，同一活跃单不因页面重启而反复自动尝试；用户仍可手动核对。 */
    private var autoReconcileBlockedKey: String? = null
    private var autoReconcileJob: Job? = null
    private var activeOpJob: Job? = null
    private val opLock = Any()
    private var opTicket = 0L
    private var opActiveTicket = 0L

    private fun tryBeginBusy(
        busyLabel: String? = null,
        transform: (QiekjVolatile) -> QiekjVolatile = { it },
    ): Long? {
        val ticket = synchronized(opLock) {
            if (opActiveTicket != 0L || volatile.value.busy) return null
            opTicket += 1L
            opActiveTicket = opTicket
            opActiveTicket
        }
        volatile.update { transform(it.copy(busy = true, busyLabel = busyLabel, error = null)) }
        return ticket
    }

    private fun finishBusy(ticket: Long, transform: (QiekjVolatile) -> QiekjVolatile = { it }) {
        val owned = synchronized(opLock) {
            if (opActiveTicket == ticket) {
                opActiveTicket = 0L
                true
            } else {
                false
            }
        }
        if (owned) {
            volatile.update { transform(it.copy(busy = false, busyLabel = null)) }
        }
    }

    private fun resetOperations() {
        refreshJob?.cancel()
        refreshJob = null
        autoReconcileJob?.cancel()
        autoReconcileJob = null
        activeOpJob?.cancel()
        activeOpJob = null
        autoReconcileBlockedKey = null
        synchronized(opLock) { opActiveTicket = 0L }
    }

    val state: StateFlow<QiekjUiState> = combine(
        repo.loggedIn,
        repo.observeSnapshot(),
        repo.observeActiveRun(),
        repo.observePendingPrepay(),
        volatile,
    ) { loggedIn, snapshot, activeRun, pendingWal, v ->
        val effectivePendingOrderNo = v.pendingPayOrderNo ?: pendingWal?.orderNo?.takeIf { it.isNotBlank() }
        val effectivePendingStatus = v.pendingPayStatus ?: pendingWal?.paymentStatus
        val effectivePendingMessage = v.pendingPayMessage ?: pendingWal?.message?.takeIf { it.isNotBlank() }
        QiekjUiState(
            loggedIn = loggedIn,
            snapshot = snapshot,
            loading = v.loading,
            busy = v.busy,
            busyLabel = v.busyLabel,
            activeRun = activeRun,
            pendingPayOrderNo = effectivePendingOrderNo,
            pendingPayStatus = effectivePendingStatus,
            pendingPayMessage = effectivePendingMessage,
            unpaidOrder = v.unpaidOrder,
            inspectingDevice = v.inspectingDevice,
            inspectingSkus = v.inspectingSkus,
            autoDetection = v.autoDetection.takeIf { it.activeKey == qiekjActiveMonitorKey(activeRun) }
                ?: ActiveRunDetection(activeKey = qiekjActiveMonitorKey(activeRun)),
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
        monitorActiveRun()
    }

    fun setForeground(visible: Boolean) {
        if (foreground.value == visible) return
        foreground.value = visible
        if (!visible && !volatile.value.autoDetection.confirmedStopped) {
            volatile.update { it.copy(autoDetection = ActiveRunDetection()) }
        }
    }

    /**
     * 自动检测只读同步设备工作状态：仅饮水机/淋浴、页面位于前台、未在手动操作且账号未切换时运行。
     * 连续两次明确停止才确认；确认后先只读复核，再自动核对/结算账单。
     * 网络/解析异常或未知状态退避重试，绝不自动发送远程停水指令。
     */
    private fun monitorActiveRun() {
        viewModelScope.launch {
            combine(
                repo.loggedIn,
                repo.observeActiveRun(),
                foreground,
                monitorRestart,
            ) { loggedIn, run, visible, _ -> Triple(loggedIn, run, visible) }
                .collectLatest { (loggedIn, run, visible) ->
                val key = qiekjActiveMonitorKey(run)
                if (!loggedIn || run == null) {
                    volatile.update { it.copy(autoDetection = ActiveRunDetection(activeKey = key)) }
                    return@collectLatest
                }
                if (!visible) {
                    // 退到后台只暂停探测；已连续确认的“设备已停止”保留。
                    val retained = volatile.value.autoDetection.takeIf {
                        it.confirmedStopped && it.activeKey == key
                    }
                    volatile.update { it.copy(autoDetection = retained ?: ActiveRunDetection(activeKey = key)) }
                    return@collectLatest
                }
                val category = run.device.category
                if ((category != QiekjCategory.WATER && category != QiekjCategory.SHOWER) || run.skuId.isBlank()) {
                    volatile.update { it.copy(autoDetection = ActiveRunDetection(activeKey = key)) }
                    return@collectLatest
                }
                val epoch = repo.currentAccountEpoch()
                fun stillCurrent(): Boolean = repo.loggedIn.value && repo.currentAccountEpoch() == epoch
                // 先从切后台前保留的 autoDetection 恢复已确认停止证据，再初始化本次探测状态。
                var evidence = resumeStopEvidence(volatile.value.autoDetection, key)
                volatile.update {
                    it.copy(
                        autoDetection = ActiveRunDetection(
                            activeKey = key,
                            confirmedStopped = evidence.confirmedStopped,
                        ),
                    )
                }
                var consecutiveUnknowns = 0
                var autoReconcileHandled = autoReconcileBlockedKey == key
                while (stillCurrent() && volatile.value.autoDetection.activeKey == key) {
                    if (volatile.value.busy) {
                        evidence = StopConfirmationEvidence()
                        autoReconcileHandled = autoReconcileBlockedKey == key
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
                        repo.probeWaterOrShowerObservation(run)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        ActiveRunObservation.UNKNOWN
                    }
                    if (!stillCurrent()) break
                    evidence = advanceStopEvidence(evidence, observation)
                    if (observation == ActiveRunObservation.RUNNING && autoReconcileBlockedKey == key) {
                        autoReconcileBlockedKey = null
                        autoReconcileHandled = false
                    }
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
                    if (evidence.confirmedStopped && !run.stopPendingConfirmation && !autoReconcileHandled &&
                        autoReconcileJob?.isActive != true
                    ) {
                        autoReconcileHandled = true
                        startAutomaticReconcile(run, key, epoch) { stillCurrent() }
                    }
                    delay(activeProbeDelayMs(observation, consecutiveUnknowns))
                }
            }
        }
    }

    /**
     * 自动核对独立于只读探测的 collectLatest 运行，避免刷新快照、切入后台或重新收集状态时把结算协程取消在半途。
     * busy 在启动前同步占位，确保手动/自动结算仍互斥；任务无论结束、失败或取消都释放自己占用的 busy。
     */
    private fun startAutomaticReconcile(run: QiekjActiveRun, key: String?, epoch: Long, stillCurrent: () -> Boolean) {
        val ticket = tryBeginBusy(busyLabel = "设备已停止，正在核对账单…") ?: return
        autoReconcileJob = viewModelScope.launch {
            var retryReadOnlyProbe = false
            try {
                val res = repo.reconcileStoppedWaterOrShower(run) { step ->
                    if (stillCurrent()) {
                        volatile.update { state ->
                            if (state.autoDetection.activeKey == key) state.copy(busyLabel = step) else state
                        }
                    }
                }
                if (!stillCurrent() || volatile.value.autoDetection.activeKey != key) return@launch
                if (res == null) {
                    // 复核时设备又运行或状态不明：不发停止指令，恢复只读观察。
                    retryReadOnlyProbe = true
                } else {
                    applyStopResult(res)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (stillCurrent()) {
                    // 自动对账异常后不循环重试；保留活跃单，用户仍可手动核对。
                    autoReconcileBlockedKey = key
                    volatile.update { it.copy(error = e.toUserMessage()) }
                }
            } finally {
                finishBusy(ticket)
                if (retryReadOnlyProbe && stillCurrent()) monitorRestart.update { it + 1L }
            }
        }
    }

    fun consumeMessage() = volatile.update { it.copy(message = null) }
    fun clearPendingPayOrder() {
        volatile.update {
            it.copy(pendingPayOrderNo = null, pendingPayStatus = null, pendingPayMessage = null, unpaidOrder = null)
        }
        viewModelScope.launch { repo.clearPendingPrepay() }
    }
    /** 仅当订单明确未扣款（REJECTED）时从支付宝充值返回自动清提示；CONFIRMED/UNCERTAIN 必须保留供核对。 */
    fun onReturnFromRecharge() {
        val st = state.value.pendingPayStatus
        if (st == QiekjPaymentStatus.REJECTED || (st == null && state.value.unpaidOrder != null)) {
            clearPendingPayOrder()
        }
        refresh()
    }
    fun dismissSkuPicker() = volatile.update { it.copy(inspectingDevice = null, inspectingSkus = emptyList()) }
    fun currentToken(): String? = repo.currentToken()

    fun clearLocalActiveRun() {
        viewModelScope.launch {
            val cleared = repo.clearLocalActiveRun()
            volatile.update {
                it.copy(message = if (cleared) "已清除本机运行状态" else "账号已切换或登录状态已变化，未清除运行状态")
            }
        }
    }

    fun notifyMessage(msg: String) = volatile.update { it.copy(message = msg) }

    fun sendSms(phone: String, onSent: () -> Unit) {
        val ticket = tryBeginBusy() ?: return
        activeOpJob = viewModelScope.launch {
            try {
                repo.sendSmsCode(phone)
                finishBusy(ticket) { it.copy(message = "胖乖验证码已发送，请查收短信") }
                onSent()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                finishBusy(ticket) { it.copy(error = e.toUserMessage()) }
            } finally {
                finishBusy(ticket)
            }
        }
    }

    fun loginSms(phone: String, code: String) {
        val ticket = tryBeginBusy() ?: return
        activeOpJob = viewModelScope.launch {
            try {
                repo.loginWithSms(phone, code)
                finishBusy(ticket)
                volatile.value = QiekjVolatile(message = "已登录胖乖生活，正在同步账号与设备")
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                finishBusy(ticket) { it.copy(error = e.toUserMessage()) }
            } finally {
                finishBusy(ticket)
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
        resetOperations()
        viewModelScope.launch {
            try {
                repo.saveToken(clean)
                // 换号即丢弃上一账号的提示、待核对订单和待支付卡片。
                volatile.value = QiekjVolatile(message = "已导入登录 Token，正在同步账号数据")
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.value = QiekjVolatile(error = e.toUserMessage())
            }
        }
    }

    fun logout() {
        resetOperations()
        viewModelScope.launch {
            repo.logout()
            volatile.value = QiekjVolatile(message = "已退出胖乖生活账号")
        }
    }

    /** 返回本次真实仪表盘刷新的 Job；未登录或已有请求在途时不产生任务。 */
    fun refresh(): Job? {
        if (!repo.loggedIn.value || refreshJob?.isActive == true) return null
        val job = viewModelScope.launch {
            val epoch = repo.currentAccountEpoch()
            volatile.update { it.copy(loading = true, error = null) }
            try {
                repo.refreshDashboard()
                if (repo.currentAccountEpoch() == epoch) volatile.update { it.copy(loading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (repo.currentAccountEpoch() == epoch) volatile.update { it.copy(loading = false, error = e.toUserMessage()) }
            }
        }
        refreshJob = job
        return job
    }

    fun dailySignIn() {
        val ticket = tryBeginBusy() ?: return
        val epoch = repo.currentAccountEpoch()
        activeOpJob = viewModelScope.launch {
            try {
                val msg = repo.doDailySignIn()
                if (repo.currentAccountEpoch() == epoch) finishBusy(ticket) { it.copy(message = msg) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (repo.currentAccountEpoch() == epoch) finishBusy(ticket) { it.copy(error = e.toUserMessage()) }
            } finally {
                finishBusy(ticket)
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
            val tip = "请先登录胖乖账号或导入 Token 后再扫码添加设备"
            volatile.update { it.copy(error = tip, message = tip) }
            return
        }
        val ticket = tryBeginBusy(busyLabel = "正在识别胖乖设备…") ?: return
        val epoch = repo.currentAccountEpoch()
        activeOpJob = viewModelScope.launch {
            try {
                val dev = repo.scanAndAddDevice(raw)
                if (repo.currentAccountEpoch() == epoch) finishBusy(ticket) { it.copy(message = "已收藏设备：${dev.goodsName}") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val err = e.toUserMessage()
                if (repo.currentAccountEpoch() == epoch) finishBusy(ticket) { it.copy(error = err, message = err) }
            } finally {
                finishBusy(ticket)
            }
        }
    }

    fun removeDevice(goodsId: String) {
        val epoch = repo.currentAccountEpoch()
        viewModelScope.launch {
            repo.removeDevice(goodsId)
            if (repo.currentAccountEpoch() == epoch) volatile.update { it.copy(message = "已从常用列表移除该设备") }
        }
    }

    fun openDeviceControl(device: QiekjDevice) {
        val ticket = tryBeginBusy(busyLabel = "正在读取设备状态…") { it.copy(unpaidOrder = null) } ?: return
        val epoch = repo.currentAccountEpoch()
        activeOpJob = viewModelScope.launch {
            try {
                when (
                    val res = repo.inspectDevice(device) { step ->
                        if (repo.currentAccountEpoch() == epoch) volatile.update { it.copy(busyLabel = step) }
                    }
                ) {
                    is QiekjInspectResult.Ready -> {
                        if (repo.currentAccountEpoch() == epoch) {
                            finishBusy(ticket) {
                                it.copy(
                                    inspectingDevice = res.device,
                                    inspectingSkus = res.skus,
                                )
                            }
                        }
                    }
                    is QiekjInspectResult.UnpaidOrder -> {
                        if (repo.currentAccountEpoch() == epoch) {
                            finishBusy(ticket) {
                                val sameUncertain = it.pendingPayOrderNo == res.orderNo && it.pendingPayStatus == QiekjPaymentStatus.UNCERTAIN
                                it.copy(
                                    unpaidOrder = res,
                                    pendingPayOrderNo = res.orderNo.ifBlank { it.pendingPayOrderNo },
                                    pendingPayStatus = if (sameUncertain) QiekjPaymentStatus.UNCERTAIN else null,
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (repo.currentAccountEpoch() == epoch) finishBusy(ticket) { it.copy(error = e.toUserMessage()) }
            } finally {
                finishBusy(ticket)
            }
        }
    }

    fun settleUnpaidOrderNow() {
        val unpaid = volatile.value.unpaidOrder ?: return
        if (state.value.pendingPayStatus == QiekjPaymentStatus.UNCERTAIN) {
            volatile.update { it.copy(message = "支付结果待核对，请勿重复支付") }
            return
        }
        val ticket = tryBeginBusy(busyLabel = "正在尝试小票/余额自动结清订单…") ?: return
        val epoch = repo.currentAccountEpoch()
        activeOpJob = viewModelScope.launch {
            try {
                val result = repo.settleUnpaidOrder(unpaid.orderNo, unpaid.orderId)
                if (repo.currentAccountEpoch() != epoch) return@launch
                when (result.status) {
                    QiekjPaymentStatus.CONFIRMED -> {
                        finishBusy(ticket) {
                            it.copy(
                                unpaidOrder = null,
                                pendingPayOrderNo = null,
                                pendingPayStatus = null,
                                pendingPayMessage = null,
                                message = "未支付订单已结清，正在重新读取设备档位…",
                            )
                        }
                        refresh()
                        openDeviceControl(unpaid.device)
                    }
                    QiekjPaymentStatus.REJECTED -> {
                        finishBusy(ticket) {
                            it.copy(
                                pendingPayStatus = QiekjPaymentStatus.REJECTED,
                                pendingPayMessage = result.message,
                                message = "${result.message.ifBlank { "小票/余额暂不足以自动结清" }}。订单尚未扣款，可点下方「支付宝直付该订单」完成付款",
                            )
                        }
                    }
                    QiekjPaymentStatus.UNCERTAIN -> {
                        finishBusy(ticket) {
                            it.copy(
                                pendingPayStatus = QiekjPaymentStatus.UNCERTAIN,
                                pendingPayMessage = result.message,
                                message = "支付结果待核对：${result.message.ifBlank { "请勿重复支付" }}。请先核对订单，不要连续点击支付",
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (repo.currentAccountEpoch() == epoch) {
                    finishBusy(ticket) { it.copy(error = e.toUserMessage()) }
                }
            } finally {
                finishBusy(ticket)
            }
        }
    }

    private fun applyPrepayOutcome(ticket: Long, outcome: QiekjRepository.PrepayOutcome, deviceName: String? = null) {
        if (outcome.paidAndStarted) {
            finishBusy(ticket) {
                it.copy(
                    pendingPayOrderNo = null,
                    pendingPayStatus = null,
                    pendingPayMessage = null,
                    error = null,
                    message = "已扣款并启动${deviceName?.let { name -> " $name" }.orEmpty()}（订单 ${outcome.orderNo}）",
                )
            }
            refresh()
        } else {
            finishBusy(ticket) {
                it.copy(
                    pendingPayOrderNo = outcome.orderNo.ifBlank { it.pendingPayOrderNo },
                    pendingPayStatus = outcome.paymentStatus,
                    pendingPayMessage = outcome.message,
                    error = null,
                    message = outcome.message.ifBlank {
                        if (outcome.paymentStatus == QiekjPaymentStatus.CONFIRMED) "已扣款，但启动结果待核对，请勿重复支付" else "订单待支付，请核对后再处理"
                    },
                )
            }
        }
    }

    /** 仅用于上一轮“明确未扣款”的待支付订单；由用户手动点击触发一次。 */
    fun retryPendingPayment(orderNo: String) {
        if (orderNo.isBlank()) return
        val status = state.value.pendingPayStatus
        if (status != QiekjPaymentStatus.REJECTED) {
            volatile.update { it.copy(message = "当前订单支付结果待核对或已扣款，请勿重复支付，请先核对订单状态") }
            return
        }
        val ticket = tryBeginBusy(busyLabel = "正在手动重试余额/小票支付…") ?: return
        val epoch = repo.currentAccountEpoch()
        activeOpJob = viewModelScope.launch {
            try {
                val outcome = repo.retryPendingPayment(orderNo)
                if (repo.currentAccountEpoch() != epoch) return@launch
                applyPrepayOutcome(ticket, outcome)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (repo.currentAccountEpoch() == epoch) {
                    finishBusy(ticket) { it.copy(error = e.toUserMessage()) }
                }
            } finally {
                finishBusy(ticket)
            }
        }
    }

    /** 已扣款但启动未确认时，由用户手动核对设备并按需补发启动；此方法绝不调用支付接口。 */
    fun retryPrepayStart(orderNo: String) {
        if (orderNo.isBlank()) return
        if (state.value.pendingPayStatus != QiekjPaymentStatus.CONFIRMED) return
        val ticket = tryBeginBusy(busyLabel = "正在核对设备启动状态…") ?: return
        val epoch = repo.currentAccountEpoch()
        activeOpJob = viewModelScope.launch {
            try {
                val outcome = repo.retryPrepayStart(orderNo)
                if (repo.currentAccountEpoch() != epoch) return@launch
                applyPrepayOutcome(ticket, outcome)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (repo.currentAccountEpoch() == epoch) {
                    finishBusy(ticket) { it.copy(error = e.toUserMessage()) }
                }
            } finally {
                finishBusy(ticket)
            }
        }
    }

    fun startDevice(device: QiekjDevice, sku: QiekjSkuOption) {
        if (!sku.available) {
            volatile.update { it.copy(message = "该档位当前暂不可用，请选择其他可用档位") }
            return
        }
        if (QiekjOperationLogic.blocksAfterpayStart(state.value.activeRun, device)) {
            volatile.update { it.copy(message = QiekjOperationLogic.ACTIVE_AFTERPAY_BLOCK_MESSAGE) }
            return
        }
        val ticket = tryBeginBusy(
            busyLabel = if (device.category.isPrepay) "正在创建订单并支付启动…" else "正在解锁设备…",
        ) {
            it.copy(inspectingDevice = null, inspectingSkus = emptyList())
        } ?: return
        val epoch = repo.currentAccountEpoch()
        activeOpJob = viewModelScope.launch {
            try {
                if (device.category.isPrepay) {
                    val outcome = repo.startPrepayDevice(device, sku)
                    if (repo.currentAccountEpoch() != epoch) return@launch
                    applyPrepayOutcome(ticket, outcome, device.goodsName)
                } else {
                    repo.startWaterOrShower(device, sku) { step ->
                        if (repo.currentAccountEpoch() == epoch) volatile.update { it.copy(busyLabel = step) }
                    }
                    if (repo.currentAccountEpoch() != epoch) return@launch
                    finishBusy(ticket) {
                        it.copy(message = "已解锁 ${device.goodsName}，用完后请及时点击结束出水")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (repo.currentAccountEpoch() == epoch) {
                    finishBusy(ticket) { it.copy(error = e.toUserMessage()) }
                }
            } finally {
                finishBusy(ticket)
            }
        }
    }

    fun stopActiveWaterOrShower() {
        val run = state.value.activeRun ?: return
        val ticket = tryBeginBusy(busyLabel = "正在结束出水…") {
            it.copy(autoDetection = it.autoDetection.copy(checking = false, confirmedStopped = false))
        } ?: return
        // 手动停止可能被业务拒绝；重启侦测，避免已确认设备停止的界面永久卡回普通运行态。
        monitorRestart.update { it + 1L }
        val epoch = repo.currentAccountEpoch()
        activeOpJob = viewModelScope.launch {
            try {
                val res = repo.stopWaterOrShower(run) { step ->
                    if (repo.currentAccountEpoch() == epoch) volatile.update { it.copy(busyLabel = step) }
                }
                if (repo.currentAccountEpoch() != epoch) return@launch
                finishBusy(ticket)
                applyStopResult(res)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (repo.currentAccountEpoch() == epoch) {
                    finishBusy(ticket) { it.copy(error = e.toUserMessage()) }
                }
            } finally {
                finishBusy(ticket)
            }
        }
    }

    /** 待核对卡片手动核对：只读查询设备与订单，仍在出水则解锁停水，已结清则自动清卡。 */
    fun reconcilePendingStop() {
        val run = state.value.activeRun?.takeIf { it.stopPendingConfirmation } ?: return
        val ticket = tryBeginBusy(busyLabel = "正在核对设备与账单状态…") ?: return
        val epoch = repo.currentAccountEpoch()
        activeOpJob = viewModelScope.launch {
            try {
                val res = repo.reconcilePendingStop(run) { step ->
                    if (repo.currentAccountEpoch() == epoch) volatile.update { it.copy(busyLabel = step) }
                }
                if (repo.currentAccountEpoch() != epoch) return@launch
                finishBusy(ticket)
                applyStopResult(res)
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (repo.currentAccountEpoch() == epoch) {
                    finishBusy(ticket) { it.copy(error = e.toUserMessage()) }
                }
            } finally {
                finishBusy(ticket)
            }
        }
    }

    /** 手动停止与自动对账共用同一套结果落盘和待支付提示，避免两条路径语义漂移。 */
    private fun applyStopResult(res: QiekjWaterStopResult) {
        val msg = when (res.status) {
            QiekjStopStatus.SETTLED ->
                if (!res.payPriceYuan.isNullOrBlank()) "已结束出水并结算，本次消费 ¥${res.payPriceYuan}" else "已结束出水并结算"
            QiekjStopStatus.UNPAID -> res.message.ifBlank {
                "已结束出水，订单 ${res.orderNo} 尚未自动扣款，可手动重试或使用支付宝直付"
            } + res.orderNo.takeIf { it.isNotBlank() }?.let { "（订单 $it）" }.orEmpty()
            QiekjStopStatus.ORDER_CLOSED -> res.message.ifBlank { "设备已停止，账单已关闭或退款，未扣款" }
            QiekjStopStatus.PAYMENT_UNCERTAIN, QiekjStopStatus.BILL_PENDING, QiekjStopStatus.STOP_UNCERTAIN ->
                res.message.ifBlank { "停止或结算结果待核对，已保留活跃订单，请勿重复停止或支付" }
        }
        val keepPendingPay = res.status == QiekjStopStatus.UNPAID || res.status == QiekjStopStatus.PAYMENT_UNCERTAIN
        val clearPendingPay = res.status == QiekjStopStatus.SETTLED || res.status == QiekjStopStatus.ORDER_CLOSED
        val pendingStatus = when (res.status) {
            QiekjStopStatus.UNPAID -> QiekjPaymentStatus.REJECTED
            QiekjStopStatus.PAYMENT_UNCERTAIN -> QiekjPaymentStatus.UNCERTAIN
            else -> null
        }
        volatile.update {
            it.copy(
                busy = false,
                busyLabel = null,
                pendingPayOrderNo = when {
                    keepPendingPay && res.orderNo.isNotBlank() -> res.orderNo
                    clearPendingPay -> null
                    else -> it.pendingPayOrderNo
                },
                pendingPayStatus = when {
                    keepPendingPay -> pendingStatus
                    clearPendingPay -> null
                    else -> it.pendingPayStatus
                },
                pendingPayMessage = when {
                    keepPendingPay -> msg
                    clearPendingPay -> null
                    else -> it.pendingPayMessage
                },
                error = null,
                message = msg,
            )
        }
        if (res.activeCleared) refresh()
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
    var showClearLocalRunDialog by remember { mutableStateOf(false) }
    var confirmPrepayStart by remember { mutableStateOf<Pair<QiekjDevice, QiekjSkuOption>?>(null) }

    fun attemptBack() {
        if (state.activeRun != null) showActiveExitDialog = true else onBack()
    }

    BackHandler(enabled = state.activeRun != null) {
        showActiveExitDialog = true
    }

    LifecycleResumeEffect(pendingRechargeRefresh) {
        viewModel.setForeground(true)
        if (pendingRechargeRefresh) {
            pendingRechargeRefresh = false
            viewModel.onReturnFromRecharge()
        }
        onPauseOrDispose { viewModel.setForeground(false) }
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
        val hasPendingFinancial = state.activeRun != null || state.pendingPayOrderNo != null
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text(if (hasPendingFinancial) "存在未结清/运行中订单" else "退出胖乖生活账号？") },
            text = {
                Text(
                    if (hasPendingFinancial) {
                        "当前有正在运行或待核对的订单，直接退出可能导致无法停止出水或丢失支付核对记录。请先处理完毕后再退出。"
                    } else {
                        "将清除本地保存的胖乖登录状态，下次使用需要重新登录。"
                    },
                )
            },
            confirmButton = {
                if (!hasPendingFinancial) {
                    Button(
                        onClick = {
                            showLogoutDialog = false
                            viewModel.logout()
                        },
                    ) {
                        Text("确认退出")
                    }
                } else {
                    Button(onClick = { showLogoutDialog = false }) { Text("知道了") }
                }
            },
            dismissButton = if (!hasPendingFinancial) {
                { TextButton(onClick = { showLogoutDialog = false }) { Text("取消") } }
            } else {
                null
            },
        )
    }

    confirmPrepayStart?.let { (dev, sku) ->
        AlertDialog(
            onDismissRequest = { confirmPrepayStart = null },
            title = { Text("确认支付并启动设备？") },
            text = {
                Text(
                    "设备：${dev.goodsName}\n档位：${sku.name}${if (sku.durationLabel.isNotBlank()) "（${sku.durationLabel}）" else ""}\n金额：¥${sku.priceYuan}${sku.billingUnit}",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmPrepayStart = null
                        viewModel.startDevice(dev, sku)
                    },
                ) {
                    Text("确认支付启动")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmPrepayStart = null }) { Text("取消") }
            },
        )
    }

    if (showActiveExitDialog) {
        AlertDialog(
            onDismissRequest = { showActiveExitDialog = false },
            title = { Text("当前设备正在运行中") },
            text = { Text("离开后进行中卡片仍会保存在本页，回来即可继续结束出水；建议用完后及时点「结束出水」。") },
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

    if (showClearLocalRunDialog) {
        AlertDialog(
            onDismissRequest = { showClearLocalRunDialog = false },
            title = { Text("仅清除本机运行状态？") },
            text = { Text("此操作只会移除本页显示的计时卡片，不会向设备发送停水指令。仅在确认设备已自动或通过官方胖乖停止后使用。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearLocalRunDialog = false
                        viewModel.clearLocalActiveRun()
                    },
                ) {
                    Text("确认清除")
                }
            },
            dismissButton = {
                Button(onClick = { showClearLocalRunDialog = false }) { Text("取消") }
            },
        )
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        snackbarHost = { AppleCenterHudHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("胖乖生活") },
                navigationIcon = {
                    AppleGlassBackButton(::attemptBack)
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
            onRefreshJob = { viewModel.refresh() },
            enabled = state.loggedIn,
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
                    item(key = "qiekj_progress") {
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
                                busyLabel = state.busyLabel,
                                detection = state.autoDetection,
                                onStop = viewModel::stopActiveWaterOrShower,
                                onReconcilePending = viewModel::reconcilePendingStop,
                                onClearLocal = { showClearLocalRunDialog = true },
                            )
                        }
                    }

                    state.unpaidOrder?.let { unpaid ->
                        item(key = "unpaid_order_card") {
                            val paymentChecking = state.pendingPayStatus == QiekjPaymentStatus.UNCERTAIN
                            BentoCard(
                                modifier = Modifier.fillMaxWidth(),
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ) {
                                Text(
                                    if (paymentChecking) "支付结果待核对（请勿重复支付）" else "存在未支付订单（需先结清）",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                                Spacer(Modifier.height(4.dp))
                                val priceText = unpaid.payPriceYuan?.takeIf { it.isNotBlank() }?.let { "（待付 ¥$it）" }.orEmpty()
                                val orderText = unpaid.orderNo.takeIf { it.isNotBlank() }?.let { "订单号 $it$priceText" } ?: "请先完成上一笔订单支付"
                                Text(
                                    text = "${if (paymentChecking) state.pendingPayMessage ?: unpaid.message else unpaid.message} · $orderText",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (unpaid.orderNo.isNotBlank()) {
                                    Spacer(Modifier.height(10.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Button(
                                            onClick = viewModel::settleUnpaidOrderNow,
                                            enabled = !state.busy && !paymentChecking,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("余额结清", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                                        }
                                        HyperSecondaryButton(
                                            onClick = {
                                                val res = CampusRechargeLauncher.launchQiekjRecharge(context, orderNo = unpaid.orderNo)
                                                if (res.launched) pendingRechargeRefresh = true
                                                viewModel.notifyMessage(res.message)
                                            },
                                            enabled = !state.busy && !paymentChecking,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("支付宝直付", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    TextButton(onClick = viewModel::clearPendingPayOrder, enabled = !state.busy) {
                                        Text("关闭提示")
                                    }
                                }
                            }
                        }
                    } ?: state.pendingPayOrderNo?.let { orderNo ->
                        item(key = "pending_order_pay") {
                            val payState = state.pendingPayStatus ?: QiekjPaymentStatus.REJECTED
                            val title = when (payState) {
                                QiekjPaymentStatus.REJECTED -> "订单待支付"
                                QiekjPaymentStatus.UNCERTAIN -> "支付结果待核对 · 请勿重复支付"
                                QiekjPaymentStatus.CONFIRMED -> "已扣款 · 设备启动待确认"
                            }
                            val detail = state.pendingPayMessage?.takeIf { it.isNotBlank() } ?: when (payState) {
                                QiekjPaymentStatus.REJECTED -> "订单 $orderNo 尚未扣款，可手动重试余额/小票支付，或直达胖乖支付宝小程序付款。"
                                QiekjPaymentStatus.UNCERTAIN -> "订单 $orderNo 的支付结果尚未确认，请先核对订单，切勿重复支付。"
                                QiekjPaymentStatus.CONFIRMED -> "订单 $orderNo 已扣款，但尚未确认设备启动；请勿再次支付，可核对设备后重试启动。"
                            }
                            BentoCard(
                                modifier = Modifier.fillMaxWidth(),
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ) {
                                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = detail,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Spacer(Modifier.height(10.dp))
                                when (payState) {
                                    QiekjPaymentStatus.REJECTED -> Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        HyperSecondaryButton(
                                            onClick = { viewModel.retryPendingPayment(orderNo) },
                                            enabled = !state.busy,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("重试支付", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                                        }
                                        Button(
                                            onClick = {
                                                val res = CampusRechargeLauncher.launchQiekjRecharge(context, orderNo = orderNo)
                                                if (res.launched) pendingRechargeRefresh = true
                                                viewModel.notifyMessage(res.message)
                                            },
                                            enabled = !state.busy,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("支付宝直付", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                    QiekjPaymentStatus.CONFIRMED -> Button(
                                        onClick = { viewModel.retryPrepayStart(orderNo) },
                                        enabled = !state.busy,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text("核对并重试启动（不重复扣款）")
                                    }
                                    QiekjPaymentStatus.UNCERTAIN -> Unit
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    TextButton(onClick = viewModel::clearPendingPayOrder, enabled = !state.busy) {
                                        Text(if (payState == QiekjPaymentStatus.UNCERTAIN) "我已核对，关闭提示" else "忽略")
                                    }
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
                                    val copied = QiekjClipboard.copyMigrationToken(context, tk)
                                    viewModel.notifyMessage(
                                        if (copied) {
                                            "已复制敏感登录迁移码，约 30 秒后自动清除，请尽快在其他设备导入"
                                        } else {
                                            "写入剪贴板失败，请稍后重试"
                                        },
                                    )
                                    copied
                                } else false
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
                                blockedByActiveRun = QiekjOperationLogic.blocksAfterpayStart(state.activeRun, dev),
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
                        onClick = {
                            if (!state.busy && sku.available) {
                                if (dev.category.isPrepay) {
                                    confirmPrepayStart = dev to sku
                                } else {
                                    viewModel.startDevice(dev, sku)
                                }
                            }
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
                                text = "¥${sku.priceYuan}${sku.billingUnit}",
                                style = MaterialTheme.typography.titleMedium.tabular(),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(10.dp))
                            StatusPill(
                                text = when {
                                    !sku.available -> "暂不可用"
                                    dev.category.isPrepay -> "支付启动"
                                    else -> "立即解锁"
                                },
                                containerColor = if (sku.available) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHighest
                                },
                                contentColor = if (sku.available) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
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
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = !useTokenMode,
                onClick = { useTokenMode = false },
                label = { Text("验证码登录") },
            )
            FilterChip(
                selected = useTokenMode,
                onClick = { useTokenMode = true },
                label = { Text("Token 登录") },
            )
        }
        Spacer(Modifier.height(12.dp))

        if (!useTokenMode) {
            HyperTextField(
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
                HyperTextField(
                    value = smsCode,
                    onValueChange = { smsCode = it.filter(Char::isDigit).take(6) },
                    label = { Text("短信验证码") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                HyperSecondaryButton(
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
            HyperTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = { Text("Token 或迁移码（qiekj-login:1|...）") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                HyperSecondaryButton(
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
    busyLabel: String?,
    detection: ActiveRunDetection,
    onStop: () -> Unit,
    onReconcilePending: () -> Unit,
    onClearLocal: () -> Unit,
) {
    var elapsedSec by remember(run.startedAtMillis) {
        mutableLongStateOf(((System.currentTimeMillis() - run.startedAtMillis) / 1000L).coerceAtLeast(0L))
    }
    val autoStopped = detection.confirmedStopped
    LaunchedEffect(run.startedAtMillis, autoStopped) {
        if (autoStopped) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            elapsedSec = ((System.currentTimeMillis() - run.startedAtMillis) / 1000L).coerceAtLeast(0L)
        }
    }
    val mm = elapsedSec / 60L
    val ss = elapsedSec % 60L
    val detectionNote = when {
        autoStopped -> ""
        detection.checking -> " · 正在自动检测…"
        detection.lastObservation == ActiveRunObservation.UNKNOWN -> " · 检测暂不可用，稍后重试"
        detection.lastObservation == ActiveRunObservation.RUNNING -> " · 自动检测已开启"
        else -> ""
    }
    val statusText = when {
        autoStopped && busy -> "已检测到设备关闭 · 正在核对账单…"
        autoStopped && run.stopPendingConfirmation -> "已检测到设备关闭 · 停止/结算结果仍待核对"
        autoStopped -> "已检测到设备关闭 · 账单尚待核对，可重试"
        run.stopPendingConfirmation -> "停止或结算结果待核对 · 请勿重复停止或支付"
        else -> "${run.device.category.labelZh}已解锁 · 计费运行中（已保存进度）$detectionNote"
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
                Text(run.device.goodsName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            Text(
                text = if (autoStopped) "已停止" else "%02d:%02d".format(mm, ss),
                style = if (autoStopped) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall.tabular(),
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.height(14.dp))
        if (run.stopPendingConfirmation) {
            Button(
                onClick = onReconcilePending,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(8.dp))
                    Text(busyLabel ?: "正在核对状态…")
                } else {
                    Text("刷新核对状态")
                }
            }
        } else {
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
                    Text(busyLabel ?: "正在结束…")
                } else if (autoStopped) {
                    Text("重新核对账单")
                } else {
                    Text("结束出水")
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
                Text(if (autoStopped) "已核对账单？清除卡片" else "已在别处关闭？清除卡片", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QiekjAccountCard(
    account: QiekjAccountInfo,
    busy: Boolean,
    onSignIn: () -> Unit,
    onRecharge: () -> Unit,
    onCopyToken: () -> Boolean,
) {
    var migrationCountdown by remember { mutableIntStateOf(0) }
    LaunchedEffect(migrationCountdown) {
        if (migrationCountdown > 0) {
            delay(1_000L)
            migrationCountdown -= 1
        }
    }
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
                HyperInlineAction(
                    onClick = onSignIn,
                    enabled = !busy,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    textStyle = MaterialTheme.typography.labelMedium,
                ) {
                    Text("每日签到")
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        PrecisionSurface(
            shape = RoundedCornerShape(AppRadii.Nested),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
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
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val (tokenCopied, markTokenCopied) = rememberCopyMorphTrigger()
            TextButton(
                onClick = {
                    if (onCopyToken()) {
                        markTokenCopied()
                        migrationCountdown = (QiekjClipboard.MIGRATION_TOKEN_TTL_MS / 1_000L).toInt()
                    }
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            ) {
                MorphIcon(
                    icon = if (tokenCopied) AppIcons.Check else AppIcons.ContentCopy,
                    contentDescription = null,
                    size = 15.dp,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    if (tokenCopied) "已复制" else "复制迁移码",
                    style = MaterialTheme.typography.labelMedium,
                )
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
        if (migrationCountdown > 0) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "迁移码已复制，约 $migrationCountdown 秒后自动清除剪贴板",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
    blockedByActiveRun: Boolean,
    onControl: () -> Unit,
    onRemove: () -> Unit,
) {
    val (icon, tint) = categoryVisual(device.category)
    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = RoundedCornerShape(AppRadii.Control),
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
                Text(
                    text = device.goodsName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusPill(
                        text = device.category.labelZh,
                        containerColor = tint.copy(alpha = 0.12f),
                        contentColor = tint,
                    )
                    if (device.locationLabel.isNotBlank()) {
                        Text(
                            text = device.locationLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            IconButton(
                onClick = onRemove,
                enabled = !busy && !isRunning,
                modifier = Modifier.size(36.dp),
            ) {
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
                enabled = !busy && !isRunning && !blockedByActiveRun,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(
                    text = when {
                        isRunning -> "运行中"
                        blockedByActiveRun -> "请先结束"
                        device.category.isPrepay -> "选档"
                        else -> "启停"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun QiekjOrdersCard(orders: List<QiekjOrderItem>) {
    PrecisionSurface(
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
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
