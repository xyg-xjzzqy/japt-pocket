package com.japt.pocket.v2.feature.electricity

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor
import com.japt.pocket.v2.core.designsystem.appTopBarColors
import com.japt.pocket.v2.core.designsystem.liquidGlassTopBar

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import com.japt.pocket.v2.core.designsystem.copyPlainText
import com.japt.pocket.v2.core.designsystem.rememberDeadlineCountdownSeconds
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.recharge.CampusRechargeLauncher
import com.japt.pocket.v2.core.designsystem.AnimatedNumberText
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.ExpressiveSectionHeader
import com.japt.pocket.v2.core.designsystem.FreshnessBadge
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.rememberCopyMorphTrigger
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.core.designsystem.opaqueCardColor
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.electricity.BoundDormMeter
import com.japt.pocket.v2.data.electricity.DailyElectricUse
import com.japt.pocket.v2.data.electricity.DormWaterMeter
import com.japt.pocket.v2.data.electricity.ElectricityMode
import com.japt.pocket.v2.data.electricity.ElectricityReading
import com.japt.pocket.v2.data.electricity.ElectricityRepository
import com.japt.pocket.v2.data.electricity.ElectricitySnapshot
import com.japt.pocket.v2.data.electricity.WanxiaoCloudLoginResult
import com.japt.pocket.v2.core.crypto.WanxiaoCrypto
import com.japt.pocket.v2.data.electricity.WanxiaoRoomNode
import com.japt.pocket.v2.data.wanxiao.SmsCooldown
import com.japt.pocket.v2.data.wanxiao.StaleSessionException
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

data class ElectricityUiState(
    val snapshot: ElectricitySnapshot = ElectricitySnapshot(),
    val loading: Boolean = false,
    val loginBusy: Boolean = false,
    val smsBusy: Boolean = false,
    val hasCloudSession: Boolean = false,
    val savedPhone: String = "",
    val defaultStudentAccount: String = "",
    val detectedSchoolName: String = "",
    val diagnosticsSummary: String = "",
    val historyRooms: List<WanxiaoRoomNode> = emptyList(),
    val areas: List<WanxiaoRoomNode> = emptyList(),
    val buildings: List<WanxiaoRoomNode> = emptyList(),
    val levels: List<WanxiaoRoomNode> = emptyList(),
    val rooms: List<WanxiaoRoomNode> = emptyList(),
    val loadingNodes: Boolean = false,
    val error: String? = null,
    val message: String? = null,
)

private data class ElecVolatile(
    val loading: Boolean = false,
    val loginBusy: Boolean = false,
    val smsBusy: Boolean = false,
    val hasCloudSession: Boolean = false,
    val savedPhone: String = "",
    val defaultStudentAccount: String = "",
    val detectedSchoolName: String = "",
    val diagnosticsSummary: String = "",
    val historyRooms: List<WanxiaoRoomNode> = emptyList(),
    val areas: List<WanxiaoRoomNode> = emptyList(),
    val buildings: List<WanxiaoRoomNode> = emptyList(),
    val levels: List<WanxiaoRoomNode> = emptyList(),
    val rooms: List<WanxiaoRoomNode> = emptyList(),
    val loadingNodes: Boolean = false,
    val error: String? = null,
    val message: String? = null,
)

