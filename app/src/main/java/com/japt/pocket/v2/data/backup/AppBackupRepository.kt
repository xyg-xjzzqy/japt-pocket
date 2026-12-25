package com.japt.pocket.v2.data.backup

import com.japt.pocket.v2.core.designsystem.DarkMode
import com.japt.pocket.v2.core.designsystem.SchemeVariant
import com.japt.pocket.v2.core.designsystem.ThemePreset
import com.japt.pocket.v2.core.designsystem.VisualStyle
import com.japt.pocket.v2.core.json.AppJson
import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.countdown.CountdownRepository
import com.japt.pocket.v2.data.countdown.CountdownSnapshot
import com.japt.pocket.v2.data.prefs.NavBarStyle
import com.japt.pocket.v2.data.prefs.NotificationPrefs
import com.japt.pocket.v2.data.prefs.NotificationPrefsStore
import com.japt.pocket.v2.data.prefs.StartTabPref
import com.japt.pocket.v2.data.prefs.SyncRefreshStrategy
import com.japt.pocket.v2.data.prefs.UiPrefs
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.data.schedule.ScheduleRepository
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.domain.schedule.TimeTable
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class BackupUiSettings(
    val themePreset: String = ThemePreset.BLUE.name,
    val schemeVariant: String = SchemeVariant.TONAL_SPOT.name,
    val darkMode: String = DarkMode.LIGHT.name,
    val startTab: String = StartTabPref.HOME.name,
    val navBarStyle: String = NavBarStyle.CLASSIC.name,
    val visualStyle: String = VisualStyle.MIUIX.name,
    val accentEnabled: Boolean = false,
    val showWeekend: Boolean = true,
    val screenPrivacyEnabled: Boolean = false,
    val parcelModuleEnabled: Boolean = true,
    val campusCardModuleEnabled: Boolean = true,
    val syncRefreshStrategy: String = SyncRefreshStrategy.AUTO_SMART.name,
    val backgroundSyncEnabled: Boolean = true,
    val homeLayoutOrder: String? = null,
    val homeLayoutHidden: String? = null,
    val homeQuickActionIds: String? = null,
)

@Serializable
data class BackupNotificationSettings(
    val classEnabled: Boolean = true,
    val examEnabled: Boolean = true,
    val parcelEnabled: Boolean = true,
    val approvalEnabled: Boolean = true,
    val chatEnabled: Boolean = true,
    val campusAlertEnabled: Boolean = true,
    val promoEnabled: Boolean = false,
    val quietHoursEnabled: Boolean = false,
    val quietStartMinutes: Int = 23 * 60,
    val quietEndMinutes: Int = 7 * 60,
    val lowElectricityThresholdKwh: Int = 20,
    val backgroundPollIntervalMinutes: Int = NotificationPrefs.DEFAULT_BG_POLL_INTERVAL_MINUTES,
    val backgroundPollWifiOnly: Boolean = true,
    val pinnedItemIds: List<String> = emptyList(),
)

/**
 * 关键数据离线备份快照（v1）。
 * 严格不含密码、TGT、Cookie、聊天 Token 等任何认证凭据，仅导出课表、考试倒计时与偏好设置。
 */
