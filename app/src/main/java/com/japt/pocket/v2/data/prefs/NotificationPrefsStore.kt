package com.japt.pocket.v2.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.time.LocalTime
import javax.inject.Inject
import javax.inject.Singleton

/** 通知分类通道与开关类别。 */
enum class NotificationCategory(
    val channelId: String,
    val labelZh: String,
    val summaryZh: String,
) {
    CLASS("class_reminder_v1", "上课提醒", "课前 10 分钟提醒教室与课本"),
    EXAM("exam_reminder_v1", "考试提醒", "近期期末与重要考试倒计时提醒"),
    PARCEL("parcel_reminder_v1", "快递提醒", "待取包裹与取件码变更提醒"),
    APPROVAL("approval_reminder_v1", "教务与审批", "请假审批进度、办事待办与教务消息"),
    CHAT("chat_reminder_v1", "校园聊天", "校园聊天室新消息提醒"),
    CAMPUS_ALERT("campus_alert_v1", "水电与校园公告", "宿舍低电量预警与重要校内通知"),
    PROMO("promo_notice_v1", "活动与非必要提醒", "校园活动、非紧急资讯推送（默认关闭）"),
}

data class NotificationPrefs(
    val classEnabled: Boolean = true,
    val examEnabled: Boolean = true,
    val parcelEnabled: Boolean = true,
    val approvalEnabled: Boolean = true,
    val chatEnabled: Boolean = true,
    val campusAlertEnabled: Boolean = true,
    val promoEnabled: Boolean = false,
    val quietHoursEnabled: Boolean = false,
    /** 免打扰开始时间（距 00:00 的分钟数，默认 23:00 = 1380）。 */
    val quietStartMinutes: Int = 23 * 60,
    /** 免打扰结束时间（距 00:00 的分钟数，默认 07:00 = 420）。 */
    val quietEndMinutes: Int = 7 * 60,
    /** 宿舍低电量预警阈值（度，默认 20 度；低于 10 度自动升级为紧急预警）。 */
    val lowElectricityThresholdKwh: Int = 20,
    /** 后台主动巡检周期（分钟，支持 30 / 60 / 120，默认 60 分钟更省电）。 */
    val backgroundPollIntervalMinutes: Int = DEFAULT_BG_POLL_INTERVAL_MINUTES,
    /** 是否仅在 Wi-Fi 下执行后台静默巡检（默认开启，减少移动流量与蜂窝唤醒耗电）。 */
    val backgroundPollWifiOnly: Boolean = true,
    /** 状态栏胶囊与实时活动总开关（适配小米超级岛 / vivo 原子岛 / OPPO 流体云 / 荣耀灵动胶囊 / Android 16 实时胶囊）。 */
    val capsuleEnabled: Boolean = true,
    val capsuleClassEnabled: Boolean = true,
    val capsuleExamEnabled: Boolean = true,
    val capsuleParcelEnabled: Boolean = true,
    /** 消息聚合中心被用户置顶的重要条目稳定 ID。 */
    val pinnedItemIds: Set<String> = emptySet(),
) {
    fun isEnabled(category: NotificationCategory): Boolean = when (category) {
        NotificationCategory.CLASS -> classEnabled
        NotificationCategory.EXAM -> examEnabled
        NotificationCategory.PARCEL -> parcelEnabled
        NotificationCategory.APPROVAL -> approvalEnabled
        NotificationCategory.CHAT -> chatEnabled
        NotificationCategory.CAMPUS_ALERT -> campusAlertEnabled
        NotificationCategory.PROMO -> promoEnabled
    }

    companion object {
        const val DEFAULT_BG_POLL_INTERVAL_MINUTES = 60
        val SUPPORTED_BG_POLL_INTERVALS = listOf(30, 60, 120)

        fun normalizePollIntervalMinutes(minutes: Int): Int =
            if (minutes in SUPPORTED_BG_POLL_INTERVALS) minutes else DEFAULT_BG_POLL_INTERVAL_MINUTES
    }
}

/** 纯业务免打扰与投递判断，支持跨午夜时段（如 23:00–07:00）与同日时段（如 12:30–14:00）。 */
object NotificationQuietPolicy {
    private const val MINUTES_PER_DAY = 24 * 60

