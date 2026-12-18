package com.japt.pocket.v2.data.hall

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.json.JsonTree
import com.japt.pocket.v2.core.json.JsonTree.hasAny
import com.japt.pocket.v2.core.json.JsonTree.textOf
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.portal.PortalClient
import com.japt.pocket.v2.data.swzx.SwzxAppClient
import com.japt.pocket.v2.domain.auth.AuthKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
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
) {
    fun observeSnapshot(): Flow<CachedSnapshot<ServiceHallSnapshot>?> =
        cacheStore.observe(CACHE_KEY, ServiceHallSnapshot.serializer())

    suspend fun refreshAll(): ServiceHallSnapshot = coroutineScope {
        val prev = cacheStore.get(CACHE_KEY, ServiceHallSnapshot.serializer())?.value
            ?: ServiceHallSnapshot()

        val flowCatTask = async {
            runCatching {
                val env = portalClient.get(
                    "api/upp/appStore/v2/queryClassifyList",
                    mapOf("labelType" to SchoolConfig.PORTAL_APP_LABEL_FLOW),
                )
                if (env.success && env.data != null) ServiceHallParser.parseCategories(env.data) else emptyList()
            }.getOrElse { e ->
                if (e is CancellationException) throw e
                emptyList()
            }
        }

        val flowAppsTask = async {
            fetchPortalApps(SchoolConfig.PORTAL_APP_LABEL_FLOW, isFlow = true)
        }

        val systemAppsTask = async {
            fetchPortalApps(SchoolConfig.PORTAL_APP_LABEL_SYSTEM, isFlow = false)
        }

        val holidayTask = async {
            runCatching { fetchHolidayInfo() }.getOrElse { e ->
                if (e is CancellationException) throw e
                prev.holidayProcessId.ifBlank { SchoolConfig.HOLIDAY_LEAVE_FALLBACK_LCID } to prev.holidayBatches
            }
        }

        val flowCats = flowCatTask.await()
        val flowApps = flowAppsTask.await()
        val systemApps = systemAppsTask.await()
        val (holidayLcid, holidayBatches) = holidayTask.await()

        val merged = ServiceHallSnapshot(
            flowCategories = flowCats.ifEmpty { prev.flowCategories },
            flowApps = flowApps.ifEmpty { prev.flowApps },
            systemApps = systemApps.ifEmpty { prev.systemApps },
            holidayBatches = holidayBatches.ifEmpty { prev.holidayBatches },
            holidayProcessId = holidayLcid.ifBlank {
                prev.holidayProcessId.ifBlank { SchoolConfig.HOLIDAY_LEAVE_FALLBACK_LCID }
            },
        )
        cacheStore.put(CACHE_KEY, AuthKind.CAS, merged, ServiceHallSnapshot.serializer())
        merged
    }

    /** 尝试拉取单条事务的详情与潜在 BPM `processId`。 */
    suspend fun resolveAppDetail(app: ServiceHallApp): ServiceHallApp {
        if (app.canRunNativeBpm && app.description.isNotBlank()) return app
        val env = runCatching {
            portalClient.get(
                "api/upp/appStore/getAffairsDetail",
                mapOf("appId" to app.id, "id" to app.id),
            )
        }.getOrNull() ?: return app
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
        var lastRelogin = false
        for (ep in endpoints) {
            val env = try {
                portalClient.get(ep, baseParams)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                throw e
            } catch (_: Throwable) {
                continue
            }
            if (env.statusCode == PortalClient.RELOGIN_CODE) {
                lastRelogin = true
                continue
            }
            if (env.success && env.data != null) {
                val parsed = ServiceHallParser.parseApps(env.data, isFlow = isFlow)
                if (parsed.isNotEmpty()) return parsed
            }
        }
        if (lastRelogin) {
            throw AppError.ReLoginRequired("统一身份认证已失效，请重新连接校园账号")
        }
        return emptyList()
    }

    private suspend fun fetchHolidayInfo(): Pair<String, List<HolidayBatch>> = coroutineScope {
        val userId = swzxClient.currentUserId(YDXG_CTX)
        val lcidTask = async {
            runCatching {
                val env = swzxClient.get(
                    YDXG_CTX,
                    "api/zhxg-xtgl/openapi/getCsszByCsbz",
                    mapOf("csbz" to "RCGL_JJRLFX_LCID"),
                )
                ServiceHallParser.parseHolidayLcid(env.data)
            }.getOrNull().orEmpty()
        }
        val batchesTask = async {
            val params = if (userId.isNotBlank()) mapOf("loginUserId" to userId) else emptyMap()
            val env = swzxClient.get(YDXG_CTX, "api/sm-daily-mgr/jjrfbxx/selectFbxxList", params)
            if (env.success && env.data != null) {
                ServiceHallParser.parseHolidayBatches(env.data)
            } else {
                emptyList()
            }
        }
        val lcid = lcidTask.await().ifBlank { SchoolConfig.HOLIDAY_LEAVE_FALLBACK_LCID }
        lcid to batchesTask.await()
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
        .replace(Regex("""\s+"""), " ")
        .trim()
}
