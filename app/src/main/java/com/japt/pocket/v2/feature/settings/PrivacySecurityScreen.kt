package com.japt.pocket.v2.feature.settings

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.CorporateButtonShape
import com.japt.pocket.v2.core.designsystem.HyperSecondaryButton
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.RelativeTime
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor
import com.japt.pocket.v2.core.designsystem.liquidGlassTopBar
import com.japt.pocket.v2.data.auth.AuthAccountInfo
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.backup.AppBackupExport
import com.japt.pocket.v2.data.backup.AppBackupImportResult
import com.japt.pocket.v2.data.backup.AppBackupRepository
import com.japt.pocket.v2.data.campuscode.CampusCodeRepository
import com.japt.pocket.v2.data.prefs.AppCacheRepository
import com.japt.pocket.v2.data.prefs.UiPrefs
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardRepository
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.charging.ChargingGateway
import com.japt.pocket.v2.domain.chat.ChatGateway
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class PrivacySecurityViewModel @Inject constructor(
    private val authSession: AuthSessionController,
    private val uiPrefsStore: UiPrefsStore,
    appCacheRepository: AppCacheRepository,
    private val backupRepository: AppBackupRepository,
    private val chatGateway: ChatGateway,
    private val wanxiaoCardRepository: WanxiaoCardRepository,
    private val campusCodeRepository: CampusCodeRepository,
    private val chargingGateway: ChargingGateway,
) : ViewModel() {

    val accountInfo: StateFlow<AuthAccountInfo> = authSession.accountInfo

    val uiPrefs: StateFlow<UiPrefs> = uiPrefsStore.flow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = UiPrefs(),
    )

    val cachedSnapshotCount: StateFlow<Int> = appCacheRepository.observeCachedSnapshotCount().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = 0,
    )

    fun setScreenPrivacyEnabled(enabled: Boolean) {
        viewModelScope.launch { uiPrefsStore.setScreenPrivacyEnabled(enabled) }
    }

    fun setParcelModuleEnabled(enabled: Boolean) {
        viewModelScope.launch { uiPrefsStore.setParcelModuleEnabled(enabled) }
    }

    fun setCampusCardModuleEnabled(enabled: Boolean) {
        viewModelScope.launch { uiPrefsStore.setCampusCardModuleEnabled(enabled) }
    }

    fun clearSavedCredentialsOnly() {
        authSession.clearSavedCredentialsOnly()
    }

    fun clearSessionAlert() {
        authSession.clearSessionAlert()
    }

    fun clearEncryptedCache() {
        viewModelScope.launch { authSession.clearAllEncryptedCache() }
    }

    suspend fun exportBackup(): AppBackupExport = backupRepository.exportBackup()

    suspend fun importBackup(rawJson: String): AppBackupImportResult = backupRepository.importBackup(rawJson)

    fun wipeAllLocalData(onDone: () -> Unit) {
        viewModelScope.launch {
            suspend fun bestEffort(block: suspend () -> Unit) {
                try {
                    block()
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // 尽力清理其余凭据与缓存，不因单个模块失败中断整体清理。
                }
            }
            bestEffort { authSession.signOut(AuthKind.CAS) }
            bestEffort { authSession.signOut(AuthKind.ZF) }
            bestEffort { campusCodeRepository.resetSession() }
            bestEffort { wanxiaoCardRepository.logout() }
            bestEffort { chargingGateway.clearSession() }
            bestEffort { chatGateway.disable() }
            bestEffort { authSession.clearSavedCredentialsOnly() }
            bestEffort { authSession.clearAllEncryptedCache() }
            bestEffort { authSession.clearSessionAlert() }
            onDone()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacySecurityScreen(
    onBack: () -> Unit,
    onOpenLogin: (AuthKind) -> Unit,
    viewModel: PrivacySecurityViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val account by viewModel.accountInfo.collectAsStateWithLifecycle()
    val prefs by viewModel.uiPrefs.collectAsStateWithLifecycle()
    val cacheCount by viewModel.cachedSnapshotCount.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var pendingExport by remember { mutableStateOf<AppBackupExport?>(null) }
    var showWipeDialog by remember { mutableStateOf(false) }
    var showPrivacyPolicy by remember { mutableStateOf(false) }
    var showApiDisclosure by remember { mutableStateOf(false) }

    fun showTip(msg: String) {
        scope.launch { snackbar.showSnackbar(msg) }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val export = pendingExport
        pendingExport = null
        if (uri == null || export == null) {
            showTip("已取消导出")
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val os = context.contentResolver.openOutputStream(uri, "w") ?: error("无法写入文件")
                    os.use { it.write(export.jsonContent.toByteArray(Charsets.UTF_8)) }
                }.isSuccess
            }
            showTip(
                if (ok) {
                    "备份已导出（${export.courseCount} 门课程 · ${export.countdownCount} 项倒计时，不含账密）"
                } else {
                    "导出失败，请检查存储权限或剩余空间"
                },
            )
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val raw = context.contentResolver.openInputStream(uri)?.use {
                        it.bufferedReader(Charsets.UTF_8).readText()
                    } ?: error("无法读取备份文件")
                    Result.success(viewModel.importBackup(raw))
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    Result.failure(err)
                }
            }
            result.onSuccess { imported ->
                showTip("已恢复 ${imported.courseCount} 门课程与 ${imported.countdownCount} 项倒计时")
            }.onFailure { err ->
                showTip("导入失败：${err.message ?: "格式错误"}")
            }
        }
    }

    val deviceLabel = remember {
        val brand = Build.BRAND.orEmpty().replaceFirstChar { it.uppercase() }
        val model = Build.MODEL.orEmpty()
        val label = if (model.startsWith(brand, ignoreCase = true)) model else "$brand $model".trim()
        "$label · Android ${Build.VERSION.RELEASE}"
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        snackbarHost = { AppleCenterHudHost(snackbar) },
        topBar = {
            TopAppBar(
                modifier = Modifier.liquidGlassTopBar(),
                title = { Text("账号安全与隐私", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    AppleGlassBackButton(onBack)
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
            // ── 1. 登录状态、设备信息与异常提示 ─────────────────────────────────
            item(key = "sec_device_status") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("登录状态与当前设备")
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                MorphIcon(
                                    AppIcons.Smartphone,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    size = 20.dp,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("当前设备", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        deviceLabel,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                StatusPill(
                                    text = "硬件加密",
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                            SessionStatusRow(
                                title = "统一身份认证（CAS）",
                                accountHint = account.casAccountHint,
                                connected = account.casConnected,
                                loginAt = account.casIssuedAt,
                                onLogin = { onOpenLogin(AuthKind.CAS) },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                            SessionStatusRow(
                                title = "正方教务系统（ZF）",
                                accountHint = account.zfAccountHint,
                                connected = account.zfConnected,
                                loginAt = account.zfLoginAt,
                                onLogin = { onOpenLogin(AuthKind.ZF) },
                            )

                            val alert = account.lastSessionAlert
                            if (!alert.isNullOrBlank()) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    MorphIcon(
                                        AppIcons.Warning,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        size = 18.dp,
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "最近会话异常提示",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.error,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        val timeSuffix = if (account.lastSessionAlertAt > 0L) {
                                            "（${RelativeTime.formatAge(account.lastSessionAlertAt)}）"
                                        } else {
                                            ""
                                        }
                                        Text(
                                            text = "$alert$timeSuffix",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    TextButton(onClick = viewModel::clearSessionAlert) {
                                        Text("知道了")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ── 2. 屏幕隐私与敏感模块独立开关 ───────────────────────────────────
            item(key = "sec_privacy_switches") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("隐私保护与敏感模块")
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            PrivacySwitchRow(
                                title = "防截屏与后台预览隐藏",
                                subtitle = "开启后禁止系统截屏/录屏，并在多任务切换界面自动遮盖画面",
                                checked = prefs.screenPrivacyEnabled,
                                onCheckedChange = {
                                    viewModel.setScreenPrivacyEnabled(it)
                                    showTip(if (it) "已开启屏幕与后台预览隐私保护" else "已关闭屏幕隐私保护")
                                },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                            PrivacySwitchRow(
                                title = "启用「取快递」模块",
                                subtitle = "关闭后隐藏工具页入口，不再展示聚合包裹提醒",
                                checked = prefs.parcelModuleEnabled,
                                onCheckedChange = viewModel::setParcelModuleEnabled,
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                            PrivacySwitchRow(
                                title = "启用「校园卡与水电」模块",
                                subtitle = "关闭后隐藏首页余额/电费条与工具页对应入口",
                                checked = prefs.campusCardModuleEnabled,
                                onCheckedChange = viewModel::setCampusCardModuleEnabled,
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("校园聊天室", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = if (prefs.chatEnabled) "已开启 · 可在设置页聊天室分区随时关闭或删号" else "已关闭",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                StatusPill(
                                    text = if (prefs.chatEnabled) "已启用" else "已关闭",
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            // ── 3. 凭据、缓存与数据备份/删除 ─────────────────────────────────────
            item(key = "sec_data_backup") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("凭据与数据管理")
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            ActionRow(
                                title = "仅清除保存的密码",
                                subtitle = if (account.hasSavedCredentials) {
                                    "擦除 Keystore 中的加密密码，保留本地课表与倒计时"
                                } else {
                                    "本机当前未保存登录密码"
                                },
                                buttonLabel = "清除密码",
                                enabled = account.hasSavedCredentials,
                                onClick = {
                                    viewModel.clearSavedCredentialsOnly()
                                    showTip("已擦除本机保存的密码")
                                },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                            ActionRow(
                                title = "清除离线缓存",
                                subtitle = if (cacheCount > 0) "已保存 $cacheCount 项加密离线快照" else "暂无离线缓存",
                                buttonLabel = "清除缓存",
                                enabled = cacheCount > 0,
                                onClick = {
                                    viewModel.clearEncryptedCache()
                                    showTip("已清除加密离线缓存")
                                },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                            ActionRow(
                                title = "导出关键数据备份",
                                subtitle = "导出课表、考试倒计时与偏好设置（JSON，不含任何账密与 Cookie）",
                                buttonLabel = "导出",
                                enabled = true,
                                onClick = {
                                    scope.launch {
                                        runCatching { viewModel.exportBackup() }
                                            .onSuccess { export ->
                                                pendingExport = export
                                                exportLauncher.launch(export.fileName)
                                            }
                                            .onFailure { err ->
                                                showTip("准备导出失败：${err.message ?: "未知错误"}")
                                            }
                                    }
                                },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                            ActionRow(
                                title = "从备份文件恢复",
                                subtitle = "换机或重装后可一键恢复离线课表、考试倒计时与提醒设置",
                                buttonLabel = "导入",
                                enabled = true,
                                onClick = {
                                    importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                            ActionRow(
                                title = "退出全部账号并清空本机数据",
                                subtitle = "撤销 CAS / 教务 / 聊天会话并清空全部加密缓存与保存凭据",
                                buttonLabel = "彻底清空",
                                enabled = true,
                                dangerous = true,
                                onClick = { showWipeDialog = true },
                            )
                        }
                    }
                }
            }

            // ── 4. 隐私政策、数据收集与第三方接口透明说明 ────────────────────────
            item(key = "sec_policy_disclosure") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("隐私与接口透明说明")
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("隐私政策与数据收集说明", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "本应用不植入广告与统计 SDK，所有凭据仅在本机硬件加密存储",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(onClick = { showPrivacyPolicy = !showPrivacyPolicy }) {
                                    Text(if (showPrivacyPolicy) "收起" else "展开")
                                }
                            }
                            if (showPrivacyPolicy) {
                                Text(
                                    text = buildString {
                                        appendLine("1. 零第三方追踪：吉通不采集设备 IMEI、通讯录、相册或广告标识符，不向任何广告/统计平台上传行为数据。")
                                        appendLine("2. 本地硬件加密：学号、密码、Cookie 与离线业务快照全部使用 Android Keystore AES-256-GCM 加密保存在应用私有沙盒中，且已禁用 Android 云端自动备份（allowBackup=false）。")
                                        appendLine("3. 权限最小化：通知权限用于课前提醒；相机权限仅在扫码时申请；定位/蓝牙仅在使用闪开充电或趣智蓝牙热水时按需申请。")
                                        append("4. 随时可删：您可在本页随时清除密码、导出备份或一键清空全部本机数据。")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("直连官方与第三方接口清单", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "透明列明各模块请求的域名与用途",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(onClick = { showApiDisclosure = !showApiDisclosure }) {
                                    Text(if (showApiDisclosure) "收起" else "展开")
                                }
                            }
                            if (showApiDisclosure) {
                                Text(
                                    text = buildString {
                                        appendLine("• 校园官方服务：直连吉安职业技术学院统一认证（auth.japt.com.cn）、智慧门户、正方教务、图书馆、后勤与团委系统，账密不经中转。")
                                        appendLine("• 校园生活服务：完美校园（校园卡/宿舍电费）、趣智校园（蓝牙热水）、胖乖生活（扫码设备）、闪开充电，仅在您主动使用对应模块时连接。")
                                        appendLine("• 交通与快递：12306 铁路查询、城市公交查询及拼多多/淘宝/京东/顺丰快递取件均使用独立会话（第三方快递登录验证按需使用隔离 WebView 授权页），与校园账号严格隔离。")
                                        append("• 可选扩展服务：校园聊天室与期末考表自动同步使用固定 TLS 证书校验的独立 HTTPS 服务，仅在您主动开启聊天或同步考表时访问。")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showWipeDialog) {
        AlertDialog(
            onDismissRequest = { showWipeDialog = false },
            title = { Text("彻底清空本机数据？") },
            text = {
                Text("将退出统一身份认证、教务与聊天会话，并清除所有加密凭据与离线快照（本地课表与倒计时如需保留，请先导出备份）。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showWipeDialog = false
                        viewModel.wipeAllLocalData {
                            showTip("已退出全部账号并清空本机凭据与缓存")
                        }
                    },
                ) {
                    Text("确认清空", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showWipeDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SessionStatusRow(
    title: String,
    accountHint: String?,
    connected: Boolean,
    loginAt: Long,
    onLogin: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                StatusPill(
                    text = if (connected) "已连接" else "未登录",
                    containerColor = if (connected) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    contentColor = if (connected) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            val sub = buildString {
                if (!accountHint.isNullOrBlank()) append("账号 $accountHint")
                if (connected && loginAt > 0L) {
                    if (isNotEmpty()) append(" · ")
                    append("登录于 ${RelativeTime.formatAge(loginAt)}")
                }
                if (isEmpty()) append("尚未连接该校园服务")
            }
            Text(
                text = sub,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HyperSecondaryButton(
            onClick = onLogin,
            shape = CorporateButtonShape,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(if (connected) "重登" else "去登录", maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun PrivacySwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ActionRow(
    title: String,
    subtitle: String,
    buttonLabel: String,
    enabled: Boolean,
    dangerous: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HyperSecondaryButton(
            onClick = onClick,
            enabled = enabled,
            shape = CorporateButtonShape,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(
                text = buttonLabel,
                maxLines = 1,
                softWrap = false,
                color = if (dangerous) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
    }
}
