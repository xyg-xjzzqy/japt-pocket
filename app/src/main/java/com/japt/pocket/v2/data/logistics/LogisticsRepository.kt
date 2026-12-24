package com.japt.pocket.v2.data.logistics

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.core.security.AccountEpochGuard
import com.japt.pocket.v2.domain.auth.AuthKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 后勤综合服务（智能报修 / 意见通 / 失物招领 / 二手市场）数据仓库与 JSON 解析器。
 */
@Singleton
class LogisticsRepository @Inject constructor(
    private val client: LogisticsClient,
    private val cacheStore: EncryptedCacheStore,
) {
    private val accountLock = Any()
    private val accountEpoch = AccountEpochGuard(UNBOUND_EPOCH, initiallyActive = false)
    private val cacheMutex = Mutex()

    fun observeCache(): Flow<CachedSnapshot<LogisticsCacheSnapshot>?> =
        cacheStore.observe(CACHE_KEY, LogisticsCacheSnapshot.serializer())

    fun currentAccountVersion(): Long = client.currentAccountVersion()

    fun resetSession() {
        synchronized(accountLock) {
            accountEpoch.reset(newEpoch = UNBOUND_EPOCH, activeNow = false)
        }
        client.resetSession()
    }

    /** 账号切换/退出时删除磁盘上的旧账号快照；与 updateCache 共用互斥锁，旧写不会在清理后落盘。 */
    suspend fun clearCache() {
        cacheMutex.withLock {
            cacheStore.clearKey(CACHE_KEY)
        }
    }

    private fun captureAccount(): AccountEpochGuard.Token<Long> {
        val version = client.currentAccountVersion()
        synchronized(accountLock) {
            val current = accountEpoch.capture()
            return if (current.active && current.epoch == version) {
                current
            } else {
                accountEpoch.reset(newEpoch = version, activeNow = true)
            }
        }
    }

    private fun ensureAccount(token: AccountEpochGuard.Token<Long>) {
        val version = token.epoch
        if (!accountEpoch.isCurrent(token) || version == null || !client.isAccountVersionCurrent(version)) {
            throw CancellationException("后勤账号已切换或退出，已丢弃旧请求结果")
        }
    }

    /** 等客户端返回后再次核验 epoch，旧账号的结果（含副作用写返回）不得进入新账号状态。 */
    private suspend fun postForAccount(
        token: AccountEpochGuard.Token<Long>,
        path: String,
        body: String = "",
    ): LogisticsClient.BxEnvelope {
        ensureAccount(token)
        try {
            val env = client.post(path, body)
            ensureAccount(token)
            return env
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ensureAccount(token)
            throw e
        }
    }

    suspend fun fetchProfile(): LogisticsMemberProfile {
        val token = captureAccount()
        val env = postForAccount(token, "/api/member/get")
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "获取后勤用户信息失败" })
        val profile = LogisticsParser.parseProfile(env.data)
        updateCache(token) { it.copy(profile = profile) }
        return profile
    }

    suspend fun fetchAttrTree(): List<LogisticsAttrNode> {
        val token = captureAccount()
        val env = postForAccount(token, "/api/attr/get")
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "加载报修地点与项目失败" })
        val tree = LogisticsParser.parseAttrTree(env.data)
        if (tree.isNotEmpty()) updateCache(token) { it.copy(attrTree = tree) }
        return tree
    }

    suspend fun fetchRepairOrders(): List<RepairOrder> {
        val token = captureAccount()
        val env = postForAccount(token, "/api/order/get")
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "获取我的报修工单失败" })
        val orders = LogisticsParser.parseRepairOrders(env.data)
        updateCache(token) { it.copy(repairOrders = orders) }
        return orders
    }

    suspend fun createRepairOrder(req: CreateRepairRequest): String {
        val token = captureAccount()
        val body = buildJsonObject {
            put("bxType", req.bxType)
            put("xiaoqu", req.schoolId)
            put("xiaoqu2", req.campusId)
            put("xiaoqu3", req.subCampusId)
            put("SchoolName", req.schoolName)
            put("CampusName", req.campusName)
            put("SubCampusName", req.subCampusName)
            put("Address", req.address)
            put("remarks", req.remarks)
            put("linkman", req.linkman)
            put("mobile", req.mobile)
            put("PhotoID", req.photoPaths.joinToString("|"))
            put("FacilityID", "")
            val first = req.items.firstOrNull()
            put("RepairsProjectID", first?.pid1.orEmpty())
            put("RepairsProjectID2", first?.pid2.orEmpty())
            put("RepairsProjectID3", first?.pid3.orEmpty())
            put("RepairsProjectName", first?.pname1.orEmpty())
            put("RepairsProjectName2", first?.pname2.orEmpty())
            put("RepairsProjectName3", first?.pname3.orEmpty())
            if (req.bxType == "3000") {
                put("netOrderType", req.netOrderType)
                put("netOperatorID", req.netOperatorId)
                put("needmodem", req.needModem)
                put("expectedtime", req.expectedTime)
            }
            put(
                "repairsitem",
                buildJsonArray {
                    req.items.forEach { item ->
                        add(
                            buildJsonObject {
                                put("pid1", item.pid1)
                                put("pid2", item.pid2)
                                put("pid3", item.pid3)
                                put("pname1", item.pname1)
                                put("pname2", item.pname2)
                                put("pname3", item.pname3)
                            },
                        )
                    }
                },
            )
        }.toString()
        val env = postForAccount(token, "/api/order/create", body)
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "提交报修工单失败" })
        return env.message.ifBlank { "报修工单已提交，维修师傅将尽快与您联系" }
    }

    suspend fun cancelRepairOrder(orderId: String): String {
        val token = captureAccount()
        val body = buildJsonObject {
            put("oid", orderId)
            put("act", "cancellations")
            put("star", 0)
        }.toString()
        val env = postForAccount(token, "/api/order/put", body)
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "撤销工单失败" })
        return env.message.ifBlank { "已成功撤销该报修工单" }
    }

    suspend fun rateRepairOrder(orderId: String, star: Int, repaired: Boolean, review: String): String {
        val token = captureAccount()
        val body = buildJsonObject {
            put("oid", orderId)
            put("act", "evaluate")
            put("star", star.coerceIn(1, 5))
            put("represult", if (repaired) "1" else "2")
            put("review", review.trim())
        }.toString()
        val env = postForAccount(token, "/api/order/put", body)
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "提交维修评价失败" })
        return env.message.ifBlank { "评价已提交，感谢反馈" }
    }

    suspend fun addOrderNote(orderId: String, msg: String, username: String): String {
        val token = captureAccount()
        val body = buildJsonObject {
            put("oid", orderId)
            put("msg", msg.trim())
            put("username", username)
        }.toString()
        val env = postForAccount(token, "/api/leavemsg/create", body)
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "工单留言失败" })
        return env.message.ifBlank { "留言已发送" }
    }

    suspend fun uploadImageBase64(dataUrl: String): String {
        val token = captureAccount()
        val body = buildJsonObject {
            put("uptype", "base64")
            put("imgdata", dataUrl)
        }.toString()
        val env = postForAccount(token, "/api/unitify/uploadfile", body)
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "上传图片失败" })
        val urlPath = (env.data as? JsonObject)?.get("urlPath")?.let { (it as? JsonPrimitive)?.contentOrNull }
            ?: throw AppError.Server(env.httpCode, "图片上传未返回地址")
        return urlPath
    }

    // ── 意见通（后勤留言板） ──────────────────────────────────────────────────

    suspend fun fetchGuestbook(typeFilter: String = ""): List<GuestbookPost> {
        val token = captureAccount()
        val body = buildJsonObject {
            put("scon", "public")
            put("type", typeFilter)
        }.toString()
        val env = postForAccount(token, "/api/guestbook/get", body)
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "加载意见通留言失败" })
        val list = LogisticsParser.parseGuestbookList(env.data)
        if (typeFilter.isBlank()) updateCache(token) { it.copy(guestbook = list) }
        return list
    }

    suspend fun fetchGuestbookDetail(gid: String): GuestbookPost? {
        val token = captureAccount()
        val body = buildJsonObject {
            put("scon", "public")
            put("gid", gid)
        }.toString()
        val env = postForAccount(token, "/api/guestbook/get", body)
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "加载留言详情失败" })
        return LogisticsParser.parseGuestbookList(env.data).firstOrNull()
    }

    suspend fun createGuestbookPost(type: String, msg: String, photoPaths: List<String> = emptyList()): String {
        val token = captureAccount()
        val body = buildJsonObject {
            put("type", type)
            put("msg", msg.trim())
            put("msg_photo", photoPaths.joinToString("|"))
        }.toString()
        val env = postForAccount(token, "/api/guestbook/create", body)
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "发布留言失败" })
        return env.message.ifBlank { "留言已提交，待管理员审核后展示" }
    }

    suspend fun replyGuestbookPost(gid: String, msg: String): String {
        val token = captureAccount()
        val body = buildJsonObject {
            put("type", "回复")
            put("msg", msg.trim())
            put("repid", gid)
        }.toString()
        val env = postForAccount(token, "/api/guestbook/create", body)
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "提交回复失败" })
        return env.message.ifBlank { "回复已提交" }
    }

    // ── 失物招领 ──────────────────────────────────────────────────────────────

    suspend fun fetchLostFound(typeId: String): List<LostFoundItem> {
        val token = captureAccount()
        val body = buildJsonObject {
            put("scon", "public")
            put("type", typeId)
        }.toString()
        val env = postForAccount(token, "/api/lost/get", body)
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "加载失物招领失败" })
        val list = LogisticsParser.parseLostFound(env.data, typeId)
        updateCache(token) { cur ->
            if (typeId == "2") cur.copy(lostFoundLost = list) else cur.copy(lostFoundFound = list)
        }
        return list
    }

    suspend fun createLostFound(
        typeId: String,
        msg: String,
        linkman: String,
        tel: String,
        address: String,
        photoPaths: List<String> = emptyList(),
    ): String {
        val token = captureAccount()
        val body = buildJsonObject {
            put("typeid", typeId)
            put("msg", msg.trim())
            put("linkman", linkman.trim())
            put("tel", tel.trim())
            put("address", address.trim())
            put("photourl", photoPaths.joinToString("|"))
        }.toString()
        val env = postForAccount(token, "/api/lost/create", body)
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "发布失物招领失败" })
        return env.message.ifBlank { "失物招领信息已发布" }
    }

    // ── 二手跳蚤市场 ──────────────────────────────────────────────────────────

    suspend fun fetchSecondHand(commType: String = ""): List<SecondHandItem> {
        val token = captureAccount()
        val body = buildJsonObject {
            put("scon", "public")
            put("comm_type", commType)
            put("sort", "asc")
        }.toString()
        val env = postForAccount(token, "/api/oldtrading/get", body)
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "加载二手市场失败" })
        val list = LogisticsParser.parseSecondHandList(env.data)
        if (commType.isBlank()) updateCache(token) { it.copy(secondHand = list) }
        return list
    }

    suspend fun fetchSecondHandComments(tradId: String): List<SecondHandComment> {
        val token = captureAccount()
        try {
            val hitBody = buildJsonObject {
                put("id", tradId)
                put("act", "counter")
            }.toString()
            // 浏览计数不是幂等写：只发送一次，失败也没有必要向用户提示或重试。
            postForAccount(token, "/api/oldtrading/put", hitBody)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            ensureAccount(token)
        }
        val body = buildJsonObject { put("tradid", tradId) }.toString()
        val env = postForAccount(token, "/api/oldtrading/leavemsg/get", body)
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "加载二手留言失败" })
        return LogisticsParser.parseSecondHandComments(env.data)
    }

    suspend fun createSecondHandComment(tradId: String, msg: String): String {
        val token = captureAccount()
        val body = buildJsonObject {
            put("msg", msg.trim())
            put("tradid", tradId)
        }.toString()
        val env = postForAccount(token, "/api/oldtrading/leavemsg/create", body)
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "发表留言失败" })
        return env.message.ifBlank { "留言已发送" }
    }

    suspend fun createSecondHandItem(req: CreateSecondHandRequest): String {
        val token = captureAccount()
        val body = buildJsonObject {
            put("comm_type", req.commType)
            put("comm_degree", req.degree)
            put("tradingway", req.tradingWay)
            put("comm_price", req.price.trim())
            put("validdays", req.validDays)
            put("comm_content", req.content.trim())
            put("linkman", req.linkman.trim())
            put("mobile", req.mobile.trim())
            put("wxqq", req.wxqq.trim())
            put("comm_photo", req.photoPaths.joinToString("|"))
            put("id", "")
        }.toString()
        val env = postForAccount(token, "/api/oldtrading/create", body)
        if (!env.isSuccess) throw AppError.Server(env.httpCode, env.message.ifBlank { "发布二手宝贝失败" })
        return env.message.ifBlank { "二手信息已提交，审核通过后将在跳蚤市场展示" }
    }

    private suspend fun updateCache(
        token: AccountEpochGuard.Token<Long>,
        transform: (LogisticsCacheSnapshot) -> LogisticsCacheSnapshot,
    ) {
        ensureAccount(token)
        cacheMutex.withLock {
            ensureAccount(token)
            val version = token.epoch ?: throw CancellationException("后勤账号已切换或退出，已丢弃旧请求结果")
            val stored = cacheStore.get(CACHE_KEY, LogisticsCacheSnapshot.serializer())?.value
            // 旧版本或上一账号的快照不能作为合并基底，否则会把旧账号的其它字段带到新账号。
            val base = stored?.takeIf { it.casVersion == version }
                ?: LogisticsCacheSnapshot(casVersion = version)
            val updated = transform(base).copy(casVersion = version)
            ensureAccount(token)
            cacheStore.put(CACHE_KEY, AuthKind.CAS, updated, LogisticsCacheSnapshot.serializer())
        }
    }

    companion object {
        // 与旧版 casSessionVersion 缓存命名空间隔离，避免升级后同值代次误命中旧账号快照。
        const val CACHE_KEY = "bx_logistics_cache_v2"
        private const val UNBOUND_EPOCH = -1L
    }
}

