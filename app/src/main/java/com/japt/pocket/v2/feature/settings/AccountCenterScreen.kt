package com.japt.pocket.v2.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppRadii
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.MorphGlyph
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor
import com.japt.pocket.v2.core.designsystem.liquidGlassTopBar
import com.japt.pocket.v2.core.navigation.AppDestination
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.campuscode.CampusCodeProtocol
import com.japt.pocket.v2.data.qiekj.QiekjRepository
import com.japt.pocket.v2.data.qzxy.QzxyRepository
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardRepository
import com.japt.pocket.v2.data.widget.WidgetSnapshotStore
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.charging.ChargingGateway
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class AccountCenterItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val statusText: String,
    val connected: Boolean,
    val warning: Boolean = false,
    val icon: MorphGlyph,
    val destination: AppDestination,
)

data class AccountCenterUiState(
    val connectedCount: Int = 0,
    val totalCount: Int = 0,
    val sessionAlert: String? = null,
    val campusAccounts: List<AccountCenterItem> = emptyList(),
    val lifeAccounts: List<AccountCenterItem> = emptyList(),
)

@HiltViewModel
class AccountCenterViewModel @Inject constructor(
    private val authSession: AuthSessionController,
    private val wanxiaoCardRepository: WanxiaoCardRepository,
    private val qzxyRepository: QzxyRepository,
    private val qiekjRepository: QiekjRepository,
    private val chargingGateway: ChargingGateway,
    private val widgetSnapshotStore: WidgetSnapshotStore,
) : ViewModel() {

    val state: StateFlow<AccountCenterUiState> = combine(
        authSession.connectedKinds,
        authSession.accountInfo,
        wanxiaoCardRepository.sessionConnected,
        qzxyRepository.session,
        qiekjRepository.loggedIn,
    ) { kinds, info, wxConnected, qzSession, qkLoggedIn ->
        val casOk = AuthKind.CAS in kinds
        val zfOk = AuthKind.ZF in kinds
        val wxPhone = wanxiaoCardRepository.savedPhoneHint()
        val wxAutoRenew = wanxiaoCardRepository.hasSavedPassword()
        val chargingOk = chargingGateway.hasSession()
        val parcelSnap = runCatching { widgetSnapshotStore.readParcels() }.getOrNull()
        val parcelHasData = parcelSnap != null && parcelSnap.updatedAtMs > 0L

        val campus = listOf(
            AccountCenterItem(
                id = "cas",
                title = "统一身份认证",
                subtitle = when {
                    casOk && !info.casAccountHint.isNullOrBlank() ->
                        "学号 ${info.casAccountHint}" + if (info.hasSavedCredentials) " · 自动续期已开启" else ""
                    casOk -> "已连接门户、图书馆、办事大厅与后勤"
                    else -> "未连接，登录后解锁门户、请假与图书馆"
                },
                statusText = if (casOk) "已连接" else "未登录",
                connected = casOk,
                warning = !casOk && !info.lastSessionAlert.isNullOrBlank(),
                icon = AppIcons.School,
                destination = AppDestination.CasLogin,
            ),
            AccountCenterItem(
                id = "zf",
                title = "方正教务系统",
                subtitle = when {
                    zfOk && !info.zfAccountHint.isNullOrBlank() ->
                        "学号 ${info.zfAccountHint}" + if (info.hasSavedCredentials) " · 已加密托管" else ""
                    zfOk -> "已连接课表、成绩、空教室与学籍信息"
                    else -> "未连接，可通过统一认证免密直连或单独登录"
                },
                statusText = if (zfOk) "已连接" else "未登录",
                connected = zfOk,
                icon = AppIcons.CalendarMonthFilled,
                destination = AppDestination.ZfLogin,
            ),
            AccountCenterItem(
                id = "wanxiao",
                title = "完美校园（校园卡 / 吉职码 / 电费）",
                subtitle = when {
                    wxConnected && wxPhone.isNotBlank() ->
                        "手机 ${CampusCodeProtocol.maskMobile(wxPhone)}" + if (wxAutoRenew) " · 自动保持登录" else " · 短信会话"
                    wxConnected -> "已连接校园卡余额、动态吉职码与宿舍电费"
                    else -> "未绑定，绑定后可使用实时校园卡与吉职码"
                },
                statusText = if (wxConnected) "已连接" else "未绑定",
                connected = wxConnected,
                icon = AppIcons.QrCode,
                destination = AppDestination.CampusCard,
            ),
        )

        val life = listOf(
            AccountCenterItem(
                id = "qzxy",
                title = "趣智热水",
                subtitle = if (qzSession.isLoggedIn) {
                    val phone = qzSession.telephone.takeIf { it.isNotBlank() }?.let(CampusCodeProtocol::maskMobile)
                    if (phone != null) "手机 $phone · 已就绪" else "已连接宿舍热水器控制"
                } else {
                    "未登录，按需在趣智热水页绑定"
                },
                statusText = if (qzSession.isLoggedIn) "已连接" else "未登录",
                connected = qzSession.isLoggedIn,
                icon = AppIcons.Shower,
                destination = AppDestination.QzxyWater,
            ),
            AccountCenterItem(
                id = "qiekj",
                title = "胖乖生活",
                subtitle = if (qkLoggedIn) "已连接饮水机、洗衣机与吹风机" else "未登录，按需在胖乖生活页绑定",
                statusText = if (qkLoggedIn) "已连接" else "未登录",
                connected = qkLoggedIn,
                icon = AppIcons.LocalLaundry,
                destination = AppDestination.QiekjLife,
            ),
            AccountCenterItem(
                id = "charging",
                title = "闪开充电",
                subtitle = if (chargingOk) "已连接实时充电状态查询" else "未登录，按需在闪开充电页绑定",
                statusText = if (chargingOk) "已连接" else "未登录",
                connected = chargingOk,
                icon = AppIcons.Plug,
                destination = AppDestination.Charging,
            ),
            AccountCenterItem(
                id = "parcel",
                title = "个人快递（拼多多 / 淘宝 / 京东 / 顺丰）",
                subtitle = if (parcelHasData) {
                    "已有同步快照（待取 ${parcelSnap?.waitingCount ?: 0} 件），点击管理各平台授权"
                } else {
                    "独立第三方账号，不与校园账号混用"
                },
                statusText = if (parcelHasData) "已同步" else "按需管理",
                connected = parcelHasData,
                icon = AppIcons.Parcel,
                destination = AppDestination.Parcel,
            ),
        )

        val all = campus + life
        AccountCenterUiState(
            connectedCount = all.count { it.connected },
            totalCount = all.size,
            sessionAlert = info.lastSessionAlert,
            campusAccounts = campus,
            lifeAccounts = life,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AccountCenterUiState(),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountCenterScreen(
    onBack: () -> Unit,
    onOpenDestination: (AppDestination) -> Unit,
    viewModel: AccountCenterViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        topBar = {
            TopAppBar(
                modifier = Modifier.liquidGlassTopBar(),
                title = { Text("账号中心", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        MorphIcon(AppIcons.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = appScaffoldContainerColor(),
                    scrolledContainerColor = appScaffoldContainerColor(),
                ),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(
                start = AppSpacing.ScreenHorizontal,
                end = AppSpacing.ScreenHorizontal,
                top = AppSpacing.PageTop,
                bottom = AppSpacing.PageBottom + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionGap),
        ) {
            item(key = "acct_overview") {
                BentoCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "已连接 ${state.connectedCount} / ${state.totalCount} 项服务",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            StatusPill(
                                text = "Keystore 加密",
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            text = "集中查看各校园与生活服务的连接状态，点按任意条目可快速登录、续期或解绑。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (!state.sessionAlert.isNullOrBlank()) {
                            Text(
                                text = "最近提醒：${state.sessionAlert}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }

            item(key = "acct_campus") {
                AccountGroupSection(
                    title = "校园核心账号",
                    items = state.campusAccounts,
                    onSelect = onOpenDestination,
                )
            }

            item(key = "acct_life") {
                AccountGroupSection(
                    title = "宿舍与第三方生活服务",
                    items = state.lifeAccounts,
                    onSelect = onOpenDestination,
                )
            }
        }
    }
}

@Composable
private fun AccountGroupSection(
    title: String,
    items: List<AccountCenterItem>,
    onSelect: (AppDestination) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        BentoCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items.forEachIndexed { idx, item ->
                    if (idx > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(item.destination) }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(AppRadii.Nested))
                                .background(
                                    if (item.connected) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            MorphIcon(
                                icon = item.icon,
                                contentDescription = null,
                                tint = if (item.connected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                size = 19.dp,
                            )
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = item.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        StatusPill(
                            text = item.statusText,
                            containerColor = when {
                                item.warning -> MaterialTheme.colorScheme.errorContainer
                                item.connected -> MaterialTheme.colorScheme.primaryContainer
                                else -> MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                            contentColor = when {
                                item.warning -> MaterialTheme.colorScheme.onErrorContainer
                                item.connected -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                        MorphIcon(
                            icon = AppIcons.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            size = 18.dp,
                        )
                    }
                }
            }
        }
    }
}
