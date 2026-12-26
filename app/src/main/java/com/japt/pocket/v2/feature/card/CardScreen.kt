package com.japt.pocket.v2.feature.card

import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor
import com.japt.pocket.v2.core.designsystem.appTopBarColors
import com.japt.pocket.v2.core.designsystem.liquidGlassTopBar

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandIn
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.HyperTextField
import com.japt.pocket.v2.core.designsystem.copyPlainText
import com.japt.pocket.v2.core.designsystem.rememberDeadlineCountdownSeconds
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AnimatedNumberText
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.HyperPullToRefreshBox
import com.japt.pocket.v2.core.designsystem.EmptyStateCard
import com.japt.pocket.v2.core.designsystem.ErrorStateCard
import com.japt.pocket.v2.core.designsystem.FreshnessBadge
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.SkeletonHeroCard
import com.japt.pocket.v2.core.designsystem.SkeletonListItems
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.rememberCopyMorphTrigger
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import com.japt.pocket.v2.core.designsystem.tabular
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.core.recharge.CampusRechargeLauncher
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.portal.CampusCardSnapshot
import com.japt.pocket.v2.data.portal.CardField
import com.japt.pocket.v2.data.portal.PortalOverviewParser
import com.japt.pocket.v2.data.portal.PortalRepository
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardRepository
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardSnapshot
import com.japt.pocket.v2.data.wanxiao.SmsCooldown
import com.japt.pocket.v2.data.wanxiao.StaleSessionException
import com.japt.pocket.v2.domain.auth.AuthKind
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class CardUiState(
    val casConnected: Boolean = false,
    val wanxiaoConnected: Boolean = false,
    val wanxiaoCard: WanxiaoCardSnapshot? = null,
    val wanxiaoUpdatedAtMillis: Long = 0L,
    val wanxiaoPhoneHint: String = "",
    val snapshot: CampusCardSnapshot? = null,
    val updatedAtMillis: Long = 0L,
    val loading: Boolean = false,
    val authBusy: Boolean = false,
    val error: String? = null,
    val requiresWanxiaoLogin: Boolean = false,
    val requiresLogin: Boolean = false,
    val snackbarMessage: String? = null,
)

