package com.japt.pocket.v2.data.charging

import android.os.Build
import com.japt.pocket.v2.core.network.NetworkClientFactory
import com.japt.pocket.v2.core.network.TransportFailure
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.domain.charging.ChargingAccount
import com.japt.pocket.v2.domain.charging.ChargingActionResult
import com.japt.pocket.v2.domain.charging.ChargingException
import com.japt.pocket.v2.domain.charging.ChargingGateway
import com.japt.pocket.v2.domain.charging.ChargingNearbyPage
import com.japt.pocket.v2.domain.charging.ChargingOutletStatus
import com.japt.pocket.v2.domain.charging.ChargingSliderAnswer
import com.japt.pocket.v2.domain.charging.ChargingSliderCaptcha
import com.japt.pocket.v2.domain.charging.GeoPoint
import com.japt.pocket.v2.domain.charging.OutletAvailability
import com.japt.pocket.v2.domain.controlplane.ControlPlaneGateway
import com.japt.pocket.v2.domain.controlplane.ControlPlaneModuleIds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 闪开来电数据与官方账号操作。
 *
 * 附近电站和插座查询沿用公开只读接口；登录、余额、启动和结束充电仅调用官方小程序使用的
 * HTTPS 接口。账号令牌与手机号只写入 [TokenStore] 的硬件加密存储，不进入日志或数据库。
 * 应用不会调用任何支付接口，充值只负责打开官方微信小程序内的充值页。
 */
