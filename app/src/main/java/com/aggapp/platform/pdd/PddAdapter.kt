package com.aggapp.platform.pdd

import com.aggapp.core.model.CodeType
import com.aggapp.core.model.Credential
import com.aggapp.core.model.ExpressDetail
import com.aggapp.core.model.ExpressItem
import com.aggapp.core.model.ExpressStatus
import com.aggapp.core.model.IdentityCode
import com.aggapp.core.model.Platform
import com.aggapp.core.model.PlatformError
import com.aggapp.core.model.PickupCode
import com.aggapp.core.model.TrackPoint
import com.aggapp.platform.api.AppLog
import com.aggapp.platform.api.CapturedRequest
import com.aggapp.platform.api.LoginMode
import com.aggapp.platform.api.PlatformAdapter
import com.aggapp.core.model.BatchExpressListSource
import com.aggapp.core.model.ExpressListBatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 拼多多（多多驿站）适配器。
 *
 * 登录链路（2026-09-29 全链 Node 直调实测，彻底去 YYB）：PHONE_CODE 协议短信登录——
 * 发码 POST /proxy/api/api/sigerus/mobile/code/request → 登录 POST /proxy/api/api/sigerus/login_mobile
 * （body 带 anti_content，App 隐藏 WebView 生成）→ 响应 access_token（有效期约 1 年，
 * 与微信 OAuth 链路同一套 token，station/package 实测 200）。无滑块、Cookie 非必需。
 * YYB 微信 code 兑换链路（pdd.md §1/§4）保留为兜底（remoteLogin/exchangeLoginCookie 不删）。
 *
 * 业务链路不变：accesstoken 头 + anti-content 头（App 隐藏 WebView 生成）+
 * POST proxy/api/api/express_trackbox/station/package。
 *
 * 身份码链路（暂不接）：POST proxy/api/.../generate_identification_code 除 accesstoken 外还需
 * anti-content 头（~330 字符，jsdom 生成，pdd.md §3）——fetchIdentityCode 保持 Mock。
 */
