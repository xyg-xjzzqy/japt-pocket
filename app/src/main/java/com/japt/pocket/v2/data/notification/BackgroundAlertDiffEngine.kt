package com.japt.pocket.v2.data.notification

import com.japt.pocket.v2.data.prefs.SyncRefreshStrategy
import kotlinx.serialization.Serializable

@Serializable
enum class ElectricityAlertTier {
    NONE,
    WARNING,
    CRITICAL,
}

@Serializable
data class BackgroundAlertState(
    val lastElectricityDate: String = "",
    val lastElectricityTier: ElectricityAlertTier = ElectricityAlertTier.NONE,
    val approvalInitialized: Boolean = false,
    val knownTodoIds: Set<String> = emptySet(),
    val knownAffairStatuses: Map<String, String> = emptyMap(),
    val parcelInitialized: Boolean = false,
    val knownParcelKeys: Set<String> = emptySet(),
)

data class PendingAlertNotification(
    val title: String,
    val body: String,
)

data class ElectricityAlertDecision(
    val notification: PendingAlertNotification?,
    val nextState: BackgroundAlertState,
)

data class ApprovalTodoSnapshot(
    val id: String,
    val title: String,
)

data class ApprovalAffairSnapshot(
    val id: String,
    val title: String,
    val status: String,
)

data class ApprovalAlertDecision(
    val notification: PendingAlertNotification?,
    val nextState: BackgroundAlertState,
)

data class WaitingParcelSnapshot(
    val platformLabel: String,
    val station: String,
    val pickupCode: String,
) {
    val fingerprint: String
        get() = "${platformLabel.trim()}|${station.trim()}|${pickupCode.trim()}"
}

data class ParcelAlertDecision(
    val notification: PendingAlertNotification?,
    val nextState: BackgroundAlertState,
)

/**
 * 后台巡检差分与去重引擎（纯函数、无 Android 依赖）：
 * - 低电量：同档位每天最多提醒一次，从 WARNING 跌入 CRITICAL（<10 度）当天允许升级补提醒一次，充值后自动复位；
 * - 审批与待办：首次基线静默建立不刷屏，之后发现新待办或审批状态变更立即推送；
 * - 快递待取：首次基线静默建立，之后仅对新到达的取件码推送，已取走自动移出基线。
 */
object BackgroundAlertDiffEngine {
    const val CRITICAL_KWH = 10.0

    fun evaluateElectricityAlert(
        remainingKwh: Double,
        roomName: String,
        thresholdKwh: Int,
        todayKey: String,
        state: BackgroundAlertState,
    ): ElectricityAlertDecision {
        val warnThreshold = thresholdKwh.coerceIn(5, 50).toDouble()
        val criticalThreshold = minOf(CRITICAL_KWH, warnThreshold / 2.0).coerceAtLeast(1.0)
        val tier = when {
            remainingKwh < criticalThreshold -> ElectricityAlertTier.CRITICAL
            remainingKwh < warnThreshold -> ElectricityAlertTier.WARNING
            else -> ElectricityAlertTier.NONE
        }
        if (tier == ElectricityAlertTier.NONE) {
            return ElectricityAlertDecision(
                notification = null,
                nextState = state.copy(
                    lastElectricityDate = "",
                    lastElectricityTier = ElectricityAlertTier.NONE,
                ),
            )
        }
        val alreadyAlertedToday = state.lastElectricityDate == todayKey &&
            state.lastElectricityTier.ordinal >= tier.ordinal
        if (alreadyAlertedToday) {
            return ElectricityAlertDecision(notification = null, nextState = state)
        }
        val roomLabel = roomName.trim().ifBlank { "宿舍电表" }
        val title = if (tier == ElectricityAlertTier.CRITICAL) {
            "宿舍电量告急 · 仅剩 %.1f 度".format(remainingKwh)
        } else {
            "宿舍低电量提醒 · 剩余 %.1f 度".format(remainingKwh)
        }
        val body = "$roomLabel 低于预警阈值（${thresholdKwh} 度），点击直达宿舍电费及时充值"
        return ElectricityAlertDecision(
            notification = PendingAlertNotification(title = title, body = body),
            nextState = state.copy(
                lastElectricityDate = todayKey,
                lastElectricityTier = tier,
            ),
        )
    }

