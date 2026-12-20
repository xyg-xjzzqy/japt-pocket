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
     * 不支持字段不会进入任何写接口载荷，因此以下两类都必须阻断：
     * 1. 真正必填的字段（无论留空还是已有预填值，当前版本都无法可靠提交）；
     * 2. 当前已有内容（预填值或调用方传入值）的可选字段，静默跳过会丢失已有数据。
     * 只有“可选且当前确实为空”的不支持字段才可以不阻断、直接跳过。
     */
    val blockingUnsupportedFields: List<BpmField>
        get() = unsupportedFields.filter { it.required || it.value.isNotBlank() }

    val oneToManyCategories: List<YdxgCategoryMeta>
        get() = ydxgSession?.categories?.filter { it.isOneToMany }.orEmpty()

    /**
     * 与服务端返回结构有关、无法靠用户输入消除的提交阻断项。
     * 当前版本不会伪造附件、manydto 或服务端必填字段，也不会带着缺失数据继续提交。
     */
    val capabilityBlockers: List<String>
        get() = buildList {
            addAll(unsupportedSubmissionReasons(fields))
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

/**
 * 生成“无法在线提交的控件”阻断原因。`values` 是提交前表单里的当前输入；
 * 不支持控件没有可编辑 UI，但预填值或外部传入的非空值同样不能静默丢弃。
 * 只要字段原本已有值，即使覆盖值为空白也不视为可安全放行。
 */
internal fun unsupportedSubmissionReasons(
    fields: List<BpmField>,
    values: Map<String, String> = emptyMap(),
): List<String> {
    val unsupported = fields.filter { it.kind == BpmFieldKind.UNSUPPORTED }
    if (unsupported.isEmpty()) return emptyList()
    val filled = unsupported.filter { it.value.isNotBlank() || !values[it.key].isNullOrBlank() }
    val missingRequired = unsupported.filter {
        it.required && it.value.isBlank() && values[it.key].isNullOrBlank()
    }
    return buildList {
        if (filled.isNotEmpty()) {
            val names = filled.joinToString("、") { it.unsupportedDisplayName() }
            add(
                "「$names」已有填写或预填内容，但当前版本暂不支持在线提交此类控件。为避免提交后丢失已有数据，本次不会提交，请前往学校网页端完成办理。",
            )
        }
        if (missingRequired.isNotEmpty()) {
            val names = missingRequired.joinToString("、") { it.unsupportedDisplayName() }
            add(
                "必填项「$names」当前版本暂不支持在线填写且尚未填写。为避免提交缺失数据，本次不会提交，请前往学校网页端完成办理。",
            )
        }
    }
}

private fun BpmField.unsupportedDisplayName(): String {
    val type = unsupportedKindLabel(componentType)
    val text = label.trim()
    return if (text.isNotBlank() && text != type) "$text（$type）" else type
}

private fun unsupportedKindLabel(componentType: String): String {
    val lower = componentType.trim().lowercase()
    return when {
        isAttachmentComponentType(lower) -> "附件上传"
        lower.contains("signature") || lower.contains("handsign") || lower.contains("stamp") -> "手写签名"
        lower.contains("dynamictable") || lower.contains("subtable") || lower.contains("subform") ||
            lower.contains("taskdispatchtable") || lower.contains("excel") -> "明细子表"
        lower.contains("geolocation") || lower == "location" || lower.contains("map") -> "定位签到"
        lower.contains("scancode") || lower.contains("qrcode") -> "扫码组件"
        lower == "selwenhao" -> "文号选择"
        else -> "暂不支持的项目"
    }
}

internal fun isAttachmentComponentType(componentType: String): Boolean {
    val lower = componentType.trim().lowercase()
    if (lower.isEmpty()) return false
    // 只认控件类型里的附件语义，同时兼容各版本的英文驼峰/下划线代码与少量拼音代码。
    if (lower.contains("upload") ||
        lower.contains("attachment") ||
        lower.contains("attach") ||
        lower.contains("annex") ||
        lower.contains("enclosure") ||
        lower.contains("accessory")
    ) {
        return true
    }
    // 不能再对 "file" 做裸 contains：profile / userProfile 是普通资料控件，不是附件。
    val compact = lower.filter { it.isLetterOrDigit() }
    if (compact == "file" || compact == "files" || compact == "fj" || compact == "fujian") return true
    val filePrefixes = setOf("input", "picker", "field", "box", "list", "choose", "chooser", "select", "selector")
    if (compact.startsWith("file") && compact.removePrefix("file") in filePrefixes) return true
    val fileSuffixes = setOf("multi", "image", "picture", "pic", "doc", "document", "pdf", "excel", "word", "photo", "video", "audio")
    if (compact.endsWith("file") && compact.removeSuffix("file") in fileSuffixes) return true
    return false
}

data class BpmSubmitResult(
    val success: Boolean,
    val message: String,
)
