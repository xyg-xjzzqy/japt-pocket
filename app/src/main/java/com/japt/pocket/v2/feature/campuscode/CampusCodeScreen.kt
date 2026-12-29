package com.japt.pocket.v2.feature.campuscode

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppRadii
import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor
import com.japt.pocket.v2.core.designsystem.appTopBarColors
import com.japt.pocket.v2.core.designsystem.liquidGlassTopBar
import com.japt.pocket.v2.core.designsystem.rememberDeadlineCountdownSeconds
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.campuscode.CampusCodePayResult
import com.japt.pocket.v2.data.campuscode.CampusCodePayload
import com.japt.pocket.v2.data.campuscode.CampusCodeProtocol
import com.japt.pocket.v2.data.campuscode.CampusCodeRepository
import com.japt.pocket.v2.data.campuscode.CampusCodeStep
import com.japt.pocket.v2.data.wanxiao.SmsCooldown
import com.japt.pocket.v2.data.wanxiao.StaleSessionException
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardRepository
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardSnapshot
import dagger.hilt.android.lifecycle.HiltViewModel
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

data class CampusCodeUiState(
    val wanxiaoConnected: Boolean = false,
    val wanxiaoPhoneHint: String = "",
    val cardSnapshot: WanxiaoCardSnapshot? = null,
    val step: CampusCodeStep? = null,
    val loading: Boolean = false,
    val refreshingCode: Boolean = false,
    val actionBusy: Boolean = false,
    val error: String? = null,
    val requiresWanxiaoLogin: Boolean = false,
    val lastPayResult: CampusCodePayResult? = null,
    val snackbarMessage: String? = null,
)