@Singleton
class ChargingRepository internal constructor(
    private val tokenStore: TokenStore,
    clientProvider: () -> OkHttpClient,
    private val baseUrl: HttpUrl,
) : ChargingGateway {

    internal constructor(
        tokenStore: TokenStore,
        client: OkHttpClient,
        baseUrl: HttpUrl,
    ) : this(tokenStore, { client }, baseUrl)

    @Inject
    constructor(tokenStore: TokenStore) : this(
        tokenStore = tokenStore,
        clientProvider = { NetworkClientFactory.chargingClient() },
        baseUrl = requireNotNull("https://wemp.issks.com".toHttpUrlOrNull()),
    )

    @Volatile
    private var controlPlane: ControlPlaneGateway = ControlPlaneGateway.PASS_THROUGH

    internal fun attachControlPlane(gateway: ControlPlaneGateway) {
        controlPlane = gateway
    }

    private fun resolvedBaseUrl(): HttpUrl {
        val override = controlPlane.endpoint(ControlPlaneModuleIds.CHARGING, "apiBase", baseUrl.toString())
        return override.toHttpUrlOrNull() ?: baseUrl
    }

    private val client: OkHttpClient by lazy(clientProvider)

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val sessionLock = Any()
    private val inFlightCalls: MutableSet<Call> = ConcurrentHashMap.newKeySet()
    @Volatile
    private var sessionEpoch: Long = 0L

    override fun hasSession(): Boolean = !savedToken().isNullOrBlank()

    override fun savedMobile(): String? = synchronized(sessionLock) {
        tokenStore.getSecret(SECRET_MOBILE)?.takeIf { it.isNotBlank() }
    }

    override fun currentSessionEpoch(): Long = synchronized(sessionLock) { sessionEpoch }

    /** 仅退出本机的闪开充电账号，不影响校园、教务、快递等其它会话。 */
    override fun clearSession() {
        val callsToCancel: List<Call>
        synchronized(sessionLock) {
            sessionEpoch++
            tokenStore.putSecret(SECRET_TOKEN, null)
            tokenStore.putSecret(SECRET_MOBILE, null)
            tokenStore.putSecret(SECRET_LAST_RECORD, null)
            callsToCancel = inFlightCalls.toList()
            inFlightCalls.clear()
        }
        callsToCancel.forEach { runCatching { it.cancel() } }
    }

    /**
     * 附近电站。传入 WGS-84 坐标，内部按上游要求转换为 GCJ-02 后再查询。
     */
    override suspend fun nearby(
        locationWgs84: GeoPoint,
        page: Int,
        pageSize: Int,
    ): ChargingNearbyPage = withContext(Dispatchers.IO) {
        val requestLocation = ChinaCoordinates.wgs84ToGcj02(locationWgs84)
        val body = buildJsonObject {
            put("page", page.coerceAtLeast(1))
            put("pageSize", pageSize.coerceIn(1, 50))
            put("scale", 1)
            put("latitude", requestLocation.latitude)
            put("longitude", requestLocation.longitude)
            put("userLatitude", requestLocation.latitude)
            put("userLongitude", requestLocation.longitude)
        }.toString().toRequestBody(jsonMediaType)
        val request = Request.Builder()
            .url(resolvedBaseUrl().newBuilder().addPathSegments("device/v1/near/station").build())
            .header("Accept", "application/json")
            .post(body)
            .build()
        val raw = execute(request)
        payload { ChargingParser.parseNearby(raw) }
    }

    /**
     * 读取一个电站下所有插座的当前状态。单个插座详情失败时仅把该插座标记为“状态未知”，
     * 其余可用插座仍正常展示；电站插座列表本身失败才抛出 [ChargingException]。
     *
     * 已登录时附带本应用的闪开令牌，官方会把当前账号正在使用的插座标记为 currentUser，
     * 只有该标记为真时才允许在界面中停止对应订单。
     */
    override suspend fun loadOutletStatuses(stationId: Long): List<ChargingOutletStatus> =
        withContext(Dispatchers.IO) {
            val listUrl = resolvedBaseUrl().newBuilder()
                .addPathSegments("charge/v1/outlet/station/outlets")
                .addPathSegment(stationId.toString())
                .build()
            val rawList = execute(Request.Builder().url(listUrl).get().build())
            val outlets = payload { ChargingParser.parseStationOutlets(rawList) }
            if (outlets.isEmpty()) return@withContext emptyList()
            val token = savedToken()
            val outletGate = Semaphore(OUTLET_QUERY_CONCURRENCY)
            coroutineScope {
                outlets.map { outlet ->
                    async {
                        outletGate.withPermit {
                            try {
                                val url = resolvedBaseUrl().newBuilder()
                                    .addPathSegments("charge/v1/charging/outlet")
                                    .addPathSegment(outlet.outletNo)
                                    .build()
                                val builder = Request.Builder().url(url).get()
                                if (token != null) {
                                    applyOfficialHeaders(builder, token)
                                } else {
                                    builder.header("Accept", "application/json")
                                }
                                val raw = execute(builder.build())
                                payload { ChargingParser.parseOutletStatus(raw, outlet) }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: ChargingException) {
                                // 令牌过期必须告知界面重新登录，不能被当作单个插座的“状态未知”吞掉。
                                if (e.authExpired) throw e
                                ChargingOutletStatus(
                                    outletNo = outlet.outletNo,
                                    serialNo = outlet.serialNo,
                                    name = outlet.name,
                                    availability = OutletAvailability.UNKNOWN,
                                )
                            } catch (_: Exception) {
                                ChargingOutletStatus(
                                    outletNo = outlet.outletNo,
                                    serialNo = outlet.serialNo,
                                    name = outlet.name,
                                    availability = OutletAvailability.UNKNOWN,
                                )
                            }
                        }
                    }
                }.awaitAll()
            }.sortedBy { it.serialNo }
        }

    override suspend fun loadCaptcha(): ChargingSliderCaptcha = withContext(Dispatchers.IO) {
        val url = resolvedBaseUrl().newBuilder()
            .addPathSegments("user/v1/genCaptcha")
            .addQueryParameter("type", "SLIDER")
            .build()
        val request = baseRequest(url, CAMPUS_LOCATION)
            .post(ByteArray(0).toRequestBody(jsonMediaType))
            .build()
        payload { ChargingParser.parseSliderCaptcha(execute(request)) }
    }

    /**
     * 提交用户在拼图上的真实拖动轨迹，换取仅用于发送本次短信验证码的人机票据。
     * 本方法不会识别、猜测或自动生成验证码答案。
     */
    override suspend fun verifySlider(answer: ChargingSliderAnswer): String = withContext(Dispatchers.IO) {
        val points = answer.points
        if (points.isEmpty() || points.first().type != "down" || points.last().type != "up") {
            throw ChargingException("请按住滑块拖动完成拼图")
        }
        val body = buildChargingSliderPayload(answer)
        val url = resolvedBaseUrl().newBuilder()
            .addPathSegments("user/v1/check")
            .addQueryParameter("type", "SLIDER")
            .build()
        val request = baseRequest(url, CAMPUS_LOCATION)
            .post(body.toString().toRequestBody(jsonMediaType))
            .build()
        payload { ChargingParser.parseSliderToken(execute(request)) }
    }

    override suspend fun sendSmsCode(mobile: String, sliderToken: String): String = withContext(Dispatchers.IO) {
        requireValidMobile(mobile)
        if (sliderToken.isBlank()) throw ChargingException("请先完成滑块验证")
        val url = resolvedBaseUrl().newBuilder()
            .addPathSegments("user/v2/wx/auth/issks/sms-send")
            .addQueryParameter("mobile", mobile)
            .addQueryParameter("token", sliderToken)
            .build()
        val request = baseRequest(url, CAMPUS_LOCATION).get().build()
        payload { ChargingParser.parseSmsSentMessage(execute(request)) }
    }

    override suspend fun loginWithSms(mobile: String, smsCode: String): ChargingAccount = withContext(Dispatchers.IO) {
        requireValidMobile(mobile)
        val code = smsCode.trim()
        if (code.isBlank()) throw ChargingException("请输入短信验证码")
        val epochAtStart = synchronized(sessionLock) { sessionEpoch }
        val body = buildJsonObject {
            put("code", code)
            put("mobile", mobile)
        }.toString().toRequestBody(jsonMediaType)
        val url = resolvedBaseUrl().newBuilder()
            .addPathSegments("user/v1/common/auth/issks/register")
            .build()
        val request = baseRequest(url, CAMPUS_LOCATION).post(body).build()
        val raw = execute(request)
        val parsed = payload {
            ChargingParser.parseLoginToken(raw) to ChargingParser.parseLoginMobile(raw)
        }
        val token = parsed.first
        val accountMobile = parsed.second?.takeIf { it.isNotBlank() } ?: mobile
        synchronized(sessionLock) {
            if (sessionEpoch != epochAtStart) {
                throw ChargingException("登录请求已被清理或新操作替代，请重试")
            }
            sessionEpoch++
            tokenStore.putSecret(SECRET_TOKEN, token)
            tokenStore.putSecret(SECRET_MOBILE, accountMobile)
            tokenStore.putSecret(SECRET_LAST_RECORD, null)
        }
        ChargingAccount(mobile = accountMobile, balanceYuan = null)
    }

    override suspend fun refreshAccount(): ChargingAccount = withContext(Dispatchers.IO) {
        val (epoch, token) = synchronized(sessionLock) { sessionEpoch to requireToken() }
        val url = resolvedBaseUrl().newBuilder()
            .addPathSegments("user/v1/userInfo")
            .build()
        val body = "{}".toRequestBody(jsonMediaType)
        val request = baseRequest(url, CAMPUS_LOCATION)
            .header("token", token)
            .post(body)
            .build()
        val raw = execute(request)
        val account = payload { ChargingParser.parseAccount(raw) }
        account.mobile?.takeIf { it.isNotBlank() }?.let { mobile ->
            // 同时校验会话代次与令牌，避免退出后重登拿到相同令牌时被旧请求回写（ABA）。
            commitSecretIfEpoch(epoch, token, SECRET_MOBILE, mobile)
        }
        account
    }

    /**
     * 使用官方插座详情返回的计费方案发起启动。调用方应在发送前完成明确的用户确认，
     * 界面操作期间禁止重复提交；本仓库自身不自动重试该写操作，避免重复启动。
     */
    override suspend fun startCharging(
        outlet: ChargingOutletStatus,
        locationWgs84: GeoPoint?,
        safeOpenFlag: Int,
        sessionEpoch: Long,
    ): ChargingActionResult = withContext(Dispatchers.IO) {
        controlPlane.requireNativeWriteAllowed(ControlPlaneModuleIds.CHARGING)
        val token = requireTokenForWrite(sessionEpoch)
        if (outlet.availability != OutletAvailability.AVAILABLE || outlet.hardwareOnline != true ||
            outlet.recordId != null
        ) {
            throw ChargingException("该插座当前不是空闲可用状态，请刷新后重试")
        }
        val billingType = outlet.billingType ?: throw ChargingException("插座尚未返回官方计费类型，请刷新后重试")
        val billingPlanId = outlet.stationBillingTypeId
            ?: throw ChargingException("插座尚未返回官方计费方案，请刷新后重试")
        val useSafeCharge = if (safeOpenFlag != 0 && (outlet.safeOpenFlag ?: 0) > 0) 1 else 0
        val body = buildJsonObject {
            put("billingType", billingType)
            put("outletNo", outlet.outletNo)
            put("safeOpenFlag", useSafeCharge)
            put("couponId", 0)
            put("chargingLength", 0)
            put("chargingAmount", 0)
            put("stationBillingTypeId", billingPlanId)
        }.toString().toRequestBody(jsonMediaType)
        val url = resolvedBaseUrl().newBuilder()
            .addPathSegments("charge/v1/charging/open")
            .build()
        val request = baseRequest(url, locationWgs84 ?: CAMPUS_LOCATION)
            .header("token", token)
            .post(body)
            .build()
        val raw = execute(request)
        val result = payload { ChargingParser.parseOpenResult(raw) }
        result.recordId?.let { recordId ->
            commitSecretIfEpoch(sessionEpoch, token, SECRET_LAST_RECORD, recordId.toString())
        }
        result
    }

    /** 仅结束明确属于当前登录账号且 recordId 有效的订单；不自动重试写操作。 */
    override suspend fun stopCharging(recordId: Long, sessionEpoch: Long): ChargingActionResult =
        withContext(Dispatchers.IO) {
        val token = requireTokenForWrite(sessionEpoch)
        if (recordId <= 0L) throw ChargingException("缺少有效充电订单，请刷新插座状态")
        val body = buildJsonObject {
            put("chargingEndStatus", 4)
            put("recordId", recordId)
        }.toString().toRequestBody(jsonMediaType)
        val url = resolvedBaseUrl().newBuilder()
            .addPathSegments("charge/v1/end-charge/with-id")
            .build()
        val request = baseRequest(url, CAMPUS_LOCATION)
            .header("token", token)
            .post(body)
            .build()
        val raw = execute(request)
        val message = payload { ChargingParser.parseStopResult(raw) }
        commitSecretIfEpoch(sessionEpoch, token, SECRET_LAST_RECORD, null)
        ChargingActionResult(message = message, recordId = recordId)
    }

    private fun baseRequest(url: HttpUrl, locationWgs84: GeoPoint): Request.Builder {
        val location = ChinaCoordinates.wgs84ToGcj02(locationWgs84)
        return Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Referer", OFFICIAL_WECHAT_REFERER)
            .header("User-Agent", OFFICIAL_WECHAT_USER_AGENT)
            .header("brands", Build.MODEL.orEmpty().ifBlank { "Android" })
            .header("systemPhone", "Android ${Build.VERSION.RELEASE.orEmpty()}")
            .header("charset", "utf-8")
            .header("latitude", String.format(java.util.Locale.US, "%.6f", location.latitude))
            .header("longitude", String.format(java.util.Locale.US, "%.6f", location.longitude))
    }

    private fun applyOfficialHeaders(builder: Request.Builder, token: String) {
        val location = ChinaCoordinates.wgs84ToGcj02(CAMPUS_LOCATION)
        builder
            .header("Accept", "application/json")
            .header("Referer", OFFICIAL_WECHAT_REFERER)
            .header("User-Agent", OFFICIAL_WECHAT_USER_AGENT)
            .header("brands", Build.MODEL.orEmpty().ifBlank { "Android" })
            .header("systemPhone", "Android ${Build.VERSION.RELEASE.orEmpty()}")
            .header("charset", "utf-8")
            .header("latitude", String.format(java.util.Locale.US, "%.6f", location.latitude))
            .header("longitude", String.format(java.util.Locale.US, "%.6f", location.longitude))
            .header("token", token)
    }

    private fun savedToken(): String? = synchronized(sessionLock) {
        tokenStore.getSecret(SECRET_TOKEN)?.takeIf { it.isNotBlank() }
    }

    private fun commitSecretIfEpoch(
        expectedEpoch: Long,
        expectedToken: String,
        key: String,
        value: String?,
    ) {
        synchronized(sessionLock) {
            if (sessionEpoch != expectedEpoch) return
            tokenStore.commitSecretIfToken(expectedToken, key, value)
        }
    }

    private fun requireToken(): String =
        savedToken() ?: throw ChargingException("请先登录闪开账号", authExpired = true)

    private fun requireTokenForWrite(expectedEpoch: Long): String = synchronized(sessionLock) {
        if (expectedEpoch != sessionEpoch) {
            throw ChargingException("闪开账号已切换，请重新确认当前账号的插座状态")
        }
        requireToken()
    }

    private fun requireValidMobile(mobile: String) {
        val normalized = mobile.trim()
        if (!normalized.matches(Regex("^1\\d{10}$"))) {
            throw ChargingException("请输入正确的 11 位手机号")
        }
    }

    private fun execute(request: Request): String {
        val call = client.newCall(request)
        inFlightCalls.add(call)
        try {
            call.execute().use { response ->
                if (response.code == 401) {
                    throw ChargingException("闪开登录已过期，请重新登录", authExpired = true)
                }
                if (!response.isSuccessful) {
                    val message = when (response.code) {
                        429 -> "充电服务请求太频繁，请稍后再试"
                        in 500..599 -> "闪开充电服务暂时不可用，请稍后重试"
                        else -> "闪开充电服务返回异常（HTTP ${response.code}）"
                    }
                    throw ChargingException(message)
                }
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) throw ChargingException("闪开充电服务返回了空内容")
                return body
            }
        } catch (e: ChargingException) {
            throw e
        } catch (e: IOException) {
            throw ChargingException("连接闪开充电服务失败：${TransportFailure.userReason(e)}", e)
        } finally {
            inFlightCalls.remove(call)
        }
    }

    private inline fun <T> payload(block: () -> T): T = try {
        block()
    } catch (e: ChargingPayloadException) {
        throw ChargingException(
            message = e.message ?: "闪开充电数据格式异常",
            cause = e,
            authExpired = e.serverCode == AUTH_EXPIRED_CODE,
        )
    }

    companion object {
        const val DEFAULT_PAGE_SIZE = 30
        const val AUTH_EXPIRED_CODE = "A0340"

        private const val OFFICIAL_WECHAT_REFERER =
            "https://servicewechat.com/wx9a52264f55a86ce1/273/page-frame.html"
        private const val OFFICIAL_WECHAT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 " +
                "Chrome/156.0.8078.81 Mobile Safari/537.36 XWEB/1560073 MMWEBSDK/20261102 " +
                "MicroMessenger/8.0.81.3240 WeChat/arm64 Weixin NetType/WIFI Language/zh_CN " +
                "ABI/arm64 MiniProgramEnv/android"
        private const val SECRET_TOKEN = "issks_charge_token"
        private const val SECRET_MOBILE = "issks_charge_mobile"
        private const val OUTLET_QUERY_CONCURRENCY = 4
        private const val SECRET_LAST_RECORD = "issks_charge_last_record"
        private val CAMPUS_LOCATION = GeoPoint(latitude = 27.0974747, longitude = 114.9190854)
    }
}

