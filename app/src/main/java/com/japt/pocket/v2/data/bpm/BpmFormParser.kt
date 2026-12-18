package com.japt.pocket.v2.data.bpm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 纯 JVM 可单测的奕搭 BPM（联奕事务中心）原始 JSON 解析器：
 * 1. 解析 `processes/tasks/form/json` 表单实例元数据与预填字段值；
 * 2. 递归解析 `forms/config` 的 `FORMDESIGNERCONFIG`（支持 JSON 字符串或数组、TableLayout/tr 兄弟 Label 配对）；
 * 3. 解析 `node/nodeAndUsers` 下一步审批节点与审批人列表；
 * 4. 构造 `route/goto/run` 提交载荷并识别 HTTP 500 未登录错误。
 */
object BpmFormParser {

    private val parserJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    data class FormInstanceMeta(
        val docUnid: String = "",
        val formNumber: String = "",
        val title: String = "学生请假",
        val currentNodeName: String = "",
        val actionId: String = "",
        val nextNodeId: String = "",
        val nextUserList: String = "",
        val prefilledValues: Map<String, String> = emptyMap(),
        val embeddedDesignerConfig: JsonElement? = null,
    )

    data class MetaStatus(
        val success: Boolean,
        val statusCode: Int?,
        val message: String,
    )

    private val NOT_LOGGED_IN_HINTS = listOf(
        "请先登录",
        "未登录",
        "重新登录",
        "会话失效",
        "会话已失效",
        "登录失效",
        "登录已失效",
        "登录超时",
        "token失效",
        "token无效",
        "匿名填报凭证无效",
        "无权访问该流程",
        "无权访问该表单",
        "unauthorized",
    )

    private val SYSTEM_META_KEYS = setOf(
        "docunid", "processid", "formnumber", "arcformnumber", "actionid",
        "nextnodeid", "nextuserlist", "currentnodename", "currentnodeid",
        "buttonlist", "buttons", "routelist", "routes", "meta", "status",
        "statuscode", "success", "message", "msg", "code", "formdesignerconfig",
        "datasourceconfig", "formconfig", "isreadonly", "readonly", "processname",
    )

    private val PROCESS_KEYWORDS = listOf(
        "docUnid",
        "processId",
        "actionId",
        "nextNodeId",
        "nextUserList",
        "remark",
    )

    fun extractMeta(raw: String): MetaStatus {
        val root = parseObject(raw) ?: return MetaStatus(false, null, raw.take(120).trim())
        val meta = root["meta"] as? JsonObject
        val success = meta?.bool("success")
            ?: root.bool("success")
            ?: if (root.containsKey("data")) {
                root["data"] !is JsonNull
            } else {
                root.str("docUnid") != null || root.str("WF_FormNumber") != null
            }
        val statusCode = meta?.int("statusCode")
            ?: meta?.int("code")
            ?: root.int("statusCode")
            ?: root.int("code")
        val message = meta?.str("message")
            ?: meta?.str("msg")
            ?: root.str("message")
            ?: root.str("msg")
            ?: ""
        return MetaStatus(success = success, statusCode = statusCode, message = message)
    }

    /**
     * 奕搭 BPM 未登录时常见返回 HTTP 500 + JSON `{"meta":{"success":false,"message":"请先登录"}}`
     * 或被重定向至统一身份认证 HTML 页。
     */
    fun looksLikeNotLoggedIn(httpCode: Int, rawBody: String): Boolean {
        if (httpCode == 401 || httpCode == 403) return true
        val trimmed = rawBody.trimStart()
        if (trimmed.startsWith("<")) {
            val lower = trimmed.lowercase()
            if (lower.contains("lyuapserver") ||
                lower.contains("shiro-cas") ||
                lower.contains("统一身份认证") ||
                lower.contains("cas/login") ||
                lower.contains("password") && lower.contains("username")
            ) {
                return true
            }
        }
        val meta = extractMeta(rawBody)
        if (meta.statusCode == 302 || meta.statusCode == 401) return true
        val msgLower = meta.message.lowercase()
        if (NOT_LOGGED_IN_HINTS.any { msgLower.contains(it) }) return true
        if (httpCode >= 500) {
            val bodyLower = rawBody.take(600).lowercase()
            if (NOT_LOGGED_IN_HINTS.any { bodyLower.contains(it) }) return true
        }
        return false
    }

