package com.japt.pocket.v2.feature.settings

import com.japt.pocket.v2.core.designsystem.AppleCenterHudHost
import com.japt.pocket.v2.core.designsystem.AppleGlassBackButton

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.R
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
import com.japt.pocket.v2.core.navigation.NotificationRoute
import com.japt.pocket.v2.data.notification.BackgroundPollInfo
import com.japt.pocket.v2.data.notification.BackgroundPollPort
import com.japt.pocket.v2.data.notification.BackgroundPollSummary
import com.japt.pocket.v2.data.notification.CampusNotificationDispatcher
import com.japt.pocket.v2.data.notification.CapsuleScenario
import com.japt.pocket.v2.data.notification.StatusBarCapsuleSpec
import com.japt.pocket.v2.data.notification.SystemNotificationHealth
import com.japt.pocket.v2.data.prefs.NotificationCategory
import com.japt.pocket.v2.data.prefs.NotificationPrefs
import com.japt.pocket.v2.data.prefs.NotificationPrefsStore
import com.japt.pocket.v2.data.prefs.NotificationQuietPolicy
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class NotificationSettingsViewModel @Inject constructor(
    private val prefsStore: NotificationPrefsStore,
    private val dispatcher: CampusNotificationDispatcher,
    private val backgroundPollPort: BackgroundPollPort,
) : ViewModel() {

    val prefs: StateFlow<NotificationPrefs> = prefsStore.flow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = NotificationPrefs(),
    )

    private val _health = MutableStateFlow(dispatcher.inspectHealth())
    val health: StateFlow<SystemNotificationHealth> = _health.asStateFlow()

    private val _pollInfo = MutableStateFlow(backgroundPollPort.inspectStatus())
    val pollInfo: StateFlow<BackgroundPollInfo> = _pollInfo.asStateFlow()

    private val _pollingNow = MutableStateFlow(false)
    val pollingNow: StateFlow<Boolean> = _pollingNow.asStateFlow()

    init {
        dispatcher.ensureAllChannels()
    }

    fun refreshHealth() {
        _health.value = dispatcher.inspectHealth()
        _pollInfo.value = backgroundPollPort.inspectStatus()
    }

    fun setCategoryEnabled(category: NotificationCategory, enabled: Boolean) {
        viewModelScope.launch { prefsStore.setCategoryEnabled(category, enabled) }
    }

    fun setQuietHours(enabled: Boolean, startMinutes: Int? = null, endMinutes: Int? = null) {
        viewModelScope.launch { prefsStore.setQuietHours(enabled, startMinutes, endMinutes) }
    }

    fun setLowElectricityThreshold(kwh: Int) {
        viewModelScope.launch { prefsStore.setLowElectricityThreshold(kwh) }
    }

    fun setBackgroundPollConfig(intervalMinutes: Int? = null, wifiOnly: Boolean? = null) {
        viewModelScope.launch {
            prefsStore.setBackgroundPollConfig(intervalMinutes = intervalMinutes, wifiOnly = wifiOnly)
        }
    }

    fun setCapsuleConfig(
        enabled: Boolean? = null,
        classEnabled: Boolean? = null,
        examEnabled: Boolean? = null,
        parcelEnabled: Boolean? = null,
    ) {
        viewModelScope.launch {
            prefsStore.setCapsuleConfig(
                enabled = enabled,
                classEnabled = classEnabled,
                examEnabled = examEnabled,
                parcelEnabled = parcelEnabled,
            )
        }
    }

    fun sendTestCapsule(scenario: CapsuleScenario): Boolean {
        val now = System.currentTimeMillis()
        val (category, spec) = when (scenario) {
            CapsuleScenario.CLASS -> NotificationCategory.CLASS to StatusBarCapsuleSpec(
                scenario = CapsuleScenario.CLASS,
                capsuleText = "10分上课",
                badgeText = "3栋204",
                title = "10 分钟后上课 · 高等数学",
                subtitle = "10:00–11:40 · 3栋204 · 3-4节",
                targetRoute = NotificationRoute.SCHEDULE,
                ongoing = true,
                targetEpochMs = now + 10 * 60_000L,
                useChronometer = true,
                countDown = true,
                timeoutMs = 10 * 60_000L,
            )
            CapsuleScenario.EXAM -> NotificationCategory.EXAM to StatusBarCapsuleSpec(
                scenario = CapsuleScenario.EXAM,
                capsuleText = "即将开考",
                badgeText = "考前1h",
                title = "期末考试倒计时 · 大学英语",
                subtitle = "14:00 开考 · 实训楼 B301 · 请携带证件",
                targetRoute = NotificationRoute.COUNTDOWN,
                accentColor = StatusBarCapsuleSpec.APPLE_RED_INT,
                ongoing = true,
                targetEpochMs = now + 60 * 60_000L,
                useChronometer = true,
                countDown = true,
                timeoutMs = 10 * 60_000L,
            )
            CapsuleScenario.PARCEL -> NotificationCategory.PARCEL to StatusBarCapsuleSpec(
                scenario = CapsuleScenario.PARCEL,
                capsuleText = "3-2-108",
                badgeText = "2件待取",
                title = "菜鸟驿站 · 2 件待取快递",
                subtitle = "取件码 3-2-108 · 点击直达取快递页",
                targetRoute = NotificationRoute.PARCEL,
                ongoing = false,
                timeoutMs = 10 * 60_000L,
            )
        }
        return dispatcher.sendCapsuleNotification(
            category = category,
            spec = spec,
            smallIconRes = R.drawable.ic_stat_class,
            notificationId = TEST_CAPSULE_ID_BASE + scenario.ordinal,
        )
    }

    fun clearTestCapsules() {
        CapsuleScenario.entries.forEach { scenario ->
            dispatcher.cancelNotification(TEST_CAPSULE_ID_BASE + scenario.ordinal)
        }
    }

    private companion object {
        const val TEST_CAPSULE_ID_BASE = 79_100
    }

    fun triggerPollNow(onDone: (BackgroundPollSummary) -> Unit) {
        if (_pollingNow.value) return
        viewModelScope.launch {
            _pollingNow.value = true
            try {
                val summary = backgroundPollPort.runPollNow(manualTrigger = true)
                _pollInfo.value = backgroundPollPort.inspectStatus()
                onDone(summary)
            } finally {
                _pollingNow.value = false
            }
        }
    }

    fun openNotificationSettings(context: android.content.Context): Boolean =
        dispatcher.openNotificationSettings(context)

    fun openExactAlarmSettings(context: android.content.Context): Boolean =
        dispatcher.openExactAlarmSettings(context)

    fun openBatterySettings(context: android.content.Context): Boolean =
        dispatcher.openBatteryOptimizationSettings(context)

    fun sendTestDirectNotification(
        category: NotificationCategory,
        title: String,
        body: String,
        targetRoute: String,
    ): Boolean = dispatcher.sendDirectNotification(
        category = category,
        title = title,
        body = body,
        targetRoute = targetRoute,
        smallIconRes = R.drawable.ic_stat_class,
    )
}

