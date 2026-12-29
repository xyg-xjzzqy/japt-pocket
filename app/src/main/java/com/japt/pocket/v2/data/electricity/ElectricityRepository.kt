package com.japt.pocket.v2.data.electricity

import com.japt.pocket.v2.core.crypto.WanxiaoCrypto

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.MemoryCookieJar
import com.japt.pocket.v2.core.network.TransportFailure
import com.japt.pocket.v2.core.network.WebHttp
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.wanxiao.SmsPendingStore
import com.japt.pocket.v2.data.wanxiao.StaleSessionException
import com.japt.pocket.v2.domain.auth.AuthKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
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
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * 完美校园宿舍电费双引擎纯原生仓库：
 * - 主引擎「智能水电 (SWAEServlet)」：仅凭学校编码 (`customercode`) + 学号 (`account`) 调 `getbindroom` + `h5_getstuindexpage`
 *   免登录直查学号绑定的全部房间/电表（照明、空调等，自动过滤 bt=1/2 水表）与近 7 天日耗电，绝不挤掉官方完美校园 App；
 * - 辅助与兜底引擎「完美校园一次登录自动探测 + 云缴费 (h5cloud)」：
 *   1) 通过 `YKT_Interface/xyk (WX_BASE_INFO)` + 云缴费 `hostCustomerCode` 精准拿到真实学校编码与学号（绝不误用 customerId）；
 *   2) 若智能水电直接查到绑定房间，立即落盘并自动切换为「学号免登录直查」且清除完美校园登录态，不再互踢；
 *   3) 否则通过 `querySelfPayList.do` 自动找到电费 `payProId`、读取历史缴费宿舍，并支持 校区→楼栋→楼层→房间 四级联选。
 *
 * 数据隔离：配置与读数缓存按「账号 scope（CAS 账号 + 完美校园手机号）+ 模式/学校/学号/项目/房间」哈希分键；
 * 换号/换表/旧请求晚到都不会读写别的账号或别的表的数据；所有网络请求前后校验 CAS 代次 + 仓库 generation。
 */