    fun parseFormJson(raw: String): FormInstanceMeta {
        val root = parseObject(raw) ?: return FormInstanceMeta()
        val payload = unwrapDataObject(root)
        val isReadOnly = payload.bool("WF_IsReadOnly")
            ?: payload.bool("isReadOnly")
            ?: false

        val docUnid = payload.str("docUnid")
            ?: payload.str("WF_DocUnid")
            ?: payload.str("id")
            ?: root.str("docUnid")
            ?: ""

        val formNumber = if (isReadOnly) {
            payload.str("arcformNumber")
                ?: payload.str("WF_FormNumber")
                ?: payload.str("formNumber")
                ?: ""
        } else {
            payload.str("WF_FormNumber")
                ?: payload.str("formNumber")
                ?: payload.str("arcformNumber")
                ?: payload.str("formId")
                ?: ""
        }

        val title = payload.str("WF_ProcessName")
            ?: payload.str("processName")
            ?: payload.str("formTitle")
            ?: payload.str("title")
            ?: "学生请假"

        val currentNodeName = payload.str("currentNodeName")
            ?: payload.str("WF_CurrentNodeName")
            ?: payload.str("nodeName")
            ?: ""

        val actionId = payload.str("actionId")
            ?: payload.str("WF_ActionId")
            ?: extractFirstActionId(payload)
            ?: ""

        val nextNodeId = payload.str("nextNodeId")
            ?: payload.str("WF_NextNodeId")
            ?: ""

        val nextUserList = payload.str("nextUserList")
            ?: payload.str("WF_NextUserList")
            ?: ""

        val values = LinkedHashMap<String, String>()
        // 先收集顶层标量字段，再用 formData（若存在）覆盖
        collectScalars(payload, values)
        val formDataObj = (payload["formData"] as? JsonObject)
            ?: (payload["data"] as? JsonObject)
            ?: (payload["form"] as? JsonObject)
        if (formDataObj != null) {
            collectScalars(formDataObj, values)
        }

        val embeddedConfig = payload["FORMDESIGNERCONFIG"]
            ?: payload["formDesignerConfig"]
            ?: (payload["formConfig"] as? JsonObject)?.get("FORMDESIGNERCONFIG")

        return FormInstanceMeta(
            docUnid = docUnid,
            formNumber = formNumber,
            title = title,
            currentNodeName = currentNodeName,
            actionId = actionId,
            nextNodeId = nextNodeId,
            nextUserList = nextUserList,
            prefilledValues = values,
            embeddedDesignerConfig = embeddedConfig,
        )
    }

