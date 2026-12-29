package com.japt.pocket.v2.data.hall

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.json.JsonTree
import com.japt.pocket.v2.core.json.JsonTree.hasAny
import com.japt.pocket.v2.core.json.JsonTree.textOf
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.portal.PortalClient
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.swzx.SwzxAppClient
import com.japt.pocket.v2.domain.auth.AuthKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 办事大厅全量流程（`zhjz.japt.com.cn:14106` `appStore/v2`）与节假日离校登记（`swzx.japt.com.cn/ydxg`）数据仓库。
 */
@Singleton
class ServiceHallRepository @Inject constructor(
    private val portalClient: PortalClient,
    private val swzxClient: SwzxAppClient,
    private val cacheStore: EncryptedCacheStore,
    private val authSession: AuthSessionController,
) {
    fun observeSnapshot(): Flow<CachedSnapshot<ServiceHallSnapshot>?> =
        cacheStore.observe(CACHE_KEY, ServiceHallSnapshot.serializer())

    /**
     * 分源拉取并按结果合并：空列表是有效新结果；单源失败保留旧值并返回 Partial；
     * 只有全部来源成功才写缓存并允许页面推进新鲜时间戳。
     */
    suspend fun refreshAllOutcome(): ServiceHallRefreshOutcome = coroutineScope {
        val epoch = authSession.currentCasAccountEpoch()
        val prev = cacheStore.get(CACHE_KEY, ServiceHallSnapshot.serializer())?.value
            ?: ServiceHallSnapshot()

        val flowCatTask = async { captureSource { fetchFlowCategories() } }
        val flowAppsTask = async {
            captureSource { fetchPortalApps(SchoolConfig.PORTAL_APP_LABEL_FLOW, isFlow = true) }
        }
        val systemAppsTask = async {
            captureSource { fetchPortalApps(SchoolConfig.PORTAL_APP_LABEL_SYSTEM, isFlow = false) }
        }
        val holidayLcidTask = async { captureSource { fetchHolidayLcid() } }
        val holidayBatchesTask = async { captureSource { fetchHolidayBatches() } }

        val outcome = ServiceHallRefreshPolicy.merge(
            prev = prev,
            categories = flowCatTask.await(),
            flowApps = flowAppsTask.await(),
            systemApps = systemAppsTask.await(),
            holidayLcid = holidayLcidTask.await(),
            holidayBatches = holidayBatchesTask.await(),
            fallbackLcid = SchoolConfig.HOLIDAY_LEAVE_FALLBACK_LCID,
        )
        if (outcome is ServiceHallRefreshOutcome.Complete && epoch == authSession.currentCasAccountEpoch()) {
            // 与换号/退出共用提交锁：不能只做锁外代次检查，否则清缓存后可被在途结果重新写回。
            // 拿到锁后把写入放入 NonCancellable，避免调用方取消时留下写到一半或未发布的结果。
            authSession.commitCasCacheIfCurrent(epoch) {
                withContext(NonCancellable) {
                    cacheStore.put(CACHE_KEY, AuthKind.CAS, outcome.snapshot, ServiceHallSnapshot.serializer())
                }
            }
        }
        outcome
    }

    /** 兼容旧调用：完整成功返回快照；普通部分失败/失败抛出明确异常，绝不把旧数据当成功返回。 */
    suspend fun refreshAll(): ServiceHallSnapshot = when (val outcome = refreshAllOutcome()) {
        is ServiceHallRefreshOutcome.Complete -> outcome.snapshot
        is ServiceHallRefreshOutcome.Partial -> throw ServiceHallRefreshException(outcome.failedSources, outcome.firstError)
        is ServiceHallRefreshOutcome.Failed -> throw outcome.error
    }

    /** 尝试拉取单条事务的详情与潜在 BPM `processId`。 */
    suspend fun resolveAppDetail(app: ServiceHallApp): ServiceHallApp {
        if (app.canRunNativeBpm && app.description.isNotBlank()) return app
        val env = try {
            portalClient.get(
                "api/upp/appStore/getAffairsDetail",
                mapOf("appId" to app.id, "id" to app.id),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return app
        }
        if (!env.success || env.data == null) return app
        val obj = env.data as? JsonObject ?: return app
        val detailDesc = obj.textOf("appDesc", "description", "serviceGuide", "guide", "remark", "content")
            ?.let(ServiceHallParser::stripHtml)
            .orEmpty()
        val detailUrl = obj.textOf("appUrl", "mobileUrl", "pcUrl", "url", "linkUrl").orEmpty().ifBlank { app.url }
        val detailPid = obj.textOf("processId", "wfProcessId", "flowId", "lcid").orEmpty()
            .ifBlank { ServiceHallParser.extractProcessId(detailUrl) }
            .ifBlank { app.processId }
        return app.copy(
            description = detailDesc.ifBlank { app.description },
            url = detailUrl,
            processId = detailPid,
        )
    }

    /** 学生处于「待返校」状态时，一键提交返校确认。 */
    suspend fun confirmHolidayBack(batch: HolidayBatch): String {
        val body = buildJsonObject {
            put("djid", batch.djId)
            put("xsid", batch.studentId)
            put("pkid", batch.pkid)
            put("fxzt", "1")
        }.toString()
        val env = swzxClient.postJson(YDXG_CTX, "api/sm-daily-mgr/jjrdjxx/confirmBackByYD", body)
        if (!env.success) {
            throw AppError.Server(env.httpCode, env.message.ifBlank { "返校确认未成功，请稍后重试" })
        }
        return env.message.ifBlank { "已完成返校确认" }
    }

    private suspend fun fetchFlowCategories(): List<ServiceHallCategory> {
        val env = portalClient.get(
            "api/upp/appStore/v2/queryClassifyList",
            mapOf("labelType" to SchoolConfig.PORTAL_APP_LABEL_FLOW),
        )
        if (env.statusCode == PortalClient.RELOGIN_CODE) {
            throw AppError.ReLoginRequired("统一身份认证已失效，请重新连接校园账号")
        }
        if (!env.success || env.data == null) {
            throw AppError.Server(env.httpCode, env.message.ifBlank { "加载办事流程分类失败" })
        }
        return ServiceHallParser.parseCategories(env.data)
    }

    private suspend fun fetchPortalApps(labelType: String, isFlow: Boolean): List<ServiceHallApp> {
        val baseParams = mapOf(
            "pageNum" to "1",
            "pageSize" to "120",
            "labelType" to labelType,
            "classifyId" to "",
            "searchKey" to "",
        )
        val endpoints = listOf(
            "api/upp/appStore/v2/queryApp",
            "api/upp/appStore/queryApp",
            "api/upp/cardInterface/serviceCenter",
        )
        var lastRelogin: AppError.ReLoginRequired? = null
        var lastError: Throwable? = null
        for (ep in endpoints) {
            val env = try {
                portalClient.get(ep, baseParams)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                continue
            }
            if (env.statusCode == PortalClient.RELOGIN_CODE) {
                lastRelogin = AppError.ReLoginRequired("统一身份认证已失效，请重新连接校园账号")
                continue
            }
            if (env.success && env.data != null) {
                // 接口明确 success 时解析结果（包括空列表）即权威新结果，不再用旧缓存/其他接口兜底。
                return ServiceHallParser.parseApps(env.data, isFlow = isFlow)
            }
            lastError = AppError.Server(env.httpCode, env.message.ifBlank { "加载办事大厅目录失败" })
        }
        lastRelogin?.let { throw it }
        throw lastError ?: AppError.Parse("加载办事大厅目录失败")
    }

    private suspend fun fetchHolidayLcid(): String {
        val env = swzxClient.get(
            YDXG_CTX,
            "api/zhxg-xtgl/openapi/getCsszByCsbz",
            mapOf("csbz" to "RCGL_JJRLFX_LCID"),
        )
        if (env.needsRelogin) {
            throw AppError.ReLoginRequired("校园业务会话已失效，请重新连接统一身份认证")
        }
        if (!env.success) {
            throw AppError.Server(env.httpCode, env.message.ifBlank { "加载节假日流程配置失败" })
        }
        if (env.data == null) throw AppError.Parse("节假日流程配置返回为空")
        return ServiceHallParser.parseHolidayLcid(env.data)
    }

    private suspend fun fetchHolidayBatches(): List<HolidayBatch> {
        val userId = swzxClient.currentUserId(YDXG_CTX)
        val params = if (userId.isNotBlank()) mapOf("loginUserId" to userId) else emptyMap()
        val env = swzxClient.get(YDXG_CTX, "api/sm-daily-mgr/jjrfbxx/selectFbxxList", params)
        if (env.needsRelogin) {
            throw AppError.ReLoginRequired("校园业务会话已失效，请重新连接统一身份认证")
        }
        if (!env.success) {
            throw AppError.Server(env.httpCode, env.message.ifBlank { "加载节假日离校批次失败" })
        }
        if (env.data == null) throw AppError.Parse("节假日离校批次返回为空")
        return ServiceHallParser.parseHolidayBatches(env.data)
    }

    private suspend fun <T> captureSource(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    companion object {
        const val CACHE_KEY = "service_hall_v1"
        private const val YDXG_CTX = "ydxg"
    }
}

object ServiceHallParser {

    private val PROCESS_ID_REGEX = Regex("""(?:processId|lcid|flowId)=([A-Za-z0-9_-]{8,80})""", RegexOption.IGNORE_CASE)
    private val APPLY_PATH_REGEX = Regex("""/process/apply/([A-Za-z0-9_-]{8,80})""", RegexOption.IGNORE_CASE)
    private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    fun parseCategories(data: JsonElement?): List<ServiceHallCategory> {
        if (data == null) return emptyList()
        val rows = JsonTree.pickRows(data) { obj ->
            obj.hasAny("classifyName", "labelName", "typeName", "name")
        }
        val seen = linkedSetOf<String>()
        return rows.mapNotNull { obj ->
            val name = obj.textOf("classifyName", "labelName", "typeName", "name")?.trim().orEmpty()
            if (name.isBlank()) return@mapNotNull null
            val id = obj.textOf("classifyId", "labelId", "id", "code").orEmpty().ifBlank { name }
            if (!seen.add(id)) return@mapNotNull null
            ServiceHallCategory(id = id, name = name)
        }
    }

    fun parseApps(data: JsonElement?, isFlow: Boolean): List<ServiceHallApp> {
        if (data == null) return emptyList()
        val rows = JsonTree.pickRows(data) { obj ->
            obj.hasAny("appName", "serviceName", "affairName", "title", "name") &&
                obj.hasAny("appId", "id", "appUrl", "mobileUrl", "pcUrl", "url", "processId")
        }
        val seen = linkedSetOf<String>()
        return rows.mapNotNull { obj ->
            val name = obj.textOf("appName", "serviceName", "affairName", "title", "name")?.trim().orEmpty()
            if (name.isBlank()) return@mapNotNull null
            val id = obj.textOf("appId", "serviceId", "id").orEmpty().ifBlank { name.hashCode().toString() }
            if (!seen.add("$id|$name")) return@mapNotNull null
            val url = obj.textOf("mobileUrl", "appUrl", "pcUrl", "url", "linkUrl", "jumpUrl").orEmpty()
            val explicitPid = obj.textOf("processId", "wfProcessId", "flowId", "lcid").orEmpty()
            val processId = explicitPid.ifBlank { extractProcessId(url) }
            val desc = obj.textOf("appDesc", "description", "summary", "remark", "brief")
                ?.let(::stripHtml)
                .orEmpty()
            ServiceHallApp(
                id = id,
                name = name,
                categoryId = obj.textOf("classifyId", "categoryId", "typeId", "labelId").orEmpty(),
                categoryName = obj.textOf("classifyName", "categoryName", "typeName", "labelName").orEmpty(),
                department = obj.textOf("deptName", "orgName", "departmentName", "sponsorDept").orEmpty(),
                description = desc,
                url = url,
                processId = processId,
                isFlow = isFlow || processId.isNotBlank(),
                clickCount = obj.textOf("clickCount", "useCount", "hotCount")?.toIntOrNull() ?: 0,
            )
        }
    }

    fun parseHolidayLcid(data: JsonElement?): String {
        val obj = data as? JsonObject ?: return ""
        return (obj["csz"] as? JsonPrimitive)?.contentOrNull?.trim()
            ?: ((obj["data"] as? JsonObject)?.get("csz") as? JsonPrimitive)?.contentOrNull?.trim()
            ?: ""
    }

    fun parseHolidayBatches(data: JsonElement?): List<HolidayBatch> {
        if (data == null) return emptyList()
        val rows = JsonTree.pickRows(data) { obj -> obj.hasAny("FBBT", "fbbt", "DJRQ", "djrq") }
        val seen = linkedSetOf<String>()
        return rows.mapNotNull { obj ->
            val title = obj.textOf("FBBT", "fbbt", "title")?.trim().orEmpty()
            if (title.isBlank()) return@mapNotNull null
            val pkid = obj.textOf("PKID", "pkid", "id").orEmpty().ifBlank { title.hashCode().toString() }
            val djId = obj.textOf("DJID", "djid").orEmpty()
            if (!seen.add("$pkid|$djId")) return@mapNotNull null
            HolidayBatch(
                pkid = pkid,
                title = title,
                year = obj.textOf("ND", "nd").orEmpty(),
                termName = obj.textOf("XN", "xn").orEmpty(),
                status = obj.textOf("ZT", "zt").orEmpty(),
                registerRange = obj.textOf("DJRQ", "djrq").orEmpty(),
                registerStart = obj.textOf("DJKSSJ", "djkssj").orEmpty(),
                registerEnd = obj.textOf("DJJSSJ", "djjssj").orEmpty(),
                holidayRange = obj.textOf("JIRRQ", "JJRRQ", "jjrrq").orEmpty(),
                holidayStart = obj.textOf("JJRKSSJ", "jjrkssj").orEmpty(),
                holidayEnd = obj.textOf("JJRJSSJ", "jjrjssj").orEmpty(),
                djId = djId,
                instanceId = obj.textOf("LCSLID", "lcslid").orEmpty(),
                studentId = obj.textOf("XSID", "xsid").orEmpty(),
            )
        }
    }

    fun extractProcessId(url: String): String {
        if (url.isBlank()) return ""
        PROCESS_ID_REGEX.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        APPLY_PATH_REGEX.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        return ""
    }

    fun stripHtml(raw: String): String = raw
        .replace(HTML_TAG_REGEX, " ")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace(MULTI_SPACE_REGEX, " ")
        .trim()
}
