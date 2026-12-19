package com.japt.pocket.v2.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.japt.pocket.v2.BuildConfig
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.SchemeVariant
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.data.prefs.DarkMode
import com.japt.pocket.v2.data.prefs.StartTabPref
import com.japt.pocket.v2.data.prefs.ThemePreset
import com.japt.pocket.v2.data.update.ApkDownloadState
import com.japt.pocket.v2.data.update.ApkInstallLaunchResult
import com.japt.pocket.v2.data.update.AppUpdateProtocol
import com.japt.pocket.v2.data.update.CloudDriveLaunchResult
import com.japt.pocket.v2.data.update.GithubReleaseInfo
import com.japt.pocket.v2.data.update.UpdateSourceConfig
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenScheduleSettings: () -> Unit,
    onOpenAbout: () -> Unit,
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

    fun showMessage(msg: String) {
        scope.launch { snackbar.showSnackbar(msg) }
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
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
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
            SettingsSectionLabel("外观与启动习惯")

            BentoCard(modifier = Modifier.fillMaxWidth()) {
                Text("默认启动首屏", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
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
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                Spacer(Modifier.height(12.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        AppIcons.ColorLens,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text("配色主题", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemePreset.entries.forEach { preset ->
                        FilterChip(
                            selected = prefs.themePreset == preset,
                            onClick = { viewModel.setThemePreset(preset) },
                            leadingIcon = preset.seedArgb?.let { argb ->
                                {
                                    Box(
                                        modifier = Modifier
                                            .size(12.dp)
                                            .clip(CircleShape)
                                            .background(Color(argb)),
                                    )
                                }
                            },
                            label = { Text(preset.labelZh) },
                        )
                    }
                }

                if (prefs.themePreset != ThemePreset.DYNAMIC) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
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

                Spacer(Modifier.height(10.dp))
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

            // ── 2. 课表与作息 ───────────────────────────────────────────────────
            SettingsSectionLabel("课表与作息")

            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .clickable(onClick = onOpenScheduleSettings),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        AppIcons.CalendarMonthFilled,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text("课表与作息设置", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "开学日期、总周数、课表外观、背景图与节次时间",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        AppIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // ── 3. 隐私与本地存储 ────────────────────────────────────────────────
            SettingsSectionLabel("隐私与本地存储")

            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            AppIcons.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("本地硬件加密无感续签", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (account.autoReloginEnabled) {
                                    if (account.hasSavedCredentials) {
                                        "已开启并托管加密凭据 · 超时自动静默重登"
                                    } else {
                                        "已开启 · 下次登录后自动接管超时静默续签"
                                    }
                                } else {
                                    "已关闭 · 已清除本地加密密码，过期需手动登录"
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
                                    if (enabled) "已开启本地硬件加密无感续签" else "已关闭无感续签并擦除本地加密密码",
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
                            Icon(
                                Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text("本地加密离线快照", style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.weight(1f))
                            StatusPill(
                                text = "$cacheCount 项",
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "课表、成绩、一卡通与速览均通过 Android Keystore AES-256-GCM 加密存于本机沙盒，不经任何中转服务器。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = {
                                viewModel.clearAllCache()
                                showMessage("已清空全部本地离线快照")
                            },
                            enabled = cacheCount > 0,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(AppIcons.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("清空本地离线快照")
                        }
                    }
                }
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

            // ── 5. 最底部：关于吉职口袋 ──────────────────────────────────────────
            SettingsSectionLabel("关于")

            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .clickable(onClick = onOpenAbout),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        Icons.Rounded.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text("关于吉职口袋", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "v${BuildConfig.VERSION_NAME} · 技术栈与开源项目",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        AppIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))
        }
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
            Icon(
                AppIcons.SystemUpdate,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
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

        Spacer(Modifier.height(8.dp))
        Text(
            text = "请选择更新方式",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onCheckGithub,
                enabled = !state.checking && state.downloadState !is ApkDownloadState.Downloading,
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
                    Icon(AppIcons.CloudDownload, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("GitHub 更新", maxLines = 1, softWrap = false)
                }
            }

            FilledTonalButton(
                onClick = onOpenCloudDrive,
                modifier = Modifier.weight(1f),
            ) {
                Icon(AppIcons.Cloud, contentDescription = null, modifier = Modifier.size(17.dp))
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
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(AppIcons.ErrorOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(errorMsg, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        state.checkResult?.let { result ->
            Spacer(Modifier.height(12.dp))
            val release = result.release
            Surface(
                shape = RoundedCornerShape(16.dp),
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
                                    OutlinedButton(
                                        onClick = { onOpenUrl(release.htmlUrl) },
                                        modifier = if (release.hasApkAsset) Modifier else Modifier.fillMaxWidth(),
                                    ) {
                                        Icon(AppIcons.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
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
                                OutlinedButton(onClick = { onDownloadApk(release) }) {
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
                                OutlinedButton(onClick = onOpenCloudDrive) {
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
internal fun InstallPermissionDialog(
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("需要开启应用内安装权限") },
        text = {
            Text("Android 系统要求授权“允许来自此来源的应用”后，才能由吉职口袋直接调起系统安装器完成更新。开启后返回再次点击「立即安装」即可。")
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
