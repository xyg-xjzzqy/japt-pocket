package com.japt.pocket.v2.data.volunteer

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.json.JsonTree.textOf
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.swzx.SwzxAppClient
import com.japt.pocket.v2.domain.auth.AuthKind
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 团委志愿服务（`https://swzx.japt.com.cn/zyfwgl/api/yl-volunteer/...`）原生 JSON 仓库。
 */
@Singleton
class VolunteerRepository @Inject constructor(
    private val swzxClient: SwzxAppClient,
    private val cacheStore: EncryptedCacheStore,
) {
    fun observeCache(): Flow<CachedSnapshot<VolunteerCacheSnapshot>?> =
        cacheStore.observe(CACHE_KEY, VolunteerCacheSnapshot.serializer())

    fun resetSession() = swzxClient.resetContext(CTX)

    suspend fun fetchActivities(
        keyword: String = "",
        onlyAvailable: Boolean = false,
        pageSize: Int = 30,
    ): List<VolunteerActivity> {
        val body = buildJsonObject {
            put("hdjb", buildJsonArray {})
            put("hdxm", buildJsonArray {})
            put("hdzt", buildJsonArray {})
            put("qt", if (onlyAvailable) "1" else "")
            put("hdmc", keyword.trim())
            put("pageNum", 1)
            put("pageSize", pageSize)
        }.toString()
        val env = swzxClient.postJson(CTX, "$API_BASE/mobileHome/getMobileHomeDataByParams", body)
        if (!env.success) throw AppError.Server(env.httpCode, env.message.ifBlank { "加载志愿活动失败" })
        val list = VolunteerParser.parseActivities(env.data)
        if (keyword.isBlank() && !onlyAvailable) {
            updateCache { it.copy(activities = list) }
        }
        return list
    }

    suspend fun fetchMyActivities(keyword: String = ""): List<VolunteerActivity> {
        val env = swzxClient.get(
            CTX,
            "$API_BASE/mineActivity/queryApprovedActivityList",
            mapOf("searchParams" to keyword.trim(), "pageNum" to "1", "pageSize" to "30"),
        )
        if (!env.success) throw AppError.Server(env.httpCode, env.message.ifBlank { "加载我的志愿活动失败" })
        val list = VolunteerParser.parseActivities(env.data)
        if (keyword.isBlank()) updateCache { it.copy(myActivities = list) }
        return list
    }

    suspend fun fetchActivityRecords(keyword: String = ""): List<VolunteerRecord> {
        val env = swzxClient.get(
            CTX,
            "$API_BASE/mineVolunteerActivityRecord/queryActivityRecordList",
            mapOf("searchParams" to keyword.trim(), "pageNum" to "1", "pageSize" to "30"),
        )
        if (!env.success) throw AppError.Server(env.httpCode, env.message.ifBlank { "加载志愿记录失败" })
        val list = VolunteerParser.parseRecords(env.data)
        if (keyword.isBlank()) updateCache { it.copy(records = list) }
        return list
    }

    suspend fun fetchDurationSummary(): VolunteerDurationSummary {
        val env = swzxClient.get(CTX, "$API_BASE/mineDurationSummary/getReportCard")
        if (!env.success) throw AppError.Server(env.httpCode, env.message.ifBlank { "加载志愿时长统计失败" })
        val summary = VolunteerParser.parseSummary(env.data)
        updateCache { it.copy(summary = summary) }
        return summary
    }

    suspend fun checkRegisterStatus(hdid: String): VolunteerRegisterStatus {
        val env = swzxClient.get(CTX, "$API_BASE/mobileHome/checkRegisterStatus", mapOf("hdid" to hdid))
        if (!env.success) return VolunteerRegisterStatus()
        return VolunteerParser.parseRegisterStatus(env.data)
    }

    suspend fun loadSignupForm(hdid: String): List<VolunteerFormField> {
        val personEnv = runCatching {
            swzxClient.get(CTX, "$API_BASE/mobileHome/queryPersonalInfo")
        }.getOrNull()
        val person = (personEnv?.data as? JsonObject) ?: JsonObject(emptyMap())
        val itemsEnv = swzxClient.get(CTX, "$API_BASE/mobileHome/getMobileDetailsItemData", mapOf("hdid" to hdid))
        if (!itemsEnv.success) {
            throw AppError.Server(itemsEnv.httpCode, itemsEnv.message.ifBlank { "获取报名表单失败" })
        }
        return VolunteerParser.parseSignupFields(itemsEnv.data, person)
    }

    suspend fun submitSignup(hdid: String, answers: Map<String, String>): String {
        val body = buildJsonObject {
            put("hdid", hdid)
            put(
                "txnrList",
                buildJsonArray {
                    answers.forEach { (fieldId, value) ->
                        add(
                            buildJsonObject {
                                put("bmsxid", fieldId)
                                put("txnr", value.trim())
                            },
                        )
                    }
                },
            )
        }.toString()
        val env = swzxClient.postJson(CTX, "$API_BASE/mobileHome/activitySignUp", body)
        if (!env.success) {
            throw AppError.Server(env.httpCode, env.message.ifBlank { "活动报名未成功" })
        }
        return env.message.ifBlank { "志愿活动报名成功" }
    }

    suspend fun fetchApplyRecord(hdid: String): VolunteerApplyRecord {
        val env = swzxClient.get(CTX, "$API_BASE/mobileHome/queryApplyRecord", mapOf("hdid" to hdid))
        if (!env.success) return VolunteerApplyRecord()
        return VolunteerParser.parseApplyRecord(env.data)
    }

    private suspend fun updateCache(transform: (VolunteerCacheSnapshot) -> VolunteerCacheSnapshot) {
        val cur = cacheStore.get(CACHE_KEY, VolunteerCacheSnapshot.serializer())?.value
            ?: VolunteerCacheSnapshot()
        cacheStore.put(CACHE_KEY, AuthKind.CAS, transform(cur), VolunteerCacheSnapshot.serializer())
    }

    companion object {
        const val CACHE_KEY = "zyfwgl_volunteer_v1"
        private const val CTX = "zyfwgl"
        private const val API_BASE = "api/yl-volunteer"
    }
}

