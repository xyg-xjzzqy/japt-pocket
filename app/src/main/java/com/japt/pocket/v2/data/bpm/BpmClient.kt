package com.japt.pocket.v2.data.bpm

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.BpmCookies
import com.japt.pocket.v2.core.network.BpmHttp
import com.japt.pocket.v2.core.network.BpmProbeHttp
import com.japt.pocket.v2.core.network.MemoryCookieJar
import com.japt.pocket.v2.core.network.TransportFailure
import com.japt.pocket.v2.core.network.AppUserAgent
import com.japt.pocket.v2.core.network.networkErrorOf
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.portal.PortalWire
import com.japt.pocket.v2.data.swzx.SwzxAppClient
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.auth.appendCasTicket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 联奕事务中心 / 奕搭 BPM（`https://swzx.japt.com.cn`）原生 JSON 客户端。
 *
 * 完整协议链路（依据线上 `app.beb8549fd884581c746f.chunk.js` 实测）：
 * 1. CAS 签发 `https://swzx.japt.com.cn/restfulBpm/shiro-cas` 的一次性 ST 并落地 Shiro 会话 Cookie；
 * 2. `POST /restfulBpm/tryLoginUserInfo?priority=token`（头带 `gatewayAppId: ly-bpm`）换取 `tokenId`/`userId`/`orgId`/`userName`；
 * 3. 请求 `/bpm/rest/...` 时携带 `sysappid: bpm`、`Authorization`、`loginUserId`、`loginUserOrgId`、`loginUserName`（双层 URI 编码）；
 * 4. 识别 BPM 特有的 HTTP 500 + `"请先登录"` 会话失效响应，自动静默重建会话并重试一次。
 */
