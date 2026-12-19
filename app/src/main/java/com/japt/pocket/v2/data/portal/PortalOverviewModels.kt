package com.japt.pocket.v2.data.portal

import kotlinx.serialization.Serializable

sealed interface PortalSource<out T> {
    data object Pending : PortalSource<Nothing>
    data class Ready<T>(val value: T) : PortalSource<T>
    data class Failed(val message: String, val needsLogin: Boolean = false) : PortalSource<Nothing>
}

/**
 * 一次门户概览刷新的显式结果。
 *
 * - [succeededCount] == [totalCount] 且 [failures] 为空：全部来源真实成功（含服务端明确的空列表），
 *   [updatedAtMillis] 为本次落盘时间，[persisted] 为 true；
 * - 部分成功：快照中失败字段回填上一次同一账号的数据，但 [partialFailure] 与 [stale] 为 true，
 *   [updatedAtMillis] 保留上一份完整快照的旧时间戳，且不覆盖持久化缓存（[persisted] 为 false）；
 * - 全部失败：快照保持上一份可信旧数据，[stale] 为 true，[persisted] 为 false。
 */
data class PortalRefreshReport(
    val snapshot: PortalOverviewSnapshot,
    val updatedAtMillis: Long,
    val failures: List<String>,
    val requiresLogin: Boolean,
    val succeededCount: Int = 0,
    val totalCount: Int = 0,
    val persisted: Boolean = false,
) {
    /** 所有来源本次都成功返回（真实空数据也算成功）。 */
    val freshComplete: Boolean
        get() = totalCount > 0 &&
            failures.isEmpty() &&
            succeededCount == totalCount &&
            !requiresLogin

    /** 当前展示的概览是否含旧数据/可能不是最新。 */
    val stale: Boolean get() = !freshComplete

    /** 部分来源成功、部分来源失败。 */
    val partialFailure: Boolean get() = failures.isNotEmpty() && succeededCount > 0 && !freshComplete
}

@Serializable
data class PortalProfile(
    val displayName: String,
    val userId: String,
)

@Serializable
data class PortalTodoSummary(
    val total: Int,
    val newCount: Int,
)

@Serializable
data class PortalScheduleItem(
    val id: String,
    val title: String,
    val start: String,
    val end: String,
    val location: String,
) {
    val timeText: String
        get() = listOf(start, end).filter { it.isNotBlank() }.joinToString(" - ")
}

@Serializable
data class PortalWeather(
    val condition: String,
    val temperature: Double?,
    val minTemperature: Double?,
    val maxTemperature: Double?,
    val wind: String,
    val windLevel: String,
)

@Serializable
data class PortalNotice(
    val id: String,
    val title: String,
    val publishedDate: String,
    val column: String,
    val url: String = "",
)

@Serializable
data class PortalMailSummary(
    val total: Int,
    val unread: Int,
)

@Serializable
data class PortalAcademicCalendar(
    val week: Int?,
    val totalWeeks: Int?,
    val classCount: Int,
)

/**
 * 加密离线落盘的校园速览聚合快照。
 * 只有全部来源都成功的刷新才会落盘并刷新时间戳；局部失败时仅在本进程内存中保留上一份可信字段，
 * 由 [PortalRefreshReport] 明确标记 stale/partial，不把旧数据伪装成刚更新的新快照。
 */
@Serializable
data class PortalOverviewSnapshot(
    val profile: PortalProfile? = null,
    val todo: PortalTodoSummary? = null,
    val schedule: List<PortalScheduleItem>? = null,
    val weather: PortalWeather? = null,
    val notices: List<PortalNotice>? = null,
    val borrowedBooks: Int? = null,
    val cardBalance: Double? = null,
    val mail: PortalMailSummary? = null,
    val academicCalendar: PortalAcademicCalendar? = null,
) {
    val hasAnyData: Boolean
        get() = profile != null ||
            todo != null ||
            schedule != null ||
            weather != null ||
            notices != null ||
            borrowedBooks != null ||
            cardBalance != null ||
            mail != null ||
            academicCalendar != null
}

@Serializable
data class CardField(val label: String, val value: String)

@Serializable
data class CardSection(
    val title: String,
    val fields: List<CardField> = emptyList(),
    val rows: List<List<CardField>> = emptyList(),
) {
    val isEmpty: Boolean get() = fields.isEmpty() && rows.isEmpty()
}

@Serializable
data class CampusCardSnapshot(
    val balance: Double? = null,
    val userName: String = "",
    val userId: String = "",
    val sections: List<CardSection> = emptyList(),
    val source: String = "",
    val yktBalanceRaw: Double? = null,
    val diagnostic: String = "",
)
