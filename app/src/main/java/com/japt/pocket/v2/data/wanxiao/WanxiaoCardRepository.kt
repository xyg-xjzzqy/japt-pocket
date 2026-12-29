package com.japt.pocket.v2.data.wanxiao

import android.os.Build
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.TransportFailure
import com.japt.pocket.v2.core.network.WebHttp
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.core.crypto.WanxiaoCrypto
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.controlplane.ControlPlaneGateway
import com.japt.pocket.v2.domain.controlplane.ControlPlaneModuleIds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToLong

/** 当前真机的 Android 设备画像；JVM 单测走 WanxiaoSmsProtocol.deviceProfile 的显式入参。 */
private fun runtimeDeviceProfile(): WanxiaoDeviceProfile =
    WanxiaoSmsProtocol.deviceProfile(Build.MODEL, Build.VERSION.RELEASE, Build.ID)

/** 仓库代次已变化（退出/换号/新登录取代旧操作）时抛出的取消异常，调用方不得把旧结果写回状态。 */
internal class StaleSessionException(
    message: String = "会话已变更，旧请求结果已丢弃",
) : CancellationException(message)

/**
 * 完美校园校园卡纯原生仓库（`server.59wanmei.com/YKT_Interface/xyk`）：
 * - 实时读取 `XYK_BASE_INFO`（主钱包余额 + 补助余额 + 卡状态 + 学号/卡号）与 `XYK_TRADE_DETAIL`（近两个月消费与充值流水）；
 * - 支持「短信验证码登录」与「密码登录（AES-256-GCM 本地加密托管）」双方式；
 * - 所有写回（token / enabled / connected / 缓存）都绑定 CAS 账号代次 + 本仓库 generation + 手机号，
 *   网络前后均校验；退出/换号/CAS 变化会先使代次失效并取消在途请求，旧结果一律丢弃。
 * - 缓存按完美校园手机号哈希隔离，登录新会话先清旧快照，不再用上一份快照回填缺字段。
 */