/**
 * 构造官方 verify-code 滑块提交体。
 *
 * 与官方前端保持同一口径：图片尺寸取页面实际渲染尺寸；startTime/stopTime 是绝对毫秒；
 * 轨迹 x/y 是从按下点起的屏幕像素位移；单点 t 是相对起点的毫秒偏移。
 */
internal fun buildChargingSliderPayload(answer: ChargingSliderAnswer) = buildJsonObject {
    val captcha = answer.captcha
    val points = answer.points
    val startTime = points.firstOrNull()?.timestampMillis ?: 0L
    val stopTime = points.lastOrNull()?.timestampMillis ?: startTime
    put("id", captcha.id)
    put(
        "data",
        buildJsonObject {
            put("bgImageWidth", answer.renderedBackgroundWidth.takeIf { it > 0 } ?: captcha.backgroundWidth)
            put("bgImageHeight", answer.renderedBackgroundHeight.takeIf { it > 0 } ?: captcha.backgroundHeight)
            put("startTime", startTime)
            put("stopTime", stopTime)
            put("templateImageWidth", answer.renderedTemplateWidth.takeIf { it > 0 } ?: captcha.templateWidth)
            put("templateImageHeight", answer.renderedTemplateHeight.takeIf { it > 0 } ?: captcha.templateHeight)
            put(
                "trackList",
                buildJsonArray {
                    points.forEach { point ->
                        add(
                            buildJsonObject {
                                put("x", point.x)
                                put("y", point.y)
                                put("type", point.type)
                                put("t", (point.timestampMillis - startTime).coerceAtLeast(0L))
                            }
                        )
                    }
                },
            )
        },
    )
}