    fun normalizeMinutes(minutes: Int): Int = ((minutes % MINUTES_PER_DAY) + MINUTES_PER_DAY) % MINUTES_PER_DAY

    fun formatMinutes(minutes: Int): String {
        val m = normalizeMinutes(minutes)
        return "%02d:%02d".format(m / 60, m % 60)
    }

    fun isQuietAt(
        nowMinutes: Int,
        enabled: Boolean,
        startMinutes: Int,
        endMinutes: Int,
    ): Boolean {
        if (!enabled) return false
        val now = normalizeMinutes(nowMinutes)
        val start = normalizeMinutes(startMinutes)
        val end = normalizeMinutes(endMinutes)
        if (start == end) return false
        return if (start < end) {
            now in start until end
        } else {
            now >= start || now < end
        }
    }

    fun shouldDeliver(
        prefs: NotificationPrefs,
        category: NotificationCategory,
        now: LocalTime,
    ): Boolean {
        if (!prefs.isEnabled(category)) return false
        val nowMinutes = now.hour * 60 + now.minute
        return !isQuietAt(
            nowMinutes = nowMinutes,
            enabled = prefs.quietHoursEnabled,
            startMinutes = prefs.quietStartMinutes,
            endMinutes = prefs.quietEndMinutes,
        )
    }
}

private val Context.notificationPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "notification_prefs_v1",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * 同步镜像一份轻量开关给 BroadcastReceiver（如 ClassReminderReceiver）在 <1ms 内同步读取，
 * 避免在广播接收器里阻塞主线程读取 DataStore。
 */
object NotificationPolicyMirror {
    private const val PREFS_NAME = "japt_notification_policy"
    private const val KEY_CLASS = "class_enabled"
    private const val KEY_EXAM = "exam_enabled"
    private const val KEY_PARCEL = "parcel_enabled"
    private const val KEY_LOW_ELEC = "low_elec_threshold"
    private const val KEY_QUIET_ENABLED = "quiet_enabled"
    private const val KEY_QUIET_START = "quiet_start"
    private const val KEY_QUIET_END = "quiet_end"
    private const val KEY_CAPSULE_ENABLED = "capsule_enabled"
    private const val KEY_CAPSULE_CLASS = "capsule_class_enabled"
    private const val KEY_CAPSULE_EXAM = "capsule_exam_enabled"
    private const val KEY_CAPSULE_PARCEL = "capsule_parcel_enabled"

