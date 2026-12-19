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
data class YdxgFieldMeta(
    val id: String,
    val flid: String,
    val bdkjlx: String = "",
    val bm: String = "",
    val zsbm: String = "",
    val blm: String = "",
    val sfjlbgjl: String = "",
    val initValue: String = "",
    val initText: String = "",
    val jdid: String = "",
    val title: String = "",
)

@Serializable
data class YdxgCategoryMeta(
    val flid: String,
    val flmc: String = "",
    val sjkyh: String = "",
    val baseUrl: String = "",
    val flstdm: String = "",
    val pxh: Int = 0,
)

@Serializable
data class YdxgNextNodeMeta(
    val nodeId: String,
    val nodeName: String = "",
    val initType: String = "",
    val endBusinessId: String = "",
)

@Serializable
data class YdxgFormSession(
    val lcid: String,
    val lcsqid: String,
    val appId: String = "",
    val status: String = "",
    val isNewDocFlag: String = "true",
    val isFirstNodeFlag: String = "true",
    val currentNodeId: String = "",
    val currentNodeName: String = "",
    val objId: String = "",
    val pkid: String = "",
    val rwid: String = "",
    val jdid: String = "",
    val fzbdsjjk: String = "",
    val processApplyInfoJson: String = "{}",
    val categories: List<YdxgCategoryMeta> = emptyList(),
    val fieldMetas: List<YdxgFieldMeta> = emptyList(),
    val nextNodes: List<YdxgNextNodeMeta> = emptyList(),
)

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
    val ydxgSession: YdxgFormSession? = null,
    val fallbackUrl: String = "",
) {
    val hasSchemaFields: Boolean
        get() = fields.any { it.kind != BpmFieldKind.SECTION }
}

data class BpmSubmitResult(
    val success: Boolean,
    val message: String,
)