object LogisticsParser {

    fun parseProfile(data: JsonElement?): LogisticsMemberProfile {
        val obj = data as? JsonObject ?: return LogisticsMemberProfile()
        val amt = obj["amount"] as? JsonObject
        return LogisticsMemberProfile(
            username = obj.str("username", "name"),
            mobile = obj.str("mobile", "tel"),
            school = obj.str("school"),
            orderCount = amt?.intVal("order") ?: 0,
            guestbookCount = amt?.intVal("guest") ?: 0,
            lostCount = amt?.intVal("lost") ?: 0,
            tradingCount = amt?.intVal("trad") ?: 0,
        )
    }

    /**
     * 解析 `/api/attr/get` 多级联动树。
     * 注意 `applyrepairs.html` 实测细节：一级/二级常用小写 `attrid`/`name`，三级子节点常为 `AttrID`/`AttrName`。
     */
    fun parseAttrTree(data: JsonElement?): List<LogisticsAttrNode> {
        val arr = data as? JsonArray ?: return emptyList()
        return arr.mapNotNull { parseAttrNode(it) }
    }

    private fun parseAttrNode(el: JsonElement): LogisticsAttrNode? {
        val obj = el as? JsonObject ?: return null
        val id = obj.str("attrid", "AttrID", "id")
        val name = obj.str("name", "AttrName", "attrname")
        if (id.isBlank() && name.isBlank()) return null
        val children = (obj["children"] as? JsonArray)
            ?.mapNotNull { parseAttrNode(it) }
            .orEmpty()
        return LogisticsAttrNode(
            id = id,
            name = name.ifBlank { id },
            fatherId = obj.str("fatherid", "FatherID"),
            level = obj.intVal("attrlevel", "AttrLevel"),
            children = children,
        )
    }

