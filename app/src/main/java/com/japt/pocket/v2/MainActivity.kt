package com.japt.pocket.v2

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.japt.pocket.v2.core.designsystem.JaptPocketTheme
import com.japt.pocket.v2.core.designsystem.DarkMode
import com.japt.pocket.v2.core.navigation.NotificationRoute
import com.japt.pocket.v2.data.campuscode.CampusCodeRepository
import com.japt.pocket.v2.data.notification.BackgroundPollPort
import com.japt.pocket.v2.data.notification.CampusNotificationDispatcher
import com.japt.pocket.v2.data.prefs.NotificationPolicyMirror
import com.japt.pocket.v2.data.prefs.NotificationPrefs
import com.japt.pocket.v2.data.prefs.NotificationPrefsStore
import com.japt.pocket.v2.data.prefs.UiPrefs
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.feature.navigation.AppNavHost
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var uiPrefsStore: UiPrefsStore

    @Inject
    lateinit var notificationPrefsStore: NotificationPrefsStore

    @Inject
    lateinit var backgroundPollPort: BackgroundPollPort

    @Inject
    lateinit var campusCodeRepository: CampusCodeRepository

    private val pendingNotificationRoute = MutableStateFlow<String?>(null)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* 拒绝后不打断使用；系统设置里重新授权即可恢复课前提醒。 */ }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureDeepLinkRoute(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        captureDeepLinkRoute(intent)
        CampusNotificationDispatcher.ensureAllChannels(this)
        requestNotificationPermissionOnceAsync()
        prewarmCampusCodeSessionAsync()

        setContent {
            // 必须等 DataStore 首次读出再创建 NavHost：否则 remember 会把默认 HOME 当作初始路由，
            // 用户设置的“启动页=课表”在冷启动时会被永久忽略。
            val loadedPrefs by uiPrefsStore.flow.collectAsStateWithLifecycle(initialValue = null)
            val prefs = loadedPrefs ?: return@setContent
            val notifPrefs by notificationPrefsStore.flow.collectAsStateWithLifecycle(initialValue = NotificationPrefs())
            val targetRoute by pendingNotificationRoute.collectAsStateWithLifecycle()
            LaunchedEffect(
                prefs.syncRefreshStrategy,
                prefs.backgroundSyncEnabled,
                notifPrefs,
            ) {
                NotificationPolicyMirror.sync(this@MainActivity, notifPrefs)
                val anyPollEnabled = notifPrefs.campusAlertEnabled ||
                    notifPrefs.approvalEnabled ||
                    notifPrefs.parcelEnabled
                backgroundPollPort.syncSchedule(
                    strategy = prefs.syncRefreshStrategy,
                    backgroundSyncEnabled = prefs.backgroundSyncEnabled,
                    anyPollEnabled = anyPollEnabled,
                    intervalMinutes = notifPrefs.backgroundPollIntervalMinutes,
                    wifiOnly = notifPrefs.backgroundPollWifiOnly,
                )
            }
            val systemDark = isSystemInDarkTheme()
            val dark = when (prefs.darkMode) {
                DarkMode.SYSTEM -> systemDark
                DarkMode.LIGHT -> false
                DarkMode.DARK -> true
            }
            LaunchedEffect(prefs.screenPrivacyEnabled) {
                if (prefs.screenPrivacyEnabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
            DisposableEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = if (dark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    },
                    navigationBarStyle = if (dark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    },
                )
                onDispose { }
            }
            JaptPocketTheme(
                darkMode = prefs.darkMode,
                preset = prefs.themePreset,
                variant = prefs.schemeVariant,
                accentEnabled = prefs.accentEnabled,
                visualStyle = prefs.visualStyle,
                glassMaterialMode = prefs.glassMaterialMode,
                reduceTransparency = prefs.reduceTransparency,
            ) {
                AppNavHost(
                    startTab = prefs.startTab,
                    navBarStyle = prefs.navBarStyle,
                    pendingNotificationRoute = targetRoute,
                    onConsumeNotificationRoute = { pendingNotificationRoute.value = null },
                )
            }
        }
    }

    private fun captureDeepLinkRoute(intent: Intent?) {
        val route = intent?.getStringExtra(NotificationRoute.EXTRA_TARGET_ROUTE)?.trim()
        if (!route.isNullOrEmpty()) {
            pendingNotificationRoute.value = route
            intent.removeExtra(NotificationRoute.EXTRA_TARGET_ROUTE)
        }
    }

    private fun requestNotificationPermissionOnceAsync() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        lifecycleScope.launch {
            // 不抢首帧，也不再为读一个布尔值而同步加载整份小组件快照 XML。
            delay(NOTIFICATION_PROMPT_DELAY_MS)
            val shouldAsk = withContext(Dispatchers.IO) {
                val prefs = getSharedPreferences(NOTIFICATION_STATE_PREFS, MODE_PRIVATE)
                // 兼容旧版：标记原先混在小组件快照 XML 中，迁移时只读一次（IO），避免升级后重复弹窗。
                val askedBefore = prefs.getBoolean(KEY_NOTIFICATION_PROMPTED, false) ||
                    getSharedPreferences(LEGACY_WIDGET_PREFS, MODE_PRIVATE)
                        .getBoolean(KEY_NOTIFICATION_PROMPTED, false)
                if (askedBefore) {
                    if (!prefs.getBoolean(KEY_NOTIFICATION_PROMPTED, false)) {
                        prefs.edit().putBoolean(KEY_NOTIFICATION_PROMPTED, true).apply()
                    }
                    false
                } else {
                    prefs.edit().putBoolean(KEY_NOTIFICATION_PROMPTED, true).apply()
                    true
                }
            }
            if (shouldAsk) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun prewarmCampusCodeSessionAsync() {
        lifecycleScope.launch {
            delay(CAMPUS_CODE_PREWARM_DELAY_MS)
            campusCodeRepository.prewarmSessionIfConnected()
        }
    }

    private companion object {
        const val KEY_NOTIFICATION_PROMPTED = "notification_permission_requested_v1"
        const val NOTIFICATION_STATE_PREFS = "japt_notification_state"
        const val LEGACY_WIDGET_PREFS = "japt_widget_snapshots"
        const val NOTIFICATION_PROMPT_DELAY_MS = 700L
        const val CAMPUS_CODE_PREWARM_DELAY_MS = 2_500L
    }
}