    /**
     * 解析 `forms/config?formNumber=...` 返回的 `FORMDESIGNERCONFIG`。
     * 兼容 `FORMDESIGNERCONFIG` 为 JSON 字符串或直接为 JSON 数组两种形态。
     */
    fun parseDesignerConfig(
        raw: String,
        prefilledValues: Map<String, String> = emptyMap(),
    ): List<BpmField> {
        val root = runCatching { parserJson.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        return parseDesignerElement(root, prefilledValues)
    }

    fun parseDesignerElement(
        root: JsonElement,
        prefilledValues: Map<String, String> = emptyMap(),
    ): List<BpmField> {
        val nodes = resolveDesignerTree(root) ?: return emptyList()
        val out = mutableListOf<BpmField>()
        val seenKeys = mutableSetOf<String>()
        val labelMap = buildMap<String, String> {
            // 仅在需要时用预填键做不区分大小写匹配
            prefilledValues.forEach { (k, v) -> put(k.lowercase(), v) }
        }

        fun lookupValue(key: String, props: JsonObject?): String {
            prefilledValues[key]?.let { return it }
            labelMap[key.lowercase()]?.let { return it }
            props?.str("defaultValue")?.let { return it }
            props?.str("value")?.let { return it }
            return ""
        }

        val walker = object {
            fun walkElement(
                element: JsonElement,
                inheritedLabel: String? = null,
                inheritedRequired: Boolean = false,
            ) {
                when (element) {
                    is JsonArray -> element.forEach { walkElement(it, inheritedLabel, inheritedRequired) }
                    is JsonObject -> walkObject(element, inheritedLabel, inheritedRequired)
                    else -> Unit
                }
            }

            fun walkTableRow(trNode: JsonObject) {
                val cells = childElements(trNode)
                if (cells.isEmpty()) return

                // 单单元格整行标题（如「基本信息」「请假明细」）
                if (cells.size == 1) {
                    val cell = cells.first()
                    if (cell is JsonObject && !containsBoundField(cell)) {
                        val heading = extractPureLabelText(cell)
                        if (!heading.isNullOrBlank() && heading.length <= 24) {
                            val secKey = "__sec_${out.size}"
                            out += BpmField(
                                key = secKey,
                                label = cleanLabel(heading),
                                kind = BpmFieldKind.SECTION,
                                componentType = "Section",
                            )
                            return
                        }
                    }
                }

                var pendingLabel: String? = null
                var pendingRequired = false

                for (cell in cells) {
                    if (cell !is JsonObject) continue
                    val hasField = containsBoundField(cell)
                    if (!hasField) {
                        val text = extractPureLabelText(cell)
                        if (!text.isNullOrBlank()) {
                            pendingRequired = text.contains('*') || text.contains('＊')
                            pendingLabel = cleanLabel(text)
                        } else {
                            // 某些单元格内部嵌套子元素，但无文本也无绑定字段，直接跳过
                            walkElement(cell)
                        }
                    } else {
                        walkObject(cell, inheritedLabel = pendingLabel, inheritedRequired = pendingRequired)
                        pendingLabel = null
                        pendingRequired = false
                    }
                }
            }

            fun walkObject(
                node: JsonObject,
                inheritedLabel: String? = null,
                inheritedRequired: Boolean = false,
            ) {
                val compType = (node.str("name")
                    ?: node.str("type")
                    ?: node.str("component")
                    ?: node.str("componentName")
                    ?: "").trim()
                val compLower = compType.lowercase()
                val props = (node["props"] as? JsonObject)
                    ?: (node["attrs"] as? JsonObject)
                    ?: (node["options"] as? JsonObject)

                if (isHidden(props)) return

                if (compLower == "tr" || compLower == "tablerow") {
                    walkTableRow(node)
                    return
                }

                // 容器/布局节点：向子节点递归
                if (isContainerType(compLower)) {
                    val sectionTitle = props?.str("title")
                        ?: props?.str("componentTitle")
                        ?: node.str("title")
                    if ((compLower == "card" || compLower == "collapsepanel" || compLower == "section" || compLower == "group") &&
                        !sectionTitle.isNullOrBlank() &&
                        sectionTitle.length <= 24
                    ) {
                        out += BpmField(
                            key = "__sec_${out.size}",
                            label = cleanLabel(sectionTitle),
                            kind = BpmFieldKind.SECTION,
                            componentType = compType,
                        )
                    }
                    childElements(node).forEach { child ->
                        walkElement(child, inheritedLabel = inheritedLabel, inheritedRequired = inheritedRequired)
                    }
                    return
                }

                val fieldKey = (props?.str("name")
                    ?: props?.str("field")
                    ?: props?.str("fieldName")
                    ?: props?.str("vModel")
                    ?: props?.str("model")
                    ?: node.str("fieldName")
                    ?: "").trim()

                // 纯展示标签或无绑定字段的未知节点：若含子节点则继续遍历
                if (fieldKey.isEmpty()) {
                    val unsupportedKind = classifyUnsupported(compLower)
                    if (unsupportedKind != null) {
                        val label = resolveLabel(node, props, inheritedLabel, fallback = unsupportedKind)
                        out += BpmField(
                            key = "__unsupported_${out.size}",
                            label = label,
                            kind = BpmFieldKind.UNSUPPORTED,
                            componentType = compType.ifBlank { unsupportedKind },
                        )
                        return
                    }
                    val children = childElements(node)
                    if (children.isNotEmpty()) {
                        children.forEach { walkElement(it, inheritedLabel, inheritedRequired) }
                    }
                    return
                }

                if (!seenKeys.add(fieldKey)) return

                val label = resolveLabel(node, props, inheritedLabel, fallback = fieldKey)
                val required = isRequired(props) || inheritedRequired
                val readOnly = isReadOnly(props)
                val placeholder = props?.str("placeholder").orEmpty()
                val options = extractOptions(props)
                val dateFormat = props?.str("format") ?: props?.str("valueFormat") ?: ""
                val value = lookupValue(fieldKey, props)

                val rawKind = classifyFieldKind(
                    compLower = compLower,
                    props = props,
                    readOnly = readOnly,
                    options = options,
                    dateFormat = dateFormat,
                )
                val (kind, finalOptions) = refineFieldSemantics(
                    key = fieldKey,
                    label = label,
                    value = value,
                    kind = rawKind,
                    options = options,
                    explicitReadOnly = readOnly,
                )

                out += BpmField(
                    key = fieldKey,
                    label = label,
                    kind = kind,
                    value = value,
                    required = required && kind != BpmFieldKind.READONLY && kind != BpmFieldKind.UNSUPPORTED,
                    placeholder = placeholder,
                    options = finalOptions,
                    componentType = compType,
                    dateFormat = dateFormat,
                )
            }
        }

        walker.walkElement(nodes)
        return out
    }

    /**
     * 当 `forms/config` 未返回或解析不出组件树时，兜底直接把 `tasks/form/json` 里的有效字段渲染为原生表单项。
     */
    fun synthesizeFieldsFromPrefill(prefilledValues: Map<String, String>): List<BpmField> {
        if (prefilledValues.isEmpty()) return emptyList()
        return prefilledValues.entries
            .filter { (k, _) ->
                val lower = k.lowercase()
                !lower.startsWith("wf_") &&
                    !lower.startsWith("sys_") &&
                    lower !in SYSTEM_META_KEYS
            }
            .map { (k, v) ->
                val label = humanizeFallbackKey(k)
                val (kind, opts) = refineFieldSemantics(
                    key = k,
                    label = label,
                    value = v,
                    kind = BpmFieldKind.TEXT,
                    options = emptyList(),
                    explicitReadOnly = false,
                )
                BpmField(
                    key = k,
                    label = label,
                    kind = kind,
                    value = v,
                    options = opts,
                    componentType = "FallbackField",
                )
            }
    }

    /**
     * 解析 `processes/tasks/node/nodeAndUsers` 的审批节点与可选审批人。
     */
    fun parseApprovers(raw: String): List<BpmApproverOption> {
        val root = parseObject(raw) ?: return emptyList()
        val data = root["data"] ?: root
        val results = mutableListOf<BpmApproverOption>()
        val seen = mutableSetOf<String>()

        fun emit(nodeId: String, nodeName: String, userId: String, userName: String, actionId: String) {
            if (nodeId.isBlank() && userId.isBlank()) return
            val sig = "$nodeId|$userId"
            if (!seen.add(sig)) return
            results += BpmApproverOption(
                nodeId = nodeId,
                nodeName = nodeName,
                userId = userId,
                userName = userName,
                actionId = actionId,
            )
        }

        fun scanNodeObj(obj: JsonObject, defaultNodeId: String = "", defaultNodeName: String = "", defaultActionId: String = "") {
            val nodeId = obj.str("nodeId")
                ?: obj.str("nextNodeId")
                ?: obj.str("id")
                ?: defaultNodeId
            val nodeName = obj.str("nodeName")
                ?: obj.str("nextNodeName")
                ?: obj.str("name")
                ?: defaultNodeName
            val actionId = obj.str("actionId") ?: defaultActionId

            val usersArr = (obj["userList"] as? JsonArray)
                ?: (obj["users"] as? JsonArray)
                ?: (obj["nextUserList"] as? JsonArray)
                ?: (obj["approvers"] as? JsonArray)

            if (usersArr != null && usersArr.isNotEmpty()) {
                for (u in usersArr) {
                    val uObj = u as? JsonObject ?: continue
                    val uid = uObj.str("userId")
                        ?: uObj.str("userid")
                        ?: uObj.str("id")
                        ?: uObj.str("account")
                        ?: uObj.str("value")
                        ?: ""
                    val uName = uObj.str("userName")
                        ?: uObj.str("username")
                        ?: uObj.str("name")
                        ?: uObj.str("label")
                        ?: uid
                    emit(nodeId, nodeName, uid, uName, actionId)
                }
                return
            }

            val directUserId = obj.str("userId") ?: obj.str("nextUserId") ?: obj.str("nextUserList")
            val directUserName = obj.str("userName") ?: obj.str("nextUserName") ?: directUserId.orEmpty()
            if (!directUserId.isNullOrBlank()) {
                emit(nodeId, nodeName, directUserId, directUserName, actionId)
            } else if (nodeId.isNotBlank() && nodeName.isNotBlank()) {
                emit(nodeId, nodeName, "", "", actionId)
            }
        }

        when (data) {
            is JsonArray -> data.forEach { (it as? JsonObject)?.let { o -> scanNodeObj(o) } }
            is JsonObject -> {
                val listKeys = listOf("nodeList", "nodes", "nextNodes", "nextNodeList", "rows", "list")
                var foundList = false
                for (lk in listKeys) {
                    val arr = data[lk] as? JsonArray ?: continue
                    foundList = true
                    arr.forEach { (it as? JsonObject)?.let { o -> scanNodeObj(o) } }
                }
                if (!foundList) {
                    scanNodeObj(data)
                }
            }
            else -> Unit
        }
        return results
    }

    /**
     * 构造提交给 `/restfulBpm/bpm/rest/processes/tasks/route/goto/run` 的表单键值对。
     * 线上奕搭 BPM 前端通过 `qs.stringify` 以 `application/x-www-form-urlencoded` 提交。
     */
    fun buildSubmitFormFields(
        form: BpmLeaveForm,
        values: Map<String, String>,
        selectedApprover: BpmApproverOption? = null,
        remark: String = "",
    ): Map<String, String> {
        val merged = LinkedHashMap<String, String>()
        merged.putAll(form.initialValues)
        values.forEach { (k, v) ->
            if (!k.startsWith("__")) merged[k] = v
        }

        val actionId = selectedApprover?.actionId?.ifBlank { null } ?: form.actionId
        val nextNodeId = selectedApprover?.nodeId?.ifBlank { null } ?: form.nextNodeId
        val nextUserList = selectedApprover?.userId?.ifBlank { null } ?: form.nextUserList

        val keywords = mapOf(
            "docUnid" to form.docUnid,
            "processId" to form.processId,
            "actionId" to actionId,
            "nextNodeId" to nextNodeId,
            "nextUserList" to nextUserList,
            "remark" to remark.trim(),
        )

        val ordered = LinkedHashMap<String, String>()
        merged.forEach { (k, v) ->
            if (k !in PROCESS_KEYWORDS) ordered[k] = v
        }
        PROCESS_KEYWORDS.forEach { key ->
            val v = keywords[key].orEmpty()
            if (v.isNotEmpty() || key == "processId" || key == "docUnid") {
                ordered[key] = v
            }
        }
        return ordered
    }

    /**
     * 构造提交载荷的 JSON 字符串（便于单测与调试检查）。
     */
    fun buildSubmitPayload(
        form: BpmLeaveForm,
        values: Map<String, String>,
        selectedApprover: BpmApproverOption? = null,
        remark: String = "",
    ): String {
        val fields = buildSubmitFormFields(form, values, selectedApprover, remark)
        val obj = buildJsonObject {
            fields.forEach { (k, v) -> put(k, v) }
        }
        return obj.toString()
    }

    // ── Internal helpers ─────────────────────────────────────────────────────

    private fun resolveDesignerTree(root: JsonElement): JsonElement? {
        if (root is JsonArray) return root
        val obj = root as? JsonObject ?: return null
        val data = obj["data"]
        val candidates = listOfNotNull(
            obj["FORMDESIGNERCONFIG"],
            obj["formDesignerConfig"],
            (data as? JsonObject)?.get("FORMDESIGNERCONFIG"),
            (data as? JsonObject)?.get("formDesignerConfig"),
            (data as? JsonObject)?.get("config"),
            (data as? JsonObject)?.get("fields"),
            (data as? JsonObject)?.get("children"),
            data as? JsonArray,
            data as? JsonPrimitive,
            obj["children"] as? JsonArray,
        )
        for (c in candidates) {
            when (c) {
                is JsonArray -> return c
                is JsonObject -> if (c.containsKey("children") || c.containsKey("name")) return c
                is JsonPrimitive -> {
                    val str = c.contentOrNull?.trim().orEmpty()
                    if (str.startsWith("[") || str.startsWith("{")) {
                        val parsed = runCatching { parserJson.parseToJsonElement(str) }.getOrNull()
                        if (parsed != null) return parsed
                    }
                }
            }
        }
        return null
    }

    private fun unwrapDataObject(root: JsonObject): JsonObject {
        val data = root["data"]
        return when (data) {
            is JsonObject -> data
            is JsonPrimitive -> {
                val txt = data.contentOrNull?.trim().orEmpty()
                if (txt.startsWith("{")) parseObject(txt) ?: root else root
            }
            else -> root
        }
    }

    private fun extractFirstActionId(payload: JsonObject): String? {
        val listKeys = listOf("buttonList", "buttons", "routeList", "routes", "actions")
        for (k in listKeys) {
            val arr = payload[k] as? JsonArray ?: continue
            val preferred = arr.mapNotNull { it as? JsonObject }.firstOrNull { btn ->
                val name = (btn.str("name") ?: btn.str("buttonName") ?: btn.str("title") ?: "")
                name.contains("提交") || name.contains("办理") || name.contains("发送") || name.contains("确定")
            } ?: arr.firstOrNull() as? JsonObject
            val id = preferred?.str("actionId")
                ?: preferred?.str("id")
                ?: preferred?.str("buttonId")
            if (!id.isNullOrBlank()) return id
        }
        return null
    }

    private fun collectScalars(obj: JsonObject, target: MutableMap<String, String>) {
        for ((k, v) in obj) {
            when (v) {
                is JsonPrimitive -> {
                    if (v !is JsonNull) {
                        val text = v.contentOrNull
                        if (text != null) target[k] = text
                    }
                }
                else -> Unit
            }
        }
    }

    private fun childElements(node: JsonObject): List<JsonElement> {
        val out = mutableListOf<JsonElement>()
        val keys = listOf("children", "rows", "cols", "columns", "list", "items", "panes", "tabs")
        for (k in keys) {
            val el = node[k] ?: continue
            when (el) {
                is JsonArray -> out.addAll(el)
                is JsonObject -> out.add(el)
                else -> Unit
            }
        }
        return out
    }

    private fun containsBoundField(node: JsonElement): Boolean = when (node) {
        is JsonArray -> node.any { containsBoundField(it) }
        is JsonObject -> {
            val props = (node["props"] as? JsonObject) ?: (node["attrs"] as? JsonObject)
            val compLower = (node.str("name") ?: node.str("type") ?: "").lowercase()
            val hasKey = !isContainerType(compLower) &&
                (!props?.str("name").isNullOrBlank() ||
                    !props?.str("field").isNullOrBlank() ||
                    !props?.str("fieldName").isNullOrBlank() ||
                    !props?.str("vModel").isNullOrBlank() ||
                    !node.str("fieldName").isNullOrBlank())
            hasKey || classifyUnsupported(compLower) != null || childElements(node).any { containsBoundField(it) }
        }
        else -> false
    }

    private fun extractPureLabelText(node: JsonElement): String? {
        val parts = mutableListOf<String>()
        fun collect(el: JsonElement) {
            when (el) {
                is JsonArray -> el.forEach(::collect)
                is JsonObject -> {
                    val comp = (el.str("name") ?: el.str("type") ?: "").lowercase()
                    val props = el["props"] as? JsonObject
                    if (comp in setOf("label", "text", "span", "title", "htmltext", "statictext", "p", "h1", "h2", "h3", "h4")) {
                        val txt = props?.str("children")
                            ?: props?.str("text")
                            ?: props?.str("content")
                            ?: props?.str("value")
                            ?: props?.str("label")
                            ?: props?.str("componentTitle")
                            ?: props?.str("title")
                            ?: el.str("text")
                            ?: el.str("title")
                        if (!txt.isNullOrBlank()) parts += txt
                    } else if (comp == "td" || comp == "th") {
                        val direct = props?.str("children")
                            ?: props?.str("text")
                            ?: props?.str("content")
                            ?: el.str("text")
                        if (!direct.isNullOrBlank()) parts += direct
                    }
                    childElements(el).forEach(::collect)
                }
                else -> Unit
            }
        }
        collect(node)
        return parts.joinToString("").trim().takeIf { it.isNotBlank() }
    }

    private fun resolveLabel(
        node: JsonObject,
        props: JsonObject?,
        inheritedLabel: String?,
        fallback: String,
    ): String {
        val raw = props?.str("componentTitle")
            ?: props?.str("label")
            ?: props?.str("title")
            ?: inheritedLabel
            ?: node.str("title")
            ?: fallback
        return cleanLabel(raw).ifBlank { fallback }
    }

    private fun cleanLabel(raw: String): String =
        raw.replace(Regex("<[^>]+>"), "")
            .replace("\u00A0", " ")
            .trim()
            .trimStart('*', '＊')
            .trimEnd(':', '：', '*', '＊')
            .trim()

    private fun isContainerType(compLower: String): Boolean = compLower in setOf(
        "tablelayout", "table", "tbody", "thead", "tfoot", "td", "th",
        "grid", "row", "col", "card", "cardlayout", "collapse", "collapsepanel",
        "tabs", "tabpane", "form", "formitem", "div", "container",
        "section", "group", "panel", "flex", "space", "layout", "wrapper",
        "inlinelayout", "h5pageswiper", "repeater",
    )

    private fun classifyUnsupported(compLower: String): String? = when {
        compLower.contains("dynamictable") ||
            compLower.contains("subtable") ||
            compLower.contains("subform") ||
            compLower == "taskdispatchtable" ||
            compLower == "luckyexcel" ||
            compLower == "univerdataexcel" -> "明细子表"
        compLower.contains("upload") || compLower.contains("attachment") || compLower.contains("file") -> "附件上传"
        compLower.contains("signature") || compLower.contains("handsign") || compLower.contains("stamp") -> "手写签名"
        compLower.contains("geolocation") || compLower == "location" || compLower.contains("map") -> "定位签到"
        compLower.contains("scancode") || compLower.contains("qrcode") -> "扫码组件"
        compLower == "selwenhao" -> "文号选择"
        else -> null
    }

    private fun classifyFieldKind(
        compLower: String,
        props: JsonObject?,
        readOnly: Boolean,
        options: List<BpmOption>,
        dateFormat: String,
    ): BpmFieldKind {
        if (classifyUnsupported(compLower) != null) return BpmFieldKind.UNSUPPORTED
        if (readOnly || compLower in setOf("currentdate", "numbertext", "serialnumber")) {
            return BpmFieldKind.READONLY
        }

        val propType = (props?.str("type") ?: props?.str("inputType") ?: "").lowercase()
        val minRows = props?.int("minRows") ?: props?.int("rows") ?: 1
        val multiple = props?.bool("multiple") == true ||
            props?.str("mode")?.lowercase() in setOf("multiple", "tags")

        return when {
            compLower.contains("textarea") ||
                compLower.contains("multiline") ||
                compLower == "ueditor" ||
                propType == "textarea" ||
                minRows > 1 ->
                BpmFieldKind.MULTILINE

            compLower.contains("number") || compLower == "counter" || compLower == "rate" || propType == "number" ->
                BpmFieldKind.NUMBER

            compLower.contains("timepicker") || compLower == "time" || propType == "time" ->
                BpmFieldKind.TIME

            compLower.contains("datetime") ||
                (compLower.contains("date") && (
                    propType.contains("datetime") ||
                        props?.bool("showTime") == true ||
                        dateFormat.contains("HH", ignoreCase = true) ||
                        dateFormat.contains("mm")
                    )) ->
                BpmFieldKind.DATETIME

            compLower.contains("date") || propType == "date" ->
                BpmFieldKind.DATE

            compLower.contains("switch") || compLower.contains("toggle") ->
                BpmFieldKind.SWITCH

            compLower.contains("checkbox") ->
                if (options.size > 1 || compLower.contains("group")) BpmFieldKind.MULTI_SELECT else BpmFieldKind.SWITCH

            compLower.contains("select") ||
                compLower.contains("selector") ||
                compLower.contains("radio") ||
                compLower.contains("dropdown") ||
                compLower.contains("cascader") ->
                if (multiple) BpmFieldKind.MULTI_SELECT else BpmFieldKind.SELECT

            else -> BpmFieldKind.TEXT
        }
    }

    private fun extractOptions(props: JsonObject?): List<BpmOption> {
        if (props == null) return emptyList()
        val candidate = props["options"]
            ?: props["dataSource"]
            ?: props["dictList"]
            ?: props["items"]
            ?: return emptyList()
        return parseOptionsElement(candidate)
    }

    private fun parseOptionsElement(el: JsonElement): List<BpmOption> = when (el) {
        is JsonArray -> el.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    BpmOption(label = it, value = it)
                }
                is JsonObject -> {
                    val value = item.str("value")
                        ?: item.str("key")
                        ?: item.str("code")
                        ?: item.str("id")
                        ?: item.str("label")
                        ?: item.str("name")
                        ?: return@mapNotNull null
                    val label = item.str("label")
                        ?: item.str("text")
                        ?: item.str("name")
                        ?: item.str("title")
                        ?: value
                    BpmOption(label = label, value = value)
                }
                else -> null
            }
        }
        is JsonPrimitive -> {
            val s = el.contentOrNull?.trim().orEmpty()
            if (s.startsWith("[")) {
                runCatching { parseOptionsElement(parserJson.parseToJsonElement(s)) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
        }
        is JsonObject -> {
            // 远程数据源描述对象（例如 {"type":"form","formNumber":"..."}）不伪造选项
            val embedded = el["options"] ?: el["list"] ?: el["data"]
            if (embedded is JsonArray) parseOptionsElement(embedded) else emptyList()
        }
    }

    private fun isRequired(props: JsonObject?): Boolean {
        if (props == null) return false
        if (props.bool("required") == true || props.bool("isRequired") == true) return true
        val rules = props["rules"] as? JsonArray
        if (rules != null && rules.any { (it as? JsonObject)?.bool("required") == true }) return true
        return false
    }

    private fun isReadOnly(props: JsonObject?): Boolean {
        if (props == null) return false
        if (props.bool("readOnly") == true ||
            props.bool("readonly") == true ||
            props.bool("disabled") == true ||
            props.bool("isReadOnly") == true ||
            props.bool("editable") == false
        ) {
            return true
        }
        val status = props.str("fieldStatus")?.lowercase() ?: props.str("status")?.lowercase()
        return status in setOf("readonly", "view", "disabled")
    }

    private fun isHidden(props: JsonObject?): Boolean {
        if (props == null) return false
        if (props.bool("hidden") == true ||
            props.bool("visible") == false ||
            props.bool("show") == false ||
            props.bool("isHidden") == true
        ) {
            return true
        }
        val status = props.str("fieldStatus")?.lowercase() ?: props.str("display")?.lowercase()
        return status in setOf("hidden", "none")
    }

    /**
     * 按中文标签与字段键语义智能升级控件类型，避免设计器漏配控件时退化成满屏同款文本框：
     * - 已有预填值的学生档案项自动归为只读信息条；
     * - 请假类型/是否离校自动转为胶囊选择与开关；
     * - 起止时间/日期、天数、事由分别升级为原生时间选择器、数字与多行输入框。
     */
    internal fun refineFieldSemantics(
        key: String,
        label: String,
        value: String,
        kind: BpmFieldKind,
        options: List<BpmOption>,
        explicitReadOnly: Boolean,
    ): Pair<BpmFieldKind, List<BpmOption>> {
        if (kind == BpmFieldKind.UNSUPPORTED || kind == BpmFieldKind.SECTION) return kind to options
        val lowerKey = key.lowercase()
        val cleanLbl = label.trim()

        // 1. 已有预填值的学生固定档案字段自动收拢为只读摘要卡
        if (!explicitReadOnly && value.isNotBlank() && kind == BpmFieldKind.TEXT) {
            val isProfileField = PROFILE_LABEL_HINTS.any { cleanLbl.contains(it) } ||
                lowerKey in PROFILE_KEY_HINTS
            val isPhoneOrAddress = cleanLbl.contains("电话") || cleanLbl.contains("手机") ||
                cleanLbl.contains("去向") || cleanLbl.contains("地址") || cleanLbl.contains("紧急")
            if (isProfileField && !isPhoneOrAddress) {
                return BpmFieldKind.READONLY to options
            }
        }

        // 2. 请假类型在设计器使用远程字典导致 options 为空时，补充校园高频预设选项
        if ((kind == BpmFieldKind.SELECT || kind == BpmFieldKind.TEXT) &&
            options.isEmpty() &&
            (cleanLbl.contains("请假类型") || cleanLbl.contains("假别") || lowerKey in setOf("qjlx", "leavetype"))
        ) {
            return BpmFieldKind.SELECT to DEFAULT_LEAVE_TYPE_OPTIONS
        }

        val isLongReasonField = cleanLbl.contains("事由") || cleanLbl.contains("原因") || cleanLbl.contains("理由") ||
            cleanLbl.contains("详情") || cleanLbl.contains("情况说明") || cleanLbl.contains("详细说明") ||
            lowerKey.contains("reason") || lowerKey.contains("qjyy") || lowerKey.contains("qjsy")
        val looksNumber = cleanLbl.contains("天数") || cleanLbl.contains("时长") || cleanLbl.contains("小时") ||
            lowerKey.contains("qjts") || lowerKey.contains("days") || lowerKey.contains("leavedays")

        // 2.5 服务端设计器常把去向/目的地/备注/地址等短字段配成 Textarea，非长事由统一收敛为单行输入
        if (kind == BpmFieldKind.MULTILINE && !isLongReasonField) {
            return (if (looksNumber) BpmFieldKind.NUMBER else BpmFieldKind.TEXT) to options
        }

        if (kind != BpmFieldKind.TEXT) return kind to options

        // 3. 退化为 TEXT 的语义控件智能纠正
        val looksYesNo = cleanLbl.startsWith("是否") || cleanLbl.contains("离校") && cleanLbl.contains("否")
        if (looksYesNo) return BpmFieldKind.SWITCH to options

        val looksDateTime = cleanLbl.contains("开始时间") || cleanLbl.contains("结束时间") ||
            cleanLbl.contains("请假时间") || cleanLbl.contains("返校时间") || cleanLbl.contains("离校时间") ||
            lowerKey.contains("kssj") || lowerKey.contains("jssj") || lowerKey.contains("starttime") || lowerKey.contains("endtime")
        if (looksDateTime) return BpmFieldKind.DATETIME to options

        val looksDate = cleanLbl.contains("日期") || lowerKey.contains("date") || lowerKey.endsWith("rq")
        if (looksDate) return BpmFieldKind.DATE to options

        val looksTime = cleanLbl.contains("时间") || lowerKey.contains("time") || lowerKey.endsWith("sj")
        if (looksTime) return (if (value.contains(":")) BpmFieldKind.DATETIME else BpmFieldKind.DATE) to options

        if (isLongReasonField) return BpmFieldKind.MULTILINE to options

        if (looksNumber) return BpmFieldKind.NUMBER to options

        return kind to options
    }

    private val PROFILE_LABEL_HINTS = listOf(
        "姓名", "学号", "申请人", "学院", "系部", "院系", "专业", "班级", "年级",
        "辅导员", "班主任", "性别", "申请日期", "申请时间", "填报日期", "单号", "流水号",
    )
    private val PROFILE_KEY_HINTS = setOf(
        "xm", "name", "sqr", "studentname", "xh", "stuno", "studentno", "userid",
        "xy", "college", "dept", "sqbm", "zy", "major", "bj", "classname", "class",
        "nj", "grade", "fdy", "xb", "sex", "sqrq", "sqsj",
    )
    private val DEFAULT_LEAVE_TYPE_OPTIONS = listOf(
        BpmOption("事假", "事假"),
        BpmOption("病假", "病假"),
        BpmOption("公假", "公假"),
        BpmOption("其他", "其他"),
    )

    private fun humanizeFallbackKey(key: String): String = when (key.lowercase()) {
        "xm", "name", "sqr", "studentname" -> "姓名"
        "xh", "stuno", "studentno", "userid" -> "学号"
        "xy", "college", "dept", "sqbm" -> "学院 / 部门"
        "zy", "major" -> "专业"
        "bj", "classname", "class" -> "班级"
        "dh", "lxdh", "phone", "mobile", "tel" -> "联系电话"
        "qjlx", "leavetype", "type" -> "请假类型"
        "kssj", "starttime", "startdate", "qjkssj" -> "开始时间"
        "jssj", "endtime", "enddate", "qjjssj" -> "结束时间"
        "qjts", "days", "leavedays" -> "请假天数"
        "qjyy", "qjsy", "reason", "leavereason" -> "请假原因"
        "qx", "destination", "qjqx" -> "外出地点 / 去向"
        "jjlxr", "emergencycontact" -> "紧急联系人"
        "jjlxdh", "emergencyphone" -> "紧急联系电话"
        else -> key
    }

    private fun parseObject(raw: String): JsonObject? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching { parserJson.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull
            ?: (this[key] as? JsonPrimitive)?.contentOrNull?.lowercase()?.let {
                when (it) {
                    "true", "1", "yes" -> true
                    "false", "0", "no" -> false
                    else -> null
                }
            }

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
}