    fun evaluateApprovalDiff(
        todos: List<ApprovalTodoSnapshot>,
        affairs: List<ApprovalAffairSnapshot>,
        state: BackgroundAlertState,
    ): ApprovalAlertDecision {
        val currentTodoIds = todos.mapNotNull { it.id.trim().takeIf { id -> id.isNotEmpty() } }.toSet()
        val currentAffairs = affairs
            .filter { it.id.isNotBlank() }
            .associate { it.id.trim() to it.status.trim() }

        if (!state.approvalInitialized) {
            return ApprovalAlertDecision(
                notification = null,
                nextState = state.copy(
                    approvalInitialized = true,
                    knownTodoIds = currentTodoIds,
                    knownAffairStatuses = currentAffairs,
                ),
            )
        }

        val newTodos = todos.filter { it.id.isNotBlank() && it.id.trim() !in state.knownTodoIds }
        val changedAffairs = affairs.filter { affair ->
            val id = affair.id.trim()
            if (id.isEmpty()) return@filter false
            val prev = state.knownAffairStatuses[id]
            prev == null || prev != affair.status.trim()
        }

        val nextState = state.copy(
            approvalInitialized = true,
            knownTodoIds = currentTodoIds,
            knownAffairStatuses = currentAffairs,
        )

        if (newTodos.isEmpty() && changedAffairs.isEmpty()) {
            return ApprovalAlertDecision(notification = null, nextState = nextState)
        }

        val totalChanges = newTodos.size + changedAffairs.size
        val notification = when {
            changedAffairs.size == 1 && newTodos.isEmpty() -> {
                val item = changedAffairs.first()
                val statusPart = item.status.ifBlank { "状态已更新" }
                PendingAlertNotification(
                    title = "审批进度更新 · $statusPart",
                    body = "${item.title}，点击直达消息与待办中心查看详情",
                )
            }
            newTodos.size == 1 && changedAffairs.isEmpty() -> {
                val todo = newTodos.first()
                PendingAlertNotification(
                    title = "收到 1 条新校园待办",
                    body = "${todo.title}，点击直达办理",
                )
            }
            else -> {
                val preview = (changedAffairs.map { it.title } + newTodos.map { it.title })
                    .take(2)
                    .joinToString("、")
                PendingAlertNotification(
                    title = "有 $totalChanges 条审批与待办更新",
                    body = "${preview}等，点击直达消息中心查看",
                )
            }
        }
        return ApprovalAlertDecision(notification = notification, nextState = nextState)
    }

    fun evaluateParcelDiff(
        waitingParcels: List<WaitingParcelSnapshot>,
        state: BackgroundAlertState,
    ): ParcelAlertDecision {
        val valid = waitingParcels.filter { it.pickupCode.isNotBlank() || it.station.isNotBlank() }
        val currentKeys = valid.map { it.fingerprint }.toSet()

        if (!state.parcelInitialized) {
            return ParcelAlertDecision(
                notification = null,
                nextState = state.copy(
                    parcelInitialized = true,
                    knownParcelKeys = currentKeys,
                ),
            )
        }

        val newlyArrived = valid.filter { it.fingerprint !in state.knownParcelKeys }
        val nextState = state.copy(
            parcelInitialized = true,
            knownParcelKeys = currentKeys,
        )
        if (newlyArrived.isEmpty()) {
            return ParcelAlertDecision(notification = null, nextState = nextState)
        }

        val notification = if (newlyArrived.size == 1) {
            val p = newlyArrived.first()
            val code = p.pickupCode.ifBlank { "点击查看取件码" }
            val station = p.station.ifBlank { "校园驿站" }
            PendingAlertNotification(
                title = "新快递待取 · 取件码 $code",
                body = "${p.platformLabel} · $station，点击直达取快递查看",
            )
        } else {
            val codes = newlyArrived.mapNotNull { it.pickupCode.takeIf { c -> c.isNotBlank() } }
                .take(3)
                .joinToString(" / ")
            PendingAlertNotification(
                title = "新到 ${newlyArrived.size} 件待取快递",
                body = if (codes.isNotBlank()) "取件码：$codes，点击直达取快递查看" else "点击直达取快递查看取件码",
            )
        }
        return ParcelAlertDecision(notification = notification, nextState = nextState)
    }
}

data class BackgroundPollInfo(
    val scheduled: Boolean = false,
    val lastRunAtMillis: Long = 0L,
    val lastSummary: String = "",
)

data class BackgroundPollSummary(
    val notificationsSent: Int = 0,
    val detail: String = "",
)

/**
 * 原生 JobScheduler 后台定时巡检端口（默认 60 分钟 / 仅 Wi-Fi，可由用户调整），由 widgets 层实现并在 di 层装配。
 */
interface BackgroundPollPort {
    fun syncSchedule(
        strategy: SyncRefreshStrategy,
        backgroundSyncEnabled: Boolean,
        anyPollEnabled: Boolean,
        intervalMinutes: Int = 60,
        wifiOnly: Boolean = true,
    )

    suspend fun runPollNow(manualTrigger: Boolean = false): BackgroundPollSummary

    fun inspectStatus(): BackgroundPollInfo

    fun evaluateParcelSnapshotNow(waitingParcels: List<WaitingParcelSnapshot>)

    /** 换号或退出登录时清空旧账号的差分基线，避免新账号首次巡检被旧基线污染。 */
    fun clearStateForAccountChange() = Unit

    companion object {
        val NoOp: BackgroundPollPort = object : BackgroundPollPort {
            override fun syncSchedule(
                strategy: SyncRefreshStrategy,
                backgroundSyncEnabled: Boolean,
                anyPollEnabled: Boolean,
                intervalMinutes: Int,
                wifiOnly: Boolean,
            ) = Unit
            override suspend fun runPollNow(manualTrigger: Boolean) = BackgroundPollSummary()
            override fun inspectStatus() = BackgroundPollInfo()
            override fun evaluateParcelSnapshotNow(waitingParcels: List<WaitingParcelSnapshot>) = Unit
        }
    }
}
