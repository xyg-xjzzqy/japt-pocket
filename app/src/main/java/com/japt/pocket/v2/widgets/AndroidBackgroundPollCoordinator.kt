package com.japt.pocket.v2.widgets

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.japt.pocket.v2.R
import com.japt.pocket.v2.core.json.AppJson
import com.japt.pocket.v2.core.navigation.NotificationRoute
import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.countdown.CountdownCategory
import com.japt.pocket.v2.data.countdown.CountdownRepository
import com.japt.pocket.v2.data.electricity.ElectricityRepository
import com.japt.pocket.v2.data.message.MessageCenterRepository
import com.japt.pocket.v2.data.notification.ApprovalAffairSnapshot
import com.japt.pocket.v2.data.notification.ApprovalTodoSnapshot
import com.japt.pocket.v2.data.notification.BackgroundAlertDiffEngine
import com.japt.pocket.v2.data.notification.BackgroundAlertState
import com.japt.pocket.v2.data.notification.BackgroundPollInfo
import com.japt.pocket.v2.data.notification.BackgroundPollPort
import com.japt.pocket.v2.data.notification.BackgroundPollSummary
import com.japt.pocket.v2.data.notification.CampusNotificationDispatcher
import com.japt.pocket.v2.data.notification.CapsuleScenario
import com.japt.pocket.v2.data.notification.ExamReminderTarget
import com.japt.pocket.v2.data.notification.StatusBarCapsuleSpec
import com.japt.pocket.v2.data.notification.WaitingParcelSnapshot
import com.japt.pocket.v2.data.portal.AffairTab
import com.japt.pocket.v2.data.portal.PortalAffairRepository
import com.japt.pocket.v2.data.prefs.NetworkStatusChecker
import com.japt.pocket.v2.data.prefs.NotificationCategory
import com.japt.pocket.v2.data.prefs.NotificationPolicyMirror
import com.japt.pocket.v2.data.prefs.NotificationPrefs
import com.japt.pocket.v2.data.prefs.NotificationPrefsStore
import com.japt.pocket.v2.data.prefs.NotificationQuietPolicy
import com.japt.pocket.v2.data.prefs.SyncRefreshStrategy
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.data.widget.WidgetSnapshotStore
import com.japt.pocket.v2.domain.auth.AuthKind
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 原生 JobScheduler 后台定时巡检调度与差分推送协调器（零 WorkManager 体积负担，默认 60 分钟且仅 Wi-Fi）。
 */
