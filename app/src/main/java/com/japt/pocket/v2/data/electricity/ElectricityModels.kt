package com.japt.pocket.v2.data.electricity

import com.japt.pocket.v2.core.config.SchoolConfig
import kotlinx.serialization.Serializable

@Serializable
enum class ElectricityMode {
    DIRECT_ROOM,
    CLOUD_LOGIN,
}

@Serializable
data class WanxiaoConfig(
    val mode: ElectricityMode = ElectricityMode.DIRECT_ROOM,
    val schoolCode: String = SchoolConfig.WANXIAO_SCHOOL_CODE,
    val schoolName: String = SchoolConfig.WANXIAO_SCHOOL_NAME,
    val payProId: String = "0",
    val roomVerify: String = "",
    val roomDisplayName: String = "",
    val studentAccount: String = "",
    val lowBalanceThreshold: Double = 10.0,
) {
    /** 免登录智能水电只需 schoolCode + 学号，或任意模式提供 schoolCode + roomVerify 即可查询。 */
    val isConfigured: Boolean
        get() = schoolCode.isNotBlank() && (roomVerify.isNotBlank() || studentAccount.isNotBlank())
}

@Serializable
data class DailyElectricUse(
    val dayDate: String,
    val weekday: String = "",
    val dayUseKwh: Double,
)

@Serializable
data class BoundDormMeter(
    val roomVerify: String,
    val roomName: String,
    val deviceName: String = "",
    val remainingKwh: Double? = null,
    val todayUseKwh: Double? = null,
    val totalUsedKwh: Double? = null,
    val unitPriceYuan: Double? = null,
    val statusLabel: String = "",
    val weeklyDailyUses: List<DailyElectricUse> = emptyList(),
)

@Serializable
data class DormWaterMeter(
    val remainingTons: Double,
    val todayUseTons: Double? = null,
    val unitPriceYuan: Double? = null,
    val statusLabel: String = "",
    val deviceName: String = "",
    val weeklyDailyUses: List<DailyElectricUse> = emptyList(),
)

@Serializable
data class ElectricityReading(
    val timestampMillis: Long,
    val dateKey: String,
    val remainingKwh: Double,
    val roomFullName: String = "",
    val todayUseKwh: Double? = null,
    val unitPriceYuan: Double? = null,
    val lineStatusLabel: String = "",
    val sourceLabel: String = "完美校园",
)

@Serializable
data class ElectricitySnapshot(
    val config: WanxiaoConfig = WanxiaoConfig(),
    val latest: ElectricityReading? = null,
    val history: List<ElectricityReading> = emptyList(),
    val weeklyDailyUses: List<DailyElectricUse> = emptyList(),
    val boundMeters: List<BoundDormMeter> = emptyList(),
    val waterMeter: DormWaterMeter? = null,
    val updatedAtMillis: Long = 0L,
) {
    /** 优先采用电表返回的近 7 天日耗电均值；否则按本地历史抄表记录估算（自动忽略充值跳升）。 */
    fun dailyAverageKwh(): Double? {
        val validDaily = weeklyDailyUses.map { it.dayUseKwh }.filter { it > 0.01 }
        if (validDaily.isNotEmpty()) {
            return validDaily.average()
        }
        val ordered = history.sortedBy { it.timestampMillis }
        if (ordered.size < 2) return null
        var totalUsed = 0.0
        var totalDays = 0.0
        for (i in 1 until ordered.size) {
            val prev = ordered[i - 1]
            val cur = ordered[i]
            val dtDays = (cur.timestampMillis - prev.timestampMillis) / 86_400_000.0
            val diff = prev.remainingKwh - cur.remainingKwh
            if (dtDays in 0.2..30.0 && diff > 0.05) {
                totalUsed += diff
                totalDays += dtDays
            }
        }
        return if (totalDays >= 0.5 && totalUsed > 0.05) totalUsed / totalDays else null
    }

    fun estimatedDaysLeft(): Int? {
        val rem = latest?.remainingKwh ?: return null
        val avg = dailyAverageKwh() ?: return null
        if (avg < 0.05) return null
        return (rem / avg).toInt().coerceIn(0, 999)
    }

    val isLowBalance: Boolean
        get() = (latest != null && latest.remainingKwh <= config.lowBalanceThreshold) ||
            boundMeters.any { (it.remainingKwh ?: Double.MAX_VALUE) <= config.lowBalanceThreshold }
}

data class WanxiaoRoomNode(
    val id: String,
    val name: String,
)

data class WanxiaoCloudLoginResult(
    val success: Boolean,
    val message: String,
    val detectedSchoolCode: String? = null,
    val detectedSchoolName: String? = null,
    val detectedStudentAccount: String? = null,
    val detectedPayProId: String? = null,
    val swaeBoundCount: Int = 0,
    val switchedToDirect: Boolean = false,
    val cloudHistoryRooms: List<WanxiaoRoomNode> = emptyList(),
    val cloudAreas: List<WanxiaoRoomNode> = emptyList(),
    val needsSmsVerify: Boolean = false,
    val diagnosticsSummary: String = "",
)
