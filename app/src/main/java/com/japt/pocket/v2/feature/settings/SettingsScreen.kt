package com.japt.pocket.v2.feature.settings

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import com.japt.pocket.v2.core.designsystem.AppRadii
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.japt.pocket.v2.BuildConfig
import com.japt.pocket.v2.core.designsystem.AppElevation
import com.japt.pocket.v2.core.designsystem.PrecisionSurface
import com.japt.pocket.v2.core.designsystem.liquidGlassTopBar
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.AppMotion
import com.japt.pocket.v2.core.designsystem.AppSpacing
import com.japt.pocket.v2.core.designsystem.BentoCard
import com.japt.pocket.v2.core.designsystem.CorporateButtonShape
import com.japt.pocket.v2.core.designsystem.MorphIcon
import com.japt.pocket.v2.core.designsystem.SchemeVariant
import com.japt.pocket.v2.core.designsystem.StatusPill
import com.japt.pocket.v2.core.designsystem.DarkMode
import com.japt.pocket.v2.core.designsystem.GlassMaterialMode
import com.japt.pocket.v2.core.designsystem.Ios3dGradients
import com.japt.pocket.v2.core.designsystem.Ios3dIconTile
import com.japt.pocket.v2.core.designsystem.rememberReduceMotion
import io.github.neoruaa.glasmio.ui.GlasmioSegmentedControl
import io.github.neoruaa.glasmio.ui.GlasmioSwitch
import com.japt.pocket.v2.data.prefs.NavBarStyle
import com.japt.pocket.v2.data.prefs.StartTabPref
import com.japt.pocket.v2.data.prefs.SyncRefreshStrategy
import com.japt.pocket.v2.core.designsystem.ThemePreset
import com.japt.pocket.v2.core.designsystem.VisualStyle
import com.japt.pocket.v2.core.designsystem.appScaffoldContainerColor
import com.japt.pocket.v2.data.update.ApkDownloadState
import com.japt.pocket.v2.data.update.ApkInstallLaunchResult
import com.japt.pocket.v2.data.update.AppUpdateProtocol
import com.japt.pocket.v2.data.update.CloudDriveLaunchResult
import com.japt.pocket.v2.data.update.GithubReleaseInfo
import com.japt.pocket.v2.data.update.UpdateSourceConfig
import com.japt.pocket.v2.domain.chat.ChatAccessStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenScheduleSettings: () -> Unit,
    onOpenAccountCenter: () -> Unit = {},
    onOpenNotificationSettings: () -> Unit = {},
    onOpenPrivacySecurity: () -> Unit = {},
    onOpenAbout: () -> Unit,
    onOpenChat: () -> Unit,
    onOpenChatProfile: () -> Unit,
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
    val reduceMotion = rememberReduceMotion()
    var showInstallPermissionDialog by remember { mutableStateOf(false) }
    val chatState by viewModel.chatState.collectAsStateWithLifecycle()

    fun showMessage(msg: String) {
        scope.launch { snackbar.showSnackbar(msg) }
    }

    LaunchedEffect(viewModel) {
        viewModel.chatEvents.collect { event ->
            when (event) {
                ChatSettingsEvent.Entered -> {
                    showMessage("已进入聊天室")
                    onOpenChat()
                }
                ChatSettingsEvent.SignedOut -> showMessage("已清除本机聊天会话")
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
        containerColor = appScaffoldContainerColor(),
        snackbarHost = { AppleCenterHudHost(snackbar) },
        topBar = {
            TopAppBar(
                modifier = Modifier.liquidGlassTopBar(),
                title = { Text("设置", fontWeight = FontWeight.Bold) },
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
            // ── 1. 外观与启动习惯（Glasmio iOS 27 原生分段器与液态弹性开关） ─────────────────
            item(key = "sec_appearance") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("外观")
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Ios3dIconTile(
                                systemName = "house.fill",
                                startColor = Ios3dGradients.Blue.first,
                                endColor = Ios3dGradients.Blue.second,
                                size = 30.dp,
                                iconSize = 15.dp,
                                cornerRadius = 9.dp,
                            )
                            Text("启动页", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(Modifier.height(10.dp))
                        GlasmioSegmentedControl(
                            items = remember { StartTabPref.entries.map { it to it.labelZh } },
                            selected = prefs.startTab,
                            onSelected = { viewModel.setStartTab(it) },
                            modifier = Modifier.fillMaxWidth(),
                            height = 36.dp,
                        )

                        Spacer(Modifier.height(14.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Spacer(Modifier.height(14.dp))

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Ios3dIconTile(
                                systemName = when (prefs.darkMode) {
                                    DarkMode.DARK -> "moon.stars.fill"
                                    DarkMode.LIGHT -> "sun.max.fill"
                                    DarkMode.SYSTEM -> "circle.lefthalf.filled"
                                },
                                startColor = Ios3dGradients.Indigo.first,
                                endColor = Ios3dGradients.Indigo.second,
                                size = 30.dp,
                                iconSize = 15.dp,
                                cornerRadius = 9.dp,
                            )
                            Text("外观模式", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(Modifier.height(10.dp))
                        GlasmioSegmentedControl(
                            items = remember { DarkMode.entries.map { it to it.labelZh } },
                            selected = prefs.darkMode,
                            onSelected = { viewModel.setDarkMode(it) },
                            modifier = Modifier.fillMaxWidth(),
                            height = 36.dp,
                        )
                    }
                }
            }

            item(key = "sec_theme_nav") {
                BentoCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Ios3dIconTile(
                            systemName = "sparkles",
                            startColor = Ios3dGradients.Cyan.first,
                            endColor = Ios3dGradients.Blue.second,
                            size = 30.dp,
                            iconSize = 15.dp,
                            cornerRadius = 9.dp,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "底栏材质",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "调节底部悬浮栏通透度",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    GlasmioSegmentedControl(
                        items = remember { GlassMaterialMode.entries.map { it to it.labelZh } },
                        selected = prefs.glassMaterialMode,
                        onSelected = { viewModel.setGlassMaterialMode(it) },
                        modifier = Modifier.fillMaxWidth(),
                        height = 36.dp,
                        enabled = !prefs.reduceTransparency,
                    )

                    Spacer(Modifier.height(14.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "降低透明度",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "使用实底底栏，增强文字可读性",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        GlasmioSwitch(
                            checked = prefs.reduceTransparency,
                            onCheckedChange = { viewModel.setReduceTransparency(it) },
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "自定义强调色",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        GlasmioSwitch(
                            checked = prefs.accentEnabled,
                            onCheckedChange = { viewModel.setAccentEnabled(it) },
                        )
                    }

                    AnimatedVisibility(
                        visible = prefs.accentEnabled,
                        enter = expandVertically(
                            animationSpec = if (reduceMotion) snap() else AppMotion.panelSpec(),
                        ) + fadeIn(
                            animationSpec = if (reduceMotion) snap() else AppMotion.navFadeInSpec(),
                        ),
                        exit = shrinkVertically(
                            animationSpec = if (reduceMotion) snap() else AppMotion.panelSpec(180),
                        ) + fadeOut(
                            animationSpec = if (reduceMotion) snap() else AppMotion.navFadeOutSpec(),
                        ),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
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
                    }

                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(Modifier.height(12.dp))

                    FilledTonalButton(
                        onClick = {
                            viewModel.startHomeLayoutEditing()
                            onEditHomeLayout()
                        },
                        shape = CorporateButtonShape,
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
            }

            // ── 2. 课表与作息 ───────────────────────────────────────────────────
            item(key = "sec_schedule") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("课表与作息")
                    BentoCard(
                        onClick = onOpenScheduleSettings,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Ios3dIconTile(
                                systemName = "calendar",
                                startColor = Ios3dGradients.Blue.first,
                                endColor = Ios3dGradients.Blue.second,
                                size = 36.dp,
                                iconSize = 18.dp,
                                cornerRadius = 10.dp,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text("课表与作息设置", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "开学日期、外观与作息时间",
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
                }
            }

            // ── 2.5 通知提醒、安全隐私与同步策略 ──────────────────────────────────
            item(key = "sec_notif_privacy") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("提醒与安全")
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = onOpenAccountCenter),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Ios3dIconTile(
                                    systemName = "person.crop.circle.fill",
                                    startColor = Ios3dGradients.Blue.first,
                                    endColor = Ios3dGradients.Blue.second,
                                    size = 36.dp,
                                    iconSize = 18.dp,
                                    cornerRadius = 10.dp,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("账号中心", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "统一查看统一认证、教务、完美校园、热水、胖乖与快递连接状态",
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

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = onOpenNotificationSettings),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Ios3dIconTile(
                                    systemName = "bell.fill",
                                    startColor = Ios3dGradients.Blue.first,
                                    endColor = Ios3dGradients.Blue.second,
                                    size = 36.dp,
                                    iconSize = 18.dp,
                                    cornerRadius = 10.dp,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("通知与提醒", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "分类开关、免打扰时段、权限与厂商保活",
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

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = onOpenPrivacySecurity),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Ios3dIconTile(
                                    systemName = "lock.shield.fill",
                                    startColor = Ios3dGradients.Blue.first,
                                    endColor = Ios3dGradients.Blue.second,
                                    size = 36.dp,
                                    iconSize = 18.dp,
                                    cornerRadius = 10.dp,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("账号安全与隐私", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "设备会话、防截屏保护、敏感模块开关、数据备份与隐私说明",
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
                    }
                }
            }

            item(key = "sec_sync_strategy") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("数据同步策略")
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("刷新策略", style = MaterialTheme.typography.titleSmall)
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                SyncRefreshStrategy.entries.forEach { strategy ->
                                    FilterChip(
                                        selected = prefs.syncRefreshStrategy == strategy,
                                        onClick = { viewModel.setSyncRefreshStrategy(strategy) },
                                        label = { Text(strategy.labelZh) },
                                    )
                                }
                            }
                            Text(
                                text = prefs.syncRefreshStrategy.summaryZh,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("切回前台自动静默刷新", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "关闭后仅由手动下拉刷新发起联网请求",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                GlasmioSwitch(
                                    checked = prefs.backgroundSyncEnabled,
                                    onCheckedChange = viewModel::setBackgroundSyncEnabled,
                                )
                            }
                        }
                    }
                }
            }

            // ── 3. 账号与缓存 ───────────────────────────────────────────────────
            item(key = "sec_account_cache") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("账号与缓存")
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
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
                                            if (account.hasSavedCredentials) "过期时自动重登" else "下次登录后生效"
                                        } else {
                                            "已关闭"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                GlasmioSwitch(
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

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                MorphIcon(
                                    AppIcons.Lock,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    size = 20.dp,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("本地缓存", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        if (cacheCount > 0) "已保存 $cacheCount 项离线快照" else "暂无缓存数据",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                HyperSecondaryButton(
                                    onClick = {
                                        viewModel.clearAllCache()
                                        showMessage("已清除缓存")
                                    },
                                    enabled = cacheCount > 0,
                                    shape = CorporateButtonShape,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                ) {
                                    MorphIcon(AppIcons.DeleteSweep, contentDescription = null, size = 16.dp)
                                    Spacer(Modifier.width(4.dp))
                                    Text("清除", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }
            }

            // ── 4. 聊天室 ──────────────────────────────────────────────────────
            item(key = "sec_chat") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("聊天室")
                    ChatAccessCard(
                        state = chatState,
                        onApply = viewModel::applyChat,
                        onRefresh = viewModel::refreshChatStatus,
                        onEnter = viewModel::enterChat,
                        onLeave = viewModel::leaveChat,
                        onDeleteAccount = viewModel::deleteChatAccount,
                        onOpenChat = onOpenChat,
                        onOpenProfile = onOpenChatProfile,
                    )
                }
            }

            // ── 5. 软件更新 ────────────────────────────────────────────────────
            item(key = "sec_update") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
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
                                        "已复制提取码 ${res.copiedCode}，正在打开${updateConfig.cloudDriveName}…"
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
                }
            }

            // ── 6. 诊断与反馈 ────────────────────────────────────────────────────
            item(key = "sec_diagnostics") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("诊断")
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
                                Text("导出运行日志", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "不含账密与敏感数据",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            HyperSecondaryButton(
                                onClick = {
                                    logExportLauncher.launch(viewModel.createLogExport().fileName)
                                },
                                shape = CorporateButtonShape,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                Text("导出", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }

            // ── 7. 最底部：关于吉通 ──────────────────────────────────────────────
            item(key = "sec_about") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("关于")
                    BentoCard(
                        onClick = onOpenAbout,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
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
                                    "v${BuildConfig.VERSION_NAME}",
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
                }
            }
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
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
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
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier.weight(1f),
            ) {
                MorphIcon(AppIcons.Cloud, contentDescription = null, size = 17.dp)
                Spacer(Modifier.width(6.dp))
                Text("网盘更新", maxLines = 1, softWrap = false)
            }
        }

        val reduceMotion = rememberReduceMotion()
        val code = config.cloudDriveCode.trim()
        if (code.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "${config.cloudDriveName}提取码：$code",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        AnimatedVisibility(
            visible = state.checkError != null,
            enter = expandVertically(if (reduceMotion) snap() else AppMotion.panelSpec()) +
                fadeIn(if (reduceMotion) snap() else AppMotion.navFadeInSpec()),
            exit = shrinkVertically(if (reduceMotion) snap() else AppMotion.panelSpec(180)) +
                fadeOut(if (reduceMotion) snap() else AppMotion.navFadeOutSpec()),
        ) {
            state.checkError?.let { errorMsg ->
                Column {
                    Spacer(Modifier.height(10.dp))
                    PrecisionSurface(
                        shape = RoundedCornerShape(AppRadii.Nested),
                        containerColor = MaterialTheme.colorScheme.errorContainer,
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
            }
        }

        AnimatedVisibility(
            visible = state.checkResult != null,
            enter = expandVertically(if (reduceMotion) snap() else AppMotion.panelSpec()) +
                fadeIn(if (reduceMotion) snap() else AppMotion.navFadeInSpec()),
            exit = shrinkVertically(if (reduceMotion) snap() else AppMotion.panelSpec(180)) +
                fadeOut(if (reduceMotion) snap() else AppMotion.navFadeOutSpec()),
        ) {
            state.checkResult?.let { result ->
                Column {
                    Spacer(Modifier.height(12.dp))
                    val release = result.release
                    PrecisionSurface(
                        shape = RoundedCornerShape(AppRadii.Container),
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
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

                            AnimatedContent(
                                targetState = state.downloadState,
                                transitionSpec = {
                                    fadeIn(if (reduceMotion) snap() else AppMotion.navFadeInSpec()) togetherWith
                                        fadeOut(if (reduceMotion) snap() else AppMotion.navFadeOutSpec())
                                },
                                label = "apk_download_state",
                            ) { dl ->
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    when (dl) {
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
                                                    text = "下载中 $doneText$totalText$pctText",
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
                                                text = "已就绪（${AppUpdateProtocol.formatByteSize(dl.sizeBytes)}）",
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
            }
        }
    }
}

@Composable
private fun ChatAccessCard(
    state: ChatSettingsUiState,
    onApply: () -> Unit,
    onRefresh: () -> Unit,
    onEnter: () -> Unit,
    onLeave: () -> Unit,
    onDeleteAccount: () -> Unit,
    onOpenChat: () -> Unit,
    onOpenProfile: () -> Unit,
) {
    var confirmDelete by remember { mutableStateOf(false) }
    val status = state.access.status
    val busy = state.checking || state.busy
    val statusLabel = when (status) {
        ChatAccessStatus.NONE -> "未申请"
        ChatAccessStatus.PENDING -> "待审核"
        ChatAccessStatus.APPROVED -> if (state.signedIn) "已登录" else "已通过"
        ChatAccessStatus.REJECTED -> "未通过"
        ChatAccessStatus.BLACKLISTED -> "黑名单"
    }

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
                active = state.signedIn || state.access.canChat,
            )
            Spacer(Modifier.width(10.dp))
            Text("聊天室", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
            } else {
                StatusPill(
                    text = statusLabel,
                    containerColor = when (status) {
                        ChatAccessStatus.APPROVED -> MaterialTheme.colorScheme.primaryContainer
                        ChatAccessStatus.BLACKLISTED, ChatAccessStatus.REJECTED -> MaterialTheme.colorScheme.errorContainer
                        else -> MaterialTheme.colorScheme.surfaceContainer
                    },
                    contentColor = when (status) {
                        ChatAccessStatus.APPROVED -> MaterialTheme.colorScheme.onPrimaryContainer
                        ChatAccessStatus.BLACKLISTED, ChatAccessStatus.REJECTED -> MaterialTheme.colorScheme.onErrorContainer
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(AppRadii.Nested),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MorphIcon(
                    AppIcons.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    size = 18.dp,
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "认证学号",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        state.studentId.ifBlank { "请先登录统一身份认证" },
                        style = MaterialTheme.typography.titleMedium,
                        color = if (state.studentId.isBlank()) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            when (status) {
                ChatAccessStatus.NONE -> "需提交申请，审核通过后可用。"
                ChatAccessStatus.PENDING -> "等待管理员审核。"
                ChatAccessStatus.APPROVED -> if (state.signedIn) {
                    "已登录，可直接进入。"
                } else if (state.access.canChat) {
                    "审核已通过，点击进入。"
                } else {
                    state.access.message.ifBlank { "请刷新状态后重试。" }
                }
                ChatAccessStatus.REJECTED -> "申请未通过，可重新提交。"
                ChatAccessStatus.BLACKLISTED -> "当前学号无法使用聊天室。"
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (status == ChatAccessStatus.BLACKLISTED || status == ChatAccessStatus.REJECTED) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        val serverMessage = state.access.message.trim()
        if (serverMessage.isNotEmpty() && serverMessage != "拒绝开启聊天功能" &&
            !(status == ChatAccessStatus.APPROVED && state.access.canChat)
        ) {
            Spacer(Modifier.height(4.dp))
            Text(
                serverMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.access.rejectReason?.trim()?.takeIf { it.isNotEmpty() }?.let { reason ->
            Spacer(Modifier.height(4.dp))
            Text(
                "审核说明：$reason",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!state.error.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                state.error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (!state.notice.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                state.notice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.height(12.dp))
        when (status) {
            ChatAccessStatus.NONE, ChatAccessStatus.REJECTED -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = onApply,
                        modifier = Modifier.weight(1f),
                        enabled = !busy && state.studentId.isNotBlank(),
                    ) {
                        if (state.busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            if (status == ChatAccessStatus.REJECTED) "重新申请" else "申请开通",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    HyperSecondaryButton(onClick = onRefresh, enabled = !busy) {
                        Text("刷新状态", maxLines = 1, softWrap = false)
                    }
                }
            }
            ChatAccessStatus.PENDING -> {
                HyperSecondaryButton(
                    onClick = onRefresh,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (state.checking) "查询中…" else "刷新审核状态", maxLines = 1, softWrap = false)
                }
            }
            ChatAccessStatus.APPROVED -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = if (state.signedIn) onOpenChat else onEnter,
                        modifier = Modifier.weight(1f),
                        enabled = !busy,
                    ) {
                        if (state.busy && !state.signedIn) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            if (state.busy && !state.signedIn) "验证中…" else "进入聊天室",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    HyperSecondaryButton(
                        onClick = if (state.signedIn) onOpenProfile else onRefresh,
                        enabled = !busy,
                    ) {
                        Text(
                            if (state.signedIn) "个人资料" else "刷新状态",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
            ChatAccessStatus.BLACKLISTED -> {
                HyperSecondaryButton(
                    onClick = onRefresh,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("刷新状态", maxLines = 1, softWrap = false)
                }
            }
        }
        val showLeave = status == ChatAccessStatus.APPROVED && state.signedIn
        val showDelete = state.studentId.isNotBlank() && (status != ChatAccessStatus.NONE || state.signedIn)
        if (showLeave || showDelete) {
            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = if (showLeave && showDelete) {
                    Arrangement.spacedBy(8.dp)
                } else {
                    Arrangement.End
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showLeave) {
                    TextButton(
                        onClick = onLeave,
                        enabled = !busy,
                        modifier = if (showDelete) Modifier.weight(1f) else Modifier,
                    ) {
                        Text("清除本机登录", maxLines = 1, softWrap = false)
                    }
                }
                if (showDelete) {
                    TextButton(
                        onClick = { confirmDelete = true },
                        enabled = !busy,
                        modifier = if (showLeave) Modifier.weight(1f) else Modifier,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        MorphIcon(AppIcons.Delete, contentDescription = null, size = 16.dp)
                        Spacer(Modifier.width(4.dp))
                        Text("删除聊天账号", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("永久删除聊天账号？") },
            text = {
                Text("将永久删除学号 ${state.studentId} 的聊天账号、申请记录与已发消息，无法恢复。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onDeleteAccount()
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text("确认永久删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
internal fun InstallPermissionDialog(
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("需要安装权限") },
        text = {
            Text("请允许「安装未知应用」权限，开启后返回点击立即安装。")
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
internal fun SettingsSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
