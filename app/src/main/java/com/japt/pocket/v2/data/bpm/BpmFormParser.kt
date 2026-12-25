package com.japt.pocket.v2.data.bpm

import com.japt.pocket.v2.core.json.AppJson

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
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

    private val parserJson = AppJson.Lenient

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
        // 移动学工 / EasyUI BPM 流程引擎内部元数据键（绝不作为表单输入框泄漏给学生）
        "currentnodetoolbar", "isnewdocflag", "orunid", "actionnodename",
        "currentnodeconfig", "processmodconfig", "applylimitmsg", "nextnodeconfig",
        "isbackflag", "reassignmentflag", "currentuserdoc", "_t", "taskareainform",
        "remarkontop", "showsecondcopyto", "isfirstnodeflag", "actionusername",
        "usesignimage", "nextnodeconditionexpression", "appid", "copyuserlist",
        "docstatus", "isarchive", "issavedoc", "flowstatus", "nodeid", "nodename",
        "toolbar", "toolbarhtml", "toolbarid", "toolbarname", "userid", "orgid",
        "username", "token", "tokenid", "csrftoken", "csrftimestamp", "clienttype",
        "isexistmuitlayout", "rwid", "jdid", "lcid", "lcsqid", "lcslid", "bdid",
        "flid", "pkid", "sqdxid", "stsqzjid", "pcid",
    )

    private val ENGINE_KEY_SUFFIXES = listOf(
        "flag", "config", "toolbar", "expression", "html", "unid", "limitmsg",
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
        if (httpCode == 302 || httpCode == 401 || httpCode == 403) return true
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
                    // 保留服务端 required 标记：只读/不支持控件即便不可编辑，也必须能被提交前审计识别，不能静默清掉。
                    required = required,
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
     * 仅从预填值中提取可识别的真实业务字段，用于纯解析/诊断兜底，**不包含** designer 元数据
     * （必填、只读、附件、子表等），不能作为完整可提交 schema。`BpmClient.loadLeaveForm`
     * 在 `forms/config` 获取失败或解析为空时显式失败，不再使用本方法兜底提交。
     * 仍严格拦截 EasyUI / 移动学工 BPM 引擎内部元数据键，防止出现未翻译英文输入框。
     */
    fun synthesizeFieldsFromPrefill(prefilledValues: Map<String, String>): List<BpmField> {
        if (prefilledValues.isEmpty()) return emptyList()
        return prefilledValues.entries
            .filter { (k, v) -> isSafeBusinessPrefillEntry(k, v) }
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

    private fun isSafeBusinessPrefillEntry(key: String, value: String): Boolean {
        val trimmedKey = key.trim()
        if (trimmedKey.isEmpty()) return false
        val lower = trimmedKey.lowercase()
        if (lower.startsWith("_") ||
            lower.startsWith("wf_") ||
            lower.startsWith("sys_") ||
            lower.startsWith("bpm_") ||
            lower in SYSTEM_META_KEYS ||
            ENGINE_KEY_SUFFIXES.any { lower.endsWith(it) }
        ) {
            return false
        }
        val trimmedVal = value.trim()
        // 排除序列化 JSON 数组/对象与 HTML 片段（常见于 currentNodeToolbar / currentNodeConfig 等引擎字段）
        if ((trimmedVal.startsWith("{") && trimmedVal.endsWith("}")) ||
            (trimmedVal.startsWith("[") && trimmedVal.endsWith("]")) ||
            trimmedVal.contains("<a ") ||
            trimmedVal.contains("</div>") ||
            trimmedVal.contains("easyui-")
        ) {
            return false
        }
        // 只保留本身含中文或已在业务字典中明确翻译的字段，绝不把未知的英文 camelCase 引擎键透出到界面
        val humanized = humanizeFallbackKey(trimmedKey)
        return containsCjk(humanized)
    }

    // ── 移动学工（/ydxg sm-bpm-expansion + sm-dynamic-form）原生表单解析与载荷构造 ──

    data class YdxgFormMeta(
        val docUnid: String = "",
        val processId: String = "",
        val appId: String = "",
        val status: String = "",
        val isNewDocFlag: String = "true",
        val isFirstNodeFlag: String = "true",
        val currentNodeId: String = "",
        val currentNodeName: String = "",
        val actionId: String = "EndUserTask",
        val nextNodes: List<YdxgNextNodeMeta> = emptyList(),
        val approvers: List<BpmApproverOption> = emptyList(),
    )

    data class YdxgProcessParams(
        val code: String = "",
        val ended: Boolean = false,
        val formId: String = "",
        val processTitle: String = "",
        val objId: String = "",
        val pkid: String = "",
        val lcid: String = "",
        val lcsqid: String = "",
        val pcid: String = "",
        val rwid: String = "",
        val jdid: String = "",
        val jdLcid: String = "",
        val fzbdsjjk: String = "",
        val processApplyInfoJson: String = "{}",
    )

    data class YdxgRemoteOptionSpec(
        val fieldKey: String,
        val sign: String,
        val baseUrl: String,
        val otherUrl: String,
        val isCascader: Boolean,
    )

    data class YdxgRemotePrefillSpec(
        val fieldKey: String,
        val jkUrl: String,
        val valueField: String,
        val textField: String,
    )

    data class YdxgParsedFieldItem(
        val field: BpmField,
        val meta: YdxgFieldMeta,
        val remoteOption: YdxgRemoteOptionSpec? = null,
        val remotePrefill: YdxgRemotePrefillSpec? = null,
    )

    /** 判断 `processes/tasks/form/json` 响应是否属于移动学工（`ydxg` / `sm-bpm-expansion`）引擎。 */
    fun looksLikeYdxgBpmPayload(raw: String): Boolean {
        val root = parseObject(raw) ?: return false
        val payload = unwrapDataObject(root)
        val hasDesigner = payload["FORMDESIGNERCONFIG"] != null ||
            payload["formDesignerConfig"] != null ||
            !payload.str("WF_FormNumber").isNullOrBlank() ||
            !payload.str("formNumber").isNullOrBlank()
        if (hasDesigner) return false
        return payload.containsKey("currentNodeConfig") ||
            payload.containsKey("currentNodeToolbar") ||
            payload.containsKey("nextNodeConfig") ||
            payload.containsKey("isNewDocFlag")
    }

    fun parseYdxgFormMeta(
        data: JsonElement?,
        fallbackProcessId: String,
        fallbackDocUnid: String,
    ): YdxgFormMeta {
        val root = data as? JsonObject ?: return YdxgFormMeta(
            docUnid = fallbackDocUnid,
            processId = fallbackProcessId,
        )
        val payload = unwrapDataObject(root)
        val docUnid = payload.str("docUnid") ?: fallbackDocUnid
        val processId = payload.str("processId") ?: fallbackProcessId
        val isNewDocFlag = payload.str("isNewDocFlag") ?: "false"
        val isFirstNodeFlag = payload.str("isFirstNodeFlag") ?: isNewDocFlag
        val appId = payload.str("appId").orEmpty()
        val status = payload.str("status").orEmpty()

        val curNodeObj = payload.str("currentNodeConfig")?.let(::parseObject)
        val currentNodeId = curNodeObj?.str("NODEID") ?: payload.str("currentNodeId").orEmpty()
        val currentNodeName = curNodeObj?.str("NODENAME") ?: payload.str("currentNodeName").orEmpty()

        val actionId = extractYdxgActionId(payload.str("currentNodeToolbar")) ?: "EndUserTask"

        val nextNodes = mutableListOf<YdxgNextNodeMeta>()
        val approvers = mutableListOf<BpmApproverOption>()
        val nextArr = payload["nextNodeConfig"]?.let { el ->
            when (el) {
                is JsonArray -> el
                is JsonPrimitive -> el.contentOrNull?.trim()
                    ?.takeIf { it.startsWith("[") }
                    ?.let { runCatching { parserJson.parseToJsonElement(it) as? JsonArray }.getOrNull() }
                else -> null
            }
        }
        nextArr?.forEach { el ->
            val obj = el as? JsonObject ?: return@forEach
            val nodeId = obj.str("NODEID") ?: obj.str("nodeId") ?: return@forEach
            val nodeName = obj.str("NodeName_Router")
                ?: obj.str("NODENAME")
                ?: obj.str("nodeName")
                ?: nodeId
            val initType = obj.str("initType").orEmpty()
            val endBizId = obj.str("ENDBUSINESSID").orEmpty()
            nextNodes += YdxgNextNodeMeta(
                nodeId = nodeId,
                nodeName = nodeName,
                initType = initType,
                endBusinessId = endBizId,
            )
            val usersArr = (obj["userList"] as? JsonArray)
                ?: (obj["users"] as? JsonArray)
                ?: (obj["NODEUSERS"] as? JsonArray)
            if (usersArr != null && usersArr.isNotEmpty()) {
                usersArr.forEach { u ->
                    val uObj = u as? JsonObject ?: return@forEach
                    val uid = uObj.str("userId") ?: uObj.str("USERID") ?: uObj.str("id").orEmpty()
                    val uName = uObj.str("userName") ?: uObj.str("USERNAME") ?: uObj.str("name") ?: uid
                    if (uid.isNotBlank()) {
                        approvers += BpmApproverOption(
                            nodeId = nodeId,
                            nodeName = nodeName,
                            userId = uid,
                            userName = uName,
                            actionId = actionId,
                        )
                    }
                }
            } else {
                approvers += BpmApproverOption(
                    nodeId = nodeId,
                    nodeName = nodeName,
                    userId = "",
                    userName = "",
                    actionId = actionId,
                )
            }
        }

        return YdxgFormMeta(
            docUnid = docUnid,
            processId = processId,
            appId = appId,
            status = status,
            isNewDocFlag = isNewDocFlag,
            isFirstNodeFlag = isFirstNodeFlag,
            currentNodeId = currentNodeId,
            currentNodeName = currentNodeName,
            actionId = actionId,
            nextNodes = nextNodes,
            approvers = approvers,
        )
    }

    private fun extractYdxgActionId(toolbarRaw: String?): String? {
        val raw = toolbarRaw?.trim().orEmpty()
        if (!raw.startsWith("[")) return null
        val arr = runCatching { parserJson.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return null
        val toolbarIds = arr.mapNotNull { (it as? JsonObject)?.str("TOOLBARID") }
        return when {
            "BU1001" in toolbarIds -> "EndUserTask"
            "BU1026" in toolbarIds -> "GoToArchived"
            "BU1022" in toolbarIds -> "GoToSaveDoc"
            else -> null
        }
    }

    fun parseYdxgProcessParams(data: JsonElement?): YdxgProcessParams? {
        val obj = data as? JsonObject ?: return null
        val processInfo = obj["processInfo"] as? JsonObject
        val nodeFormInfo = obj["nodeFormInfo"] as? JsonObject
        val applyInfo = obj["processApplyInfo"] as? JsonObject
        val jdInfo = obj["jdInfo"] as? JsonObject
        val formId = nodeFormInfo?.str("bdid")
            ?: processInfo?.str("bdid")
            ?: ""
        return YdxgProcessParams(
            code = obj.str("code").orEmpty(),
            ended = obj.int("end") == 1,
            formId = formId,
            processTitle = processInfo?.str("lcmc")
                ?: processInfo?.str("title")
                ?: "",
            objId = applyInfo?.str("sqdxid").orEmpty(),
            pkid = applyInfo?.str("stsqzjid").orEmpty(),
            lcid = applyInfo?.str("lcid") ?: processInfo?.str("lcid").orEmpty(),
            lcsqid = applyInfo?.str("lcsqid").orEmpty(),
            pcid = applyInfo?.str("pcid").orEmpty(),
            rwid = obj.str("rwid").orEmpty(),
            jdid = jdInfo?.str("jdid").orEmpty(),
            jdLcid = jdInfo?.str("lcid").orEmpty(),
            fzbdsjjk = jdInfo?.str("fzbdsjjk").orEmpty(),
            processApplyInfoJson = applyInfo?.toString() ?: "{}",
        )
    }

    fun parseYdxgCategories(data: JsonElement?): List<YdxgCategoryMeta> {
        val obj = data as? JsonObject ?: return emptyList()
        val arr = obj["categoryList"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val c = el as? JsonObject ?: return@mapNotNull null
            val flid = c.str("flid") ?: return@mapNotNull null
            YdxgCategoryMeta(
                flid = flid,
                flmc = c.str("flmc").orEmpty(),
                sjkyh = c.str("sjkyh").orEmpty(),
                baseUrl = c.str("baseUrl").orEmpty(),
                flstdm = c.str("flstdm").orEmpty(),
                pxh = c.int("pxh") ?: 0,
                // 必须保留 sfydd；一对多子表分类不能被静默丢弃后只提交主表。
                sfydd = c.str("sfydd").orEmpty(),
            )
        }.sortedBy { it.pxh }
    }

    private fun ydxgFieldArray(data: JsonElement?): JsonArray? = when (data) {
        is JsonArray -> data
        is JsonObject -> (data["data"] as? JsonArray) ?: (data["list"] as? JsonArray)
        else -> null
    }

    /** 判断 queryBdzdInfo 的 data 是否仍是我们能识别的字段列表结构。 */
    fun isValidYdxgFieldsPayload(data: JsonElement?): Boolean = ydxgFieldArray(data) != null

    /**
     * 找出前端隐藏（sfxs != "1"）但服务端标记必填且可编辑、又没有任何预填值的字段。
     * 这类字段用户看不到也无法填写，不能静默跳过并继续提交。
     */
    fun collectYdxgHiddenBlockers(data: JsonElement?): List<String> {
        val arr = ydxgFieldArray(data) ?: return emptyList()
        val out = mutableListOf<String>()
        for (el in arr) {
            val item = el as? JsonObject ?: continue
            if (isYdxgFieldVisible(item)) continue
            val featureObj = ydxgFeatureObject(item)
            if (!isYdxgFieldRequired(item, featureObj) || !isYdxgFieldEditable(item, featureObj)) continue
            val defaultVal = extractYdxgDefaultValue(featureObj)
            val isUnsupported = classifyUnsupported(item.str("bdkjlx")?.lowercase().orEmpty()) != null
            val rawValue = if (isUnsupported) {
                item.storedValue("value") ?: item.storedValue("initValue") ?: defaultVal
            } else {
                item.str("value") ?: item.str("initValue") ?: defaultVal
            }
            val initValue = canonicalUnsupportedValue(rawValue, isUnsupported = isUnsupported)
            if (initValue.isNotBlank()) continue
            val id = item.str("id") ?: item.str("blm") ?: item.str("stlm") ?: continue
            val rawTitle = item.str("title") ?: item.str("zdmc") ?: id
            out += cleanLabel(rawTitle).ifBlank { humanizeFallbackKey(id) }
        }
        return out
    }

    private fun extractYdxgDefaultValue(featureObj: JsonObject?): String =
        featureObj?.get("defaultValue")?.let { dv ->
            when (dv) {
                is JsonNull -> ""
                is JsonPrimitive -> dv.contentOrNull.orEmpty()
                is JsonArray -> if (dv.isEmpty()) "" else dv.joinToString(",") { it.toString() }
                is JsonObject -> if (dv.isEmpty()) "" else dv.toString()
                else -> ""
            }
        }.orEmpty()

    /** 解析不同版本学工接口的布尔开关：true/1/yes/是 与 false/0/no/否 等。 */
    private fun JsonObject.flagOn(key: String): Boolean? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        if (primitive is JsonNull) return null
        primitive.booleanOrNull?.let { return it }
        return when (primitive.contentOrNull?.trim()?.lowercase()) {
            "1", "true", "yes", "y", "on", "是", "必填", "必选", "可编辑", "显示" -> true
            "0", "false", "no", "n", "off", "否", "非必填", "可选", "不可编辑", "隐藏" -> false
            else -> null
        }
    }

    private fun JsonObject.flagOnAny(vararg keys: String): Boolean? =
        keys.firstNotNullOfOrNull { flagOn(it) }

    /** 读取原始值并兼容字符串、布尔、数字、数组、对象，避免把非空附件数组误当成缺省值。 */
    private fun JsonObject.storedValue(key: String): String? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return when (element) {
            is JsonPrimitive -> element.contentOrNull
            is JsonArray -> element.toString()
            is JsonObject -> element.toString()
            else -> null
        }
    }

    private fun isYdxgFieldVisible(item: JsonObject): Boolean {
        val featureObj = ydxgFeatureObject(item)
        val hasOfficialVisibility = item.containsKey("sfxs") && item["sfxs"] !is JsonNull
        // 旧接口只认 sfxs=="1"；若该字段存在但值不可识别，也保持“非 1 即隐藏”的保守语义。
        val officialVisible = if (hasOfficialVisibility) item.flagOn("sfxs") == true else null
        val aliasVisible = item.flagOnAny("visible", "isVisible", "show", "isShow")
            ?: featureObj?.flagOnAny("visible", "isVisible", "show", "isShow")
        val explicitHidden = item.flagOnAny("hidden", "isHidden") == true ||
            featureObj?.flagOnAny("hidden", "isHidden") == true
        return (officialVisible ?: aliasVisible ?: true) && aliasVisible != false && !explicitHidden
    }

    private fun isYdxgFieldRequired(item: JsonObject, featureObj: JsonObject?): Boolean =
        item.flagOnAny("sfbt", "required", "isRequired", "mustFill", "mustfill", "is_required", "must_fill")
            ?: featureObj?.flagOnAny("sfbt", "required", "isRequired", "mustFill", "mustfill", "is_required", "must_fill")
            ?: false

    private fun isYdxgFieldEditable(item: JsonObject, featureObj: JsonObject?): Boolean {
        val editable = item.flagOnAny("sfbj", "editable", "isEditable")
            ?: featureObj?.flagOnAny("sfbj", "editable", "isEditable")
            ?: false
        val readOnly = item.flagOnAny("readonly", "readOnly", "isReadonly", "isReadOnly", "disabled") == true ||
            featureObj?.flagOnAny("readonly", "readOnly", "isReadonly", "isReadOnly", "disabled") == true
        return editable && !readOnly
    }

    /**
     * 仅对不支持控件的存储值归一化“空”。普通文本里的 "null"、括号等可能真是用户内容，不能动。
     * 支持空串/纯空白/JSON null/未定义、空数组、空对象及被再次 JSON 编码的上述空值；
     * 非空附件对象、URL 或文本保持非空，确保“已有内容但提交会丢”仍被阻断。
     */
    private fun canonicalUnsupportedValue(raw: String, isUnsupported: Boolean): String {
        if (!isUnsupported) return raw
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true) ||
            trimmed.equals("undefined", ignoreCase = true)
        ) {
            return ""
        }
        val first = trimmed.first()
        if (first == '[' || first == '{' || first == '"') {
            val parsed = runCatching { parserJson.parseToJsonElement(trimmed) }.getOrNull()
            when (parsed) {
                is JsonNull -> return ""
                is JsonArray -> if (parsed.isEmpty()) return "" else return parsed.toString()
                is JsonObject -> if (parsed.isEmpty()) return "" else return parsed.toString()
                is JsonPrimitive -> if (parsed.isString && parsed.content != trimmed) {
                    return canonicalUnsupportedValue(parsed.content, isUnsupported = true)
                }
                else -> Unit
            }
        }
        return raw
    }

    fun parseYdxgFields(
        data: JsonElement?,
        category: YdxgCategoryMeta,
        isEditForm: Boolean = true,
    ): List<YdxgParsedFieldItem> {
        val arr = ydxgFieldArray(data) ?: return emptyList()

        val result = mutableListOf<YdxgParsedFieldItem>()
        for (el in arr) {
            val item = el as? JsonObject ?: continue
            // 仅渲染前端标记可见的字段：兼容数字/布尔/字符串，并识别显式隐藏标记。
            if (!isYdxgFieldVisible(item)) continue

            val id = item.str("id") ?: item.str("blm") ?: item.str("stlm") ?: continue
            val rawTitle = item.str("title")
                ?: item.str("zdmc")
                ?: item.str("blm")
                ?: item.str("stlm")
                ?: id
            val label = cleanLabel(rawTitle).ifBlank { humanizeFallbackKey(id) }
            val bdkjlx = item.str("bdkjlx")?.lowercase().orEmpty()
            val featureObj = ydxgFeatureObject(item)
            val unsupportedKind = classifyUnsupported(bdkjlx)
            val editable = isEditForm && isYdxgFieldEditable(item, featureObj)
            // 保留服务端必填标记，即便字段不可编辑或控件暂不支持，也交由提交前审计明确阻断。
            val required = isYdxgFieldRequired(item, featureObj)

            val rawOptions = featureObj?.get("options")?.let(::parseOptionsElement).orEmpty()
            val defaultVal = extractYdxgDefaultValue(featureObj)
            val rawValue = if (unsupportedKind != null) {
                item.storedValue("value") ?: item.storedValue("initValue") ?: defaultVal
            } else {
                item.str("value") ?: item.str("initValue") ?: defaultVal
            }
            // 上传组件的“空”在不同版本里可能是 ""、null、[]、{} 或带引号的序列化空值。
            // 只有语义为空才允许跳过可选附件；非空文件对象/URL 仍算已有内容并阻断。
            val initValue = canonicalUnsupportedValue(rawValue, isUnsupported = unsupportedKind != null)
            val initText = item.str("text") ?: item.str("initText") ?: ""
            val dateFormat = featureObj?.str("format")
                ?: when (bdkjlx) {
                    "datetimepicker" -> "YYYY-MM-DD HH:mm:ss"
                    "datepicker" -> "YYYY-MM-DD"
                    "monthpicker" -> "YYYY-MM"
                    "timepicker" -> "HH:mm:ss"
                    else -> ""
                }
            val placeholder = featureObj?.str("placeholder")
                ?: item.str("zdts")
                ?: ""

            val rawKind = when {
                unsupportedKind != null -> BpmFieldKind.UNSUPPORTED
                !editable -> BpmFieldKind.READONLY
                bdkjlx == "textarea" -> BpmFieldKind.MULTILINE
                bdkjlx == "number" || bdkjlx == "inputnumber" -> BpmFieldKind.NUMBER
                bdkjlx == "datetimepicker" -> BpmFieldKind.DATETIME
                bdkjlx == "datepicker" || bdkjlx == "monthpicker" -> BpmFieldKind.DATE
                bdkjlx == "timepicker" -> BpmFieldKind.TIME
                bdkjlx == "switch" -> BpmFieldKind.SWITCH
                bdkjlx == "checkbox" || bdkjlx == "multiselect" -> BpmFieldKind.MULTI_SELECT
                bdkjlx == "radio" || bdkjlx == "select" || bdkjlx == "nhcascader" -> BpmFieldKind.SELECT
                else -> BpmFieldKind.TEXT
            }

            val (kind, finalOptions) = refineFieldSemantics(
                key = item.str("blm") ?: item.str("stlm") ?: id,
                label = label,
                value = initValue.ifBlank { initText },
                kind = rawKind,
                options = rawOptions,
                explicitReadOnly = !editable,
            )

            // 若是只读且存在中文显示文本（text），优先展示可读文本
            val displayOrCodeValue = if (kind == BpmFieldKind.READONLY && initText.isNotBlank()) {
                initText
            } else {
                initValue
            }

            val sign = featureObj?.str("sign").orEmpty()
            val remoteOption = if (
                (kind == BpmFieldKind.SELECT || kind == BpmFieldKind.MULTI_SELECT) &&
                finalOptions.isEmpty() &&
                sign.isNotBlank()
            ) {
                YdxgRemoteOptionSpec(
                    fieldKey = id,
                    sign = sign,
                    baseUrl = featureObj?.str("baseUrl").orEmpty().ifBlank { category.baseUrl },
                    otherUrl = featureObj?.str("otherUrl").orEmpty(),
                    isCascader = bdkjlx == "nhcascader",
                )
            } else {
                null
            }

            val jkUrl = item.str("jkUrl").orEmpty()
            val remotePrefill = if (jkUrl.isNotBlank() && initValue.isBlank()) {
                YdxgRemotePrefillSpec(
                    fieldKey = id,
                    jkUrl = jkUrl,
                    valueField = item.str("zzd").orEmpty(),
                    textField = item.str("wbzd").orEmpty(),
                )
            } else {
                null
            }

            result += YdxgParsedFieldItem(
                field = BpmField(
                    key = id,
                    label = label,
                    kind = kind,
                    value = displayOrCodeValue,
                    required = required,
                    placeholder = placeholder,
                    options = finalOptions,
                    componentType = bdkjlx.ifBlank { "ydxg" },
                    dateFormat = dateFormat,
                ),
                meta = YdxgFieldMeta(
                    id = id,
                    flid = category.flid,
                    bdkjlx = bdkjlx,
                    bm = item.str("bm").orEmpty(),
                    zsbm = item.str("zsbm").orEmpty(),
                    blm = item.str("blm").orEmpty(),
                    sfjlbgjl = item.str("sfjlbgjl").orEmpty(),
                    initValue = item.str("initValue") ?: item.str("value").orEmpty(),
                    initText = item.str("initText") ?: item.str("text").orEmpty(),
                    jdid = item.str("jdid").orEmpty(),
                    title = rawTitle,
                    sfxs = item.str("sfxs").orEmpty(),
                    sfbt = item.str("sfbt").orEmpty(),
                    sfbj = item.str("sfbj").orEmpty(),
                ),
                remoteOption = remoteOption,
                remotePrefill = remotePrefill,
            )
        }
        return result
    }

    fun parseYdxgRemoteOptions(data: JsonElement?): List<BpmOption> {
        val arr = when (data) {
            is JsonArray -> data
            is JsonObject -> (data["data"] as? JsonArray) ?: (data["list"] as? JsonArray)
            else -> null
        } ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val value = obj.str("value")
                ?: obj.str("VALUE")
                ?: obj.str("dm")
                ?: obj.str("DM")
                ?: obj.str("id")
                ?: obj.str("code")
                ?: return@mapNotNull null
            val label = obj.str("label")
                ?: obj.str("LABEL")
                ?: obj.str("text")
                ?: obj.str("TEXT")
                ?: obj.str("mc")
                ?: obj.str("MC")
                ?: obj.str("name")
                ?: value
            BpmOption(label = label, value = value)
        }
    }

    fun buildYdxgSaveAllBody(
        session: YdxgFormSession,
        fields: List<BpmField>,
        values: Map<String, String>,
    ): String {
        val oneToMany = session.categories.filter { it.isOneToMany }
        require(oneToMany.isEmpty()) {
            "表单包含一对多子表（${oneToMany.joinToString("、") { it.flmc.ifBlank { it.flid } }}），当前版本无法构造完整 manydto，已拒绝保存不完整数据"
        }
        val unsupportedReasons = unsupportedSubmissionReasons(fields, values)
        require(unsupportedReasons.isEmpty()) {
            "${unsupportedReasons.joinToString(" ")}已拒绝保存不完整数据。"
        }
        val fieldByKey = fields.associateBy { it.key }
        val metasByCategory = session.fieldMetas.groupBy { it.flid }

        val onedto = buildJsonArray {
            session.categories.sortedBy { it.pxh }.forEach { cat ->
                val catMetas = metasByCategory[cat.flid].orEmpty()
                val dtoArray = buildJsonArray {
                    catMetas.forEach { meta ->
                        val field = fieldByKey[meta.id]
                        if (field == null || !field.isEditable) return@forEach
                        val currentVal = values[meta.id] ?: meta.initValue
                        val changed = currentVal != meta.initValue || currentVal.isNotBlank()
                        if (!changed) return@forEach
                        val resolvedText = resolveOptionLabel(field, currentVal)
                        add(
                            buildJsonObject {
                                put("id", meta.id)
                                put("bdkjlx", meta.bdkjlx)
                                put("isChange", true)
                                put("bm", meta.bm)
                                put("zsbm", meta.zsbm)
                                put("blm", meta.blm)
                                if (meta.sfjlbgjl.isNotBlank()) put("sfjlbgjl", meta.sfjlbgjl)
                                put("initValue", meta.initValue)
                                put("value", currentVal)
                                if (meta.jdid.isNotBlank()) put("jdid", meta.jdid)
                                put("title", meta.title)
                                put("initText", meta.initText)
                                put("text", resolvedText)
                            },
                        )
                    }
                }
                if (dtoArray.isNotEmpty()) {
                    add(
                        buildJsonObject {
                            put("id", session.objId)
                            if (cat.sjkyh.isNotBlank()) put("sjkyh", cat.sjkyh)
                            put("dto", dtoArray)
                            put("flid", cat.flid)
                            if (cat.baseUrl.isNotBlank()) put("baseUrl", cat.baseUrl)
                            if (cat.flstdm.isNotBlank()) put("flstdm", cat.flstdm)
                            if (session.pkid.isNotBlank()) put("pkid", session.pkid)
                            put("lcslid", session.lcsqid)
                            put("pxh", cat.pxh)
                        },
                    )
                }
            }
        }

        return buildJsonObject {
            put("onedto", onedto)
            put("manydto", buildJsonArray {})
            if (session.rwid.isNotBlank()) put("rwid", session.rwid)
            put("userId", session.objId)
            if (session.jdid.isNotBlank()) put("jdid", session.jdid)
            put("lcslid", session.lcsqid)
        }.toString()
    }

    fun buildYdxgCheckLimitBody(
        session: YdxgFormSession,
        selectedApprover: BpmApproverOption?,
    ): String {
        val nextNode = resolveNextNode(session, selectedApprover)
        val spzt = computeYdxgSpzt(session, nextNode, actionId = selectedApprover?.actionId.orEmpty().ifBlank { "EndUserTask" })
        val applyObj = parseObject(session.processApplyInfoJson) ?: buildJsonObject {}
        return buildJsonObject {
            put("processApplyInfo", applyObj)
            put("spzt", spzt)
        }.toString()
    }

    fun buildYdxgSaveProcessBody(
        session: YdxgFormSession,
        selectedApprover: BpmApproverOption?,
        remark: String,
        branchFormData: JsonElement? = null,
    ): String {
        val nextNode = resolveNextNode(session, selectedApprover)
        val nextNodeId = selectedApprover?.nodeId?.ifBlank { null }
            ?: nextNode?.nodeId.orEmpty()
        val actionId = selectedApprover?.actionId?.ifBlank { null } ?: "EndUserTask"
        val nextUserList = selectedApprover?.userId
            ?.takeIf { it.isNotBlank() }
            ?.let { uid -> if (nextNodeId.isNotBlank() && !uid.contains('$')) "$uid\$$nextNodeId" else uid }
            .orEmpty()
        val spzt = computeYdxgSpzt(session, nextNode, actionId)
        val applyObj = parseObject(session.processApplyInfoJson) ?: buildJsonObject {}
        val cleanRemark = remark.trim()

        val bpmApplyInfo = buildJsonObject {
            put("docUnid", session.lcsqid)
            put("processId", session.lcid)
            put("actionId", actionId)
            put("nextNodeId", nextNodeId)
            put("nextUserList", nextUserList)
            if (session.appId.isNotBlank()) put("appId", session.appId)
            put("currentNodeId", session.currentNodeId)
            put("currentNodeName", session.currentNodeName)
            put("isNewDocFlag", session.isNewDocFlag)
            put("isFirstNodeFlag", session.isFirstNodeFlag)
            put("WF_CopyUserList", "")
            put("copyUserId", "")
            put("WF_Remark", cleanRemark)
            put("remark", cleanRemark)
            put("remarkSign", "")
            put("docStatus", session.status)
        }

        return buildJsonObject {
            put("bpmApplyInfo", bpmApplyInfo)
            put("processApplyInfo", applyObj)
            put("isNewDocFlag", session.isNewDocFlag)
            if (!nextNode?.initType.isNullOrBlank()) put("initType", nextNode?.initType.orEmpty())
            put("spzt", spzt)
            if (branchFormData != null) put("formData", branchFormData)
        }.toString()
    }

    private fun resolveNextNode(
        session: YdxgFormSession,
        selectedApprover: BpmApproverOption?,
    ): YdxgNextNodeMeta? {
        val targetId = selectedApprover?.nodeId.orEmpty()
        if (targetId.isBlank()) return session.nextNodes.firstOrNull()
        // 已选审批人对应节点缺失时不要偷偷套用第一个节点的 initType/endBusinessId，避免 spzt 与 nextNodeId 不一致。
        return session.nextNodes.firstOrNull { it.nodeId == targetId }
    }

    private fun computeYdxgSpzt(
        session: YdxgFormSession,
        nextNode: YdxgNextNodeMeta?,
        actionId: String,
    ): String {
        var spzt = if (nextNode?.endBusinessId == "1") "2" else "3"
        if (actionId == "GoToFirstNode" || actionId == "GoToPrevNode") spzt = "1"
        if (session.isNewDocFlag == "true") spzt = "1"
        if (actionId == "GoToSaveDoc") spzt = "0"
        if (nextNode?.initType == "end") {
            spzt = if (nextNode.endBusinessId == "1") "2" else "3"
        }
        return spzt
    }

    private fun resolveOptionLabel(field: BpmField, value: String): String {
        if (field.options.isEmpty() || value.isBlank()) return value
        val selectedVals = value.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val labels = selectedVals.map { v ->
            field.options.firstOrNull { it.value == v || it.label == v }?.label ?: v
        }
        return labels.joinToString(",")
    }

    private fun containsCjk(text: String): Boolean =
        text.any { ch -> ch in '\u4E00'..'\u9FFF' }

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

    data class BpmSubmissionAudit(
        val blockers: List<String> = emptyList(),
        val missingRequired: List<BpmField> = emptyList(),
    ) {
        val canSubmit: Boolean
            get() = blockers.isEmpty() && missingRequired.isEmpty()

        val missingLabels: List<String>
            get() = missingRequired.map { it.label.ifBlank { it.key } }

        val missingMessage: String?
            get() = if (missingRequired.isEmpty()) {
                null
            } else {
                "请先填写：${missingLabels.take(5).joinToString("、")}"
            }

        /** 给用户看的第一条阻断/缺失原因；可提交时为 null。 */
        val message: String?
            get() = blockers.firstOrNull() ?: missingMessage
    }

    /**
     * 提交前的纯函数审计：既检查表单能力阻断项（附件/子表/只读必填缺失等），也检查必填值。
     * UI 用它禁用按钮并实时提示；数据层提交入口再审计一次，避免绕过 UI 提交残缺数据。
     */
    fun auditSubmission(
        form: BpmLeaveForm,
        values: Map<String, String>,
    ): BpmSubmissionAudit {
        // capabilityBlockers 只看到表单预填值；这里必须结合当前 values 重新判断。
        // 否则外部/旧状态把值塞进可选未支持控件时，审计会放行，而保存载荷又会跳过它。
        val staticUnsupportedReasons = unsupportedSubmissionReasons(form.fields)
        val blockers = form.capabilityBlockers
            .filterNot { it in staticUnsupportedReasons }
            .toMutableList()
        blockers.addAll(0, unsupportedSubmissionReasons(form.fields, values))
        if (form.ydxgSession != null && form.fields.none { it.kind != BpmFieldKind.SECTION }) {
            blockers += "未获取到可填写的表单字段，请重新加载后再试；若仍失败请前往学校网页端办理。"
        }
        val missing = form.fields.filter { field ->
            when (field.kind) {
                BpmFieldKind.SECTION, BpmFieldKind.READONLY, BpmFieldKind.UNSUPPORTED -> false
                else -> {
                    if (!field.required || !field.isEditable) return@filter false
                    val current = if (values.containsKey(field.key)) values[field.key].orEmpty() else field.value
                    current.isBlank()
                }
            }
        }
        // BPM-DAYS-01: 请假天数/时长数字字段不得放行 0、负数、非数字或极端越界值。
        form.fields.forEach { field ->
            if (!field.isEditable || field.kind != BpmFieldKind.NUMBER) return@forEach
            val lowerKey = field.key.lowercase()
            val isLeaveDuration = field.label.contains("天数") ||
                lowerKey.contains("qjts") || lowerKey == "days" || lowerKey.contains("leavedays")
            if (!isLeaveDuration) return@forEach
            val current = (if (values.containsKey(field.key)) values[field.key].orEmpty() else field.value).trim()
            if (current.isEmpty()) return@forEach
            val parsed = current.toDoubleOrNull()
            if (parsed == null || !parsed.isFinite() || parsed <= 0.0 || parsed > 365.0) {
                blockers += "${field.label.ifBlank { "请假天数" }}需为大于 0 且不超过 365 的有效数字"
            }
        }
        return BpmSubmissionAudit(
            blockers = blockers.filter { it.isNotBlank() }.distinct(),
            missingRequired = missing,
        )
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

    private val HTML_TAG_REGEX = Regex("<[^>]+>")

    private val CONTAINER_TYPES = setOf(
        "tablelayout", "table", "tbody", "thead", "tfoot", "td", "th",
        "grid", "row", "col", "card", "cardlayout", "collapse", "collapsepanel",
        "tabs", "tabpane", "form", "formitem", "div", "container",
        "section", "group", "panel", "flex", "space", "layout", "wrapper",
        "inlinelayout", "h5pageswiper", "repeater",
    )

    private fun cleanLabel(raw: String): String =
        raw.replace(HTML_TAG_REGEX, "")
            .replace("\u00A0", " ")
            .trim()
            .trimStart('*', '＊')
            .trimEnd(':', '：', '*', '＊')
            .trim()

    private fun isContainerType(compLower: String): Boolean = compLower in CONTAINER_TYPES

    private fun classifyUnsupported(compLower: String): String? = when {
        compLower.contains("dynamictable") ||
            compLower.contains("subtable") ||
            compLower.contains("subform") ||
            compLower == "taskdispatchtable" ||
            compLower == "luckyexcel" ||
            compLower == "univerdataexcel" -> "明细子表"
        isAttachmentComponentType(compLower) -> "附件上传"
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
        "xh", "stuno", "studentno" -> "学号"
        "xb", "sex", "gender" -> "性别"
        "nj", "grade" -> "年级"
        "xy", "college", "dept", "sqbm", "xymc" -> "学院"
        "zy", "major", "zymc" -> "专业"
        "bj", "classname", "class", "bjmc" -> "班级"
        "ss", "ssh", "qsh", "dorm", "dormitory" -> "宿舍号"
        "fdy", "counselor" -> "辅导员"
        "dh", "lxdh", "sjh", "phone", "mobile", "tel" -> "联系电话"
        "qjlx", "leavetype", "type" -> "请假类型"
        "kssj", "starttime", "startdate", "qjkssj" -> "开始时间"
        "jssj", "endtime", "enddate", "qjjssj" -> "结束时间"
        "lxsj", "leavetime", "departtime" -> "离校时间"
        "fxsj", "returntime", "backtime" -> "返校时间"
        "qjts", "days", "leavedays" -> "请假天数"
        "qjyy", "qjsy", "reason", "leavereason", "lxyy" -> "事由说明"
        "qx", "destination", "qjqx", "lxqx", "jjrqx" -> "去向"
        "lxdd", "qxdz", "xxdz", "address" -> "详细地址"
        "jtgj", "jtfs", "transport", "vehicle" -> "交通方式"
        "cc", "hbh", "trainno", "flightno" -> "车次 / 航班号"
        "sflx", "isleave" -> "是否离校"
        "sfls", "isstay" -> "是否留校"
        "sfhj", "isgohome" -> "是否回家"
        "jjlxr", "emergencycontact", "jzlxr", "jzxm" -> "紧急联系人"
        "jjlxdh", "emergencyphone", "jzdh", "jzphone" -> "紧急联系电话"
        "jtdz", "homeaddress" -> "家庭住址"
        "bz", "remark", "note" -> "备注"
        "fbbt", "jjrmc" -> "节假日批次"
        else -> key
    }

    private fun parseObject(raw: String): JsonObject? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching { parserJson.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
    }

    /** bdkjcs 在不同版本中可能是 JSON 字符串，也可能已经解码为对象；两者都需参与元数据判断。 */
    private fun ydxgFeatureObject(item: JsonObject): JsonObject? = when (val raw = item["bdkjcs"]) {
        is JsonObject -> raw
        is JsonPrimitive -> raw.contentOrNull?.let(::parseObject)
        else -> null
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
