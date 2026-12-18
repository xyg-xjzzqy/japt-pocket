package com.japt.pocket.v2.data.bpm

import kotlinx.serialization.Serializable

@Serializable
data class BpmOption(
    val label: String,
    val value: String,
)

@Serializable
enum class BpmFieldKind {
    TEXT,
    MULTILINE,
    NUMBER,
    SELECT,
    MULTI_SELECT,
    DATE,
    DATETIME,
    TIME,
    SWITCH,
    READONLY,
    SECTION,
    UNSUPPORTED,
}

@Serializable
data class BpmField(
    val key: String,
    val label: String,
    val kind: BpmFieldKind,
    val value: String = "",
    val required: Boolean = false,
    val placeholder: String = "",
    val options: List<BpmOption> = emptyList(),
    val componentType: String = "",
    val dateFormat: String = "",
) {
    val isEditable: Boolean
        get() = kind != BpmFieldKind.READONLY &&
            kind != BpmFieldKind.SECTION &&
            kind != BpmFieldKind.UNSUPPORTED
}

@Serializable
data class BpmApproverOption(
    val nodeId: String,
    val nodeName: String,
    val userId: String,
    val userName: String,
    val actionId: String = "",
) {
    val displayLabel: String
        get() = when {
            userName.isNotBlank() && nodeName.isNotBlank() -> "$nodeName · $userName"
            userName.isNotBlank() -> userName
            nodeName.isNotBlank() -> nodeName
            else -> userId.ifBlank { nodeId }
        }
}

@Serializable
data class BpmLeaveForm(
    val processId: String,
    val docUnid: String = "",
    val formNumber: String = "",
    val title: String = "学生请假",
    val currentNodeName: String = "",
    val actionId: String = "",
    val nextNodeId: String = "",
    val nextUserList: String = "",
    val fields: List<BpmField> = emptyList(),
    val initialValues: Map<String, String> = emptyMap(),
    val approvers: List<BpmApproverOption> = emptyList(),
    val diagnostic: String = "",
) {
    val hasSchemaFields: Boolean
        get() = fields.any { it.kind != BpmFieldKind.SECTION }
}

data class BpmSubmitResult(
    val success: Boolean,
    val message: String,
)