@HiltViewModel
class CardViewModel @Inject constructor(
    private val authSession: AuthSessionController,
    private val portalRepository: PortalRepository,
    private val wanxiaoCardRepository: WanxiaoCardRepository,
) : ViewModel() {

    private data class LoadStatus(
        val loading: Boolean = false,
        val authBusy: Boolean = false,
        val error: String? = null,
        val requiresWanxiaoLogin: Boolean = false,
        val requiresLogin: Boolean = false,
        val snackbarMessage: String? = null,
    )

    private val status = MutableStateFlow(LoadStatus())
    private var lastCasVersion: Long = Long.MIN_VALUE
    private var casEpochSeen: Long = authSession.currentCasAccountEpoch()
    private var sessionGuard: Long = 0L
    private var wanxiaoRefreshJob: Job? = null
    private var portalRefreshJob: Job? = null
    private var wanxiaoAuthJob: Job? = null

    private fun isCurrentGuard(guard: Long, epoch: Long): Boolean =
        guard == sessionGuard && epoch == authSession.currentCasAccountEpoch()

    init {
        viewModelScope.launch {
            if (wanxiaoCardRepository.hasLoginSession()) {
                delay(180L)
                refreshWanxiao()
            }
        }
        viewModelScope.launch {
            combine(
                authSession.connectedKinds,
                authSession.casSessionVersion,
            ) { kinds, ver -> (AuthKind.CAS in kinds) to ver }
                .distinctUntilChanged()
                .collect { (connected, ver) ->
                    if (connected && ver != lastCasVersion) {
                        val isInitial = lastCasVersion == Long.MIN_VALUE
                        lastCasVersion = ver
                        if (!wanxiaoCardRepository.hasLoginSession()) {
                            if (isInitial) delay(220L)
                            refreshPortal()
                        }
                    } else if (!connected) {
                        lastCasVersion = ver
                    }
                }
        }
        // CAS 退出/换号：立刻取消完美校园在途任务、使仓库代次失效，并丢弃旧账号的内存 UI 状态。
        viewModelScope.launch {
            authSession.casAccountEpoch.collect { epoch ->
                if (epoch != casEpochSeen) {
                    casEpochSeen = epoch
                    sessionGuard++
                    wanxiaoRefreshJob?.cancel()
                    wanxiaoRefreshJob = null
                    portalRefreshJob?.cancel()
                    portalRefreshJob = null
                    wanxiaoAuthJob?.cancel()
                    wanxiaoAuthJob = null
                    status.value = LoadStatus()
                    runCatching { wanxiaoCardRepository.onCasAccountChanged() }
                }
            }
        }
    }

    private val wanxiaoFlow = combine(
        wanxiaoCardRepository.sessionConnected,
        wanxiaoCardRepository.observeSnapshot(),
    ) { connected, cached -> connected to cached }

    val state: StateFlow<CardUiState> = combine(
        authSession.connectedKinds,
        wanxiaoFlow,
        portalRepository.observeCampusCard(),
        status,
    ) { kinds, (wxConnected, wxCached), portalCached, st ->
        CardUiState(
            casConnected = AuthKind.CAS in kinds,
            wanxiaoConnected = wxConnected,
            wanxiaoCard = wxCached?.value,
            wanxiaoUpdatedAtMillis = wxCached?.updatedAtMillis ?: 0L,
            wanxiaoPhoneHint = wanxiaoCardRepository.savedPhoneHint(),
            snapshot = portalCached?.value,
            updatedAtMillis = portalCached?.updatedAtMillis ?: 0L,
            loading = st.loading,
            authBusy = st.authBusy,
            error = st.error,
            requiresWanxiaoLogin = st.requiresWanxiaoLogin,
            requiresLogin = st.requiresLogin,
            snackbarMessage = st.snackbarMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = CardUiState(
            wanxiaoConnected = wanxiaoCardRepository.hasLoginSession(),
            wanxiaoPhoneHint = wanxiaoCardRepository.savedPhoneHint(),
        ),
    )

    /** 返回本次真实刷新的 Job；没有可用凭据或已有请求在途时返回 null。 */
    fun refresh(): Job? = when {
        wanxiaoCardRepository.hasLoginSession() -> refreshWanxiao()
        authSession.isConnected(AuthKind.CAS) -> refreshPortal()
        else -> null
    }

    private fun refreshWanxiao(): Job? {
        if (status.value.loading) return null
        val guard = sessionGuard
        val epoch = authSession.currentCasAccountEpoch()
        wanxiaoRefreshJob?.cancel()
        val job = viewModelScope.launch {
            status.update { it.copy(loading = true, error = null, requiresWanxiaoLogin = false, requiresLogin = false) }
            try {
                wanxiaoCardRepository.refreshCard()
                if (!isCurrentGuard(guard, epoch)) return@launch
                status.update { it.copy(loading = false) }
            } catch (e: StaleSessionException) {
                if (isCurrentGuard(guard, epoch)) {
                    status.update { it.copy(loading = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                if (!isCurrentGuard(guard, epoch)) return@launch
                status.update {
                    it.copy(
                        loading = false,
                        error = e.toUserMessage(),
                        requiresWanxiaoLogin = true,
                    )
                }
            } catch (e: Throwable) {
                if (!isCurrentGuard(guard, epoch)) return@launch
                status.update { it.copy(loading = false, error = e.toUserMessage()) }
            }
        }
        wanxiaoRefreshJob = job
        return job
    }

    private fun refreshPortal(): Job? {
        if (status.value.loading) return null
        val guard = sessionGuard
        val epoch = authSession.currentCasAccountEpoch()
        val job = viewModelScope.launch {
            status.update { it.copy(loading = true, error = null, requiresLogin = false, requiresWanxiaoLogin = false) }
            try {
                portalRepository.refreshCampusCard()
                if (!isCurrentGuard(guard, epoch)) return@launch
                status.update { it.copy(loading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                if (!isCurrentGuard(guard, epoch)) return@launch
                status.update { it.copy(loading = false, error = e.toUserMessage(), requiresLogin = true) }
            } catch (e: Throwable) {
                if (!isCurrentGuard(guard, epoch)) return@launch
                status.update { it.copy(loading = false, error = e.toUserMessage()) }
            }
        }
        portalRefreshJob = job
        return job
    }

    fun sendWanxiaoSms(phone: String, onSent: () -> Unit) {
        if (status.value.authBusy) return
        val guard = sessionGuard
        val epoch = authSession.currentCasAccountEpoch()
        wanxiaoAuthJob = viewModelScope.launch {
            status.update { it.copy(authBusy = true, error = null) }
            try {
                val msg = wanxiaoCardRepository.sendSmsCode(phone)
                if (!isCurrentGuard(guard, epoch)) return@launch
                status.update { it.copy(authBusy = false, snackbarMessage = msg) }
                onSent()
            } catch (e: StaleSessionException) {
                if (isCurrentGuard(guard, epoch)) {
                    status.update { it.copy(authBusy = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrentGuard(guard, epoch)) return@launch
                status.update { it.copy(authBusy = false, snackbarMessage = e.toUserMessage()) }
            }
        }
    }

    fun loginWanxiaoSms(phone: String, smsCode: String, onSuccess: () -> Unit) {
        if (status.value.authBusy) return
        val guard = sessionGuard
        val epoch = authSession.currentCasAccountEpoch()
        wanxiaoAuthJob = viewModelScope.launch {
            status.update { it.copy(authBusy = true, error = null, requiresWanxiaoLogin = false) }
            try {
                val snap = wanxiaoCardRepository.loginWithSms(phone, smsCode)
                if (!isCurrentGuard(guard, epoch)) return@launch
                status.update {
                    it.copy(
                        authBusy = false,
                        snackbarMessage = "已绑定完美校园，当前校园卡余额 ¥${"%.2f".format(snap.totalBalance)}",
                    )
                }
                onSuccess()
            } catch (e: StaleSessionException) {
                if (isCurrentGuard(guard, epoch)) {
                    status.update { it.copy(authBusy = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrentGuard(guard, epoch)) return@launch
                status.update { it.copy(authBusy = false, snackbarMessage = e.toUserMessage()) }
            }
        }
    }

    fun loginWanxiaoPassword(
        phone: String,
        password: String,
        saveForAutoRenew: Boolean,
        onSuccess: () -> Unit,
    ) {
        if (status.value.authBusy) return
        val guard = sessionGuard
        val epoch = authSession.currentCasAccountEpoch()
        wanxiaoAuthJob = viewModelScope.launch {
            status.update { it.copy(authBusy = true, error = null, requiresWanxiaoLogin = false) }
            try {
                val snap = wanxiaoCardRepository.loginWithPassword(phone, password, saveForAutoRenew)
                if (!isCurrentGuard(guard, epoch)) return@launch
                val suffix = if (saveForAutoRenew) "（已开启自动保持登录）" else ""
                status.update {
                    it.copy(
                        authBusy = false,
                        snackbarMessage = "已绑定完美校园，校园卡余额 ¥${"%.2f".format(snap.totalBalance)}$suffix",
                    )
                }
                onSuccess()
            } catch (e: StaleSessionException) {
                if (isCurrentGuard(guard, epoch)) {
                    status.update { it.copy(authBusy = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!isCurrentGuard(guard, epoch)) return@launch
                status.update { it.copy(authBusy = false, snackbarMessage = e.toUserMessage()) }
            }
        }
    }

    fun logoutWanxiao(onDone: () -> Unit) {
        // 先推进守卫并取消在途任务，再进入仓库清理；旧 refresh/login 的任何回调都会因 guard 不匹配被丢弃。
        sessionGuard++
        wanxiaoRefreshJob?.cancel()
        wanxiaoRefreshJob = null
        portalRefreshJob?.cancel()
        portalRefreshJob = null
        wanxiaoAuthJob?.cancel()
        wanxiaoAuthJob = null
        status.update {
            it.copy(
                loading = false,
                authBusy = false,
                error = null,
                requiresWanxiaoLogin = false,
                requiresLogin = false,
            )
        }
        val epoch = authSession.currentCasAccountEpoch()
        viewModelScope.launch {
            wanxiaoCardRepository.logout()
            if (epoch == authSession.currentCasAccountEpoch()) {
                status.update {
                    it.copy(
                        error = null,
                        requiresWanxiaoLogin = false,
                        snackbarMessage = "已解绑完美校园校园卡账号",
                    )
                }
            }
            onDone()
        }
    }

    fun notifyMessage(message: String) {
        status.update { it.copy(snackbarMessage = message) }
    }

    fun consumeSnackbar() {
        status.update { it.copy(snackbarMessage = null) }
    }
}

private val ALLOWED_INFO_LABELS = setOf(
    "卡号", "一卡通号", "卡状态", "状态", "补助余额", "冻结金额", "累计消费", "院系部门",
)

private enum class BillFilter(val label: String) {
    ALL("全部"),
    EXPENSE("消费支出"),
    INCOME("充值入账"),
}

private enum class SpendCategory(val label: String, val color: Color) {
    DINING("食堂餐饮", Color(0xFFEA580C)),
    UTILITY("水电洗浴", Color(0xFF0284C7)),
    SHOP("超市购物", Color(0xFF7C3AED)),
    OTHER("其他消费", Color(0xFF64748B)),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CardScreen(
    onBack: () -> Unit,
    onOpenLogin: (AuthKind) -> Unit,
    onOpenCampusCode: () -> Unit = {},
    viewModel: CardViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val sheetSnackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showDiag by remember { mutableStateOf(false) }
    var showWanxiaoSheet by remember { mutableStateOf(false) }
    var pendingRechargeRefresh by remember { mutableStateOf(false) }

    // ModalBottomSheet 在独立 Dialog 窗口中，主 Scaffold 的 Snackbar 会被它和输入法遮住。
    // 登录面板打开时把提示交给面板内部顶部（键盘上方）的 Host；面板关闭后的提示仍走主页面。
    LaunchedEffect(state.snackbarMessage, showWanxiaoSheet) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        if (showWanxiaoSheet) sheetSnackbar.showSnackbar(msg) else snackbar.showSnackbar(msg)
        viewModel.consumeSnackbar()
    }

    LifecycleResumeEffect(pendingRechargeRefresh) {
        if (pendingRechargeRefresh) {
            pendingRechargeRefresh = false
            viewModel.refresh()
        }
        onPauseOrDispose { }
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                modifier = Modifier.liquidGlassTopBar(),
                colors = appTopBarColors(),
                title = { Text("校园卡与账单") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        MorphIcon(AppIcons.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = onOpenCampusCode) {
                        MorphIcon(
                            icon = AppIcons.QrCode,
                            contentDescription = "吉职码",
                            size = 20.dp,
                        )
                    }
                    TextButton(onClick = { showWanxiaoSheet = true }) {
                        Text(if (state.wanxiaoConnected) "完美校园账号" else "绑定完美校园")
                    }
                    IconButton(onClick = { showDiag = !showDiag }) {
                        MorphIcon(
                            icon = if (showDiag) AppIcons.Close else AppIcons.Info,
                            contentDescription = "接口状态",
                            size = 20.dp,
                            active = showDiag,
                        )
                    }
                },
            )
        },
    ) { padding ->
        HyperPullToRefreshBox(
            onRefreshJob = { viewModel.refresh() },
            enabled = state.wanxiaoConnected || state.casConnected,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val wx = state.wanxiaoCard
                val snap = state.snapshot

                if (wx != null) {
                    val wxSummary = remember(wx) { wx.summaryFields() }
                    val wxTransactions = remember(wx.transactions) {
                        wx.transactions.map { it.toParsedCardTransaction() }
                    }
                    WanxiaoCardBalanceHero(
                        card = wx,
                        updatedAtMillis = state.wanxiaoUpdatedAtMillis,
                        onRecharge = {
                            val hint = wx.studentId.ifBlank { wx.cardNo }
                            val res = CampusRechargeLauncher.launchWanxiaoCardRecharge(context, cardHint = hint)
                            if (res.launched) pendingRechargeRefresh = true
                            viewModel.notifyMessage(res.message)
                        },
                    )

                    if (!state.error.isNullOrBlank()) {
                        ErrorStateCard(
                            title = if (state.requiresWanxiaoLogin) "完美校园登录态已失效" else "同步未完成",
                            message = state.error.orEmpty(),
                            primaryLabel = if (state.requiresWanxiaoLogin) "重新验证" else "重试",
                            onPrimary = {
                                if (state.requiresWanxiaoLogin) showWanxiaoSheet = true else viewModel.refresh()
                            },
                        )
                    }

                    CleanAccountSummaryCard(fields = wxSummary)

                    if (wxTransactions.isNotEmpty()) {
                        CardSpendingAnalyticsCard(transactions = wxTransactions)
                        CardLedgerSection(transactions = wxTransactions)
                    } else if (!state.loading) {
                        PrecisionSurface(
                            shape = MaterialTheme.shapes.large,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "消费与充值流水",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = "近两个月暂无消费或充值记录",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else {
                    // 未绑定完美校园：清晰引导绑定，同时平滑兜底展示原学校门户余额（如已连 CAS）
                    if (!state.wanxiaoConnected) {
                        BentoCard(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "绑定完美校园",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "查看实时余额与消费记录",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Button(
                                    onClick = { showWanxiaoSheet = true },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    MorphIcon(AppIcons.CreditCard, contentDescription = null, size = 16.dp)
                                    Spacer(Modifier.width(6.dp))
                                    Text("绑定完美校园", maxLines = 1, softWrap = false)
                                }
                                HyperSecondaryButton(
                                    onClick = {
                                        val res = CampusRechargeLauncher.launchWanxiaoCardRecharge(context)
                                        if (res.launched) pendingRechargeRefresh = true
                                        viewModel.notifyMessage(res.message)
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("支付宝充值", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }

                    // 严格按白名单提取学校门户兜底字段
                    val cleanAccountFields = remember(snap?.sections) {
                        snap?.sections.orEmpty()
                            .flatMap { it.fields }
                            .filter { it.label in ALLOWED_INFO_LABELS && it.value.isNotBlank() }
                            .distinctBy { it.label }
                    }
                    val cardNo = remember(cleanAccountFields) {
                        cleanAccountFields.firstOrNull { it.label in setOf("卡号", "一卡通号") }?.value
                    }
                    val cardStatus = remember(cleanAccountFields) {
                        cleanAccountFields.firstOrNull { it.label in setOf("卡状态", "状态") }?.value
                    }
                    val transactions = remember(snap?.sections) {
                        snap?.sections.orEmpty()
                            .flatMap { it.rows }
                            .mapNotNull { PortalOverviewParser.parseTransactionRow(it) }
                    }

                    if (state.loading && snap == null) {
                        SkeletonHeroCard()
                        SkeletonListItems(count = 4)
                    } else if (snap != null && snap.balance != null) {
                        CardBalanceHero(
                            snapshot = snap,
                            updatedAtMillis = state.updatedAtMillis,
                            cardNo = cardNo,
                            cardStatus = cardStatus,
                        )
                    } else if (!state.casConnected && !state.wanxiaoConnected) {
                        EmptyStateCard(
                            icon = AppIcons.AccountBalanceWallet,
                            title = "暂无校园卡数据",
                            message = "绑定完美校园或登录统一认证查看",
                            actionLabel = "去登录",
                            onAction = { onOpenLogin(AuthKind.CAS) },
                        )
                    }

                    if (!state.error.isNullOrBlank()) {
                        ErrorStateCard(
                            title = when {
                                state.requiresWanxiaoLogin -> "完美校园需要重新验证"
                                state.requiresLogin -> "统一认证需要重新连接"
                                else -> "同步未完成"
                            },
                            message = state.error.orEmpty(),
                            primaryLabel = when {
                                state.requiresWanxiaoLogin -> "去验证"
                                state.requiresLogin -> "去连接"
                                else -> "重试"
                            },
                            onPrimary = {
                                when {
                                    state.requiresWanxiaoLogin -> showWanxiaoSheet = true
                                    state.requiresLogin -> onOpenLogin(AuthKind.CAS)
                                    else -> viewModel.refresh()
                                }
                            },
                        )
                    }

                    val extraAccountInfo = remember(cleanAccountFields) {
                        cleanAccountFields.filterNot { it.label in setOf("卡号", "一卡通号", "卡状态", "状态") }
                    }
                    if (extraAccountInfo.isNotEmpty()) {
                        CleanAccountSummaryCard(fields = extraAccountInfo)
                    }
                    if (transactions.isNotEmpty()) {
                        CardSpendingAnalyticsCard(transactions = transactions)
                        CardLedgerSection(transactions = transactions)
                    }
                }

                if (showDiag) {
                    val diagText = buildList {
                        wx?.diagnostic?.takeIf { it.isNotBlank() }?.let { add("[完美校园]\n$it") }
                        snap?.diagnostic?.takeIf { it.isNotBlank() }?.let { add("[智慧门户兜底]\n$it") }
                    }.joinToString("\n\n").ifBlank { "暂无探测记录，下拉刷新即可查看接口诊断。" }
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "校园卡接口状态",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f),
                            )
                            val (diagCopied, markDiagCopied) = rememberCopyMorphTrigger()
                            HyperSecondaryButton(onClick = {
                                context.copyPlainText("card_diag", diagText)
                                markDiagCopied()
                                scope.launch { snackbar.showSnackbar("已复制接口状态") }
                            }) {
                                MorphIcon(
                                    icon = if (diagCopied) AppIcons.Check else AppIcons.ContentCopy,
                                    contentDescription = null,
                                    size = 15.dp,
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(if (diagCopied) "已复制" else "复制")
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        SelectionContainer {
                            Text(
                                diagText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showWanxiaoSheet) {
        WanxiaoCardLoginSheet(
            initialPhone = state.wanxiaoPhoneHint,
            alreadyConnected = state.wanxiaoConnected,
            busy = state.authBusy,
            snackbarHostState = sheetSnackbar,
            snackbarMessage = state.snackbarMessage,
            onDismiss = { showWanxiaoSheet = false },
            onSendSms = viewModel::sendWanxiaoSms,
            onLoginSms = { phone, code ->
                viewModel.loginWanxiaoSms(phone, code) { showWanxiaoSheet = false }
            },
            onLoginPassword = { phone, pwd, save ->
                viewModel.loginWanxiaoPassword(phone, pwd, save) { showWanxiaoSheet = false }
            },
            onLogout = {
                viewModel.logoutWanxiao { showWanxiaoSheet = false }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WanxiaoCardBalanceHero(
    card: WanxiaoCardSnapshot,
    updatedAtMillis: Long,
    onRecharge: () -> Unit,
) {
    PrecisionSurface(
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.CardPadding),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(AppRadii.Control),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(38.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MorphIcon(AppIcons.CreditCard, contentDescription = null, size = 19.dp, active = true)
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "完美校园 · 校园卡",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                FreshnessBadge(updatedAtMillis = updatedAtMillis)
            }
            Spacer(Modifier.height(14.dp))
            AnimatedNumberText(
                targetValue = card.totalBalance,
                formatter = { "¥%.2f".format(it) },
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(10.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StatusPill(
                    text = "主钱包 ¥${"%.2f".format(card.mainFare)}",
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.primary,
                )
                if (card.subsidyFare > 0.0) {
                    StatusPill(
                        text = "补助 ¥${"%.2f".format(card.subsidyFare)}",
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (card.cardStatus.isNotBlank()) {
                    StatusPill(
                        text = card.cardStatus,
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        showDot = true,
                        dotColor = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val holder = listOf(card.userName, card.studentId, card.cardNo.takeIf { it.length >= 4 }?.let { "尾号 ${it.takeLast(4)}" }.orEmpty())
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString(" · ")
                Text(
                    text = holder.ifBlank { card.schoolName.ifBlank { "已绑定完美校园" } },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Button(
                    onClick = onRecharge,
                    shape = RoundedCornerShape(AppRadii.Control),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    MorphIcon(AppIcons.AddCard, contentDescription = null, size = 15.dp)
                    Spacer(Modifier.width(5.dp))
                    Text("支付宝充值", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun WanxiaoCardLoginSheet(
    initialPhone: String,
    alreadyConnected: Boolean,
    busy: Boolean,
    snackbarHostState: SnackbarHostState,
    snackbarMessage: String?,
    onDismiss: () -> Unit,
    onSendSms: (String, () -> Unit) -> Unit,
    onLoginSms: (String, String) -> Unit,
    onLoginPassword: (String, String, Boolean) -> Unit,
    onLogout: () -> Unit,
) {
    var usePassword by remember { mutableStateOf(false) }
    var phone by remember(initialPhone) { mutableStateOf(initialPhone) }
    var smsCode by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var saveForAutoRenew by remember { mutableStateOf(true) }
    var cooldownDeadline by remember { mutableLongStateOf(0L) }
    val cooldownSeconds = rememberDeadlineCountdownSeconds(cooldownDeadline, SmsCooldown::remainingSeconds)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    val smsActionsBring = remember { BringIntoViewRequester() }
    val passwordActionsBring = remember { BringIntoViewRequester() }
    val messageBring = remember { BringIntoViewRequester() }

    // 键盘弹出/提示出现后，把当前输入区和提示滚进可视区域（键盘占掉的高度由 BottomSheet 的 IME inset 提供）。
    LaunchedEffect(snackbarMessage) {
        if (snackbarMessage.isNullOrBlank()) return@LaunchedEffect
        delay(120L)
        runCatching { messageBring.bringIntoView() }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (alreadyConnected) "管理完美校园账号" else "绑定完美校园账号",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "登录后即可在首页和本页查看实时余额与近两月消费记录。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !usePassword,
                    onClick = { usePassword = false },
                    label = { Text("验证码登录") },
                )
                FilterChip(
                    selected = usePassword,
                    onClick = { usePassword = true },
                    label = { Text("密码登录") },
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

            if (!usePassword) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .bringIntoViewRequester(smsActionsBring),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        HyperTextField(
                            value = smsCode,
                            onValueChange = { smsCode = it.filter(Char::isDigit).take(6) },
                            label = { Text("短信验证码") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier
                                .weight(1f)
                                .onFocusChanged {
                                    if (it.isFocused) {
                                        scope.launch {
                                            delay(320L)
                                            runCatching { smsActionsBring.bringIntoView() }
                                        }
                                    }
                                },
                        )
                        HyperSecondaryButton(
                            onClick = {
                                onSendSms(phone) {
                                    cooldownDeadline = SmsCooldown.deadlineAfter(System.currentTimeMillis())
                                }
                            },
                            enabled = !busy && cooldownSeconds == 0 && phone.length == 11,
                            modifier = Modifier.height(56.dp),
                        ) {
                            Text(if (cooldownSeconds > 0) "${cooldownSeconds}s" else "获取验证码")
                        }
                    }
                    Button(
                        onClick = { onLoginSms(phone, smsCode) },
                        enabled = !busy && phone.length == 11 && smsCode.length >= 4,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("正在同步校园卡…")
                        } else {
                            Text("验证并同步余额")
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .bringIntoViewRequester(passwordActionsBring),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    HyperTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("完美校园登录密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged {
                                if (it.isFocused) {
                                    scope.launch {
                                        delay(320L)
                                        runCatching { passwordActionsBring.bringIntoView() }
                                    }
                                }
                            },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("记住密码自动保持登录", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                "登录过期时自动重登，无需反复验证",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = saveForAutoRenew, onCheckedChange = { saveForAutoRenew = it })
                    }
                    Button(
                        onClick = { onLoginPassword(phone, password, saveForAutoRenew) },
                        enabled = !busy && phone.length == 11 && password.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("正在登录并同步…")
                        } else {
                            Text("登录并同步余额")
                        }
                    }
                }
            }

            // 提示放在面板内容末尾，并随提示/键盘自动滚入视野；主页面 Snackbar 不会越过 Dialog 窗口显示到这里。
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .bringIntoViewRequester(messageBring),
                contentAlignment = Alignment.Center,
            ) {
                SnackbarHost(hostState = snackbarHostState)
            }

            if (alreadyConnected) {
                TextButton(
                    onClick = onLogout,
                    enabled = !busy,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Text("解绑并退出完美校园账号", color = MaterialTheme.colorScheme.error)
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun CardBalanceHero(
    snapshot: CampusCardSnapshot,
    updatedAtMillis: Long,
    cardNo: String?,
    cardStatus: String?,
) {
    PrecisionSurface(
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.CardPadding),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(AppRadii.Control),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MorphIcon(AppIcons.CreditCard, contentDescription = null, size = 18.dp, active = true)
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "校园一卡通",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                FreshnessBadge(updatedAtMillis = updatedAtMillis)
            }
            Spacer(Modifier.height(14.dp))
            AnimatedNumberText(
                targetValue = snapshot.balance ?: 0.0,
                formatter = { "¥%.2f".format(it) },
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val holder = listOf(snapshot.userName, snapshot.userId)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                if (holder.isNotBlank()) {
                    Text(
                        text = holder,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!cardNo.isNullOrBlank()) {
                    StatusPill(
                        text = "尾号 ${cardNo.takeLast(4)}",
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!cardStatus.isNullOrBlank()) {
                    StatusPill(
                        text = cardStatus,
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        showDot = true,
                        dotColor = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        }
    }
}

@Composable
private fun CleanAccountSummaryCard(fields: List<CardField>) {
    PrecisionSurface(
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            fields.chunked(2).forEachIndexed { rIdx, pair ->
                if (rIdx > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    pair.forEach { f ->
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = f.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = f.value,
                                style = MaterialTheme.typography.titleSmall.tabular(),
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun CardSpendingAnalyticsCard(
    transactions: List<PortalOverviewParser.ParsedCardTransaction>,
) {
    val stats = remember(transactions) {
        var totalSpent = 0.0
        var totalIncome = 0.0
        val byCat = linkedMapOf<SpendCategory, Double>()
        val recentBars = mutableListOf<Pair<String, Double>>()
        transactions.forEach { tx ->
            val amt = extractBillAmount(tx.amountText) ?: return@forEach
            when (tx.isIncome) {
                true -> totalIncome += amt
                false -> {
                    totalSpent += amt
                    val cat = classifySpendCategory(tx)
                    byCat[cat] = (byCat[cat] ?: 0.0) + amt
                    if (recentBars.size < 8) {
                        val dayTag = Regex("""\d{2}-\d{2}""").find(tx.subtitle)?.value
                            ?: tx.title.take(2)
                        recentBars += dayTag to amt
                    }
                }
                null -> Unit
            }
        }
        Triple(totalSpent to totalIncome, byCat.toList().sortedByDescending { it.second }, recentBars.reversed())
    }
    val (totalSpent, totalIncome) = stats.first
    val categories = stats.second
    val recentBars = stats.third
    if (totalSpent <= 0.0 && totalIncome <= 0.0) return

    PrecisionSurface(
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("统计期支出", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "¥%.2f".format(totalSpent),
                        style = MaterialTheme.typography.titleLarge.tabular(),
                        fontWeight = FontWeight.Bold,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("统计期入账", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "¥%.2f".format(totalIncome),
                        style = MaterialTheme.typography.titleLarge.tabular(),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            // 消费分类横向堆叠占比条（纯 Compose Canvas）
            if (totalSpent > 0.0 && categories.isNotEmpty()) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(10.dp)
                        .clip(RoundedCornerShape(AppRadii.Pill)),
                ) {
                    var startX = 0f
                    categories.forEach { (cat, value) ->
                        val w = ((value / totalSpent) * size.width).toFloat()
                        if (w > 0f) {
                            drawRect(
                                color = cat.color,
                                topLeft = Offset(startX, 0f),
                                size = Size(w, size.height),
                            )
                            startX += w
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    categories.forEach { (cat, value) ->
                        val pct = ((value / totalSpent) * 100).toInt().coerceAtLeast(1)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(cat.color),
                            )
                            Text(
                                text = "${cat.label} $pct%",
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // 近期单笔消费柱状趋势（>=3 笔才绘制）
            if (recentBars.size >= 3) {
                val maxBar = recentBars.maxOf { it.second }.coerceAtLeast(1.0)
                val barColor = MaterialTheme.colorScheme.primary
                val trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                ) {
                    val slotW = size.width / recentBars.size
                    val barW = (slotW * 0.46f).coerceIn(10f, 28f)
                    recentBars.forEachIndexed { idx, (_, amt) ->
                        val cx = idx * slotW + slotW / 2f
                        val h = ((amt / maxBar) * (size.height - 6f)).toFloat().coerceAtLeast(6f)
                        drawRoundRect(
                            color = trackColor,
                            topLeft = Offset(cx - barW / 2f, 0f),
                            size = Size(barW, size.height),
                            cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                        )
                        drawRoundRect(
                            color = barColor.copy(alpha = 0.85f),
                            topLeft = Offset(cx - barW / 2f, size.height - h),
                            size = Size(barW, h),
                            cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CardLedgerSection(
    transactions: List<PortalOverviewParser.ParsedCardTransaction>,
) {
    var filter by remember { mutableStateOf(BillFilter.ALL) }
    val displayed = remember(transactions, filter) {
        when (filter) {
            BillFilter.ALL -> transactions
            BillFilter.EXPENSE -> transactions.filter { it.isIncome == false }
            BillFilter.INCOME -> transactions.filter { it.isIncome == true }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "交易流水",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "${displayed.size} 笔",
            style = MaterialTheme.typography.labelMedium.tabular(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BillFilter.entries.forEach { f ->
            FilterChip(
                selected = filter == f,
                onClick = { filter = f },
                label = { Text(f.label) },
            )
        }
    }

    PrecisionSurface(
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            if (displayed.isEmpty()) {
                Text(
                    text = "当前筛选下暂无流水记录",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                displayed.forEachIndexed { idx, tx ->
                    if (idx > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 8.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        )
                    }
                    TransactionItemRow(tx = tx)
                }
            }
        }
    }
}

private fun classifySpendCategory(tx: PortalOverviewParser.ParsedCardTransaction): SpendCategory {
    val text = "${tx.title} ${tx.subtitle}"
    return when {
        listOf("食堂", "餐", "饭", "面", "早餐", "午餐", "晚餐", "小吃").any { text.contains(it) } -> SpendCategory.DINING
        listOf("水", "电", "淋浴", "浴室", "开水", "洗衣").any { text.contains(it) } -> SpendCategory.UTILITY
        listOf("超市", "商店", "小卖", "便利", "购物", "文具").any { text.contains(it) } -> SpendCategory.SHOP
        else -> SpendCategory.OTHER
    }
}

private fun extractBillAmount(raw: String): Double? =
    Regex("""(\d+(?:\.\d+)?)""").find(raw)?.groupValues?.get(1)?.toDoubleOrNull()

@Composable
private fun TransactionItemRow(tx: PortalOverviewParser.ParsedCardTransaction) {
    var expanded by remember { mutableStateOf(false) }
    val reduceMotion = rememberReduceMotion()
    val (icon, badgeBg, badgeFg) = transactionBadgeStyle(tx)
    val cleanExtras = remember(tx.extras) {
        tx.extras.filter { it.value.isNotBlank() && it.label.any { ch -> ch.code > 127 } }
    }
    val clickableMod = if (cleanExtras.isNotEmpty()) {
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(AppRadii.Control))
            .clickable { expanded = !expanded }
            .padding(vertical = 3.dp)
    } else {
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
    }

    Column(modifier = clickableMod) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = badgeBg,
                contentColor = badgeFg,
                modifier = Modifier.size(38.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    MorphIcon(icon, contentDescription = null, size = 19.dp)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = tx.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (tx.subtitle.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = tx.subtitle,
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                if (tx.amountText.isNotBlank()) {
                    Text(
                        text = tx.amountText,
                        style = MaterialTheme.typography.titleSmall.tabular(),
                        fontWeight = FontWeight.Bold,
                        color = when (tx.isIncome) {
                            true -> MaterialTheme.colorScheme.primary
                            false -> MaterialTheme.colorScheme.onSurface
                            null -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                if (tx.balanceAfter.isNotBlank()) {
                    Text(
                        text = "余 ${tx.balanceAfter}",
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (cleanExtras.isNotEmpty()) {
                Spacer(Modifier.width(4.dp))
                MorphIcon(
                    icon = if (expanded) AppIcons.ExpandLess else AppIcons.ExpandMore,
                    contentDescription = null,
                    size = 18.dp,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        AnimatedVisibility(
            visible = expanded && cleanExtras.isNotEmpty(),
            enter = fadeIn(animationSpec = if (reduceMotion) snap() else AppMotion.followSpec()) +
                expandIn(animationSpec = if (reduceMotion) snap() else AppMotion.followSpec()),
            exit = fadeOut(animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec()) +
                shrinkOut(animationSpec = if (reduceMotion) snap() else AppMotion.exitSpec()),
        ) {
            Surface(
                shape = RoundedCornerShape(AppRadii.Badge),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    cleanExtras.forEach { extra ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(extra.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(extra.value, style = MaterialTheme.typography.bodySmall.tabular(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun transactionBadgeStyle(
    tx: PortalOverviewParser.ParsedCardTransaction,
): Triple<MorphGlyph, Color, Color> {
    if (tx.isIncome == true) {
        return Triple(AppIcons.AddCard, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
    }
    return when (classifySpendCategory(tx)) {
        SpendCategory.DINING -> Triple(AppIcons.Restaurant, Color(0xFFEA580C).copy(alpha = 0.12f), Color(0xFFEA580C))
        SpendCategory.UTILITY -> Triple(AppIcons.Bolt, Color(0xFF0284C7).copy(alpha = 0.12f), Color(0xFF0284C7))
        SpendCategory.SHOP -> Triple(AppIcons.ShoppingBag, Color(0xFF7C3AED).copy(alpha = 0.12f), Color(0xFF7C3AED))
        SpendCategory.OTHER -> Triple(AppIcons.ReceiptLong, MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