@Singleton
class AndroidBackgroundPollCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val uiPrefsStore: UiPrefsStore,
    private val notificationPrefsStore: NotificationPrefsStore,
    private val networkStatusChecker: NetworkStatusChecker,
    private val authSession: AuthSessionController,
    private val electricityRepository: ElectricityRepository,
    private val messageCenterRepository: MessageCenterRepository,
    private val portalAffairRepository: PortalAffairRepository,
    private val countdownRepository: CountdownRepository,
    private val widgetSnapshotStore: WidgetSnapshotStore,
    private val notificationDispatcher: CampusNotificationDispatcher,
) : BackgroundPollPort {

    private val pollMutex = Mutex()
    private val stateLock = Any()
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = AppJson.LenientWithDefaults

    override fun syncSchedule(
        strategy: SyncRefreshStrategy,
        backgroundSyncEnabled: Boolean,
        anyPollEnabled: Boolean,
        intervalMinutes: Int,
        wifiOnly: Boolean,
    ) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        val shouldSchedule = backgroundSyncEnabled &&
            anyPollEnabled &&
            strategy != SyncRefreshStrategy.MANUAL_ONLY
        if (!shouldSchedule) {
            scheduler.cancel(JOB_ID)
            synchronized(stateLock) {
                prefs.edit().remove(KEY_SCHEDULED_CONFIG).apply()
            }
            return
        }
        val normalizedMinutes = NotificationPrefs.normalizePollIntervalMinutes(intervalMinutes)
        val requireUnmetered = wifiOnly || strategy == SyncRefreshStrategy.WIFI_ONLY_AUTO
        val configKey = "$normalizedMinutes|$requireUnmetered"
        val existing = scheduler.getPendingJob(JOB_ID)
        val lastConfig = synchronized(stateLock) { prefs.getString(KEY_SCHEDULED_CONFIG, null) }
        if (existing != null && lastConfig == configKey) {
            return
        }
        val networkRequest = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .apply {
                if (requireUnmetered) {
                    addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                }
            }
            .build()
        val intervalMs = normalizedMinutes * 60_000L
        val flexMs = (normalizedMinutes / 3).coerceIn(10, 30) * 60_000L
        val info = JobInfo.Builder(
            JOB_ID,
            ComponentName(context, CampusBackgroundPollService::class.java),
        )
            .setRequiredNetwork(networkRequest)
            .setPeriodic(intervalMs, flexMs)
            .setPersisted(true)
            .build()
        val ok = runCatching { scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS }.getOrDefault(false)
        if (ok) {
            synchronized(stateLock) {
                prefs.edit().putString(KEY_SCHEDULED_CONFIG, configKey).apply()
            }
        }
    }

    override fun inspectStatus(): BackgroundPollInfo {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val scheduled = scheduler?.getPendingJob(JOB_ID) != null
        return synchronized(stateLock) {
            BackgroundPollInfo(
                scheduled = scheduled,
                lastRunAtMillis = prefs.getLong(KEY_LAST_RUN_AT, 0L),
                lastSummary = prefs.getString(KEY_LAST_SUMMARY, "").orEmpty(),
            )
        }
    }

    override fun evaluateParcelSnapshotNow(waitingParcels: List<WaitingParcelSnapshot>) {
        // 同步、轻量差分：快递页或桌面小组件刷新出新取件码时立即触发一次提醒检查。
        val nowTime = CampusTime.now().toLocalTime()
        val canDeliver = NotificationPolicyMirror.shouldDeliverParcelReminder(context, nowTime)
        val decision = synchronized(stateLock) {
            val current = readAlertStateLocked()
            val evaluated = BackgroundAlertDiffEngine.evaluateParcelDiff(waitingParcels, current)
            saveAlertStateLocked(evaluated.nextState)
            evaluated
        }
        val notif = decision.notification ?: return
        if (!canDeliver) return
        dispatchParcelNotification(waitingParcels, notif.title, notif.body)
    }

    private fun dispatchParcelNotification(
        waitingParcels: List<WaitingParcelSnapshot>,
        title: String,
        body: String,
    ): Boolean {
        if (NotificationPolicyMirror.isCapsuleEnabledFor(context, CapsuleScenario.PARCEL.key)) {
            val firstCode = waitingParcels.firstOrNull { it.pickupCode.isNotBlank() }?.pickupCode.orEmpty()
            val pill = if (firstCode.isNotBlank() && firstCode.length <= 8) {
                firstCode
            } else {
                "${waitingParcels.size.coerceAtLeast(1)}件待取"
            }
            return notificationDispatcher.sendCapsuleNotification(
                category = NotificationCategory.PARCEL,
                spec = StatusBarCapsuleSpec(
                    scenario = CapsuleScenario.PARCEL,
                    capsuleText = pill,
                    badgeText = "${waitingParcels.size.coerceAtLeast(1)}件待取",
                    title = title,
                    subtitle = body,
                    targetRoute = NotificationRoute.PARCEL,
                    ongoing = false,
                    timeoutMs = 2 * 3600_000L,
                ),
                smallIconRes = R.drawable.ic_stat_class,
                notificationId = NOTIF_ID_PARCEL,
            )
        }
        return notificationDispatcher.sendDirectNotification(
            category = NotificationCategory.PARCEL,
            title = title,
            body = body,
            targetRoute = NotificationRoute.PARCEL,
            smallIconRes = R.drawable.ic_stat_class,
            notificationId = NOTIF_ID_PARCEL,
        )
    }

    override suspend fun runPollNow(manualTrigger: Boolean): BackgroundPollSummary = pollMutex.withLock {
        val uiPrefs = uiPrefsStore.flow.first()
        val notifPrefs = notificationPrefsStore.flow.first()
        val nowZoned = CampusTime.now()
        val nowTime = nowZoned.toLocalTime()
        val todayKey = nowZoned.toLocalDate().toString()

        // 每次巡检顺便校准一次本地考试精确闹钟，避免系统重启或手工修改后丢失。
        runCatching {
            val snap = countdownRepository.currentSnapshot()
            val examTargets = snap.items
                .filter { it.category == CountdownCategory.EXAM || it.category == CountdownCategory.CERT }
                .map { ExamReminderTarget(it.id, it.title, it.date, it.time, it.location) }
            ExamReminderScheduler(context).reschedule(examTargets)
        }

        if (!manualTrigger) {
            if (!networkStatusChecker.shouldAllowAutoRefresh(
                    uiPrefs.syncRefreshStrategy,
                    uiPrefs.backgroundSyncEnabled,
                )
            ) {
                return@withLock recordSummary(0, "按当前同步策略跳过联网巡检")
            }
            if (notifPrefs.backgroundPollWifiOnly && !networkStatusChecker.isWifiConnected()) {
                return@withLock recordSummary(0, "仅 Wi-Fi 巡检开启，当前移动网络已跳过")
            }
        }

        val inQuietHours = !manualTrigger && NotificationQuietPolicy.isQuietAt(
            nowMinutes = nowTime.hour * 60 + nowTime.minute,
            enabled = notifPrefs.quietHoursEnabled,
            startMinutes = notifPrefs.quietStartMinutes,
            endMinutes = notifPrefs.quietEndMinutes,
        )

        var sent = 0
        val checkedLabels = mutableListOf<String>()

        // 并发拉取宿舍电费与校园审批/待办（不同上游域），缩短后台 JobService 射频唤醒窗口。
        val checkElec = uiPrefs.campusCardModuleEnabled && notifPrefs.campusAlertEnabled
        val checkApproval = notifPrefs.approvalEnabled && authSession.isConnected(AuthKind.CAS)

        val (elecPair, approvalPair) = coroutineScope {
            val elecTask = if (checkElec) {
                async {
                    val existingElec = runCatching { electricityRepository.observeSnapshot().first() }.getOrNull()
                    if (existingElec?.config?.isConfigured != true) return@async null
                    val latestSnap = try {
                        electricityRepository.refresh()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        existingElec
                    }
                    latestSnap
                }
            } else {
                null
            }
            val approvalTask = if (checkApproval) {
                async {
                    val msgOutcome = try {
                        messageCenterRepository.refresh()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                    val affairs = try {
                        portalAffairRepository.refresh(AffairTab.APPLY)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                    msgOutcome to affairs
                }
            } else {
                null
            }
            elecTask?.await() to approvalTask?.await()
        }

        // 1. 宿舍低电量预警
        if (elecPair != null) {
            checkedLabels += "电费"
            val reading = elecPair.latest
            if (reading != null) {
                val decision = synchronized(stateLock) {
                    val st = readAlertStateLocked()
                    val d = BackgroundAlertDiffEngine.evaluateElectricityAlert(
                        remainingKwh = reading.remainingKwh,
                        roomName = reading.roomFullName,
                        thresholdKwh = notifPrefs.lowElectricityThresholdKwh,
                        todayKey = todayKey,
                        state = st,
                    )
                    saveAlertStateLocked(d.nextState)
                    d
                }
                decision.notification?.let { alert ->
                    if (!inQuietHours && notificationDispatcher.sendDirectNotification(
                            category = NotificationCategory.CAMPUS_ALERT,
                            title = alert.title,
                            body = alert.body,
                            targetRoute = NotificationRoute.ELECTRICITY,
                            smallIconRes = R.drawable.ic_stat_class,
                            notificationId = NOTIF_ID_ELECTRICITY,
                        )
                    ) {
                        sent++
                    }
                }
            }
        }

        // 2. 审批进度与校园待办变更
        if (approvalPair != null) {
            checkedLabels += "审批待办"
            val (msgOutcome, affairs) = approvalPair
            if (msgOutcome != null || affairs != null) {
                val todos = msgOutcome?.snapshot?.todos.orEmpty().map {
                    ApprovalTodoSnapshot(id = it.id, title = it.title)
                }
                val affairSnapshots = affairs.orEmpty().map {
                    ApprovalAffairSnapshot(id = it.id, title = it.title, status = it.status)
                }
                val decision = synchronized(stateLock) {
                    val st = readAlertStateLocked()
                    val d = BackgroundAlertDiffEngine.evaluateApprovalDiff(
                        todos = todos,
                        affairs = affairSnapshots,
                        state = st,
                    )
                    saveAlertStateLocked(d.nextState)
                    d
                }
                decision.notification?.let { alert ->
                    if (!inQuietHours && notificationDispatcher.sendDirectNotification(
                            category = NotificationCategory.APPROVAL,
                            title = alert.title,
                            body = alert.body,
                            targetRoute = NotificationRoute.MESSAGE_CENTER,
                            smallIconRes = R.drawable.ic_stat_class,
                            notificationId = NOTIF_ID_APPROVAL,
                        )
                    ) {
                        sent++
                    }
                }
            }
        }

        // 3. 新快递取件码差分
        if (uiPrefs.parcelModuleEnabled && notifPrefs.parcelEnabled) {
            checkedLabels += "快递"
            val parcelSnap = runCatching { widgetSnapshotStore.readParcels() }.getOrNull()
            if (parcelSnap != null) {
                val waiting = parcelSnap.items
                    .filter { !it.inTransit }
                    .map {
                        WaitingParcelSnapshot(
                            platformLabel = it.platformLabel,
                            station = it.station,
                            pickupCode = it.pickupCode.orEmpty(),
                        )
                    }
                val decision = synchronized(stateLock) {
                    val st = readAlertStateLocked()
                    val d = BackgroundAlertDiffEngine.evaluateParcelDiff(waiting, st)
                    saveAlertStateLocked(d.nextState)
                    d
                }
                decision.notification?.let { alert ->
                    if (!inQuietHours && dispatchParcelNotification(waiting, alert.title, alert.body)) {
                        sent++
                    }
                }
            }
        }

        val summaryText = buildString {
            if (checkedLabels.isEmpty()) {
                append("已校准考试闹钟，暂无开启的联网巡检项")
            } else {
                append("已巡检 ${checkedLabels.joinToString("、")}")
                if (inQuietHours) append("（免打扰静默）")
                else if (sent > 0) append(" · 推送 $sent 条提醒")
                else append(" · 暂无新预警")
            }
        }
        recordSummary(sent, summaryText)
    }

    private fun recordSummary(sent: Int, detail: String): BackgroundPollSummary {
        synchronized(stateLock) {
            prefs.edit()
                .putLong(KEY_LAST_RUN_AT, System.currentTimeMillis())
                .putString(KEY_LAST_SUMMARY, detail)
                .apply()
        }
        return BackgroundPollSummary(notificationsSent = sent, detail = detail)
    }

    private fun readAlertStateLocked(): BackgroundAlertState {
        val raw = prefs.getString(KEY_ALERT_STATE, null) ?: return BackgroundAlertState()
        return runCatching {
            json.decodeFromString(BackgroundAlertState.serializer(), raw)
        }.getOrDefault(BackgroundAlertState())
    }

    private fun saveAlertStateLocked(state: BackgroundAlertState) {
        val encoded = runCatching { json.encodeToString(state) }.getOrNull() ?: return
        prefs.edit().putString(KEY_ALERT_STATE, encoded).apply()
    }

    override fun clearStateForAccountChange() {
        synchronized(stateLock) {
            prefs.edit()
                .remove(KEY_ALERT_STATE)
                .remove(KEY_LAST_SUMMARY)
                .commit()
        }
    }

    companion object {
        const val JOB_ID = 4201
        private const val PREFS_NAME = "japt_bg_alert_state"
        private const val KEY_ALERT_STATE = "alert_state_v1"
        private const val KEY_LAST_RUN_AT = "last_run_at_v1"
        private const val KEY_LAST_SUMMARY = "last_summary_v1"
        private const val KEY_SCHEDULED_CONFIG = "scheduled_config_v1"
        private const val NOTIF_ID_ELECTRICITY = 85_101
        private const val NOTIF_ID_APPROVAL = 85_102
        private const val NOTIF_ID_PARCEL = 85_103
    }
}