object VolunteerParser {

    fun parseActivities(data: JsonElement?): List<VolunteerActivity> {
        val records = extractArray(data) ?: return emptyList()
        val seen = linkedSetOf<String>()
        return records.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val title = obj.textOf("HDMC", "hdmc", "title")?.trim().orEmpty()
            if (title.isBlank()) return@mapNotNull null
            val id = obj.textOf("HDID", "hdid", "id").orEmpty().ifBlank { title.hashCode().toString() }
            if (!seen.add(id)) return@mapNotNull null
            VolunteerActivity(
                id = id,
                title = title,
                projectName = obj.textOf("HDXMMC", "hdxmmc").orEmpty(),
                levelName = obj.textOf("HDJBMC", "hdjbmc").orEmpty(),
                status = obj.textOf("HDZT", "hdzt").orEmpty(),
                timeText = obj.textOf("HDSJ", "hdsj").orEmpty(),
                registerWindow = obj.textOf("BMSD", "bmsd").orEmpty(),
                serviceWindow = obj.textOf("FWSD", "fwsd").orEmpty(),
                location = obj.textOf("HDDD", "hddd").orEmpty(),
                targetAudience = obj.textOf("MXBMMC", "mxbmmc", "MXBJMC", "mxbjmc").orEmpty().ifBlank { "全校" },
                content = obj.textOf("FWNR", "fwnr").orEmpty(),
                posterAttachId = obj.textOf("HBFJID", "hbfjid").orEmpty(),
            )
        }
    }

    fun parseRecords(data: JsonElement?): List<VolunteerRecord> {
        val records = extractArray(data) ?: return emptyList()
        return records.mapIndexedNotNull { idx, el ->
            val obj = el as? JsonObject ?: return@mapIndexedNotNull null
            val title = obj.textOf("HDMC", "hdmc")?.trim().orEmpty()
            if (title.isBlank()) return@mapIndexedNotNull null
            VolunteerRecord(
                id = obj.textOf("PKID", "pkid", "HDID", "hdid", "id").orEmpty().ifBlank { "${idx}_${title.hashCode()}" },
                title = title,
                projectName = obj.textOf("HDXMMC", "hdxmmc").orEmpty(),
                levelName = obj.textOf("HDJBMC", "hdjbmc").orEmpty(),
                serviceWindow = obj.textOf("FWSD", "fwsd").orEmpty(),
                content = obj.textOf("FWNR", "fwnr").orEmpty(),
                hours = obj.textOf("SBSC", "sbsc").orEmpty(),
                sourceName = obj.textOf("SJLYMC", "sjlymc").orEmpty(),
            )
        }
    }

    fun parseSummary(data: JsonElement?): VolunteerDurationSummary {
        val obj = data as? JsonObject ?: return VolunteerDurationSummary()
        val base = obj["baseDataSource"] as? JsonObject ?: JsonObject(emptyMap())
        val terms = (obj["durationDataSource"] as? JsonArray)?.mapNotNull { el ->
            val t = el as? JsonObject ?: return@mapNotNull null
            val termName = t.textOf("xnxq", "XNXQ").orEmpty()
            if (termName.isBlank()) return@mapNotNull null
            VolunteerTermProgress(
                termName = termName,
                earnedHours = (t["zsc"] as? JsonPrimitive)?.doubleOrNull
                    ?: t.textOf("zsc")?.toDoubleOrNull() ?: 0.0,
                requiredHours = (t["dbsc"] as? JsonPrimitive)?.doubleOrNull
                    ?: t.textOf("dbsc")?.toDoubleOrNull() ?: 0.0,
                status = t.textOf("dbzt", "DBZT").orEmpty().ifBlank { "未达标" },
            )
        }.orEmpty()
        val serviceItems = parseRecords(obj["serviceDataSource"])
        val awardItems = parseRecords(obj["awardDataSource"])
        return VolunteerDurationSummary(
            standardLevel = base.textOf("dbdjmc", "DBDJMC").orEmpty(),
            creditEarned = base.textOf("zxf", "ZXF").orEmpty(),
            serviceTotalHours = base.textOf("fwsc", "FWSC").orEmpty().ifBlank { "0" },
            awardTotalHours = base.textOf("jlsc", "JLSC").orEmpty().ifBlank { "0" },
            terms = terms,
            serviceItems = serviceItems,
            awardItems = awardItems,
        )
    }

    fun parseRegisterStatus(data: JsonElement?): VolunteerRegisterStatus {
        val obj = data as? JsonObject ?: return VolunteerRegisterStatus()
        return VolunteerRegisterStatus(
            canRegister = obj.boolFlag("sfkbm"),
            hasRegistered = obj.boolFlag("sfybm"),
        )
    }

    fun parseSignupFields(data: JsonElement?, person: JsonObject): List<VolunteerFormField> {
        val arr = extractArray(data) ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.textOf("pkid", "PKID", "id").orEmpty()
            val label = obj.textOf("bmsx", "BMSX").orEmpty()
            if (id.isBlank() || label.isBlank()) return@mapNotNull null
            val initial = when (label) {
                "姓名" -> person.textOf("xm").orEmpty()
                "学号" -> person.textOf("yhbh").orEmpty()
                "联系方式" -> person.textOf("lxfs").orEmpty()
                "校区" -> person.textOf("xqmc").orEmpty().ifBlank { "校本部" }
                "院系" -> person.textOf("bmmc").orEmpty()
                "年级" -> person.textOf("nj").orEmpty()
                "班级" -> person.textOf("bjmc").orEmpty()
                else -> ""
            }
            VolunteerFormField(
                id = id,
                label = label,
                fieldType = obj.textOf("sxlx", "SXLX").orEmpty().ifBlank { "1" },
                required = obj.textOf("sfbt", "SFBT") == "1",
                initialValue = initial,
            )
        }
    }

    fun parseApplyRecord(data: JsonElement?): VolunteerApplyRecord {
        val obj = data as? JsonObject ?: return VolunteerApplyRecord()
        val answers = (obj["bmsxxx"] as? JsonArray)?.mapNotNull { el ->
            val row = el as? JsonObject ?: return@mapNotNull null
            val k = row.textOf("bmsx").orEmpty()
            val v = row.textOf("txnr").orEmpty()
            if (k.isBlank()) null else k to v
        }.orEmpty()
        val steps = (obj["shjdxx"] as? JsonArray)?.mapNotNull { el ->
            val row = el as? JsonObject ?: return@mapNotNull null
            val k = row.textOf("hjmc").orEmpty()
            val v = row.textOf("jbsj").orEmpty()
            if (k.isBlank()) null else k to v
        }.orEmpty()
        return VolunteerApplyRecord(answers = answers, auditSteps = steps)
    }

    private fun extractArray(data: JsonElement?): JsonArray? = when (data) {
        is JsonArray -> data
        is JsonObject -> (data["records"] as? JsonArray)
            ?: (data["list"] as? JsonArray)
            ?: (data["rows"] as? JsonArray)
            ?: (data["data"] as? JsonArray)
        else -> null
    }

    private fun JsonObject.boolFlag(key: String): Boolean {
        val p = this[key] as? JsonPrimitive ?: return false
        p.booleanOrNull?.let { return it }
        val s = p.contentOrNull?.trim()?.lowercase().orEmpty()
        return s == "true" || s == "1"
    }
}
