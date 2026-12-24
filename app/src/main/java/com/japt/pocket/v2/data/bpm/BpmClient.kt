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
import com.japt.pocket.v2.core.network.PortalWire
import com.japt.pocket.v2.core.network.CampusUrlPolicy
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** 提交写请求后，业务层实际确定的结果；网络/解析异常不能被伪装成“明确未提交”。 */
enum class BpmSubmitOutcome {
    SUCCESS,
    REJECTED,
    RESULT_UNCONFIRMED,
}

/**
 * 与旧 [BpmSubmitResult] 兼容的扩展返回值。仅 [BpmSubmitOutcome.RESULT_UNCONFIRMED]
 * 表示服务端可能已经建单，调用方必须阻止再次提交并引导用户核对申请记录。
 */
data class BpmLeaveSubmitResult(
    val outcome: BpmSubmitOutcome,
    val message: String,
)

const val BPM_SUBMIT_UNCONFIRMED_MESSAGE =
    "提交结果待确认：服务端可能已受理本次申请，请先到“我的申请”核对办理记录，确认未成功前勿重复提交。"

/**
 * 非幂等写请求的响应分类（纯函数，便于覆盖传输/网关异常而不访问真实服务）。
 * 只有 HTTP 2xx/4xx 且是 JSON 对象时才尝试给明确结论；5xx、重定向、408、
 * HTML、非 JSON、空响应以及 JSON 中没有明确业务状态时一律视为结果不确定。
 */
internal object BpmWriteOutcomePolicy {
    fun canReplayAfterAuthRejection(httpCode: Int): Boolean = httpCode == 401 || httpCode == 403