private data class QuietPreset(
    val label: String,
    val startMinutes: Int,
    val endMinutes: Int,
)

private val QUIET_PRESETS = listOf(
    QuietPreset("23:00–07:00", 23 * 60, 7 * 60),
    QuietPreset("22:30–07:30", 22 * 60 + 30, 7 * 60 + 30),
    QuietPreset("00:00–08:00", 0, 8 * 60),
    QuietPreset("午休 12:30–14:00", 12 * 60 + 30, 14 * 60),
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NotificationSettingsScreen(
    onBack: () -> Unit,
    viewModel: NotificationSettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val health by viewModel.health.collectAsStateWithLifecycle()
    val pollInfo by viewModel.pollInfo.collectAsStateWithLifecycle()
    val pollingNow by viewModel.pollingNow.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showOemGuide by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.refreshHealth()
        scope.launch {
            snackbar.showSnackbar(if (granted) "已授予系统通知权限" else "未授予通知权限，可前往系统设置开启")
        }
    }

    LifecycleResumeEffect(Unit) {
        viewModel.refreshHealth()
        onPauseOrDispose { }
    }

    fun showTip(msg: String) {
        scope.launch { snackbar.showSnackbar(msg) }
    }

    Scaffold(
        containerColor = appScaffoldContainerColor(),
        snackbarHost = { AppleCenterHudHost(snackbar) },
        topBar = {
            TopAppBar(
                modifier = Modifier.liquidGlassTopBar(),
                title = { Text("通知与提醒", fontWeight = FontWeight.Bold) },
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
            // ── 1. 系统通道与保活状态 ────────────────────────────────────────────
            item(key = "notif_health") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("权限与后台保活")
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            PermissionStatusRow(
                                title = "系统通知权限",
                                subtitle = if (health.notificationsEnabled) "已开启，可接收分类提醒" else "未开启，将无法弹出课前与考试提醒",
                                ok = health.notificationsEnabled,
                                actionLabel = if (health.notificationsEnabled) "通道设置" else "去授权",
                                onAction = {
                                    if (!health.notificationsEnabled && Build.VERSION.SDK_INT >= 33) {
                                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else if (!viewModel.openNotificationSettings(context)) {
                                        showTip("无法打开系统通知设置")
                                    }
                                },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                            PermissionStatusRow(
                                title = "精确闹钟权限",
                                subtitle = if (health.exactAlarmAllowed) "已允许，课前 10 分钟准时触发" else "未允许，系统可能延迟触发上课提醒",
                                ok = health.exactAlarmAllowed,
                                actionLabel = "设置",
                                onAction = {
                                    if (!viewModel.openExactAlarmSettings(context)) {
                                        showTip("请前往系统应用详情页开启闹钟权限")
                                    }
                                },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                            PermissionStatusRow(
                                title = "电池优化豁免",
                                subtitle = if (health.ignoringBatteryOptimizations) {
                                    "已加入白名单，后台提醒更稳定"
                                } else {
                                    "当前受系统省电策略限制，建议设为无限制"
                                },
                                ok = health.ignoringBatteryOptimizations,
                                actionLabel = "去配置",
                                onAction = {
                                    if (!viewModel.openBatterySettings(context)) {
                                        showTip("无法打开电池优化设置")
                                    }
                                },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${health.manufacturerName} 后台保活与通道建议",
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    Text(
                                        text = "按机型适配自启动、省电与通知通道",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(onClick = { showOemGuide = !showOemGuide }) {
                                    Text(if (showOemGuide) "收起" else "查看")
                                }
                            }
                            if (showOemGuide) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    health.oemKeepAliveSteps.forEachIndexed { idx, step ->
                                        Text(
                                            text = "${idx + 1}. $step",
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

            // ── 1.5 厂商状态栏胶囊与实时活动 ─────────────────────────────────────
            item(key = "notif_capsule") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("状态栏胶囊与实时活动")
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text("启用状态栏胶囊", style = MaterialTheme.typography.titleSmall)
                                        StatusPill(
                                            text = health.capsuleVendor.capsuleNameZh,
                                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                                            contentColor = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    Text(
                                        text = buildString {
                                            append("已适配小米超级岛、vivo 原子岛、OPPO 流体云、荣耀灵动胶囊及 Android 16 实时胶囊")
                                            if (health.nativePromotedSupported) append("（当前系统已就绪原生实时胶囊）")
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = prefs.capsuleEnabled,
                                    onCheckedChange = { viewModel.setCapsuleConfig(enabled = it) },
                                )
                            }

                            if (prefs.capsuleEnabled) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                                listOf(
                                    Triple(CapsuleScenario.CLASS, prefs.capsuleClassEnabled) { v: Boolean ->
                                        viewModel.setCapsuleConfig(classEnabled = v)
                                    },
                                    Triple(CapsuleScenario.EXAM, prefs.capsuleExamEnabled) { v: Boolean ->
                                        viewModel.setCapsuleConfig(examEnabled = v)
                                    },
                                    Triple(CapsuleScenario.PARCEL, prefs.capsuleParcelEnabled) { v: Boolean ->
                                        viewModel.setCapsuleConfig(parcelEnabled = v)
                                    },
                                ).forEachIndexed { idx, (scenario, enabled, onToggle) ->
                                    if (idx > 0) {
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(scenario.labelZh, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                text = scenario.summaryZh,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Switch(checked = enabled, onCheckedChange = onToggle)
                                    }
                                }

                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CapsuleScenario.entries.forEach { scenario ->
                                        val label = when (scenario) {
                                            CapsuleScenario.CLASS -> "测试上课胶囊"
                                            CapsuleScenario.EXAM -> "测试考试胶囊"
                                            CapsuleScenario.PARCEL -> "测试取件胶囊"
                                        }
                                        HyperSecondaryButton(
                                            onClick = {
                                                val ok = viewModel.sendTestCapsule(scenario)
                                                showTip(
                                                    if (ok) {
                                                        "已发送「${scenario.labelZh}」到 ${health.capsuleVendor.capsuleNameZh}"
                                                    } else {
                                                        "请先开启系统通知权限"
                                                    },
                                                )
                                            },
                                            shape = CorporateButtonShape,
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                        ) { Text(label) }
                                    }
                                    TextButton(
                                        onClick = {
                                            viewModel.clearTestCapsules()
                                            showTip("已清除测试胶囊")
                                        },
                                    ) { Text("清除测试") }
                                }
                            }
                        }
                    }
                }
            }

            // ── 2. 通知分类开关 ──────────────────────────────────────────────────
            item(key = "notif_categories") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("提醒分类开关")
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            NotificationCategory.entries.forEachIndexed { idx, cat ->
                                if (idx > 0) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(cat.labelZh, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            cat.summaryZh,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Switch(
                                        checked = prefs.isEnabled(cat),
                                        onCheckedChange = { viewModel.setCategoryEnabled(cat, it) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ── 2.5 后台定时巡检与低电量预警阈值 ─────────────────────────────────
            item(key = "notif_bg_poll") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("主动后台巡检与阈值")
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            "后台定时巡检（每 ${prefs.backgroundPollIntervalMinutes} 分钟）",
                                            style = MaterialTheme.typography.titleSmall,
                                        )
                                        StatusPill(
                                            text = if (pollInfo.scheduled) "已启用" else "已暂停",
                                            containerColor = if (pollInfo.scheduled) {
                                                MaterialTheme.colorScheme.secondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.surfaceContainerHighest
                                            },
                                            contentColor = if (pollInfo.scheduled) {
                                                MaterialTheme.colorScheme.onSecondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    }
                                    val sub = buildString {
                                        if (pollInfo.lastRunAtMillis > 0L) {
                                            append("上次巡检：${RelativeTime.formatAge(pollInfo.lastRunAtMillis)}")
                                            if (pollInfo.lastSummary.isNotBlank()) append(" · ${pollInfo.lastSummary}")
                                        } else {
                                            append("自动巡检低电量、审批变更与新快递，并校准考试闹钟（遵守同步策略与免打扰）")
                                        }
                                    }
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                HyperSecondaryButton(
                                    onClick = {
                                        viewModel.triggerPollNow { summary ->
                                            showTip(summary.detail.ifBlank { "巡检完成" })
                                        }
                                    },
                                    enabled = !pollingNow,
                                    shape = CorporateButtonShape,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                ) {
                                    Text(if (pollingNow) "巡检中…" else "立即巡检", maxLines = 1, softWrap = false)
                                }
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("巡检周期", style = MaterialTheme.typography.titleSmall)
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    NotificationPrefs.SUPPORTED_BG_POLL_INTERVALS.forEach { minutes ->
                                        FilterChip(
                                            selected = prefs.backgroundPollIntervalMinutes == minutes,
                                            onClick = { viewModel.setBackgroundPollConfig(intervalMinutes = minutes) },
                                            label = { Text("${minutes} 分钟") },
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("仅 Wi-Fi 静默巡检", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = "开启后在移动流量下跳过后台联网，更省电省流量",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = prefs.backgroundPollWifiOnly,
                                    onCheckedChange = { viewModel.setBackgroundPollConfig(wifiOnly = it) },
                                )
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "宿舍低电量预警阈值（当前 ${prefs.lowElectricityThresholdKwh} 度）",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = "低于设定度数每天最多提醒一次；跌破 10 度自动升级为紧急预警",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    listOf(10, 15, 20, 30).forEach { kwh ->
                                        FilterChip(
                                            selected = prefs.lowElectricityThresholdKwh == kwh,
                                            onClick = { viewModel.setLowElectricityThreshold(kwh) },
                                            label = { Text("${kwh} 度") },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ── 3. 免打扰时段 ────────────────────────────────────────────────────
            item(key = "notif_quiet") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("免打扰时段")
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("开启免打扰", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = if (prefs.quietHoursEnabled) {
                                            "当前时段：${NotificationQuietPolicy.formatMinutes(prefs.quietStartMinutes)} – ${NotificationQuietPolicy.formatMinutes(prefs.quietEndMinutes)}（开考前 60 分钟闹钟无视免打扰防误考）"
                                        } else {
                                            "开启后在设定时段内静默拦截普通弹窗；开考前 60 分钟闹钟始终保留"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = prefs.quietHoursEnabled,
                                    onCheckedChange = { viewModel.setQuietHours(enabled = it) },
                                )
                            }

                            if (prefs.quietHoursEnabled) {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    QUIET_PRESETS.forEach { preset ->
                                        val selected = prefs.quietStartMinutes == preset.startMinutes &&
                                            prefs.quietEndMinutes == preset.endMinutes
                                        FilterChip(
                                            selected = selected,
                                            onClick = {
                                                viewModel.setQuietHours(
                                                    enabled = true,
                                                    startMinutes = preset.startMinutes,
                                                    endMinutes = preset.endMinutes,
                                                )
                                            },
                                            label = { Text(preset.label) },
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    HyperSecondaryButton(
                                        onClick = {
                                            viewModel.setQuietHours(
                                                enabled = true,
                                                startMinutes = prefs.quietStartMinutes - 30,
                                            )
                                        },
                                        shape = CorporateButtonShape,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    ) { Text("开始 -30分") }
                                    HyperSecondaryButton(
                                        onClick = {
                                            viewModel.setQuietHours(
                                                enabled = true,
                                                startMinutes = prefs.quietStartMinutes + 30,
                                            )
                                        },
                                        shape = CorporateButtonShape,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    ) { Text("开始 +30分") }
                                    Spacer(Modifier.weight(1f))
                                    HyperSecondaryButton(
                                        onClick = {
                                            viewModel.setQuietHours(
                                                enabled = true,
                                                endMinutes = prefs.quietEndMinutes - 30,
                                            )
                                        },
                                        shape = CorporateButtonShape,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    ) { Text("结束 -30分") }
                                    HyperSecondaryButton(
                                        onClick = {
                                            viewModel.setQuietHours(
                                                enabled = true,
                                                endMinutes = prefs.quietEndMinutes + 30,
                                            )
                                        },
                                        shape = CorporateButtonShape,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    ) { Text("结束 +30分") }
                                }
                            }
                        }
                    }
                }
            }

            // ── 4. 通知点击直达测试 ──────────────────────────────────────────────
            item(key = "notif_test") {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.SectionLabelGap)) {
                    SettingsSectionLabel("直达通知测试")
                    BentoCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = "发送一条测试通知，点击通知栏即可验证是否直接跳转至目标页面",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                HyperSecondaryButton(
                                    onClick = {
                                        val ok = viewModel.sendTestDirectNotification(
                                            category = NotificationCategory.CLASS,
                                            title = "上课提醒测试 · 点击直达课表",
                                            body = "测试通知：点击后将直接进入「课程表」页面",
                                            targetRoute = NotificationRoute.SCHEDULE,
                                        )
                                        showTip(if (ok) "已发送测试通知，请下拉通知栏点击验证" else "请先开启系统通知权限")
                                    },
                                    shape = CorporateButtonShape,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                ) { Text("课表直达") }

                                HyperSecondaryButton(
                                    onClick = {
                                        val ok = viewModel.sendTestDirectNotification(
                                            category = NotificationCategory.EXAM,
                                            title = "考试倒计时测试 · 点击直达考试页",
                                            body = "测试通知：点击后将直接进入「考试与倒计时」页面",
                                            targetRoute = NotificationRoute.COUNTDOWN,
                                        )
                                        showTip(if (ok) "已发送测试通知，请下拉通知栏点击验证" else "请先开启系统通知权限")
                                    },
                                    shape = CorporateButtonShape,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                ) { Text("考试直达") }

                                HyperSecondaryButton(
                                    onClick = {
                                        val ok = viewModel.sendTestDirectNotification(
                                            category = NotificationCategory.APPROVAL,
                                            title = "审批进度测试 · 点击直达消息中心",
                                            body = "测试通知：点击后将直接进入「全局消息中心」",
                                            targetRoute = NotificationRoute.MESSAGE_CENTER,
                                        )
                                        showTip(if (ok) "已发送测试通知，请下拉通知栏点击验证" else "请先开启系统通知权限")
                                    },
                                    shape = CorporateButtonShape,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                ) { Text("消息直达") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionStatusRow(
    title: String,
    subtitle: String,
    ok: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                StatusPill(
                    text = if (ok) "正常" else "待开启",
                    containerColor = if (ok) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.errorContainer
                    },
                    contentColor = if (ok) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onErrorContainer
                    },
                )
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HyperSecondaryButton(
            onClick = onAction,
            shape = CorporateButtonShape,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(actionLabel, maxLines = 1, softWrap = false)
        }
    }
}
