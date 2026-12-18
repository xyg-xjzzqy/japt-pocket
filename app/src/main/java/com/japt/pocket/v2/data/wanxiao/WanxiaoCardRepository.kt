package com.japt.pocket.v2.data.wanxiao

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.WebHttp
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.electricity.WanxiaoCrypto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * 完美校园校园卡纯原生仓库（`server.59wanmei.com/YKT_Interface/xyk`）：
 * - 实时读取 `XYK_BASE_INFO`（主钱包余额 + 补助余额 + 卡状态 + 学号/卡号）与 `XYK_TRADE_DETAIL`（近两个月消费与充值流水）；
 * - 支持「短信验证码登录」与「密码登录（AES-256-GCM 本地加密托管）」双方式；
 * - 密码登录时，一旦完美校园 token 失效，后台通过互斥锁静默重登并无缝重试，用户无感。
 */
@Singleton
class WanxiaoCardRepository @Inject constructor(
    @WebHttp private val baseHttp: OkHttpClient,
    private val cacheStore: EncryptedCacheStore,
    private val tokenStore: TokenStore,
) {
    private data class PendingSms(
        val phone: String,
        val sessionId: String,
        val appKey: String,
        val createdAtMillis: Long = System.currentTimeMillis(),
    )

    private val authMutex = Mutex()

    @Volatile
    private var pendingSms: PendingSms? = null

    private val _connected = MutableStateFlow(computeHasSession())
    val sessionConnected: StateFlow<Boolean> = _connected.asStateFlow()

    fun observeSnapshot(): Flow<CachedSnapshot<WanxiaoCardSnapshot>?> =
        cacheStore.observe(CACHE_KEY, WanxiaoCardSnapshot.serializer())

    suspend fun getSnapshot(): WanxiaoCardSnapshot? =
        cacheStore.get(CACHE_KEY, WanxiaoCardSnapshot.serializer())?.value

    fun hasLoginSession(): Boolean {
        val active = computeHasSession()
        if (_connected.value != active) _connected.value = active
        return active
    }

    fun savedPhoneHint(): String = tokenStore.getSecret(SEC_WANXIAO_PHONE).orEmpty()

    fun hasSavedPassword(): Boolean = !tokenStore.getSecret(SEC_WANXIAO_PASSWORD).isNullOrBlank()

    suspend fun sendSmsCode(phone: String): String = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        if (cleanPhone.length != 11) {
            throw AppError.Parse("请输入 11 位完美校园手机号")
        }
        val (sessionId, appKey) = exchangeSessionKey()
        val payload = buildJsonObject {
            put("action", "registAndLogin")
            put("deviceId", getOrCreateDeviceId())
            put("mobile", cleanPhone)
            put("requestMethod", "cam_iface46/gainMatrixCaptcha.action")
            put("type", "sms")
        }.toString()
        val respObj = postEncryptedWanxiao(
            url = URL_SEND_SMS,
            sessionId = sessionId,
            appKey = appKey,
            plainJson = payload,
            errPrefix = "完美校园短信发送失败",
        )
        val ok = isWanxiaoResultOk(respObj)
        val msg = respObj.str("message_").orEmpty()
        if (!ok) {
            throw AppError.Parse(msg.ifBlank { "完美校园验证码发送失败，请稍后重试" })
        }
        pendingSms = PendingSms(phone = cleanPhone, sessionId = sessionId, appKey = appKey)
        msg.ifBlank { "短信验证码已发送，请注意查收" }
    }

    suspend fun loginWithSms(phone: String, smsCode: String): WanxiaoCardSnapshot = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        val cleanCode = smsCode.trim()
        if (cleanPhone.length != 11 || cleanCode.length < 4) {
            throw AppError.Parse("请输入 11 位手机号与短信验证码")
        }
        val pending = pendingSms
        if (pending == null ||
            pending.phone != cleanPhone ||
            System.currentTimeMillis() - pending.createdAtMillis > 10 * 60_000L
        ) {
            throw AppError.Parse("请先点击「获取验证码」后再登录")
        }
        val loginArgsJson = buildJsonObject {
            put("appCode", "M002")
            put("deviceId", getOrCreateDeviceId())
            put("netWork", "wifi")
            put("qudao", "guanwang")
            put("requestMethod", "cam_iface46/registerUsersByTelAndLoginNew.action")
            put("shebeixinghao", "raphael")
            put("sms", cleanCode)
            put("systemType", "android")
            put("telephoneInfo", "14")
            put("telephoneModel", "23116PN5BC")
            put("mobile", cleanPhone)
            put("type", "2")
            put("wanxiaoVersion", WANXIAO_VERSION)
        }.toString()
        val loginObj = postEncryptedWanxiao(
            url = URL_SMS_LOGIN,
            sessionId = pending.sessionId,
            appKey = pending.appKey,
            plainJson = loginArgsJson,
            errPrefix = "完美校园短信登录请求失败",
        )
        val ok = isWanxiaoResultOk(loginObj)
        val msg = loginObj.str("message_").orEmpty()
        if (!ok) {
            throw AppError.Parse(msg.ifBlank { "短信验证码错误或已失效，请重新核对" })
        }
        pendingSms = null
        val prevPhone = tokenStore.getSecret(SEC_WANXIAO_PHONE)
        tokenStore.putSecret(SEC_WANXIAO_TOKEN, pending.sessionId)
        tokenStore.putSecret(SEC_WANXIAO_PHONE, cleanPhone)
        tokenStore.putSecret(SEC_WANXIAO_CARD_ENABLED, "1")
        if (prevPhone != null && prevPhone != cleanPhone) {
            tokenStore.putSecret(SEC_WANXIAO_PASSWORD, null)
        }
        _connected.value = true
        refreshCard()
    }

    suspend fun loginWithPassword(
        phone: String,
        password: String,
        saveForAutoRenew: Boolean = true,
    ): WanxiaoCardSnapshot = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        if (cleanPhone.length != 11 || password.isBlank()) {
            throw AppError.Parse("请输入 11 位完美校园手机号和密码")
        }
        val sessionId = authenticateByPassword(cleanPhone, password)
        tokenStore.putSecret(SEC_WANXIAO_TOKEN, sessionId)
        tokenStore.putSecret(SEC_WANXIAO_PHONE, cleanPhone)
        tokenStore.putSecret(SEC_WANXIAO_PASSWORD, if (saveForAutoRenew) password else null)
        tokenStore.putSecret(SEC_WANXIAO_CARD_ENABLED, "1")
        _connected.value = true
        refreshCard()
    }

    suspend fun logout() {
        pendingSms = null
        tokenStore.putSecret(SEC_WANXIAO_TOKEN, null)
        tokenStore.putSecret(SEC_WANXIAO_PASSWORD, null)
        tokenStore.putSecret(SEC_WANXIAO_CARD_ENABLED, null)
        _connected.value = false
        cacheStore.clearKey(CACHE_KEY)
    }

    /**
     * 刷新完美校园实时校园卡余额与近两个月交易流水：
     * 若当前 token 失效且本地加密托管了完美校园密码，会自动静默重登并无感重试一次。
     */
    suspend fun refreshCard(): WanxiaoCardSnapshot = withContext(Dispatchers.IO) {
        var token = tokenStore.getSecret(SEC_WANXIAO_TOKEN)?.trim().orEmpty()
        if (token.isBlank()) {
            token = trySilentReLogin()
                ?: throw AppError.ReLoginRequired("请先绑定完美校园账号以同步校园卡实时余额")
        }

        try {
            fetchAndPersist(token)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError.ReLoginRequired) {
            val fresh = trySilentReLogin() ?: throw e
            fetchAndPersist(fresh)
        }
    }

    private suspend fun trySilentReLogin(): String? = authMutex.withLock {
        val phone = tokenStore.getSecret(SEC_WANXIAO_PHONE)?.trim().orEmpty()
        val password = tokenStore.getSecret(SEC_WANXIAO_PASSWORD).orEmpty()
        if (phone.length != 11 || password.isBlank()) return@withLock null
        return@withLock runCatching {
            val fresh = authenticateByPassword(phone, password)
            tokenStore.putSecret(SEC_WANXIAO_TOKEN, fresh)
            tokenStore.putSecret(SEC_WANXIAO_CARD_ENABLED, "1")
            _connected.value = true
            fresh
        }.getOrNull()
    }

    private fun authenticateByPassword(cleanPhone: String, password: String): String {
        val (sessionId, appKey) = exchangeSessionKey()
        val pwList = WanxiaoCrypto.encryptPasswordChars(password, appKey)
        val loginArgsJson = buildJsonObject {
            put("appCode", "M002")
            put("deviceId", getOrCreateDeviceId())
            put("netWork", "wifi")
            put("password", buildJsonArray { pwList.forEach { add(JsonPrimitive(it)) } })
            put("qudao", "guanwang")
            put("requestMethod", "cam_iface46/loginnew.action")
            put("shebeixinghao", "raphael")
            put("systemType", "android")
            put("telephoneInfo", "14")
            put("telephoneModel", "23116PN5BC")
            put("type", "1")
            put("userName", cleanPhone)
            put("wanxiaoVersion", WANXIAO_VERSION)
        }.toString()
        val loginObj = postEncryptedWanxiao(
            url = URL_LOGIN,
            sessionId = sessionId,
            appKey = appKey,
            plainJson = loginArgsJson,
            errPrefix = "完美校园密码登录失败",
        )
        val ok = isWanxiaoResultOk(loginObj)
        val msg = loginObj.str("message_").orEmpty()
        if (!ok) {
            val needSms = msg.contains("短信") || msg.contains("验证") || msg.contains("新设备")
            if (needSms) {
                throw AppError.Parse("触发新设备安全校验，请先用「短信验证码登录」验证本机后再启用密码自动续期")
            }
            throw AppError.Parse(msg.ifBlank { "完美校园手机号或密码不正确" })
        }
        return sessionId
    }

    private suspend fun fetchAndPersist(token: String): WanxiaoCardSnapshot {
        val diag = mutableListOf<String>()
        val prev = getSnapshot()

        val wxInfo = runCatching {
            val raw = postXyk(token, "WX_BASE_INFO", "{}")
            parseWxBaseInfo(raw)
        }.onFailure { e ->
            if (e is CancellationException) throw e
            diag += "WX_BASE_INFO：${e.message?.take(60) ?: "跳过"}"
        }.getOrNull()

        val baseRaw = postXyk(token, "XYK_BASE_INFO", "{}")
        if (isAuthExpiredResponse(baseRaw)) {
            throw AppError.ReLoginRequired("完美校园登录态已失效，请重新验证登录")
        }
        val baseInfo = parseXykBaseInfo(baseRaw)
        diag += "XYK_BASE_INFO：总余额 ¥${"%.2f".format(baseInfo.totalBalance)}（主钱包 ¥${"%.2f".format(baseInfo.mainFare)} + 补助 ¥${"%.2f".format(baseInfo.subsidyFare)}，状态 ${baseInfo.cardStatus}）"

        val trades = fetchRecentTrades(token, diag)
        val phone = savedPhoneHint()
        val snap = WanxiaoCardSnapshot(
            totalBalance = baseInfo.totalBalance,
            mainFare = baseInfo.mainFare,
            subsidyFare = baseInfo.subsidyFare,
            cardStatus = baseInfo.cardStatus,
            cardNo = baseInfo.cardNo.ifBlank { prev?.cardNo.orEmpty() },
            studentId = baseInfo.studentId.ifBlank { wxInfo?.studentId.orEmpty() }.ifBlank { prev?.studentId.orEmpty() },
            userName = baseInfo.userName.ifBlank { wxInfo?.userName.orEmpty() }.ifBlank { prev?.userName.orEmpty() },
            schoolName = wxInfo?.schoolName.orEmpty().ifBlank { prev?.schoolName.orEmpty() },
            validUntil = baseInfo.validUntil.ifBlank { prev?.validUntil.orEmpty() },
            phoneMasked = maskPhone(phone),
            autoRenewEnabled = hasSavedPassword(),
            transactions = trades.ifEmpty { prev?.transactions.orEmpty() },
            diagnostic = diag.joinToString("\n"),
        )
        cacheStore.put(CACHE_KEY, null, snap, WanxiaoCardSnapshot.serializer())
        return snap
    }

    private fun fetchRecentTrades(token: String, diag: MutableList<String>): List<WanxiaoCardTransaction> {
        val fmt = DateTimeFormatter.ISO_LOCAL_DATE
        val today = LocalDate.now()
        val curYm = YearMonth.from(today)
        val prevYm = curYm.minusMonths(1)
        val ranges = listOf(
            curYm.atDay(1).format(fmt) to today.format(fmt),
            prevYm.atDay(1).format(fmt) to prevYm.atEndOfMonth().format(fmt),
        )
        val collected = mutableListOf<WanxiaoCardTransaction>()
        for ((begin, end) in ranges) {
            runCatching {
                val param = buildJsonObject {
                    put("beginDate", begin)
                    put("endDate", end)
                    put("beginIndex", 0)
                    put("count", 30)
                }.toString()
                val raw = postXyk(token, "XYK_TRADE_DETAIL", param)
                val items = parseTradeDetail(raw)
                collected += items
                diag += "XYK_TRADE_DETAIL($begin~$end)：${items.size} 笔"
            }.onFailure { e ->
                if (e is CancellationException) throw e
                diag += "XYK_TRADE_DETAIL($begin~$end)：${e.message?.take(50) ?: "暂无"}"
            }
        }
        return collected
            .distinctBy { it.id }
            .sortedByDescending { it.timeText }
            .take(50)
    }

    private fun postXyk(token: String, method: String, paramJson: String): String {
        var lastErr: Throwable? = null
        for (url in listOf(URL_XYK_59WANMEI, URL_XYK_17WANXIAO)) {
            val origin = url.substringBefore("/YKT_Interface")
            val referer = "$origin/YKT_Interface/v2/index.html" +
                "?utm_source=app&utm_medium=card&UAinfo=wanxiao&versioncode=$WANXIAO_VERSION&systemType=Android&token=$token"
            val form = FormBody.Builder()
                .add("token", token)
                .add("method", method)
                .add("param", paramJson)
                .build()
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", WANXIAO_UA)
                .header("Origin", origin)
                .header("Referer", referer)
                .header("X-Requested-With", "com.newcapec.mobile.ncp")
                .post(form)
                .build()
            try {
                baseHttp.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw AppError.Server(resp.code, "完美校园 $method 请求失败（HTTP ${resp.code}）")
                    }
                    return text
                }
            } catch (e: IOException) {
                lastErr = e
            }
        }
        throw AppError.Network("无法连接完美校园校园卡服务：${lastErr?.message ?: "网络异常"}", lastErr)
    }

    private fun exchangeSessionKey(): Pair<String, String> {
        val rsa = WanxiaoCrypto.generateRsa1024()
        val exBody = buildJsonObject { put("key", rsa.publicKeyBase64) }.toString()
        val exReq = Request.Builder()
            .url(URL_EXCHANGE_KEY)
            .header("User-Agent", WANXIAO_APP_UA)
            .post(exBody.toRequestBody(JSON_MEDIA))
            .build()
        val exRaw = executeText(exReq, "完美校园交换密钥失败").trim().trim('"')
        val sessionObj = runCatching {
            val plain = WanxiaoCrypto.rsaDecrypt(exRaw, rsa.privateKey)
            json.parseToJsonElement(plain) as? JsonObject
        }.getOrNull() ?: throw AppError.Parse("完美校园密钥协商响应格式异常")
        val sessionId = sessionObj.str("session").orEmpty()
        val appKey = sessionObj.str("key").orEmpty().take(24)
        if (sessionId.isBlank() || appKey.length < 24) {
            throw AppError.Parse("未从完美校园获取到有效会话密钥")
        }
        return sessionId to appKey
    }

    private fun postEncryptedWanxiao(
        url: String,
        sessionId: String,
        appKey: String,
        plainJson: String,
        errPrefix: String,
    ): JsonObject {
        val encryptedData = WanxiaoCrypto.des3EncryptBase64(plainJson, appKey)
        val uploadJson = buildJsonObject {
            put("session", sessionId)
            put("data", encryptedData)
        }.toString()
        val sign = WanxiaoCrypto.sha256Hex(uploadJson)
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", WANXIAO_APP_UA)
            .header("campusSign", sign)
            .post(uploadJson.toRequestBody(JSON_MEDIA))
            .build()
        val raw = executeText(req, errPrefix)
        return runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: throw AppError.Parse("$errPrefix：返回非 JSON 格式")
    }

    private fun executeText(req: Request, errPrefix: String): String = try {
        baseHttp.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw AppError.Server(r.code, "$errPrefix（HTTP ${r.code}）")
            text
        }
    } catch (e: IOException) {
        throw AppError.Network("$errPrefix：${e.message ?: e.javaClass.simpleName}", e)
    }

    private fun computeHasSession(): Boolean {
        val enabled = tokenStore.getSecret(SEC_WANXIAO_CARD_ENABLED) == "1"
        val hasToken = !tokenStore.getSecret(SEC_WANXIAO_TOKEN).isNullOrBlank()
        val hasCred = !tokenStore.getSecret(SEC_WANXIAO_PHONE).isNullOrBlank() &&
            !tokenStore.getSecret(SEC_WANXIAO_PASSWORD).isNullOrBlank()
        return enabled && (hasToken || hasCred)
    }

    private fun getOrCreateDeviceId(): String {
        val saved = tokenStore.getSecret(SEC_WANXIAO_DEVICE_ID)
        if (!saved.isNullOrBlank()) return saved
        val fresh = UUID.randomUUID().toString().replace("-", "").take(16)
        tokenStore.putSecret(SEC_WANXIAO_DEVICE_ID, fresh)
        return fresh
    }

    companion object {
        const val CACHE_KEY = "wanxiao_campus_card_v1"
        const val SEC_WANXIAO_TOKEN = "wanxiao_token"
        const val SEC_WANXIAO_PHONE = "wanxiao_phone"
        const val SEC_WANXIAO_PASSWORD = "wanxiao_password"
        const val SEC_WANXIAO_DEVICE_ID = "wanxiao_device_id"
        const val SEC_WANXIAO_CARD_ENABLED = "wanxiao_card_enabled"

        private const val WANXIAO_VERSION = 10583101
        private const val WANXIAO_APP_UA = "Dalvik/2.1.0 (Linux; U; Android 14; Mobile)"
        private const val WANXIAO_UA =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/127.0.0.0 Mobile Safari/537.36 Wanxiao/5.8.6"
        private const val URL_EXCHANGE_KEY = "https://app.17wanxiao.com/campus/cam_iface46/exchangeSecretkey.action"
        private const val URL_LOGIN = "https://app.17wanxiao.com/campus/cam_iface46/loginnew.action"
        private const val URL_SEND_SMS = "https://app.17wanxiao.com/campus/cam_iface46/gainMatrixCaptcha.action"
        private const val URL_SMS_LOGIN = "https://app.17wanxiao.com/campus/cam_iface46/registerUsersByTelAndLoginNew.action"
        private const val URL_XYK_59WANMEI = "https://server.59wanmei.com/YKT_Interface/xyk"
        private const val URL_XYK_17WANXIAO = "https://server.17wanxiao.com/YKT_Interface/xyk"

        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
        private val NEGATIVE_PREFIX = Regex("""^(?:-|(?:\+-))""")

        internal data class ParsedWxInfo(
            val schoolName: String = "",
            val userName: String = "",
            val studentId: String = "",
        )

        internal data class ParsedXykBase(
            val totalBalance: Double,
            val mainFare: Double,
            val subsidyFare: Double,
            val cardStatus: String,
            val cardNo: String,
            val studentId: String,
            val userName: String,
            val validUntil: String,
        )

        internal fun isAuthExpiredResponse(raw: String): Boolean {
            val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return false
            val code = root.int("code_")
            val outerMsg = root.str("message_").orEmpty()
            val bodyObj = unwrapBodyObject(root)
            val innerResult = bodyObj?.int("_result")
            val innerMsg = bodyObj?.str("_message") ?: bodyObj?.str("message").orEmpty()
            val combined = "$outerMsg $innerMsg"
            val authWords = listOf("token", "失效", "过期", "重新登录", "未登录", "会话", "认证失败", "登录超时")
            if (authWords.any { combined.contains(it, ignoreCase = true) }) return true
            if (code != null && code != 0 && (code == 401 || code == -1) && bodyObj == null) return true
            if (innerResult != null && innerResult != 1 && authWords.any { innerMsg.contains(it, ignoreCase = true) }) return true
            return false
        }

        internal fun parseWxBaseInfo(raw: String): ParsedWxInfo {
            val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return ParsedWxInfo()
            val body = unwrapBodyObject(root) ?: root
            val data = (body["data"] as? JsonObject) ?: body
            return ParsedWxInfo(
                schoolName = data.str("customerName") ?: data.str("schoolName").orEmpty(),
                userName = data.str("name") ?: data.str("trueName") ?: data.str("userName").orEmpty(),
                studentId = data.str("outid") ?: data.str("stuNo") ?: data.str("account").orEmpty(),
            )
        }

        internal fun parseXykBaseInfo(raw: String): ParsedXykBase {
            val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                ?: throw AppError.Parse("完美校园校园卡响应格式异常")
            val outerCode = root.int("code_")
            if (outerCode != null && outerCode != 0) {
                val msg = root.str("message_").orEmpty().ifBlank { "校园卡查询失败（code=$outerCode）" }
                throw AppError.Parse(msg)
            }
            val body = unwrapBodyObject(root)
                ?: throw AppError.Parse(root.str("message_").orEmpty().ifBlank { "校园卡接口未返回有效数据" })
            val innerRes = body.int("_result")
            if (innerRes != null && innerRes != 1) {
                val msg = body.str("_message") ?: body.str("message") ?: "暂未查询到校园卡信息"
                throw AppError.Parse(msg)
            }
            val data = (body["data"] as? JsonObject) ?: body
            val main = data.dbl("mainFare")
                ?: data.dbl("mainfare")
                ?: data.dbl("oddfare")
                ?: data.dbl("balance")
                ?: throw AppError.Parse("未在完美校园返回中解析到校园卡余额")
            val subsidy = data.dbl("subsidyFare")
                ?: data.dbl("subsidyfare")
                ?: data.dbl("subsidy")
                ?: 0.0
            val total = round2(main + subsidy)
            return ParsedXykBase(
                totalBalance = total,
                mainFare = round2(main),
                subsidyFare = round2(subsidy),
                cardStatus = mapCardStatus(data.str("status") ?: data.str("cardStatus")),
                cardNo = data.str("cardNo") ?: data.str("cardno") ?: data.str("account").orEmpty(),
                studentId = data.str("outid") ?: data.str("stuNo").orEmpty(),
                userName = data.str("name") ?: data.str("username") ?: data.str("trueName").orEmpty(),
                validUntil = data.str("nouseDate") ?: data.str("validDate").orEmpty(),
            )
        }

        internal fun parseTradeDetail(raw: String): List<WanxiaoCardTransaction> {
            val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return emptyList()
            val body = unwrapBodyObject(root) ?: root
            val innerRes = body.int("_result")
            if (innerRes != null && innerRes != 1) return emptyList()
            val arr = (body["data"] as? JsonArray) ?: (body["list"] as? JsonArray) ?: return emptyList()

            return arr.mapIndexedNotNull { idx, el ->
                val obj = el as? JsonObject ?: return@mapIndexedNotNull null
                val rawAmt = obj.str("opfare") ?: obj.str("amount") ?: return@mapIndexedNotNull null
                val cleanAmt = rawAmt.replace("+", "").replace("-", "").replace(",", "").trim()
                val numeric = cleanAmt.toDoubleOrNull()?.let { abs(it) } ?: return@mapIndexedNotNull null
                val explicitFlag = obj.int("flag")
                val accDesc = obj.str("accdscrp").orEmpty().trim()
                val desc = obj.str("description").orEmpty().trim()
                val termName = obj.str("termName").orEmpty().trim()
                val title = accDesc.ifBlank { desc }
                val isIncome = when {
                    explicitFlag == 1 -> false
                    explicitFlag == 0 -> true
                    NEGATIVE_PREFIX.containsMatchIn(rawAmt.trim()) -> false
                    rawAmt.trim().startsWith("+") -> true
                    listOf("充值", "补助", "退款", "领款", "入账", "圈存").any { title.contains(it) } -> true
                    else -> false
                }
                val timeText = obj.str("businessopdt").orEmpty().trim()
                    .ifBlank { obj.str("opdt").orEmpty().trim() }
                val oddFare = obj.dbl("oddfare")
                val cardType = when (obj.int("type")) {
                    0, 1, 2 -> "校园卡"
                    10, 11, 12 -> "虚拟卡"
                    else -> ""
                }
                val id = obj.str("journo")
                    ?: obj.str("id")
                    ?: "${timeText}_${title}_${termName}_${"%.2f".format(numeric)}_$idx"
                WanxiaoCardTransaction(
                    id = id,
                    title = title,
                    merchant = termName,
                    timeText = timeText,
                    amountYuan = round2(numeric),
                    isIncome = isIncome,
                    balanceAfterYuan = oddFare?.let { round2(it) },
                    cardTypeText = cardType,
                )
            }
        }

        internal fun mapCardStatus(raw: String?): String = when (raw?.trim()) {
            "1", "正常" -> "正常"
            "3", "挂失" -> "挂失"
            "4", "冻结" -> "冻结"
            "5" -> "灰色"
            "6" -> "停用"
            "99" -> "未发卡"
            null, "" -> "正常"
            else -> raw.trim()
        }

        private fun unwrapBodyObject(root: JsonObject): JsonObject? {
            val bodyEl: JsonElement = root["body"] ?: return null
            return when (bodyEl) {
                is JsonObject -> bodyEl
                is JsonPrimitive -> {
                    val text = bodyEl.contentOrNull?.trim().orEmpty()
                    if (text.startsWith("{")) {
                        runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                    } else {
                        null
                    }
                }
                else -> null
            }
        }

        private fun isWanxiaoResultOk(obj: JsonObject): Boolean =
            (obj["result_"] as? JsonPrimitive)?.contentOrNull?.equals("true", ignoreCase = true) == true

        private fun round2(v: Double): Double = (v * 100.0).roundToLong() / 100.0

        private fun maskPhone(phone: String): String =
            if (phone.length == 11) "${phone.take(3)}****${phone.takeLast(4)}" else phone

        private fun JsonObject.str(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

        private fun JsonObject.int(key: String): Int? =
            (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.trim()?.toIntOrNull() }

        private fun JsonObject.dbl(key: String): Double? =
            (this[key] as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.replace(",", "")?.trim()?.toDoubleOrNull() }
    }
}