@Serializable
data class AppBackupPayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtMillis: Long = System.currentTimeMillis(),
    val semesters: List<Semester> = emptyList(),
    val timeTables: List<TimeTable> = emptyList(),
    val courses: List<Course> = emptyList(),
    val countdowns: CountdownSnapshot = CountdownSnapshot(),
    val uiSettings: BackupUiSettings = BackupUiSettings(),
    val notificationSettings: BackupNotificationSettings = BackupNotificationSettings(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

data class AppBackupExport(
    val fileName: String,
    val jsonContent: String,
    val semesterCount: Int,
    val courseCount: Int,
    val countdownCount: Int,
)

data class AppBackupImportResult(
    val semesterCount: Int,
    val courseCount: Int,
    val countdownCount: Int,
)

/** 纯编码/校验逻辑，便于单测验证往返一致性与大小/版本边界。 */
object AppBackupCodec {
    const val MAX_BACKUP_BYTES = 4 * 1024 * 1024
    private val json = AppJson.LenientWithDefaults

    fun encode(payload: AppBackupPayload): String = json.encodeToString(payload)

    fun decode(raw: String): AppBackupPayload {
        if (raw.isBlank()) error("备份文件为空")
        if (raw.toByteArray(Charsets.UTF_8).size > MAX_BACKUP_BYTES) {
            error("备份文件超过 4 MB 上限")
        }
        val parsed = runCatching {
            json.decodeFromString(AppBackupPayload.serializer(), raw)
        }.getOrElse {
            error("备份文件格式无法识别，请确认选择的是吉通导出的 JSON 备份")
        }
        if (parsed.schemaVersion !in 1..AppBackupPayload.CURRENT_SCHEMA_VERSION) {
            error("不支持的备份版本（v${parsed.schemaVersion}），请先升级应用后再导入")
        }
        return parsed
    }

    fun fromUiPrefs(prefs: UiPrefs): BackupUiSettings = BackupUiSettings(
        themePreset = prefs.themePreset.name,
        schemeVariant = prefs.schemeVariant.name,
        darkMode = prefs.darkMode.name,
        startTab = prefs.startTab.name,
        navBarStyle = prefs.navBarStyle.name,
        visualStyle = prefs.visualStyle.name,
        accentEnabled = prefs.accentEnabled,
        showWeekend = prefs.showWeekend,
        screenPrivacyEnabled = prefs.screenPrivacyEnabled,
        parcelModuleEnabled = prefs.parcelModuleEnabled,
        campusCardModuleEnabled = prefs.campusCardModuleEnabled,
        syncRefreshStrategy = prefs.syncRefreshStrategy.name,
        backgroundSyncEnabled = prefs.backgroundSyncEnabled,
        homeLayoutOrder = prefs.homeLayoutOrder,
        homeLayoutHidden = prefs.homeLayoutHidden,
        homeQuickActionIds = prefs.homeQuickActionIds,
    )

    fun fromNotificationPrefs(prefs: NotificationPrefs): BackupNotificationSettings = BackupNotificationSettings(
        classEnabled = prefs.classEnabled,
        examEnabled = prefs.examEnabled,
        parcelEnabled = prefs.parcelEnabled,
        approvalEnabled = prefs.approvalEnabled,
        chatEnabled = prefs.chatEnabled,
        campusAlertEnabled = prefs.campusAlertEnabled,
        promoEnabled = prefs.promoEnabled,
        quietHoursEnabled = prefs.quietHoursEnabled,
        quietStartMinutes = prefs.quietStartMinutes,
        quietEndMinutes = prefs.quietEndMinutes,
        lowElectricityThresholdKwh = prefs.lowElectricityThresholdKwh,
        backgroundPollIntervalMinutes = prefs.backgroundPollIntervalMinutes,
        backgroundPollWifiOnly = prefs.backgroundPollWifiOnly,
        pinnedItemIds = prefs.pinnedItemIds.sorted(),
    )

    fun toNotificationPrefs(src: BackupNotificationSettings): NotificationPrefs = NotificationPrefs(
        classEnabled = src.classEnabled,
        examEnabled = src.examEnabled,
        parcelEnabled = src.parcelEnabled,
        approvalEnabled = src.approvalEnabled,
        chatEnabled = src.chatEnabled,
        campusAlertEnabled = src.campusAlertEnabled,
        promoEnabled = src.promoEnabled,
        quietHoursEnabled = src.quietHoursEnabled,
        quietStartMinutes = src.quietStartMinutes,
        quietEndMinutes = src.quietEndMinutes,
        lowElectricityThresholdKwh = src.lowElectricityThresholdKwh.coerceIn(5, 50),
        backgroundPollIntervalMinutes = NotificationPrefs.normalizePollIntervalMinutes(src.backgroundPollIntervalMinutes),
        backgroundPollWifiOnly = src.backgroundPollWifiOnly,
        pinnedItemIds = src.pinnedItemIds.toSet(),
    )
}

@Singleton
class AppBackupRepository @Inject constructor(
    private val scheduleRepository: ScheduleRepository,
    private val countdownRepository: CountdownRepository,
    private val uiPrefsStore: UiPrefsStore,
    private val notificationPrefsStore: NotificationPrefsStore,
) {
    suspend fun exportBackup(): AppBackupExport {
        val schedule = scheduleRepository.exportBackupData()
        val countdowns = countdownRepository.currentSnapshot()
        val uiPrefs = uiPrefsStore.flow.first()
        val notifPrefs = notificationPrefsStore.flow.first()
        val now = System.currentTimeMillis()
        val payload = AppBackupPayload(
            schemaVersion = AppBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAtMillis = now,
            semesters = schedule.semesters,
            timeTables = schedule.timeTables,
            courses = schedule.courses,
            countdowns = countdowns,
            uiSettings = AppBackupCodec.fromUiPrefs(uiPrefs),
            notificationSettings = AppBackupCodec.fromNotificationPrefs(notifPrefs),
        )
        val stamp = CampusTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))
        return AppBackupExport(
            fileName = "japt-backup-$stamp.json",
            jsonContent = AppBackupCodec.encode(payload),
            semesterCount = payload.semesters.size,
            courseCount = payload.courses.size,
            countdownCount = payload.countdowns.items.size,
        )
    }

    suspend fun importBackup(rawJson: String): AppBackupImportResult {
        val payload = AppBackupCodec.decode(rawJson)
        val restoredCourses = scheduleRepository.restoreBackupData(
            semesters = payload.semesters,
            timeTables = payload.timeTables,
            courses = payload.courses,
        )
        countdownRepository.replaceSnapshot(payload.countdowns)
        applyUiSettings(payload.uiSettings)
        notificationPrefsStore.replaceAll(AppBackupCodec.toNotificationPrefs(payload.notificationSettings))
        return AppBackupImportResult(
            semesterCount = payload.semesters.size,
            courseCount = restoredCourses,
            countdownCount = payload.countdowns.items.size,
        )
    }

    private suspend fun applyUiSettings(s: BackupUiSettings) {
        runCatching { ThemePreset.valueOf(s.themePreset) }.getOrNull()?.let { uiPrefsStore.setThemePreset(it) }
        runCatching { SchemeVariant.valueOf(s.schemeVariant) }.getOrNull()?.let { uiPrefsStore.setSchemeVariant(it) }
        runCatching { DarkMode.valueOf(s.darkMode) }.getOrNull()?.let { uiPrefsStore.setDarkMode(it) }
        runCatching { StartTabPref.valueOf(s.startTab) }.getOrNull()?.let { uiPrefsStore.setStartTab(it) }
        runCatching { VisualStyle.valueOf(s.visualStyle) }.getOrNull()?.let {
            uiPrefsStore.setVisualStyle(it, autoSwitchFloatingNav = false)
        }
        runCatching { NavBarStyle.valueOf(s.navBarStyle) }.getOrNull()?.let { uiPrefsStore.setNavBarStyle(it) }
        uiPrefsStore.setAccentEnabled(s.accentEnabled)
        uiPrefsStore.setShowWeekend(s.showWeekend)
        uiPrefsStore.setScreenPrivacyEnabled(s.screenPrivacyEnabled)
        uiPrefsStore.setParcelModuleEnabled(s.parcelModuleEnabled)
        uiPrefsStore.setCampusCardModuleEnabled(s.campusCardModuleEnabled)
        runCatching { SyncRefreshStrategy.valueOf(s.syncRefreshStrategy) }.getOrNull()?.let {
            uiPrefsStore.setSyncRefreshStrategy(it)
        }
        uiPrefsStore.setBackgroundSyncEnabled(s.backgroundSyncEnabled)
        if (s.homeLayoutOrder != null && s.homeLayoutHidden != null) {
            uiPrefsStore.setHomeLayoutConfig(s.homeLayoutOrder, s.homeLayoutHidden)
        }
        if (s.homeQuickActionIds != null) {
            uiPrefsStore.setHomeQuickActionIds(s.homeQuickActionIds)
        }
    }
}