    fun parseRepairOrders(data: JsonElement?): List<RepairOrder> {
        val arr = data as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id", "oid")
            if (id.isBlank()) return@mapNotNull null
            val subItems = (obj["repairsitem"] as? JsonArray)?.mapNotNull { subEl ->
                val s = subEl as? JsonObject ?: return@mapNotNull null
                RepairSubItem(
                    pid1 = s.str("pid1"),
                    pid2 = s.str("pid2"),
                    pid3 = s.str("pid3"),
                    pname1 = s.str("pname1"),
                    pname2 = s.str("pname2"),
                    pname3 = s.str("pname3"),
                )
            }.orEmpty()
            RepairOrder(
                id = id,
                status = obj.intVal("status"),
                repairsTypeId = obj.str("repairstypeid").ifBlank { "2000" },
                school = obj.str("school", "address"),
                realPrice = obj.str("realprice"),
                itemAmount = obj.intVal("repairsitemamount").takeIf { it > 0 } ?: subItems.size,
                items = subItems,
                projectId = obj.str("repairsprojectid"),
                projectName = obj.str("repairsprojectname"),
                expectedTime = obj.str("expectedtime"),
                needModem = obj.str("needmodem"),
                remarks = obj.str("remarks"),
                star = obj.intVal("star"),
                createDate = obj.str("createdate", "CreateDate", "createtime"),
            )
        }
    }

    fun parseGuestbookList(data: JsonElement?): List<GuestbookPost> {
        val arr = data as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id", "gid")
            val msg = obj.str("msg", "message")
            if (id.isBlank() && msg.isBlank()) return@mapNotNull null
            val photos = extractPhotoUrls(obj["photoitem"] ?: obj["msg_photo"])
            val replies = (obj["remsgItem"] as? JsonArray)?.mapNotNull { rEl ->
                val r = rEl as? JsonObject ?: return@mapNotNull null
                val rMsg = r.str("msg", "message")
                if (rMsg.isBlank()) return@mapNotNull null
                GuestbookReply(
                    id = r.str("id"),
                    type = r.str("type").ifBlank { "回复" },
                    msg = rMsg,
                    uname = r.str("uname", "username"),
                    timeText = r.str("lt", "createtime", "createdate"),
                    isTop = r.intVal("top") == 1,
                )
            }.orEmpty()
            GuestbookPost(
                id = id.ifBlank { msg.hashCode().toString() },
                type = obj.str("type").ifBlank { "留言" },
                msg = msg,
                uname = obj.str("uname", "username").ifBlank { "校园用户" },
                timeText = obj.str("lt", "createtime", "createdate"),
                school = obj.str("school"),
                replyCount = obj.intVal("count").takeIf { it > 0 } ?: replies.size,
                isTop = obj.intVal("top") == 1,
                photoUrls = photos,
                replies = replies,
            )
        }
    }

    fun parseLostFound(data: JsonElement?, defaultTypeId: String = "1"): List<LostFoundItem> {
        val arr = data as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val msg = obj.str("Message", "message", "msg")
            if (msg.isBlank()) return@mapNotNull null
            LostFoundItem(
                id = obj.str("ID", "id").ifBlank { "${defaultTypeId}_${msg.hashCode()}" },
                typeId = obj.str("TypeID", "typeid", "type").ifBlank { defaultTypeId },
                message = msg,
                createDate = obj.str("CreateDate", "createdate", "createtime"),
                linkman = obj.str("LinkMan", "linkman", "username"),
                tel = obj.str("Tel", "tel", "mobile"),
                address = obj.str("Address", "address", "school"),
                photoUrls = extractPhotoUrls(obj["PhotoUrl"] ?: obj["photourl"] ?: obj["photoitem"]),
            )
        }
    }

    fun parseSecondHandList(data: JsonElement?): List<SecondHandItem> {
        val arr = data as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id")
            val content = obj.str("comm_content", "content")
            if (id.isBlank() && content.isBlank()) return@mapNotNull null
            SecondHandItem(
                id = id.ifBlank { content.hashCode().toString() },
                commType = obj.str("comm_type").ifBlank { "qita" },
                degree = obj.str("comm_degree"),
                price = obj.str("comm_price"),
                tradingWay = obj.str("tradingway"),
                content = content,
                linkman = obj.str("linkman", "username").ifBlank { "同学" },
                mobile = obj.str("mobile", "tel"),
                wxqq = obj.str("wxqq"),
                school = obj.str("school"),
                createDate = obj.str("createdate", "createtime"),
                validDays = obj.str("validays", "validdays").ifBlank { "7" },
                hits = obj.intVal("hits"),
                reviewCount = obj.intVal("review"),
                photoUrls = extractPhotoUrls(obj["comm_photo"]),
            )
        }
    }

    fun parseSecondHandComments(data: JsonElement?): List<SecondHandComment> {
        val arr = data as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val message = obj.str("message", "msg")
            if (message.isBlank()) return@mapNotNull null
            SecondHandComment(
                id = obj.str("id"),
                username = obj.str("username", "uname").ifBlank { "同学" },
                message = message,
                createTime = obj.str("createtime", "createdate"),
                canDelete = obj.intVal("isdel") == 1,
            )
        }
    }

    private fun extractPhotoUrls(el: JsonElement?): List<String> = when (el) {
        is JsonArray -> el.mapNotNull { item ->
            val raw = when (item) {
                is JsonObject -> item.str("url", "urlPath")
                is JsonPrimitive -> item.contentOrNull.orEmpty()
                else -> ""
            }
            resolveBxPhotoUrl(raw).takeIf { it.isNotBlank() }
        }
        is JsonPrimitive -> el.contentOrNull.orEmpty()
            .split('|', ',')
            .map { resolveBxPhotoUrl(it) }
            .filter { it.isNotBlank() }
        else -> emptyList()
    }

    private fun JsonObject.str(vararg keys: String): String {
        for (k in keys) {
            val v = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!v.isNullOrEmpty() && !v.equals("null", ignoreCase = true)) return v
        }
        return ""
    }

    private fun JsonObject.intVal(vararg keys: String): Int {
        for (k in keys) {
            val p = this[k] as? JsonPrimitive ?: continue
            p.intOrNull?.let { return it }
            p.contentOrNull?.trim()?.toIntOrNull()?.let { return it }
        }
        return 0
    }
}
