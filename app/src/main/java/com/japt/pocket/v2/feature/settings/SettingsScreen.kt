package com.japt.pocket.v2.feature.settings

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.japt.pocket.v2.BuildConfig
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.CorporateButtonShape
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.SchemeVariant
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.DarkMode
import com.japt.pocket.v2.data.prefs.NavBarStyle
import com.japt.pocket.v2.data.prefs.StartTabPref
import com.japt.pocket.v2.core.designsystem.ThemePreset
import com.japt.pocket.v2.data.update.ApkDownloadState
import com.japt.pocket.v2.data.update.ApkInstallLaunchResult
import com.japt.pocket.v2.data.update.AppUpdateProtocol
import com.japt.pocket.v2.data.update.CloudDriveLaunchResult
import com.japt.pocket.v2.data.update.GithubReleaseInfo
import com.japt.pocket.v2.data.update.UpdateSourceConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenScheduleSettings: () -> Unit,
    onOpenAbout: () -> Unit,
    onEditHomeLayout: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val prefs by viewModel.uiPrefs.collectAsStateWithLifecycle()
    val account by viewModel.accountInfo.collectAsStateWithLifecycle()
    val cacheCount by viewModel.cachedSnapshotCount.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val updateConfig = viewModel.updateConfig

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showInstallPermissionDialog by remember { mutableStateOf(false) }
    val chatState by viewModel.chatState.collectAsStateWithLifecycle()

    fun showMessage(msg: String) {
        scope.launch { snackbar.showSnackbar(msg) }
    }

    LaunchedEffect(viewModel) {
        viewModel.chatEvents.collect { event ->
            when (event) {
                ChatSettingsEvent.Enabled -> {
                    showMessage("聊天已开启，可在工具页进入")
                }
                ChatSettingsEvent.Disabled -> showMessage("聊天已关闭")
            }
        }
    }

    val logExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) {
            showMessage("已取消导出")
        } else {
            val export = viewModel.createLogExport()
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val stream = context.contentResolver.openOutputStream(uri, "w")
                            ?: error("无法打开导出文件")
                        stream.use { it.write(export.content.toByteArray(Charsets.UTF_8)) }
                    }.isSuccess
                }
                showMessage(if (ok) "日志已导出" else "导出失败，请检查存储空间后重试")
            }
        }
    }

    fun triggerInstall(filePath: String) {
        when (val res = viewModel.installDownloadedApk(context, filePath)) {
            ApkInstallLaunchResult.Launched -> Unit
            ApkInstallLaunchResult.PermissionRequired -> showInstallPermissionDialog = true
            is ApkInstallLaunchResult.Failed -> showMessage(res.message)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("设置", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        MorphIcon(AppIcons.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(
                    start = AppSpacing.ScreenHorizontal,
                    end = AppSpacing.ScreenHorizontal,
                    top = AppSpacing.PageTop,
                    bottom = AppSpacing.PageBottom,
                ),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionGap),
        ) {
            // ── 1. 外观与启动习惯 ────────────────────────────────────────────────
            SettingsSectionLabel("外观")

            BentoCard(modifier = Modifier.fillMaxWidth()) {
                Text("启动页", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StartTabPref.entries.forEach { tab ->
                        FilterChip(
                            selected = prefs.startTab == tab,
                            onClick = { viewModel.setStartTab(tab) },
                            label = { Text(tab.labelZh) },
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(12.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MorphIcon(
                        icon = when (prefs.darkMode) {
                            DarkMode.LIGHT, DarkMode.DARK -> AppIcons.ColorLens
                            DarkMode.SYSTEM -> AppIcons.Smartphone
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        size = 18.dp,
                        active = true,
                    )
                    Text("外观模式", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DarkMode.entries.forEach { mode ->
                        FilterChip(
                            selected = prefs.darkMode == mode,
                            onClick = { viewModel.setDarkMode(mode) },
                            label = { Text(mode.labelZh) },
                        )
                    }
                }
            }

            BentoCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "主题与导航",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "导航栏样式",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(2.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NavBarStyle.entries.forEach { style ->
                        FilterChip(
                            selected = prefs.navBarStyle == style,
                            onClick = { viewModel.setNavBarStyle(style) },
                            label = { Text(style.labelZh) },
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "自定义强调色",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (prefs.accentEnabled) {
                                "仅替换强调色，保留原有背景、卡片与语义色"
                            } else {
                                "关闭时保持原有 Miuix 配色"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = prefs.accentEnabled,
                        onCheckedChange = { viewModel.setAccentEnabled(it) },
                    )
                }

                if (prefs.accentEnabled) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "预设颜色",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(2.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemePreset.entries.forEach { preset ->
                            val seedArgb = preset.seedArgb
                            val swatch = if (seedArgb != null) {
                                Color(seedArgb)
                            } else {
                                MaterialTheme.colorScheme.primary
                            }
                            FilterChip(
                                selected = prefs.themePreset == preset,
                                onClick = { viewModel.setThemePreset(preset) },
                                label = { Text(preset.labelZh) },
                                leadingIcon = {
                                    Box(
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clip(CircleShape)
                                            .background(swatch),
                                    )
                                },
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "色彩风格",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(2.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SchemeVariant.entries.forEach { variant ->
                            FilterChip(
                                selected = prefs.schemeVariant == variant,
                                onClick = { viewModel.setSchemeVariant(variant) },
                                label = { Text(variant.labelZh) },
                            )
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(12.dp))

                Text(
                    text = "首页布局",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "自由调整首页卡片的顺序，也可以把暂时不用的卡片收起来，修改会自动保存",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                FilledTonalButton(
                    onClick = {
                        viewModel.startHomeLayoutEditing()
                        onEditHomeLayout()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    MorphIcon(
                        icon = AppIcons.Edit,
                        contentDescription = null,
                        size = 17.dp,
                    )
                    Spacer(Modifier.width(7.dp))
                    Text("编辑首页布局", fontWeight = FontWeight.SemiBold)
                }

            }

            // ── 2. 课表与作息 ───────────────────────────────────────────────────
            SettingsSectionLabel("课表与作息")

            Surface(
                onClick = onOpenScheduleSettings,
                shadowElevation = AppElevation.Card,
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MorphIcon(
                        AppIcons.CalendarMonthFilled,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        size = 22.dp,
                        active = false,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text("课表与作息设置", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "开学日期、总周数、课表外观、背景图与节次时间",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    MorphIcon(
                        AppIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        size = 20.dp,
                    )
                }
            }

            // ── 3. 账号与缓存 ───────────────────────────────────────────────────
            SettingsSectionLabel("账号与缓存")

            Surface(
                shadowElevation = AppElevation.Card,
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MorphIcon(
                            AppIcons.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            size = 20.dp,
                            active = account.autoReloginEnabled,
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("自动保持登录", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (account.autoReloginEnabled) {
                                    if (account.hasSavedCredentials) {
                                        "登录过期时自动重新登录"
                                    } else {
                                        "下次登录后生效"
                                    }
                                } else {
                                    "已关闭，过期后需手动登录"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = account.autoReloginEnabled,
                            onCheckedChange = { enabled ->
                                viewModel.setAutoReloginEnabled(enabled)
                                showMessage(
                                    if (enabled) "已开启自动保持登录" else "已关闭并清除保存的密码",
                                )
                            },
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MorphIcon(
                                AppIcons.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                size = 18.dp,
                            )
                            Text("本地缓存", style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.weight(1f))
                            StatusPill(
                                text = "$cacheCount 项",
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "课表、成绩和校园卡等数据仅保存在本机。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        HyperSecondaryButton(
                            onClick = {
                                viewModel.clearAllCache()
                                showMessage("已清除缓存")
                            },
                            enabled = cacheCount > 0,
                            shape = CorporateButtonShape,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            MorphIcon(AppIcons.DeleteSweep, contentDescription = null, size = 18.dp)
                            Spacer(Modifier.width(6.dp))
                            Text("清除缓存")
                        }
                    }
                }
            }

            // ── 3. 校园聊天（需密码开启，关闭后工具入口立即隐藏） ─────────────────
            SettingsSectionLabel("校园聊天")

            BentoCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MorphIcon(
                        AppIcons.Forum,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        size = 20.dp,
                        active = prefs.chatEnabled,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("聊天", style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (prefs.chatEnabled) {
                                "已开启 · ${chatState.nickname.ifBlank { "吉职同学" }}"
                            } else {
                                "开启后仅在工具页显示入口"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    if (chatState.busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Switch(
                            checked = prefs.chatEnabled,
                            onCheckedChange = { enabled ->
                                if (enabled) {
                                    viewModel.openChatDialog()
                                } else {
                                    viewModel.disableChat()
                                }
                            },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "与同学在同一个校园频道里聊天。关闭后立即隐藏工具入口并清除本机会话。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // ── 4. 软件更新（内置双通道：直接选 GitHub 更新或网盘更新） ────────────
            SettingsSectionLabel("软件更新")

            SoftwareUpdateCard(
                config = updateConfig,
                state = updateState,
                onCheckGithub = { viewModel.checkGithubUpdate() },
                onDownloadApk = { release -> viewModel.startApkDownload(release) },
                onCancelDownload = { viewModel.cancelApkDownload() },
                onInstallApk = { filePath -> triggerInstall(filePath) },
                onOpenUrl = { url ->
                    if (!viewModel.openExternalUrl(context, url)) {
                        showMessage("无法打开浏览器，请检查系统默认浏览器设置")
                    }
                },
                onOpenCloudDrive = {
                    when (val res = viewModel.openCloudDrive(context)) {
                        is CloudDriveLaunchResult.Opened -> {
                            val msg = if (res.copiedCode != null) {
                                "已复制密码 ${res.copiedCode}，正在打开${updateConfig.cloudDriveName}…"
                            } else {
                                "正在打开${updateConfig.cloudDriveName}…"
                            }
                            showMessage(msg)
                        }
                        CloudDriveLaunchResult.NotConfigured -> showMessage("网盘更新链接暂未配置")
                        is CloudDriveLaunchResult.Failed -> showMessage(res.message)
                    }
                },
            )

            // ── 5. 诊断与反馈 ────────────────────────────────────────────────────
            SettingsSectionLabel("诊断与反馈")

            BentoCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MorphIcon(
                        AppIcons.Description,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        size = 22.dp,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text("导出日志", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "包含最近的应用启动和网络请求状态，便于排查问题",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "为保护隐私，不包含账号、密码、Cookie、验证码、请求参数或响应正文。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                HyperSecondaryButton(
                    onClick = {
                        logExportLauncher.launch(viewModel.createLogExport().fileName)
                    },
                    shape = CorporateButtonShape,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    MorphIcon(AppIcons.Description, contentDescription = null, size = 18.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("导出日志文件")
                }
            }

            // ── 6. 最底部：关于吉通 ──────────────────────────────────────────
            SettingsSectionLabel("关于")

            Surface(
                onClick = onOpenAbout,
                shadowElevation = AppElevation.Card,
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MorphIcon(
                        AppIcons.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        size = 22.dp,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text("关于吉通", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "v${BuildConfig.VERSION_NAME} · 技术栈与开源项目",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    MorphIcon(
                        AppIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        size = 20.dp,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))
        }
    }

    if (chatState.showDialog) {
        ChatEnableDialog(
            busy = chatState.busy,
            error = chatState.error,
            initialNickname = chatState.nickname,
            onClearError = viewModel::clearChatError,
            onDismiss = viewModel::dismissChatDialog,
            onConfirm = { password, nickname -> viewModel.enableChat(password, nickname) },
        )
    }

    if (showInstallPermissionDialog) {
        InstallPermissionDialog(
            onDismiss = { showInstallPermissionDialog = false },
            onOpenSettings = {
                showInstallPermissionDialog = false
                if (!viewModel.openUnknownSourcesSettings(context)) {
                    showMessage("无法打开系统授权页，请手动在系统设置中开启安装未知应用权限")
                }
            },
        )
    }
}

@Composable
private fun SoftwareUpdateCard(
    config: UpdateSourceConfig,
    state: UpdatePanelUiState,
    onCheckGithub: () -> Unit,
    onDownloadApk: (GithubReleaseInfo) -> Unit,
    onCancelDownload: () -> Unit,
    onInstallApk: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onOpenCloudDrive: () -> Unit,
) {
    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MorphIcon(
                AppIcons.SystemUpdate,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                size = 20.dp,
            )
            Text("当前版本", style = MaterialTheme.typography.titleSmall)
            StatusPill(
                text = "v${BuildConfig.VERSION_NAME}",
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "启动自动检测",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onCheckGithub,
                enabled = !state.checking && state.downloadState !is ApkDownloadState.Downloading,
                shape = CorporateButtonShape,
                modifier = Modifier.weight(1f),
            ) {
                if (state.checking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("检查中…", maxLines = 1, softWrap = false)
                } else {
                    MorphIcon(AppIcons.CloudDownload, contentDescription = null, size = 17.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("GitHub 更新", maxLines = 1, softWrap = false)
                }
            }

            FilledTonalButton(
                onClick = onOpenCloudDrive,
                shape = CorporateButtonShape,
                modifier = Modifier.weight(1f),
            ) {
                MorphIcon(AppIcons.Cloud, contentDescription = null, size = 17.dp)
                Spacer(Modifier.width(6.dp))
                Text("网盘更新", maxLines = 1, softWrap = false)
            }
        }

        val code = config.cloudDriveCode.trim()
        if (code.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "${config.cloudDriveName}密码：$code（点击网盘更新时自动复制）",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        state.checkError?.let { errorMsg ->
            Spacer(Modifier.height(10.dp))
            Surface(
                shadowElevation = AppElevation.Card,
                shape = RoundedCornerShape(AppRadii.Nested),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    MorphIcon(AppIcons.ErrorOutline, contentDescription = null, size = 18.dp)
                    Text(errorMsg, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        state.checkResult?.let { result ->
            Spacer(Modifier.height(12.dp))
            val release = result.release
            Surface(
                shadowElevation = AppElevation.Card,
                shape = RoundedCornerShape(AppRadii.Container),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusPill(
                            text = if (result.hasNewVersion) "发现新版本 v${release.versionName}" else "已是最新版本",
                            containerColor = if (result.hasNewVersion) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                            contentColor = if (result.hasNewVersion) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                        )
                        Spacer(Modifier.weight(1f))
                        val metaText = listOfNotNull(
                            release.publishedDate.takeIf { it.isNotBlank() },
                            release.apkSizeBytes.takeIf { it > 0L }?.let { AppUpdateProtocol.formatByteSize(it) },
                        ).joinToString(" · ")
                        if (metaText.isNotBlank()) {
                            Text(
                                text = metaText,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    if (release.body.isNotBlank()) {
                        Text(
                            text = release.body,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 8,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    when (val dl = state.downloadState) {
                        ApkDownloadState.Idle -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (release.hasApkAsset) {
                                    Button(
                                        onClick = { onDownloadApk(release) },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(
                                            text = if (result.hasNewVersion) "下载更新" else "重新下载",
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                                if (release.htmlUrl.isNotBlank()) {
                                    HyperSecondaryButton(
                                        onClick = { onOpenUrl(release.htmlUrl) },
                                        modifier = if (release.hasApkAsset) Modifier else Modifier.fillMaxWidth(),
                                    ) {
                                        MorphIcon(AppIcons.OpenInNew, contentDescription = null, size = 16.dp)
                                        Spacer(Modifier.width(4.dp))
                                        Text("浏览器", maxLines = 1, softWrap = false)
                                    }
                                }
                            }
                        }

                        is ApkDownloadState.Downloading -> {
                            val pct = dl.progress
                            if (pct != null) {
                                LinearProgressIndicator(
                                    progress = { pct },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val doneText = AppUpdateProtocol.formatByteSize(dl.downloadedBytes)
                                val totalText = if (dl.totalBytes > 0L) {
                                    " / ${AppUpdateProtocol.formatByteSize(dl.totalBytes)}"
                                } else {
                                    ""
                                }
                                val pctText = pct?.let { " · ${(it * 100).toInt()}%" }.orEmpty()
                                Text(
                                    text = "正在下载 $doneText$totalText$pctText",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = onCancelDownload) {
                                    Text("取消")
                                }
                            }
                        }

                        is ApkDownloadState.Ready -> {
                            Text(
                                text = "安装包已就绪（${AppUpdateProtocol.formatByteSize(dl.sizeBytes)}）",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = { onInstallApk(dl.filePath) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("立即安装", maxLines = 1, softWrap = false)
                                }
                                HyperSecondaryButton(onClick = { onDownloadApk(release) }) {
                                    Text("重新下载", maxLines = 1, softWrap = false)
                                }
                            }
                        }

                        is ApkDownloadState.Failed -> {
                            Text(
                                text = dl.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = { onDownloadApk(release) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("重试下载", maxLines = 1, softWrap = false)
                                }
                                HyperSecondaryButton(onClick = onOpenCloudDrive) {
                                    Text("改用网盘", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatEnableDialog(
    busy: Boolean,
    error: String?,
    initialNickname: String,
    onClearError: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var nickname by remember { mutableStateOf(initialNickname) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("开启校园聊天") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "请输入聊天密码验证身份。密码只用于本次校验，不会保存在本机。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HyperTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        onClearError()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    singleLine = true,
                    label = { Text("聊天密码") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                HyperTextField(
                    value = nickname,
                    onValueChange = {
                        nickname = it.take(16)
                        onClearError()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    singleLine = true,
                    label = { Text("聊天昵称（可选）") },
                    supportingText = { Text("最多 16 个字，留空使用服务端默认昵称") },
                )
                if (!error.isNullOrBlank()) {
                    Text(
                        error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(password, nickname.trim()) },
                enabled = !busy && password.isNotBlank(),
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (busy) "验证中…" else "开启")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text("取消")
            }
        },
    )
}

@Composable
internal fun InstallPermissionDialog(
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("需要开启应用内安装权限") },
        text = {
            Text("Android 系统要求授权“允许来自此来源的应用”后，才能由吉通直接调起系统安装器完成更新。开启后返回再次点击「立即安装」即可。")
        },
        confirmButton = {
            Button(onClick = onOpenSettings) {
                Text("前往开启权限")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("稍后再说")
            }
        },
    )
}

@Composable
private fun SettingsSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}