    fun sync(context: Context, prefs: NotificationPrefs) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CLASS, prefs.classEnabled)
            .putBoolean(KEY_EXAM, prefs.examEnabled)
            .putBoolean(KEY_PARCEL, prefs.parcelEnabled)
            .putInt(KEY_LOW_ELEC, prefs.lowElectricityThresholdKwh)
            .putBoolean(KEY_QUIET_ENABLED, prefs.quietHoursEnabled)
            .putInt(KEY_QUIET_START, prefs.quietStartMinutes)
            .putInt(KEY_QUIET_END, prefs.quietEndMinutes)
            .putBoolean(KEY_CAPSULE_ENABLED, prefs.capsuleEnabled)
            .putBoolean(KEY_CAPSULE_CLASS, prefs.capsuleClassEnabled)
            .putBoolean(KEY_CAPSULE_EXAM, prefs.capsuleExamEnabled)
            .putBoolean(KEY_CAPSULE_PARCEL, prefs.capsuleParcelEnabled)
            .apply()
    }

    fun shouldDeliverParcelReminder(context: Context, now: LocalTime): Boolean {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!sp.getBoolean(KEY_PARCEL, true)) return false
        val quietEnabled = sp.getBoolean(KEY_QUIET_ENABLED, false)
        val start = sp.getInt(KEY_QUIET_START, 23 * 60)
        val end = sp.getInt(KEY_QUIET_END, 7 * 60)
        return !NotificationQuietPolicy.isQuietAt(
            nowMinutes = now.hour * 60 + now.minute,
            enabled = quietEnabled,
            startMinutes = start,
            endMinutes = end,
        )
    }

    fun isCapsuleEnabledFor(context: Context, scenarioKey: String): Boolean {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!sp.getBoolean(KEY_CAPSULE_ENABLED, true)) return false
        return when (scenarioKey) {
            "class" -> sp.getBoolean(KEY_CAPSULE_CLASS, true)
            "exam" -> sp.getBoolean(KEY_CAPSULE_EXAM, true)
            "parcel" -> sp.getBoolean(KEY_CAPSULE_PARCEL, true)
            else -> false
        }
    }

    fun shouldDeliverClassReminder(context: Context, now: LocalTime): Boolean {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!sp.getBoolean(KEY_CLASS, true)) return false
        val quietEnabled = sp.getBoolean(KEY_QUIET_ENABLED, false)
        val start = sp.getInt(KEY_QUIET_START, 23 * 60)
        val end = sp.getInt(KEY_QUIET_END, 7 * 60)
        return !NotificationQuietPolicy.isQuietAt(
            nowMinutes = now.hour * 60 + now.minute,
            enabled = quietEnabled,
            startMinutes = start,
            endMinutes = end,
        )
    }

    /** 考试开考前 60 分钟闹钟（bypassQuietHours=true）无视免打扰以防误考；其余考前提醒遵守免打扰。 */
    fun shouldDeliverExamReminder(
        context: Context,
        now: LocalTime,
        bypassQuietHours: Boolean,
    ): Boolean {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!sp.getBoolean(KEY_EXAM, true)) return false
        if (bypassQuietHours) return true
        val quietEnabled = sp.getBoolean(KEY_QUIET_ENABLED, false)
        val start = sp.getInt(KEY_QUIET_START, 23 * 60)
        val end = sp.getInt(KEY_QUIET_END, 7 * 60)
        return !NotificationQuietPolicy.isQuietAt(
            nowMinutes = now.hour * 60 + now.minute,
            enabled = quietEnabled,
            startMinutes = start,
            endMinutes = end,
        )
    }
}