@Singleton
class PddAdapter private constructor(
    private val antiContentProvider: suspend () -> String,
    baseHttp: OkHttpClient?,
    private val pageDelayMs: Long,
    private val sourceDelayMs: Long,
) : PlatformAdapter, BatchExpressListSource {

    @Inject
    constructor(antiContent: PddAntiContent) :
        this({ antiContent.generate() }, null, PAGE_DELAY_MS, SOURCE_DELAY_MS)

    /** JVM 测试入口：隔离隐藏 WebView 与真实网络，不改变 Hilt 使用的构造路径。 */
    internal constructor(
        http: OkHttpClient,
        antiContentProvider: suspend () -> String,
        pageDelayMs: Long = PAGE_DELAY_MS,
        sourceDelayMs: Long = SOURCE_DELAY_MS,
    ) : this(antiContentProvider, http, pageDelayMs, sourceDelayMs)

    override val platform = Platform.PDD

    /** 主链路已改为 PddQrClient 扫码登录（不踢 App 下线）；WEBVIEW 保留供二次验证官方页兜底检测 */
    override val loginMode = LoginMode.WEBVIEW

    /** 登录兑换需拦截 302 自取 Set-Cookie，故关闭自动重定向 */
    private val http: OkHttpClient by lazy {
        baseHttp ?: com.aggapp.platform.api.AggHttpPool.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .addInterceptor(com.aggapp.platform.api.NetDebug.interceptor)
            .build()
    }

    /**
     * code 兑换登录态（契约外公开方法，便于联调复用）：
     * GET /weixin/login?redirect_url=%2Fweixin%2Fpackage&code=<code>&state=false，
     * 请求头微信 UA + Referer open.weixin.qq.com（pdd.md §4.1/§4.2.4）。
     * 成功标志 = 302/200 响应的 Set-Cookie 含 accesstoken；
     * 失败（110000 = code 已被消费/上游异常，无 Set-Cookie）→ ParseFailed 带响应摘录。
     */
    suspend fun exchangeLoginCookie(code: String): Credential {
        val url = LOGIN_URL.toHttpUrl().newBuilder()
            .addQueryParameter("redirect_url", "/weixin/package") // 必须原样携带（§4.2.4）
            .addQueryParameter("code", code)
            .addQueryParameter("state", "false")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", WX_UA)
            .header("Referer", "https://open.weixin.qq.com/")
            .get()
            .build()
        val snapshot = try {
            withContext(Dispatchers.IO) {
                http.newCall(request).execute().use { resp ->
                    RespSnapshot(
                        setCookies = resp.headers("Set-Cookie"),
                        httpCode = resp.code,
                        location = resp.header("Location"),
                        body = resp.body?.string().orEmpty(),
                    )
                }
            }
        } catch (e: IOException) {
            throw PlatformError.NetworkError(platform, e)
        }
        val cookies = snapshot.setCookies.mapNotNull(::parseCookiePair).toMap()
        val accessToken = cookies["accesstoken"]
        if (accessToken.isNullOrBlank()) {
            throw PlatformError.ParseFailed(
                platform,
                "weixin/login 兑换失败：http=${snapshot.httpCode} location=${snapshot.location} " +
                    "cookieKeys=${cookies.keys} body=${snapshot.body.take(200)}",
            )
        }
        val extra = buildMap {
            cookies["pdd_uin"]?.let { put("pdd_uin", it) }
            cookies["pdd_user_id"]?.let { put("pdd_user_id", it) }
        }
        return Credential(platform, accessToken, extra, System.currentTimeMillis())
    }

    /**
     * 短信发码（2026-09-29 Node 直调实测 200 {"mobile_des":"132****7330"}）：
     * POST /proxy/api/api/sigerus/mobile/code/request?pdduid=0，
     * body {mobile, anti_content, add_cookie, support_enhance_type:6, login_app_id:155,
     * country_id:1, tel_code:86}；anti_content 为 App 隐藏 WebView 生成的 330 字符串
     * （服务端只验形态不验新鲜度，Node 复用旧值实测通过）。无滑块。
     * 业务错误走 HTTP 403 + error_code（如 40012 发码过频），Cookie 非必需（裸调实测）。
     */
    override suspend fun sendSmsCode(phone: String) {
        postLogin("/api/sigerus/mobile/code/request", phone, null)
    }

    /**
     * 短信登录（Node 直调实测 200）：POST /proxy/api/api/sigerus/login_mobile?pdduid=0，
     * 响应 JSON {uid, uin, access_token, acid, mobile_id, mobile_des}，
     * token 同时经 Set-Cookie 下发 PDDAccessToken（同一套，业务接口 accesstoken 头直用）。
     */
    override suspend fun loginWithSmsCode(phone: String, smsCode: String): Credential {
        val env = postLogin("/api/sigerus/login_mobile", phone, smsCode)
        val token = env.str("access_token")
            ?: throw PlatformError.ParseFailed(platform, "登录响应缺 access_token：$env")
        val extra = buildMap {
            env.str("uid")?.let { put("pdd_user_id", it) }
            env.str("uin")?.let { put("pdd_uin", it) }
        }
        return Credential(platform, token, extra, System.currentTimeMillis())
    }

    /**
     * 登录类请求（区别于 postApi：错误以 HTTP 403 + {error_code,error_msg} 返回，
     * 不能按非 2xx 直接抛 NetworkError）。anti_content 双份上送：请求头 anti-content +
     * body.anti_content（Node 实测均可过，双份与浏览器行为一致）。
     */
    private suspend fun postLogin(api: String, phone: String, code: String?): JsonObject = requestGate.withLock {
        val ac = generateAntiContent()
        val body = JsonObject(
            buildMap {
                put("mobile", JsonPrimitive(phone))
                code?.let { put("code", JsonPrimitive(it)) }
                put("anti_content", JsonPrimitive(ac))
                put("add_cookie", JsonPrimitive(true))
                put("support_enhance_type", JsonPrimitive(6))
                put("login_app_id", JsonPrimitive(155))
                put("country_id", JsonPrimitive(1))
                put("tel_code", JsonPrimitive(86))
            },
        )
        val request = Request.Builder()
            .url("$PROXY_BASE$api?pdduid=0")
            .header("anti-content", ac)
            .header("Referer", "https://mobile.yangkeduo.com/login.html")
            .post(body.toString().toRequestBody("application/json;charset=UTF-8".toMediaType()))
            .build()
        val text = try {
            withContext(Dispatchers.IO) {
                http.newCall(request).execute().use { resp ->
                    resp.body?.string().orEmpty()
                }
            }
        } catch (e: IOException) {
            throw PlatformError.NetworkError(platform, e)
        }
        val env = parseJsonObject(text)
            ?: throw PlatformError.ParseFailed(platform, "响应非 JSON：${text.take(120)}")
        val errCode = env.str("error_code")
        if (errCode != null && errCode != "0") {
            throw PlatformError.ParseFailed(platform, "${env.str("error_msg")} ($errCode)")
        }
        env
    }

    /** WEBVIEW 短信登录页（手机号+验证码，桌面/移动 UA 均可） */
    override fun loginUrl(): String = "https://mobile.yangkeduo.com/login.html"

    /**
     * WebView 登录成功检测：Cookie 出现 PDDAccessToken 即成功（HttpOnly，
     * android.webkit.CookieManager.getCookie 可读）。token 形态与微信链路一致。
     */
    override fun detectLoginSuccess(req: CapturedRequest, cookies: Map<String, String>): Credential? {
        val token = cookies["PDDAccessToken"]?.takeIf { it.isNotBlank() } ?: return null
        val extra = buildMap {
            cookies["pdd_user_id"]?.let { put("pdd_user_id", it) }
            cookies["pdd_user_uin"]?.let { put("pdd_uin", it) }
        }
        return Credential(platform, token, extra, System.currentTimeMillis())
    }

    override suspend fun checkAlive(cred: Credential): Boolean {
        // 业务接口探测（pdd.md §0）：仅 error_code 40001 / NeedRelogin 为确定失效；
        // 网络波动或 54001 限频原样外抛，避免把临时故障误判为掉登录。
        return try {
            postApi(cred, API_STATION_PACKAGE, "{}").str("error_code") != "40001"
        } catch (e: CancellationException) {
            throw e
        } catch (_: PlatformError.NeedRelogin) {
            false
        }
    }

    /** 身份码（pdd.md §2 已实测）：entry_source:"WX" → wx 前缀码（expire ~587s），每次调用生成新码 */
    override suspend fun fetchIdentityCode(cred: Credential): IdentityCode {
        val env = postApi(cred, API_IDENTIFICATION_CODE, """{"entry_source":"WX"}""")
        val result = env.obj("result")
        val code = result?.str("identification_code")
            ?: throw PlatformError.ParseFailed(platform, "身份码响应缺 identification_code：$env")
        val nowMs = System.currentTimeMillis()
        return IdentityCode(
            platform = platform,
            type = CodeType.BARCODE,
            content = code,
            expireAt = normalizeIdentityExpiry(result.optLong("expire_mills"), nowMs),
        )
    }

    /**
     * 快递列表 = 双源合并（2026-09-29 用户实测：两源各有对方缺的取件码，必须都拉）：
     * ① 快递助手 express_trackbox/list（手机号聚合全驿站，带 goods_name/status_type/pick_code）
     *    POST {offset,count:20,channel:"express",entry_source:"assistant_search",status_type:0,query_type:0}
     * ② 多多驿站 station/package（combine_list 在架 + package_out_list 已取出）
     * 按 trackingNumber 去重，重复单字段互补；package_out_list 的已取实况优先级最高，
     * 不能被快递助手或 combine_list 的待取状态覆盖。
     *
     * 单页接口保留给 [PlatformAdapter] 直接调用；仓储通过 [fetchExpressListBatch] 获取
     * 内部多页合并后的完整批次和截断元数据，不再把第 1 页当成整个账号的全部包裹。
     */
    override suspend fun fetchExpressList(cred: Credential, page: Int): List<ExpressItem> {
        if (page != 1) return emptyList()
        return fetchExpressListBatch(cred).items
    }

    override suspend fun fetchExpressListBatch(cred: Credential): ExpressListBatch {
        val out = mutableListOf<ExpressItem>()
        val indexByTrackingNo = HashMap<String, Int>()
        var offset = 0
        var pagesFetched = 0
        var truncated = false
        // ① 快递助手（全驿站聚合）。认证、限流、网络与取消直接向上抛，绝不伪装成“空列表”或残缺成功。
        while (true) {
            if (pagesFetched >= MAX_LIST_PAGES) {
                truncated = true
                break
            }
            if (pagesFetched > 0) delay(pageDelayMs) // 54001 查询频率太快：翻页间隔 2s
            val env = postApi(
                cred,
                API_ASSISTANT_LIST,
                """{"offset":$offset,"count":$PAGE_SIZE,"channel":"express","entry_source":"assistant_search","status_type":0,"query_type":0}""",
            )
            pagesFetched++
            val list = env.obj("result")?.arr("track_info_list").orEmpty()
            var addedNew = false
            for (el in list) {
                val t = el as? JsonObject ?: continue
                // 待发货(100)单 tracking_number 为空串，跳过（无物流轨迹）
                val trackingNo = t.str("tracking_number")?.takeIf { it.isNotBlank() } ?: continue
                if (indexByTrackingNo.containsKey(trackingNo)) continue
                addedNew = true
                val status = when (t.optLong("status_type")) {
                    200L -> ExpressStatus.IN_TRANSIT // 运输中
                    400L -> ExpressStatus.WAIT_PICKUP
                    500L -> ExpressStatus.PICKED
                    else -> ExpressStatus.UNKNOWN
                }
                indexByTrackingNo[trackingNo] = out.size
                out += ExpressItem(
                    id = trackingNo,
                    platform = Platform.PDD,
                    station = t.str("track_desc").extractStation() ?: t.str("status_type_desc") ?: "拼多多快递",
                    stationAddress = null,
                    trackingNo = trackingNo,
                    pickupCode = extractPickupText(t.str("pick_code"))?.takeIf(::isDisplayablePickupCode),
                    summary = t.str("goods_name") ?: t.str("shipping_name"),
                    imageUrl = t.str("pic_url"),
                    status = status,
                    arrivedAt = null, // 列表无入库时间
                    fetchDeadline = null,
                    raw = t.toString(),
                )
            }
            if (list.size < PAGE_SIZE || !addedNew) break
            offset += PAGE_SIZE
        }
        delay(sourceDelayMs) // 两源之间也留间隔，降低单平台请求频率
        // ② 多多驿站：combine_list 是门店在架实况；package_out_list 是已取出实况。
        val stationEnv = postApi(cred, API_STATION_PACKAGE, """{"entry_source":"WX"}""")
        val result = stationEnv.obj("result")
        if (result != null) {
            for (el in result.arr("combine_list")) {
                val station = el as? JsonObject ?: continue
                val stationName = station.str("company_name") ?: station.str("address") ?: "多多驿站"
                val stationAddress = station.str("address")
                for (trackEl in station.arr("combine_track_list")) {
                    val t = trackEl as? JsonObject ?: continue
                    val trackingNo = t.str("tracking_number")?.takeIf { it.isNotBlank() } ?: continue
                    val stCode = extractPickupText(t.str("pick_code"))?.takeIf(::isDisplayablePickupCode)
                    val idx = indexByTrackingNo[trackingNo]
                    if (idx != null) {
                        val exist = out[idx]
                        out[idx] = exist.copy(
                            pickupCode = exist.pickupCode?.takeIf { it.isNotBlank() } ?: stCode,
                            station = stationName, // 驿站官方名比 track_desc 提取准
                            stationAddress = exist.stationAddress ?: stationAddress,
                            arrivedAt = exist.arrivedAt ?: t.str("operation_time")?.parseTime(),
                            // 在架实况：运输中视为待取；已取出的单据不允许被待取复盖。
                            status = if (exist.status != ExpressStatus.PICKED) ExpressStatus.WAIT_PICKUP else exist.status,
                            summary = exist.summary ?: t.str("shipping_name"),
                            imageUrl = exist.imageUrl ?: t.str("pic_url"),
                        )
                        continue
                    }
                    indexByTrackingNo[trackingNo] = out.size
                    out += ExpressItem(
                        id = trackingNo,
                        platform = Platform.PDD,
                        station = stationName,
                        stationAddress = stationAddress,
                        trackingNo = trackingNo,
                        pickupCode = stCode,
                        summary = t.str("shipping_name"),
                        imageUrl = t.str("pic_url"),
                        status = ExpressStatus.WAIT_PICKUP,
                        arrivedAt = t.str("operation_time")?.parseTime(),
                        fetchDeadline = null,
                        raw = t.toString(),
                    )
                }
            }

            fun mergePicked(t: JsonObject, stationName: String?, stationAddress: String?) {
                val trackingNo = t.str("tracking_number")?.takeIf { it.isNotBlank() } ?: return
                val code = extractPickupText(t.str("pick_code"))?.takeIf(::isDisplayablePickupCode)
                val idx = indexByTrackingNo[trackingNo]
                if (idx != null) {
                    val exist = out[idx]
                    out[idx] = exist.copy(
                        // 已取出是最终状态：覆盖此前的运输中/待取，后续 combine 或助手重复项也不得回退。
                        status = ExpressStatus.PICKED,
                        pickupCode = exist.pickupCode?.takeIf { it.isNotBlank() } ?: code,
                        station = exist.station.takeIf { it.isNotBlank() && it != "拼多多快递" }
                            ?: stationName ?: exist.station,
                        stationAddress = exist.stationAddress ?: stationAddress,
                        arrivedAt = exist.arrivedAt ?: t.str("operation_time")?.parseTime(),
                        summary = exist.summary ?: t.str("shipping_name") ?: t.str("goods_name"),
                        imageUrl = exist.imageUrl ?: t.str("pic_url"),
                    )
                } else {
                    indexByTrackingNo[trackingNo] = out.size
                    out += ExpressItem(
                        id = trackingNo,
                        platform = Platform.PDD,
                        station = stationName?.takeIf { it.isNotBlank() } ?: "多多驿站",
                        stationAddress = stationAddress,
                        trackingNo = trackingNo,
                        pickupCode = code,
                        summary = t.str("shipping_name") ?: t.str("goods_name"),
                        imageUrl = t.str("pic_url"),
                        status = ExpressStatus.PICKED,
                        arrivedAt = t.str("operation_time")?.parseTime(),
                        fetchDeadline = null,
                        raw = t.toString(),
                    )
                }
            }

            for (el in result.arr("package_out_list")) {
                val picked = el as? JsonObject ?: continue
                val nested = picked.arr("combine_track_list")
                if (nested.isNotEmpty()) {
                    // 兼容 package_out_list 复用 combine_list 的驿站分组形状。
                    val stationName = picked.str("company_name") ?: picked.str("station_name")
                        ?: picked.str("address") ?: "多多驿站"
                    val stationAddress = picked.str("address")
                    for (trackEl in nested) {
                        (trackEl as? JsonObject)?.let { mergePicked(it, stationName, stationAddress) }
                    }
                } else {
                    // 实测平铺形状：每一项即一件已取出的包裹。
                    val stationName = picked.str("company_name") ?: picked.str("station_name")
                        ?: picked.str("address") ?: "多多驿站"
                    mergePicked(picked, stationName, picked.str("address"))
                }
            }
        }
        return ExpressListBatch(items = out, pagesFetched = pagesFetched, truncated = truncated)
    }

    /**
     * 取件码：①快递助手列表直出（全驿站覆盖，2026-09-29 实测 YT 妈妈驿站单出码
     * 442-2-809），命中且有码直接返回、无码落驿站兜底；②驿站 station/package 直查。
     * 注意：兜底绝不能调 fetchExpressList（会把快递助手重复拉一遍 → 54001 限频）。
     */
    override suspend fun fetchPickupCode(cred: Credential, expressId: String): PickupCode? {
        if (expressId.isBlank()) return null
        var hitAny = false
        var platformHint: String? = null
        // ① 快递助手：不设固定的 5 页截断，按不足页 / 无新增终止；到达安全上限时显式失败，
        // 不能把“还没翻到目标”当成“平台没有取件码”再静默返回 null。
        var offset = 0
        var pagesFetched = 0
        val seenTracking = HashSet<String>()
        while (!hitAny) {
            if (pagesFetched >= MAX_ASSISTANT_PAGES) {
                throw PlatformError.ParseFailed(platform, "取件码翻页达到安全上限（$MAX_ASSISTANT_PAGES 页），结果不完整")
            }
            if (pagesFetched > 0) delay(pageDelayMs) // 54001 查询频率太快：翻页间隔 2s
            val env = postApi(
                cred,
                API_ASSISTANT_LIST,
                """{"offset":$offset,"count":$PAGE_SIZE,"channel":"express","entry_source":"assistant_search","status_type":0,"query_type":0}""",
            )
            pagesFetched++
            val list = env.obj("result")?.arr("track_info_list").orEmpty()
            var newRows = 0
            for (el in list) {
                val row = el as? JsonObject ?: continue
                val trackingNo = row.str("tracking_number")?.takeIf { it.isNotBlank() }
                if (trackingNo == expressId) {
                    val text = extractPickupText(row.str("pick_code"))
                    if (text != null && isDisplayablePickupCode(text)) {
                        return PickupCode(expressId, Platform.PDD, text)
                    }
                    pickupHint(row.str("pick_code"))?.let { platformHint = it }
                    hitAny = true // 命中但无码 → 驿站兜底补码
                    break
                }
                if (trackingNo != null && seenTracking.add(trackingNo)) newRows++
            }
            if (hitAny) break
            // 空页、不足一页是末页；满页但每一条都已见过，说明后端忽略 offset 或列表已循环，立即停止。
            if (list.size < PAGE_SIZE || newRows == 0) break
            offset += PAGE_SIZE
        }
        if (hitAny) delay(sourceDelayMs)
        // ② 驿站门店直查兜底
        val stationEnv = postApi(cred, API_STATION_PACKAGE, """{"entry_source":"WX"}""")
        val result = stationEnv.obj("result")
        if (result != null) {
            for (el in result.arr("combine_list")) {
                val station = el as? JsonObject ?: continue
                for (trackEl in station.arr("combine_track_list")) {
                    val t = trackEl as? JsonObject ?: continue
                    if (t.str("tracking_number") != expressId) continue
                    val text = extractPickupText(t.str("pick_code"))
                    if (text != null && isDisplayablePickupCode(text)) return PickupCode(expressId, Platform.PDD, text)
                    pickupHint(t.str("pick_code"))?.let { platformHint = platformHint ?: it }
                }
            }
        }
        // 没有真码时保留平台提示原文，交由 ViewModel 当提示展示，绝不画成条码。
        return platformHint?.let { PickupCode(expressId, Platform.PDD, it) }
    }

    /**
     * 快递详情（v1.0.10 弹窗，pdd.md §6.2/§6.3）：
     * ① tracking/search 识别快递公司（shipping_id/shipping_name）；
     * ② dsd/trackbox/shipping/track 查完整轨迹与在站状态（order_sn/source_type 取列表项原始
     *    JSON，缺失传空兜底；参数不全报 1000 → 轨迹降级为空，仅返回识别到的商品信息）。
     */
    override suspend fun fetchDetail(cred: Credential, item: ExpressItem): ExpressDetail? {
        val no = item.trackingNo?.takeIf { it.isNotBlank() } ?: return null
        // raw 只是列表附带的可选快照；损坏时不让详情整体失败，仍可用运单号走识别/轨迹接口。
        val raw = item.raw?.let(::parseJsonObject)
        // 快递公司识别：列表项 raw 直出的 shipping_name 优先（零请求），缺失才调 tracking/search
        var shippingId = raw?.str("shipping_id")
        var shippingName = raw?.str("shipping_name")
        val picUrl = raw?.str("pic_url") ?: item.imageUrl
        // 驿站源包裹（package_out_list）无 order_sn/source_type 字段，shipping/track 会报 1000；
        // tracking/search 响应的 jump_url 里有 order_sn（2026-10-28 实测），从那里补
        var orderSn = raw?.str("order_sn") ?: ""
        var sourceType = raw?.str("source_type") ?: "6" // 快递助手来源单均为 6，实测驿站单传 6 也通过
        val needSearch = shippingId.isNullOrBlank() || shippingName.isNullOrBlank() || orderSn.isBlank()
        if (needSearch) {
            // 公司识别是可选补全：仅响应解析失败时降级到已有的 raw 字段；
            // NeedRelogin / RateLimited / NetworkError / CancellationException 必须传到调用方。
            try {
                // 只有这一个可选接口允许把响应体解析/业务解析失败降级；anti-content 生成失败等
                // 请求前置错误仍是 PlatformError，不会被 OptionalResponseParseFailed 吞掉。
                val r = postApi(
                    cred,
                    API_TRACKING_SEARCH,
                    """{"tracking_number":"$no"}""",
                    tolerateMalformedResponse = true,
                ).obj("result")
                shippingId = shippingId ?: r?.str("shipping_id")
                shippingName = shippingName ?: r?.str("shipping_name")
                if (orderSn.isBlank()) {
                    val jump = r?.str("jump_url").orEmpty()
                    val encodedOrderSn = Regex("order_sn=([^&]+)").find(jump)?.groupValues?.getOrNull(1)
                    orderSn = try {
                        encodedOrderSn?.let { java.net.URLDecoder.decode(it, "UTF-8") }.orEmpty()
                    } catch (_: IllegalArgumentException) {
                        ""
                    }
                }
            } catch (e: OptionalResponseParseFailed) {
                AppLog.w(TAG, "快递公司识别响应无法解析，使用列表字段继续", e)
            }
        }
        var shippingStatus: Long? = null
        // ① 主站 GET 全量轨迹（快递公司视角：揽收→转运→派送→签收，10+ 条；
        //    2026-10-28 实测仅 query 四参数，缺 shipping_id/source_type 报 9990）。
        // getMainSiteTrack 的认证/限流/网络/取消异常直接外抛；仅“主站无可用 shipping”走驿站域降级。
        val env = if (System.currentTimeMillis() < mainTrackCooldownUntil) null else getMainSiteTrack(cred, no, shippingId, sourceType)
        var shipping = env?.obj("shipping")
        // ② 降级：驿站域 POST（驿站视角，仅商家发货链路约 5 条，无快递轨迹）
        if (shipping == null) {
            val body = JsonObject(buildMap {
                put("order_sn", JsonPrimitive(orderSn))
                put("shipping_id", JsonPrimitive(shippingId ?: ""))
                put("shipping_name", JsonPrimitive(shippingName ?: ""))
                put("tracking_number", JsonPrimitive(no))
                put("source_type", JsonPrimitive(sourceType))
                put("entry_source", JsonPrimitive(9))
                put("partial_shipment_period", JsonPrimitive(""))
            })
            shipping = postApi(cred, API_SHIPPING_TRACK, body.toString()).obj("shipping")
        }
        shippingStatus = shipping?.optLong("shipping_status")
        shippingName = shippingName ?: shipping?.str("shipping_name")
        // 实测 traces 结构（2026-10-28）：info=文案 / time=时间 / statusTag=状态标签；
        // track_events 是订阅提醒等嵌套干扰项，不参与轨迹。单条轨迹残缺只跳过该条。
        val tracks = shipping?.arr("traces")?.mapNotNull { el ->
            val t = el as? JsonObject ?: return@mapNotNull null
            TrackPoint(
                // opName 是时间线标题（UI 单行截断）：放短状态标签；长文案 info 放 description（不限行）
                opName = t.str("statusTag") ?: t.str("desc") ?: t.str("op_name"),
                opTime = t.str("time") ?: t.str("op_time") ?: t.str("scan_time"),
                description = t.str("info"),
            )
        }.orEmpty()
        if (tracks.isEmpty() && picUrl == null && shippingName.isNullOrBlank()) return null
        return ExpressDetail(
            trackingNo = no,
            // 列表直出的状态文案最准（assistant：待发货/运输中/已签收）；接口状态码为辅
            // （实测 shipping/track 新体系 20=运输中，旧文档 200/400/500 保留兼容）
            statusDesc = raw?.str("status_type_desc")
                ?: when (shippingStatus) {
                    20L, 200L -> "运输中"
                    400L, 40L -> "待取件"
                    500L, 50L -> "已签收"
                    else -> null
                },
            courier = shippingName,
            goodsName = item.summary,
            goodsImage = picUrl,
            tracks = tracks,
        )
    }

    /**
     * 从 track_desc 提取驿站/代收点名：「已到达[妈妈驿站]xxx」「已投递...在【xxx】」「已派送至【xxx】」。
     * 仅在描述确实是"投递到站"语境时提取，避免把中转/揽收描述里的【xxx】（如快递网点名）
     * 误当成驿站名 —— 那是快递页驿站名显示错误的另一来源。
     */
    private fun String?.extractStation(): String? {
        val s = this ?: return null
        STATION_ARRIVE_REGEX.find(s)?.let { return (it.groupValues[1] + it.groupValues[2]).trim() }
        // 只有投递/派送语境才采信【】内容；「已揽收【xx营业部】」等运输语境不提取
        if (STATION_DELIVERY_CONTEXT.containsMatchIn(s)) {
            STATION_BRACKET_REGEX.find(s)?.let { return it.groupValues[1].trim() }
        }
        return null
    }

    /**
     * 业务请求（pdd.md §2）：POST https://mobile.yangkeduo.com/proxy/api/<api>，
     * 必需头仅 anti-content（每次新生成）+ accesstoken（§1.4：Origin/Referer/UA 非必需）。
     * error_code 40001 → NeedRelogin；其余非 0 → ParseFailed。
     * v1.0.10：全接口走全局闸门串行——启动时 MainViewModel checkAlive 与 ExpressViewModel
     * 列表拉取并发打接口会触发 54001（查询频率太快），且 anti-content 的 WebView 生成
     * 不宜并发；串行后请求间隔为真实 HTTP 往返，实测安全。
     */
    private suspend fun postApi(
        cred: Credential,
        api: String,
        body: String,
        tolerateMalformedResponse: Boolean = false,
    ): JsonObject = requestGate.withLock {
        val ac = generateAntiContent()
        val request = Request.Builder()
            .url("$PROXY_BASE$api")
            .header("anti-content", ac)
            .header("accesstoken", cred.token)
            .post(body.toRequestBody("application/json;charset=UTF-8".toMediaType()))
            .build()
        val text = try {
            withContext(Dispatchers.IO) {
                http.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) throw PlatformError.NetworkError(platform, IOException("HTTP ${resp.code}"))
                    resp.body?.string().orEmpty()
                }
            }
        } catch (e: PlatformError) {
            throw e
        } catch (e: IOException) {
            throw PlatformError.NetworkError(platform, e)
        }
        val env = parseJsonObject(text)
        if (env == null) {
            val detail = "响应非 JSON：${text.take(120)}"
            if (tolerateMalformedResponse) throw OptionalResponseParseFailed(detail)
            throw PlatformError.ParseFailed(platform, detail)
        }
        val errCode = env.str("error_code")
        if (errCode == "40001") throw PlatformError.NeedRelogin(platform)
        if (errCode == "54001") throw PlatformError.RateLimited(platform)
        if (errCode != null && errCode != "0") {
            val detail = "${env.str("error_msg")} ($errCode)"
            if (tolerateMalformedResponse) throw OptionalResponseParseFailed(detail)
            throw PlatformError.ParseFailed(platform, detail)
        }
        env
    }

    /** 全局请求闸门（本 @Singleton 全实例共享）：登录/业务请求统一串行，防并发限频 */
    private val requestGate = Mutex()

    /** 主站轨迹接口 54001 限频冷却截止（ms 时间戳）：冷却期内 fetchDetail 跳过主站直接降级 */
    @Volatile
    private var mainTrackCooldownUntil: Long = 0L

    /** 54001 冷却时长：90s 后自动重试主站（实测限频为账号级短窗口） */
    private val MAIN_TRACK_COOLDOWN_MS = 90_000L

    /**
     * 主站 GET 轨迹（add-package 页 trackDetail 同款，2026-10-28 实测打通）：
     * GET $PROXY_BASE/api/express/shipping/track?tracking_number=&entry_source=9&shipping_id=&source_type=
     * 返回快递公司全量轨迹（揽收→转运→派送→签收 10+ 条）；缺 shipping_id/source_type 报 9990。
     * 与驿站域 POST shipping/track（仅商家发货链路约 5 条）互补；仅响应形状/解析不可用时返回 null
     * 由调用方降级。认证、限流、网络与取消必须外抛，不能伪装成“主站没数据”。
     */
    private suspend fun getMainSiteTrack(cred: Credential, no: String, shippingId: String?, sourceType: String?): JsonObject? =
        requestGate.withLock {
            // 生成失败的普通异常由 generateAntiContent 分类为 ParseFailed；取消与已分类错误也原样外抛。
            val ac = generateAntiContent()
            val qs = buildString {
                append("?tracking_number=").append(java.net.URLEncoder.encode(no, "UTF-8"))
                append("&entry_source=9")
                if (!shippingId.isNullOrBlank()) append("&shipping_id=").append(java.net.URLEncoder.encode(shippingId, "UTF-8"))
                if (!sourceType.isNullOrBlank()) append("&source_type=").append(java.net.URLEncoder.encode(sourceType, "UTF-8"))
            }
            val request = Request.Builder()
                .url("$PROXY_BASE/api/express/shipping/track$qs")
                .header("anti-content", ac)
                .header("accesstoken", cred.token)
                .get()
                .build()
            val text = try {
                withContext(Dispatchers.IO) {
                    http.newCall(request).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            throw PlatformError.NetworkError(platform, IOException("HTTP ${resp.code}"))
                        }
                        resp.body?.string().orEmpty()
                    }
                }
            } catch (e: PlatformError) {
                throw e
            } catch (e: IOException) {
                throw PlatformError.NetworkError(platform, e)
            }
            val env = parseJsonObject(text) ?: return@withLock null
            when (env.str("error_code")) {
                "40001" -> throw PlatformError.NeedRelogin(platform)
                "54001" -> {
                    // 限频：记录冷却期以防连续重试雪上加霜，但本次失败必须让上层看到。
                    mainTrackCooldownUntil = System.currentTimeMillis() + MAIN_TRACK_COOLDOWN_MS
                    throw PlatformError.RateLimited(platform)
                }
                else -> env
            }
        }

    private val json = Json { ignoreUnknownKeys = true }

    /** 只在解析 anti-content 时把非取消的普通异常转为 ParseFailed；取消和已分类错误继续外抛。 */
    private suspend fun generateAntiContent(): String = try {
        antiContentProvider()
    } catch (e: CancellationException) {
        throw e
    } catch (e: PlatformError) {
        throw e
    } catch (e: Exception) {
        throw PlatformError.ParseFailed(platform, "anti-content 生成失败：${e.message}")
    }

    /** 仅可选补全接口（tracking/search）的响应体不可解析标记；前置生成/网络/认证/限流错误不使用它。 */
    private class OptionalResponseParseFailed(message: String) : Exception(message)

    /** 非 suspend 的纯 JSON 解析：格式错误返回 null 交由调用方决定是跳过字段还是报错。 */
    private fun parseJsonObject(text: String): JsonObject? = try {
        // 合法但非对象的 JSON（数组/null/标量）也只应让该可选字段解析失败，
        // 不能经 jsonObject 的 error(...) 抛出 IllegalStateException 逃出局部收敛。
        json.parseToJsonElement(text) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf { it.isNotBlank() }

    private fun JsonObject.optLong(key: String): Long? = str(key)?.toLongOrNull()

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    private fun JsonObject.arr(key: String): List<JsonElement> =
        (this[key] as? JsonArray)?.toList() ?: emptyList()

    /** "2026-09-26 10:45:00" → epoch 毫秒（严格公历，拒绝 2026-02-31 与尾随脏字符） */
    private fun String.parseTime(): Long? = parseStrictDateTime(this)

    /** "name=value; Path=/; ..." → (name, value)：取首个分号段，value 内含 '=' 时按首个 '=' 切分 */
    private fun parseCookiePair(raw: String): Pair<String, String>? {
        val first = raw.substringBefore(';').trim()
        val idx = first.indexOf('=')
        if (idx <= 0) return null
        return first.substring(0, idx).trim() to first.substring(idx + 1).trim()
    }

    /** 302 响应快照（withContext(IO) 内采集，外部解析） */
    private data class RespSnapshot(
        val setCookies: List<String>,
        val httpCode: Int,
        val location: String?,
        val body: String,
    )

    internal companion object {
        private val STRICT_DATETIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.CHINA)
                .withResolverStyle(ResolverStyle.STRICT)

        internal fun parseStrictDateTime(raw: String): Long? {
            val text = raw.trim()
            if (text.length != 19) return null
            return runCatching {
                LocalDateTime.parse(text, STRICT_DATETIME_FORMATTER)
                    .atZone(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
            }.getOrNull()
        }

        const val TAG = "AggApp"

        /** 快递助手翻页间隔（54001 查询频率太快，2026-09-29 实测） */
        const val PAGE_DELAY_MS = 2000L

        /** 快递助手每页条数（offset 步长）；实际末页可不足此数。 */
        const val PAGE_SIZE = 20

        /** 列表抓取安全上限：50 页 × 20 条。达到上限且末页仍满/有新增时返回 truncated=true。 */
        const val MAX_LIST_PAGES = 50

        /** 单件取码翻页安全上限。达到上限仍未定位到目标时抛显式失败，绝不伪装成“无码”。 */
        const val MAX_ASSISTANT_PAGES = 50

        /** 两个数据源之间的间隔 */
        const val SOURCE_DELAY_MS = 800L

        /** 多多驿站微信 appid（pdd.md §1） */
        const val APPID = "wx913449bbda3b9f9a"

        /** 登录兑换端点（pdd.md §4.2.4 实测域名；YYB js_code 直接可换） */
        const val LOGIN_URL = "https://mdkd.pinduoduo.com/weixin/login"

        /** 业务网关（pdd.md §1.3：mdkd 直连被 WAF 405，须走 mobile proxy） */
        const val PROXY_BASE = "https://mobile.yangkeduo.com/proxy/api"

        /** 包裹列表（实测：combine_list 待取件按驿站分组 + package_out_list 已取出） */
        const val API_STATION_PACKAGE = "/api/express_trackbox/station/package"

        /** 快递助手列表（主站按手机号聚合全驿站快递，2026-09-29 实测：妈妈驿站 YT 单出取件码） */
        const val API_ASSISTANT_LIST = "/api/express_trackbox/list"

        /** 快递公司识别（pdd.md §6.2：tracking_number → shipping_id/shipping_name/pic_url） */
        const val API_TRACKING_SEARCH = "/api/express_trackbox/express/tracking/search"

        /** 单件轨迹（pdd.md §6.3，=track 页 trackDetail；参数不全报 1000 非法参数） */
        const val API_SHIPPING_TRACK = "/api/express/dsd/trackbox/shipping/track"

        /** track_desc 驿站名提取：「已投递...在【xxx】」/「已派送至【xxx】」 */
        val STATION_BRACKET_REGEX = Regex("【([^】]+)】")

        /** track_desc 驿站名提取：「已到达[妈妈驿站]珠海科技学院快递中心」 */
        val STATION_ARRIVE_REGEX = Regex("到达\\[([^\\]]+)\\]([^，。\\s]{2,25})")

        /** track_desc 投递到站语境（揽收/中转/运输语境的【网点】不作为驿站名） */
        val STATION_DELIVERY_CONTEXT = Regex("投递|派送|代收|驿站|放至|存放")

        /** 身份码（实测：entry_source:"WX" → wx 前缀码） */
        const val API_IDENTIFICATION_CODE = "/api/express_trackbox/generate_identification_code"

        /** pick_code 前缀（"取件码 152-2-6010" → "152-2-6010"） */
        const val PICK_CODE_PREFIX = "取件码"

        /** 微信内置浏览器 UA（pdd.md §4.2.4：PC/手机微信 UA 均可） */
        const val WX_UA =
            "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Version/4.0 Chrome/116.0.0.0 Mobile Safari/537.36 MicroMessenger/8.0.49"

        /** getCode 返回 JSON 里的 code 字段 */

        /**
         * expire_mills 在不同网关/版本中可能是绝对毫秒、绝对秒或剩余时长。原实现直接把小数值
         * （约 587000）当 Unix 毫秒，导致刚取到的身份码立刻判过期；这里按量级归一化。
         */
        internal fun normalizeIdentityExpiry(raw: Long?, nowMs: Long): Long? {
            if (raw == null || raw <= 0L) return null
            return when {
                raw >= 100_000_000_000L -> raw
                raw >= 1_000_000_000L -> raw * 1000L
                raw >= 100_000L -> nowMs + raw
                else -> nowMs + raw * 1000L
            }
        }

        internal fun extractPickupText(raw: String?): String? =
            raw?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.removePrefix(PICK_CODE_PREFIX)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

        internal fun isDisplayablePickupCode(text: String): Boolean =
            text.isNotEmpty() && "***" !in text && text.all { ch -> ch.code in 0x20..0x7E }

        /** 非取件码的原文提示；保留“取件码已过期，请重新获取”整句，避免只展示去掉前缀后的残句。 */
        internal fun pickupHint(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val text = extractPickupText(trimmed)
            return trimmed.takeIf { text == null || !isDisplayablePickupCode(text) }
        }
    }
}