@HiltViewModel
class CampusCodeViewModel @Inject constructor(
    private val campusCodeRepository: CampusCodeRepository,
    private val wanxiaoCardRepository: WanxiaoCardRepository,
    private val authSession: AuthSessionController,
) : ViewModel() {

    private data class LocalStatus(
        val step: CampusCodeStep? = null,
        val loading: Boolean = false,
        val refreshingCode: Boolean = false,
        val actionBusy: Boolean = false,
        val error: String? = null,
        val requiresWanxiaoLogin: Boolean = false,
        val lastPayResult: CampusCodePayResult? = null,
        val snackbarMessage: String? = null,
    )

    private val local = MutableStateFlow(LocalStatus())
    private var loadJob: Job? = null
    private var actionJob: Job? = null
    private var wsJob: Job? = null
    private var wsSubscriberKey: String = ""
    private var casEpochSeen: Long = authSession.currentCasAccountEpoch()
    private var seenAccountTag: String? = wanxiaoCardRepository.activeAccountTag.value

    init {
        viewModelScope.launch {
            wanxiaoCardRepository.activeAccountTag.collect { tag ->
                val changed = tag != seenAccountTag
                seenAccountTag = tag
                if (changed) {
                    // 完美校园退出或直接切换账号（A -> B）：立即取消在途请求与 WebSocket，清空旧码与旧支付结果。
                    loadJob?.cancel()
                    loadJob = null
                    actionJob?.cancel()
                    actionJob = null
                    stopPayResultSocket()
                    campusCodeRepository.resetSession()
                    local.value = LocalStatus()
                }
                if (tag != null) {
                    val cur = local.value
                    if (cur.step == null && !cur.loading && !cur.actionBusy && loadJob?.isActive != true) {
                        loadInitial()
                    }
                }
            }
        }
        viewModelScope.launch {
            authSession.casAccountEpoch.collect { epoch ->
                if (epoch != casEpochSeen) {
                    casEpochSeen = epoch
                    loadJob?.cancel()
                    loadJob = null
                    actionJob?.cancel()
                    actionJob = null
                    stopPayResultSocket()
                    campusCodeRepository.resetSession()
                    local.value = LocalStatus()
                    runCatching { wanxiaoCardRepository.onCasAccountChanged() }
                }
            }
        }
    }

    val state: StateFlow<CampusCodeUiState> = combine(
        wanxiaoCardRepository.sessionConnected,
        wanxiaoCardRepository.observeSnapshot(),
        local,
    ) { connected, cachedCard, st ->
        CampusCodeUiState(
            wanxiaoConnected = connected,
            wanxiaoPhoneHint = wanxiaoCardRepository.savedPhoneHint(),
            cardSnapshot = cachedCard?.value,
            step = st.step,
            loading = st.loading,
            refreshingCode = st.refreshingCode,
            actionBusy = st.actionBusy,
            error = st.error,
            requiresWanxiaoLogin = st.requiresWanxiaoLogin,
            lastPayResult = st.lastPayResult,
            snackbarMessage = st.snackbarMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = CampusCodeUiState(
            wanxiaoConnected = wanxiaoCardRepository.hasLoginSession(),
            wanxiaoPhoneHint = wanxiaoCardRepository.savedPhoneHint(),
        ),
    )

    fun loadInitial(forceSessionBootstrap: Boolean = false) {
        if (!wanxiaoCardRepository.hasLoginSession()) {
            local.update {
                it.copy(
                    loading = false,
                    refreshingCode = false,
                    step = null,
                    requiresWanxiaoLogin = true,
                    error = null,
                )
            }
            return
        }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            local.update {
                it.copy(
                    loading = it.step == null,
                    refreshingCode = it.step != null,
                    error = null,
                    requiresWanxiaoLogin = false,
                )
            }
            try {
                val step = campusCodeRepository.loadOrRefreshCode(forceSessionBootstrap)
                applyStep(step)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                stopPayResultSocket()
                local.update {
                    it.copy(
                        loading = false,
                        refreshingCode = false,
                        step = null,
                        requiresWanxiaoLogin = true,
                        error = e.message,
                    )
                }
            } catch (e: Throwable) {
                local.update {
                    it.copy(
                        loading = false,
                        refreshingCode = false,
                        error = e.toUserMessage(),
                    )
                }
            }
        }
    }

    fun refreshCodeOnly(silent: Boolean = false, force: Boolean = false) {
        if (!wanxiaoCardRepository.hasLoginSession()) {
            local.update { it.copy(step = null, requiresWanxiaoLogin = true) }
            return
        }
        if (loadJob?.isActive == true) {
            if (!force) return
            loadJob?.cancel()
        }
        loadJob = viewModelScope.launch {
            local.update {
                it.copy(
                    refreshingCode = true,
                    error = if (silent) it.error else null,
                )
            }
            try {
                val step = campusCodeRepository.refreshPayCodeOnly()
                applyStep(step)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                stopPayResultSocket()
                local.update {
                    it.copy(
                        loading = false,
                        refreshingCode = false,
                        step = null,
                        requiresWanxiaoLogin = true,
                        error = e.message,
                    )
                }
            } catch (e: Throwable) {
                local.update {
                    it.copy(
                        loading = false,
                        refreshingCode = false,
                        error = e.toUserMessage(),
                        snackbarMessage = if (silent) null else e.toUserMessage(),
                    )
                }
            }
        }
    }

    fun sendWanxiaoLoginSms(phone: String, onSent: (Long) -> Unit) {
        if (local.value.actionBusy) return
        viewModelScope.launch {
            local.update { it.copy(actionBusy = true, error = null) }
            try {
                val msg = wanxiaoCardRepository.sendSmsCode(phone)
                onSent(SmsCooldown.deadlineAfter(System.currentTimeMillis()))
                local.update { it.copy(actionBusy = false, snackbarMessage = msg) }
            } catch (e: StaleSessionException) {
                local.update { it.copy(actionBusy = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                local.update { it.copy(actionBusy = false, snackbarMessage = e.toUserMessage()) }
            }
        }
    }

    fun loginWanxiaoSms(phone: String, smsCode: String) {
        if (local.value.actionBusy) return
        viewModelScope.launch {
            local.update { it.copy(actionBusy = true, error = null, requiresWanxiaoLogin = false) }
            try {
                wanxiaoCardRepository.loginWithSms(phone, smsCode)
                campusCodeRepository.resetSession()
                local.update { it.copy(actionBusy = false, snackbarMessage = "已绑定完美校园，正在加载吉职码") }
                loadInitial(forceSessionBootstrap = true)
            } catch (e: StaleSessionException) {
                local.update { it.copy(actionBusy = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                local.update { it.copy(actionBusy = false, snackbarMessage = e.toUserMessage()) }
            }
        }
    }

    fun loginWanxiaoPassword(phone: String, password: String, saveForAutoRenew: Boolean) {
        if (local.value.actionBusy) return
        viewModelScope.launch {
            local.update { it.copy(actionBusy = true, error = null, requiresWanxiaoLogin = false) }
            try {
                wanxiaoCardRepository.loginWithPassword(phone, password, saveForAutoRenew)
                campusCodeRepository.resetSession()
                local.update { it.copy(actionBusy = false, snackbarMessage = "已绑定完美校园，正在加载吉职码") }
                loadInitial(forceSessionBootstrap = true)
            } catch (e: StaleSessionException) {
                local.update { it.copy(actionBusy = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                local.update { it.copy(actionBusy = false, snackbarMessage = e.toUserMessage()) }
            }
        }
    }

    fun sendVcardVerifySms(mobile: String, onSent: (Long) -> Unit) {
        if (local.value.actionBusy) return
        viewModelScope.launch {
            local.update { it.copy(actionBusy = true, error = null) }
            try {
                val msg = campusCodeRepository.sendVcardSms(mobile)
                onSent(SmsCooldown.deadlineAfter(System.currentTimeMillis()))
                local.update { it.copy(actionBusy = false, snackbarMessage = msg) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                local.update { it.copy(actionBusy = false, snackbarMessage = e.toUserMessage()) }
            }
        }
    }

    fun submitVcardVerifySms(smsCode: String) {
        if (local.value.actionBusy) return
        viewModelScope.launch {
            local.update { it.copy(actionBusy = true, error = null) }
            try {
                val step = campusCodeRepository.validateVcardSms(smsCode)
                applyStep(step)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                local.update { it.copy(actionBusy = false, snackbarMessage = e.toUserMessage()) }
            }
        }
    }

    fun submitCardPasswordActivation(password: String) {
        if (local.value.actionBusy) return
        viewModelScope.launch {
            local.update { it.copy(actionBusy = true, error = null) }
            try {
                val step = campusCodeRepository.activateWithCardPassword(password)
                applyStep(step)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                local.update { it.copy(actionBusy = false, snackbarMessage = e.toUserMessage()) }
            }
        }
    }

    fun dismissPayResult() {
        local.update { it.copy(lastPayResult = null) }
    }

    fun consumeSnackbar() {
        local.update { it.copy(snackbarMessage = null) }
    }

    fun onForegroundChanged(active: Boolean) {
        if (!active) {
            stopPayResultSocket()
            return
        }
        val ready = local.value.step as? CampusCodeStep.Ready ?: return
        ensurePayResultSocket(ready)
        if (System.currentTimeMillis() >= ready.payload.expiresAtMillis) {
            refreshCodeOnly(silent = true)
        }
    }

    private fun applyStep(step: CampusCodeStep) {
        local.update {
            it.copy(
                step = step,
                loading = false,
                refreshingCode = false,
                actionBusy = false,
                error = null,
                requiresWanxiaoLogin = false,
            )
        }
        if (step is CampusCodeStep.Ready) {
            ensurePayResultSocket(step)
        } else {
            stopPayResultSocket()
        }
    }

    private fun ensurePayResultSocket(step: CampusCodeStep.Ready) {
        val info = step.payload.userInfo
        val subscriber = info.wsSubscriber
        if (subscriber.isBlank()) return
        if (wsJob?.isActive == true && wsSubscriberKey == subscriber) return
        wsJob?.cancel()
        wsSubscriberKey = subscriber
        val sid = info.schoolId.ifBlank { info.customerId }
        val oid = info.fullOutId.ifBlank { info.outId }
        wsJob = viewModelScope.launch {
            campusCodeRepository.observePayResults(sid, oid).collect { result ->
                local.update { it.copy(lastPayResult = result) }
                // 收到实时扣款/核销推送后，后台同步一次余额并强制刷新下一轮动态码（避免被在途旧请求跳过）。
                launch { runCatching { wanxiaoCardRepository.refreshCard() } }
                refreshCodeOnly(silent = true, force = true)
            }
        }
    }

    private fun stopPayResultSocket() {
        wsJob?.cancel()
        wsJob = null
        wsSubscriberKey = ""
    }

    override fun onCleared() {
        stopPayResultSocket()
        super.onCleared()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CampusCodeScreen(
    onBack: () -> Unit,
    onOpenCampusCard: () -> Unit,
    viewModel: CampusCodeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val snackbar = remember { SnackbarHostState() }
    var isResumed by remember { mutableStateOf(false) }
    var boostBrightness by rememberSaveable { mutableStateOf(true) }

    val readyPayload = (state.step as? CampusCodeStep.Ready)?.payload
    val isCodeVisible = readyPayload != null

    // 在 LifecycleResumeEffect 内同步提亮与恢复，避免 ON_PAUSE/分屏切出时漏恢复窗口亮度。
    LifecycleResumeEffect(isCodeVisible, boostBrightness) {
        isResumed = true
        viewModel.onForegroundChanged(true)
        val window = context.findActivity()?.window
        val originalBrightness = window?.attributes?.screenBrightness
            ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        val appliedBoost = window != null && isCodeVisible && boostBrightness
        if (appliedBoost && window != null) {
            window.attributes = window.attributes.apply {
                screenBrightness = 0.85f
            }
        }
        onPauseOrDispose {
            isResumed = false
            viewModel.onForegroundChanged(false)
            if (appliedBoost && window != null) {
                window.attributes = window.attributes.apply {
                    screenBrightness = originalBrightness
                }
            }
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbar.showSnackbar(msg)
        viewModel.consumeSnackbar()
    }

    LaunchedEffect(state.lastPayResult?.orderNo, state.lastPayResult?.payTime) {
        if (state.lastPayResult != null) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        snackbarHost = { AppleCenterHudHost(snackbar) },
        topBar = {
            TopAppBar(
                modifier = Modifier.liquidGlassTopBar(),
                colors = appTopBarColors(),
                title = {
                    Text(
                        text = "吉职码",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = { AppleGlassBackButton(onBack) },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = AppSpacing.ScreenHorizontal, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            AnimatedVisibility(
                visible = state.lastPayResult != null,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                state.lastPayResult?.let { result ->
                    PayResultCard(
                        result = result,
                        onDismiss = viewModel::dismissPayResult,
                    )
                }
            }

            when {
                !state.wanxiaoConnected || state.requiresWanxiaoLogin -> {
                    WanxiaoBindCard(
                        initialPhone = state.wanxiaoPhoneHint,
                        busy = state.actionBusy,
                        errorHint = state.error,
                        onSendSms = viewModel::sendWanxiaoLoginSms,
                        onLoginSms = viewModel::loginWanxiaoSms,
                        onLoginPassword = viewModel::loginWanxiaoPassword,
                    )
                }

                state.loading && state.step == null -> {
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
                            Text(
                                text = "正在获取实时吉职码…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                state.step is CampusCodeStep.NeedsSmsVerification -> {
                    val smsStep = state.step as CampusCodeStep.NeedsSmsVerification
                    VcardSmsVerifyCard(
                        initialMobile = smsStep.mobile,
                        busy = state.actionBusy,
                        onSendSms = viewModel::sendVcardVerifySms,
                        onSubmitCode = viewModel::submitVcardVerifySms,
                    )
                }

                state.step is CampusCodeStep.NeedsPasswordActivation -> {
                    val pwdStep = state.step as CampusCodeStep.NeedsPasswordActivation
                    VcardPasswordActivateCard(
                        title = pwdStep.userInfo.pwdPageTitle.ifBlank { "激活虚拟校园卡" },
                        tips = pwdStep.tips,
                        agreementRequired = pwdStep.agreementRequired,
                        busy = state.actionBusy,
                        onSubmit = viewModel::submitCardPasswordActivation,
                    )
                }

                readyPayload != null -> {
                    LiveQrCodeCard(
                        payload = readyPayload,
                        isResumed = isResumed,
                        refreshing = state.refreshingCode,
                        boostBrightness = boostBrightness,
                        onToggleBrightness = { boostBrightness = !boostBrightness },
                        onRefresh = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.refreshCodeOnly(silent = false)
                        },
                        onAutoExpire = { viewModel.refreshCodeOnly(silent = true) },
                    )
                    if (!state.error.isNullOrBlank()) {
                        ErrorStateCard(
                            title = "刷新未成功",
                            message = state.error.orEmpty(),
                            primaryLabel = "重试",
                            onPrimary = { viewModel.loadInitial(forceSessionBootstrap = true) },
                        )
                    }
                    CampusBalanceSummaryCard(
                        card = state.cardSnapshot,
                        onOpenCampusCard = onOpenCampusCard,
                    )
                }

                else -> {
                    if (state.error.isNullOrBlank()) {
                        BentoCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 36.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = "尚未加载吉职码",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "点击下方按钮建立会话并获取实时二维码",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Button(onClick = { viewModel.loadInitial(forceSessionBootstrap = true) }) {
                                    Text("获取吉职码")
                                }
                            }
                        }
                    } else {
                        ErrorStateCard(
                            title = "吉职码获取失败",
                            message = state.error.orEmpty(),
                            primaryLabel = "重新获取",
                            onPrimary = { viewModel.loadInitial(forceSessionBootstrap = true) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveQrCodeCard(
    payload: CampusCodePayload,
    isResumed: Boolean,
    refreshing: Boolean,
    boostBrightness: Boolean,
    onToggleBrightness: () -> Unit,
    onRefresh: () -> Unit,
    onAutoExpire: () -> Unit,
) {
    var qrBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var remainingSec by remember(payload.fetchedAtMillis, payload.refreshSeconds) {
        mutableIntStateOf(payload.refreshSeconds)
    }

    LaunchedEffect(payload.payCode) {
        qrBitmap = QrBitmapGenerator.generateQrBitmap(payload.payCode, sizePx = 720)
    }

    LaunchedEffect(payload.fetchedAtMillis, payload.refreshSeconds, isResumed) {
        if (!isResumed) return@LaunchedEffect
        while (true) {
            val leftMs = payload.expiresAtMillis - System.currentTimeMillis()
            if (leftMs <= 0L) {
                remainingSec = 0
                onAutoExpire()
                break
            }
            remainingSec = ((leftMs + 999L) / 1_000L).toInt().coerceIn(1, payload.refreshSeconds)
            delay(1_000L)
        }
    }

    val isExpired = remainingSec <= 0 || System.currentTimeMillis() >= payload.expiresAtMillis
    val progress = if (isExpired) {
        0f
    } else {
        (remainingSec.toFloat() / payload.refreshSeconds.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    }
    val identity = payload.userInfo.displayIdentity.ifBlank { "吉安职业技术学院 · 校园码" }

    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = identity,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "每 ${payload.refreshSeconds} 秒自动更新 · 限当面扫码",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusPill(
                    text = when {
                        refreshing -> "更新中"
                        isExpired -> "已过期"
                        else -> "实时有效"
                    },
                    containerColor = if (isExpired && !refreshing) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.primaryContainer
                    },
                    contentColor = if (isExpired && !refreshing) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    showDot = true,
                )
            }

            // 即使在深色模式下也固定纯白高对比静区，确保食堂/门禁/图书馆扫码枪瞬时识别。
            Surface(
                shape = RoundedCornerShape(AppRadii.Card),
                color = Color.White,
                tonalElevation = 0.dp,
                shadowElevation = AppElevation.Control,
                modifier = Modifier
                    .fillMaxWidth(0.78f)
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(AppRadii.Card))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = !refreshing,
                        onClick = onRefresh,
                    ),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = qrBitmap
                    if (bmp != null) {
                        Image(
                            bitmap = bmp,
                            contentDescription = "吉职码动态二维码，轻点可立即刷新",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(30.dp),
                            strokeWidth = 3.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (refreshing) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.White.copy(alpha = 0.72f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 3.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    } else if (isExpired) {
                        // 永不把已过期的旧付款码暴露给扫码枪。
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.White.copy(alpha = 0.94f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                MorphIcon(
                                    icon = AppIcons.Refresh,
                                    contentDescription = "点击刷新",
                                    tint = MaterialTheme.colorScheme.error,
                                    size = 28.dp,
                                )
                                Text(
                                    text = "二维码已过期，轻点刷新",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth(0.78f)
                        .height(4.dp)
                        .clip(RoundedCornerShape(AppRadii.Pill)),
                )
                Text(
                    text = if (refreshing) "正在刷新二维码…" else "${remainingSec} 秒后自动更新 · 点击二维码立即刷新",
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }

            HyperSecondaryButton(
                onClick = onRefresh,
                enabled = !refreshing,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 10.dp, horizontal = 12.dp),
            ) {
                MorphIcon(AppIcons.Refresh, contentDescription = null, size = 16.dp)
                Spacer(Modifier.width(6.dp))
                Text(if (refreshing) "正在刷新…" else "立即刷新", maxLines = 1)
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleBrightness),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    MorphIcon(
                        icon = if (boostBrightness) AppIcons.FlashOn else AppIcons.FlashOff,
                        contentDescription = null,
                        tint = if (boostBrightness) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        size = 18.dp,
                        active = boostBrightness,
                    )
                    Column {
                        Text(
                            text = "自动提亮屏幕",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = if (boostBrightness) "已开启，离开页面自动恢复原亮度" else "已关闭，按当前系统亮度显示",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Switch(
                    checked = boostBrightness,
                    onCheckedChange = { onToggleBrightness() },
                )
            }
        }
    }
}

@Composable
private fun CampusBalanceSummaryCard(
    card: WanxiaoCardSnapshot?,
    onOpenCampusCard: () -> Unit,
) {
    BentoCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onOpenCampusCard,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(AppRadii.Nested))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    MorphIcon(
                        icon = AppIcons.AccountBalanceWallet,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        size = 20.dp,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "校园卡余额",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = card?.let { "¥${"%.2f".format(it.totalBalance)}" } ?: "查看余额与账单",
                        style = MaterialTheme.typography.titleMedium.tabular(),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "明细与充值",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                MorphIcon(
                    icon = AppIcons.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    size = 16.dp,
                )
            }
        }
    }
}

@Composable
private fun PayResultCard(
    result: CampusCodePayResult,
    onDismiss: () -> Unit,
) {
    val container = if (result.success) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.errorContainer
    }
    val content = if (result.success) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onErrorContainer
    }
    BentoCard(
        modifier = Modifier.fillMaxWidth(),
        containerColor = container,
        contentColor = content,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f),
            ) {
                MorphIcon(
                    icon = if (result.success) AppIcons.CheckCircle else AppIcons.ErrorOutline,
                    contentDescription = null,
                    tint = content,
                    size = 22.dp,
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (result.amountYuan > 0.0) {
                            "${result.message} · ¥${"%.2f".format(result.amountYuan)}"
                        } else {
                            result.message
                        },
                        style = MaterialTheme.typography.titleSmall.tabular(),
                        fontWeight = FontWeight.Bold,
                        color = content,
                    )
                    val meta = listOf(result.merchantInfo, result.payTime)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.bodySmall,
                            color = content.copy(alpha = 0.85f),
                        )
                    }
                }
            }
            IconButton(onClick = onDismiss) {
                MorphIcon(AppIcons.Close, contentDescription = "关闭提示", tint = content, size = 18.dp)
            }
        }
    }
}

@Composable
private fun WanxiaoBindCard(
    initialPhone: String,
    busy: Boolean,
    errorHint: String?,
    onSendSms: (phone: String, onSent: (Long) -> Unit) -> Unit,
    onLoginSms: (phone: String, code: String) -> Unit,
    onLoginPassword: (phone: String, password: String, saveForAutoRenew: Boolean) -> Unit,
) {
    var mode by rememberSaveable { mutableIntStateOf(0) }
    var phone by rememberSaveable(initialPhone) { mutableStateOf(initialPhone) }
    var smsCode by rememberSaveable { mutableStateOf("") }
    // 密码仅存内存，不写入 Android SavedState Bundle。
    var password by remember { mutableStateOf("") }
    var saveAutoRenew by rememberSaveable { mutableStateOf(true) }
    var cooldownUntil by rememberSaveable { mutableLongStateOf(0L) }
    val cooldownSec = rememberDeadlineCountdownSeconds(cooldownUntil, SmsCooldown::remainingSeconds)

    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(AppRadii.Nested))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    MorphIcon(
                        icon = AppIcons.QrCode,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        size = 20.dp,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "绑定完美校园账号",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "吉职码与校园卡共用完美校园账号，绑定一次即可实时刷码",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!errorHint.isNullOrBlank()) {
                Text(
                    text = errorHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = mode == 0,
                    onClick = { mode = 0 },
                    label = { Text("短信验证码") },
                )
                FilterChip(
                    selected = mode == 1,
                    onClick = { mode = 1 },
                    label = { Text("账号密码") },
                )
            }

            HyperTextField(
                value = phone,
                onValueChange = { phone = it.filter(Char::isDigit).take(11) },
                label = { Text("完美校园手机号") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.fillMaxWidth(),
            )

            if (mode == 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HyperTextField(
                        value = smsCode,
                        onValueChange = { smsCode = it.filter(Char::isDigit).take(8) },
                        label = { Text("短信验证码") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    HyperSecondaryButton(
                        onClick = { onSendSms(phone) { cooldownUntil = it } },
                        enabled = !busy && phone.length == 11 && cooldownSec == 0,
                    ) {
                        Text(if (cooldownSec > 0) "${cooldownSec}s" else "获取验证码", maxLines = 1)
                    }
                }
                Button(
                    onClick = { onLoginSms(phone, smsCode) },
                    enabled = !busy && phone.length == 11 && smsCode.length >= 4,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("验证并打开吉职码")
                }
            } else {
                HyperTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("完美校园登录密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "加密托管并自动保持登录",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = "令牌过期时自动无感续期",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = saveAutoRenew, onCheckedChange = { saveAutoRenew = it })
                }
                Button(
                    onClick = { onLoginPassword(phone, password, saveAutoRenew) },
                    enabled = !busy && phone.length == 11 && password.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("登录并打开吉职码")
                }
            }
        }
    }
}

@Composable
private fun VcardSmsVerifyCard(
    initialMobile: String,
    busy: Boolean,
    onSendSms: (mobile: String, onSent: (Long) -> Unit) -> Unit,
    onSubmitCode: (code: String) -> Unit,
) {
    var mobile by rememberSaveable(initialMobile) { mutableStateOf(initialMobile) }
    var code by rememberSaveable { mutableStateOf("") }
    var cooldownUntil by rememberSaveable { mutableLongStateOf(0L) }
    val cooldownSec = rememberDeadlineCountdownSeconds(cooldownUntil, SmsCooldown::remainingSeconds)

    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = "验证一卡通预留手机号",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "首次在本机开启吉职码，需完成一卡通预留手机号安全核验。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (initialMobile.isNotBlank()) {
                Text(
                    text = "预留手机号：${CampusCodeProtocol.maskMobile(initialMobile)}",
                    style = MaterialTheme.typography.bodyMedium.tabular(),
                    fontWeight = FontWeight.Medium,
                )
            } else {
                HyperTextField(
                    value = mobile,
                    onValueChange = { mobile = it.filter(Char::isDigit).take(11) },
                    label = { Text("一卡通预留手机号") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HyperTextField(
                    value = code,
                    onValueChange = { code = it.filter(Char::isDigit).take(8) },
                    label = { Text("短信验证码") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                HyperSecondaryButton(
                    onClick = { onSendSms(mobile) { cooldownUntil = it } },
                    enabled = !busy && mobile.length == 11 && cooldownSec == 0,
                ) {
                    Text(if (cooldownSec > 0) "${cooldownSec}s" else "发送验证码", maxLines = 1)
                }
            }
            Button(
                onClick = { onSubmitCode(code) },
                enabled = !busy && code.length >= 4,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text("验证并继续")
            }
        }
    }
}

@Composable
private fun VcardPasswordActivateCard(
    title: String,
    tips: List<String>,
    agreementRequired: Boolean,
    busy: Boolean,
    onSubmit: (password: String) -> Unit,
) {
    // 校园卡 6 位消费密码仅存内存，不写入 Android SavedState Bundle。
    var password by remember { mutableStateOf("") }
    var agreed by rememberSaveable(agreementRequired) { mutableStateOf(!agreementRequired) }

    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            val description = tips.takeIf { it.isNotEmpty() }?.joinToString("\n")
                ?: "请输入 6 位校园卡查询 / 消费密码以激活本机吉职码（密码经 RSA 加密传输，本地不留存）。"
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HyperTextField(
                value = password,
                onValueChange = { password = it.filter(Char::isDigit).take(6) },
                label = { Text("6 位校园卡密码") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.fillMaxWidth(),
            )
            if (agreementRequired) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { agreed = !agreed },
                ) {
                    Checkbox(checked = agreed, onCheckedChange = { agreed = it })
                    Text(
                        text = "我已阅读并同意虚拟校园卡用户服务协议",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Button(
                onClick = { onSubmit(password) },
                enabled = !busy && password.length == 6 && agreed,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text("激活并生成吉职码")
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
