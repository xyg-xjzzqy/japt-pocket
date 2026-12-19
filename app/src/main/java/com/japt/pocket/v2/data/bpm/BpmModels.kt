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
    val sfxs: String = "1",
    val sfbt: String = "",
    val sfbj: String = "",
)

@Serializable
data class YdxgCategoryMeta(
    val flid: String,
    val flmc: String = "",
    val sjkyh: String = "",
    val baseUrl: String = "",
    val flstdm: String = "",
    val pxh: Int = 0,
    /** 是否一对多（多行/子表）分类；原接口字段 `sfydd`。 */
    val sfydd: String = "",
) {
    val isOneToMany: Boolean
        get() = sfydd == "1"
}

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
    /** 例如隐藏但服务端要求用户填写却无法填写的字段。 */
    val extraBlockers: List<String> = emptyList(),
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

    val unsupportedFields: List<BpmField>
        get() = fields.filter { it.kind == BpmFieldKind.UNSUPPORTED }

    /**
     * 只有“必填且没有预填值”的不支持字段才真正阻断提交。
     * 可选附件等留空项由用户和服务端共同视为未选择，跳过不上传即可；
     * 不能因为表单里存在一个可选附件就把整张假单拦下。
     */
    val blockingUnsupportedFields: List<BpmField>
        get() = unsupportedFields.filter { it.required && it.value.isBlank() }

    val oneToManyCategories: List<YdxgCategoryMeta>
        get() = ydxgSession?.categories?.filter { it.isOneToMany }.orEmpty()

    /**
     * 与服务端返回结构有关、无法靠用户输入消除的提交阻断项。
     * 当前版本不会伪造附件、manydto 或服务端必填字段，也不会带着缺失数据继续提交。
     */
    val capabilityBlockers: List<String>
        get() = buildList {
            if (blockingUnsupportedFields.isNotEmpty()) {
                val names = blockingUnsupportedFields.joinToString("、") { f ->
                    val type = unsupportedKindLabel(f.componentType)
                    val label = f.label.trim()
                    if (label.isNotBlank() && label != type) "$label（$type）" else type
                }
                add(
                    "该表单包含当前版本暂不支持在线填写的项目：$names。为避免提交缺失数据，本次不会提交，请前往学校网页端完成办理。",
                )
            }
            if (oneToManyCategories.isNotEmpty()) {
                val names = oneToManyCategories.joinToString("、") { it.flmc.ifBlank { it.flid } }
                add(
                    "该表单包含一对多子表：$names（如多行明细、同行人、紧急联系人等）。当前版本暂不支持填写和保存此类子表，为避免只提交主表造成数据缺失，本次不会提交，请前往学校网页端完成办理。",
                )
            }
            val missingReadonly = fields.filter {
                it.kind == BpmFieldKind.READONLY && it.required && it.value.isBlank()
            }
            if (missingReadonly.isNotEmpty()) {
                val labels = missingReadonly.joinToString("、") { it.label.ifBlank { it.key } }
                add(
                    "必填项「$labels」由服务端设为只读且未预填，当前无法补充必填数据，本次不会提交，请前往学校网页端处理。",
                )
            }
            ydxgSession?.extraBlockers?.forEach { extra ->
                if (extra.isNotBlank()) add(extra)
            }
        }

    val hasCapabilityBlockers: Boolean
        get() = capabilityBlockers.isNotEmpty()
}

private fun unsupportedKindLabel(componentType: String): String {
    val lower = componentType.trim().lowercase()
    return when {
        lower.contains("upload") || lower.contains("attachment") || lower.contains("file") -> "附件上传"
        lower.contains("signature") || lower.contains("handsign") || lower.contains("stamp") -> "手写签名"
        lower.contains("dynamictable") || lower.contains("subtable") || lower.contains("subform") ||
            lower.contains("taskdispatchtable") || lower.contains("excel") -> "明细子表"
        lower.contains("geolocation") || lower == "location" || lower.contains("map") -> "定位签到"
        lower.contains("scancode") || lower.contains("qrcode") -> "扫码组件"
        lower == "selwenhao" -> "文号选择"
        else -> "暂不支持的项目"
    }
}

data class BpmSubmitResult(
    val success: Boolean,
    val message: String,
)
