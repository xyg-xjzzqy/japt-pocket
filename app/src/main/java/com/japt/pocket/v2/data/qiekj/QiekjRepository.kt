package com.japt.pocket.v2.data.qiekj

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.WebHttp
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 胖乖生活纯原生云端仓库（userapi.qiekj.com，无需蓝牙权限，零 WebView）：
 * - 短信验证码登录 + 导入/复制 Token；
 * - 饮水机 / 淋浴 / 洗衣机 / 吹风机扫码收藏、套餐详情与一键启停（余额/小票自动扣款）；
 * - 余额、小票、云端订单列表与每日一键签到领积分。
 */
@Singleton
class QiekjRepository @Inject constructor(
    @WebHttp private val http: OkHttpClient,
    private val tokenStore: TokenStore,
    private val cacheStore: EncryptedCacheStore,
) {
    private val _loggedIn = MutableStateFlow(!currentToken().isNullOrBlank())
    val loggedIn: StateFlow<Boolean> = _loggedIn.asStateFlow()

    fun observeSnapshot(): Flow<QiekjCachedSnapshot> =
        cacheStore.observe(CACHE_KEY, QiekjCachedSnapshot.serializer()).map { it?.value ?: QiekjCachedSnapshot() }

    fun currentToken(): String? = tokenStore.getSecret(SEC_TOKEN)?.takeIf { it.isNotBlank() }

    fun saveToken(rawToken: String) {
        val clean = rawToken.trim()
        tokenStore.putSecret(SEC_TOKEN, clean.ifBlank { null })
        _loggedIn.value = clean.isNotBlank()
    }

    fun logout() {
        tokenStore.putSecret(SEC_TOKEN, null)
        _loggedIn.value = false
    }

    suspend fun sendSmsCode(phone: String) = withContext(Dispatchers.IO) {
        val clean = phone.trim()
        require(clean.length == 11) { "请输入 11 位手机号" }
        val res = postForm(
            path = "/common/sms/sendCode",
            fields = mapOf("phone" to clean, "template" to "reg"),
            token = "",
        )
        ensureOk(res, "验证码发送失败")
    }

    suspend fun loginWithSms(phone: String, code: String): String = withContext(Dispatchers.IO) {
        val res = postForm(
            path = "/user/reg",
            fields = mapOf(
                "channel" to QiekjSigner.CHANNEL,
                "phone" to phone.trim(),
                "verify" to code.trim(),
            ),
            token = "",
        )
        ensureOk(res, "胖乖登录失败")
        val dataObj = res["data"] as? JsonObject
        val tk = dataObj?.str("token") ?: (res["data"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (tk.isBlank()) throw AppError.Parse("登录成功但未返回有效 Token")
        saveToken(tk)
        tk
    }

    suspend fun refreshDashboard(): QiekjCachedSnapshot = withContext(Dispatchers.IO) {
        val tk = requireToken()
        val infoObj = runCatching { postForm("/user/info", mapOf("token" to tk), tk) }.getOrNull()
        val infoData = infoObj?.get("data") as? JsonObject

        val balObj = runCatching { postForm("/user/balance", mapOf("shopId" to "", "token" to tk), tk) }.getOrNull()
        val balData = balObj?.get("data") as? JsonObject

        val signObj = runCatching { postForm("/signin/todaySignIn", mapOf("token" to tk), tk) }.getOrNull()
        val signedToday = (signObj?.get("data") as? JsonObject)?.bool("isSignIn") == true

        val latestDevices = runCatching {
            val devObj = postForm("/goods/latestUsed", mapOf("categoryCode" to "", "token" to tk), tk)
            parseDeviceList(devObj["data"])
        }.getOrDefault(emptyList())

        val orders = runCatching {
            val ordObj = postForm(
                "/order/list",
                mapOf("page" to "1", "pageSize" to "20", "displayTag" to "0", "token" to tk),
                tk,
            )
            parseOrders(ordObj["data"])
        }.getOrDefault(emptyList())

        val old = cacheStore.get(CACHE_KEY, QiekjCachedSnapshot.serializer())?.value ?: QiekjCachedSnapshot()
        val mergedDevices = mergeDevices(old.devices, latestDevices)

        val account = QiekjAccountInfo(
            userName = infoData?.str("userName") ?: infoData?.str("realName") ?: old.account.userName,
            phone = infoData?.str("phone") ?: old.account.phone,
            campusName = infoData?.str("campusName") ?: old.account.campusName,
            balanceYuan = balData?.str("balance") ?: infoData?.str("balance") ?: old.account.balanceYuan,
            tokenCoin = balData?.str("tokenCoin") ?: old.account.tokenCoin,
            integral = balData?.str("integral") ?: old.account.integral,
            signedInToday = signedToday,
        )
        val snap = QiekjCachedSnapshot(
            account = account,
            devices = mergedDevices,
            orders = orders.ifEmpty { old.orders },
        )
        cacheStore.put(CACHE_KEY, null, snap, QiekjCachedSnapshot.serializer())
        snap
    }

    /** 每日一键签到领胖乖积分。 */
    suspend fun doDailySignIn(): String = withContext(Dispatchers.IO) {
        val tk = requireToken()
        val actId = runCatching {
            val acts = postForm("/signin/signInAcList", mapOf("token" to tk), tk)
            val arr = (acts["data"] as? JsonArray)
                ?: (acts["data"] as? JsonObject)?.get("list") as? JsonArray
            (arr?.firstOrNull() as? JsonObject)?.let { it.str("activityId") ?: it.str("id") }
        }.getOrNull().orEmpty().ifBlank { "600001" }

        val res = postForm("/signin/doUserSignIn", mapOf("activityId" to actId, "token" to tk), tk)
        ensureOk(res, "今日签到未成功")
        val d = res["data"] as? JsonObject
        val total = d?.str("totalIntegral")
        val days = d?.str("totalDays")
        val snap = cacheStore.get(CACHE_KEY, QiekjCachedSnapshot.serializer())?.value ?: QiekjCachedSnapshot()
        cacheStore.put(
            CACHE_KEY,
            null,
            snap.copy(account = snap.account.copy(signedInToday = true, integral = total ?: snap.account.integral)),
            QiekjCachedSnapshot.serializer(),
        )
        buildString {
            append("签到成功")
            if (!days.isNullOrBlank()) append(" · 累计 $days 天")
            if (!total.isNullOrBlank()) append(" · 当前积分 $total")
        }
    }

    /** 扫码或手输 SN 识别胖乖设备并加入本地常用列表。 */
    suspend fun scanAndAddDevice(rawInput: String): QiekjDevice = withContext(Dispatchers.IO) {
        val parsed = QiekjSigner.parseScanInput(rawInput)
        if (parsed.loginToken != null) {
            saveToken(parsed.loginToken)
            throw AppError.Parse("已导入登录 Token，正在同步账号信息")
        }
        if (!parsed.isValidDevice) {
            throw AppError.Parse("无法识别胖乖设备二维码或 SN，请核对后重试")
        }
        val tk = requireToken()
        val res = postForm(
            path = "/goods/scan/v2",
            fields = mapOf(
                "NQT" to parsed.nqt,
                "SN" to parsed.sn,
                "IMEI" to parsed.imei,
                "token" to tk,
            ),
            token = tk,
        )
        ensureOk(res, "识别设备失败")
        val dataObj = res["data"] as? JsonObject ?: throw AppError.Parse("未查到对应胖乖设备")
        val dev = parseSingleDevice(dataObj)?.copy(favorite = true)
            ?: throw AppError.Parse("设备数据缺少 goodsId")
        val old = cacheStore.get(CACHE_KEY, QiekjCachedSnapshot.serializer())?.value ?: QiekjCachedSnapshot()
        val next = old.copy(devices = mergeDevices(listOf(dev), old.devices))
        cacheStore.put(CACHE_KEY, null, next, QiekjCachedSnapshot.serializer())
        dev
    }

    suspend fun removeDevice(goodsId: String) {
        val old = cacheStore.get(CACHE_KEY, QiekjCachedSnapshot.serializer())?.value ?: return
        val next = old.copy(devices = old.devices.filterNot { it.goodsId == goodsId })
        cacheStore.put(CACHE_KEY, null, next, QiekjCachedSnapshot.serializer())
    }

    /** 读取设备最新详情（IMEI、可用状态）与可选套餐 SKU。 */
    suspend fun inspectDevice(device: QiekjDevice): Pair<QiekjDevice, List<QiekjSkuOption>> = withContext(Dispatchers.IO) {
        val tk = requireToken()
        val detRes = postForm("/goods/normal/details", mapOf("goodsId" to device.goodsId, "token" to tk), tk)
        ensureOk(detRes, "读取设备详情失败")
        val det = detRes["data"] as? JsonObject
        val enriched = device.copy(
            goodsName = det?.str("name")?.ifBlank { device.goodsName } ?: device.goodsName,
            categoryCode = det?.str("categoryCode")?.ifBlank { device.categoryCode } ?: device.categoryCode,
            imei = det?.str("imei")?.ifBlank { device.imei } ?: device.imei,
            orgId = det?.str("orgId")?.ifBlank { device.orgId } ?: device.orgId,
            shopId = det?.str("shopId")?.ifBlank { device.shopId } ?: device.shopId,
        )
        val skuRes = runCatching { postForm("/goods/normal/skus", mapOf("goodsId" to device.goodsId, "token" to tk), tk) }.getOrNull()
        val skus = parseSkus(skuRes?.get("data"))
        enriched to skus
    }

    /** 启动胖乖饮水机或淋浴器（后付解锁模式）。 */
    suspend fun startWaterOrShower(device: QiekjDevice, sku: QiekjSkuOption): QiekjActiveRun = withContext(Dispatchers.IO) {
        val tk = requireToken()
        val isShower = device.category == QiekjCategory.SHOWER
        val path = if (isShower) "/goods/shower/unlock" else "/goods/water/unlock"
        val fields = if (isShower) {
            mapOf(
                "skuId" to sku.skuId,
                "promotions" to "[]",
                "payType" to "51",
                "forbiddenPromotionTypes" to "",
                "token" to tk,
            )
        } else {
            mapOf(
                "skuId" to sku.skuId,
                "forbiddenPromotionTypes" to "",
                "token" to tk,
            )
        }
        val res = postForm(
            path = path,
            fields = fields,
            token = tk,
            riskMeta = RiskMeta(device.categoryCode.ifBlank { if (isShower) "08" else "04" }, device.imei),
        )
        ensureOk(res, if (isShower) "启动淋浴失败" else "解锁饮水机失败")
        val orderNo = (res["data"] as? JsonObject)?.let { it.str("orderNo") ?: it.str("orderId") }.orEmpty()
        QiekjActiveRun(device = device, skuId = sku.skuId, orderNo = orderNo)
    }

    /** 结束饮水机或淋浴器出水。 */
    suspend fun stopWaterOrShower(run: QiekjActiveRun) = withContext(Dispatchers.IO) {
        val tk = requireToken()
        if (run.device.category == QiekjCategory.SHOWER) {
            val res = postForm(
                path = "/shower/goods/remoteEnd",
                fields = mapOf("goodsId" to run.device.goodsId, "orderNo" to run.orderNo, "token" to tk),
                token = tk,
            )
            ensureOk(res, "远程结束淋浴失败")
        } else {
            val res = postForm(
                path = "/goods/endWater",
                fields = mapOf("goodsId" to run.device.goodsId, "token" to tk),
                token = tk,
                riskMeta = RiskMeta(run.device.categoryCode.ifBlank { "04" }, run.device.imei),
            )
            ensureOk(res, "结束饮水失败")
        }
    }

    data class PrepayOutcome(
        val orderNo: String,
        val paidAndStarted: Boolean,
    )

    /** 启动预付费设备（洗衣机 / 吹风机 / 烘干机 / 洗鞋机）：下单 → 小票/余额自动支付 → 确认启动；余额不足时返回待支付订单号供支付宝小程序直付。 */
    suspend fun startPrepayDevice(device: QiekjDevice, sku: QiekjSkuOption): PrepayOutcome = withContext(Dispatchers.IO) {
        val tk = requireToken()
        val itemsJson = buildJsonArray {
            add(
                buildJsonObject {
                    put("goodsId", device.goodsId)
                    put("skuId", sku.skuId)
                    put("quantity", 1)
                },
            )
        }.toString()

        val createRes = postForm(
            path = "/trade/create",
            fields = mapOf("items" to itemsJson, "promotions" to "[]", "token" to tk),
            token = tk,
            riskMeta = RiskMeta(device.categoryCode.ifBlank { "00" }, device.imei),
        )
        ensureOk(createRes, "创建设备订单失败")
        val cData = createRes["data"] as? JsonObject
        val orderNo = cData?.str("tradeNo") ?: cData?.str("orderId").orEmpty()
        if (orderNo.isBlank()) throw AppError.Parse("下单成功但未返回订单号")

        // 自动尝试小票 / 余额免密支付（payType: 51, 62, 2, 3, 0）
        var paid = false
        for (payType in listOf("51", "62", "2", "3", "0")) {
            val pre = runCatching {
                postForm(
                    "/pay/unify/prePay",
                    mapOf(
                        "orderNo" to orderNo,
                        "payType" to payType,
                        "againFlag" to "false",
                        "outVoucherId" to "",
                        "thirdChannel" to "",
                        "channelDiscountToken" to "",
                        "token" to tk,
                    ),
                    tk,
                )
            }.getOrNull()
            if (isEnvelopeOk(pre)) {
                val payRes = runCatching {
                    postForm("/pay/unify/pay", mapOf("orderNo" to orderNo, "payType" to payType, "token" to tk), tk)
                }.getOrNull()
                if (isEnvelopeOk(payRes)) {
                    paid = true
                    break
                }
            }
            val direct = runCatching {
                postForm("/pay/withBalance", mapOf("orderNo" to orderNo, "payType" to payType, "token" to tk), tk)
            }.getOrNull()
            if (isEnvelopeOk(direct)) {
                paid = true
                break
            }
        }
        if (!paid) {
            return@withContext PrepayOutcome(orderNo = orderNo, paidAndStarted = false)
        }

        delay(600L)
        val started = runCatching {
            val st = postForm("/machine/device_is_start", mapOf("orderNo" to orderNo, "token" to tk), tk)
            val sd = st["data"] as? JsonObject
            sd?.bool("isStart") == true || sd?.bool("start") == true || (sd?.int("status") ?: 0) == 1
        }.getOrDefault(false)
        if (!started) {
            runCatching { postForm("/trade/order/start", mapOf("orderNo" to orderNo, "token" to tk), tk) }
        }
        PrepayOutcome(orderNo = orderNo, paidAndStarted = true)
    }

    private data class RiskMeta(
        val categoryCode: String,
        val imei: String,
        val lat: String = "0",
        val lng: String = "0",
    )

    private fun postForm(
        path: String,
        fields: Map<String, String>,
        token: String,
        riskMeta: RiskMeta? = null,
    ): JsonObject {
        val ts = System.currentTimeMillis().toString()
        val normPath = if (path.startsWith("/")) path else "/$path"
        val sign = QiekjSigner.signRequest(normPath, ts, token)
        val body = FormBody.Builder().apply {
            fields.forEach { (k, v) -> add(k, v) }
        }.build()

        val reqBuilder = Request.Builder()
            .url("${QiekjSigner.BASE_URL}$normPath")
            .header("User-Agent", QiekjSigner.USER_AGENT)
            .header("channel", QiekjSigner.CHANNEL)
            .header("Version", QiekjSigner.VERSION)
            .header("phoneBrand", QiekjSigner.PHONE_BRAND)
            .header("deviceId", QiekjSigner.DEVICE_ID)
            .header("timestamp", ts)
            .header("sign", sign)
            .apply {
                if (token.isNotBlank()) header("Authorization", token)
                if (riskMeta != null) {
                    header("categoryCode", riskMeta.categoryCode)
                    header("imei", riskMeta.imei)
                    header("lat", riskMeta.lat)
                    header("lng", riskMeta.lng)
                    header("orderRiskTimestamp", ts)
                    header(
                        "orderRiskSign",
                        QiekjSigner.signOrderRisk(
                            categoryCode = riskMeta.categoryCode,
                            imei = riskMeta.imei,
                            lat = riskMeta.lat,
                            lng = riskMeta.lng,
                            timestamp = ts,
                            token = token,
                        ),
                    )
                }
            }
            .post(body)

        val raw = try {
            http.newCall(reqBuilder.build()).execute().use { r ->
                val txt = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw AppError.Server(r.code, "胖乖服务返回 HTTP ${r.code}")
                txt
            }
        } catch (e: IOException) {
            throw AppError.Network("无法连接胖乖服务：${e.message ?: e.javaClass.simpleName}", e)
        }
        return runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: throw AppError.Parse("胖乖接口返回非 JSON 响应")
    }

    private fun isEnvelopeOk(obj: JsonObject?): Boolean {
        if (obj == null) return false
        val code = obj.int("code")
        return code == 0 || code == 200
    }

    private fun ensureOk(obj: JsonObject, fallback: String) {
        if (isEnvelopeOk(obj)) return
        val msg = obj.str("msg") ?: obj.str("message") ?: fallback
        throw AppError.Parse(msg)
    }

    private fun requireToken(): String =
        currentToken() ?: throw AppError.Parse("请先登录胖乖账号或导入 Token")

    companion object {
        private const val SEC_TOKEN = "qiekj_token"
        private const val CACHE_KEY = "qiekj_dashboard_v1"
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        private fun mergeDevices(primary: List<QiekjDevice>, secondary: List<QiekjDevice>): List<QiekjDevice> {
            val map = LinkedHashMap<String, QiekjDevice>()
            primary.forEach { map[it.goodsId] = it }
            secondary.forEach { d ->
                val existing = map[d.goodsId]
                if (existing == null) map[d.goodsId] = d
                else map[d.goodsId] = existing.copy(
                    workStatus = d.workStatus,
                    favorite = existing.favorite || d.favorite,
                )
            }
            return map.values.toList()
        }

        internal fun parseDeviceList(el: JsonElement?): List<QiekjDevice> {
            val arr = when (el) {
                is JsonArray -> el
                is JsonObject -> (el["list"] as? JsonArray) ?: (el["records"] as? JsonArray) ?: (el["items"] as? JsonArray)
                else -> null
            } ?: return emptyList()
            return arr.mapNotNull { (it as? JsonObject)?.let(::parseSingleDevice) }
        }

        internal fun parseSingleDevice(o: JsonObject): QiekjDevice? {
            val id = o.str("goodsId") ?: o.str("id") ?: return null
            val name = o.str("goodsName") ?: o.str("name") ?: "胖乖设备 $id"
            val loc = listOfNotNull(o.str("parentPointName"), o.str("childPointName"), o.str("orgName"))
                .distinct()
                .joinToString(" · ")
            return QiekjDevice(
                goodsId = id,
                goodsName = name,
                categoryCode = o.str("categoryCode").orEmpty(),
                sn = o.str("sn").orEmpty(),
                imei = o.str("imei").orEmpty(),
                orgId = o.str("orgId").orEmpty(),
                shopId = o.str("shopId").orEmpty(),
                locationLabel = loc,
                workStatus = o.int("workStatus") ?: 0,
            )
        }

        internal fun parseSkus(el: JsonElement?): List<QiekjSkuOption> {
            val arr = when (el) {
                is JsonArray -> el
                is JsonObject -> (el["skus"] as? JsonArray) ?: (el["list"] as? JsonArray) ?: (el["items"] as? JsonArray)
                else -> null
            } ?: return emptyList()
            return arr.mapNotNull { item ->
                val o = item as? JsonObject ?: return@mapNotNull null
                val skuId = o.str("skuId") ?: o.str("id") ?: return@mapNotNull null
                val name = o.str("name") ?: o.str("skuName") ?: o.str("desc") ?: "标准模式"
                val price = o.str("price") ?: o.str("salePrice") ?: o.str("markPrice") ?: "0.00"
                val dur = o.str("time") ?: o.str("realTime") ?: ""
                QiekjSkuOption(skuId = skuId, name = name, priceYuan = price, durationLabel = dur)
            }
        }

        internal fun parseOrders(el: JsonElement?): List<QiekjOrderItem> {
            val arr = when (el) {
                is JsonArray -> el
                is JsonObject -> (el["list"] as? JsonArray) ?: (el["records"] as? JsonArray) ?: (el["items"] as? JsonArray)
                else -> null
            } ?: return emptyList()
            return arr.mapNotNull { item ->
                val o = item as? JsonObject ?: return@mapNotNull null
                val id = o.str("id") ?: o.str("orderNo") ?: return@mapNotNull null
                QiekjOrderItem(
                    id = id,
                    orderNo = o.str("orderNo") ?: id,
                    machineName = o.str("machineName") ?: "胖乖设备",
                    functionName = o.str("machineFunctionName").orEmpty(),
                    payPrice = o.str("payPrice") ?: o.str("markPrice") ?: "0.00",
                    createTime = o.str("createTime") ?: o.str("payTime").orEmpty(),
                    shopName = o.str("shopName").orEmpty(),
                    orderStatus = o.int("orderStatus") ?: 0,
                )
            }
        }

        private fun JsonObject.str(k: String): String? =
            (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

        private fun JsonObject.int(k: String): Int? =
            (this[k] as? JsonPrimitive)?.intOrNull ?: str(k)?.toIntOrNull()

        private fun JsonObject.bool(k: String): Boolean? =
            (this[k] as? JsonPrimitive)?.booleanOrNull
    }
}
