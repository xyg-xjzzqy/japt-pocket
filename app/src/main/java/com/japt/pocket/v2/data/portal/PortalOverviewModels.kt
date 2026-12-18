package com.japt.pocket.v2.data.portal

import kotlinx.serialization.Serializable

sealed interface PortalSource<out T> {
    data object Pending : PortalSource<Nothing>
    data class Ready<T>(val value: T) : PortalSource<T>
    data class Failed(val message: String, val needsLogin: Boolean = false) : PortalSource<Nothing>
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
 * 单数据源刷新失败时，合并器保留上一份快照里已成功的字段，避免界面被局部失败清空。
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