@Singleton
class BpmClient @Inject constructor(
    @BpmHttp private val http: OkHttpClient,
    @BpmProbeHttp private val probeHttp: OkHttpClient,
    private val auth: AuthSessionController,
    private val swzxClient: SwzxAppClient,
    @BpmCookies private val cookieJar: MemoryCookieJar,
    private val uaHolder: AppUserAgent,
    private val cacheStore: EncryptedCacheStore,
    private val json: Json,
) {
    private val sessionMutex = Mutex()

    @Volatile private var ready = false
    @Volatile private var syncedCasVersion = -1L
    @Volatile private var tokenId: String? = null
    @Volatile private var userId: String = ""
    @Volatile private var orgId: String = ""
    @Volatile private var encodedUserName: String = ""

    fun observeCachedLeaveForm(): Flow<CachedSnapshot<BpmLeaveForm>?> =
        cacheStore.observe(KEY_LEAVE_FORM, BpmLeaveForm.serializer())

    fun resetSession() {
        runCatching { cookieJar.clear() }
        ready = false
        syncedCasVersion = -1L
        tokenId = null
        userId = ""
        orgId = ""
        encodedUserName = ""
    }

    suspend fun loadLeaveForm(
        processId: String = SchoolConfig.BPM_LEAVE_PROCESS_ID,
    ): BpmLeaveForm {
        // 节假日离校登记等移动学工（ydxg）流程走 sm-bpm-expansion + sm-dynamic-form 接口
        if (processId == SchoolConfig.HOLIDAY_LEAVE_FALLBACK_LCID) {
            return loadYdxgForm(processId)
        }

        val diag = mutableListOf<String>()
        diag += "CAS：${auth.describeCasSessionForDiag()}"

        val formResp = bpmGetWithRetry(
            relPath = "processes/tasks/form/json",
            params = mapOf("processId" to processId, "docUnid" to ""),
        )
        diag += "GET form/json -> HTTP ${formResp.code}（token=${if (tokenId != null) "有" else "无"}）"
        if (looksLikeHtmlPage(formResp.body)) {
            throw AppError.Server(
                formResp.code,
                "办事服务暂时异常（HTTP ${formResp.code}），请稍后重试",
            )
        }
        if (formResp.code !in 200..299 && formResp.body.isBlank()) {
            throw AppError.Server(formResp.code, "表单暂时无法加载（HTTP ${formResp.code}）")
        }

        // 若 /restfulBpm 返回的是移动学工 BPM 元数据（无 formNumber 与 FORMDESIGNERCONFIG），自动切换至 ydxg 动态表单
        if (BpmFormParser.looksLikeYdxgBpmPayload(formResp.body)) {
            val ydxgForm = runCatching { loadYdxgForm(processId) }.getOrNull()
            if (ydxgForm != null) return ydxgForm
        }

        val formMeta = BpmFormParser.parseFormJson(formResp.body)
        val metaCheck = BpmFormParser.extractMeta(formResp.body)
        if (!metaCheck.success && formMeta.formNumber.isBlank() && formMeta.prefilledValues.isEmpty()) {
            val cleanMsg = metaCheck.message
                .takeIf { it.isNotBlank() && !looksLikeHtmlPage(it) }
                ?: "未能获取表单数据（HTTP ${formResp.code}）"
            throw AppError.Server(formResp.code, cleanMsg)
        }
        diag += "formNumber=${formMeta.formNumber.ifBlank { "(无)" }} 预填项=${formMeta.prefilledValues.size}"

        var fields = formMeta.embeddedDesignerConfig?.let {
            BpmFormParser.parseDesignerElement(it, formMeta.prefilledValues)
        }.orEmpty()

        if (fields.isEmpty() && formMeta.formNumber.isNotBlank()) {
            val configResp = runCatching {
                bpmGetWithRetry(
                    relPath = "forms/config",
                    params = mapOf("formNumber" to formMeta.formNumber),
                )
            }.getOrNull()
            if (configResp != null) {
                diag += "GET forms/config -> HTTP ${configResp.code}"
                fields = BpmFormParser.parseDesignerConfig(configResp.body, formMeta.prefilledValues)
            } else {
                diag += "GET forms/config -> 获取失败"
            }
        }

        if (fields.isEmpty()) {
            fields = BpmFormParser.synthesizeFieldsFromPrefill(formMeta.prefilledValues)
            diag += "兜底字段 ${fields.size} 项"
        } else {
            diag += "解析表单控件 ${fields.count { it.kind != BpmFieldKind.SECTION }} 项"
        }

        val approvers = runCatching {
            val params = buildMap {
                put("processId", processId)
                if (formMeta.docUnid.isNotBlank()) put("docUnid", formMeta.docUnid)
                if (formMeta.actionId.isNotBlank()) put("actionId", formMeta.actionId)
            }
            val nodeResp = bpmGetWithRetry("processes/tasks/node/nodeAndUsers", params)
            var parsed = BpmFormParser.parseApprovers(nodeResp.body)
            if (parsed.isEmpty() && formMeta.actionId.isNotBlank()) {
                val fallbackResp = bpmGetWithRetry(
                    "processes/tasks/node/nodeAndUsers",
                    buildMap {
                        put("processId", processId)
                        if (formMeta.docUnid.isNotBlank()) put("docUnid", formMeta.docUnid)
                    },
                )
                parsed = BpmFormParser.parseApprovers(fallbackResp.body)
            }
            diag += "GET nodeAndUsers -> HTTP ${nodeResp.code} 审批人=${parsed.size}"
            parsed
        }.getOrElse {
            diag += "GET nodeAndUsers -> 跳过"
            emptyList()
        }

        val form = BpmLeaveForm(
            processId = processId,
            docUnid = formMeta.docUnid,
            formNumber = formMeta.formNumber,
            title = formMeta.title,
            currentNodeName = formMeta.currentNodeName,
            actionId = formMeta.actionId,
            nextNodeId = formMeta.nextNodeId,
            nextUserList = formMeta.nextUserList,
            fields = fields,
            initialValues = formMeta.prefilledValues,
            approvers = approvers,
            diagnostic = diag.joinToString("\n"),
            fallbackUrl = "${SchoolConfig.PORTAL_BASE}${SchoolConfig.BPM_UI_PATH}#/formRender/run?processId=$processId",
        )
        if (form.hasSchemaFields && processId == SchoolConfig.BPM_LEAVE_PROCESS_ID) {
            cacheStore.put(KEY_LEAVE_FORM, AuthKind.CAS, form, BpmLeaveForm.serializer())
        }
        return form
    }

    /**
     * 移动学工（`swzx.japt.com.cn/ydxg`）动态表单加载链路：
     * 1. `GET /ydxg/bpm/rest/processes/tasks/form/json` 获取当前节点与后继节点配置；
     * 2. `GET /ydxg/api/sm-bpm-expansion/processdefine/getProcessFormParams` 获取表单 `bdid` 与业务主体 `sqdxid`/`stsqzjid`；
     * 3. `GET /ydxg/api/sm-dynamic-form/dynamicShow/queryZdflInfo` 获取字段分组；
     * 4. `GET /ydxg/api/sm-dynamic-form/dynamicShow/queryBdzdInfo` 获取带真实中文标签与控件类型的字段列表。
     */
    private suspend fun loadYdxgForm(processId: String): BpmLeaveForm {
        val generatedDocUnid = UUID.randomUUID().toString().replace("-", "")
        val formEnv = swzxClient.get(
            contextPath = YDXG_CTX,
            relPath = "bpm/rest/processes/tasks/form/json",
            params = mapOf("processId" to processId, "docUnid" to generatedDocUnid),
        )
        if (!formEnv.success || formEnv.data == null) {
            throw AppError.Server(
                formEnv.httpCode,
                formEnv.message.ifBlank { "未能获取该流程表单（HTTP ${formEnv.httpCode}）" },
            )
        }
        val ydxgMeta = BpmFormParser.parseYdxgFormMeta(
            data = formEnv.data,
            fallbackProcessId = processId,
            fallbackDocUnid = generatedDocUnid,
        )

        val paramsEnv = swzxClient.get(
            contextPath = YDXG_CTX,
            relPath = "api/sm-bpm-expansion/processdefine/getProcessFormParams",
            params = buildMap {
                put("lcid", ydxgMeta.processId)
                put("lcsqid", ydxgMeta.docUnid)
                if (ydxgMeta.currentNodeId.isNotBlank()) put("bpmjdid", ydxgMeta.currentNodeId)
                put("isNewDocFlag", ydxgMeta.isNewDocFlag)
                put("personId", "")
            },
        )
        if (!paramsEnv.success || paramsEnv.data == null) {
            throw AppError.Server(
                paramsEnv.httpCode,
                paramsEnv.message.ifBlank { "未能获取流程表单配置，请稍后重试" },
            )
        }
        val procParams = BpmFormParser.parseYdxgProcessParams(paramsEnv.data)
            ?: throw AppError.Server(paramsEnv.httpCode, "流程配置不存在或暂未开放")
        if (procParams.ended && ydxgMeta.isNewDocFlag == "true") {
            throw AppError.Server(200, "该流程的申请时间已结束，当前暂无法填报")
        }
        if (procParams.formId.isBlank()) {
            throw AppError.Server(200, "该流程暂未配置移动端填写表单")
        }

        val effectiveLcid = procParams.lcid.ifBlank { ydxgMeta.processId }
        val effectiveLcsqid = procParams.lcsqid.ifBlank { ydxgMeta.docUnid }
        val effectiveObjId = procParams.objId.ifBlank { swzxClient.currentUserId(YDXG_CTX) }
        val isEditable = ydxgMeta.isFirstNodeFlag == "true" || ydxgMeta.status != "ARC"

        val zdflEnv = swzxClient.get(
            contextPath = YDXG_CTX,
            relPath = "api/sm-dynamic-form/dynamicShow/queryZdflInfo",
            params = buildMap {
                put("id", effectiveObjId)
                put("bdid", procParams.formId)
                put("isExistMuitLayout", "0")
                if (procParams.jdid.isNotBlank()) put("jdid", procParams.jdid)
                put("lcid", procParams.jdLcid.ifBlank { effectiveLcid })
                put("lcslid", effectiveLcsqid)
                if (procParams.pkid.isNotBlank()) put("pkid", procParams.pkid)
                if (procParams.pcid.isNotBlank()) put("pcid", procParams.pcid)
                put("objId", effectiveObjId)
            },
        )
        val categories = if (zdflEnv.success) BpmFormParser.parseYdxgCategories(zdflEnv.data) else emptyList()

        val allFields = mutableListOf<BpmField>()
        val allMetas = mutableListOf<YdxgFieldMeta>()
        val initialValues = LinkedHashMap<String, String>()

        categories.forEachIndexed { catIdx, cat ->
            val bdzdParams = buildMap {
                put("id", effectiveObjId)
                put("bdid", procParams.formId)
                put("type", if (isEditable) "2" else "1")
                put("zdflid", cat.flid)
                put("clientType", "mobile")
                put("lcId", effectiveLcid)
                put("lcsqid", effectiveLcsqid)
                if (procParams.pkid.isNotBlank()) put("pkid", procParams.pkid)
                if (procParams.rwid.isNotBlank()) put("rwid", procParams.rwid)
            }
            val bdzdEnv = runCatching {
                swzxClient.get(YDXG_CTX, "api/sm-dynamic-form/dynamicShow/queryBdzdInfo", bdzdParams)
            }.getOrNull() ?: return@forEachIndexed
            if (!bdzdEnv.success || bdzdEnv.data == null) return@forEachIndexed

            val parsedItems = BpmFormParser.parseYdxgFields(
                data = bdzdEnv.data,
                category = cat,
                isEditForm = isEditable,
            )
            if (parsedItems.isEmpty()) return@forEachIndexed

            if (cat.flmc.isNotBlank()) {
                allFields += BpmField(
                    key = "__ydxg_sec_$catIdx",
                    label = cat.flmc,
                    kind = BpmFieldKind.SECTION,
                    componentType = "Section",
                )
            }

            for (item in parsedItems) {
                var field = item.field
                var meta = item.meta

                // 远程预填接口（jkUrl）：仅当字段无值时拉取默认值
                item.remotePrefill?.let { prefill ->
                    val preEnv = runCatching {
                        swzxClient.get(YDXG_CTX, prefill.jkUrl.trimStart('/'), bdzdParams)
                    }.getOrNull()
                    val preObj = preEnv?.data as? JsonObject
                    if (preObj != null) {
                        val v = (preObj[prefill.valueField] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        val t = (preObj[prefill.textField] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        if (v.isNotBlank() || t.isNotBlank()) {
                            field = field.copy(value = if (field.kind == BpmFieldKind.READONLY && t.isNotBlank()) t else v.ifBlank { t })
                            meta = meta.copy(initValue = v, initText = t)
                        }
                    }
                }

                // 远程下拉选项接口（bdkjcs.sign -> proData/selectDataList）
                item.remoteOption?.let { optSpec ->
                    val base = optSpec.baseUrl.trim('/').ifBlank { "api/sm-dynamic-form" }
                    val path = optSpec.otherUrl.trimStart('/').ifBlank {
                        if (optSpec.isCascader) "proData/selectCascaderList" else "proData/selectDataList"
                    }
                    val fullRel = if (path.startsWith("api/")) path else "$base/$path"
                    val query = buildMap {
                        put("sign", optSpec.sign)
                        if (optSpec.isCascader) put("level", "1")
                    }
                    val optEnv = runCatching { swzxClient.get(YDXG_CTX, fullRel, query) }.getOrNull()
                    val loadedOpts = if (optEnv?.success == true) {
                        BpmFormParser.parseYdxgRemoteOptions(optEnv.data)
                    } else {
                        emptyList()
                    }
                    if (loadedOpts.isNotEmpty()) {
                        field = field.copy(options = loadedOpts)
                    }
                }

                allFields += field
                allMetas += meta
                if (field.value.isNotBlank()) {
                    initialValues[field.key] = field.value
                }
            }
        }

        // 若审批人尚未带具体用户，尝试调用 getNextNodeInfo 补充
        var approvers = ydxgMeta.approvers
        if (approvers.none { it.userId.isNotBlank() } && ydxgMeta.nextNodes.isNotEmpty()) {
            val firstNext = ydxgMeta.nextNodes.first()
            val nextEnv = runCatching {
                swzxClient.get(
                    contextPath = YDXG_CTX,
                    relPath = "api/sm-bpm-expansion/processdefine/getNextNodeInfo",
                    params = buildMap {
                        put("lcid", effectiveLcid)
                        put("lcsqid", effectiveLcsqid)
                        put("bpmjdid", ydxgMeta.currentNodeId)
                        put("nextNodeId", firstNext.nodeId)
                    },
                )
            }.getOrNull()
            if (nextEnv?.success == true && nextEnv.data != null) {
                val extra = BpmFormParser.parseApprovers(nextEnv.data.toString())
                if (extra.isNotEmpty()) approvers = extra
            }
        }

        val session = YdxgFormSession(
            lcid = effectiveLcid,
            lcsqid = effectiveLcsqid,
            appId = ydxgMeta.appId,
            status = ydxgMeta.status,
            isNewDocFlag = ydxgMeta.isNewDocFlag,
            isFirstNodeFlag = ydxgMeta.isFirstNodeFlag,
            currentNodeId = ydxgMeta.currentNodeId,
            currentNodeName = ydxgMeta.currentNodeName,
            objId = effectiveObjId,
            pkid = procParams.pkid,
            rwid = procParams.rwid,
            jdid = procParams.jdid,
            fzbdsjjk = procParams.fzbdsjjk,
            processApplyInfoJson = procParams.processApplyInfoJson,
            categories = categories,
            fieldMetas = allMetas,
            nextNodes = ydxgMeta.nextNodes,
        )

        return BpmLeaveForm(
            processId = effectiveLcid,
            docUnid = effectiveLcsqid,
            formNumber = procParams.formId,
            title = procParams.processTitle.ifBlank { "节假日离校登记" },
            currentNodeName = ydxgMeta.currentNodeName,
            actionId = ydxgMeta.actionId,
            nextNodeId = ydxgMeta.nextNodes.firstOrNull()?.nodeId.orEmpty(),
            fields = allFields,
            initialValues = initialValues,
            approvers = approvers,
            ydxgSession = session,
            fallbackUrl = "${SchoolConfig.YDXG_BASE}/#/process/apply/$effectiveLcid",
        )
    }

    suspend fun submitLeaveForm(
        form: BpmLeaveForm,
        values: Map<String, String>,
        selectedApprover: BpmApproverOption? = null,
        remark: String = "",
    ): BpmSubmitResult {
        val ydxgSession = form.ydxgSession
        if (ydxgSession != null) {
            return submitYdxgForm(
                form = form,
                session = ydxgSession,
                values = values,
                selectedApprover = selectedApprover,
                remark = remark,
            )
        }

        val formFields = BpmFormParser.buildSubmitFormFields(
            form = form,
            values = values,
            selectedApprover = selectedApprover,
            remark = remark,
        )
        var resp = bpmPostWithAuthRetry("processes/tasks/route/goto/run", formFields)
        if (resp.code == 404 || resp.code == 405) {
            resp = bpmPostWithAuthRetry("processes/tasks/formdata/update", formFields)
        }
        if (looksLikeHtmlPage(resp.body)) {
            return BpmSubmitResult(
                success = false,
                message = "服务返回异常响应（HTTP ${resp.code}），请稍后重试",
            )
        }
        val meta = BpmFormParser.extractMeta(resp.body)
        return when {
            resp.code in 200..299 && meta.success ->
                BpmSubmitResult(
                    success = true,
                    message = meta.message.ifBlank { "申请已提交" },
                )
            else ->
                BpmSubmitResult(
                    success = false,
                    message = meta.message.ifBlank { "提交未成功（HTTP ${resp.code}）" },
                )
        }
    }

    private suspend fun submitYdxgForm(
        form: BpmLeaveForm,
        session: YdxgFormSession,
        values: Map<String, String>,
        selectedApprover: BpmApproverOption?,
        remark: String,
    ): BpmSubmitResult {
        // 1. 首次提交先校验申请次数/时间限制
        if (session.isNewDocFlag == "true") {
            val checkBody = BpmFormParser.buildYdxgCheckLimitBody(session, selectedApprover)
            val checkEnv = swzxClient.postJson(
                contextPath = YDXG_CTX,
                relPath = "api/sm-bpm-expansion/processdefine/checkApplyLimit",
                bodyJson = checkBody,
            )
            val checkObj = checkEnv.data as? JsonObject
            val limitCode = (checkObj?.get("code") as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
            if (!checkEnv.success || (limitCode != null && limitCode != 0)) {
                val msg = (checkObj?.get("msg") as? JsonPrimitive)?.contentOrNull
                    ?: checkEnv.message.ifBlank { "当前暂不满足申请条件" }
                return BpmSubmitResult(success = false, message = msg)
            }
        }

        // 2. 保存动态表单填写内容
        val saveAllBody = BpmFormParser.buildYdxgSaveAllBody(
            session = session,
            fields = form.fields,
            values = values,
        )
        val saveEnv = swzxClient.postJson(
            contextPath = YDXG_CTX,
            relPath = "api/sm-dynamic-form/openapi/dynamic/save/all",
            bodyJson = saveAllBody,
        )
        if (!saveEnv.success) {
            return BpmSubmitResult(
                success = false,
                message = saveEnv.message.ifBlank { "保存表单内容失败，请检查填写项后重试" },
            )
        }

        // 3. 若节点配置了分支条件表单接口，先获取分支数据
        var branchData: JsonElement? = null
        if (session.fzbdsjjk.isNotBlank()) {
            val branchEnv = runCatching {
                swzxClient.postJson(
                    contextPath = YDXG_CTX,
                    relPath = session.fzbdsjjk.trimStart('/'),
                    bodyJson = session.processApplyInfoJson,
                )
            }.getOrNull()
            val obj = branchEnv?.data as? JsonObject
            branchData = obj?.get("formData")
        }

        // 4. 推进流程节点
        val processBody = BpmFormParser.buildYdxgSaveProcessBody(
            session = session,
            selectedApprover = selectedApprover,
            remark = remark,
            branchFormData = branchData,
        )
        val submitEnv = swzxClient.postJson(
            contextPath = YDXG_CTX,
            relPath = "api/sm-bpm-expansion/processdefine/saveProcessInfo",
            bodyJson = processBody,
        )
        val submitObj = submitEnv.data as? JsonObject
        val bizCode = (submitObj?.get("code") as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
        val bizMsg = (submitObj?.get("msg") as? JsonPrimitive)?.contentOrNull
            ?: submitEnv.message
        val ok = submitEnv.success && (bizCode == null || bizCode == 0)
        return BpmSubmitResult(
            success = ok,
            message = if (ok) bizMsg.ifBlank { "登记已提交" } else bizMsg.ifBlank { "提交未成功，请稍后重试" },
        )
    }

    /** 直接查询事务中心 BPM 任务列表（作为智慧门户 affairCenter 缺失或异常时的双源兜底）。 */
    suspend fun fetchTasksJson(tabKey: String): JsonElement? {
        val paths = when (tabKey.lowercase()) {
            "apply" -> listOf("processes/tasks/myapply", "processes/tasks/apply", "processes/tasks/list")
            "todo" -> listOf("processes/tasks/todo", "processes/tasks/list")
            "done" -> listOf("processes/tasks/done", "processes/tasks/completed")
            else -> listOf("processes/tasks/myapply")
        }
        val params = mapOf("pageNum" to "1", "pageSize" to "30", "page" to "1", "rows" to "30")
        for (p in paths) {
            val resp = runCatching { bpmGetWithRetry(p, params) }.getOrNull() ?: continue
            if (resp.code in 200..299 && !looksLikeHtmlPage(resp.body)) {
                val parsed = runCatching { json.parseToJsonElement(resp.body) }.getOrNull()
                if (parsed != null) return parsed
            }
        }
        return null
    }

    /** 直接查询事务中心 BPM 单条流程审批历史。 */
    suspend fun fetchFlowHistoryJson(docUnid: String, processId: String): JsonElement? {
        if (docUnid.isBlank()) return null
        val params = buildMap {
            put("docUnid", docUnid)
            if (processId.isNotBlank()) put("processId", processId)
        }
        for (p in listOf("processes/tasks/history", "processes/tasks/flowrecord", "processes/tasks/logs")) {
            val resp = runCatching { bpmGetWithRetry(p, params) }.getOrNull() ?: continue
            if (resp.code in 200..299 && !looksLikeHtmlPage(resp.body)) {
                val parsed = runCatching { json.parseToJsonElement(resp.body) }.getOrNull()
                if (parsed != null) return parsed
            }
        }
        return null
    }

    // ── Session & HTTP internals ─────────────────────────────────────────────

    private data class RawResp(val code: Int, val body: String, val finalUrl: String)

    private suspend fun bpmGetWithRetry(
        relPath: String,
        params: Map<String, String>,
    ): RawResp = guarded(relPath) {
        ensureSession(force = false)
        var resp = getBpmOnce(relPath, params)
        if (BpmFormParser.looksLikeNotLoggedIn(resp.code, resp.body)) {
            ensureSession(force = true)
            resp = getBpmOnce(relPath, params)
            if (BpmFormParser.looksLikeNotLoggedIn(resp.code, resp.body)) {
                throw AppError.ReLoginRequired("事务中心请假会话已失效，请重新连接统一身份认证")
            }
        }
        resp
    }

    private suspend fun bpmPostWithAuthRetry(
        relPath: String,
        formFields: Map<String, String>,
    ): RawResp = guarded(relPath) {
        ensureSession(force = false)
        var resp = postBpmOnce(relPath, formFields)
        // 仅在网关因未登录拒绝进入业务处理时自动重登并补发一次
        if (BpmFormParser.looksLikeNotLoggedIn(resp.code, resp.body)) {
            ensureSession(force = true)
            resp = postBpmOnce(relPath, formFields)
            if (BpmFormParser.looksLikeNotLoggedIn(resp.code, resp.body)) {
                throw AppError.ReLoginRequired("事务中心请假会话已失效，请重新连接统一身份认证")
            }
        }
        resp
    }

    private suspend fun <T> guarded(path: String, block: suspend () -> T): T {
        try {
            return block()
        } catch (e: AppError) {
            throw e
        } catch (e: IOException) {
            if (!TransportFailure.isTransient(e)) throw networkErrorOf("学生请假 $path", e)
            resetSession()
            return try {
                block()
            } catch (e2: AppError) {
                throw e2
            } catch (e2: IOException) {
                throw networkErrorOf("学生请假 $path", e2, "自动重建会话重试仍失败")
            }
        }
    }

    private suspend fun ensureSession(force: Boolean) {
        val currentVersion = auth.casSessionVersion.value
        if (ready && !force && syncedCasVersion == currentVersion) return
        sessionMutex.withLock {
            val latestVersion = auth.casSessionVersion.value
            if (ready && !force && syncedCasVersion == latestVersion) return
            withContext(Dispatchers.IO) {
                if (force || syncedCasVersion != latestVersion) resetSession()

                // 1. 探测 shiro-cas，按需签发一次性 ST 落地 Shiro Cookie
                val probe = probeOnce(SchoolConfig.BPM_SSO_URL)
                if (PortalWire.looksLikeCasLogin(probe.location) || !cookieJar.hasCookiesFor(BPM_HOST)) {
                    val service = PortalWire.casServiceFrom(probe.location) ?: SchoolConfig.BPM_SSO_URL
                    val st = auth.requireServiceTicket(service)
                    val landed = navigate(appendCasTicket(service, st))
                    if (PortalWire.looksLikeCasLogin(landed.finalUrl)) {
                        throw AppError.ReLoginRequired("事务中心未接受统一认证票据，请重新登录统一身份认证")
                    }
                }

                // 2. 调联奕网关 tryLoginUserInfo?priority=token 拿 tokenId / userId / orgId / userName
                var userInfo = fetchLoginUserInfo(authorization = null)
                if (userInfo == null) {
                    val gwToken = tryGatewayToken()
                    if (!gwToken.isNullOrBlank()) {
                        userInfo = fetchLoginUserInfo(authorization = gwToken)
                        if (userInfo == null) {
                            tokenId = gwToken
                            syncedCasVersion = latestVersion
                            ready = true
                            return@withContext
                        }
                    }
                }

                if (userInfo != null) {
                    applyUserInfo(userInfo, latestVersion)
                    return@withContext
                }

                // 若 Shiro Cookie 已存在但网关未返回 tokenId，仍允许以 Cookie 会话尝试后续接口
                if (cookieJar.hasCookiesFor(BPM_HOST)) {
                    syncedCasVersion = latestVersion
                    ready = true
                } else {
                    throw AppError.ReLoginRequired("未能建立事务中心登录会话，请重新连接统一身份认证")
                }
            }
        }
    }

    private suspend fun fetchLoginUserInfo(authorization: String?): JsonElement? {
        val endpoints = listOf(
            "${SchoolConfig.PORTAL_BASE}/restfulBpm/tryLoginUserInfo?priority=token",
            "${SchoolConfig.PORTAL_BASE}/tryLoginUserInfo?priority=token",
        )
        for (url in endpoints) {
            val resp = runCatching {
                postFormRaw(
                    url = url,
                    extraHeaders = buildMap {
                        put("gatewayAppId", GATEWAY_APP_ID)
                        if (!authorization.isNullOrBlank()) put("Authorization", authorization)
                    },
                )
            }.getOrNull() ?: continue
            if (BpmFormParser.looksLikeNotLoggedIn(resp.code, resp.body)) continue
            val root = runCatching { json.parseToJsonElement(resp.body) as? JsonObject }.getOrNull() ?: continue
            val data = root["data"] ?: root
            val tok = data.findString("tokenId") ?: data.findString("accessToken")
            val uid = data.findString("userId")
            if (!tok.isNullOrBlank() || !uid.isNullOrBlank()) return data
        }
        return null
    }

    private suspend fun tryGatewayToken(): String? {
        val urls = listOf(
            "${SchoolConfig.PORTAL_BASE}/restfulBpm/en-processing/login?gatewayAppId=$GATEWAY_APP_ID",
            "${SchoolConfig.PORTAL_BASE}/en-processing/login?gatewayAppId=$GATEWAY_APP_ID",
        )
        for (url in urls) {
            val probe = runCatching {
                probeOnce(
                    url = url,
                    accept = ACCEPT_XHR,
                    extraHeaders = mapOf("gatewayAppId" to GATEWAY_APP_ID),
                )
            }.getOrNull() ?: continue
            if (PortalWire.isGatewayRejection(probe.location) || PortalWire.looksLikeCasLogin(probe.location)) {
                continue
            }
            val root = runCatching { json.parseToJsonElement(probe.body) as? JsonObject }.getOrNull() ?: continue
            val token = root["data"]?.findString("data")
                ?: root["data"]?.findString("tokenId")
                ?: root.findString("tokenId")
            if (!token.isNullOrBlank()) return token
        }
        return null
    }

    private fun applyUserInfo(data: JsonElement, version: Long) {
        tokenId = data.findString("tokenId") ?: data.findString("accessToken") ?: tokenId
        userId = data.findString("userId").orEmpty()
        orgId = data.findString("orgId").orEmpty()
        val rawName = data.findString("userName").orEmpty().ifBlank { userId }
        encodedUserName = doubleUriEncode(rawName)
        syncedCasVersion = version
        ready = true
    }

    private suspend fun getBpmOnce(relPath: String, params: Map<String, String>): RawResp =
        withContext(Dispatchers.IO) {
            // 线上 SPA（/restfulBpm/）使用相对路径 "bpm/rest/..."，真实可用基址为 /restfulBpm/bpm/rest/
            val primaryUrl = buildRestUrl("/restfulBpm/bpm/rest/$relPath", params)
            val first = executeGet(primaryUrl)
            if (first.code == 404 || first.code == 502 || looksLikeHtmlPage(first.body)) {
                val altUrl = buildRestUrl("/bpm/rest/$relPath", params)
                val second = executeGet(altUrl)
                if (second.code != 404 && second.code != 502 && !looksLikeHtmlPage(second.body)) {
                    return@withContext second
                }
            }
            first
        }

    private suspend fun postBpmOnce(relPath: String, formFields: Map<String, String>): RawResp =
        withContext(Dispatchers.IO) {
            val primaryUrl = buildRestUrl("/restfulBpm/bpm/rest/$relPath", emptyMap(), addTimestamp = false)
            val first = executePostForm(primaryUrl, formFields)
            if (first.code == 404 || first.code == 502 || looksLikeHtmlPage(first.body)) {
                val altUrl = buildRestUrl("/bpm/rest/$relPath", emptyMap(), addTimestamp = false)
                val second = executePostForm(altUrl, formFields)
                if (second.code != 404 && second.code != 502 && !looksLikeHtmlPage(second.body)) {
                    return@withContext second
                }
            }
            first
        }

    private fun executeGet(url: String): RawResp {
        val req = Request.Builder()
            .url(url)
            .headers(bpmHeaders(navigation = false, accept = ACCEPT_XHR))
            .get()
            .build()
        return http.newCall(req).execute().use { resp ->
            RawResp(resp.code, resp.body?.string().orEmpty(), resp.request.url.toString())
        }
    }

    private fun executePostForm(url: String, fields: Map<String, String>): RawResp {
        val body = FormBody.Builder().apply {
            fields.forEach { (k, v) -> add(k, v) }
        }.build()
        val req = Request.Builder()
            .url(url)
            .headers(bpmHeaders(navigation = false, accept = ACCEPT_XHR))
            .post(body)
            .build()
        return http.newCall(req).execute().use { resp ->
            RawResp(resp.code, resp.body?.string().orEmpty(), resp.request.url.toString())
        }
    }

    private suspend fun postFormRaw(
        url: String,
        extraHeaders: Map<String, String>,
    ): RawResp = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url)
            .headers(bpmHeaders(navigation = false, accept = ACCEPT_XHR))
            .apply { extraHeaders.forEach { (k, v) -> header(k, v) } }
            .post(FormBody.Builder().build())
            .build()
        http.newCall(req).execute().use { resp ->
            RawResp(resp.code, resp.body?.string().orEmpty(), resp.request.url.toString())
        }
    }

    private data class Probe(val code: Int, val location: String?, val body: String)

    private suspend fun probeOnce(
        url: String,
        accept: String = ACCEPT_HTML,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Probe = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url)
            .headers(bpmHeaders(navigation = accept == ACCEPT_HTML, accept = accept))
            .apply { extraHeaders.forEach { (k, v) -> header(k, v) } }
            .get()
            .build()
        probeHttp.newCall(req).execute().use { resp ->
            Probe(resp.code, resp.header("Location"), resp.body?.string().orEmpty())
        }
    }

    private suspend fun navigate(url: String): RawResp = withContext(Dispatchers.IO) {
        var current = SwzxAppClient.upgradeSwzxHttps(url)
        repeat(8) {
            val req = Request.Builder()
                .url(current)
                .headers(bpmHeaders(navigation = true, accept = ACCEPT_HTML))
                .get()
                .build()
            probeHttp.newCall(req).execute().use { resp ->
                val loc = resp.header("Location")
                if (resp.code in 300..399 && !loc.isNullOrBlank()) {
                    val resolved = resp.request.url.resolve(loc)?.toString() ?: loc
                    current = SwzxAppClient.upgradeSwzxHttps(resolved)
                } else {
                    return@withContext RawResp(
                        code = resp.code,
                        body = resp.body?.string().orEmpty(),
                        finalUrl = resp.request.url.toString(),
                    )
                }
            }
        }
        RawResp(code = 302, body = "", finalUrl = current)
    }

    private fun bpmHeaders(navigation: Boolean, accept: String): Headers {
        return Headers.Builder()
            .add("User-Agent", uaHolder.resolveOrFallback())
            .add("Accept", accept)
            .add("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .add("Referer", "${SchoolConfig.PORTAL_BASE}${SchoolConfig.BPM_UI_PATH}")
            .add("Origin", SchoolConfig.PORTAL_BASE)
            .apply {
                if (!navigation) {
                    add("X-Requested-With", "XMLHttpRequest")
                    add("sysappid", SYS_APP_ID)
                }
                tokenId?.let { tok ->
                    add("Authorization", tok)
                    if (userId.isNotBlank()) add("loginUserId", userId)
                    if (orgId.isNotBlank()) add("loginUserOrgId", orgId)
                    if (encodedUserName.isNotBlank()) add("loginUserName", encodedUserName)
                }
            }
            .build()
    }

    private fun looksLikeHtmlPage(body: String): Boolean {
        val trimmed = body.trimStart()
        return trimmed.startsWith("<!DOCTYPE", ignoreCase = true) ||
            trimmed.startsWith("<html", ignoreCase = true) ||
            trimmed.startsWith("<head", ignoreCase = true)
    }

    private fun buildRestUrl(
        path: String,
        params: Map<String, String>,
        addTimestamp: Boolean = true,
    ): String {
        val base = (SchoolConfig.PORTAL_BASE + path).toHttpUrl()
        val builder = base.newBuilder()
        params.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        if (addTimestamp) {
            builder.addQueryParameter("_t", (System.currentTimeMillis() / 1000).toString())
        }
        return builder.build().toString()
    }

    companion object {
        const val KEY_LEAVE_FORM = "bpm_leave_form_v2"
        private const val YDXG_CTX = "ydxg"
        private const val BPM_HOST = "swzx.japt.com.cn"
        private const val GATEWAY_APP_ID = "ly-bpm"
        private const val SYS_APP_ID = "bpm"
        private const val ACCEPT_XHR = "application/json, text/plain, */*"
        private const val ACCEPT_HTML =
            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"

        internal fun doubleUriEncode(value: String): String {
            if (value.isBlank()) return ""
            val once = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
            return URLEncoder.encode(once, "UTF-8").replace("+", "%20")
        }
    }
}

private fun JsonElement.findString(key: String): String? = when (this) {
    is JsonPrimitive -> contentOrNull
    is JsonObject -> {
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: (this[key] as? JsonObject)?.findString(key)
            ?: (this[key] as? JsonArray)?.firstNotNullOfOrNull { it.findString(key) }
    }
    is JsonArray -> firstNotNullOfOrNull { it.findString(key) }
}