    /** 返回响应体是否带有明确的业务失败信号；非数字业务码/未知布尔值属于解析不明，不算明确拒绝。 */
    fun hasExplicitFailureSignal(rawBody: String, json: Json): Boolean {
        val root = runCatching { json.parseToJsonElement(rawBody) as? JsonObject }.getOrNull() ?: return false
        val meta = root["meta"] as? JsonObject
        val flag = sequenceOf(meta?.get("success"), root?.get("success"))
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() }
            .firstOrNull()
        if (flag != null) {
            when (flag) {
                "false", "0" -> return true
                "true", "1" -> Unit
                else -> return false
            }
        }
        val codeText = sequenceOf(
            meta?.get("statusCode"),
            meta?.get("code"),
            root["statusCode"],
            root["code"],
        ).mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
            .firstOrNull() ?: return false
        val code = codeText.toIntOrNull() ?: return false
        return code != 0 && code !in 200..299
    }

    fun classify(
        httpCode: Int,
        rawBody: String,
        json: Json,
        parsedSuccess: Boolean,
        explicitFailure: Boolean,
        transportUncertain: Boolean = false,
    ): BpmSubmitOutcome {
        if (transportUncertain) return BpmSubmitOutcome.RESULT_UNCONFIRMED
        val root = runCatching { json.parseToJsonElement(rawBody) as? JsonObject }.getOrNull()
            ?: return BpmSubmitOutcome.RESULT_UNCONFIRMED
        if (root.isEmpty()) return BpmSubmitOutcome.RESULT_UNCONFIRMED
        if (httpCode in 200..299) {
            return when {
                parsedSuccess -> BpmSubmitOutcome.SUCCESS
                explicitFailure -> BpmSubmitOutcome.REJECTED
                else -> BpmSubmitOutcome.RESULT_UNCONFIRMED
            }
        }
        // 408 可能已到业务层但客户端等超时；其余明确 4xx 且为 JSON 对象才按业务拒绝处理。
        if (httpCode in 400..499 && httpCode != 408) return BpmSubmitOutcome.REJECTED
        return BpmSubmitOutcome.RESULT_UNCONFIRMED
    }
}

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
    @BpmCookies private val cookieJar: MemoryCookieJar,
    private val uaHolder: AppUserAgent,
    private val cacheStore: EncryptedCacheStore,
    private val json: Json,
) {
    private val sessionMutex = Mutex()
    // 事务中心 REST 请求禁止 OkHttp 自动跟随 301/302/303/307/308，避免跨域携带自定义登录头或重放非幂等 POST。
    private val noRedirectHttp: OkHttpClient by lazy {
        http.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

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

        // 绑定本次加载发起时的 CAS 账号代次：网络期间若退出/换号，迟到结果不得写入 CAS 归属缓存。
        val casAccountEpoch = auth.currentCasAccountEpoch()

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
            // 不能吞掉移动学工加载错误后退回标准解析，否则会把残缺/空 schema 当成可提交表单。
            return loadYdxgForm(processId)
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

        if (fields.isEmpty()) {
            // forms/config 是标准 BPM 表单完整 schema 的唯一来源；失败或解析为空时不能退化为仅有预填值的
            // 合成字段（缺少必填/只读/附件/子表元数据），否则会把残缺表单当作可提交表单。
            if (formMeta.formNumber.isBlank()) {
                throw AppError.Server(
                    formResp.code,
                    "未能获取表单字段配置，当前版本无法安全提交，请稍后重试或前往网页端办理",
                )
            }
            val configResp = bpmGetWithRetry(
                relPath = "forms/config",
                params = mapOf("formNumber" to formMeta.formNumber),
            )
            diag += "GET forms/config -> HTTP ${configResp.code}"
            if (configResp.code !in 200..299 || looksLikeHtmlPage(configResp.body)) {
                throw AppError.Server(
                    configResp.code,
                    "未能获取表单字段配置（HTTP ${configResp.code}），请稍后重试或前往网页端办理",
                )
            }
            fields = BpmFormParser.parseDesignerConfig(configResp.body, formMeta.prefilledValues)
            if (fields.isEmpty()) {
                throw AppError.Server(
                    configResp.code,
                    "未能解析表单字段配置，当前版本无法安全提交，请稍后重试或前往网页端办理",
                )
            }
        }
        diag += "解析表单控件 ${fields.count { it.kind != BpmFieldKind.SECTION }} 项"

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
            // 与 AuthSessionController 的换号/退出清理共用会话提交锁：发布前原子校验账号代次，
            // 校验与写入之间不会插入旧账号缓存清理。
            auth.commitCasCacheIfCurrent(casAccountEpoch) {
                cacheStore.put(KEY_LEAVE_FORM, AuthKind.CAS, form, BpmLeaveForm.serializer())
            }
        }
        return form
    }

    /**
     * 移动学工动态表单加载链路（复用事务中心 `/restfulBpm` 已认证会话）：
     * 1. `GET /restfulBpm/bpm/rest/processes/tasks/form/json` 获取当前节点与后继节点配置；
     * 2. `GET /restfulBpm/api/sm-bpm-expansion/processdefine/getProcessFormParams` 获取表单 `bdid` 等参数；
     * 3. `GET /restfulBpm/api/sm-dynamic-form/dynamicShow/queryZdflInfo` 获取字段分组；
     * 4. `GET /restfulBpm/api/sm-dynamic-form/dynamicShow/queryBdzdInfo` 获取字段列表。
     *
     * `/ydxg` 是另一套独立的子系统会话，不能拿事务中心 `/restfulBpm` 的登录态去调用；
     * 否则服务端返回 401，用户会看到“会话已失效”，点重新连接还会清掉统一认证。
     */
    private suspend fun loadYdxgForm(processId: String): BpmLeaveForm {
        val generatedDocUnid = UUID.randomUUID().toString().replace("-", "")
        val formResp = bpmGetWithRetry(
            relPath = "processes/tasks/form/json",
            params = mapOf("processId" to processId, "docUnid" to generatedDocUnid),
        )
        val formEnv = parseYdxgEnvelope(formResp)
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

        val paramsEnv = ydxgApiGet(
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
        val effectiveObjId = procParams.objId.ifBlank { userId.ifBlank { auth.prefilledAccount(com.japt.pocket.v2.domain.auth.AuthKind.CAS) } }
        val isEditable = ydxgMeta.isFirstNodeFlag == "true" || ydxgMeta.status != "ARC"

        val zdflEnv = ydxgApiGet(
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
        if (!zdflEnv.success || zdflEnv.data == null) {
            throw AppError.Server(
                zdflEnv.httpCode,
                zdflEnv.message.ifBlank { "未能获取表单字段分组（HTTP ${zdflEnv.httpCode}），请稍后重试" },
            )
        }
        val allCategories = BpmFormParser.parseYdxgCategories(zdflEnv.data)
        if (allCategories.isEmpty()) {
            throw AppError.Server(zdflEnv.httpCode, "未获取到表单字段分组，请稍后重试")
        }
        // 一对多子表分类保留在 session.categories 中作为提交阻断项，不能静默过滤后只提交主表。
        val categories = allCategories.filter { !it.isOneToMany }

        val allFields = mutableListOf<BpmField>()
        val allMetas = mutableListOf<YdxgFieldMeta>()
        val initialValues = LinkedHashMap<String, String>()
        val hiddenBlockers = mutableListOf<String>()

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
            val categoryName = cat.flmc.ifBlank { cat.flid }
            val bdzdEnv = ydxgApiGet("api/sm-dynamic-form/dynamicShow/queryBdzdInfo", bdzdParams)
            if (!bdzdEnv.success || bdzdEnv.data == null) {
                throw AppError.Server(
                    bdzdEnv.httpCode,
                    bdzdEnv.message.ifBlank { "未能获取表单分组「$categoryName」的字段配置，请稍后重试" },
                )
            }
            if (!BpmFormParser.isValidYdxgFieldsPayload(bdzdEnv.data)) {
                throw AppError.Server(
                    bdzdEnv.httpCode,
                    "表单分组「$categoryName」的字段配置格式异常，请稍后重试",
                )
            }
            BpmFormParser.collectYdxgHiddenBlockers(bdzdEnv.data).forEach { label ->
                hiddenBlockers += "隐藏必填项「$label」当前无法填写且未预填，本次不会提交，请前往学校网页端处理。"
            }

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
                        ydxgApiGet(prefill.jkUrl.trimStart('/'), bdzdParams)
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
                    val optEnv = ydxgApiGet(fullRel, query)
                    if (!optEnv.success || optEnv.data == null) {
                        throw AppError.Server(
                            optEnv.httpCode,
                            optEnv.message.ifBlank { "未能加载「${field.label}」的可选项，请稍后重试" },
                        )
                    }
                    val loadedOpts = BpmFormParser.parseYdxgRemoteOptions(optEnv.data)
                    if (loadedOpts.isEmpty()) {
                        throw AppError.Server(
                            optEnv.httpCode,
                            "未能加载「${field.label}」的可选项，请稍后重试",
                        )
                    }
                    field = field.copy(options = loadedOpts)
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
                ydxgApiGet(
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
            categories = allCategories,
            fieldMetas = allMetas,
            nextNodes = ydxgMeta.nextNodes,
            extraBlockers = hiddenBlockers.toList(),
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
        val checked = submitLeaveFormChecked(form, values, selectedApprover, remark)
        return BpmSubmitResult(
            success = checked.outcome == BpmSubmitOutcome.SUCCESS,
            message = checked.message,
        )
    }

    /**
     * 可区分“明确拒绝”与“结果待确认”的提交入口。LeaveViewModel 必须使用本方法，
     * 不能仅凭 success=false 就把不确定写请求重新显示为可提交。
     */
    suspend fun submitLeaveFormChecked(
        form: BpmLeaveForm,
        values: Map<String, String>,
        selectedApprover: BpmApproverOption? = null,
        remark: String = "",
    ): BpmLeaveSubmitResult {
        // 数据层再次审计：附件/一对多子表/只读必填缺失/必填未填时，绝不调用任何写接口。
        val audit = BpmFormParser.auditSubmission(form, values)
        if (!audit.canSubmit) {
            return BpmLeaveSubmitResult(
                outcome = BpmSubmitOutcome.REJECTED,
                message = audit.message ?: "表单尚未填写完整或当前版本暂不支持提交",
            )
        }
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
        val meta = BpmFormParser.extractMeta(resp.body)
        val outcome = BpmWriteOutcomePolicy.classify(
            httpCode = resp.code,
            rawBody = resp.body,
            json = json,
            parsedSuccess = meta.success,
            explicitFailure = BpmWriteOutcomePolicy.hasExplicitFailureSignal(resp.body, json),
            transportUncertain = resp.uncertain,
        )
        return when (outcome) {
            BpmSubmitOutcome.SUCCESS -> BpmLeaveSubmitResult(
                outcome = outcome,
                message = meta.message.ifBlank { "申请已提交" },
            )
            BpmSubmitOutcome.REJECTED -> BpmLeaveSubmitResult(
                outcome = outcome,
                message = meta.message.ifBlank { "提交未成功（HTTP ${resp.code}）" },
            )
            BpmSubmitOutcome.RESULT_UNCONFIRMED -> unconfirmedSubmitResult()
        }
    }

    private suspend fun submitYdxgForm(
        form: BpmLeaveForm,
        session: YdxgFormSession,
        values: Map<String, String>,
        selectedApprover: BpmApproverOption?,
        remark: String,
    ): BpmLeaveSubmitResult {
        // 1. 首次提交先校验申请次数/时间限制
        if (session.isNewDocFlag == "true") {
            val checkBody = BpmFormParser.buildYdxgCheckLimitBody(session, selectedApprover)
            val checkEnv = ydxgApiPost(
                relPath = "api/sm-bpm-expansion/processdefine/checkApplyLimit",
                bodyJson = checkBody,
            )
            val checkObj = checkEnv.data as? JsonObject
            val checkBiz = evaluateNestedBusiness(checkEnv.data)
            // 条件校验没有建单副作用：即便传输/解析失败也只能是“本次未提交的失败”，不能让用户误以为待核对。
            if (checkEnv.uncertain) {
                return BpmLeaveSubmitResult(
                    outcome = BpmSubmitOutcome.REJECTED,
                    message = "暂时无法校验申请条件，本次尚未提交，请稍后重试。",
                )
            }
            if (!checkEnv.success || !checkBiz.ok) {
                val msg = checkBiz.message
                    ?: (checkObj?.get("msg") as? JsonPrimitive)?.contentOrNull
                    ?: checkEnv.message.ifBlank { "当前暂不满足申请条件" }
                return BpmLeaveSubmitResult(outcome = BpmSubmitOutcome.REJECTED, message = msg)
            }
        }

        // 2. 保存动态表单填写内容
        val saveAllBody = try {
            BpmFormParser.buildYdxgSaveAllBody(
                session = session,
                fields = form.fields,
                values = values,
            )
        } catch (e: IllegalArgumentException) {
            return BpmLeaveSubmitResult(
                outcome = BpmSubmitOutcome.REJECTED,
                message = e.message ?: "表单包含暂不支持在线填写的内容，本次不会提交",
            )
        }
        val saveEnv = ydxgApiPost(
            relPath = "api/sm-dynamic-form/openapi/dynamic/save/all",
            bodyJson = saveAllBody,
        )
        if (saveEnv.uncertain) return unconfirmedSubmitResult()
        val saveBiz = evaluateNestedBusiness(saveEnv.data)
        if (saveEnv.success && !saveBiz.ok && !saveBiz.explicitFailure) return unconfirmedSubmitResult()
        if (!saveEnv.success || !saveBiz.ok) {
            return BpmLeaveSubmitResult(
                outcome = BpmSubmitOutcome.REJECTED,
                message = saveBiz.message
                    ?: saveEnv.message.ifBlank { "保存表单内容失败，请检查填写项后重试" },
            )
        }

        // 3. 若节点配置了分支条件表单接口，先获取分支数据
        var branchData: JsonElement? = null
        if (session.fzbdsjjk.isNotBlank()) {
            val branchEnv = ydxgApiPost(
                relPath = session.fzbdsjjk.trimStart('/'),
                bodyJson = session.processApplyInfoJson,
            )
            if (branchEnv.uncertain) return unconfirmedSubmitResult()
            if (!branchEnv.success || branchEnv.data == null) {
                return BpmLeaveSubmitResult(
                    outcome = BpmSubmitOutcome.REJECTED,
                    message = branchEnv.message.ifBlank { "未能获取分支表单数据，请稍后重试" },
                )
            }
            val branchBiz = evaluateNestedBusiness(branchEnv.data)
            if (!branchBiz.ok) {
                if (!branchBiz.explicitFailure) return unconfirmedSubmitResult()
                return BpmLeaveSubmitResult(
                    outcome = BpmSubmitOutcome.REJECTED,
                    message = branchBiz.message ?: branchEnv.message.ifBlank { "分支表单数据获取失败，请稍后重试" },
                )
            }
            val obj = branchEnv.data as? JsonObject
                ?: return BpmLeaveSubmitResult(
                    outcome = BpmSubmitOutcome.REJECTED,
                    message = "分支表单数据格式异常，本次不会继续提交，请稍后重试",
                )
            branchData = obj["formData"]
        }

        // 4. 推进流程节点
        val processBody = BpmFormParser.buildYdxgSaveProcessBody(
            session = session,
            selectedApprover = selectedApprover,
            remark = remark,
            branchFormData = branchData,
        )
        val submitEnv = ydxgApiPost(
            relPath = "api/sm-bpm-expansion/processdefine/saveProcessInfo",
            bodyJson = processBody,
        )
        // 关键的非幂等写：一旦服务端可能已经受理，绝不按普通失败返回，也不得自动重放。
        if (submitEnv.uncertain) return unconfirmedSubmitResult()
        val submitBiz = evaluateNestedBusiness(submitEnv.data)
        if (submitEnv.success && !submitBiz.ok && !submitBiz.explicitFailure) return unconfirmedSubmitResult()
        val bizMsg = submitBiz.message ?: submitEnv.message
        val ok = submitEnv.success && submitBiz.ok
        return if (ok) {
            BpmLeaveSubmitResult(BpmSubmitOutcome.SUCCESS, bizMsg.ifBlank { "登记已提交" })
        } else {
            BpmLeaveSubmitResult(BpmSubmitOutcome.REJECTED, bizMsg.ifBlank { "提交未成功，请稍后重试" })
        }
    }

    private fun unconfirmedSubmitResult() =
        BpmLeaveSubmitResult(BpmSubmitOutcome.RESULT_UNCONFIRMED, BPM_SUBMIT_UNCONFIRMED_MESSAGE)

    /** explicitFailure=false 表示业务状态无法识别，不能当作服务端明确拒绝。 */
    private data class NestedBusinessResult(
        val ok: Boolean,
        val message: String?,
        val explicitFailure: Boolean = false,
    )

    /**
     * 检查包在 data 里的业务返回对象（如 {code:0,msg:"ok"} / {success:false,msg:"..."}）。
     * 只有明确为成功（无 code 或 code∈{0,200}、无 success 或 success=true）才放行；
     * 未知/非数字业务码或 success=false 一律按失败处理。无 data 对象时交给外层 envelope 判定。
     */
    private fun evaluateNestedBusiness(data: JsonElement?): NestedBusinessResult {
        val obj = data as? JsonObject ?: return NestedBusinessResult(true, null)
        val msgPrim = (obj["msg"] ?: obj["message"]) as? JsonPrimitive
        val msg = msgPrim?.contentOrNull?.takeIf { it.isNotBlank() }
        val successText = (obj["success"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
        if (successText != null) {
            when (successText) {
                "true", "1" -> Unit
                "false", "0" -> return NestedBusinessResult(false, msg, explicitFailure = true)
                else -> return NestedBusinessResult(false, msg ?: "服务返回了无法识别的业务状态")
            }
        }
        val meta = obj["meta"] as? JsonObject
        val metaSuccessText = (meta?.get("success") as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
        if (metaSuccessText != null) {
            when (metaSuccessText) {
                "true", "1" -> Unit
                "false", "0" -> return NestedBusinessResult(false, msg, explicitFailure = true)
                else -> return NestedBusinessResult(false, msg ?: "服务返回了无法识别的业务状态")
            }
        }
        val codePrim = (obj["code"] ?: obj["statusCode"] ?: meta?.get("statusCode") ?: meta?.get("code")) as? JsonPrimitive
        if (codePrim != null) {
            val code = codePrim.contentOrNull?.trim()?.toIntOrNull()
                ?: return NestedBusinessResult(false, msg ?: "服务返回了无法识别的业务状态码")
            if (code != 0 && code != 200) {
                return NestedBusinessResult(false, msg, explicitFailure = true)
            }
        }
        return NestedBusinessResult(true, msg)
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

    private data class RawResp(
        val code: Int,
        val body: String,
        val finalUrl: String,
        val uncertain: Boolean = false,
    )
    private data class YdxgEnvelope(
        val success: Boolean,
        val data: JsonElement?,
        val message: String,
        val httpCode: Int,
        val uncertain: Boolean = false,
    )

    /**
     * 事务中心 `/restfulBpm` 会话已被网关验证可用。移动学工的 JSON API 同样经该入口代理：
     * 例如 `/restfulBpm/api/sm-bpm-expansion/...`。不得改用 `/ydxg/api/...`（另一套 Cookie 域/会话）。
     */
    private suspend fun ydxgApiGet(
        relPath: String,
        params: Map<String, String>,
    ): YdxgEnvelope {
        val path = relPath.trim().trimStart('/')
        require(path.isNotEmpty() && !path.startsWith("http", ignoreCase = true) && !path.contains("://")) {
            "无效的移动学工接口路径"
        }
        val raw = guardedRead(path) {
            ensureSession(force = false)
            val url = buildRestUrl("/restfulBpm/$path", params)
            var resp = withContext(Dispatchers.IO) { executeGet(url) }
            if (BpmFormParser.looksLikeNotLoggedIn(resp.code, resp.body)) {
                ensureSession(force = true)
                resp = withContext(Dispatchers.IO) { executeGet(url) }
                if (BpmFormParser.looksLikeNotLoggedIn(resp.code, resp.body)) {
                    throw AppError.ReLoginRequired("事务中心请假会话已失效，请重新连接统一身份认证")
                }
            }
            resp
        }
        return parseYdxgEnvelope(raw)
    }

    /**
     * 移动学工 JSON 写请求：仅在 HTTP 401/403 明确拒绝进入业务处理时重登补发一次。
     * 网络中断、5xx、重定向、HTML/非 JSON 或业务状态不明均为结果待确认，不自动重放，
     * 由提交入口保留为非幂等写的不确定状态。
     */
    private suspend fun ydxgApiPost(relPath: String, bodyJson: String): YdxgEnvelope {
        val path = relPath.trim().trimStart('/')
        require(path.isNotEmpty() && !path.startsWith("http", ignoreCase = true) && !path.contains("://")) {
            "无效的移动学工接口路径"
        }
        ensureSessionForWrite(path, force = false)
        val url = buildRestUrl("/restfulBpm/$path", emptyMap(), addTimestamp = false)
        var resp = executeYdxgWriteOnce(url, bodyJson)
        if (BpmWriteOutcomePolicy.canReplayAfterAuthRejection(resp.code)) {
            ensureSessionForWrite(path, force = true)
            resp = executeYdxgWriteOnce(url, bodyJson)
            if (BpmWriteOutcomePolicy.canReplayAfterAuthRejection(resp.code)) {
                throw AppError.ReLoginRequired("事务中心请假会话已失效，请重新连接统一身份认证")
            }
        }
        if (resp.uncertain) {
            return YdxgEnvelope(
                success = false,
                data = null,
                message = BPM_SUBMIT_UNCONFIRMED_MESSAGE,
                httpCode = 0,
                uncertain = true,
            )
        }
        val parsed = parseYdxgEnvelope(resp)
        val outcome = BpmWriteOutcomePolicy.classify(
            httpCode = resp.code,
            rawBody = resp.body,
            json = json,
            parsedSuccess = parsed.success,
            explicitFailure = BpmWriteOutcomePolicy.hasExplicitFailureSignal(resp.body, json),
        )
        return parsed.copy(uncertain = outcome == BpmSubmitOutcome.RESULT_UNCONFIRMED)
    }

    private suspend fun executeClassicWriteOnce(relPath: String, formFields: Map<String, String>): RawResp =
        try {
            executeWrite(relPath) { postBpmOnce(relPath, formFields) }
        } catch (e: AppError.Network) {
            RawResp(code = 0, body = "", finalUrl = "", uncertain = true)
        }

    /** 传输层中断统一折叠为 uncertain；ensureSessionForWrite 的前置失败仍保留普通网络错误。 */
    private suspend fun executeYdxgWriteOnce(url: String, bodyJson: String): RawResp {
        return try {
            executeWrite(url) { executeLegacyPostJson(url, bodyJson) }
        } catch (e: AppError.Network) {
            RawResp(code = 0, body = "", finalUrl = url, uncertain = true)
        }
    }

    private suspend fun executeLegacyPostJson(url: String, bodyJson: String): RawResp =
        withContext(Dispatchers.IO) {
            val headers = bpmHeaders(navigation = false, accept = ACCEPT_XHR, targetUrl = url)
                .newBuilder()
                .add("Content-Type", "application/json; charset=utf-8")
                .build()
            val req = Request.Builder()
                .url(url)
                .headers(headers)
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            noRedirectHttp.newCall(req).execute().use { resp ->
                RawResp(resp.code, resp.body?.string().orEmpty(), resp.request.url.toString())
            }
        }

    private fun parseYdxgEnvelope(resp: RawResp): YdxgEnvelope {
        val root = runCatching { json.parseToJsonElement(resp.body) as? JsonObject }.getOrNull()
        val meta = root?.get("meta") as? JsonObject
        val data = root?.get("data")?.takeUnless { it is kotlinx.serialization.json.JsonNull }
        val message = sequenceOf(
            meta?.get("message"),
            meta?.get("msg"),
            root?.get("message"),
            root?.get("msg"),
        ).mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }.firstOrNull().orEmpty()
        val explicitSuccess = sequenceOf(meta?.get("success"), root?.get("success"))
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() }
            .firstOrNull()
        val flagOk = when (explicitSuccess) {
            "true", "1" -> true
            "false", "0" -> false
            null -> null
            else -> false
        }
        val code = sequenceOf(meta?.get("statusCode"), meta?.get("code"), root?.get("statusCode"), root?.get("code"))
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull() }
            .firstOrNull()
        val codeOk = code == null || code == 0 || code in 200..299
        val ok = resp.code in 200..299 && codeOk && (flagOk ?: (root != null && data != null))
        return YdxgEnvelope(success = ok, data = data, message = message, httpCode = resp.code)
    }

    private suspend fun bpmGetWithRetry(
        relPath: String,
        params: Map<String, String>,
    ): RawResp = guardedRead(relPath) {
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
    ): RawResp {
        ensureSessionForWrite(relPath, force = false)
        var resp = executeClassicWriteOnce(relPath, formFields)
        // 仅在明确 401/403 拒绝进入业务处理时自动重登并补发一次；5xx/HTML/解析异常绝不重放。
        if (BpmWriteOutcomePolicy.canReplayAfterAuthRejection(resp.code)) {
            ensureSessionForWrite(relPath, force = true)
            resp = executeClassicWriteOnce(relPath, formFields)
            if (BpmWriteOutcomePolicy.canReplayAfterAuthRejection(resp.code)) {
                throw AppError.ReLoginRequired("事务中心请假会话已失效，请重新连接统一身份认证")
            }
        }
        return resp
    }

    private suspend fun ensureSessionForWrite(path: String, force: Boolean) {
        try {
            ensureSession(force)
        } catch (e: AppError) {
            throw e
        } catch (e: IOException) {
            // 此时尚未发送业务写请求，可如实提示网络失败。
            throw networkErrorOf("学生请假 $path", e)
        }
    }

    /** 写请求网络异常时结果未知：不重置会话、不重放，提示用户先核对办理记录。 */
    private suspend fun <T> executeWrite(path: String, block: suspend () -> T): T {
        try {
            return block()
        } catch (e: AppError) {
            throw e
        } catch (e: IOException) {
            throw AppError.Network(
                "提交结果未知：网络在获取响应时中断，服务端可能已受理本次操作。请先到“我的申请”核对是否已提交成功，确认未成功后再重试，避免重复提交。\n原因：${TransportFailure.userReason(e)}",
                e,
            )
        }
    }

    /** 仅幂等 GET 使用：瞬断时重建会话并最多重发一次。 */
    private suspend fun <T> guardedRead(path: String, block: suspend () -> T): T {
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
            // 非幂等写只发送一次，禁止因 404/502/HTML 等再向备用路径自动重放。
            executePostForm(primaryUrl, formFields)
        }

    private fun executeGet(url: String): RawResp {
        val req = Request.Builder()
            .url(url)
            .headers(bpmHeaders(navigation = false, accept = ACCEPT_XHR, targetUrl = url))
            .get()
            .build()
        return noRedirectHttp.newCall(req).execute().use { resp ->
            RawResp(resp.code, resp.body?.string().orEmpty(), resp.request.url.toString())
        }
    }

    private fun executePostForm(url: String, fields: Map<String, String>): RawResp {
        val body = FormBody.Builder().apply {
            fields.forEach { (k, v) -> add(k, v) }
        }.build()
        val req = Request.Builder()
            .url(url)
            .headers(bpmHeaders(navigation = false, accept = ACCEPT_XHR, targetUrl = url))
            .post(body)
            .build()
        return noRedirectHttp.newCall(req).execute().use { resp ->
            RawResp(resp.code, resp.body?.string().orEmpty(), resp.request.url.toString())
        }
    }

    private suspend fun postFormRaw(
        url: String,
        extraHeaders: Map<String, String>,
    ): RawResp = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url)
            .headers(bpmHeaders(navigation = false, accept = ACCEPT_XHR, targetUrl = url))
            .apply { extraHeaders.forEach { (k, v) -> header(k, v) } }
            .post(FormBody.Builder().build())
            .build()
        noRedirectHttp.newCall(req).execute().use { resp ->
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
            .headers(bpmHeaders(navigation = accept == ACCEPT_HTML, accept = accept, targetUrl = url))
            .apply { extraHeaders.forEach { (k, v) -> header(k, v) } }
            .get()
            .build()
        probeHttp.newCall(req).execute().use { resp ->
            Probe(resp.code, resp.header("Location"), resp.body?.string().orEmpty())
        }
    }

    private suspend fun navigate(url: String): RawResp = withContext(Dispatchers.IO) {
        var current = CampusUrlPolicy.upgradeSwzxHttps(url)
        repeat(8) {
            val req = Request.Builder()
                .url(current)
                .headers(bpmHeaders(navigation = true, accept = ACCEPT_HTML, targetUrl = current))
                .get()
                .build()
            probeHttp.newCall(req).execute().use { resp ->
                val loc = resp.header("Location")
                if (resp.code in 300..399 && !loc.isNullOrBlank()) {
                    val resolved = resp.request.url.resolve(loc)?.toString() ?: loc
            current = CampusUrlPolicy.upgradeSwzxHttps(resolved)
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

    private fun bpmHeaders(navigation: Boolean, accept: String, targetUrl: String): Headers =
        buildBpmHeaders(
            targetUrl = targetUrl,
            navigation = navigation,
            accept = accept,
            userAgent = uaHolder.resolveOrFallback(),
            tokenId = tokenId,
            userId = userId,
            orgId = orgId,
            encodedUserName = encodedUserName,
        )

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

        /**
         * 纯函数版本的 BPM 请求头构造：仅当目标与事务中心同源时才附加登录凭据、Cookie 依赖之外的
         * Authorization、loginUser 系列、Origin、Referer、CSRF 等敏感头；跨域仅保留通用协商头。
         */
        internal fun buildBpmHeaders(
            targetUrl: String,
            navigation: Boolean,
            accept: String,
            userAgent: String,
            tokenId: String?,
            userId: String = "",
            orgId: String = "",
            encodedUserName: String = "",
        ): Headers {
        val trusted = CampusUrlPolicy.isSameOrigin(targetUrl, SchoolConfig.PORTAL_BASE)
            val builder = Headers.Builder()
                .add("User-Agent", userAgent)
                .add("Accept", accept)
                .add("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            if (trusted) {
                builder.add("Referer", "${SchoolConfig.PORTAL_BASE}${SchoolConfig.BPM_UI_PATH}")
                    .add("Origin", SchoolConfig.PORTAL_BASE)
                if (!navigation) {
                    builder.add("X-Requested-With", "XMLHttpRequest")
                    builder.add("sysappid", SYS_APP_ID)
                }
                tokenId?.takeIf { it.isNotBlank() }?.let { tok ->
                    builder.add("Authorization", tok)
                    if (userId.isNotBlank()) builder.add("loginUserId", userId)
                    if (orgId.isNotBlank()) builder.add("loginUserOrgId", orgId)
                    if (encodedUserName.isNotBlank()) builder.add("loginUserName", encodedUserName)
                }
            }
            return builder.build()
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
