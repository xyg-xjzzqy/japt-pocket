package com.japt.pocket.v2.data.hall

import kotlinx.serialization.Serializable

@Serializable
data class ServiceHallCategory(
    val id: String,
    val name: String,
)

@Serializable
data class ServiceHallApp(
    val id: String,
    val name: String,
    val categoryId: String = "",
    val categoryName: String = "",
    val department: String = "",
    val description: String = "",
    val url: String = "",
    val processId: String = "",
    val isFlow: Boolean = false,
    val clickCount: Int = 0,
) {
    val canRunNativeBpm: Boolean get() = processId.isNotBlank()
}

@Serializable
data class HolidayBatch(
    val pkid: String,
    val title: String,
    val year: String = "",
    val termName: String = "",
    val status: String = "",
    val registerRange: String = "",
    val registerStart: String = "",
    val registerEnd: String = "",
    val holidayRange: String = "",
    val holidayStart: String = "",
    val holidayEnd: String = "",
    val djId: String = "",
    val instanceId: String = "",
    val studentId: String = "",
) {
    val canApply: Boolean get() = status == "新" || status == "审核不通过" || status.isBlank()
    val canConfirmBack: Boolean get() = status == "待返校" && djId.isNotBlank()
}

@Serializable
data class ServiceHallSnapshot(
    val flowCategories: List<ServiceHallCategory> = emptyList(),
    val flowApps: List<ServiceHallApp> = emptyList(),
    val systemApps: List<ServiceHallApp> = emptyList(),
    val holidayBatches: List<HolidayBatch> = emptyList(),
    val holidayProcessId: String = "",
)