@Singleton
class WanxiaoCardRepository @Inject constructor(
    @WebHttp private val baseHttp: OkHttpClient,
    private val cacheStore: EncryptedCacheStore,
    private val tokenStore: TokenStore,
    private val authSession: AuthSessionController,
    private val controlPlane: ControlPlaneGateway,
) {
    internal constructor(
        baseHttp: OkHttpClient,
        cacheStore: EncryptedCacheStore,
        tokenStore: TokenStore,
        authSession: AuthSessionController,
    ) : this(baseHttp, cacheStore, tokenStore, authSession, ControlPlaneGateway.PASS_THROUGH)
    private data class SessionLease(
        val casEpoch: Long,
        val generation: Long,
        val account: String,
    ) {
        fun cacheTag(): String = accountTagFor(account)
    }

    private val stateLock = Any()
    private val stateMutex = Mutex()
    private val authMutex = Mutex()
    private val smsStore = SmsPendingStore()
    private val inFlightCalls: MutableSet<Call> = ConcurrentHashMap.newKeySet()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var generation: Long = 0L

    @Volatile
    private var knownCasEpoch: Long = authSession.currentCasAccountEpoch()

    private val activeCacheTag = MutableStateFlow<String?>(null)
    val activeAccountTag: StateFlow<String?> = activeCacheTag.asStateFlow()

    private val _connected = MutableStateFlow(false)
    val sessionConnected: StateFlow<Boolean> = _connected.asStateFlow()

    init {
        // 加密偏好的首次解密可能在 Keystore/Tink 上耗时，不放在 Hilt 构造首页 ViewModel 的主线程。
        val genAtStart = generation
        cleanupScope.launch {
            val tag = initialActiveTag()
            val connected = computeHasSession()
            synchronized(stateLock) {
                if (generation == genAtStart && knownCasEpoch == authSession.currentCasAccountEpoch()) {
                    activeCacheTag.value = tag
                    _connected.value = connected
                }
            }
        }
        // 在单例作用域直接监听 CAS 账号代次变化：即使 CardViewModel/CampusCodeViewModel 未存活，
        // 退出 CAS 或切换校园账号也立即清除本地完美校园凭据，防止重启后旧账号复活。
        cleanupScope.launch {
            authSession.casAccountEpoch.collect { epoch ->
                if (epoch != knownCasEpoch) {
                    runCatching { reconcileCasEpoch() }
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeSnapshot(): Flow<CachedSnapshot<WanxiaoCardSnapshot>?> =
        activeCacheTag.flatMapLatest { tag ->
            if (tag == null) {
                flowOf(null)
            } else {
                cacheStore.observe(cacheKeyForTag(tag), WanxiaoCardSnapshot.serializer())
            }
        }

    suspend fun getSnapshot(): WanxiaoCardSnapshot? {
        reconcileCasEpoch()
        val tag = activeCacheTag.value ?: return null
        return cacheStore.get(cacheKeyForTag(tag), WanxiaoCardSnapshot.serializer())?.value
    }

    /** ViewModel 观察到 CAS 账号代次变化时调用：立即废弃旧会话、取消在途请求并清理旧缓存。 */
    suspend fun onCasAccountChanged() {
        reconcileCasEpoch()
    }

    fun hasLoginSession(): Boolean {
        syncCasEpoch()
        return _connected.value
    }

    /** 当前已绑定的完美校园账号隔离标识（手机号哈希），未绑定时返回 null。 */
    fun currentAccountTag(): String? {
        syncCasEpoch()
        return activeCacheTag.value ?: synchronized(stateLock) { newLeaseLocked()?.cacheTag() }
    }

    /**
     * 获取当前有效的完美校园会话 token（供吉职码等虚拟卡业务复用同一完美校园登录态）。
     * 若 [forceRenew] 为 true 或本地 token 为空，且已开启密码自动续期，则静默重登一次。
     */
    suspend fun acquireActiveToken(forceRenew: Boolean = false): String = withContext(Dispatchers.IO) {
        reconcileCasEpoch()
        val lease = synchronized(stateLock) { newLeaseLocked() }
            ?: throw AppError.ReLoginRequired("请先绑定完美校园账号后使用吉职码")
        if (!lease.isValid()) throw StaleSessionException()
        if (!forceRenew) {
            val existing = tokenStore.getSecret(SEC_WANXIAO_TOKEN)?.trim().orEmpty()
            if (existing.isNotBlank()) return@withContext existing
        }
        val failedToken = tokenStore.getSecret(SEC_WANXIAO_TOKEN)?.trim()
        trySilentReLogin(lease, failedToken = failedToken) ?: run {
            if (!lease.isValid()) throw StaleSessionException()
            throw AppError.ReLoginRequired("完美校园登录态已失效，请重新验证登录")
        }
    }

    fun savedPhoneHint(): String {
        syncCasEpoch()
        return tokenStore.getSecret(SEC_WANXIAO_PHONE).orEmpty()
    }

    fun hasSavedPassword(): Boolean {
        syncCasEpoch()
        return !tokenStore.getSecret(SEC_WANXIAO_PASSWORD).isNullOrBlank()
    }

    suspend fun sendSmsCode(phone: String): String = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        if (cleanPhone.length != 11) {
            throw AppError.Parse("请输入 11 位完美校园手机号")
        }
        reconcileCasEpoch()
        val ticket = smsStore.beginRequest()
        val genAtStart = generation
        val epochAtStart = authSession.currentCasAccountEpoch()
        val profile = runtimeDeviceProfile()
        val (sessionId, appKey) = exchangeSessionKey(profile)
        if (!stillCurrent(genAtStart, epochAtStart)) throw StaleSessionException()
        val payload = buildSmsSendPayload(getOrCreateDeviceId(), cleanPhone)
        val sendResult = postSmsWithHostFallback(
            endpoints = WanxiaoSmsProtocol.sendEndpoints(),
            sessionId = sessionId,
            appKey = appKey,
            plainJson = payload,
            errPrefix = "完美校园短信发送失败",
            userAgent = profile.userAgent,
        )
        val respObj = sendResult.response
        val outcome = WanxiaoSmsProtocol.evaluateBusiness(respObj, "完美校园验证码发送失败，请稍后重试")
        val msg = outcome.message.orEmpty()
        if (!outcome.ok) {
            throw AppError.Parse(outcome.message ?: "完美校园验证码发送失败，请稍后重试")
        }
        val accepted: Boolean
        val stale: Boolean
        synchronized(stateLock) {
            stale = generation != genAtStart || knownCasEpoch != epochAtStart ||
                authSession.currentCasAccountEpoch() != epochAtStart
            accepted = !stale && smsStore.commit(ticket, cleanPhone, sessionId, appKey, sendResult.host)
        }
        if (stale) throw StaleSessionException()
        // accepted=false 且非 stale：本请求先发起但被更新的发送请求取代，不得覆盖新 pending；
        // 仍返回发送结果文案供 UI 使用，但后续登录只会使用较新的 pending。
        msg.ifBlank { "短信验证码已发送，请注意查收" }
    }

    suspend fun loginWithSms(phone: String, smsCode: String): WanxiaoCardSnapshot = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        val cleanCode = smsCode.trim()
        if (cleanPhone.length != 11 || cleanCode.length < 4) {
            throw AppError.Parse("请输入 11 位手机号与短信验证码")
        }
        reconcileCasEpoch()
        val pending = smsStore.usable(cleanPhone)
            ?: throw AppError.Parse("请先点击「获取验证码」后再登录")
        val (casEpoch, gen) = beginExplicitLogin()
        val profile = runtimeDeviceProfile()
        val loginArgsJson = buildSmsLoginPayload(getOrCreateDeviceId(), cleanPhone, cleanCode, profile)
        val loginResult = postSmsWithHostFallback(
            endpoints = WanxiaoSmsProtocol.loginEndpoints(pending.endpointHost),
            sessionId = pending.sessionId,
            appKey = pending.appKey,
            plainJson = loginArgsJson,
            errPrefix = "完美校园短信登录请求失败",
            userAgent = profile.userAgent,
        )
        val loginObj = loginResult.response
        val outcome = WanxiaoSmsProtocol.evaluateBusiness(loginObj, "短信验证码错误或已失效，请重新核对")
        if (!outcome.ok) {
            throw AppError.Parse(outcome.message ?: "短信验证码错误或已失效，请重新核对")
        }
        try {
            // 成功应答必须可解密并含 user.token；但授权仍用本次握手 session，保持既有 YKT 约定。
            WanxiaoSmsProtocol.parseSmsLoginUserToken(loginObj, pending.appKey)
        } catch (e: WanxiaoSmsProtocolException) {
            throw AppError.Parse(e.message ?: "完美校园短信登录响应异常，请重新获取验证码", e.cause)
        }
        val committed = commitNewSession(
            casEpoch = casEpoch,
            generationAtStart = gen,
            cleanPhone = cleanPhone,
            token = pending.sessionId,
            passwordToStore = null,
            overridePassword = false,
            clearPasswordIfPhoneChanged = true,
        )
        if (!committed) {
            throw AppError.Business("登录会话已被新的操作取代，请重试")
        }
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
        reconcileCasEpoch()
        val (casEpoch, gen) = beginExplicitLogin()
        val sessionId = authenticateByPassword(cleanPhone, password)
        val committed = commitNewSession(
            casEpoch = casEpoch,
            generationAtStart = gen,
            cleanPhone = cleanPhone,
            token = sessionId,
            passwordToStore = if (saveForAutoRenew) password else null,
            overridePassword = true,
            clearPasswordIfPhoneChanged = false,
        )
        if (!committed) {
            throw AppError.Business("登录会话已被新的操作取代，请重试")
        }
        refreshCard()
    }

    suspend fun logout() {
        var tags: Set<String> = emptySet()
        synchronized(stateLock) {
            generation += 1L
            smsStore.clear()
            tags = collectAndClearSessionLocked()
            cancelCallsLocked()
        }
        stateMutex.withLock {
            clearCachesForTags(tags)
        }
    }

    /**
     * 刷新完美校园实时校园卡余额与近两个月交易流水：
     * 若当前 token 失效且本地加密托管了完美校园密码，会自动静默重登并无感重试一次。
     * 静默重登仅在 CAS 代次、仓库 generation 与账号均未变化时提交结果。
     */
    suspend fun refreshCard(): WanxiaoCardSnapshot = withContext(Dispatchers.IO) {
        reconcileCasEpoch()
        val lease = synchronized(stateLock) { newLeaseLocked() }
            ?: throw AppError.ReLoginRequired("请先绑定完美校园账号以同步校园卡实时余额")
        if (!lease.isValid()) throw StaleSessionException()
        var token = tokenStore.getSecret(SEC_WANXIAO_TOKEN)?.trim().orEmpty()
        if (token.isBlank()) {
            token = trySilentReLogin(lease, failedToken = "") ?: run {
                if (!lease.isValid()) throw StaleSessionException()
                throw AppError.ReLoginRequired("请先绑定完美校园账号以同步校园卡实时余额")
            }
        }
        try {
            fetchAndPersist(token, lease)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError.ReLoginRequired) {
            if (!lease.isValid()) throw StaleSessionException()
            val fresh = trySilentReLogin(lease, failedToken = token) ?: run {
                if (!lease.isValid()) throw StaleSessionException()
                throw e
            }
            fetchAndPersist(fresh, lease)
        }
    }

    private suspend fun trySilentReLogin(lease: SessionLease, failedToken: String? = null): String? = authMutex.withLock {
        val phone = tokenStore.getSecret(SEC_WANXIAO_PHONE)?.trim().orEmpty()
        val password = tokenStore.getSecret(SEC_WANXIAO_PASSWORD).orEmpty()
        if (phone.length != 11 || password.isBlank() || phone != lease.account) return@withLock null
        if (!lease.isValid()) return@withLock null
        // 并发静默续期去重：若前一协程已签发新 token，直接复用，避免单会话互踢。
        val currentToken = tokenStore.getSecret(SEC_WANXIAO_TOKEN)?.trim().orEmpty()
        if (currentToken.isNotBlank() && !failedToken.isNullOrBlank() && currentToken != failedToken) {
            return@withLock currentToken
        }
        val fresh = runCatching { authenticateByPassword(phone, password) }.getOrNull()
            ?: return@withLock null
        val committed = synchronized(stateLock) {
            if (!lease.isValid()) {
                false
            } else {
                tokenStore.putSecret(SEC_WANXIAO_TOKEN, fresh)
                tokenStore.putSecret(SEC_WANXIAO_CARD_ENABLED, "1")
                _connected.value = true
                true
            }
        }
        if (committed) fresh else null
    }

    private fun authenticateByPassword(cleanPhone: String, password: String): String {
        val profile = runtimeDeviceProfile()
        val (sessionId, appKey) = exchangeSessionKey(profile)
        val pwList = WanxiaoCrypto.encryptPasswordChars(password, appKey)
        val loginArgsJson = buildPasswordLoginPayload(getOrCreateDeviceId(), cleanPhone, pwList, profile)
        val loginObj = postEncryptedWanxiao(
            url = URL_LOGIN,
            sessionId = sessionId,
            appKey = appKey,
            plainJson = loginArgsJson,
            errPrefix = "完美校园密码登录失败",
            userAgent = profile.userAgent,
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

    private suspend fun fetchAndPersist(token: String, lease: SessionLease): WanxiaoCardSnapshot {
        if (!lease.isValid()) throw StaleSessionException()
        val diag = mutableListOf<String>()

        // 先执行核心余额查询兼作会话鉴权门控：若 token 已失效立刻触发静默续签，不再白白浪费 WX_BASE_INFO。
        val baseRaw = postXyk(token, "XYK_BASE_INFO", "{}")
        if (!lease.isValid()) throw StaleSessionException()
        if (isAuthExpiredResponse(baseRaw)) {
            throw AppError.ReLoginRequired("完美校园登录态已失效，请重新验证登录")
        }
        val baseInfo = parseXykBaseInfo(baseRaw)
        diag += "XYK_BASE_INFO：总余额 ¥${"%.2f".format(baseInfo.totalBalance)}（主钱包 ¥${"%.2f".format(baseInfo.mainFare)} + 补助 ¥${"%.2f".format(baseInfo.subsidyFare)}，状态 ${baseInfo.cardStatus}）"

        // 第二阶段并发拉取补充个人信息 + 近两个月交易流水（4 RTT → 2 RTT）。
        val (wxInfo, wxDiag, trades, tradeDiags) = coroutineScope {
            val wxTask = async(Dispatchers.IO) {
                try {
                    if (!lease.isValid()) throw StaleSessionException()
                    val raw = postXyk(token, "WX_BASE_INFO", "{}")
                    if (!lease.isValid()) throw StaleSessionException()
                    parseWxBaseInfo(raw) to null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    null to "WX_BASE_INFO：${e.message?.take(60) ?: "跳过"}"
                }
            }
            val fmt = DateTimeFormatter.ISO_LOCAL_DATE
            val today = LocalDate.now()
            val curYm = YearMonth.from(today)
            val prevYm = curYm.minusMonths(1)
            val ranges = listOf(
                curYm.atDay(1).format(fmt) to today.format(fmt),
                prevYm.atDay(1).format(fmt) to prevYm.atEndOfMonth().format(fmt),
            )
            val rangeTasks = ranges.map { (begin, end) ->
                async(Dispatchers.IO) {
                    val result = collectTradePages { beginIndex, count ->
                        if (!lease.isValid()) throw StaleSessionException()
                        val param = buildTradeDetailParam(begin, end, beginIndex, count)
                        val raw = postXyk(token, "XYK_TRADE_DETAIL", param)
                        if (!lease.isValid()) throw StaleSessionException()
                        if (isAuthExpiredResponse(raw)) {
                            throw AppError.ReLoginRequired("完美校园登录态已失效，请重新验证登录")
                        }
                        parseTradeDetail(raw)
                    }
                    val limitNote = if (result.reachedPageLimit) "，已达 $TRADE_DETAIL_MAX_PAGES 页上限" else ""
                    result.items to "XYK_TRADE_DETAIL($begin~$end)：${result.items.size} 笔（${result.pagesFetched} 页$limitNote）"
                }
            }
            val (parsedWx, wxNote) = wxTask.await()
            val rangeResults = rangeTasks.awaitAll()
            val mergedTrades = mergeRecentTrades(rangeResults.flatMap { it.first })
            Quad(parsedWx, wxNote, mergedTrades, rangeResults.map { it.second })
        }
        if (wxDiag != null) diag += wxDiag
        diag += tradeDiags
        if (!lease.isValid()) throw StaleSessionException()
        val phone = lease.account
        val snap = WanxiaoCardSnapshot(
            totalBalance = baseInfo.totalBalance,
            mainFare = baseInfo.mainFare,
            subsidyFare = baseInfo.subsidyFare,
            cardStatus = baseInfo.cardStatus,
            cardNo = baseInfo.cardNo,
            studentId = baseInfo.studentId.ifBlank { wxInfo?.studentId.orEmpty() },
            userName = baseInfo.userName.ifBlank { wxInfo?.userName.orEmpty() },
            schoolName = wxInfo?.schoolName.orEmpty(),
            validUntil = baseInfo.validUntil,
            phoneMasked = maskPhone(phone),
            autoRenewEnabled = hasSavedPassword(),
            transactions = trades,
            diagnostic = diag.joinToString("\n"),
        )
        val tag = lease.cacheTag()
        stateMutex.withLock {
            if (!lease.isValid()) throw StaleSessionException()
            val previousPersistedTag = tokenStore.getSecret(SEC_WANXIAO_CACHE_TAG)
                ?.takeIf { it.isNotBlank() && it != tag }
            cacheStore.put(cacheKeyForTag(tag), AuthKind.CAS, snap, WanxiaoCardSnapshot.serializer())
            if (!lease.isValid()) {
                // 落盘期间发生退出/换号：立刻撤销刚写入的旧结果；随后抛出取消，调用方不得更新 UI。
                runCatching { cacheStore.clearKey(cacheKeyForTag(tag)) }
                throw StaleSessionException()
            }
            tokenStore.putSecret(SEC_WANXIAO_CACHE_TAG, tag)
            if (previousPersistedTag != null) {
                runCatching { cacheStore.clearKey(cacheKeyForTag(previousPersistedTag)) }
            }
        }
        return snap
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    private fun postXyk(token: String, method: String, paramJson: String): String {
        var lastErr: Throwable? = null
        val xykUrls = listOf(
            controlPlane.endpoint(ControlPlaneModuleIds.WANXIAO_CARD, "xykPrimary", URL_XYK_59WANMEI),
            controlPlane.endpoint(ControlPlaneModuleIds.WANXIAO_CARD, "xykFallback", URL_XYK_17WANXIAO),
        ).distinct()
        for (url in xykUrls) {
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
            val call = baseHttp.newCall(req)
            inFlightCalls.add(call)
            try {
                call.execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw AppError.Server(resp.code, "完美校园 $method 请求失败（HTTP ${resp.code}）")
                    }
                    return text
                }
            } catch (e: IOException) {
                lastErr = e
                if (call.isCanceled()) break
            } finally {
                inFlightCalls.remove(call)
            }
        }
        throw AppError.Network("无法连接完美校园校园卡服务：${lastErr?.message ?: "网络异常"}", lastErr)
    }

    private fun exchangeSessionKey(profile: WanxiaoDeviceProfile): Pair<String, String> {
        val rsa = WanxiaoCrypto.generateRsa1024()
        val exBody = buildJsonObject { put("key", rsa.publicKeyBase64) }.toString()
        val exReq = Request.Builder()
            .url(URL_EXCHANGE_KEY)
            .header("User-Agent", profile.userAgent)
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
        userAgent: String,
    ): JsonObject {
        val encryptedData = WanxiaoCrypto.des3EncryptBase64(plainJson, appKey)
        val uploadJson = buildJsonObject {
            put("session", sessionId)
            put("data", encryptedData)
        }.toString()
        val sign = WanxiaoCrypto.sha256Hex(uploadJson)
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("campusSign", sign)
            .post(uploadJson.toRequestBody(JSON_MEDIA))
            .build()
        val raw = executeText(req, errPrefix)
        return runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: throw AppError.Parse("$errPrefix：返回非 JSON 格式")
    }

    private data class SmsHttpResult(
        val host: String,
        val response: JsonObject,
    )

    /**
     * 仅在请求确定尚未发送、或主域名明确没有路由时切换备用域名。
     * 一旦收到业务 JSON（无论成功或限流/验证码错误）立即返回；读超时等结果不明的传输失败也不重放，
     * 避免同一条验证码请求被重复受理。
     */
    private fun postSmsWithHostFallback(
        endpoints: List<WanxiaoSmsEndpoint>,
        sessionId: String,
        appKey: String,
        plainJson: String,
        errPrefix: String,
        userAgent: String,
    ): SmsHttpResult {
        var lastError: AppError? = null
        endpoints.forEachIndexed { index, endpoint ->
            try {
                val response = postEncryptedWanxiao(
                    url = endpoint.url,
                    sessionId = sessionId,
                    appKey = appKey,
                    plainJson = plainJson,
                    errPrefix = errPrefix,
                    userAgent = userAgent,
                )
                return SmsHttpResult(endpoint.host, response)
            } catch (e: AppError) {
                lastError = e
                val failure = when (e) {
                    is AppError.Server -> WanxiaoSmsProtocol.classifyHttpFailure(e.code)
                    is AppError.Network -> WanxiaoSmsProtocol.classifyNetworkFailure(e.cause)
                    else -> SmsAttemptFailure.AMBIGUOUS_OR_REJECTED
                }
                if (!WanxiaoSmsProtocol.shouldTryNext(index, failure)) throw e
            }
        }
        throw lastError ?: AppError.Network("$errPrefix：完美校园登录服务暂不可用")
    }

    private fun executeText(req: Request, errPrefix: String): String {
        val call = baseHttp.newCall(req)
        inFlightCalls.add(call)
        try {
            call.execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw AppError.Server(r.code, "$errPrefix（HTTP ${r.code}）")
                return text
            }
        } catch (e: IOException) {
            throw AppError.Network("$errPrefix：${TransportFailure.userReason(e)}", e)
        } finally {
            inFlightCalls.remove(call)
        }
    }

    private suspend fun beginExplicitLogin(): Pair<Long, Long> {
        reconcileCasEpoch()
        val epoch = authSession.currentCasAccountEpoch()
        val gen: Long
        val oldCalls: List<Call>
        val oldTags: Set<String>?
        synchronized(stateLock) {
            oldTags = casEpochResetLocked(epoch)
            generation += 1L
            gen = generation
            oldCalls = inFlightCalls.toList()
            inFlightCalls.clear()
        }
        oldCalls.forEach { runCatching { it.cancel() } }
        if (oldTags != null) {
            stateMutex.withLock { clearCachesForTags(oldTags!!) }
        }
        return epoch to gen
    }

    private suspend fun commitNewSession(
        casEpoch: Long,
        generationAtStart: Long,
        cleanPhone: String,
        token: String,
        passwordToStore: String?,
        overridePassword: Boolean,
        clearPasswordIfPhoneChanged: Boolean,
    ): Boolean {
        var committed = false
        val tags = linkedSetOf<String>()
        stateMutex.withLock {
            synchronized(stateLock) {
                val currentEpoch = authSession.currentCasAccountEpoch()
                if (generationAtStart != generation || casEpoch != knownCasEpoch || currentEpoch != casEpoch) {
                    return@synchronized
                }
                val prevPhone = tokenStore.getSecret(SEC_WANXIAO_PHONE)?.trim()
                val newTag = accountTagFor(cleanPhone)
                activeCacheTag.value?.let { tags += it }
                tokenStore.getSecret(SEC_WANXIAO_CACHE_TAG)?.takeIf { it.isNotBlank() }?.let { tags += it }
                // 新会话不复用同一账号上一次登录留下的快照。
                tags += newTag
                smsStore.clear()
                tokenStore.putSecret(SEC_WANXIAO_TOKEN, token)
                tokenStore.putSecret(SEC_WANXIAO_PHONE, cleanPhone)
                when {
                    overridePassword -> tokenStore.putSecret(SEC_WANXIAO_PASSWORD, passwordToStore)
                    clearPasswordIfPhoneChanged && prevPhone != null && prevPhone != cleanPhone ->
                        tokenStore.putSecret(SEC_WANXIAO_PASSWORD, null)
                }
                tokenStore.putSecret(SEC_WANXIAO_CARD_ENABLED, "1")
                tokenStore.putSecret(SEC_WANXIAO_CACHE_TAG, newTag)
                activeCacheTag.value = newTag
                _connected.value = true
                committed = true
            }
            if (committed) {
                clearCachesForTags(tags)
            }
        }
        return committed
    }

    /** 使当前会话凭据、内存连接态、缓存归属失效；调用方持有 [stateLock] 并负责随后取消请求/清缓存。 */
    private fun collectAndClearSessionLocked(): Set<String> {
        val tags = linkedSetOf<String>()
        activeCacheTag.value?.let { tags += it }
        tokenStore.getSecret(SEC_WANXIAO_CACHE_TAG)?.takeIf { it.isNotBlank() }?.let { tags += it }
        activeCacheTag.value = null
        tags.forEach { tag ->
            if (tag.isNotBlank()) tokenStore.putSecret("wanxiao_vcard_device_$tag", null)
        }
        tokenStore.putSecret(SEC_WANXIAO_TOKEN, null)
        tokenStore.putSecret(SEC_WANXIAO_PASSWORD, null)
        tokenStore.putSecret(SEC_WANXIAO_CARD_ENABLED, null)
        tokenStore.putSecret(SEC_WANXIAO_PHONE, null)
        tokenStore.putSecret(SEC_WANXIAO_CACHE_TAG, null)
        _connected.value = false
        return tags
    }

    /**
     * 检测 CAS 账号代次变化；若变化则推进仓库 generation、清空本仓库凭据、连接态与 pending 验证码。
     * 返回需要清理的缓存 tag 集合；未变化返回 null。调用方持有 [stateLock]。
     */
    private fun casEpochResetLocked(nowEpoch: Long): Set<String>? {
        if (nowEpoch == knownCasEpoch) return null
        knownCasEpoch = nowEpoch
        generation += 1L
        smsStore.clear()
        val tags = collectAndClearSessionLocked()
        cancelCallsLocked()
        return tags
    }

    private fun cancelCallsLocked() {
        val calls = inFlightCalls.toList()
        inFlightCalls.clear()
        calls.forEach { runCatching { it.cancel() } }
    }

    /** 非挂起入口（observe/hasLoginSession）使用：检测到代次变化后异步清理旧缓存。 */
    private fun syncCasEpoch(): Boolean {
        val now = authSession.currentCasAccountEpoch()
        if (now == knownCasEpoch) return false
        val tags = synchronized(stateLock) { casEpochResetLocked(now) } ?: return false
        cleanupScope.launch {
            stateMutex.withLock { clearCachesForTags(tags) }
        }
        return true
    }

    private suspend fun reconcileCasEpoch(): Boolean {
        val now = authSession.currentCasAccountEpoch()
        if (now == knownCasEpoch) return false
        val tags = synchronized(stateLock) { casEpochResetLocked(now) } ?: return false
        stateMutex.withLock { clearCachesForTags(tags) }
        return true
    }

    private suspend fun clearCachesForTags(tags: Set<String>) {
        runCatching { cacheStore.clearKey(CACHE_KEY) }
        tags.forEach { tag ->
            if (tag.isNotBlank()) runCatching { cacheStore.clearKey(cacheKeyForTag(tag)) }
        }
    }

    private fun stillCurrent(genAtStart: Long, epochAtStart: Long): Boolean =
        generation == genAtStart &&
            knownCasEpoch == epochAtStart &&
            authSession.currentCasAccountEpoch() == epochAtStart

    private fun newLeaseLocked(): SessionLease? {
        val enabled = tokenStore.getSecret(SEC_WANXIAO_CARD_ENABLED) == "1"
        val phone = tokenStore.getSecret(SEC_WANXIAO_PHONE)?.trim().orEmpty()
        if (!enabled || phone.isBlank()) return null
        return SessionLease(casEpoch = knownCasEpoch, generation = generation, account = phone)
    }

    private fun SessionLease.isValid(): Boolean {
        if (generation != this@WanxiaoCardRepository.generation) return false
        if (casEpoch != knownCasEpoch) return false
        if (authSession.currentCasAccountEpoch() != casEpoch) return false
        if (tokenStore.getSecret(SEC_WANXIAO_CARD_ENABLED) != "1") return false
        if (tokenStore.getSecret(SEC_WANXIAO_PHONE)?.trim() != account) return false
        return true
    }

    private fun initialActiveTag(): String? {
        val enabled = tokenStore.getSecret(SEC_WANXIAO_CARD_ENABLED) == "1"
        if (!enabled) return null
        val phone = tokenStore.getSecret(SEC_WANXIAO_PHONE)?.trim().orEmpty()
        if (phone.isBlank()) return null
        val hasToken = !tokenStore.getSecret(SEC_WANXIAO_TOKEN).isNullOrBlank()
        val hasCred = !tokenStore.getSecret(SEC_WANXIAO_PASSWORD).isNullOrBlank()
        return if (hasToken || hasCred) accountTagFor(phone) else null
    }

    private fun computeHasSession(): Boolean {
        val enabled = tokenStore.getSecret(SEC_WANXIAO_CARD_ENABLED) == "1"
        val hasToken = !tokenStore.getSecret(SEC_WANXIAO_TOKEN).isNullOrBlank()
        val hasCred = !tokenStore.getSecret(SEC_WANXIAO_PHONE).isNullOrBlank() &&
            !tokenStore.getSecret(SEC_WANXIAO_PASSWORD).isNullOrBlank()
        return enabled && (hasToken || hasCred)
    }

    @Synchronized
    private fun getOrCreateDeviceId(): String {
        val saved = tokenStore.getSecret(SEC_WANXIAO_DEVICE_ID)
        WanxiaoSmsProtocol.canonicalDeviceId(saved)?.let { return it }
        // 旧版本写入了 16 位截断随机串；它既不是规范 UUID，也与官方设备标识格式不一致。
        // 首次升级后迁移为规范 UUID 并固定保存，后续发码/登录始终复用同一个值。
        val fresh = WanxiaoSmsProtocol.newDeviceId()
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
        private const val SEC_WANXIAO_CACHE_TAG = "wanxiao_card_cache_tag"

        /** 账号 -> 缓存 key 的稳定哈希 tag，避免手机号明文出现在缓存键中，同时保证账号间严格隔离。 */
        internal fun accountTagFor(phone: String): String =
            WanxiaoCrypto.sha256Hex("wanxiao-card:${phone.trim()}").take(24)

        internal fun cacheKeyForTag(tag: String): String = "${CACHE_KEY}_$tag"

        private const val WANXIAO_VERSION = 10583101
        private const val WANXIAO_UA =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/127.0.0.0 Mobile Safari/537.36 Wanxiao/5.8.6"
        /** 完美校园流水接口的既有分页参数：beginIndex=0,count=30；按 0 基偏移量顺序翻页。 */
        internal const val TRADE_DETAIL_PAGE_SIZE = 30
        /** 每个月份区间最多翻 10 页（300 笔），防止服务端分页异常时无界请求。 */
        internal const val TRADE_DETAIL_MAX_PAGES = 10

        internal data class TradePagingResult(
            val items: List<WanxiaoCardTransaction>,
            val pagesFetched: Int,
            val reachedPageLimit: Boolean,
        )

        internal fun buildTradeDetailParam(
            beginDate: String,
            endDate: String,
            beginIndex: Int,
            count: Int,
        ): String = buildJsonObject {
            put("beginDate", beginDate)
            put("endDate", endDate)
            put("beginIndex", beginIndex)
            put("count", count)
        }.toString()

        /**
         * 有界顺序翻页（纯逻辑，便于单测）：
         * - 首次 beginIndex=0，之后按服务端已返回的原始条数递增；
         * - 空页、返回少于 pageSize 的短页、重复页（整页 id 序列重复或整页均无新 id）立即停止；
         * - 最多请求 maxPages 页，达到上限后标记 reachedPageLimit，供诊断显式暴露截断风险。
         *
         * 依据：现有请求固定发送 beginIndex=0,count=30，响应只有 body._result 与 data/list，
         * 现有样本与解析器均未暴露可靠的总数字段，因此仅以页大小/空页/重复页/页数上限作为停止信号，
         * 不猜测未证实的总数或越界参数。
         */
        internal fun collectTradePages(
            pageSize: Int = TRADE_DETAIL_PAGE_SIZE,
            maxPages: Int = TRADE_DETAIL_MAX_PAGES,
            fetchPage: (beginIndex: Int, count: Int) -> List<WanxiaoCardTransaction>,
        ): TradePagingResult {
            require(pageSize > 0) { "pageSize must be positive" }
            require(maxPages > 0) { "maxPages must be positive" }
            val items = mutableListOf<WanxiaoCardTransaction>()
            val seenIds = HashSet<String>()
            val seenPages = HashSet<List<String>>()
            var beginIndex = 0
            var pages = 0
            var reachedLimit = false
            while (pages < maxPages) {
                val page = fetchPage(beginIndex, pageSize)
                pages += 1
                if (page.isEmpty()) break
                val pageIds = page.map { it.id }
                val hasNewId = pageIds.any { it !in seenIds }
                // 服务端忽略 beginIndex 重复返回同一页，或整页都是已见流水：停止，避免重复累积与死循环。
                if (!seenPages.add(pageIds) || !hasNewId) break
                items += page
                seenIds += pageIds
                if (page.size < pageSize) break
                beginIndex += page.size
                if (pages == maxPages) reachedLimit = true
            }
            return TradePagingResult(
                items = items,
                pagesFetched = pages,
                reachedPageLimit = reachedLimit,
            )
        }

        internal fun mergeRecentTrades(
            collected: List<WanxiaoCardTransaction>,
        ): List<WanxiaoCardTransaction> = collected
            .distinctBy { it.id }
            .sortedByDescending { it.timeText }
            .take(50)

        // 密钥协商沿用当前已可用的 server.17wanxiao.com；短信/短信登录主端点改成与近期可用客户端
        // 一致的 app.17wanxiao.com，旧 app.59wanmei.com 只在确定请求尚未送达时兜底。
        internal const val URL_EXCHANGE_KEY = "https://server.17wanxiao.com/campus/cam_iface46/exchangeSecretkey.action"
        internal const val URL_LOGIN = "https://app.59wanmei.com/campus/cam_iface46/loginnew.action"
        internal const val URL_SEND_SMS = "https://app.17wanxiao.com/campus/cam_iface46/gainMatrixCaptcha543.action"
        internal const val URL_SMS_LOGIN = "https://app.17wanxiao.com/campus/cam_iface46/registerUsersByTelAndLoginNew.action"
        private const val URL_XYK_59WANMEI = "https://server.59wanmei.com/YKT_Interface/xyk"
        private const val URL_XYK_17WANXIAO = "https://server.17wanxiao.com/YKT_Interface/xyk"

        /**
         * 当前验证码前置接口的请求体。是否受理必须结合业务码 code_ 判断，
         * HTTP 200 或仅 result_=true 都不代表短信平台已受理。
         */
        internal fun buildSmsSendPayload(deviceId: String, phone: String): String =
            WanxiaoSmsProtocol.buildSmsSendPayload(deviceId, phone)

        /**
         * 短信登录必须上报当前真机的清洗后型号，与同一会话密钥协商/发码/登录请求的 UA 保持一致；
         * 不再硬编码与设备不符的 LGE-AN10。短信登录不携带密码登录专用的 type 字段。
         */
        internal fun buildSmsLoginPayload(
            deviceId: String,
            phone: String,
            code: String,
            profile: WanxiaoDeviceProfile = runtimeDeviceProfile(),
        ): String = WanxiaoSmsProtocol.buildSmsLoginPayload(deviceId, phone, code, profile)

        /** 密码登录与短信登录共用同一份真实设备画像，避免同一安装在风控侧被看成多台设备。 */
        internal fun buildPasswordLoginPayload(
            deviceId: String,
            phone: String,
            encryptedChars: List<String>,
            profile: WanxiaoDeviceProfile = runtimeDeviceProfile(),
        ): String = WanxiaoSmsProtocol.buildPasswordLoginPayload(deviceId, phone, encryptedChars, profile)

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
            if (!main.isFinite() || !subsidy.isFinite()) {
                throw AppError.Parse("完美校园校园卡余额数值异常")
            }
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
            val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                ?: throw AppError.Parse("完美校园交易流水响应格式异常")
            val outerCode = root.int("code_")
            if (outerCode != null && outerCode != 0) {
                throw AppError.Parse(
                    root.str("message_").orEmpty().ifBlank { "校园卡交易流水查询失败（code=$outerCode）" },
                )
            }
            val body = unwrapBodyObject(root) ?: root
            val innerRes = body.int("_result")
            if (innerRes != null && innerRes != 1) {
                throw AppError.Parse(
                    body.str("_message") ?: body.str("message") ?: "校园卡交易流水查询失败",
                )
            }
            val arr = (body["data"] as? JsonArray) ?: (body["list"] as? JsonArray) ?: return emptyList()

            return arr.mapIndexedNotNull { idx, el ->
                val obj = el as? JsonObject ?: return@mapIndexedNotNull null
                val rawAmt = obj.str("opfare") ?: obj.str("amount") ?: return@mapIndexedNotNull null
                val cleanAmt = rawAmt.replace("+", "").replace("-", "").replace(",", "").trim()
                val numeric = cleanAmt.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { abs(it) }
                    ?: return@mapIndexedNotNull null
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
                    balanceAfterYuan = oddFare?.takeIf { it.isFinite() }?.let { round2(it) },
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

        internal fun isWanxiaoResultOk(obj: JsonObject): Boolean =
            (obj["result_"] as? JsonPrimitive)?.contentOrNull?.equals("true", ignoreCase = true) == true

        /** 业务结果判定：仅显式 result_=true 才算成功，失败返回服务端文案或默认错误。 */
        internal fun wanxiaoFailureMessage(obj: JsonObject, fallback: String): String? =
            if (isWanxiaoResultOk(obj)) null else obj.str("message_").orEmpty().ifBlank { fallback }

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