@HiltViewModel
class ElectricityViewModel @Inject constructor(
    private val repo: ElectricityRepository,
    private val authSession: AuthSessionController,
) : ViewModel() {

    private val volatile = MutableStateFlow(
        ElecVolatile(
            hasCloudSession = repo.hasCloudToken(),
            savedPhone = repo.savedPhoneHint(),
            defaultStudentAccount = repo.defaultStudentAccount(),
        ),
    )
    private var casEpochSeen: Long = authSession.currentCasAccountEpoch()
    private var uiGuard: Long = 0L
    private var refreshJob: Job? = null
    private var authJob: Job? = null
    private var nodesJob: Job? = null

    private fun isCurrentUi(guard: Long, epoch: Long): Boolean =
        guard == uiGuard && epoch == authSession.currentCasAccountEpoch()

    val state: StateFlow<ElectricityUiState> = combine(
        repo.observeSnapshot(),
        volatile,
    ) { snap, v ->
        ElectricityUiState(
            snapshot = snap ?: ElectricitySnapshot(),
            loading = v.loading,
            loginBusy = v.loginBusy,
            smsBusy = v.smsBusy,
            hasCloudSession = v.hasCloudSession,
            savedPhone = v.savedPhone,
            defaultStudentAccount = v.defaultStudentAccount,
            detectedSchoolName = v.detectedSchoolName.ifBlank { snap?.config?.schoolName.orEmpty() },
            diagnosticsSummary = v.diagnosticsSummary,
            historyRooms = v.historyRooms,
            areas = v.areas,
            buildings = v.buildings,
            levels = v.levels,
            rooms = v.rooms,
            loadingNodes = v.loadingNodes,
            error = v.error,
            message = v.message,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ElectricityUiState(),
    )

    init {
        viewModelScope.launch {
            delay(180L)
            val snap = repo.ensureAutoBootstrapped()
            if (snap.config.isConfigured) {
                refresh()
            }
        }
        // CAS 退出/换号：取消旧账号请求，清空旧账号内存状态并让仓库代次/缓存失效。
        viewModelScope.launch {
            authSession.casAccountEpoch.collect { epoch ->
                if (epoch != casEpochSeen) {
                    casEpochSeen = epoch
                    uiGuard++
                    refreshJob?.cancel(); refreshJob = null
                    authJob?.cancel(); authJob = null
                    nodesJob?.cancel(); nodesJob = null
                    volatile.value = ElecVolatile(
                        hasCloudSession = repo.hasCloudToken(),
                        savedPhone = repo.savedPhoneHint(),
                        defaultStudentAccount = repo.defaultStudentAccount(),
                    )
                    runCatching { repo.onCasAccountChanged() }
                }
            }
        }
    }

    fun consumeMessage() = volatile.update { it.copy(message = null) }
    fun notifyMessage(msg: String) = volatile.update { it.copy(message = msg) }

    fun selectBoundMeter(roomVerify: String) {
        viewModelScope.launch {
            try {
                repo.selectBoundMeter(roomVerify)
            } catch (e: StaleSessionException) {
                return@launch
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                volatile.update { it.copy(error = e.toUserMessage()) }
                return@launch
            }
            refresh()
        }
    }

    fun refresh() {
        val guard = uiGuard
        val epoch = authSession.currentCasAccountEpoch()
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            volatile.update { it.copy(loading = true, error = null) }
            try {
                repo.refresh()
                if (!isCurrentUi(guard, epoch)) return@launch
                volatile.update { it.copy(loading = false, error = null) }
            } catch (e: StaleSessionException) {
                if (isCurrentUi(guard, epoch)) {
                    volatile.update { it.copy(loading = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrentUi(guard, epoch)) return@launch
                volatile.update { it.copy(loading = false, error = e.toUserMessage()) }
            }
        }
    }

    fun saveDirectConfig(
        schoolCode: String,
        studentAccount: String,
        roomVerify: String,
        roomDisplayName: String,
        payProId: String,
        threshold: Double,
        onSuccess: () -> Unit,
    ) {
        val guard = uiGuard
        val epoch = authSession.currentCasAccountEpoch()
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            volatile.update { it.copy(loading = true, error = null) }
            try {
                val cur = repo.getSnapshot().config
                repo.saveConfig(
                    cur.copy(
                        mode = ElectricityMode.DIRECT_ROOM,
                        schoolCode = schoolCode.trim(),
                        studentAccount = studentAccount.trim(),
                        roomVerify = roomVerify.trim(),
                        roomDisplayName = roomDisplayName.trim(),
                        payProId = payProId.trim().ifBlank { "0" },
                        lowBalanceThreshold = threshold.coerceIn(1.0, 200.0),
                    ),
                )
                repo.refresh()
                if (!isCurrentUi(guard, epoch)) return@launch
                volatile.update { it.copy(loading = false, error = null, message = "已同步宿舍电费") }
                onSuccess()
            } catch (e: StaleSessionException) {
                if (isCurrentUi(guard, epoch)) {
                    volatile.update { it.copy(loading = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrentUi(guard, epoch)) return@launch
                volatile.update { it.copy(loading = false, error = e.toUserMessage()) }
            }
        }
    }

    fun sendWanxiaoSms(phone: String, onSent: () -> Unit) {
        val guard = uiGuard
        val epoch = authSession.currentCasAccountEpoch()
        authJob?.cancel()
        authJob = viewModelScope.launch {
            volatile.update { it.copy(smsBusy = true, error = null) }
            try {
                val msg = repo.sendSmsCode(phone)
                if (!isCurrentUi(guard, epoch)) return@launch
                volatile.update { it.copy(smsBusy = false, message = msg) }
                onSent()
            } catch (e: StaleSessionException) {
                if (isCurrentUi(guard, epoch)) {
                    volatile.update { it.copy(smsBusy = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrentUi(guard, epoch)) return@launch
                volatile.update { it.copy(smsBusy = false, error = e.toUserMessage()) }
            }
        }
    }

    fun loginWanxiaoSms(
        phone: String,
        smsCode: String,
        onAutoBound: () -> Unit,
        onDetectedFields: (String?, String?, String?) -> Unit,
    ) {
        val guard = uiGuard
        val epoch = authSession.currentCasAccountEpoch()
        authJob?.cancel()
        authJob = viewModelScope.launch {
            volatile.update { it.copy(loginBusy = true, error = null) }
            try {
                val res = repo.loginWithSms(phone, smsCode)
                if (!isCurrentUi(guard, epoch)) return@launch
                applyLoginResult(res, onAutoBound, onDetectedFields, onNeedSms = {})
            } catch (e: StaleSessionException) {
                if (isCurrentUi(guard, epoch)) {
                    volatile.update { it.copy(loginBusy = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrentUi(guard, epoch)) return@launch
                volatile.update { it.copy(loginBusy = false, error = e.toUserMessage()) }
            }
        }
    }

    fun loginWanxiaoPassword(
        phone: String,
        password: String,
        onAutoBound: () -> Unit,
        onDetectedFields: (String?, String?, String?) -> Unit,
        onNeedSms: () -> Unit,
    ) {
        val guard = uiGuard
        val epoch = authSession.currentCasAccountEpoch()
        authJob?.cancel()
        authJob = viewModelScope.launch {
            volatile.update { it.copy(loginBusy = true, error = null) }
            try {
                val res = repo.loginCloud(phone, password)
                if (!isCurrentUi(guard, epoch)) return@launch
                applyLoginResult(res, onAutoBound, onDetectedFields, onNeedSms)
            } catch (e: StaleSessionException) {
                if (isCurrentUi(guard, epoch)) {
                    volatile.update { it.copy(loginBusy = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrentUi(guard, epoch)) return@launch
                volatile.update { it.copy(loginBusy = false, error = e.toUserMessage()) }
            }
        }
    }

    private fun applyLoginResult(
        res: WanxiaoCloudLoginResult,
        onAutoBound: () -> Unit,
        onDetectedFields: (String?, String?, String?) -> Unit,
        onNeedSms: () -> Unit,
    ) {
        volatile.update {
            it.copy(
                loginBusy = false,
                hasCloudSession = repo.hasCloudToken(),
                savedPhone = repo.savedPhoneHint(),
                detectedSchoolName = res.detectedSchoolName ?: it.detectedSchoolName,
                diagnosticsSummary = res.diagnosticsSummary.ifBlank { it.diagnosticsSummary },
                historyRooms = res.cloudHistoryRooms,
                areas = res.cloudAreas,
                buildings = emptyList(),
                levels = emptyList(),
                rooms = emptyList(),
                message = if (res.success) res.message else null,
                error = when {
                    res.success -> null
                    res.needsSmsVerify -> "${res.message}（已为您切换为短信验证码登录）"
                    else -> res.message
                },
            )
        }
        if (res.success) {
            onDetectedFields(res.detectedSchoolCode, res.detectedPayProId, res.detectedStudentAccount)
            if (res.switchedToDirect) {
                onAutoBound()
            }
        } else if (res.needsSmsVerify) {
            onNeedSms()
        }
    }

    fun loadAreas(schoolCode: String, payProId: String = "0") {
        if (schoolCode.isBlank()) return
        val guard = uiGuard
        val epoch = authSession.currentCasAccountEpoch()
        nodesJob?.cancel()
        nodesJob = viewModelScope.launch {
            volatile.update {
                it.copy(
                    loadingNodes = true,
                    areas = emptyList(),
                    buildings = emptyList(),
                    levels = emptyList(),
                    rooms = emptyList(),
                    error = null,
                )
            }
            try {
                val areaList = repo.fetchAreas(schoolCode, payProId)
                if (!isCurrentUi(guard, epoch)) return@launch
                if (areaList.isNotEmpty()) {
                    volatile.update { it.copy(loadingNodes = false, areas = areaList) }
                } else {
                    // 部分学校不区分校区，直接拉取 areaId=1 楼栋
                    val bldgs = repo.fetchBuildings(schoolCode, areaId = "1", payProId = payProId)
                    if (!isCurrentUi(guard, epoch)) return@launch
                    volatile.update {
                        it.copy(
                            loadingNodes = false,
                            buildings = bldgs,
                            message = if (bldgs.isEmpty()) "云缴费未返回校区/楼栋列表，若本校走「智能水电」请改用上方免登录直查" else null,
                        )
                    }
                }
            } catch (e: StaleSessionException) {
                if (isCurrentUi(guard, epoch)) volatile.update { it.copy(loadingNodes = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrentUi(guard, epoch)) return@launch
                volatile.update { it.copy(loadingNodes = false, error = e.toUserMessage()) }
            }
        }
    }

    fun loadBuildings(schoolCode: String, areaId: String, payProId: String = "0") {
        val guard = uiGuard
        val epoch = authSession.currentCasAccountEpoch()
        nodesJob?.cancel()
        nodesJob = viewModelScope.launch {
            volatile.update {
                it.copy(loadingNodes = true, buildings = emptyList(), levels = emptyList(), rooms = emptyList(), error = null)
            }
            try {
                val list = repo.fetchBuildings(schoolCode, areaId, payProId)
                if (!isCurrentUi(guard, epoch)) return@launch
                volatile.update {
                    it.copy(
                        loadingNodes = false,
                        buildings = list,
                        message = if (list.isEmpty()) "该校区下未返回楼栋列表" else null,
                    )
                }
            } catch (e: StaleSessionException) {
                if (isCurrentUi(guard, epoch)) volatile.update { it.copy(loadingNodes = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrentUi(guard, epoch)) return@launch
                volatile.update { it.copy(loadingNodes = false, error = e.toUserMessage()) }
            }
        }
    }

    fun loadLevelsOrRooms(schoolCode: String, areaId: String, buildId: String, payProId: String = "0") {
        val guard = uiGuard
        val epoch = authSession.currentCasAccountEpoch()
        nodesJob?.cancel()
        nodesJob = viewModelScope.launch {
            volatile.update { it.copy(loadingNodes = true, levels = emptyList(), rooms = emptyList(), error = null) }
            try {
                val levelList = runCatching { repo.fetchLevels(schoolCode, areaId, buildId, payProId) }.getOrDefault(emptyList())
                if (!isCurrentUi(guard, epoch)) return@launch
                if (levelList.isNotEmpty()) {
                    volatile.update { it.copy(loadingNodes = false, levels = levelList) }
                } else {
                    val roomList = repo.fetchRooms(schoolCode, areaId, buildId, levelId = "-1", payProId = payProId)
                    if (!isCurrentUi(guard, epoch)) return@launch
                    volatile.update { it.copy(loadingNodes = false, rooms = roomList) }
                }
            } catch (e: StaleSessionException) {
                if (isCurrentUi(guard, epoch)) volatile.update { it.copy(loadingNodes = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrentUi(guard, epoch)) return@launch
                volatile.update { it.copy(loadingNodes = false, error = e.toUserMessage()) }
            }
        }
    }

    fun loadRooms(schoolCode: String, areaId: String, buildId: String, levelId: String, payProId: String = "0") {
        val guard = uiGuard
        val epoch = authSession.currentCasAccountEpoch()
        nodesJob?.cancel()
        nodesJob = viewModelScope.launch {
            volatile.update { it.copy(loadingNodes = true, rooms = emptyList(), error = null) }
            try {
                val list = repo.fetchRooms(schoolCode, areaId, buildId, levelId, payProId)
                if (!isCurrentUi(guard, epoch)) return@launch
                volatile.update { it.copy(loadingNodes = false, rooms = list) }
            } catch (e: StaleSessionException) {
                if (isCurrentUi(guard, epoch)) volatile.update { it.copy(loadingNodes = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrentUi(guard, epoch)) return@launch
                volatile.update { it.copy(loadingNodes = false, error = e.toUserMessage()) }
            }
        }
    }

    fun bindCloudRoom(schoolCode: String, payProId: String, labelPrefix: String, room: WanxiaoRoomNode, onBound: () -> Unit) {
        val guard = uiGuard
        val epoch = authSession.currentCasAccountEpoch()
        authJob?.cancel()
        authJob = viewModelScope.launch {
            try {
                val cur = repo.getSnapshot().config
                repo.saveConfig(
                    cur.copy(
                        mode = ElectricityMode.CLOUD_LOGIN,
                        schoolCode = schoolCode.trim(),
                        payProId = payProId.trim().ifBlank { "0" },
                        roomVerify = room.id,
                        roomDisplayName = listOf(labelPrefix, room.name).filter { it.isNotBlank() }.joinToString(" "),
                    ),
                )
                if (!isCurrentUi(guard, epoch)) return@launch
                volatile.update { it.copy(error = null, message = "已绑定宿舍：${room.name}") }
                onBound()
                refresh()
            } catch (e: StaleSessionException) {
                if (isCurrentUi(guard, epoch)) volatile.update { it.copy(loading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrentUi(guard, epoch)) return@launch
                volatile.update { it.copy(error = e.toUserMessage()) }
            }
        }
    }

    fun logoutCloud() {
        uiGuard++
        refreshJob?.cancel(); refreshJob = null
        authJob?.cancel(); authJob = null
        nodesJob?.cancel(); nodesJob = null
        repo.clearCloudAuth()
        volatile.update {
            it.copy(
                loading = false,
                loginBusy = false,
                smsBusy = false,
                loadingNodes = false,
                hasCloudSession = false,
                savedPhone = "",
                detectedSchoolName = "",
                diagnosticsSummary = "",
                historyRooms = emptyList(),
                areas = emptyList(),
                buildings = emptyList(),
                levels = emptyList(),
                rooms = emptyList(),
                error = null,
                message = "已清除完美校园登录会话",
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ElectricityScreen(
    scannedRaw: String?,
    onConsumeScan: () -> Unit,
    onOpenScan: () -> Unit,
    onBack: () -> Unit,
    viewModel: ElectricityViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val snap = state.snapshot
    val cfg = snap.config
    val latest = snap.latest

    var editingConfig by remember { mutableStateOf(false) }
    var pendingRechargeRefresh by remember { mutableStateOf(false) }
    val showConfigMode = !cfg.isConfigured || editingConfig

    BackHandler(enabled = editingConfig && cfg.isConfigured) {
        editingConfig = false
    }

    LifecycleResumeEffect(pendingRechargeRefresh) {
        if (pendingRechargeRefresh) {
            pendingRechargeRefresh = false
            viewModel.refresh()
        }
        onPauseOrDispose { }
    }

    var tab by remember(cfg.isConfigured) {
        mutableStateOf(if (cfg.isConfigured) cfg.mode else ElectricityMode.DIRECT_ROOM)
    }
    var useSmsLogin by remember { mutableStateOf(true) }
    var showAdvancedDirect by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }

    var schoolCode by remember(cfg.schoolCode) { mutableStateOf(cfg.schoolCode) }
    var payProId by remember(cfg.payProId) { mutableStateOf(cfg.payProId.ifBlank { "0" }) }
    var roomVerify by remember(cfg.roomVerify) { mutableStateOf(cfg.roomVerify) }
    var roomDisplayName by remember(cfg.roomDisplayName) { mutableStateOf(cfg.roomDisplayName) }
    var studentAccount by remember(cfg.studentAccount, state.defaultStudentAccount) {
        mutableStateOf(cfg.studentAccount.ifBlank { state.defaultStudentAccount })
    }
    var thresholdText by remember(cfg.lowBalanceThreshold) { mutableStateOf(cfg.lowBalanceThreshold.toInt().toString()) }
    var pasteLink by remember { mutableStateOf("") }

    var phone by remember(state.savedPhone) { mutableStateOf(state.savedPhone) }
    var smsCode by remember { mutableStateOf("") }
    var smsCooldownDeadline by remember { mutableLongStateOf(0L) }
    val smsCooldownSeconds = rememberDeadlineCountdownSeconds(smsCooldownDeadline, SmsCooldown::remainingSeconds)
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }

    var selectedArea by remember { mutableStateOf<WanxiaoRoomNode?>(null) }
    var selectedBuilding by remember { mutableStateOf<WanxiaoRoomNode?>(null) }
    var selectedLevel by remember { mutableStateOf<WanxiaoRoomNode?>(null) }

    LaunchedEffect(state.message) {
        val m = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        viewModel.consumeMessage()
    }

    LaunchedEffect(scannedRaw) {
        if (!scannedRaw.isNullOrBlank()) {
            val parsed = WanxiaoCrypto.parseWanxiaoLink(scannedRaw)
            parsed.schoolCode?.let { schoolCode = it }
            parsed.roomVerify?.let { roomVerify = it }
            parsed.payProId?.let { payProId = it }
            pasteLink = scannedRaw
            tab = ElectricityMode.DIRECT_ROOM
            showAdvancedDirect = true
            editingConfig = true
            onConsumeScan()
        }
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        snackbarHost = { AppleCenterHudHost(snackbar) },
        topBar = {
            TopAppBar(
                modifier = Modifier.liquidGlassTopBar(),
                colors = appTopBarColors(),
                title = { Text(if (showConfigMode) "配置宿舍电费" else "宿舍电费") },
                navigationIcon = {
                    AppleGlassBackButton(onClick = { if (editingConfig && cfg.isConfigured) editingConfig = false else onBack() })
                },
                actions = {
                    if (showConfigMode && cfg.isConfigured) {
                        TextButton(onClick = { editingConfig = false }) { Text("查看电量") }
                    } else if (!showConfigMode) {
                        IconButton(onClick = { editingConfig = true }) {
                            MorphIcon(AppIcons.Settings, contentDescription = "宿舍与账号设置", size = 20.dp)
                        }
                    }
                },
            )
        },
    ) { padding ->
        if (showConfigMode) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .imePadding(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                state.error?.takeIf { it.isNotBlank() }?.let { errMsg ->
                    item(key = "cfg_err") {
                        ErrorStateCard(
                            title = "完美校园提示",
                            message = errMsg,
                        )
                    }
                }

                item(key = "mode_switch") {
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Text("绑定宿舍电表", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ElectricityModeTile(
                                title = "学号免登查询",
                                subtitle = "推荐 · 仅需学号",
                                selected = tab == ElectricityMode.DIRECT_ROOM,
                                onClick = { tab = ElectricityMode.DIRECT_ROOM },
                                modifier = Modifier.weight(1f),
                            )
                            ElectricityModeTile(
                                title = "完美校园登录",
                                subtitle = "识别学校与宿舍",
                                selected = tab == ElectricityMode.CLOUD_LOGIN,
                                onClick = { tab = ElectricityMode.CLOUD_LOGIN },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                if (tab == ElectricityMode.DIRECT_ROOM) {
                    item(key = "direct_form") {
                        BentoCard(modifier = Modifier.fillMaxWidth()) {
                            Text("学号直查", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(10.dp))
                            HyperTextField(
                                value = schoolCode,
                                onValueChange = { schoolCode = it.filter(Char::isDigit) },
                                label = { Text("学校编码 *") },
                                supportingText = if (state.detectedSchoolName.isNotBlank()) {
                                    { Text(state.detectedSchoolName) }
                                } else {
                                    null
                                },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(10.dp))
                            HyperTextField(
                                value = studentAccount,
                                onValueChange = { studentAccount = it.trim() },
                                label = { Text("学号 *") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))

                            // 折叠高级选项：电费链接扫码解析 / 指定 roomverify / 低电预警阈值
                            TextButton(
                                onClick = { showAdvancedDirect = !showAdvancedDirect },
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            ) {
                                Text(if (showAdvancedDirect) "收起高级选项" else "高级选项")
                                Spacer(Modifier.width(4.dp))
                                MorphIcon(
                                    icon = if (showAdvancedDirect) AppIcons.ExpandLess else AppIcons.ExpandMore,
                                    contentDescription = null,
                                    size = 18.dp,
                                )
                            }

                            val reduceMotion = rememberReduceMotion()
                            AnimatedVisibility(
                                visible = showAdvancedDirect,
                                enter = expandVertically(if (reduceMotion) snap() else AppMotion.panelSpec()) +
                                    fadeIn(if (reduceMotion) snap() else AppMotion.navFadeInSpec()),
                                exit = shrinkVertically(if (reduceMotion) snap() else AppMotion.panelSpec(180)) +
                                    fadeOut(if (reduceMotion) snap() else AppMotion.navFadeOutSpec()),
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Spacer(Modifier.height(6.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        HyperTextField(
                                            value = pasteLink,
                                            onValueChange = { next ->
                                                pasteLink = next
                                                val parsed = WanxiaoCrypto.parseWanxiaoLink(next)
                                                parsed.schoolCode?.let { schoolCode = it }
                                                parsed.roomVerify?.let { roomVerify = it }
                                                parsed.payProId?.let { payProId = it }
                                            },
                                            label = { Text("电费链接（可选）") },
                                            singleLine = true,
                                            modifier = Modifier.weight(1f),
                                        )
                                        IconButton(onClick = onOpenScan) {
                                            MorphIcon(AppIcons.QrCodeScanner, contentDescription = "扫码识别链接", size = 20.dp)
                                        }
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    HyperTextField(
                                        value = roomVerify,
                                        onValueChange = { roomVerify = it },
                                        label = { Text("房间编码（留空自动查）") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        HyperTextField(
                                            value = roomDisplayName,
                                            onValueChange = { roomDisplayName = it },
                                            label = { Text("宿舍昵称（可选）") },
                                            singleLine = true,
                                            modifier = Modifier.weight(1f),
                                        )
                                        HyperTextField(
                                            value = thresholdText,
                                            onValueChange = { thresholdText = it.filter(Char::isDigit) },
                                            label = { Text("预警(度)") },
                                            singleLine = true,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier.width(120.dp),
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(14.dp))
                            Button(
                                onClick = {
                                    viewModel.saveDirectConfig(
                                        schoolCode = schoolCode,
                                        studentAccount = studentAccount,
                                        roomVerify = roomVerify,
                                        roomDisplayName = roomDisplayName,
                                        payProId = payProId,
                                        threshold = thresholdText.toDoubleOrNull() ?: 10.0,
                                        onSuccess = { editingConfig = false },
                                    )
                                },
                                enabled = !state.loading && schoolCode.isNotBlank() &&
                                    (studentAccount.isNotBlank() || roomVerify.isNotBlank()),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (state.loading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("查询中…")
                                } else {
                                    Text("查询电费")
                                }
                            }
                        }
                    }
                } else {
                    item(key = "cloud_tip") {
                        PrecisionSurface(
                            shape = RoundedCornerShape(AppRadii.Nested),
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                                .copy(alpha = 0.65f)
                                .opaqueCardColor(MaterialTheme.colorScheme.surface),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "登录一次即可识别学校与宿舍，完成后自动切回学号直查。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }

                    if (!state.hasCloudSession) {
                        item(key = "cloud_login_card") {
                            BentoCard(modifier = Modifier.fillMaxWidth()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = useSmsLogin,
                                        onClick = { useSmsLogin = true },
                                        label = { Text("短信验证码登录") },
                                    )
                                    FilterChip(
                                        selected = !useSmsLogin,
                                        onClick = { useSmsLogin = false },
                                        label = { Text("密码登录") },
                                    )
                                }
                                Spacer(Modifier.height(12.dp))
                                HyperTextField(
                                    value = phone,
                                    onValueChange = { phone = it.filter(Char::isDigit).take(11) },
                                    label = { Text("11 位完美校园手机号") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(Modifier.height(10.dp))

                                if (useSmsLogin) {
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
                                            onClick = {
                                                viewModel.sendWanxiaoSms(phone) {
                                                    smsCooldownDeadline = SmsCooldown.deadlineAfter(System.currentTimeMillis())
                                                }
                                            },
                                            enabled = !state.smsBusy && !state.loginBusy && smsCooldownSeconds == 0 && phone.length == 11,
                                            modifier = Modifier.height(56.dp),
                                        ) {
                                            if (state.smsBusy) {
                                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                            } else {
                                                Text(if (smsCooldownSeconds > 0) "${smsCooldownSeconds}s" else "获取验证码")
                                            }
                                        }
                                    }
                                } else {
                                    HyperTextField(
                                        value = password,
                                        onValueChange = { password = it },
                                        label = { Text("完美校园密码") },
                                        singleLine = true,
                                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                        trailingIcon = {
                                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                                MorphIcon(
                                                    icon = if (passwordVisible) AppIcons.VisibilityOff else AppIcons.Visibility,
                                                    contentDescription = if (passwordVisible) "隐藏密码" else "显示密码",
                                                )
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }

                                Spacer(Modifier.height(14.dp))
                                Button(
                                    onClick = {
                                        val onDetected: (String?, String?, String?) -> Unit = { detSc, detPay, detStu ->
                                            if (!detSc.isNullOrBlank()) schoolCode = detSc
                                            if (!detPay.isNullOrBlank()) payProId = detPay
                                            if (!detStu.isNullOrBlank()) studentAccount = detStu
                                        }
                                        if (useSmsLogin) {
                                            viewModel.loginWanxiaoSms(
                                                phone = phone,
                                                smsCode = smsCode,
                                                onAutoBound = { editingConfig = false },
                                                onDetectedFields = onDetected,
                                            )
                                        } else {
                                            viewModel.loginWanxiaoPassword(
                                                phone = phone,
                                                password = password,
                                                onAutoBound = { editingConfig = false },
                                                onDetectedFields = onDetected,
                                                onNeedSms = { useSmsLogin = true },
                                            )
                                        }
                                    },
                                    enabled = !state.loginBusy && !state.smsBusy && phone.length == 11 &&
                                        (if (useSmsLogin) smsCode.length >= 4 else password.isNotBlank()),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    if (state.loginBusy) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onPrimary,
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text("登录中…")
                                    } else {
                                        Text(if (useSmsLogin) "验证码登录" else "密码登录")
                                    }
                                }
                            }
                        }
                    } else {
                        item(key = "cloud_session_card") {
                            BentoCard(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "已登录完美校园 ${state.savedPhone}",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        if (state.detectedSchoolName.isNotBlank()) {
                                            Text(
                                                text = "识别学校：${state.detectedSchoolName}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                    TextButton(
                                        onClick = viewModel::logoutCloud,
                                        contentPadding = PaddingValues(start = 10.dp, top = 4.dp, end = 0.dp, bottom = 4.dp),
                                    ) { Text("退出登录") }
                                }
                                Spacer(Modifier.height(10.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    HyperTextField(
                                        value = schoolCode,
                                        onValueChange = { schoolCode = it.filter(Char::isDigit) },
                                        label = { Text("学校编码") },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier.weight(1f),
                                    )
                                    HyperTextField(
                                        value = payProId,
                                        onValueChange = { payProId = it.filter(Char::isDigit) },
                                        label = { Text("电费项目 ID") },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier.width(120.dp),
                                    )
                                }
                                Spacer(Modifier.height(10.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    HyperSecondaryButton(
                                        onClick = {
                                            tab = ElectricityMode.DIRECT_ROOM
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                        modifier = Modifier.weight(1f),
                                    ) { Text("改用学号免登", maxLines = 1, softWrap = false) }
                                    Button(
                                        onClick = {
                                            selectedArea = null
                                            selectedBuilding = null
                                            selectedLevel = null
                                            viewModel.loadAreas(schoolCode, payProId)
                                        },
                                        enabled = !state.loadingNodes && schoolCode.isNotBlank(),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                        modifier = Modifier.weight(1f),
                                    ) { Text("拉取校区", maxLines = 1, softWrap = false) }
                                }
                                if (state.loadingNodes) {
                                    Spacer(Modifier.height(10.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                        Text("正在拉取宿舍列表…", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }

                        // 云缴费历史缴费宿舍（一键直绑）
                        if (state.historyRooms.isNotEmpty()) {
                            item(key = "hist_rooms_hdr") {
                                ExpressiveSectionHeader(title = "历史缴费宿舍（点击直接绑定）")
                            }
                            items(state.historyRooms, key = { "hr_${it.id}" }) { hr ->
                                PrecisionSurface(
                                    onClick = {
                                        viewModel.bindCloudRoom(schoolCode, payProId, "", hr) {
                                            editingConfig = false
                                        }
                                    },
                                    shape = RoundedCornerShape(AppRadii.Nested),
                                    containerColor = MaterialTheme.colorScheme.primaryContainer
                                        .copy(alpha = 0.65f)
                                        .opaqueCardColor(MaterialTheme.colorScheme.surface),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = hr.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    )
                                }
                            }
                        }

                        // 四级联选：1. 校区 → 2. 楼栋 → 3. 楼层 → 4. 房间
                        if (state.areas.isNotEmpty()) {
                            item(key = "area_hdr") {
                                ExpressiveSectionHeader(title = "1. 选择校区（${state.areas.size}）")
                            }
                            items(state.areas, key = { "a_${it.id}" }) { area ->
                                val picked = selectedArea?.id == area.id
                                NodePickRow(
                                    label = area.name,
                                    picked = picked,
                                    onClick = {
                                        selectedArea = area
                                        selectedBuilding = null
                                        selectedLevel = null
                                        viewModel.loadBuildings(schoolCode, area.id, payProId)
                                    },
                                )
                            }
                        }

                        if (state.buildings.isNotEmpty()) {
                            item(key = "bldg_hdr") {
                                ExpressiveSectionHeader(title = "2. 选择公寓楼栋（${state.buildings.size}）")
                            }
                            items(state.buildings, key = { "b_${it.id}" }) { b ->
                                val picked = selectedBuilding?.id == b.id
                                NodePickRow(
                                    label = b.name,
                                    picked = picked,
                                    onClick = {
                                        selectedBuilding = b
                                        selectedLevel = null
                                        viewModel.loadLevelsOrRooms(schoolCode, selectedArea?.id ?: "1", b.id, payProId)
                                    },
                                )
                            }
                        }

                        if (state.levels.isNotEmpty()) {
                            item(key = "lvl_hdr") {
                                ExpressiveSectionHeader(title = "3. 选择楼层（${state.levels.size}）")
                            }
                            items(state.levels, key = { "l_${it.id}" }) { l ->
                                val picked = selectedLevel?.id == l.id
                                NodePickRow(
                                    label = l.name,
                                    picked = picked,
                                    onClick = {
                                        selectedLevel = l
                                        viewModel.loadRooms(
                                            schoolCode = schoolCode,
                                            areaId = selectedArea?.id ?: "1",
                                            buildId = selectedBuilding?.id.orEmpty(),
                                            levelId = l.id,
                                            payProId = payProId,
                                        )
                                    },
                                )
                            }
                        }

                        if (state.rooms.isNotEmpty()) {
                            item(key = "room_hdr") {
                                ExpressiveSectionHeader(title = "点击绑定宿舍房间（${state.rooms.size}）")
                            }
                            items(state.rooms, key = { "r_${it.id}" }) { r ->
                                NodePickRow(
                                    label = r.name,
                                    picked = false,
                                    onClick = {
                                        val prefix = listOfNotNull(selectedArea?.name, selectedBuilding?.name)
                                            .filter { it.isNotBlank() }
                                            .joinToString(" ")
                                        viewModel.bindCloudRoom(schoolCode, payProId, prefix, r) {
                                            editingConfig = false
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                // 可折叠脱敏探测详情（仅展示学校名/编码/接口结果，绝不含密码、Token、Cookie）
                if (state.diagnosticsSummary.isNotBlank()) {
                    item(key = "diag_card") {
                        BentoCard(modifier = Modifier.fillMaxWidth()) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = "查询详情",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { showDiagnostics = !showDiagnostics }) {
                                    Text(if (showDiagnostics) "收起" else "展开")
                                }
                            }
                            if (showDiagnostics) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = state.diagnosticsSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(6.dp))
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    val (diagCopied, markDiagCopied) = rememberCopyMorphTrigger()
                                    TextButton(
                                        onClick = {
                                            context.copyPlainText("wanxiao_diag", state.diagnosticsSummary)
                                            markDiagCopied()
                                            viewModel.notifyMessage("已复制")
                                        },
                                    ) {
                                        MorphIcon(
                                            icon = if (diagCopied) AppIcons.Check else AppIcons.ContentCopy,
                                            contentDescription = null,
                                            size = 15.dp,
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(if (diagCopied) "已复制" else "复制")
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "bottom_pad") {
                    Spacer(Modifier.height(24.dp))
                }
            }
        } else {
            HyperPullToRefreshBox(
                loading = state.loading,
                onRefresh = viewModel::refresh,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    state.error?.takeIf { it.isNotBlank() }?.let { errMsg ->
                        item(key = "err") {
                            ErrorStateCard(
                                title = "电费刷新提示",
                                message = errMsg,
                                primaryLabel = "重试",
                                onPrimary = viewModel::refresh,
                            )
                        }
                    }

                    item(key = "hero") {
                        ElectricityHeroCard(
                            snapshot = snap,
                            onEdit = { editingConfig = true },
                            onRecharge = {
                                val hint = latest?.roomFullName?.ifBlank { cfg.roomDisplayName }
                                    ?.ifBlank { cfg.studentAccount }
                                    .orEmpty()
                                val res = CampusRechargeLauncher.launchWanxiaoRecharge(
                                    context = context,
                                    roomHint = hint,
                                    isWater = false,
                                )
                                if (res.launched) pendingRechargeRefresh = true
                                viewModel.notifyMessage(res.message)
                            },
                        )
                    }

                    // 同宿舍预付费水表卡片（完美校园智能水电一并返回，清晰分卡不与电表混淆）
                    snap.waterMeter?.let { water ->
                        item(key = "water_meter") {
                            DormWaterMeterCard(
                                water = water,
                                onRecharge = {
                                    val hint = latest?.roomFullName?.ifBlank { cfg.roomDisplayName }
                                        ?.ifBlank { cfg.studentAccount }
                                        .orEmpty()
                                    val res = CampusRechargeLauncher.launchWanxiaoRecharge(
                                        context = context,
                                        roomHint = hint,
                                        isWater = true,
                                    )
                                    if (res.launched) pendingRechargeRefresh = true
                                    viewModel.notifyMessage(res.message)
                                },
                            )
                        }
                    }

                    // 多房间/多电表切换区（例如 寝室照明 + 空调）
                    if (snap.boundMeters.size > 1) {
                        item(key = "meters_hdr") {
                            ExpressiveSectionHeader(title = "已绑定宿舍与电表（${snap.boundMeters.size}）")
                        }
                        items(snap.boundMeters, key = { "m_${it.roomVerify}" }) { meter ->
                            BoundMeterRow(
                                meter = meter,
                                selected = meter.roomVerify == cfg.roomVerify,
                                lowThreshold = cfg.lowBalanceThreshold,
                                onClick = { viewModel.selectBoundMeter(meter.roomVerify) },
                            )
                        }
                    }

                    val dailyAvg = snap.dailyAverageKwh()
                    val estDays = snap.estimatedDaysLeft()
                    if (snap.weeklyDailyUses.isNotEmpty() || snap.history.size >= 2) {
                        item(key = "chart") {
                            ElectricityTrendCard(
                                weekly = snap.weeklyDailyUses,
                                history = snap.history,
                                dailyAvg = dailyAvg,
                                estimatedDays = estDays,
                            )
                        }
                    }

                    if (snap.history.isNotEmpty()) {
                        item(key = "hist_hdr") {
                            ExpressiveSectionHeader(title = "抄表记录（最近 ${snap.history.size} 次）")
                        }
                        val desc = snap.history.sortedByDescending { it.timestampMillis }.take(30)
                        itemsIndexed(desc, key = { idx, r -> "${r.dateKey}_${r.timestampMillis}_$idx" }) { idx, item ->
                            val prev = desc.getOrNull(idx + 1)
                            val delta = prev?.let { item.remainingKwh - it.remainingKwh }
                            ElectricityHistoryRow(reading = item, deltaFromPrev = delta)
                        }
                    } else if (latest == null) {
                        item(key = "waiting_first") {
                            BentoCard(modifier = Modifier.fillMaxWidth()) {
                                Text("已保存宿舍配置，下拉页面即可获取实时剩余电量。", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ElectricityModeTile(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shadowElevation = if (selected) AppElevation.ControlFocused else AppElevation.Card,
        onClick = onClick,
        shape = RoundedCornerShape(AppRadii.Nested),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        tonalElevation = 0.dp,
        modifier = modifier.heightIn(min = 58.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun NodePickRow(
    label: String,
    picked: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(AppRadii.Nested),
        color = if (picked) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun BoundMeterRow(
    meter: BoundDormMeter,
    selected: Boolean,
    lowThreshold: Double,
    onClick: () -> Unit,
) {
    val low = (meter.remainingKwh ?: Double.MAX_VALUE) <= lowThreshold
    PrecisionSurface(
        onClick = onClick,
        shape = RoundedCornerShape(AppRadii.Container),
        containerColor = when {
            selected -> MaterialTheme.colorScheme.primaryContainer
                .copy(alpha = 0.72f)
                .opaqueCardColor(MaterialTheme.colorScheme.surface)
            else -> MaterialTheme.colorScheme.surfaceContainerLow
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = meter.roomName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOf(meter.deviceName, meter.statusLabel)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = meter.remainingKwh?.let { "${"%.1f".format(it)} 度" } ?: "--",
                style = MaterialTheme.typography.titleMedium.tabular(),
                fontWeight = FontWeight.Bold,
                color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ElectricityHeroCard(
    snapshot: ElectricitySnapshot,
    onEdit: () -> Unit,
    onRecharge: () -> Unit,
) {
    val latest = snapshot.latest
    val low = snapshot.isLowBalance
    val estDays = snapshot.estimatedDaysLeft()
    val dailyAvg = snapshot.dailyAverageKwh()
    val roomLabel = latest?.roomFullName?.ifBlank { snapshot.config.roomDisplayName }
        ?: snapshot.config.roomDisplayName.ifBlank { "房间 ${snapshot.config.roomVerify}" }
    val modeLabel = buildString {
        if (snapshot.config.schoolName.isNotBlank()) {
            append(snapshot.config.schoolName)
            append(" · ")
        }
        append(if (snapshot.config.mode == ElectricityMode.CLOUD_LOGIN) "云缴费模式" else "智能水电免登录")
    }

    BentoCard(
        modifier = Modifier.fillMaxWidth(),
        containerColor = if (low) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        contentColor = if (low) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(AppRadii.Control),
                color = if (low) MaterialTheme.colorScheme.error.copy(alpha = 0.16f) else MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                modifier = Modifier.size(38.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    MorphIcon(
                        icon = if (low) AppIcons.Warning else AppIcons.Bolt,
                        contentDescription = null,
                        tint = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        size = 20.dp,
                        active = true,
                        drawOnEnter = true,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = roomLabel,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = modeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            TextButton(
                onClick = onEdit,
                contentPadding = PaddingValues(start = 10.dp, top = 4.dp, end = 0.dp, bottom = 4.dp),
            ) { Text("配置/切换", maxLines = 1, softWrap = false) }
        }

        Spacer(Modifier.height(14.dp))
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (latest != null) {
                AnimatedNumberText(
                    targetValue = latest.remainingKwh,
                    formatter = { "%.2f".format(it) },
                    style = MaterialTheme.typography.displaySmall.copy(fontSize = 40.sp, lineHeight = 44.sp),
                    fontWeight = FontWeight.Bold,
                    color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "度",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                latest.unitPriceYuan?.takeIf { it > 0.0 }?.let { price ->
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "约 ¥${"%.1f".format(latest.remainingKwh * price)} · ${"%.2f".format(price)}元/度",
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 7.dp),
                    )
                }
            } else {
                Text("--.- 度", style = MaterialTheme.typography.displaySmall.tabular(), fontWeight = FontWeight.Bold)
            }
        }

        val hasAnyHeroPills = (latest != null && (latest.todayUseKwh != null || latest.lineStatusLabel.isNotBlank())) ||
            low || estDays != null || dailyAvg != null
        if (hasAnyHeroPills) {
            Spacer(Modifier.height(10.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                latest?.todayUseKwh?.let { todayUse ->
                    StatusPill(
                        text = "今日已用 ${"%.2f".format(todayUse)} 度",
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (latest != null && latest.lineStatusLabel.isNotBlank()) {
                    StatusPill(
                        text = latest.lineStatusLabel,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                if (low) {
                    StatusPill(
                        text = "低于 ${snapshot.config.lowBalanceThreshold.toInt()} 度预警",
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    )
                }
                if (estDays != null) {
                    StatusPill(
                        text = "预计可用约 $estDays 天",
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                if (dailyAvg != null) {
                    StatusPill(
                        text = "日均 ${"%.1f".format(dailyAvg)} 度",
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (snapshot.updatedAtMillis > 0L) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                FreshnessBadge(updatedAtMillis = snapshot.updatedAtMillis)
                Button(
                    onClick = onRecharge,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    MorphIcon(AppIcons.AddCard, contentDescription = null, size = 16.dp)
                    Spacer(Modifier.width(5.dp))
                    Text("支付宝充值", style = MaterialTheme.typography.labelLarge)
                }
            }
        } else {
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onRecharge,
                modifier = Modifier.fillMaxWidth(),
            ) {
                MorphIcon(AppIcons.AddCard, contentDescription = null, size = 17.dp)
                Spacer(Modifier.width(6.dp))
                Text("支付宝「完美校园」充宿舍电费")
            }
        }
    }
}

@Composable
private fun DormWaterMeterCard(
    water: DormWaterMeter,
    onRecharge: () -> Unit,
) {
    val waterTint = Color(0xFF0284C7)
    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(AppRadii.Control),
                color = waterTint.copy(alpha = 0.12f),
                modifier = Modifier.size(38.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    MorphIcon(
                        icon = AppIcons.WaterDrop,
                        contentDescription = null,
                        tint = waterTint,
                        size = 20.dp,
                        active = true,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "同宿舍预付费水表",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub = buildList {
                    water.todayUseTons?.let { add("今日 ${"%.1f".format(it)} 吨") }
                    water.unitPriceYuan?.takeIf { it > 0.0 }?.let { add("${"%.1f".format(it)}元/吨") }
                }.joinToString(" · ")
                if (sub.isNotBlank()) {
                    Text(
                        text = sub,
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                text = "${"%.1f".format(water.remainingTons)} 吨",
                style = MaterialTheme.typography.titleMedium.tabular(),
                fontWeight = FontWeight.Bold,
                color = waterTint,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (water.statusLabel.isNotBlank()) {
                StatusPill(
                    text = water.statusLabel,
                    containerColor = waterTint.copy(alpha = 0.12f),
                    contentColor = waterTint,
                )
            }
            Spacer(Modifier.weight(1f))
            HyperSecondaryButton(
                onClick = onRecharge,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                MorphIcon(AppIcons.AddCard, contentDescription = null, size = 15.dp)
                Spacer(Modifier.width(4.dp))
                Text("支付宝充水费", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun ElectricityTrendCard(
    weekly: List<DailyElectricUse>,
    history: List<ElectricityReading>,
    dailyAvg: Double?,
    estimatedDays: Int?,
) {
    val points: List<Pair<String, Double>> = remember(weekly, history) {
        if (weekly.isNotEmpty()) {
            weekly.takeLast(7).map { it.dayDate.takeLast(5) to it.dayUseKwh }
        } else {
            history.sortedBy { it.timestampMillis }.takeLast(14).map { it.dateKey.takeLast(5) to it.remainingKwh }
        }
    }
    if (points.size < 2) return
    val isDailyBar = weekly.isNotEmpty()
    val lineColor = MaterialTheme.colorScheme.primary
    val fillTop = lineColor.copy(alpha = 0.22f)
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)
    val valueTextColor = MaterialTheme.colorScheme.onSurface
    val dateTextColor = MaterialTheme.colorScheme.onSurfaceVariant
    val textMeasurer = rememberTextMeasurer()
    val valueLabelStyle = MaterialTheme.typography.labelSmall.tabular().copy(
        fontSize = 10.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = valueTextColor,
    )
    val dateLabelStyle = MaterialTheme.typography.labelSmall.tabular().copy(
        fontSize = 10.sp,
        color = dateTextColor,
    )
    val totalUse = remember(points, isDailyBar) {
        if (isDailyBar) points.sumOf { it.second } else null
    }

    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (isDailyBar) "近 ${points.size} 天日耗电（度）" else "近 ${points.size} 次剩余电量趋势（度）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            val summaryText = buildString {
                if (totalUse != null) append("共 ${"%.1f".format(totalUse)} 度")
                if (dailyAvg != null) {
                    if (isNotEmpty()) append(" · ")
                    append("日均 ${"%.1f".format(dailyAvg)} 度")
                }
                if (estimatedDays != null && totalUse == null) {
                    if (isNotEmpty()) append(" · ")
                    append("约 $estimatedDays 天")
                }
            }
            if (summaryText.isNotBlank()) {
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(164.dp),
        ) {
            val minV = points.minOf { it.second }
            val maxV = points.maxOf { it.second }
            val span = (maxV - minV).coerceAtLeast(1.0)
            val padX = 22.dp.toPx()
            val padTop = 26.dp.toPx()
            val padBottom = 26.dp.toPx()
            val w = (size.width - padX * 2).coerceAtLeast(1f)
            val h = (size.height - padTop - padBottom).coerceAtLeast(1f)
            val bottomY = size.height - padBottom

            for (g in 0..2) {
                val gy = padTop + h * (g / 2f)
                drawLine(gridColor, Offset(padX, gy), Offset(size.width - padX, gy), strokeWidth = 1.dp.toPx())
            }

            val coords = points.mapIndexed { i, (_, v) ->
                val x = padX + w * (i.toFloat() / (points.size - 1).coerceAtLeast(1))
                val norm = ((v - minV) / span).toFloat().coerceIn(0f, 1f)
                val y = padTop + h * (1f - norm)
                Offset(x, y)
            }

            val linePath = Path().apply {
                coords.forEachIndexed { idx, pt ->
                    if (idx == 0) moveTo(pt.x, pt.y) else lineTo(pt.x, pt.y)
                }
            }
            val fillPath = Path().apply {
                addPath(linePath)
                lineTo(coords.last().x, bottomY)
                lineTo(coords.first().x, bottomY)
                close()
            }
            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(listOf(fillTop, Color.Transparent), startY = padTop, endY = bottomY),
            )
            drawPath(
                path = linePath,
                color = lineColor,
                style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round),
            )

            val showAllLabels = points.size <= 7
            val keyIndices = setOf(0, points.size / 2, points.lastIndex)
            coords.forEachIndexed { idx, pt ->
                drawCircle(color = Color.White, radius = 4.5.dp.toPx(), center = pt)
                drawCircle(color = lineColor, radius = 3.dp.toPx(), center = pt)

                if (showAllLabels || idx in keyIndices) {
                    val valueStr = formatChartKwh(points[idx].second)
                    val measuredVal = textMeasurer.measure(text = valueStr, style = valueLabelStyle)
                    val valX = (pt.x - measuredVal.size.width / 2f)
                        .coerceIn(2f, (size.width - measuredVal.size.width - 2f).coerceAtLeast(2f))
                    val valY = (pt.y - measuredVal.size.height - 6.dp.toPx()).coerceAtLeast(1f)
                    drawText(
                        textLayoutResult = measuredVal,
                        topLeft = Offset(valX, valY),
                    )

                    val dateStr = points[idx].first
                    val measuredDate = textMeasurer.measure(text = dateStr, style = dateLabelStyle)
                    val dateX = (pt.x - measuredDate.size.width / 2f)
                        .coerceIn(2f, (size.width - measuredDate.size.width - 2f).coerceAtLeast(2f))
                    val dateY = (bottomY + 6.dp.toPx())
                        .coerceAtMost((size.height - measuredDate.size.height - 1f).coerceAtLeast(bottomY))
                    drawText(
                        textLayoutResult = measuredDate,
                        topLeft = Offset(dateX, dateY),
                    )
                }
            }
        }
    }
}

private fun formatChartKwh(kwh: Double): String {
    if (kwh <= 0.005) return "0"
    val roundedTenths = kotlin.math.round(kwh * 10.0) / 10.0
    return if (kwh < 10.0 && kotlin.math.abs(kwh - roundedTenths) >= 0.01) {
        "%.2f".format(kwh)
    } else {
        "%.1f".format(kwh)
    }
}

@Composable
private fun ElectricityHistoryRow(
    reading: ElectricityReading,
    deltaFromPrev: Double?,
) {
    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = reading.dateKey,
                    style = MaterialTheme.typography.titleSmall.tabular(),
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = reading.sourceLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (deltaFromPrev != null && kotlin.math.abs(deltaFromPrev) >= 0.05) {
                val recharged = deltaFromPrev > 0
                StatusPill(
                    text = if (recharged) "+${"%.1f".format(deltaFromPrev)} 度" else "${"%.1f".format(deltaFromPrev)} 度",
                    containerColor = if (recharged) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (recharged) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Spacer(Modifier.width(10.dp))
            }
            Text(
                text = "${"%.1f".format(reading.remainingKwh)} 度",
                style = MaterialTheme.typography.titleMedium.tabular(),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