@Singleton
class NotificationPrefsStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val store = context.notificationPrefsDataStore

    val flow: Flow<NotificationPrefs> = store.data
        .catch { emit(emptyPreferences()) }
        .map { p ->
            NotificationPrefs(
                classEnabled = p[KEY_CLASS] ?: true,
                examEnabled = p[KEY_EXAM] ?: true,
                parcelEnabled = p[KEY_PARCEL] ?: true,
                approvalEnabled = p[KEY_APPROVAL] ?: true,
                chatEnabled = p[KEY_CHAT] ?: true,
                campusAlertEnabled = p[KEY_CAMPUS_ALERT] ?: true,
                promoEnabled = p[KEY_PROMO] ?: false,
                quietHoursEnabled = p[KEY_QUIET_ENABLED] ?: false,
                quietStartMinutes = NotificationQuietPolicy.normalizeMinutes(p[KEY_QUIET_START] ?: 23 * 60),
                quietEndMinutes = NotificationQuietPolicy.normalizeMinutes(p[KEY_QUIET_END] ?: 7 * 60),
                lowElectricityThresholdKwh = (p[KEY_LOW_ELEC_THRESHOLD] ?: 20).coerceIn(5, 50),
                backgroundPollIntervalMinutes = NotificationPrefs.normalizePollIntervalMinutes(
                    p[KEY_BG_POLL_INTERVAL] ?: NotificationPrefs.DEFAULT_BG_POLL_INTERVAL_MINUTES,
                ),
                backgroundPollWifiOnly = p[KEY_BG_POLL_WIFI_ONLY] ?: true,
                capsuleEnabled = p[KEY_CAPSULE_ENABLED] ?: true,
                capsuleClassEnabled = p[KEY_CAPSULE_CLASS] ?: true,
                capsuleExamEnabled = p[KEY_CAPSULE_EXAM] ?: true,
                capsuleParcelEnabled = p[KEY_CAPSULE_PARCEL] ?: true,
                pinnedItemIds = p[KEY_PINNED_IDS] ?: emptySet(),
            )
        }

    suspend fun setCategoryEnabled(category: NotificationCategory, enabled: Boolean) {
        val updated = store.edit { p ->
            p[keyFor(category)] = enabled
        }
        NotificationPolicyMirror.sync(context, mapPrefs(updated))
    }

    suspend fun setQuietHours(enabled: Boolean, startMinutes: Int? = null, endMinutes: Int? = null) {
        val updated = store.edit { p ->
            p[KEY_QUIET_ENABLED] = enabled
            if (startMinutes != null) p[KEY_QUIET_START] = NotificationQuietPolicy.normalizeMinutes(startMinutes)
            if (endMinutes != null) p[KEY_QUIET_END] = NotificationQuietPolicy.normalizeMinutes(endMinutes)
        }
        NotificationPolicyMirror.sync(context, mapPrefs(updated))
    }

    suspend fun setLowElectricityThreshold(kwh: Int) {
        val clamped = kwh.coerceIn(5, 50)
        val updated = store.edit { p ->
            p[KEY_LOW_ELEC_THRESHOLD] = clamped
        }
        NotificationPolicyMirror.sync(context, mapPrefs(updated))
    }

    suspend fun setBackgroundPollConfig(intervalMinutes: Int? = null, wifiOnly: Boolean? = null) {
        val updated = store.edit { p ->
            if (intervalMinutes != null) {
                p[KEY_BG_POLL_INTERVAL] = NotificationPrefs.normalizePollIntervalMinutes(intervalMinutes)
            }
            if (wifiOnly != null) {
                p[KEY_BG_POLL_WIFI_ONLY] = wifiOnly
            }
        }
        NotificationPolicyMirror.sync(context, mapPrefs(updated))
    }

    suspend fun setCapsuleConfig(
        enabled: Boolean? = null,
        classEnabled: Boolean? = null,
        examEnabled: Boolean? = null,
        parcelEnabled: Boolean? = null,
    ) {
        val updated = store.edit { p ->
            if (enabled != null) p[KEY_CAPSULE_ENABLED] = enabled
            if (classEnabled != null) p[KEY_CAPSULE_CLASS] = classEnabled
            if (examEnabled != null) p[KEY_CAPSULE_EXAM] = examEnabled
            if (parcelEnabled != null) p[KEY_CAPSULE_PARCEL] = parcelEnabled
        }
        NotificationPolicyMirror.sync(context, mapPrefs(updated))
    }

    suspend fun togglePinned(itemId: String) {
        val clean = itemId.trim()
        if (clean.isEmpty()) return
        store.edit { p ->
            val current = p[KEY_PINNED_IDS] ?: emptySet()
            val next = if (clean in current) current - clean else (current + clean).take(80).toSet()
            p[KEY_PINNED_IDS] = next
        }
    }

    suspend fun replaceAll(prefs: NotificationPrefs) {
        val updated = store.edit { p ->
            p[KEY_CLASS] = prefs.classEnabled
            p[KEY_EXAM] = prefs.examEnabled
            p[KEY_PARCEL] = prefs.parcelEnabled
            p[KEY_APPROVAL] = prefs.approvalEnabled
            p[KEY_CHAT] = prefs.chatEnabled
            p[KEY_CAMPUS_ALERT] = prefs.campusAlertEnabled
            p[KEY_PROMO] = prefs.promoEnabled
            p[KEY_QUIET_ENABLED] = prefs.quietHoursEnabled
            p[KEY_QUIET_START] = NotificationQuietPolicy.normalizeMinutes(prefs.quietStartMinutes)
            p[KEY_QUIET_END] = NotificationQuietPolicy.normalizeMinutes(prefs.quietEndMinutes)
            p[KEY_LOW_ELEC_THRESHOLD] = prefs.lowElectricityThresholdKwh.coerceIn(5, 50)
            p[KEY_BG_POLL_INTERVAL] = NotificationPrefs.normalizePollIntervalMinutes(prefs.backgroundPollIntervalMinutes)
            p[KEY_BG_POLL_WIFI_ONLY] = prefs.backgroundPollWifiOnly
            p[KEY_CAPSULE_ENABLED] = prefs.capsuleEnabled
            p[KEY_CAPSULE_CLASS] = prefs.capsuleClassEnabled
            p[KEY_CAPSULE_EXAM] = prefs.capsuleExamEnabled
            p[KEY_CAPSULE_PARCEL] = prefs.capsuleParcelEnabled
            p[KEY_PINNED_IDS] = prefs.pinnedItemIds.take(80).toSet()
        }
        NotificationPolicyMirror.sync(context, mapPrefs(updated))
    }

    private fun mapPrefs(p: Preferences): NotificationPrefs = NotificationPrefs(
        classEnabled = p[KEY_CLASS] ?: true,
        examEnabled = p[KEY_EXAM] ?: true,
        parcelEnabled = p[KEY_PARCEL] ?: true,
        approvalEnabled = p[KEY_APPROVAL] ?: true,
        chatEnabled = p[KEY_CHAT] ?: true,
        campusAlertEnabled = p[KEY_CAMPUS_ALERT] ?: true,
        promoEnabled = p[KEY_PROMO] ?: false,
        quietHoursEnabled = p[KEY_QUIET_ENABLED] ?: false,
        quietStartMinutes = NotificationQuietPolicy.normalizeMinutes(p[KEY_QUIET_START] ?: 23 * 60),
        quietEndMinutes = NotificationQuietPolicy.normalizeMinutes(p[KEY_QUIET_END] ?: 7 * 60),
        lowElectricityThresholdKwh = (p[KEY_LOW_ELEC_THRESHOLD] ?: 20).coerceIn(5, 50),
        backgroundPollIntervalMinutes = NotificationPrefs.normalizePollIntervalMinutes(
            p[KEY_BG_POLL_INTERVAL] ?: NotificationPrefs.DEFAULT_BG_POLL_INTERVAL_MINUTES,
        ),
        backgroundPollWifiOnly = p[KEY_BG_POLL_WIFI_ONLY] ?: true,
        capsuleEnabled = p[KEY_CAPSULE_ENABLED] ?: true,
        capsuleClassEnabled = p[KEY_CAPSULE_CLASS] ?: true,
        capsuleExamEnabled = p[KEY_CAPSULE_EXAM] ?: true,
        capsuleParcelEnabled = p[KEY_CAPSULE_PARCEL] ?: true,
        pinnedItemIds = p[KEY_PINNED_IDS] ?: emptySet(),
    )

    private fun keyFor(category: NotificationCategory) = when (category) {
        NotificationCategory.CLASS -> KEY_CLASS
        NotificationCategory.EXAM -> KEY_EXAM
        NotificationCategory.PARCEL -> KEY_PARCEL
        NotificationCategory.APPROVAL -> KEY_APPROVAL
        NotificationCategory.CHAT -> KEY_CHAT
        NotificationCategory.CAMPUS_ALERT -> KEY_CAMPUS_ALERT
        NotificationCategory.PROMO -> KEY_PROMO
    }

    private companion object {
        val KEY_CLASS = booleanPreferencesKey("cat_class")
        val KEY_EXAM = booleanPreferencesKey("cat_exam")
        val KEY_PARCEL = booleanPreferencesKey("cat_parcel")
        val KEY_APPROVAL = booleanPreferencesKey("cat_approval")
        val KEY_CHAT = booleanPreferencesKey("cat_chat")
        val KEY_CAMPUS_ALERT = booleanPreferencesKey("cat_campus_alert")
        val KEY_PROMO = booleanPreferencesKey("cat_promo")
        val KEY_QUIET_ENABLED = booleanPreferencesKey("quiet_hours_enabled")
        val KEY_QUIET_START = intPreferencesKey("quiet_start_minutes")
        val KEY_QUIET_END = intPreferencesKey("quiet_end_minutes")
        val KEY_LOW_ELEC_THRESHOLD = intPreferencesKey("low_electricity_threshold_kwh")
        val KEY_BG_POLL_INTERVAL = intPreferencesKey("bg_poll_interval_minutes")
        val KEY_BG_POLL_WIFI_ONLY = booleanPreferencesKey("bg_poll_wifi_only")
        val KEY_CAPSULE_ENABLED = booleanPreferencesKey("capsule_enabled")
        val KEY_CAPSULE_CLASS = booleanPreferencesKey("capsule_class_enabled")
        val KEY_CAPSULE_EXAM = booleanPreferencesKey("capsule_exam_enabled")
        val KEY_CAPSULE_PARCEL = booleanPreferencesKey("capsule_parcel_enabled")
        val KEY_PINNED_IDS = stringSetPreferencesKey("pinned_item_ids")
    }
}
