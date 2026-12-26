package com.japt.pocket.v2.data.notification

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.japt.pocket.v2.core.navigation.NotificationRoute
import com.japt.pocket.v2.data.prefs.NotificationCategory
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class SystemNotificationHealth(
    val notificationsEnabled: Boolean,
    val exactAlarmAllowed: Boolean,
    val ignoringBatteryOptimizations: Boolean,
    val manufacturerName: String,
    val oemKeepAliveSteps: List<String>,
    val capsuleVendor: CapsuleVendor = CapsuleVendor.ANDROID_NATIVE,
    val nativePromotedSupported: Boolean = false,
)

/**
 * 统一系统通知通道注册、直达通知投递与系统权限/厂商保活诊断。
 * 放在 data 层以便 widgets 与 feature 共用，避免跨层反向依赖。
 */
@Singleton
class CampusNotificationDispatcher @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun ensureAllChannels() {
        ensureAllChannels(context)
    }

    fun inspectHealth(): SystemNotificationHealth {
        val nm = context.getSystemService(NotificationManager::class.java)
        val runtimeGranted = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val notifEnabled = runtimeGranted && (nm?.areNotificationsEnabled() ?: true)
        val am = context.getSystemService(AlarmManager::class.java)
        val exactAlarm = if (Build.VERSION.SDK_INT >= 31 && am != null) {
            runCatching { am.canScheduleExactAlarms() }.getOrDefault(false)
        } else {
            true
        }
        val pm = context.getSystemService(PowerManager::class.java)
        val batteryIgnored = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        val brand = "${Build.MANUFACTURER.orEmpty()} ${Build.BRAND.orEmpty()}".trim()
        val vendor = StatusBarCapsuleProtocol.detectVendor(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty())
        val nativePromoted = Build.VERSION.SDK_INT >= 36 && runCatching {
            nm?.javaClass?.getMethod("canPostPromotedNotifications")?.invoke(nm) as? Boolean
        }.getOrNull() ?: (Build.VERSION.SDK_INT >= 36)
        return SystemNotificationHealth(
            notificationsEnabled = notifEnabled,
            exactAlarmAllowed = exactAlarm,
            ignoringBatteryOptimizations = batteryIgnored,
            manufacturerName = Build.MANUFACTURER.orEmpty().ifBlank { "Android" },
            oemKeepAliveSteps = oemGuidanceFor(brand),
            capsuleVendor = vendor,
            nativePromotedSupported = nativePromoted,
        )
    }

    fun openNotificationSettings(activityContext: Context): Boolean = runCatching {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, activityContext.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activityContext.startActivity(intent)
        true
    }.getOrDefault(false)

    fun openExactAlarmSettings(activityContext: Context): Boolean = runCatching {
        val intent = if (Build.VERSION.SDK_INT >= 31) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:${activityContext.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${activityContext.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        activityContext.startActivity(intent)
        true
    }.getOrDefault(false)

    fun openBatteryOptimizationSettings(activityContext: Context): Boolean = runCatching {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activityContext.startActivity(intent)
        true
    }.getOrElse {
        runCatching {
            activityContext.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:${activityContext.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
            true
        }.getOrDefault(false)
    }

    @Suppress("MissingPermission")
    fun sendDirectNotification(
        category: NotificationCategory,
        title: String,
        body: String,
        targetRoute: String,
        smallIconRes: Int = context.applicationInfo.icon,
        notificationId: Int = 80_000 + (category.ordinal + 1) * 101,
    ): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        ensureAllChannels(context)
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                setPackage(context.packageName)
            }
        launch.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(NotificationRoute.EXTRA_TARGET_ROUTE, targetRoute)
        }
        val pi = PendingIntent.getActivity(
            context,
            notificationId,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val iconId = smallIconRes.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info
        val notification = Notification.Builder(context, category.channelId)
            .setSmallIcon(iconId)
            .setColor(0xFF0071E3.toInt())
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setSubText("吉通 · ${category.labelZh}")
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        context.getSystemService(NotificationManager::class.java)?.notify(notificationId, notification)
        return true
    }

    /** 发送适配小米超级岛 / vivo 原子岛 / OPPO 流体云 / 荣耀灵动胶囊 / Android 16 实时活动的胶囊通知。 */
    @Suppress("MissingPermission")
    fun sendCapsuleNotification(
        category: NotificationCategory,
        spec: StatusBarCapsuleSpec,
        smallIconRes: Int = context.applicationInfo.icon,
        notificationId: Int = 70_100 + spec.scenario.ordinal,
    ): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        ensureAllChannels(context)
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                setPackage(context.packageName)
            }
        launch.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(NotificationRoute.EXTRA_TARGET_ROUTE, spec.targetRoute)
        }
        val pi = PendingIntent.getActivity(
            context,
            notificationId,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val iconId = smallIconRes.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info
        val builder = Notification.Builder(context, category.channelId)
            .setSmallIcon(iconId)
            .setContentTitle(spec.title)
            .setContentText(spec.subtitle)
            .setStyle(Notification.BigTextStyle().bigText(spec.subtitle))
            .setSubText("吉通 · ${spec.scenario.labelZh}")
            .setCategory(Notification.CATEGORY_STATUS)
            .setAutoCancel(!spec.ongoing)
            .setContentIntent(pi)
        StatusBarCapsuleProtocol.applyToBuilder(builder, spec)
        context.getSystemService(NotificationManager::class.java)?.notify(notificationId, builder.build())
        return true
    }

    fun cancelNotification(notificationId: Int) {
        context.getSystemService(NotificationManager::class.java)?.cancel(notificationId)
    }

    companion object {
        fun ensureAllChannels(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            NotificationCategory.entries.forEach { cat ->
                if (manager.getNotificationChannel(cat.channelId) != null) return@forEach
                val importance = when (cat) {
                    NotificationCategory.CLASS,
                    NotificationCategory.EXAM,
                    NotificationCategory.PARCEL,
                    -> NotificationManager.IMPORTANCE_HIGH
                    NotificationCategory.PROMO -> NotificationManager.IMPORTANCE_LOW
                    else -> NotificationManager.IMPORTANCE_DEFAULT
                }
                val channel = NotificationChannel(cat.channelId, cat.labelZh, importance).apply {
                    description = cat.summaryZh
                    enableVibration(importance >= NotificationManager.IMPORTANCE_DEFAULT)
                }
                manager.createNotificationChannel(channel)
            }
        }

        internal fun oemGuidanceFor(manufacturerRaw: String): List<String> {
            val m = manufacturerRaw.lowercase()
            return when {
                "xiaomi" in m || "redmi" in m || "poco" in m -> listOf(
                    "小米 / 澎湃 OS：应用设置 → 省电策略 → 选择「无限制」",
                    "权限管理 → 开启「自启动」与「锁屏显示 / 悬浮通知」",
                    "多任务卡片下拉锁定「吉通」，避免后台清理中断课前闹钟",
                )
                "huawei" in m || "honor" in m -> listOf(
                    "华为 / 荣耀：设置 → 应用 → 应用启动管理 → 关闭自动管理，开启允许自启动与后台活动",
                    "电池 → 更多电池设置 → 保持休眠时网络连接",
                )
                "oppo" in m || "realme" in m || "oneplus" in m -> listOf(
                    "OPPO / 一加 / 真我：应用管理 → 耗电管理 → 允许「完全后台行为」与「自启动」",
                    "在系统通知设置中将「上课提醒 / 考试提醒」设为横幅通知",
                )
                "vivo" in m || "iqoo" in m -> listOf(
                    "vivo / iQOO：i 管家 → 应用管理 → 权限管理 → 开启「自启动」",
                    "设置 → 电池 → 后台耗电管理 → 选择「允许后台高耗电」",
                )
                "samsung" in m -> listOf(
                    "三星 One UI：设置 → 电池 → 后台使用限制 → 将「吉通」加入「不受限制」列表",
                    "确认已开启「闹钟和提醒」精确闹钟权限",
                )
                else -> listOf(
                    "系统设置 → 电池优化 → 将「吉通」设为「不优化 / 无限制」",
                    "开启通知权限与「精确闹钟」权限，确保课前与考试提醒准时送达",
                )
            }
        }
    }
}
