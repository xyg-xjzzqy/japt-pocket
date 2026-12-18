package com.japt.pocket.v2.data.volunteer

import kotlinx.serialization.Serializable

@Serializable
data class VolunteerActivity(
    val id: String,
    val title: String,
    val projectName: String = "",
    val levelName: String = "",
    val status: String = "",
    val timeText: String = "",
    val registerWindow: String = "",
    val serviceWindow: String = "",
    val location: String = "",
    val targetAudience: String = "",
    val content: String = "",
    val posterAttachId: String = "",
)

@Serializable
data class VolunteerRegisterStatus(
    val canRegister: Boolean = false,
    val hasRegistered: Boolean = false,
)

@Serializable
data class VolunteerFormField(
    val id: String,
    val label: String,
    val fieldType: String = "1",
    val required: Boolean = false,
    val initialValue: String = "",
)

@Serializable
data class VolunteerApplyRecord(
    val answers: List<Pair<String, String>> = emptyList(),
    val auditSteps: List<Pair<String, String>> = emptyList(),
)

@Serializable
data class VolunteerRecord(
    val id: String,
    val title: String,
    val projectName: String = "",
    val levelName: String = "",
    val serviceWindow: String = "",
    val content: String = "",
    val hours: String = "",
    val sourceName: String = "",
)

@Serializable
data class VolunteerTermProgress(
    val termName: String,
    val earnedHours: Double = 0.0,
    val requiredHours: Double = 0.0,
    val status: String = "",
) {
    val progressFraction: Float
        get() = if (requiredHours <= 0.0) 0f else (earnedHours / requiredHours).toFloat().coerceIn(0f, 1f)
}

@Serializable
data class VolunteerDurationSummary(
    val standardLevel: String = "",
    val creditEarned: String = "",
    val serviceTotalHours: String = "0",
    val awardTotalHours: String = "0",
    val terms: List<VolunteerTermProgress> = emptyList(),
    val serviceItems: List<VolunteerRecord> = emptyList(),
    val awardItems: List<VolunteerRecord> = emptyList(),
)

@Serializable
data class VolunteerCacheSnapshot(
    val activities: List<VolunteerActivity> = emptyList(),
    val myActivities: List<VolunteerActivity> = emptyList(),
    val records: List<VolunteerRecord> = emptyList(),
    val summary: VolunteerDurationSummary? = null,
)