@Singleton
class ElectricityRepository @Inject constructor(
    @WebHttp private val baseHttp: OkHttpClient,
    private val cacheStore: EncryptedCacheStore,
    private val tokenStore: TokenStore,
    private val authSession: AuthSessionController,
) {
    private data class RepoLease(
        val casEpoch: Long,
        val generation: Long,
        val scope: String,
    )

    private val stateLock = Any()
    private val stateMutex = Mutex()
    private val pendingSmsStore = SmsPendingStore()
    private val inFlightCalls: MutableSet<Call> = ConcurrentHashMap.newKeySet()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var generation: Long = 0L

    @Volatile
    private var knownCasEpoch: Long = authSession.currentCasAccountEpoch()

    @Volatile
    private var knownScope: String = ""
    private val activeScope = MutableStateFlow("")

    init {
        // 账号加密存储的首次读取放到 IO；若读取期间已发生登录/换号/对账，则以更新的代次为准。
        val genAtStart = generation
        val epochAtStart = knownCasEpoch
        cleanupScope.launch {
            val initialScope = currentScope()
            synchronized(stateLock) {
                if (generation == genAtStart &&
                    knownCasEpoch == epochAtStart &&
                    authSession.currentCasAccountEpoch() == epochAtStart
                ) {
                    knownScope = initialScope
                    activeScope.value = initialScope
                }
            }
        }
    }

    private val noRedirectHttp: OkHttpClient by lazy {
        baseHttp.newBuilder().followRedirects(false).followSslRedirects(false).build()
    }

    private fun RepoLease.isValid(): Boolean =
        generation == this@ElectricityRepository.generation &&
            casEpoch == knownCasEpoch &&
            scope == knownScope &&
            authSession.currentCasAccountEpoch() == casEpoch &&
            scope == currentScope()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeSnapshot(): Flow<ElectricitySnapshot?> =
        activeScope.flatMapLatest { scope ->
            cacheStore.observe(electricityConfigKey(scope), WanxiaoConfig.serializer())
                .flatMapLatest { configCached ->
                    val cfg = configCached?.value
                    if (cfg == null) {
                        flowOf(null)
                    } else {
                        cacheStore.observe(electricityMeterKey(scope, cfg), ElectricitySnapshot.serializer())
                            .map { meterCached ->
                                meterCached?.value?.copy(config = cfg) ?: ElectricitySnapshot(config = cfg)
                            }
                    }
                }
        }

    suspend fun getSnapshot(): ElectricitySnapshot {
        reconcileAccount()
        val scope = knownScope
        val cfg = readConfig(scope) ?: return ElectricitySnapshot()
        val stored = readStoredSnapshot(scope, cfg)
        return stored?.copy(config = cfg) ?: ElectricitySnapshot(config = cfg)
    }

    /** ViewModel 观察到 CAS 账号代次变化时调用：废弃在途请求并清理旧账号缓存。 */
    suspend fun onCasAccountChanged() {
        reconcileAccount()
    }

    fun hasCloudToken(): Boolean = !tokenStore.getSecret(SEC_WANXIAO_TOKEN).isNullOrBlank()
    fun savedPhoneHint(): String = tokenStore.getSecret(SEC_WANXIAO_PHONE).orEmpty()

    /** 自动带入当前统一身份认证账号对应的学号（与缓存归属 scope 严格一致，避免混入其它教务账号）。 */
    fun defaultStudentAccount(): String =
        tokenStore.casAccountHint?.trim()?.takeIf { it.isNotBlank() }.orEmpty()

    /**
     * 零配置自动初始化 & 旧错误编码自愈：
     * - 自动修正历史版本误抓的无效编码（如 80442）为空/默认吉职编码 3109；
     * - 若用户已在吉通登录过统一认证或教务系统，自动带入学号开启免登录智能水电直查。
     */
    suspend fun ensureAutoBootstrapped(): ElectricitySnapshot {
        reconcileAccount()
        val scope = knownScope
        val currentCfg = readConfig(scope) ?: WanxiaoConfig()
        val fixed = autoBootstrapConfig(currentCfg, defaultStudentAccount())
        if (fixed != currentCfg) {
            stateMutex.withLock {
                cacheStore.put(electricityConfigKey(scope), AuthKind.CAS, fixed, WanxiaoConfig.serializer())
            }
        }
        // 清理旧版无归属缓存键，旧快照不属于任何账号，绝不再读取。
        runCatching { cacheStore.clearKey(LEGACY_CACHE_KEY) }
        val stored = readStoredSnapshot(scope, fixed)
        return stored?.copy(config = fixed) ?: ElectricitySnapshot(config = fixed)
    }

    suspend fun saveConfig(config: WanxiaoConfig) {
        reconcileAccount()
        val scope = knownScope
        synchronized(stateLock) {
            generation += 1L
            cancelCallsLocked()
        }
        stateMutex.withLock {
            cacheStore.put(electricityConfigKey(scope), AuthKind.CAS, config, WanxiaoConfig.serializer())
        }
    }

    /** 切换当前主展示的绑定房间/表计（如寝室照明 ↔ 空调）：目标表只使用自己的读数/周用量，不继承旧表历史。 */
    suspend fun selectBoundMeter(roomVerify: String) {
        reconcileAccount()
        val scope = knownScope
        synchronized(stateLock) {
            generation += 1L
            cancelCallsLocked()
        }
        stateMutex.withLock {
            val cfg = readConfig(scope) ?: return
            if (cfg.roomVerify == roomVerify) return
            val stored = readStoredSnapshot(scope, cfg) ?: return
            val target = stored.boundMeters.firstOrNull { it.roomVerify == roomVerify } ?: return
            val now = System.currentTimeMillis()
            val timestamp = stored.updatedAtMillis.takeIf { it > 0L } ?: now
            val reading = target.remainingKwh?.takeIf { it.isFinite() }?.let { kwh ->
                ElectricityReading(
                    timestampMillis = timestamp,
                    dateKey = LocalDate.ofEpochDay(timestamp / 86_400_000L).toString(),
                    remainingKwh = kwh,
                    roomFullName = target.roomName,
                    todayUseKwh = target.todayUseKwh,
                    unitPriceYuan = target.unitPriceYuan,
                    lineStatusLabel = target.statusLabel,
                    sourceLabel = "智能水电免登录",
                )
            }
            val nextCfg = cfg.copy(
                roomVerify = target.roomVerify,
                roomDisplayName = target.roomName,
            )
            val next = ElectricitySnapshot(
                config = nextCfg,
                latest = reading,
                history = listOfNotNull(reading),
                weeklyDailyUses = target.weeklyDailyUses,
                boundMeters = stored.boundMeters,
                // 目标表的水表归属以其后续刷新结果为准，绝不沿用上一块表的 waterMeter。
                waterMeter = null,
                updatedAtMillis = timestamp,
            )
            cacheStore.put(
                electricityMeterKey(scope, nextCfg),
                AuthKind.CAS,
                next,
                ElectricitySnapshot.serializer(),
                nowMillis = timestamp,
            )
            cacheStore.put(electricityConfigKey(scope), AuthKind.CAS, nextCfg, WanxiaoConfig.serializer())
        }
    }

    fun clearCloudAuth() {
        var oldScope: String? = null
        synchronized(stateLock) {
            generation += 1L
            pendingSmsStore.clear()
            cancelCallsLocked()
            val epochNow = authSession.currentCasAccountEpoch()
            val previousScope = knownScope
            tokenStore.putSecret(SEC_WANXIAO_TOKEN, null)
            tokenStore.putSecret(SEC_WANXIAO_COOKIE, null)
            tokenStore.putSecret(SEC_WANXIAO_PHONE, null)
            val scopeNow = currentScope()
            if (previousScope != scopeNow || knownCasEpoch != epochNow) {
                oldScope = previousScope
                if (previousScope != scopeNow) oldScope = previousScope
            }
            knownCasEpoch = epochNow
            knownScope = scopeNow
            activeScope.value = scopeNow
        }
        val toClear = oldScope
        if (toClear != null) {
            cleanupScope.launch {
                stateMutex.withLock { runCatching { clearScopeCaches(toClear) } }
            }
        }
    }

    /** 发送完美校园短信验证码：并发请求按序号提交，旧请求晚到不会覆盖较新的 pending。 */
    suspend fun sendSmsCode(phone: String): String = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        if (cleanPhone.length != 11) {
            throw AppError.Parse("请输入 11 位完美校园手机号")
        }
        reconcileAccount()
        val ticket = pendingSmsStore.beginRequest()
        val genAtStart = generation
        val epochAtStart = authSession.currentCasAccountEpoch()
        val (sessionId, appKey) = exchangeSessionKey()
        if (!stillCurrent(genAtStart, epochAtStart)) throw StaleSessionException()
        val payload = buildJsonObject {
            put("action", "registAndLogin")
            put("confirm", false)
            put("deviceId", getOrCreateDeviceId())
            put("mobile", cleanPhone)
            put("requestMethod", "cam_iface46/gainMatrixCaptcha543.action")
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
        val stale: Boolean
        synchronized(stateLock) {
            stale = generation != genAtStart || knownCasEpoch != epochAtStart ||
                authSession.currentCasAccountEpoch() != epochAtStart
            if (!stale) pendingSmsStore.commit(ticket, cleanPhone, sessionId, appKey)
        }
        if (stale) throw StaleSessionException()
        msg.ifBlank { "短信验证码已发送，请注意查收" }
    }

    /** 完美校园短信验证码登录：自动识别真实学校编码、学号与绑定宿舍。 */
    suspend fun loginWithSms(phone: String, smsCode: String): WanxiaoCloudLoginResult = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        val cleanCode = smsCode.trim()
        if (cleanPhone.length != 11 || cleanCode.length < 4) {
            return@withContext WanxiaoCloudLoginResult(false, "请输入 11 位手机号与短信验证码")
        }
        reconcileAccount()
        val pending = pendingSmsStore.usable(cleanPhone)
            ?: return@withContext WanxiaoCloudLoginResult(false, "请先点击「获取验证码」后再登录")
        val (casEpoch, gen) = beginLogin()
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
            return@withContext WanxiaoCloudLoginResult(
                success = false,
                message = msg.ifBlank { "短信验证码错误或已失效，请重新核对" },
            )
        }
        completeCloudLogin(
            cleanPhone = cleanPhone,
            sessionId = pending.sessionId,
            appKey = pending.appKey,
            encryptedData = loginObj.str("data"),
            casEpoch = casEpoch,
            generationAtStart = gen,
        )
    }

    /** 完美校园账密登录：若触发新设备风控会提示并引导自动切至短信验证码登录。 */
    suspend fun loginCloud(phone: String, password: String): WanxiaoCloudLoginResult = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        if (cleanPhone.length != 11 || password.isBlank()) {
            return@withContext WanxiaoCloudLoginResult(false, "请输入 11 位完美校园手机号和密码")
        }
        reconcileAccount()
        val (casEpoch, gen) = beginLogin()
        val (sessionId, appKey) = exchangeSessionKey()
        if (!loginStillCurrent(casEpoch, gen)) throw StaleSessionException()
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
            errPrefix = "完美校园登录请求失败",
        )
        val ok = isWanxiaoResultOk(loginObj)
        val msg = loginObj.str("message_").orEmpty()
        if (!ok) {
            val needSms = msg.contains("短信") || msg.contains("验证") || msg.contains("新设备")
            return@withContext WanxiaoCloudLoginResult(
                success = false,
                message = msg.ifBlank { "完美校园登录失败，请检查手机号与密码" },
                needsSmsVerify = needSms,
            )
        }
        completeCloudLogin(
            cleanPhone = cleanPhone,
            sessionId = sessionId,
            appKey = appKey,
            encryptedData = loginObj.str("data"),
            casEpoch = casEpoch,
            generationAtStart = gen,
        )
    }

    private data class WanxiaoIdentity(
        val schoolCode: String? = null,
        val schoolName: String? = null,
        val studentAccount: String? = null,
        val customerId: String? = null,
        val diagLines: List<String> = emptyList(),
    )

    /**
     * 登录后全自动双通道探测：
     * 1. 通过 WX_BASE_INFO + getUserInfo + 云缴费隐藏域 hostCustomerCode 精准提取真实学校编码与学号；
     * 2. 优先用 (学校编码, 学号) 调用智能水电 SWAEServlet getbindroom：若命中绑定宿舍，立刻落盘电量并
     *    **自动切为免登录直查且清除完美校园登录会话**（此后不再挤官方 App）；
     * 3. 否则保留云缴费会话，返回历史缴费宿舍与校区列表（optype=1）供一键选择，并附脱敏诊断摘要。
     * 整个流程只使用本次登录捕获的 casEpoch/generation，提交前再次校验；绝不合并旧账号 cur 快照。
     */
    private suspend fun completeCloudLogin(
        cleanPhone: String,
        sessionId: String,
        appKey: String,
        encryptedData: String?,
        casEpoch: Long,
        generationAtStart: Long,
    ): WanxiaoCloudLoginResult {
        if (!loginStillCurrent(casEpoch, generationAtStart)) throw StaleSessionException()
        val diag = mutableListOf<String>()
        val identity = probeWanxiaoIdentity(sessionId, encryptedData, appKey)
        if (!loginStillCurrent(casEpoch, generationAtStart)) throw StaleSessionException()
        diag += identity.diagLines

        val cloud = refreshCloudSession(sessionId, identity.customerId)
        if (!loginStillCurrent(casEpoch, generationAtStart)) throw StaleSessionException()
        diag += cloud.diagLines

        val detectedSchoolCode = listOfNotNull(
            identity.schoolCode,
            cloud.schoolCode,
        ).firstOrNull { it.isNotBlank() }
        val detectedSchoolName = identity.schoolName.orEmpty()
        val detectedStuNo = listOfNotNull(
            identity.studentAccount,
            cloud.studentAccount,
        ).firstOrNull { it.isNotBlank() }.orEmpty()
        val detectedPayId = cloud.payProId?.takeIf { it.isNotBlank() }

        diag += "最终识别：学校=${detectedSchoolName.ifBlank { "未知" }} | 编码=${detectedSchoolCode ?: "未识别"} | 学号=${maskAccount(detectedStuNo)}"

        // 优先尝试智能水电 SWAEServlet（学校编码 + 学号）免登录直查
        val candidateCodes = listOfNotNull(
            identity.schoolCode,
            cloud.schoolCode,
            identity.customerId,
        ).distinct().filter { it.isNotBlank() }

        if (detectedStuNo.isNotBlank() && candidateCodes.isNotEmpty()) {
            for (code in candidateCodes) {
                if (!loginStillCurrent(casEpoch, generationAtStart)) throw StaleSessionException()
                val swaeAttempt = runCatching { querySwaeAllBoundMeters(code, detectedStuNo) }
                val swaeBundle = swaeAttempt.getOrNull()
                if (!loginStillCurrent(casEpoch, generationAtStart)) throw StaleSessionException()
                val meters = swaeBundle?.meters.orEmpty()
                if (meters.isNotEmpty()) {
                    val primary = meters.first()
                    val now = System.currentTimeMillis()
                    val primaryReading = primary.remainingKwh?.takeIf { it.isFinite() }?.let { kwh ->
                        ElectricityReading(
                            timestampMillis = now,
                            dateKey = LocalDate.now().toString(),
                            remainingKwh = kwh,
                            roomFullName = primary.roomName,
                            todayUseKwh = primary.todayUseKwh,
                            unitPriceYuan = primary.unitPriceYuan,
                            lineStatusLabel = primary.statusLabel,
                            sourceLabel = "智能水电免登录",
                        )
                    }
                    val nextCfg = WanxiaoConfig(
                        mode = ElectricityMode.DIRECT_ROOM,
                        schoolCode = code,
                        schoolName = detectedSchoolName,
                        payProId = detectedPayId ?: "0",
                        roomVerify = primary.roomVerify,
                        roomDisplayName = primary.roomName,
                        studentAccount = detectedStuNo,
                        lowBalanceThreshold = 10.0,
                    )
                    val nextSnap = ElectricitySnapshot(
                        config = nextCfg,
                        latest = primaryReading,
                        history = listOfNotNull(primaryReading),
                        weeklyDailyUses = primary.weeklyDailyUses,
                        boundMeters = meters,
                        waterMeter = swaeBundle?.waterFor(primary.roomVerify),
                        updatedAtMillis = if (primaryReading != null) now else 0L,
                    )
                    // 若未启用完美校园校园卡同步，则清除完美校园登录态避免与独立完美校园 App 互踢；
                    // 若已绑定完美校园校园卡，则保留共享 token 供首页实时余额与流水使用。
                    val keepCloudAuth = tokenStore.getSecret("wanxiao_card_enabled") == "1"
                    commitLogin(
                        casEpoch = casEpoch,
                        generationAtStart = generationAtStart,
                        cleanPhone = cleanPhone,
                        sessionId = sessionId,
                        cookie = cloud.cookie,
                        keepCloudAuth = keepCloudAuth,
                        cfg = nextCfg,
                        snapshot = nextSnap,
                    )
                    diag += "智能水电(code=$code)：命中 ${meters.size} 个绑定电表，已自动转免登录直查"
                    val schoolHint = detectedSchoolName.ifBlank { "学校 $code" }
                    return WanxiaoCloudLoginResult(
                        success = true,
                        message = "已识别 $schoolHint 的 ${meters.size} 个绑定电表，并已自动切为免登录直查（不挤官方 App）",
                        detectedSchoolCode = code,
                        detectedSchoolName = detectedSchoolName.ifBlank { null },
                        detectedStudentAccount = detectedStuNo,
                        detectedPayProId = detectedPayId,
                        swaeBoundCount = meters.size,
                        switchedToDirect = true,
                        diagnosticsSummary = diag.joinToString("\n"),
                    )
                } else {
                    val err = swaeAttempt.exceptionOrNull()?.message ?: "返回 0 个房间"
                    diag += "智能水电(code=$code)：$err"
                }
            }
        }

        // 智能水电未命中：仅用本次探测结果建立云缴费会话，不继承旧账号配置/读数
        val finalSchoolCode = detectedSchoolCode.orEmpty()
        val finalPayId = detectedPayId ?: "0"
        val updatedCfg = WanxiaoConfig(
            mode = ElectricityMode.CLOUD_LOGIN,
            schoolCode = finalSchoolCode,
            schoolName = detectedSchoolName,
            payProId = finalPayId,
            studentAccount = detectedStuNo,
            lowBalanceThreshold = 10.0,
        )
        val emptySnap = ElectricitySnapshot(config = updatedCfg, updatedAtMillis = 0L)
        commitLogin(
            casEpoch = casEpoch,
            generationAtStart = generationAtStart,
            cleanPhone = cleanPhone,
            sessionId = sessionId,
            cookie = cloud.cookie,
            keepCloudAuth = true,
            cfg = updatedCfg,
            snapshot = emptySnap,
        )

        val areas = if (finalSchoolCode.isNotBlank() && finalPayId != "0" && cloud.cookie != null) {
            runCatching { fetchAreas(finalSchoolCode, finalPayId) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        if (areas.isNotEmpty()) diag += "云缴费校区(optype=1)：${areas.size} 个"
        if (cloud.historyRooms.isNotEmpty()) diag += "云缴费历史宿舍：${cloud.historyRooms.size} 间"

        val summaryMsg = when {
            cloud.historyRooms.isNotEmpty() -> "已登录完美校园，发现 ${cloud.historyRooms.size} 个历史缴费宿舍，点击即可绑定"
            areas.isNotEmpty() -> "已登录完美校园（${detectedSchoolName.ifBlank { finalSchoolCode }}），请按校区选择宿舍"
            finalSchoolCode.isNotBlank() -> "已登录完美校园（编码 $finalSchoolCode），未在智能水电查到已绑宿舍，可检查学校编码或查看探测详情"
            else -> "已登录完美校园，但未自动探测到学校编码，请展开下方探测详情核对"
        }

        return WanxiaoCloudLoginResult(
            success = true,
            message = summaryMsg,
            detectedSchoolCode = finalSchoolCode.takeIf { it.isNotBlank() },
            detectedSchoolName = detectedSchoolName.ifBlank { null },
            detectedStudentAccount = detectedStuNo.takeIf { it.isNotBlank() },
            detectedPayProId = detectedPayId,
            cloudHistoryRooms = cloud.historyRooms,
            cloudAreas = areas,
            diagnosticsSummary = diag.joinToString("\n"),
        )
    }

    /** 依次调用 WX_BASE_INFO、getUserInfo、登录加密体，获取真实 customerCode（绝不与 customerId 混淆）。 */
    private fun probeWanxiaoIdentity(token: String, encryptedData: String?, appKey: String): WanxiaoIdentity {
        val diag = mutableListOf<String>()
        var schoolCode: String? = null
        var schoolName: String? = null
        var studentAccount: String? = null
        var customerId: String? = null

        // 1. server.59wanmei.com/YKT_Interface/xyk (WX_BASE_INFO) —— 最权威的学校编码与学号来源
        for (xykUrl in listOf(URL_XYK_59WANMEI, URL_XYK_17WANXIAO)) {
            val res = runCatching {
                val form = FormBody.Builder()
                    .add("token", token)
                    .add("method", "WX_BASE_INFO")
                    .add("param", "{}")
                    .build()
                val req = Request.Builder()
                    .url(xykUrl)
                    .header("User-Agent", WANXIAO_UA)
                    .post(form)
                    .build()
                executeText(baseHttp, req, "WX_BASE_INFO")
            }.getOrNull()
            if (!res.isNullOrBlank()) {
                val parsed = parseWxBaseInfo(res)
                if (parsed.schoolCode != null || parsed.schoolName != null || parsed.studentAccount != null) {
                    schoolCode = schoolCode ?: parsed.schoolCode
                    schoolName = schoolName ?: parsed.schoolName
                    studentAccount = studentAccount ?: parsed.studentAccount
                    customerId = customerId ?: parsed.customerId
                    diag += "WX_BASE_INFO：学校=${parsed.schoolName ?: "-"} | customerCode=${parsed.schoolCode ?: "-"} | customerId=${parsed.customerId ?: "-"}"
                    break
                } else {
                    diag += "WX_BASE_INFO(${xykUrl.substringAfter("://").substringBefore("/")}): 未返回学校信息"
                }
            }
        }

        // 2. reportedh5.17wanxiao.com/api/clock/school/getUserInfo
        runCatching {
            val form = FormBody.Builder()
                .add("appClassify", "DK")
                .add("token", token)
                .build()
            val req = Request.Builder()
                .url(URL_GET_USER_INFO)
                .header("User-Agent", WANXIAO_UA)
                .post(form)
                .build()
            executeText(baseHttp, req, "getUserInfo")
        }.getOrNull()?.let { raw ->
            val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            val info = root?.get("userInfo") as? JsonObject
            if (info != null) {
                val cc = info.str("customerCode") ?: info.str("schoolCode")
                val cid = info.str("customerId")
                val stu = info.str("stuNo") ?: info.str("outid")
                val sn = info.str("customerName") ?: info.str("schoolName")
                if (schoolCode == null && cc != null) schoolCode = cc
                if (customerId == null && cid != null) customerId = cid
                if (studentAccount == null && stu != null) studentAccount = stu
                if (schoolName == null && sn != null) schoolName = sn
                diag += "getUserInfo：customerCode=${cc ?: "-"} | customerId=${cid ?: "-"}"
            }
        }

        // 3. 登录响应的 3DES 加密 data 体（仅匹配严格 customerCode/schoolCode，不取 customerId）
        if (!encryptedData.isNullOrBlank()) {
            runCatching {
                val plain = WanxiaoCrypto.des3Decrypt(encryptedData, appKey)
                val strictCode = extractStrictSchoolCode(plain)
                if (schoolCode == null && strictCode != null) schoolCode = strictCode
                if (customerId == null) customerId = extractCustomerId(plain)
                if (studentAccount == null) {
                    val obj = runCatching { json.parseToJsonElement(plain) as? JsonObject }.getOrNull()
                    studentAccount = obj?.str("stuNo") ?: obj?.str("outid")
                    if (schoolName == null) schoolName = obj?.str("customerName") ?: obj?.str("schoolName")
                }
            }
        }

        return WanxiaoIdentity(
            schoolCode = schoolCode,
            schoolName = schoolName,
            studentAccount = studentAccount,
            customerId = customerId,
            diagLines = diag,
        )
    }

    private data class CloudSessionResult(
        val cookie: String?,
        val schoolCode: String?,
        val payProId: String?,
        val studentAccount: String?,
        val historyRooms: List<WanxiaoRoomNode>,
        val diagLines: List<String>,
    )

    /**
     * 换取云缴费 SESSION，调用 querySelfPayList.do 自动找电费 payProId，并解析 hostCustomerCode 与历史宿舍。
     * 纯网络探测：不写 TokenStore，由调用方在代次校验通过后提交 Cookie。
     */
    private fun refreshCloudSession(token: String, knownCustomerId: String? = null): CloudSessionResult {
        val diag = mutableListOf<String>()
        val cidParam = knownCustomerId?.takeIf { it.isNotBlank() } ?: Random.nextInt(1000, 1999).toString()
        val url = URL_CLOUD_PAY.toHttpUrl().newBuilder()
            .addQueryParameter("customerId", cidParam)
            .addQueryParameter("systemType", "android")
            .addQueryParameter("UAinfo", "wanxiao")
            .addQueryParameter("versioncode", WANXIAO_VERSION.toString())
            .addQueryParameter("token", token)
            .build()
        val req1 = Request.Builder()
            .url(url)
            .header("User-Agent", WANXIAO_UA)
            .header("X-Requested-With", "com.newcapec.mobile.ncp")
            .get()
            .build()

        var cookieHeader: String? = null
        var location: String? = null
        runCatching {
            withTrackedCall(noRedirectHttp, req1) { r ->
                cookieHeader = r.headers("Set-Cookie").firstNotNullOfOrNull { sc ->
                    Regex("""SESSION=[^;]+""", RegexOption.IGNORE_CASE).find(sc)?.value
                }
                location = r.header("Location")
            }
        }
        val finalCookie = cookieHeader
        if (finalCookie.isNullOrBlank()) {
            diag += "云缴费(pay.do)：未下发 SESSION Cookie"
            return CloudSessionResult(null, null, null, null, emptyList(), diag)
        }

        var schoolCode: String? = null
        var studentAccount: String? = null
        var payProId: String? = null
        var historyRooms: List<WanxiaoRoomNode> = emptyList()

        // 1. 落地页 HTML 隐藏域：hostCustomerCode = 真实云缴费学校编码，payUserIdNum = 学号
        val target = location?.let { loc -> runCatching { url.resolve(loc) }.getOrNull() } ?: url
        runCatching {
            val req2 = Request.Builder()
                .url(target)
                .header("User-Agent", WANXIAO_UA)
                .header("Cookie", finalCookie)
                .header("X-Requested-With", "com.newcapec.mobile.ncp")
                .get()
                .build()
            withTrackedCall(baseHttp, req2) { r ->
                val html = r.body?.string().orEmpty()
                val hidden = extractHiddenInputs(html)
                schoolCode = hidden["hostCustomerCode"]?.takeIf { it.isNotBlank() }
                    ?: extractStrictSchoolCode(html)
                studentAccount = hidden["payUserIdNum"]?.takeIf { it.isNotBlank() }
                payProId = extractElecPayProIdFromHtml(html)
                diag += "云缴费首页：hostCustomerCode=${hidden["hostCustomerCode"] ?: "-"}"
            }
        }

        // 2. 调用 querySelfPayList.do 精确查找电费项目 payProId
        runCatching {
            val reqProj = cloudRequestBuilder(URL_SELF_PAY_LIST, finalCookie, payProId ?: "0").get().build()
            val rawProj = executeText(baseHttp, reqProj, "querySelfPayList")
            val (foundId, labels) = parseSelfPayProjects(rawProj)
            if (!foundId.isNullOrBlank()) payProId = foundId
            diag += if (labels.isNotEmpty()) {
                "云缴费项目(${labels.size})：${labels.take(5).joinToString("、")}"
            } else {
                "云缴费项目：未返回电费项目（本校可能仅走智能水电）"
            }
        }

        // 3. 若找到电费 payProId，打开 selectPayProject.do 预热会话并提取历史缴费房间
        val resolvedPayId = payProId
        if (!resolvedPayId.isNullOrBlank() && resolvedPayId != "0") {
            runCatching {
                val elecUrl = URL_SELECT_PAY_PROJECT.toHttpUrl().newBuilder()
                    .addQueryParameter("txcode", "elecdetails")
                    .addQueryParameter("interurl", "elecdetails")
                    .addQueryParameter("payProId", resolvedPayId)
                    .addQueryParameter("amtflag", "0")
                    .addQueryParameter("payamt", "0")
                    .addQueryParameter("payproname", "用电支出")
                    .build()
                val reqElec = Request.Builder()
                    .url(elecUrl)
                    .header("User-Agent", WANXIAO_UA)
                    .header("Cookie", finalCookie)
                    .header("X-Requested-With", "com.newcapec.mobile.ncp")
                    .get()
                    .build()
                withTrackedCall(baseHttp, reqElec) { r ->
                    val html = r.body?.string().orEmpty()
                    val hidden = extractHiddenInputs(html)
                    if (schoolCode.isNullOrBlank()) {
                        schoolCode = hidden["hostCustomerCode"]?.takeIf { it.isNotBlank() }
                            ?: extractStrictSchoolCode(html)
                    }
                    if (studentAccount.isNullOrBlank()) {
                        studentAccount = hidden["payUserIdNum"]?.takeIf { it.isNotBlank() }
                    }
                    historyRooms = extractCloudHistoryRooms(html)
                }
            }
        }

        return CloudSessionResult(finalCookie, schoolCode, payProId, studentAccount, historyRooms, diag)
    }

    /** 云缴费四级联选：1=校区，2=楼栋，3=楼层，4=房间。 */
    suspend fun fetchAreas(schoolCode: String, payProId: String = "0"): List<WanxiaoRoomNode> =
        fetchRoomNodes(schoolCode, payProId, optype = "1", areaId = "0", buildId = "0", levelId = "0")

    suspend fun fetchBuildings(schoolCode: String, areaId: String = "1", payProId: String = "0"): List<WanxiaoRoomNode> =
        fetchRoomNodes(schoolCode, payProId, optype = "2", areaId = areaId.ifBlank { "1" }, buildId = "0", levelId = "0")

    suspend fun fetchLevels(schoolCode: String, areaId: String, buildId: String, payProId: String = "0"): List<WanxiaoRoomNode> =
        fetchRoomNodes(schoolCode, payProId, optype = "3", areaId = areaId.ifBlank { "1" }, buildId = buildId, levelId = "0")

    suspend fun fetchRooms(
        schoolCode: String,
        areaId: String = "1",
        buildId: String,
        levelId: String = "-1",
        payProId: String = "0",
    ): List<WanxiaoRoomNode> =
        fetchRoomNodes(schoolCode, payProId, optype = "4", areaId = areaId.ifBlank { "1" }, buildId = buildId, levelId = levelId.ifBlank { "-1" })

    private suspend fun fetchRoomNodes(
        schoolCode: String,
        payProId: String,
        optype: String,
        areaId: String,
        buildId: String,
        levelId: String,
    ): List<WanxiaoRoomNode> = withContext(Dispatchers.IO) {
        reconcileAccount()
        val lease = currentLease()
        val cookie = ensureCloudCookie(lease)
            ?: throw AppError.Parse("请先登录完美校园账号后再拉取云缴费楼栋列表")
        val url = URL_GET_ROOM.toHttpUrl().newBuilder()
            .addQueryParameter("payProId", payProId.ifBlank { "0" })
            .addQueryParameter("schoolcode", schoolCode.trim())
            .addQueryParameter("optype", optype)
            .addQueryParameter("areaid", areaId)
            .addQueryParameter("buildid", buildId)
            .addQueryParameter("unitid", "0")
            .addQueryParameter("levelid", levelId)
            .addQueryParameter("businesstype", "2")
            .build()
        val req = cloudRequestBuilder(url.toString(), cookie, payProId).get().build()
        val raw = executeText(baseHttp, req, "获取宿舍列表失败")
        if (!lease.isValid()) throw StaleSessionException()
        val firstAttempt = runCatching { parseRoomList(raw) }
        if (firstAttempt.isSuccess) return@withContext firstAttempt.getOrThrow()
        val firstError = firstAttempt.exceptionOrNull()
        if (firstError is CancellationException) throw firstError

        val token = tokenStore.getSecret(SEC_WANXIAO_TOKEN)
        if (!token.isNullOrBlank() && lease.isValid()) {
            val freshCookie = runCatching { refreshCloudSession(token).cookie }.getOrNull()
            if (!freshCookie.isNullOrBlank()) {
                if (!lease.isValid()) throw StaleSessionException()
                synchronized(stateLock) {
                    if (lease.isValid()) tokenStore.putSecret(SEC_WANXIAO_COOKIE, freshCookie)
                }
                val retryReq = cloudRequestBuilder(url.toString(), freshCookie, payProId).get().build()
                val retryRaw = executeText(baseHttp, retryReq, "获取宿舍列表失败")
                if (!lease.isValid()) throw StaleSessionException()
                return@withContext parseRoomList(retryRaw)
            }
        }
        throw firstError ?: AppError.Parse("宿舍列表返回格式异常")
    }

    /**
     * 刷新当前宿舍电费：智能水电模式自动拉取学号下所有绑定房间/电表及同宿舍水表并同步本地趋势历史。
     * 旧账号/旧表请求晚到会被 generation 校验丢弃，不覆盖新选择；失败直接抛出，不吞错、不拿旧数据充新鲜。
     */
    suspend fun refresh(): ElectricitySnapshot = withContext(Dispatchers.IO) {
        reconcileAccount()
        val lease = currentLease()
        val scope = lease.scope
        var cfg = readConfig(scope) ?: WanxiaoConfig()
        cfg = autoBootstrapConfig(cfg, defaultStudentAccount())
        if (!cfg.isConfigured) {
            throw AppError.Parse("请先配置学校编码与学号，或使用完美校园短信验证码一键识别")
        }

        val now = System.currentTimeMillis()
        // 模式 1：免登录智能水电（有学号优先走 getbindroom 拉全量绑定房间/空调 + 同宿舍水表）
        if (cfg.mode == ElectricityMode.DIRECT_ROOM) {
            if (cfg.studentAccount.isNotBlank()) {
                val bundle = querySwaeAllBoundMeters(cfg.schoolCode, cfg.studentAccount, lease)
                if (!lease.isValid()) throw StaleSessionException()
                val meters = bundle.meters
                if (meters.isNotEmpty()) {
                    val active = meters.firstOrNull { it.roomVerify == cfg.roomVerify } ?: meters.first()
                    val kwh = active.remainingKwh?.takeIf { it.isFinite() }
                        ?: throw AppError.Parse("已找到绑定宿舍「${active.roomName}」，但暂未读到电表剩余度数")
                    val reading = ElectricityReading(
                        timestampMillis = now,
                        dateKey = LocalDate.now().toString(),
                        remainingKwh = kwh,
                        roomFullName = active.roomName,
                        todayUseKwh = active.todayUseKwh,
                        unitPriceYuan = active.unitPriceYuan,
                        lineStatusLabel = active.statusLabel,
                        sourceLabel = "智能水电免登录",
                    )
                    val nextCfg = cfg.copy(
                        roomVerify = active.roomVerify,
                        roomDisplayName = active.roomName,
                    )
                    val sameMeter = cfg.roomVerify.isNotBlank() && active.roomVerify == cfg.roomVerify
                    val prev = if (sameMeter) readStoredSnapshot(scope, cfg) else null
                    val next = ElectricitySnapshot(
                        config = nextCfg,
                        latest = reading,
                        history = if (sameMeter) mergeHistory(prev?.history.orEmpty(), reading) else listOf(reading),
                        weeklyDailyUses = active.weeklyDailyUses,
                        boundMeters = meters,
                        waterMeter = bundle.waterFor(active.roomVerify),
                        updatedAtMillis = now,
                    )
                    commitRefresh(lease, nextCfg, next)
                    return@withContext next
                }
            }
            if (cfg.roomVerify.isNotBlank()) {
                val parsed = queryViaSwaeIndex(lease, cfg.schoolCode, cfg.roomVerify, cfg.studentAccount, cfg.roomDisplayName)
                if (!lease.isValid()) throw StaleSessionException()
                val reading = parsed.reading
                val nextCfg = if (cfg.roomDisplayName.isBlank() && reading.roomFullName.isNotBlank()) {
                    cfg.copy(roomDisplayName = reading.roomFullName)
                } else {
                    cfg
                }
                val prev = readStoredSnapshot(scope, cfg)
                val next = ElectricitySnapshot(
                    config = nextCfg,
                    latest = reading,
                    history = mergeHistory(prev?.history.orEmpty(), reading),
                    weeklyDailyUses = parsed.weekly,
                    boundMeters = prev?.boundMeters.orEmpty(),
                    waterMeter = parsed.waterMeter,
                    updatedAtMillis = now,
                )
                commitRefresh(lease, nextCfg, next)
                return@withContext next
            }
            throw AppError.Parse("学校编码 ${cfg.schoolCode} 下未找到学号 ${cfg.studentAccount} 绑定的宿舍，请先在完美校园「智能水电」中绑定宿舍或核对学校编码")
        }

        // 模式 2：云缴费模式（失败时自动回退智能水电）
        val result = try {
            val (r, w) = queryViaCloudRoomState(cfg, lease)
            if (!lease.isValid()) throw StaleSessionException()
            Triple(r, w, null as DormWaterMeter?)
        } catch (cloudErr: Throwable) {
            if (cloudErr is CancellationException) throw cloudErr
            if (cfg.roomVerify.isNotBlank()) {
                try {
                    val p = queryViaSwaeIndex(lease, cfg.schoolCode, cfg.roomVerify, cfg.studentAccount, cfg.roomDisplayName)
                    if (!lease.isValid()) throw StaleSessionException()
                    Triple(p.reading, p.weekly, p.waterMeter)
                } catch (swaeErr: Throwable) {
                    if (swaeErr is CancellationException) throw swaeErr
                    throw cloudErr
                }
            } else {
                throw cloudErr
            }
        }
        val (reading, weekly, waterMeter) = result
        val nextCfg = if (cfg.roomDisplayName.isBlank() && reading.roomFullName.isNotBlank()) {
            cfg.copy(roomDisplayName = reading.roomFullName)
        } else {
            cfg
        }
        val prev = readStoredSnapshot(scope, cfg)
        val next = ElectricitySnapshot(
            config = nextCfg,
            latest = reading,
            history = mergeHistory(prev?.history.orEmpty(), reading),
            weeklyDailyUses = weekly,
            boundMeters = prev?.boundMeters.orEmpty(),
            waterMeter = waterMeter,
            updatedAtMillis = now,
        )
        commitRefresh(lease, nextCfg, next)
        next
    }

    private suspend fun commitRefresh(lease: RepoLease, cfg: WanxiaoConfig, snapshot: ElectricitySnapshot) {
        stateMutex.withLock {
            if (!lease.isValid()) throw StaleSessionException()
            val meterKey = electricityMeterKey(lease.scope, cfg)
            val configKey = electricityConfigKey(lease.scope)
            cacheStore.put(
                meterKey,
                AuthKind.CAS,
                snapshot,
                ElectricitySnapshot.serializer(),
                nowMillis = snapshot.updatedAtMillis.takeIf { it > 0L } ?: System.currentTimeMillis(),
            )
            if (!lease.isValid()) {
                runCatching { cacheStore.clearKey(meterKey) }
                throw StaleSessionException()
            }
            cacheStore.put(configKey, AuthKind.CAS, cfg, WanxiaoConfig.serializer())
            if (!lease.isValid()) {
                runCatching {
                    cacheStore.clearKey(meterKey)
                    cacheStore.clearKey(configKey)
                }
                throw StaleSessionException()
            }
        }
    }

    private suspend fun commitLogin(
        casEpoch: Long,
        generationAtStart: Long,
        cleanPhone: String,
        sessionId: String,
        cookie: String?,
        keepCloudAuth: Boolean,
        cfg: WanxiaoConfig,
        snapshot: ElectricitySnapshot,
    ) {
        var committed = false
        var scopesToClear: Set<String> = emptySet()
        stateMutex.withLock {
            synchronized(stateLock) {
                if (!loginStillCurrent(casEpoch, generationAtStart)) return@synchronized
                val oldScope = knownScope
                pendingSmsStore.clear()
                if (keepCloudAuth) {
                    tokenStore.putSecret(SEC_WANXIAO_TOKEN, sessionId)
                    tokenStore.putSecret(SEC_WANXIAO_PHONE, cleanPhone)
                    tokenStore.putSecret(SEC_WANXIAO_COOKIE, cookie)
                } else {
                    tokenStore.putSecret(SEC_WANXIAO_TOKEN, null)
                    tokenStore.putSecret(SEC_WANXIAO_PHONE, null)
                    tokenStore.putSecret(SEC_WANXIAO_COOKIE, null)
                }
                val scopeNow = currentScope()
                knownCasEpoch = casEpoch
                knownScope = scopeNow
                activeScope.value = scopeNow
                scopesToClear = setOf(oldScope, scopeNow)
                committed = true
            }
            if (committed) {
                scopesToClear.forEach { runCatching { clearScopeCaches(it) } }
                val scope = knownScope
                cacheStore.put(
                    electricityMeterKey(scope, cfg),
                    AuthKind.CAS,
                    snapshot,
                    ElectricitySnapshot.serializer(),
                    nowMillis = snapshot.updatedAtMillis.takeIf { it > 0L } ?: System.currentTimeMillis(),
                )
                cacheStore.put(electricityConfigKey(scope), AuthKind.CAS, cfg, WanxiaoConfig.serializer())
            }
        }
        if (!committed) throw StaleSessionException()
    }

    private data class SwaeBoundBundle(
        val meters: List<BoundDormMeter>,
        val waterMeter: DormWaterMeter?,
        val waterByMeter: Map<String, DormWaterMeter> = emptyMap(),
    ) {
        fun waterFor(roomVerify: String): DormWaterMeter? = waterByMeter[roomVerify]
    }

    internal data class SwaeIndexResult(
        val reading: ElectricityReading,
        val weekly: List<DailyElectricUse>,
        val waterMeter: DormWaterMeter?,
    )

    /**
     * 智能水电标准两步免登录查询（`getbindroom` → `h5_getstuindexpage`）：
     * 使用独立临时 CookieJar 维持 `acw_tc`/`SERVERID`，自动分离电表与同宿舍预付费水表；
     * 水表按各自 roomVerify 记录，绝不把 A 表的水表挂到 B 表。
     */
    private suspend fun querySwaeAllBoundMeters(
        schoolCode: String,
        studentAccount: String,
        lease: RepoLease? = null,
    ): SwaeBoundBundle = coroutineScope {
        if (lease != null && !lease.isValid()) throw StaleSessionException()
        val swaeHttp = baseHttp.newBuilder().cookieJar(MemoryCookieJar()).build()
        val bindParam = buildJsonObject {
            put("cmd", "getbindroom")
            put("account", studentAccount.trim())
        }.toString()
        val bindUrl = SchoolConfig.WANXIAO_ELEC_URL.toHttpUrl().newBuilder()
            .addQueryParameter("param", bindParam)
            .addQueryParameter("customercode", schoolCode.trim())
            .addQueryParameter("method", "getbindroom")
            .build()
        val bindRaw = executeText(swaeHttp, swaePostRequest(bindUrl.toString()), "智能水电查询绑定房间失败")
        if (lease != null && !lease.isValid()) throw StaleSessionException()
        val boundRooms = parseGetBindRoomResponse(bindRaw)
        if (boundRooms.isEmpty()) return@coroutineScope SwaeBoundBundle(emptyList(), null)

        // 多块绑定电表（照明 + 空调等）并发拉取详情，按原始顺序归集结果与各自归属水表。
        val meterResults = boundRooms.map { baseMeter ->
            async(Dispatchers.IO) {
                if (baseMeter.roomVerify.isBlank()) {
                    baseMeter to null
                } else {
                    if (lease != null && !lease.isValid()) throw StaleSessionException()
                    // 单表详情失败直接抛出：不拿绑定列表里的残缺字段冒充一次成功刷新。
                    val idx = queryViaSwaeIndex(
                        lease = lease,
                        schoolCode = schoolCode,
                        roomVerify = baseMeter.roomVerify,
                        studentAccount = studentAccount,
                        fallbackName = baseMeter.roomName,
                        client = swaeHttp,
                    )
                    val enriched = baseMeter.copy(
                        roomName = idx.reading.roomFullName.ifBlank { baseMeter.roomName },
                        remainingKwh = idx.reading.remainingKwh,
                        todayUseKwh = idx.reading.todayUseKwh ?: baseMeter.todayUseKwh,
                        unitPriceYuan = idx.reading.unitPriceYuan ?: baseMeter.unitPriceYuan,
                        statusLabel = idx.reading.lineStatusLabel.ifBlank { baseMeter.statusLabel },
                        weeklyDailyUses = idx.weekly,
                    )
                    enriched to idx.waterMeter
                }
            }
        }.awaitAll()

        val waterByMeter = LinkedHashMap<String, DormWaterMeter>()
        val enrichedMeters = ArrayList<BoundDormMeter>(meterResults.size)
        meterResults.forEach { (meter, water) ->
            enrichedMeters.add(meter)
            if (water != null && meter.roomVerify.isNotBlank()) {
                waterByMeter[meter.roomVerify] = water
            }
        }
        SwaeBoundBundle(enrichedMeters, waterByMeter.values.firstOrNull(), waterByMeter)
    }

    private fun queryViaSwaeIndex(
        lease: RepoLease?,
        schoolCode: String,
        roomVerify: String,
        studentAccount: String,
        fallbackName: String,
        client: OkHttpClient = baseHttp.newBuilder().cookieJar(MemoryCookieJar()).build(),
    ): SwaeIndexResult {
        if (lease != null && !lease.isValid()) throw StaleSessionException()
        val ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss")) + "000"
        val paramJson = buildJsonObject {
            put("cmd", "h5_getstuindexpage")
            put("roomverify", roomVerify.trim())
            put("account", studentAccount.trim())
            put("timestamp", ts)
        }.toString()
        val url = SchoolConfig.WANXIAO_ELEC_URL.toHttpUrl().newBuilder()
            .addQueryParameter("param", paramJson)
            .addQueryParameter("customercode", schoolCode.trim())
            .addQueryParameter("method", "h5_getstuindexpage")
            .addQueryParameter("command", "JBSWaterElecService")
            .build()
        val raw = executeText(client, swaePostRequest(url.toString()), "智能水电详情请求失败")
        if (lease != null && !lease.isValid()) throw StaleSessionException()
        return parseSwaeIndexResult(raw, fallbackName)
    }

    private fun swaePostRequest(url: String): Request = Request.Builder()
        .url(url)
        .header("User-Agent", WANXIAO_UA)
        .header("X-Requested-With", "com.newcapec.mobile.ncp")
        .header("Referer", "https://xqh5.17wanxiao.com/userwaterelecmini/index.html")
        .header("Origin", "https://xqh5.17wanxiao.com")
        .post(FormBody.Builder().build())
        .build()

    private fun queryViaCloudRoomState(
        cfg: WanxiaoConfig,
        lease: RepoLease,
    ): Pair<ElectricityReading, List<DailyElectricUse>> {
        if (!lease.isValid()) throw StaleSessionException()
        val cookie = ensureCloudCookie(lease).orEmpty()
        val url = URL_GET_ROOM_STATE.toHttpUrl().newBuilder()
            .addQueryParameter("payProId", cfg.payProId.ifBlank { "0" })
            .addQueryParameter("schoolcode", cfg.schoolCode.trim())
            .addQueryParameter("businesstype", "2")
            .addQueryParameter("roomverify", cfg.roomVerify.trim())
            .build()
        val req = cloudRequestBuilder(url.toString(), cookie, cfg.payProId).get().build()
        val raw = executeText(baseHttp, req, "云缴费电费查询失败")
        if (!lease.isValid()) throw StaleSessionException()
        val first = runCatching { parseCloudRoomState(raw, cfg.roomDisplayName) }
        if (first.isSuccess) return first.getOrThrow() to emptyList()

        val token = tokenStore.getSecret(SEC_WANXIAO_TOKEN)
        if (!token.isNullOrBlank() && lease.isValid()) {
            val freshCookie = runCatching { refreshCloudSession(token).cookie }.getOrNull()
            if (!freshCookie.isNullOrBlank()) {
                if (!lease.isValid()) throw StaleSessionException()
                synchronized(stateLock) {
                    if (lease.isValid()) tokenStore.putSecret(SEC_WANXIAO_COOKIE, freshCookie)
                }
                val retryReq = cloudRequestBuilder(url.toString(), freshCookie, cfg.payProId).get().build()
                val retryRaw = executeText(baseHttp, retryReq, "云缴费电费查询失败")
                if (!lease.isValid()) throw StaleSessionException()
                return parseCloudRoomState(retryRaw, cfg.roomDisplayName) to emptyList()
            }
        }
        throw first.exceptionOrNull() ?: AppError.Parse("云缴费电费查询失败")
    }

    private fun ensureCloudCookie(lease: RepoLease? = null): String? {
        val existing = tokenStore.getSecret(SEC_WANXIAO_COOKIE)
        if (!existing.isNullOrBlank()) return existing
        val token = tokenStore.getSecret(SEC_WANXIAO_TOKEN) ?: return null
        val fresh = refreshCloudSession(token).cookie ?: return null
        if (lease != null && !lease.isValid()) throw StaleSessionException()
        synchronized(stateLock) {
            if (lease == null || lease.isValid()) tokenStore.putSecret(SEC_WANXIAO_COOKIE, fresh)
        }
        return fresh
    }

    private fun exchangeSessionKey(): Pair<String, String> {
        val rsa = WanxiaoCrypto.generateRsa1024()
        val exBody = buildJsonObject { put("key", rsa.publicKeyBase64) }.toString()
        val exReq = Request.Builder()
            .url(URL_EXCHANGE_KEY)
            .header("User-Agent", WANXIAO_APP_UA)
            .post(exBody.toRequestBody(JSON_MEDIA))
            .build()
        val exRaw = executeText(baseHttp, exReq, "完美校园交换密钥失败").trim().trim('"')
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
        val raw = executeText(baseHttp, req, errPrefix)
        return runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: throw AppError.Parse("$errPrefix：返回非 JSON 格式")
    }

    private fun isWanxiaoResultOk(obj: JsonObject): Boolean =
        (obj["result_"] as? JsonPrimitive)?.contentOrNull?.equals("true", ignoreCase = true) == true

    private fun cloudRequestBuilder(url: String, cookie: String, payProId: String): Request.Builder {
        val ref = "https://h5cloud.17wanxiao.com:18443/CloudPayment/bill/selectPayProject.do" +
            "?txcode=elecdetails&interurl=elecdetails&payProId=${payProId.ifBlank { "0" }}&amtflag=0"
        return Request.Builder()
            .url(url)
            .header("User-Agent", WANXIAO_UA)
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", ref)
            .apply { if (cookie.isNotBlank()) header("Cookie", cookie) }
    }

    private inline fun <T> withTrackedCall(client: OkHttpClient, req: Request, block: (Response) -> T): T {
        val call = client.newCall(req)
        inFlightCalls.add(call)
        try {
            return call.execute().use(block)
        } finally {
            inFlightCalls.remove(call)
        }
    }

    private fun executeText(client: OkHttpClient, req: Request, errPrefix: String): String {
        return try {
            withTrackedCall(client, req) { r ->
                val text = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw AppError.Server(r.code, "$errPrefix（HTTP ${r.code}）")
                text
            }
        } catch (e: IOException) {
            throw AppError.Network("$errPrefix：${TransportFailure.userReason(e)}", e)
        }
    }

    private fun getOrCreateDeviceId(): String {
        val saved = tokenStore.getSecret(SEC_WANXIAO_DEVICE_ID)
        if (!saved.isNullOrBlank()) return saved
        val fresh = UUID.randomUUID().toString().replace("-", "").take(16)
        tokenStore.putSecret(SEC_WANXIAO_DEVICE_ID, fresh)
        return fresh
    }

    private suspend fun beginLogin(): Pair<Long, Long> {
        reconcileAccount()
        val epoch = authSession.currentCasAccountEpoch()
        var gen: Long
        synchronized(stateLock) {
            generation += 1L
            gen = generation
            val calls = inFlightCalls.toList()
            inFlightCalls.clear()
            calls.forEach { runCatching { it.cancel() } }
        }
        return epoch to gen
    }

    private fun loginStillCurrent(casEpoch: Long, generationAtStart: Long): Boolean =
        generation == generationAtStart &&
            knownCasEpoch == casEpoch &&
            authSession.currentCasAccountEpoch() == casEpoch

    private fun stillCurrent(genAtStart: Long, epochAtStart: Long): Boolean =
        generation == genAtStart &&
            knownCasEpoch == epochAtStart &&
            authSession.currentCasAccountEpoch() == epochAtStart

    private fun currentLease(): RepoLease {
        val lease = synchronized(stateLock) { RepoLease(knownCasEpoch, generation, knownScope) }
        if (!lease.isValid()) throw StaleSessionException()
        return lease
    }

    private fun currentScope(): String =
        electricityAccountScope(tokenStore.casAccountHint, tokenStore.getSecret(SEC_WANXIAO_PHONE))

    private suspend fun reconcileAccount(): Boolean {
        val epochNow = authSession.currentCasAccountEpoch()
        val scopeNow = currentScope()
        if (epochNow == knownCasEpoch && scopeNow == knownScope) return false
        var oldScope: String? = null
        synchronized(stateLock) {
            if (epochNow == knownCasEpoch && scopeNow == knownScope) return false
            oldScope = knownScope
            knownCasEpoch = epochNow
            knownScope = scopeNow
            generation += 1L
            pendingSmsStore.clear()
            cancelCallsLocked()
            activeScope.value = scopeNow
        }
        val toClear = oldScope
        if (toClear != null) {
            stateMutex.withLock { runCatching { clearScopeCaches(toClear) } }
        }
        return true
    }

    private fun cancelCallsLocked() {
        val calls = inFlightCalls.toList()
        inFlightCalls.clear()
        calls.forEach { runCatching { it.cancel() } }
    }

    private suspend fun readConfig(scope: String): WanxiaoConfig? =
        cacheStore.get(electricityConfigKey(scope), WanxiaoConfig.serializer())?.value

    private suspend fun readStoredSnapshot(scope: String, cfg: WanxiaoConfig): ElectricitySnapshot? =
        cacheStore.get(electricityMeterKey(scope, cfg), ElectricitySnapshot.serializer())?.value

    /** 清除某账号 scope 下的配置与所有已知电表快照键（当前表 + boundMeters 列表中的每块表 + 默认空房间键）。 */
    private suspend fun clearScopeCaches(scope: String) {
        val cfg = readConfig(scope)
        val keys = linkedSetOf(electricityConfigKey(scope))
        if (cfg != null) {
            keys += electricityMeterKey(scope, cfg)
            keys += electricityMeterKey(scope, cfg.copy(roomVerify = ""))
            val stored = readStoredSnapshot(scope, cfg)
            stored?.boundMeters.orEmpty().forEach { meter ->
                keys += electricityMeterKey(scope, cfg.copy(roomVerify = meter.roomVerify))
            }
            if (cfg.mode == ElectricityMode.CLOUD_LOGIN) {
                keys += electricityMeterKey(scope, cfg.copy(mode = ElectricityMode.DIRECT_ROOM))
            }
        }
        keys.forEach { key -> cacheStore.clearKey(key) }
    }

    private fun autoBootstrapConfig(cfg: WanxiaoConfig, defaultAcc: String): WanxiaoConfig {
        val staleInvalidCode = cfg.schoolCode == "80442" || cfg.schoolCode.isBlank()
        val fixedCode = if (staleInvalidCode) SchoolConfig.WANXIAO_SCHOOL_CODE else cfg.schoolCode
        val fixedName = if (fixedCode == SchoolConfig.WANXIAO_SCHOOL_CODE && cfg.schoolName.isBlank()) {
            SchoolConfig.WANXIAO_SCHOOL_NAME
        } else {
            cfg.schoolName
        }
        val fixedAcc = cfg.studentAccount.ifBlank { defaultAcc }
        val fixedMode = if (staleInvalidCode) ElectricityMode.DIRECT_ROOM else cfg.mode
        return cfg.copy(
            mode = fixedMode,
            schoolCode = fixedCode,
            schoolName = fixedName,
            studentAccount = fixedAcc,
        )
    }

    companion object {
        private const val LEGACY_CACHE_KEY = "wanxiao_electricity_snapshot_v1"
        private const val SEC_WANXIAO_TOKEN = "wanxiao_token"
        private const val SEC_WANXIAO_COOKIE = "wanxiao_cloud_cookie"
        private const val SEC_WANXIAO_PHONE = "wanxiao_phone"
        private const val SEC_WANXIAO_DEVICE_ID = "wanxiao_device_id"
        private const val WANXIAO_VERSION = 10583101
        private const val WANXIAO_APP_UA = "Dalvik/2.1.0 (Linux; U; Android 14; Mobile)"
        private const val WANXIAO_UA =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/127.0.0.0 Mobile Safari/537.36 Wanxiao/5.8.6"
        private const val URL_EXCHANGE_KEY = "https://server.17wanxiao.com/campus/cam_iface46/exchangeSecretkey.action"
        // 官方登录/短信接口在 app.59wanmei.com；旧 17wanxiao 网关会假成功但不发短信。
        private const val URL_LOGIN = "https://app.59wanmei.com/campus/cam_iface46/loginnew.action"
        private const val URL_SEND_SMS = "https://app.59wanmei.com/campus/cam_iface46/gainMatrixCaptcha543.action"
        private const val URL_SMS_LOGIN = "https://app.59wanmei.com/campus/cam_iface46/registerUsersByTelAndLoginNew.action"
        private const val URL_XYK_59WANMEI = "https://server.59wanmei.com/YKT_Interface/xyk"
        private const val URL_XYK_17WANXIAO = "https://server.17wanxiao.com/YKT_Interface/xyk"
        private const val URL_GET_USER_INFO = "https://reportedh5.17wanxiao.com/api/clock/school/getUserInfo"
        private const val URL_CLOUD_PAY = "https://h5cloud.17wanxiao.com:18443/CloudPayment/user/pay.do"
        private const val URL_SELF_PAY_LIST = "https://h5cloud.17wanxiao.com:18443/CloudPayment/bill/querySelfPayList.do"
        private const val URL_SELECT_PAY_PROJECT = "https://h5cloud.17wanxiao.com:18443/CloudPayment/bill/selectPayProject.do"
        private const val URL_GET_ROOM = "https://h5cloud.17wanxiao.com:18443/CloudPayment/user/getRoom.do"
        private const val URL_GET_ROOM_STATE = "https://h5cloud.17wanxiao.com:18443/CloudPayment/user/getRoomState.do"

        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
        // 只提取完整数值 token（可带单位/千分位），不能把科学计数法的 e/E 当杂质删除，
        // 否则 1e309 会被误读成 1309，溢出保护失效。
        private val CLOUD_READING_NUMBER = Regex("""[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?""")

        /** 账号 scope：统一认证账号 + 完美校园手机号；换号/退出后 scope 改变，旧缓存不可见。 */
        internal fun electricityAccountScope(casAccount: String?, wxPhone: String?): String {
            val cas = casAccount?.trim().orEmpty().ifBlank { "anon" }
            val wx = wxPhone?.trim().orEmpty().ifBlank { "anon" }
            return "cas:$cas|wx:$wx"
        }

        internal fun electricityConfigKey(scope: String): String =
            "wanxiao_electricity_config_v2_${WanxiaoCrypto.sha256Hex(scope).take(24)}"

        /** 电表/房间身份：模式 + 学校/学号/缴费项目 + roomVerify；不同表/水表/账号绝不共键。 */
        internal fun electricityMeterIdentity(config: WanxiaoConfig): String = when (config.mode) {
            ElectricityMode.DIRECT_ROOM -> "DIRECT|${config.schoolCode.trim()}|${config.studentAccount.trim()}|room:${config.roomVerify.trim()}"
            ElectricityMode.CLOUD_LOGIN -> "CLOUD|${config.schoolCode.trim()}|${config.payProId.trim()}|room:${config.roomVerify.trim()}"
        }

        internal fun electricityMeterKey(scope: String, config: WanxiaoConfig): String =
            "wanxiao_electricity_meter_v2_${WanxiaoCrypto.sha256Hex(scope + "\u0000" + electricityMeterIdentity(config)).take(32)}"

        private fun maskAccount(acc: String): String =
            if (acc.length >= 6) acc.take(3) + "****" + acc.takeLast(2) else acc.ifBlank { "-" }

        internal data class ParsedWxBase(
            val schoolCode: String? = null,
            val schoolName: String? = null,
            val studentAccount: String? = null,
            val customerId: String? = null,
        )

        internal fun parseWxBaseInfo(raw: String): ParsedWxBase {
            val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return ParsedWxBase()
            val data = (root["data"] as? JsonObject) ?: root
            return ParsedWxBase(
                schoolCode = data.str("customerCode")
                    ?: data.str("customercode")
                    ?: data.str("schoolCode")
                    ?: data.str("schoolcode"),
                schoolName = data.str("customerName") ?: data.str("schoolName"),
                studentAccount = data.str("stuNo")
                    ?: data.str("outid")
                    ?: data.str("studentNo")
                    ?: data.str("sno"),
                customerId = data.str("customerId") ?: data.str("customerid"),
            )
        }

        /** 仅匹配严格学校编码字段（排除容易误抓的 customerId）。 */
        internal fun extractStrictSchoolCode(text: String): String? =
            Regex("""(?:hostCustomerCode|customerCode|customercode|schoolCode|schoolcode)['"]?\s*[:=]\s*['"]?(\d{2,10})""", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1)

        private fun extractCustomerId(text: String): String? =
            Regex("""customerId['"]?\s*[:=]\s*['"]?(\d{2,10})""", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1)

        internal fun extractHiddenInputs(html: String): Map<String, String> {
            val map = LinkedHashMap<String, String>()
            val tagRegex = Regex("""<input[^>]*type=["']hidden["'][^>]*>""", RegexOption.IGNORE_CASE)
            val idRegex = Regex("""\bid=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            val nameRegex = Regex("""\bname=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            val valRegex = Regex("""\bvalue=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
            tagRegex.findAll(html).forEach { m ->
                val tag = m.value
                val v = valRegex.find(tag)?.groupValues?.get(1)?.trim().orEmpty()
                idRegex.find(tag)?.groupValues?.get(1)?.let { map.putIfAbsent(it, v) }
                nameRegex.find(tag)?.groupValues?.get(1)?.let { map.putIfAbsent(it, v) }
            }
            return map
        }

        internal fun extractCloudHistoryRooms(html: String): List<WanxiaoRoomNode> {
            val regex = Regex(
                """onclick=["']clickHistoryRoom\(this\)["'][^>]*name=["']([^"']+)["'][^>]*>([^<]*)<""",
                RegexOption.IGNORE_CASE,
            )
            return regex.findAll(html).mapNotNull { m ->
                val verify = m.groupValues[1].trim()
                val name = m.groupValues[2].trim().ifBlank { verify }
                if (verify.isNotBlank()) WanxiaoRoomNode(verify, name) else null
            }.distinctBy { it.id }.toList()
        }

        internal fun parseSelfPayProjects(raw: String): Pair<String?, List<String>> {
            val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null to emptyList()
            val arr = root["payprolist"] as? JsonArray ?: return null to emptyList()
            val items = arr.mapNotNull { it as? JsonObject }
            val labels = items.mapNotNull { o ->
                val name = o.str("payproname") ?: return@mapNotNull null
                val id = o.str("id") ?: ""
                if (id.isNotBlank()) "$name($id)" else name
            }
            val elec = items.firstOrNull { o ->
                val n = o.str("payproname").orEmpty()
                n.contains("用电") || n.contains("电费") || n.contains("购电")
            } ?: items.firstOrNull { o ->
                o.str("txcode").equals("elecdetails", ignoreCase = true)
            }
            return elec?.str("id") to labels
        }

        internal fun extractElecPayProIdFromHtml(html: String): String? {
            val elecSpecific = Regex("""elecdetails[^"'<>]{0,160}payProId=(\d{1,6})""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1)
            if (!elecSpecific.isNullOrBlank()) return elecSpecific
            return Regex("""payProId['"]?\s*[:=]\s*['"]?(\d{1,6})""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1)
        }

        internal fun parseRoomList(raw: String): List<WanxiaoRoomNode> {
            val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                ?: throw AppError.Parse("宿舍列表返回格式异常")
            val arr = root["roomlist"] as? JsonArray ?: return emptyList()
            return arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = o.str("id").orEmpty()
                val name = o.str("name").orEmpty()
                if (id.isNotBlank() && name.isNotBlank()) WanxiaoRoomNode(id, name) else null
            }
        }

        internal fun parseCloudRoomState(raw: String, fallbackName: String): ElectricityReading {
            val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                ?: throw AppError.Parse("云缴费电费响应格式异常")
            val code = root.str("returncode") ?: root.str("code")
            if (code.equals("FAIL", true) || code == "-400" || code == "ERROR") {
                val msg = root.str("returnmsg") ?: root.str("msg") ?: "房间编码或会话无效"
                throw AppError.Parse("云缴费电费返回异常：$msg")
            }
            val qtyStr = root.str("quantity") ?: root.str("odd") ?: root.str("remain")
            val numericToken = qtyStr?.replace(",", "")?.let { CLOUD_READING_NUMBER.find(it)?.value }
            val kwh = numericToken?.toDoubleOrNull()?.takeIf { it.isFinite() }
                ?: throw AppError.Parse("未在响应中找到剩余电量数值")
            val desc = root.str("description")?.takeIf { it.isNotBlank() } ?: fallbackName
            return ElectricityReading(
                timestampMillis = System.currentTimeMillis(),
                dateKey = LocalDate.now().toString(),
                remainingKwh = kwh,
                roomFullName = desc,
                sourceLabel = "完美校园云缴费",
            )
        }

        /** 水表判定：bt=1（冷水/预付费水表）、bt=2（热水表）以及设备名明确为水表的条目一律排除出电表。 */
        internal fun isWaterMeterItem(o: JsonObject): Boolean {
            val bt = o.str("bussnesstype") ?: o.str("businesstype")
            if (bt == "1" || bt == "2") return true
            val dev = o.str("devicename").orEmpty()
            return dev.contains("水表") || dev.contains("冷水") || dev.contains("热水")
        }

        /** 解析智能水电 `getbindroom` 返回的单房间或多房间列表，只保留真正含电表条目的房间。 */
        internal fun parseGetBindRoomResponse(raw: String): List<BoundDormMeter> {
            val outer = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                ?: throw AppError.Parse("智能水电返回格式异常")
            val outerCode = outer.str("code_")
            val outerOk = if (outerCode != null) {
                outerCode == "0" && !outer.str("result_").equals("false", ignoreCase = true)
            } else {
                outer.str("result_").equals("true", ignoreCase = true)
            }
            if (!outerOk) {
                val msg = outer.str("message_") ?: outer.str("exception_") ?: "学校编码不存在或服务异常"
                throw AppError.Parse("智能水电接口提示：$msg")
            }
            val bodyObj = unwrapSwaeBody(outer)
                ?: throw AppError.Parse("智能水电响应缺少 body 数据")
            val innerResult = bodyObj.str("result")
            if (innerResult != null && innerResult != "0") {
                val msg = bodyObj.str("message") ?: bodyObj.str("msg") ?: "错误码 $innerResult"
                throw AppError.Parse("智能水电返回：$msg")
            }
            if (bodyObj.str("existflag") == "0") return emptyList()

            val roomObjs: List<JsonObject> = when {
                bodyObj["roomlist"] is JsonArray && (bodyObj["roomlist"] as JsonArray).isNotEmpty() ->
                    (bodyObj["roomlist"] as JsonArray).mapNotNull { it as? JsonObject }
                bodyObj.str("roomverify") != null || bodyObj.str("roomfullname") != null ->
                    listOf(bodyObj)
                else -> emptyList()
            }

            return roomObjs.mapIndexedNotNull { idx, room ->
                val rv = room.str("roomverify").orEmpty()
                val name = room.str("roomfullname")
                    ?: room.str("roomname")
                    ?: room.str("roomName")
                    ?: "宿舍 ${idx + 1}"
                val detailArr = (room["detaillist"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
                val elecDetail = pickElectricityItem(detailArr)
                    ?: if (detailArr.isEmpty()) {
                        room.takeIf { !isWaterMeterItem(it) && it.dbl("odd") != null }
                    } else {
                        null
                    }
                if (elecDetail == null) {
                    // 只有水表（bt=1/2）或没有任何电表条目的房间不生成电表，更不能把水量当 kWh。
                    null
                } else {
                    val statusText = when (elecDetail.str("status")) {
                        "1" -> "正常送电"
                        "0" -> "已断电"
                        else -> elecDetail.str("status").orEmpty()
                    }
                    BoundDormMeter(
                        roomVerify = rv.ifBlank { "room_$idx" },
                        roomName = name,
                        deviceName = elecDetail.str("devicename").orEmpty(),
                        remainingKwh = elecDetail.dbl("odd")?.takeIf { it.isFinite() },
                        totalUsedKwh = elecDetail.dbl("use")?.takeIf { it.isFinite() },
                        statusLabel = statusText,
                    )
                }
            }.distinctBy { it.roomVerify }
        }

        internal fun parseSwaeResponse(raw: String, fallbackName: String): Pair<ElectricityReading, List<DailyElectricUse>> {
            val res = parseSwaeIndexResult(raw, fallbackName)
            return res.reading to res.weekly
        }

        internal fun parseSwaeIndexResult(raw: String, fallbackName: String): SwaeIndexResult {
            val outer = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                ?: throw AppError.Parse("电费接口返回格式异常")
            if (outer.str("result_").equals("false", ignoreCase = true)) {
                throw AppError.Parse(outer.str("message_") ?: outer.str("exception_") ?: "电费查询失败")
            }
            val outerCode = outer.str("code_")
            if (outerCode != null && outerCode != "0") {
                throw AppError.Parse(outer.str("message_") ?: "电费查询失败（code=$outerCode）")
            }
            val bodyObj = unwrapSwaeBody(outer)
                ?: throw AppError.Parse("未从电费响应中解出 body 数据")
            val bodyResult = bodyObj.str("result")
            if (bodyResult != null && bodyResult != "0") {
                throw AppError.Parse(bodyObj.str("message") ?: bodyObj.str("msg") ?: "电费查询失败（result=$bodyResult）")
            }

            val roomName = bodyObj.str("roomfullname")?.takeIf { it.isNotBlank() } ?: fallbackName
            val modList = (bodyObj["modlist"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            val detailList = (bodyObj["detaillist"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            // 只有在两个列表都缺失时才允许把 body 本身当作单表响应；且必须不是水表。
            val bodyAsMeter = if (modList.isEmpty() && detailList.isEmpty()) {
                bodyObj.takeIf {
                    !isWaterMeterItem(it) && (it.dbl("odd") != null || it.dbl("quantity") != null)
                }
            } else {
                null
            }
            val targetMod = pickElectricityItem(modList)
                ?: pickElectricityItem(detailList)
                ?: bodyAsMeter
                ?: throw AppError.Parse("未找到有效电表读数（响应仅含水表或无电表），无法读取剩余电量")

            val kwh = targetMod.dbl("odd") ?: targetMod.dbl("quantity")
                ?: throw AppError.Parse("未找到剩余电量（请核对学校编码与学号）")
            if (!kwh.isFinite()) throw AppError.Parse("剩余电量数值异常")
            val dayUse = (targetMod.dbl("todayuse") ?: targetMod.dbl("dayuse"))?.takeIf { it.isFinite() }
            val unitPrice = targetMod.dbl("price")?.takeIf { it.isFinite() }
            val lineStatus = extractStatusLabel(targetMod)

            val weekly = parseWeeklyUses(targetMod["weekuselist"])

            // 同步解析同宿舍预付费水表（bt=1/2 或设备名含“水表/冷水/热水”）
            val waterMod = (modList + detailList).firstOrNull { isWaterMeterItem(it) }
            val waterMeter = waterMod?.dbl("odd")?.takeIf { it.isFinite() }?.let { tons ->
                DormWaterMeter(
                    remainingTons = tons,
                    todayUseTons = (waterMod.dbl("todayuse") ?: waterMod.dbl("dayuse"))?.takeIf { it.isFinite() },
                    unitPriceYuan = waterMod.dbl("price")?.takeIf { it.isFinite() },
                    statusLabel = extractStatusLabel(waterMod),
                    deviceName = waterMod.str("devicename").orEmpty(),
                    weeklyDailyUses = parseWeeklyUses(waterMod["weekuselist"]),
                )
            }

            val reading = ElectricityReading(
                timestampMillis = System.currentTimeMillis(),
                dateKey = LocalDate.now().toString(),
                remainingKwh = kwh,
                roomFullName = roomName,
                todayUseKwh = dayUse,
                unitPriceYuan = unitPrice,
                lineStatusLabel = lineStatus,
                sourceLabel = "智能水电免登录",
            )
            return SwaeIndexResult(reading = reading, weekly = weekly, waterMeter = waterMeter)
        }

        private fun parseWeeklyUses(el: JsonElement?): List<DailyElectricUse> =
            (el as? JsonArray).orEmpty().mapNotNull { item ->
                val o = item as? JsonObject ?: return@mapNotNull null
                val d = o.str("daydate") ?: o.str("date") ?: return@mapNotNull null
                val use = (o.dbl("dayuse") ?: o.dbl("use"))?.takeIf { it.isFinite() } ?: return@mapNotNull null
                if (d.isNotBlank()) DailyElectricUse(d, o.str("weekday").orEmpty(), use) else null
            }

        private fun extractStatusLabel(mod: JsonObject): String {
            val lineDesc = (mod["linestatus"] as? JsonArray)
                ?.firstOrNull()
                ?.let { it as? JsonObject }
                ?.str("desc")
                ?.substringAfter(':')
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            if (lineDesc != null) return lineDesc
            val modDesc = (mod["modstatus"] as? JsonArray)
                ?.firstOrNull()
                ?.let { it as? JsonObject }
                ?.str("desc")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            if (modDesc != null) return modDesc
            return when (mod.str("status")) {
                "1" -> "正常送电"
                "0" -> "已断电"
                else -> ""
            }
        }

        private fun unwrapSwaeBody(outer: JsonObject): JsonObject? {
            val bodyEl: JsonElement? = outer["body"]
            return when (bodyEl) {
                is JsonObject -> bodyEl
                is JsonPrimitive -> runCatching {
                    json.parseToJsonElement(bodyEl.contentOrNull.orEmpty()) as? JsonObject
                }.getOrNull()
                else -> outer
            }
        }

        /**
         * 只挑选真正的电表条目：先排除 bt=1/bt=2 及设备名含水的条目；
         * 若排除后为空必须返回 null（绝不 `ifEmpty { items }` 把水表回退成电表）。
         */
        internal fun pickElectricityItem(items: List<JsonObject>): JsonObject? {
            if (items.isEmpty()) return null
            val nonWater = items.filterNot { isWaterMeterItem(it) }
            if (nonWater.isEmpty()) return null
            return nonWater.firstOrNull { o ->
                val bt = o.str("bussnesstype") ?: o.str("businesstype")
                bt == "0"
            } ?: nonWater.firstOrNull { o ->
                o.str("devicename").orEmpty().contains("电")
            } ?: nonWater.first()
        }

        internal fun mergeHistory(
            existing: List<ElectricityReading>,
            latest: ElectricityReading,
        ): List<ElectricityReading> {
            val filtered = existing.filterNot { it.dateKey == latest.dateKey }
            return (filtered + latest)
                .sortedBy { it.timestampMillis }
                .takeLast(90)
        }

        private fun JsonObject.str(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

        private fun JsonObject.dbl(key: String): Double? {
            val p = this[key] as? JsonPrimitive ?: return null
            return p.doubleOrNull ?: p.contentOrNull?.trim()?.toDoubleOrNull()
        }
    }
}
