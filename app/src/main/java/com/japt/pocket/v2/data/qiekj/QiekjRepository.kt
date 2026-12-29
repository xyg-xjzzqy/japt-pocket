package com.japt.pocket.v2.data.qiekj

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.TransportFailure
import com.japt.pocket.v2.core.network.WebHttp
import com.japt.pocket.v2.core.usage.ActiveRunObservation
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.domain.controlplane.ControlPlaneGateway
import com.japt.pocket.v2.domain.controlplane.ControlPlaneModuleIds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
import java.util.concurrent.atomic.AtomicLong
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
    private val controlPlane: ControlPlaneGateway,
) {
    internal constructor(
        http: OkHttpClient,
        tokenStore: TokenStore,
        cacheStore: EncryptedCacheStore,
    ) : this(http, tokenStore, cacheStore, ControlPlaneGateway.PASS_THROUGH)

    private fun apiBaseUrl(): String =
        controlPlane.endpoint(ControlPlaneModuleIds.QIEKJ, "apiBase", QiekjSigner.BASE_URL)
    private val accountEpoch = AtomicLong(0L)
    private val accountMutex = Mutex()

    private data class AccountRequest(
        val token: String,
        val fingerprint: String,
        val epoch: Long,
    )

    /** 饮水机同步响应里与结束/结算有关的最小证据；只在明确停止时采用其中的账单标识。 */
    private data class WaterSyncEvidence(
        val observation: ActiveRunObservation,
        val identify: String = "",
    )

    private val _loggedIn = MutableStateFlow(!currentToken().isNullOrBlank())
    val loggedIn: StateFlow<Boolean> = _loggedIn.asStateFlow()

    private fun currentOwnerFingerprint(): String? =
        currentToken()?.let(QiekjOperationLogic::accountFingerprint)

    fun observeSnapshot(): Flow<QiekjCachedSnapshot> =
        combine(_loggedIn, cacheStore.observe(CACHE_KEY, QiekjCachedSnapshot.serializer())) { loggedIn, cached ->
            val fp = if (loggedIn) currentOwnerFingerprint() else null
            val snap = cached?.value
            if (fp != null && snap != null && (snap.ownerFingerprint.isBlank() || snap.ownerFingerprint == fp)) {
                snap
            } else {
                QiekjCachedSnapshot()
            }
        }.distinctUntilChanged()

    fun observeActiveRun(): Flow<QiekjActiveRun?> =
        combine(_loggedIn, cacheStore.observe(KEY_ACTIVE_RUN, QiekjActiveRun.serializer())) { loggedIn, cached ->
            val fp = if (loggedIn) currentOwnerFingerprint() else null
            val run = cached?.value
            if (fp != null && run != null && (run.ownerFingerprint.isBlank() || run.ownerFingerprint == fp)) {
                run
            } else {
                null
            }
        }
            // 快照/其他缓存的写入不应被误当作活跃单变化；否则会重启前台探测并打断自动对账。
            .distinctUntilChanged()

    fun observePendingPrepay(): Flow<QiekjPendingPrepay?> =
        combine(_loggedIn, cacheStore.observe(KEY_PENDING_PREPAY, QiekjPendingPrepay.serializer())) { loggedIn, cached ->
            val fp = if (loggedIn) currentOwnerFingerprint() else null
            val wal = cached?.value
            if (fp != null && wal != null && (wal.ownerFingerprint.isBlank() || wal.ownerFingerprint == fp)) {
                wal
            } else {
                null
            }
        }.distinctUntilChanged()

    private suspend fun persistActiveRun(run: QiekjActiveRun?) {
        if (run == null) {
            cacheStore.clearKey(KEY_ACTIVE_RUN)
        } else {
            cacheStore.put(KEY_ACTIVE_RUN, null, run, QiekjActiveRun.serializer())
        }
    }

    private suspend fun persistPendingPrepay(prepay: QiekjPendingPrepay?) {
        if (prepay == null) {
            cacheStore.clearKey(KEY_PENDING_PREPAY)
        } else {
            cacheStore.put(KEY_PENDING_PREPAY, null, prepay, QiekjPendingPrepay.serializer())
        }
    }

    suspend fun clearPendingPrepay(): Boolean {
        val req = try {
            beginRequest()
        } catch (_: AppError) {
            return false
        }
        return accountMutex.withLock {
            if (accountEpoch.get() != req.epoch || currentToken() != req.token) {
                false
            } else {
                persistPendingPrepay(null)
                true
            }
        }
    }

    /**
     * 用户手动确认清除本地进度。等待锁期间若账号/令牌已变化，不能删到新账号的运行卡片。
     * 返回是否真正清除；调用方据此给出准确提示。
     */
    suspend fun clearLocalActiveRun(): Boolean {
        val req = try {
            beginRequest()
        } catch (_: AppError) {
            return false
        }
        return accountMutex.withLock {
            if (accountEpoch.get() != req.epoch || currentToken() != req.token) {
                false
            } else {
                val storedFp = tokenStore.getSecret(SEC_ACCOUNT_FP)
                if (!storedFp.isNullOrBlank() && storedFp != req.fingerprint) {
                    false
                } else {
                    persistActiveRun(null)
                    true
                }
            }
        }
    }

    fun currentToken(): String? = tokenStore.getSecret(SEC_TOKEN)?.takeIf { it.isNotBlank() }

    fun currentAccountEpoch(): Long = accountEpoch.get()

    private fun beginRequest(): AccountRequest {
        val tk = requireToken()
        return AccountRequest(
            token = tk,
            fingerprint = QiekjOperationLogic.accountFingerprint(tk),
            epoch = accountEpoch.get(),
        )
    }

    private fun ensureCurrent(req: AccountRequest) {
        if (accountEpoch.get() != req.epoch || currentToken() != req.token) {
            throw AppError.Business("账号已切换，已忽略上一账号的请求结果")
        }
    }

    /** 首次使用、缓存来自旧版本或账号指纹变化时，先清掉不属于当前账号的本机状态。 */
    private suspend fun ensureAccountScope(req: AccountRequest) {
        accountMutex.withLock {
            ensureCurrent(req)
            val storedFp = tokenStore.getSecret(SEC_ACCOUNT_FP)
            val snap = cacheStore.get(CACHE_KEY, QiekjCachedSnapshot.serializer())?.value
            val active = cacheStore.get(KEY_ACTIVE_RUN, QiekjActiveRun.serializer())?.value
            val pendingPrepay = cacheStore.get(KEY_PENDING_PREPAY, QiekjPendingPrepay.serializer())?.value
            val foreign = storedFp != req.fingerprint ||
                (snap != null && snap.ownerFingerprint != req.fingerprint) ||
                (active != null && active.ownerFingerprint != req.fingerprint) ||
                (pendingPrepay != null && pendingPrepay.ownerFingerprint != req.fingerprint)
            if (foreign) {
                cacheStore.clearKey(CACHE_KEY)
                persistActiveRun(null)
                persistPendingPrepay(null)
                tokenStore.putSecret(SEC_ACCOUNT_FP, req.fingerprint)
            }
        }
    }

    suspend fun saveToken(rawToken: String, phoneHint: String? = null) {
        val clean = rawToken.trim()
        val cleanPhone = phoneHint?.trim().orEmpty()
        accountMutex.withLock {
            val previousToken = currentToken()
            val previousFp = previousToken?.let(QiekjOperationLogic::accountFingerprint)
                ?: tokenStore.getSecret(SEC_ACCOUNT_FP)
            val previousPhone = tokenStore.getSecret(SEC_ACCOUNT_PHONE)?.trim().orEmpty()
                .ifBlank { cacheStore.get(CACHE_KEY, QiekjCachedSnapshot.serializer())?.value?.account?.phone?.trim().orEmpty() }
            val nextFp = clean.takeIf { it.isNotBlank() }?.let(QiekjOperationLogic::accountFingerprint)
            val sameAccount = nextFp != null && (
                previousFp == nextFp ||
                    (cleanPhone.isNotBlank() && previousPhone.isNotBlank() && cleanPhone == previousPhone)
                )
            accountEpoch.incrementAndGet()
            tokenStore.putSecret(SEC_TOKEN, clean.ifBlank { null })
            if (cleanPhone.isNotBlank()) tokenStore.putSecret(SEC_ACCOUNT_PHONE, cleanPhone)
            if (nextFp == null || !sameAccount) {
                cacheStore.clearKey(CACHE_KEY)
                persistActiveRun(null)
                persistPendingPrepay(null)
                if (nextFp == null) tokenStore.putSecret(SEC_ACCOUNT_PHONE, null)
            } else if (previousFp != nextFp) {
                // 同手机号会话过期重登：迁移缓存、活跃单与预付费 WAL 的归属指纹，不丢失未结算订单。
                cacheStore.get(CACHE_KEY, QiekjCachedSnapshot.serializer())?.value?.let { snap ->
                    cacheStore.put(CACHE_KEY, null, snap.copy(ownerFingerprint = nextFp), QiekjCachedSnapshot.serializer())
                }
                cacheStore.get(KEY_ACTIVE_RUN, QiekjActiveRun.serializer())?.value?.let { run ->
                    persistActiveRun(run.copy(ownerFingerprint = nextFp, accountPhone = cleanPhone.ifBlank { run.accountPhone }))
                }
                cacheStore.get(KEY_PENDING_PREPAY, QiekjPendingPrepay.serializer())?.value?.let { wal ->
                    persistPendingPrepay(wal.copy(ownerFingerprint = nextFp, accountPhone = cleanPhone.ifBlank { wal.accountPhone }))
                }
            }
            tokenStore.putSecret(SEC_ACCOUNT_FP, nextFp)
            _loggedIn.value = clean.isNotBlank()
        }
    }

    suspend fun logout() {
        accountMutex.withLock {
            accountEpoch.incrementAndGet()
            cacheStore.clearKey(CACHE_KEY)
            persistActiveRun(null)
            persistPendingPrepay(null)
            tokenStore.putSecret(SEC_ACCOUNT_FP, null)
            tokenStore.putSecret(SEC_ACCOUNT_PHONE, null)
            tokenStore.putSecret(SEC_TOKEN, null)
            _loggedIn.value = false
        }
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
        saveToken(tk, phoneHint = phone.trim())
        tk
    }

    suspend fun refreshDashboard(): QiekjCachedSnapshot = withContext(Dispatchers.IO) {
        val req = beginRequest()
        val tk = req.token
        ensureAccountScope(req)
        currentCoroutineContext().ensureActive()
        val failures = mutableListOf<Throwable>()
        var stopForRelogin = false

        fun record(result: Result<*>) {
            val error = result.exceptionOrNull() ?: return
            failures += error
            if (error is AppError.ReLoginRequired) stopForRelogin = true
        }

        // 每个子请求单独判定成败：失败保留旧字段，只有明确成功才更新（列表为空也会被采用）。
        val infoData: JsonObject? = if (stopForRelogin) null else {
            val result = refreshAttempt {
                val obj = postForm("/user/info", mapOf("token" to tk), tk)
                ensureOk(obj, "刷新胖乖账户信息失败")
                requireRefreshDataObject(obj, "账户信息")
            }
            currentCoroutineContext().ensureActive()
            ensureCurrent(req)
            record(result)
            result.getOrNull()
        }

        var balData: JsonObject? = null
        var signedNew: Boolean? = null
        var latestDevices: List<QiekjDevice>? = null
        var orders: List<QiekjOrderItem>? = null

        if (!stopForRelogin) {
            // 第一阶段 /user/info 已完成鉴权门控：其余 4 路只读接口并发拉取（5 RTT → 2 RTT），
            // 仍按固定顺序汇总异常与部分更新语义。
            val (balRes, signRes, devRes, ordRes) = coroutineScope {
                val balTask = async(Dispatchers.IO) {
                    refreshAttempt {
                        val obj = postForm("/user/balance", mapOf("shopId" to "", "token" to tk), tk)
                        ensureOk(obj, "刷新胖乖余额失败")
                        requireRefreshDataObject(obj, "账户余额")
                    }
                }
                val signTask = async(Dispatchers.IO) {
                    refreshAttempt {
                        val obj = postForm("/signin/todaySignIn", mapOf("token" to tk), tk)
                        ensureOk(obj, "刷新今日签到状态失败")
                        parseTodaySignedIn(obj)
                    }
                }
                val devTask = async(Dispatchers.IO) {
                    refreshAttempt {
                        val devObj = postForm("/goods/latestUsed", mapOf("categoryCode" to "", "token" to tk), tk)
                        ensureOk(devObj, "刷新常用设备失败")
                        parseDevicesStrict(devObj["data"])
                    }
                }
                val ordTask = async(Dispatchers.IO) {
                    refreshAttempt {
                        val ordObj = postForm(
                            "/order/list",
                            mapOf("page" to "1", "pageSize" to "20", "displayTag" to "0", "token" to tk),
                            tk,
                        )
                        ensureOk(ordObj, "刷新胖乖订单失败")
                        parseOrdersStrict(ordObj["data"])
                    }
                }
                listOf(balTask.await(), signTask.await(), devTask.await(), ordTask.await())
            }
            currentCoroutineContext().ensureActive()
            ensureCurrent(req)

            @Suppress("UNCHECKED_CAST")
            val typedBal = balRes as Result<JsonObject>
            record(typedBal)
            balData = typedBal.getOrNull()

            @Suppress("UNCHECKED_CAST")
            val typedSign = signRes as Result<Boolean>
            record(typedSign)
            signedNew = typedSign.getOrNull()

            @Suppress("UNCHECKED_CAST")
            val typedDev = devRes as Result<List<QiekjDevice>>
            record(typedDev)
            latestDevices = typedDev.getOrNull()

            @Suppress("UNCHECKED_CAST")
            val typedOrd = ordRes as Result<List<QiekjOrderItem>>
            record(typedOrd)
            orders = typedOrd.getOrNull()
        }

        currentCoroutineContext().ensureActive()
        ensureCurrent(req)
        val anySuccess = infoData != null || balData != null || signedNew != null || latestDevices != null || orders != null
        if (!anySuccess) throw selectRefreshFailure(failures)

        val committed = accountMutex.withLock {
            ensureCurrent(req)
            currentCoroutineContext().ensureActive()
            val oldStored = cacheStore.get(CACHE_KEY, QiekjCachedSnapshot.serializer())?.value
            val old = oldStored?.takeIf { it.ownerFingerprint == req.fingerprint } ?: QiekjCachedSnapshot()
            ensureCurrent(req)
            currentCoroutineContext().ensureActive()
            // 网络请求返回后再次校验账号代次；旧账号的响应不得写入新账号缓存。
            val mergedDevices = if (latestDevices != null) mergeDevices(latestDevices, old.devices) else old.devices
            val account = QiekjAccountInfo(
                userName = infoData?.str("userName") ?: infoData?.str("realName") ?: old.account.userName,
                phone = infoData?.str("phone") ?: old.account.phone,
                campusName = infoData?.str("campusName") ?: old.account.campusName,
                balanceYuan = balData?.str("balance") ?: infoData?.str("balance") ?: old.account.balanceYuan,
                tokenCoin = balData?.str("tokenCoin") ?: old.account.tokenCoin,
                integral = balData?.str("integral") ?: old.account.integral,
                // 签到状态只由今日签到接口的明确结果更新；失败或字段缺失时保留旧值。
                signedInToday = signedNew ?: old.account.signedInToday,
            )
            if (account.phone.isNotBlank()) {
                tokenStore.putSecret(SEC_ACCOUNT_PHONE, account.phone)
            }
            val snap = QiekjCachedSnapshot(
                account = account,
                devices = mergedDevices,
                orders = orders ?: old.orders,
                ownerFingerprint = req.fingerprint,
            )
            ensureCurrent(req)
            currentCoroutineContext().ensureActive()
            cacheStore.put(CACHE_KEY, null, snap, QiekjCachedSnapshot.serializer())
            snap
        }
        if (failures.isNotEmpty()) throw selectRefreshFailure(failures)
        committed
    }

    /** 每日一键签到领胖乖积分。 */
    suspend fun doDailySignIn(): String = withContext(Dispatchers.IO) {
        val req = beginRequest()
        val tk = req.token
        ensureAccountScope(req)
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
        accountMutex.withLock {
            ensureCurrent(req)
            val snap = cacheStore.get(CACHE_KEY, QiekjCachedSnapshot.serializer())?.value
                ?.takeIf { it.ownerFingerprint == req.fingerprint } ?: QiekjCachedSnapshot()
            cacheStore.put(
                CACHE_KEY,
                null,
                snap.copy(
                    account = snap.account.copy(signedInToday = true, integral = total ?: snap.account.integral),
                    ownerFingerprint = req.fingerprint,
                ),
                QiekjCachedSnapshot.serializer(),
            )
        }
        buildString {
            append("签到成功")
            if (!days.isNullOrBlank()) append(" · 累计 $days 天")
            if (!total.isNullOrBlank()) append(" · 当前积分 $total")
        }
    }

    /** 扫码或手输 SN 识别胖乖设备并加入本地常用列表（支持短链跳转解析与路径尾段 NQT 回退）。 */
    suspend fun scanAndAddDevice(rawInput: String): QiekjDevice = withContext(Dispatchers.IO) {
        val trimmed = rawInput.trim()
        var parsed = QiekjSigner.parseScanInput(trimmed)
        if (parsed.loginToken != null) {
            saveToken(parsed.loginToken)
            throw AppError.Business("已导入登录 Token，正在同步账号信息")
        }
        if (!parsed.hasExplicitParams && trimmed.startsWith("http", ignoreCase = true)) {
            resolveRedirectScanPayload(trimmed)?.let { parsed = it }
        }
        if (!parsed.isValidDevice) {
            throw AppError.Business("无法识别胖乖设备二维码或 SN，请核对后重试")
        }
        val req = beginRequest()
        val tk = req.token
        ensureAccountScope(req)
        var res = postForm(
            path = "/goods/scan/v2",
            fields = mapOf(
                "NQT" to parsed.nqt,
                "SN" to parsed.sn,
                "IMEI" to parsed.imei,
                "token" to tk,
            ),
            token = tk,
        )
        // 无显式参数名、仅从短链路径尾段提取的标识可能是 NQT 而非 SN；只读查询失败时回退试一次 NQT。
        if (!isEnvelopeOk(res) && parsed.fromUrlTail && parsed.nqt.isBlank() && parsed.sn.isNotBlank() &&
            !isReLoginRejection(res, res.str("msg") ?: res.str("message").orEmpty())
        ) {
            val fallbackRes = runCatching {
                postForm(
                    path = "/goods/scan/v2",
                    fields = mapOf(
                        "NQT" to parsed.sn,
                        "SN" to "",
                        "IMEI" to "",
                        "token" to tk,
                    ),
                    token = tk,
                )
            }.getOrNull()
            if (fallbackRes != null && isEnvelopeOk(fallbackRes)) {
                res = fallbackRes
            }
        }
        ensureOk(res, "识别设备失败")
        val dataObj = res["data"] as? JsonObject ?: throw AppError.Business("未查到对应胖乖设备")
        val dev = parseSingleDevice(dataObj)?.copy(favorite = true)
            ?: throw AppError.Parse("设备数据缺少 goodsId")
        accountMutex.withLock {
            ensureCurrent(req)
            val old = cacheStore.get(CACHE_KEY, QiekjCachedSnapshot.serializer())?.value
                ?.takeIf { it.ownerFingerprint == req.fingerprint } ?: QiekjCachedSnapshot()
            val next = old.copy(
                devices = mergeDevices(listOf(dev), old.devices),
                ownerFingerprint = req.fingerprint,
            )
            cacheStore.put(CACHE_KEY, null, next, QiekjCachedSnapshot.serializer())
        }
        dev
    }

    /** 针对不含显式 NQT/SN 参数的胖乖短链二维码，只读探测最多 2 跳 302 Location 提取设备参数。 */
    private fun resolveRedirectScanPayload(startUrl: String): QiekjSigner.ParsedScan? {
        val noRedirectClient = http.newBuilder().followRedirects(false).followSslRedirects(false).build()
        var current = startUrl
        repeat(2) {
            val loc = runCatching {
                val req = Request.Builder()
                    .url(current)
                    .header("User-Agent", QiekjSigner.USER_AGENT)
                    .get()
                    .build()
                noRedirectClient.newCall(req).execute().use { resp ->
                    resp.header("Location")?.trim()
                }
            }.getOrNull() ?: return null
            val parsed = QiekjSigner.parseScanInput(loc)
            if (parsed.hasExplicitParams) return parsed
            if (!loc.startsWith("http://", ignoreCase = true) && !loc.startsWith("https://", ignoreCase = true)) {
                return null
            }
            current = loc
        }
        return null
    }

    suspend fun removeDevice(goodsId: String) {
        val req = beginRequest()
        ensureAccountScope(req)
        accountMutex.withLock {
            ensureCurrent(req)
            val old = cacheStore.get(CACHE_KEY, QiekjCachedSnapshot.serializer())?.value
                ?.takeIf { it.ownerFingerprint == req.fingerprint } ?: return@withLock
            val next = old.copy(devices = old.devices.filterNot { it.goodsId == goodsId }, ownerFingerprint = req.fingerprint)
            cacheStore.put(CACHE_KEY, null, next, QiekjCachedSnapshot.serializer())
        }
    }

    /**
     * 读取设备最新详情（在线状态、故障信息、蓝牙标识、IMEI、计量单位）与可选套餐 SKU：
     * - 明确透传 `/goods/normal/skus` 业务报错与未支付订单（code=2128），不再吞错；
     * - 解析 `extAttr.level` 真实计量单价，并在 `details` 发现故障/离线时直接给出明确原因。
     */
    suspend fun inspectDevice(
        device: QiekjDevice,
        onProgress: (String) -> Unit = {},
    ): QiekjInspectResult = withContext(Dispatchers.IO) {
        val req = beginRequest()
        val tk = req.token
        ensureAccountScope(req)
        onProgress("正在读取设备状态…")
        val detRes = postForm("/goods/normal/details", mapOf("goodsId" to device.goodsId, "token" to tk), tk)
        ensureOk(detRes, "读取设备详情失败")
        val det = detRes["data"] as? JsonObject

        val errCode = det?.str("deviceErrorCode")?.takeIf { it != "0" }
        val errMsg = det?.str("deviceErrorMsg")
        if (!errCode.isNullOrBlank()) {
            throw AppError.Business(errMsg ?: "设备状态异常（错误码 $errCode），请核对设备")
        }

        val soldState = det?.int("soldState")
        val isBluetooth = det?.int("isBluetooth") == 1 || det?.bool("isBluetooth") == true
        val enriched = device.copy(
            goodsName = det?.str("name")?.ifBlank { device.goodsName } ?: device.goodsName,
            categoryCode = det?.str("categoryCode")?.ifBlank { device.categoryCode } ?: device.categoryCode,
            imei = det?.str("imei")?.ifBlank { device.imei } ?: device.imei,
            orgId = det?.str("orgId")?.ifBlank { device.orgId } ?: device.orgId,
            shopId = det?.str("shopId")?.ifBlank { device.shopId } ?: device.shopId,
            isBluetooth = isBluetooth,
            soldState = soldState,
        )
        if (soldState != null && soldState != 1) {
            throw AppError.Business("该设备当前离线或暂不可用（状态码 $soldState），请确认设备在线后再试")
        }

        onProgress("正在查询可用档位与费率…")
        val skuRes = postForm("/goods/normal/skus", mapOf("goodsId" to device.goodsId, "token" to tk), tk)
        val unpaid = extractUnpaidOrder(skuRes, enriched)
        if (unpaid != null) {
            val payPrice = unpaid.orderId?.let { oid ->
                runCatching { fetchOrderDetail(oid, tk)?.str("payPrice") }.getOrNull()
            }
            ensureCurrent(req)
            return@withContext unpaid.copy(payPriceYuan = payPrice)
        }
        ensureOk(skuRes, "获取设备档位失败")

        val meteredUnit = resolveMeteredUnit(det, enriched.category)
        val skus = parseSkus(skuRes["data"], meteredUnit = meteredUnit)
            .ifEmpty { parseSkus(det?.get("skus") ?: det?.get("skuList"), meteredUnit = meteredUnit) }
        if (skus.isEmpty()) {
            val hint = buildString {
                append("设备暂未返回可用档位")
                if (soldState != null) append("（状态码 $soldState）")
                if (isBluetooth) append("，该设备可能仅支持蓝牙连接")
                append("，请确认设备在线或稍后重试")
            }
            throw AppError.Business(hint)
        }
        ensureCurrent(req)
        QiekjInspectResult.Ready(device = enriched, skus = skus)
    }

    /**
     * 用户手动结清未支付订单：先核对服务端状态，仅待支付时发起一次自动扣款。
     * 返回 UNCERTAIN 时订单可能已扣款，界面必须提示核对而不是再次支付。
     */
    suspend fun settleUnpaidOrder(orderNo: String, orderId: String? = null): QiekjPaymentResult = withContext(Dispatchers.IO) {
        val req = beginRequest()
        settleUnpaidOrderRequested(orderNo, orderId, req)
    }

    private suspend fun settleUnpaidOrderRequested(orderNo: String, orderId: String?, req: AccountRequest): QiekjPaymentResult {
        ensureAccountScope(req)
        var resolvedOrderId = orderId?.takeIf { it.isNotBlank() }
        if (resolvedOrderId == null && orderNo.isNotBlank()) {
            // 未传 orderId 时先查最近订单反查 orderId，避免绕过 /order/detail 对已支付订单重复扣款。
            resolvedOrderId = findOrderIdByOrderNo(orderNo, req)
        }
        if (resolvedOrderId.isNullOrBlank()) {
            if (orderNo.isBlank()) {
                return QiekjPaymentResult(QiekjPaymentStatus.UNCERTAIN, "缺少订单号，无法核对支付结果，请勿重复支付")
            }
            return attemptAutomaticPayment(orderNo, req)
        }
        val detail = fetchOrderDetailForDecision(resolvedOrderId, req)
            ?: return QiekjPaymentResult(QiekjPaymentStatus.UNCERTAIN, "无法读取订单状态，请稍后核对，切勿重复支付")
        val payPrice = detail.str("payPrice")
        return when (QiekjOperationLogic.classifyOrderStatus(detail["orderStatus"])) {
            QiekjOrderState.PAID -> QiekjPaymentResult(QiekjPaymentStatus.CONFIRMED, "订单已支付")
            QiekjOrderState.TERMINAL_FAILURE ->
                QiekjPaymentResult(QiekjPaymentStatus.REJECTED, "订单已取消、关闭、退款或支付失败，不会重复扣款")
            QiekjOrderState.UNKNOWN ->
                QiekjPaymentResult(QiekjPaymentStatus.UNCERTAIN, "订单状态待核对，请勿重复支付")
            QiekjOrderState.PENDING_PAYMENT -> {
                if (orderNo.isBlank()) {
                    QiekjPaymentResult(QiekjPaymentStatus.UNCERTAIN, "缺少订单号，无法结清${payPrice?.let { "（待付 ¥$it）" }.orEmpty()}，请勿重复支付")
                } else {
                    attemptAutomaticPayment(orderNo, req)
                }
            }
        }
    }

    private suspend fun findOrderIdByOrderNo(orderNo: String, req: AccountRequest): String? {
        if (orderNo.isBlank()) return null
        val list = fetchRecentOrdersSafe(req) ?: return null
        return list.firstOrNull { it.orderNo == orderNo }?.id?.takeIf { it.isNotBlank() }
    }

    private suspend fun fetchRecentOrdersSafe(req: AccountRequest): List<QiekjOrderItem>? {
        val ordObj = try {
            postForm(
                "/order/list",
                mapOf("page" to "1", "pageSize" to "20", "displayTag" to "0", "token" to req.token),
                req.token,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError.ReLoginRequired) {
            throw e
        } catch (_: Throwable) {
            return null
        }
        ensureCurrent(req)
        if (!isEnvelopeOk(ordObj)) return null
        return parseOrders(ordObj["data"])
    }

    /** 启动胖乖饮水机或淋浴器（后付解锁模式，含前置风控与活跃会话持久化；双模设备不因 isBluetooth=1 拦截云端解锁）。 */
    suspend fun startWaterOrShower(
        device: QiekjDevice,
        sku: QiekjSkuOption,
        onProgress: (String) -> Unit = {},
    ): QiekjActiveRun = withContext(Dispatchers.IO) {
        controlPlane.requireNativeWriteAllowed(ControlPlaneModuleIds.QIEKJ)
        val req = beginRequest()
        val tk = req.token
        ensureAccountScope(req)
        val isShower = device.category == QiekjCategory.SHOWER
        val catCode = device.categoryCode.ifBlank { if (isShower) "08" else "04" }

        // 快速拒绝已占用会话的账号，避免为必然失败的启动继续发风控请求；并发启动仍以锁内复查为准。
        accountMutex.withLock {
            ensureCurrent(req)
            requireNoActiveAfterpayRun()
        }

        if (!isShower) {
            onProgress("正在检查后付资格与风控状态…")
            runCatching { postForm("/userIntegral/checkUserIsRisk", mapOf("token" to tk), tk) }
            runCatching {
                postForm("/payChannelRoute/addUserAfterPayChannel", mapOf("method" to "15", "token" to tk), tk)
            }
            if (device.imei.isNotBlank()) {
                runCatching {
                    postForm(
                        "/orderRisk/isCheckLocation",
                        mapOf("categoryCode" to catCode, "imei" to device.imei, "token" to tk),
                        tk,
                    )
                }
            }
        }

        onProgress(if (isShower) "正在下发淋浴启动指令…" else "正在解锁饮水机…")
        val path = if (isShower) "/goods/shower/unlock" else "/goods/water/unlock"
        val fields = if (isShower) {
            mapOf(
                "skuId" to sku.skuId,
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
        // 从检查活跃会话、下发 unlock 到写入 WAL activeRun 必须在同一账号锁内完成；
        // 淋浴 12s msgSync 轮询移出锁外，避免阻塞退出/刷新，且轮询超时前探针核对防丢运行单。
        val phone = tokenStore.getSecret(SEC_ACCOUNT_PHONE).orEmpty()
        val (initialRun, pendingMsgId) = accountMutex.withLock {
            ensureCurrent(req)
            requireNoActiveAfterpayRun()
            val res = postForm(
                path = path,
                fields = fields,
                token = tk,
                riskMeta = RiskMeta(catCode, device.imei),
            )
            ensureOk(res, if (isShower) "启动淋浴失败" else "解锁饮水机失败")
            val resData = res["data"] as? JsonObject
            val orderNo = resData?.str("orderNo") ?: resData?.str("orderId").orEmpty()
            val msgId = resData?.str("msgId").orEmpty()

            if (!isShower && orderNo.isBlank()) {
                throw AppError.Network("饮水机启动响应缺少订单号，无法确认启动结果，请核对设备状态，切勿重复操作")
            }
            if (isShower && orderNo.isBlank() && msgId.isBlank()) {
                throw AppError.Network("淋浴启动响应缺少订单号或指令标识，无法确认启动结果，请核对设备状态")
            }
            ensureCurrent(req)
            val walRun = QiekjActiveRun(
                device = device,
                skuId = sku.skuId,
                orderNo = orderNo,
                ownerFingerprint = req.fingerprint,
                accountPhone = phone,
            )
            persistActiveRun(walRun)
            walRun to (if (isShower && msgId.isNotBlank() && orderNo.isBlank()) msgId else "")
        }

        if (pendingMsgId.isNotBlank()) {
            onProgress("等待淋浴设备响应…")
            var confirmed = false
            var discoveredOrderNo = ""
            for (attempt in 1..12) {
                delay(1_000L)
                val msgData = runCatching {
                    postForm("/machine/msg/sync", mapOf("msgId" to pendingMsgId, "token" to tk), tk)["data"] as? JsonObject
                }.getOrNull() ?: continue
                ensureCurrent(req)
                val st = msgData.str("state")
                val cd = msgData.str("code")
                discoveredOrderNo = msgData.str("orderNo") ?: msgData.str("identify").orEmpty()
                if (st.equals("OK", ignoreCase = true) || cd == "05") {
                    confirmed = true
                    break
                }
                if (!st.isNullOrBlank() || !cd.isNullOrBlank()) {
                    clearConfirmedActive(req, initialRun)
                    throw AppError.Business("淋浴设备启动失败：${msgData.str("msg") ?: st ?: cd}")
                }
            }
            if (!confirmed) {
                // 超时前执行一次只读同步探针：若淋浴已出水则直接按运行中返回，不丢失会话。
                val probe = readActiveSyncEvidence(QiekjCategory.SHOWER, sku.skuId, req)
                when (probe?.observation) {
                    ActiveRunObservation.RUNNING -> {
                        val updated = initialRun.copy(orderNo = probe.identify.ifBlank { discoveredOrderNo })
                        accountMutex.withLock {
                            ensureCurrent(req)
                            persistActiveRun(updated)
                        }
                        return@withContext updated
                    }
                    ActiveRunObservation.STOPPED -> {
                        clearConfirmedActive(req, initialRun)
                        throw AppError.Network("淋浴设备未启动，请确认设备在线后重试")
                    }
                    else -> {
                        holdActiveRun(
                            req, initialRun, discoveredOrderNo, null, null, QiekjStopStatus.STOP_UNCERTAIN,
                            "淋浴启动结果待核对，已保留卡片，请点击「刷新核对状态」确认设备是否已出水",
                        )
                        throw AppError.Network("淋浴设备未及时响应，已保留待核对卡片，请点击「刷新核对状态」确认")
                    }
                }
            }
            if (discoveredOrderNo.isNotBlank()) {
                val updated = initialRun.copy(orderNo = discoveredOrderNo)
                accountMutex.withLock {
                    ensureCurrent(req)
                    persistActiveRun(updated)
                }
                return@withContext updated
            }
        }
        initialRun
    }

    /**
     * 自动检测专用：只读同步一次设备工作状态，不结束设备、不生成/支付账单、不清活跃订单。
     * 仅饮水机与淋浴器支持；响应缺信封、缺 data、缺 workStatus 或账号切换时一律返回 UNKNOWN。
     */
    suspend fun probeWaterOrShowerObservation(run: QiekjActiveRun): ActiveRunObservation =
        withContext(Dispatchers.IO) {
            val category = run.device.category
            if (category != QiekjCategory.WATER && category != QiekjCategory.SHOWER) {
                return@withContext ActiveRunObservation.UNKNOWN
            }
            if (run.skuId.isBlank()) return@withContext ActiveRunObservation.UNKNOWN
            val req = beginRequest()
            if (run.ownerFingerprint.isNotBlank() && run.ownerFingerprint != req.fingerprint) {
                return@withContext ActiveRunObservation.UNKNOWN
            }
            val path = if (category == QiekjCategory.WATER) "/goods/water/sync" else "/goods/shower/sync"
            val envelope = try {
                postForm(path, mapOf("skuId" to run.skuId, "token" to req.token), req.token)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                throw e
            } catch (e: Throwable) {
                return@withContext ActiveRunObservation.UNKNOWN
            }
            ensureCurrent(req)
            QiekjOperationLogic.classifyWaterOrShowerObservation(category, envelope)
        }

    /** 结束饮水机或淋浴器出水，并自动同步用水状态、生成后付订单与尝试自动扣款结清（避免遗留 code=2128）。 */
    suspend fun stopWaterOrShower(
        run: QiekjActiveRun,
        onProgress: (String) -> Unit = {},
    ): QiekjWaterStopResult = withContext(Dispatchers.IO) {
        val req = beginRequest()
        val tk = req.token
        ensureAccountScope(req)
        if (run.ownerFingerprint.isNotBlank() && run.ownerFingerprint != req.fingerprint) {
            throw AppError.Business("该活跃订单不属于当前账号，已拒绝操作")
        }
        if (run.stopPendingConfirmation) {
            return@withContext QiekjWaterStopResult(
                orderNo = run.orderNo,
                autoPaid = false,
                status = QiekjStopStatus.STOP_UNCERTAIN,
                message = "上一次停止或结算结果仍在核对中，请勿重复停止或支付，稍后以服务端账单为准",
            )
        }
        if (run.device.category == QiekjCategory.WATER && run.skuId.isNotBlank()) {
            // 用户常在设备端先结束；此时再发 endWater 会被官方以 4072 拒绝。先只读同步，
            // 明确已停止就直接核对账单，不重复下发停止指令，也不把“拒绝停水”误当作已停水。
            val beforeStop = readActiveSyncEvidence(QiekjCategory.WATER, run.skuId, req)
            if (beforeStop?.observation == ActiveRunObservation.STOPPED) {
                onProgress("设备已停止，正在核对账单…")
                return@withContext settleStoppedBill(
                    req,
                    run,
                    beforeStop.identify.ifBlank { run.orderNo },
                    null,
                    null,
                    onProgress,
                )
            }
        }
        onProgress(if (run.device.category == QiekjCategory.SHOWER) "正在结束淋浴…" else "正在结束出水…")
        if (run.device.category == QiekjCategory.SHOWER) {
            // 淋浴停止前先只读同步：若用户已在设备端关闭，直接进入账单核对，避免无谓的 remoteEnd 拒单。
            if (run.skuId.isNotBlank()) {
                val beforeShower = readActiveSyncEvidence(QiekjCategory.SHOWER, run.skuId, req)
                if (beforeShower?.observation == ActiveRunObservation.STOPPED) {
                    onProgress("淋浴已停止，正在核对账单…")
                    val backfilledOrderNo = beforeShower.identify.ifBlank { run.orderNo }
                    return@withContext settleStoppedBill(req, run, backfilledOrderNo, run.orderId.ifBlank { null }, null, onProgress)
                }
            }
            val res = try {
                postForm(
                    path = "/shower/goods/remoteEnd",
                    fields = mapOf("goodsId" to run.device.goodsId, "orderNo" to run.orderNo, "token" to tk),
                    token = tk,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                throw e
            } catch (e: Throwable) {
                return@withContext holdActiveRun(
                    req, run, run.orderNo, null, null, QiekjStopStatus.STOP_UNCERTAIN,
                    "结束淋浴请求结果待核对，已保留活跃订单；请勿重复停止，可点击「刷新核对状态」核查",
                )
            }
            ensureCurrent(req)
            if (!isEnvelopeOk(res)) {
                val rejection = res.str("msg") ?: res.str("message") ?: "远程结束淋浴失败"
                if (isReLoginRejection(res, rejection)) {
                    throw AppError.ReLoginRequired("胖乖登录状态已失效（$rejection），请重新登录")
                }
                if (run.skuId.isNotBlank()) {
                    val afterReject = readActiveSyncEvidence(QiekjCategory.SHOWER, run.skuId, req)
                    if (afterReject?.observation == ActiveRunObservation.STOPPED) {
                        onProgress("淋浴已停止，正在核对账单…")
                        return@withContext settleStoppedBill(
                            req, run, afterReject.identify.ifBlank { run.orderNo }, run.orderId.ifBlank { null }, null, onProgress,
                        )
                    }
                }
                throw AppError.Business("远程结束淋浴失败：$rejection")
            }
            val endData = res["data"] as? JsonObject
            val endOrderNo = run.orderNo.ifBlank {
                endData?.str("orderNo") ?: endData?.str("tradeNo") ?: ""
            }
            val endOrderId = endData?.str("orderId")?.takeIf { it.isNotBlank() } ?: run.orderId.ifBlank { null }
            if (endOrderNo.isBlank() && endOrderId == null) {
                return@withContext holdActiveRun(
                    req, run, run.orderNo, null, endData?.str("payPrice"), QiekjStopStatus.BILL_PENDING,
                    "已请求结束淋浴，但账单尚未生成或无法核对；请点击「刷新核对状态」复查",
                )
            }
            return@withContext settleStoppedBill(req, run, endOrderNo, endOrderId, endData?.str("payPrice"), onProgress)
        }

        val res = try {
            postForm(
                path = "/goods/endWater",
                fields = mapOf("goodsId" to run.device.goodsId, "token" to tk),
                token = tk,
                riskMeta = RiskMeta(run.device.categoryCode.ifBlank { "04" }, run.device.imei),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError.ReLoginRequired) {
            throw e
        } catch (e: Throwable) {
            return@withContext holdActiveRun(
                req, run, run.orderNo, null, null, QiekjStopStatus.STOP_UNCERTAIN,
                "结束出水请求结果待核对，已保留活跃订单；请勿重复停止，稍后查看设备或账单状态",
            )
        }
        ensureCurrent(req)
        if (!isEnvelopeOk(res)) {
            val rejection = res.str("msg") ?: res.str("message") ?: "结束饮水失败"
            if (isReLoginRejection(res, rejection)) {
                throw AppError.ReLoginRequired("胖乖登录状态已失效（$rejection），请重新登录")
            }
            // 常见竞态：预检查时仍在出水，用户恰好在设备端结束，随后 endWater 返回 4072。
            // 仅以最新的只读同步结论决定是否已停止；若仍运行/未知，保留活跃单让自动检测继续。
            val afterReject = if (run.skuId.isNotBlank()) {
                awaitWaterStopped(run.skuId, req, attempts = 3, intervalMs = 500L)
            } else {
                null
            }
            if (afterReject != null) {
                onProgress("设备已停止，正在核对账单…")
                return@withContext settleStoppedBill(
                    req,
                    run,
                    afterReject.identify.ifBlank { run.orderNo },
                    null,
                    null,
                    onProgress,
                )
            }
            throw AppError.Business("无法远程结束出水（$rejection）。请前往设备端结束用水；设备停止后返回本页核对账单")
        }

        var finalOrderNo = run.orderNo
        var stopConfirmed = false
        onProgress("已发送停水指令，正在确认停水状态…")
        if (run.skuId.isNotBlank()) {
            for (attempt in 1..6) {
                delay(800L)
                val evidence = readActiveSyncEvidence(QiekjCategory.WATER, run.skuId, req) ?: continue
                if (evidence.identify.isNotBlank()) finalOrderNo = evidence.identify
                if (evidence.observation == ActiveRunObservation.STOPPED) {
                    stopConfirmed = true
                    break
                }
            }
        }
        if (!stopConfirmed) {
            return@withContext holdActiveRun(
                req, run, finalOrderNo, null, null, QiekjStopStatus.STOP_UNCERTAIN,
                "停水状态尚未确认，已保留活跃订单；请勿重复停止，稍后查看设备或账单状态",
            )
        }
        return@withContext settleStoppedBill(req, run, finalOrderNo, null, null, onProgress)
    }

    /**
     * 自动检测已确认设备停止后调用：重新只读核对一次，只有此刻仍然明确停止才生成/核对账单。
     * 不发送远程停止指令，不在这里凭旧结论扣款；结果不明时沿用结算流程的待核对保护。
     */
    suspend fun reconcileStoppedWaterOrShower(
        run: QiekjActiveRun,
        onProgress: (String) -> Unit = {},
    ): QiekjWaterStopResult? = withContext(Dispatchers.IO) {
        val category = run.device.category
        if (category != QiekjCategory.WATER && category != QiekjCategory.SHOWER) return@withContext null
        if (run.skuId.isBlank() || run.stopPendingConfirmation) return@withContext null
        val req = beginRequest()
        ensureAccountScope(req)
        if (run.ownerFingerprint.isNotBlank() && run.ownerFingerprint != req.fingerprint) return@withContext null
        val evidence = readActiveSyncEvidence(category, run.skuId, req) ?: return@withContext null
        if (evidence.observation != ActiveRunObservation.STOPPED) return@withContext null
        onProgress("设备已停止，正在核对账单…")
        return@withContext settleStoppedBill(
            req,
            run,
            evidence.identify.ifBlank { run.orderNo },
            null,
            null,
            onProgress,
        )
    }

    /**
     * 只读查询饮水机/淋浴状态。鉴权/账号变化必须上抛；传输、解析或业务失败只表示这次证据不可用。
     */
    private suspend fun readActiveSyncEvidence(
        category: QiekjCategory,
        skuId: String,
        req: AccountRequest,
    ): WaterSyncEvidence? {
        if (category != QiekjCategory.WATER && category != QiekjCategory.SHOWER) return null
        val path = if (category == QiekjCategory.WATER) "/goods/water/sync" else "/goods/shower/sync"
        val syncRes = try {
            postForm(path, mapOf("skuId" to skuId, "token" to req.token), req.token)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError.ReLoginRequired) {
            throw e
        } catch (e: Throwable) {
            return null
        }
        ensureCurrent(req)
        if (!isEnvelopeOk(syncRes)) {
            val rejection = syncRes.str("msg") ?: syncRes.str("message").orEmpty()
            if (isReLoginRejection(syncRes, rejection)) {
                throw AppError.ReLoginRequired("胖乖登录状态已失效（$rejection），请重新登录")
            }
            return null
        }
        val observation = QiekjOperationLogic.classifyWaterOrShowerObservation(category, syncRes)
        if (observation == ActiveRunObservation.UNKNOWN) return null
        val identify = if (observation == ActiveRunObservation.STOPPED) {
            (syncRes["data"] as? JsonObject)?.str("identify").orEmpty()
        } else {
            ""
        }
        return WaterSyncEvidence(observation, identify)
    }

    /** 等待服务端明确报告停止；仅用于只读核对，绝不据此发送停止或支付请求。 */
    private suspend fun awaitWaterStopped(
        skuId: String,
        req: AccountRequest,
        attempts: Int,
        intervalMs: Long,
    ): WaterSyncEvidence? {
        repeat(attempts.coerceAtLeast(1)) {
            delay(intervalMs)
            val evidence = readActiveSyncEvidence(QiekjCategory.WATER, skuId, req) ?: return@repeat
            if (evidence.observation == ActiveRunObservation.STOPPED) return evidence
        }
        return null
    }

    /** 已停水/停止设备后，按“账单存在 → 服务端状态 → 单次扣款”顺序得出明确结论。 */
    private suspend fun settleStoppedBill(
        req: AccountRequest,
        run: QiekjActiveRun,
        initialOrderNo: String,
        initialOrderId: String?,
        initialPayPrice: String?,
        onProgress: (String) -> Unit,
    ): QiekjWaterStopResult {
        var orderNo = initialOrderNo
        var orderId = initialOrderId?.takeIf { it.isNotBlank() }
        var payPrice = initialPayPrice?.takeIf { it.isNotBlank() }
        if (orderNo.isBlank() && orderId == null) {
            return holdActiveRun(
                req, run, orderNo, orderId, payPrice, QiekjStopStatus.BILL_PENDING,
                "设备已停止，但账单尚未生成或无法核对；已保留活跃订单，请勿重复停止或支付",
            )
        }
        if (orderId == null) {
            onProgress("正在生成并核对后付账单…")
            val afterRes = try {
                postForm("/order/afterPay/creating", mapOf("orderNo" to orderNo, "token" to req.token), req.token)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                throw e
            } catch (e: Throwable) {
                return holdActiveRun(
                    req, run, orderNo, null, payPrice, QiekjStopStatus.BILL_PENDING,
                    "设备已停止，但账单生成结果待核对；已保留活跃订单，请勿重复停止或支付",
                )
            }
            ensureCurrent(req)
            if (!isEnvelopeOk(afterRes)) {
                return holdActiveRun(
                    req, run, orderNo, null, payPrice, QiekjStopStatus.BILL_PENDING,
                    "设备已停止，但账单仍在生成或状态待核对；已保留活跃订单，请勿重复停止或支付",
                )
            }
            val afterData = afterRes["data"] as? JsonObject
            orderId = afterData?.str("orderId")?.takeIf { it.isNotBlank() }
                ?: afterData?.str("id")?.takeIf { it.isNotBlank() }
            payPrice = afterData?.str("payPrice")?.takeIf { it.isNotBlank() } ?: payPrice
        }
        if (orderId == null) {
            return holdActiveRun(
                req, run, orderNo, null, payPrice, QiekjStopStatus.BILL_PENDING,
                "设备已停止，但账单编号尚未返回；已保留活跃订单，请勿重复停止或支付",
            )
        }

        var detail: JsonObject? = null
        var detailState = QiekjOrderState.UNKNOWN
        for (attempt in 1..3) {
            detail = fetchOrderDetailForDecision(orderId, req)
            if (detail != null) {
                payPrice = detail.str("payPrice")?.takeIf { it.isNotBlank() } ?: payPrice
                if (orderNo.isBlank()) orderNo = detail.str("orderNo").orEmpty()
                detailState = QiekjOperationLogic.classifyOrderStatus(detail["orderStatus"])
                if (detailState != QiekjOrderState.UNKNOWN) break
            }
            if (attempt < 3) delay(400L)
        }
        if (detail == null || detailState == QiekjOrderState.UNKNOWN) {
            return holdActiveRun(
                req, run, orderNo, orderId, payPrice, QiekjStopStatus.BILL_PENDING,
                "设备已停止，但账单或支付状态待核对；已保留活跃订单，请勿重复停止或支付",
            )
        }
        when (detailState) {
            QiekjOrderState.PAID -> {
                clearConfirmedActive(req, run)
                return QiekjWaterStopResult(orderNo, orderId, autoPaid = true, payPriceYuan = payPrice, status = QiekjStopStatus.SETTLED)
            }
            QiekjOrderState.TERMINAL_FAILURE -> {
                clearConfirmedActive(req, run)
                return QiekjWaterStopResult(
                    orderNo, orderId, autoPaid = false, payPriceYuan = payPrice, status = QiekjStopStatus.ORDER_CLOSED,
                    message = "设备已停止；账单已取消、关闭、退款或支付失败，未扣款，无需重复支付",
                )
            }
            QiekjOrderState.PENDING_PAYMENT -> {
                if (orderNo.isBlank()) {
                    return holdActiveRun(
                        req, run, orderNo, orderId, payPrice, QiekjStopStatus.BILL_PENDING,
                        "设备已停止且账单待支付，但缺少支付订单号；已保留活跃订单用于核对，请勿重复停止或支付",
                    )
                }
                onProgress("已停水，正在尝试结清账单…")
                val payResult = attemptAutomaticPayment(orderNo, req)
                return when (payResult.status) {
                    QiekjPaymentStatus.CONFIRMED -> {
                        clearConfirmedActive(req, run)
                        QiekjWaterStopResult(orderNo, orderId, autoPaid = true, payPriceYuan = payPrice, status = QiekjStopStatus.SETTLED)
                    }
                    QiekjPaymentStatus.REJECTED -> {
                        clearConfirmedActive(req, run)
                        QiekjWaterStopResult(
                            orderNo, orderId, autoPaid = false, payPriceYuan = payPrice, status = QiekjStopStatus.UNPAID,
                            message = "设备已停止；自动扣款未成功：${payResult.message.ifBlank { "订单待支付" }}",
                        )
                    }
                    QiekjPaymentStatus.UNCERTAIN -> holdActiveRun(
                        req, run, orderNo, orderId, payPrice, QiekjStopStatus.PAYMENT_UNCERTAIN,
                        "设备已停止，账单已生成${payPrice?.let { "（待付 ¥$it）" }.orEmpty()}，但扣款结果待核对；已保留活跃订单，请勿重复停止或支付",
                    )
                }
            }
            QiekjOrderState.UNKNOWN -> return holdActiveRun(
                req, run, orderNo, orderId, payPrice, QiekjStopStatus.BILL_PENDING,
                "设备已停止，但账单或支付状态待核对；已保留活跃订单，请勿重复停止或支付",
            )
        }
    }

    /**
     * 解除 stopPendingConfirmation 死锁：只读核对设备与云端订单状态。
     * - 仍在出水：解锁 stopPendingConfirmation=false，恢复「结束出水」按钮；
     * - 已停止且订单已支付/已关闭：清除活跃卡片；
     * - 已停止且订单待支付：转为 UNPAID 供手动结清；
     * - 仍无法确认（如 PAYMENT_UNCERTAIN）：绝不自动重扣，保留卡片并提示核对订单列表。
     */
    suspend fun reconcilePendingStop(
        run: QiekjActiveRun,
        onProgress: (String) -> Unit = {},
    ): QiekjWaterStopResult = withContext(Dispatchers.IO) {
        val req = beginRequest()
        ensureAccountScope(req)
        if (run.ownerFingerprint.isNotBlank() && run.ownerFingerprint != req.fingerprint) {
            throw AppError.Business("该活跃订单不属于当前账号，已拒绝操作")
        }
        val category = run.device.category
        onProgress("正在只读核对设备与账单状态…")
        val evidence = if ((category == QiekjCategory.WATER || category == QiekjCategory.SHOWER) && run.skuId.isNotBlank()) {
            readActiveSyncEvidence(category, run.skuId, req)
        } else {
            null
        }
        if (evidence?.observation == ActiveRunObservation.RUNNING) {
            val unlocked = run.copy(
                stopPendingConfirmation = false,
                pendingStopStatus = "",
                ownerFingerprint = req.fingerprint,
            )
            accountMutex.withLock {
                ensureCurrent(req)
                persistActiveRun(unlocked)
            }
            return@withContext QiekjWaterStopResult(
                orderNo = unlocked.orderNo,
                orderId = unlocked.orderId.ifBlank { null },
                autoPaid = false,
                status = QiekjStopStatus.STOP_UNCERTAIN,
                message = "检测到设备仍在出水，已解锁「结束出水」按钮",
            )
        }

        val effectiveOrderNo = evidence?.identify?.takeIf { it.isNotBlank() } ?: run.orderNo
        val orders = fetchRecentOrdersSafe(req).orEmpty()
        val matched = when {
            effectiveOrderNo.isNotBlank() -> orders.firstOrNull { it.orderNo == effectiveOrderNo }
            run.orderId.isNotBlank() -> orders.firstOrNull { it.id == run.orderId }
            else -> null
        }
        val orderId = run.orderId.ifBlank { matched?.id.orEmpty() }.takeIf { it.isNotBlank() }
        val detail = orderId?.let { fetchOrderDetailForDecision(it, req) }
        val orderState = when {
            detail != null -> QiekjOperationLogic.classifyOrderStatus(detail["orderStatus"])
            matched != null -> QiekjOperationLogic.classifyOrderStatus(matched.orderStatus)
            else -> QiekjOrderState.UNKNOWN
        }
        val payPrice = detail?.str("payPrice") ?: matched?.payPrice?.takeIf { it.isNotBlank() }
        val finalOrderNo = detail?.str("orderNo") ?: matched?.orderNo ?: effectiveOrderNo

        when (orderState) {
            QiekjOrderState.PAID -> {
                clearConfirmedActive(req, run)
                return@withContext QiekjWaterStopResult(finalOrderNo, orderId, autoPaid = true, payPriceYuan = payPrice, status = QiekjStopStatus.SETTLED)
            }
            QiekjOrderState.TERMINAL_FAILURE -> {
                clearConfirmedActive(req, run)
                return@withContext QiekjWaterStopResult(
                    finalOrderNo, orderId, autoPaid = false, payPriceYuan = payPrice, status = QiekjStopStatus.ORDER_CLOSED,
                    message = "账单已关闭或取消，未扣款，已清除卡片",
                )
            }
            QiekjOrderState.PENDING_PAYMENT -> {
                if (run.pendingStopStatus == QiekjStopStatus.PAYMENT_UNCERTAIN.name) {
                    return@withContext QiekjWaterStopResult(
                        finalOrderNo, orderId, autoPaid = false, payPriceYuan = payPrice, status = QiekjStopStatus.PAYMENT_UNCERTAIN,
                        message = "账单仍显示待支付，但上一笔扣款结果未确认；请先到订单列表核对后再操作",
                    )
                }
                if (evidence?.observation == ActiveRunObservation.STOPPED) {
                    clearConfirmedActive(req, run)
                    return@withContext QiekjWaterStopResult(
                        finalOrderNo, orderId, autoPaid = false, payPriceYuan = payPrice, status = QiekjStopStatus.UNPAID,
                        message = "设备已停止，账单待支付，可手动点击余额结清或支付宝直付",
                    )
                }
            }
            QiekjOrderState.UNKNOWN -> Unit
        }

        // 若已确认设备停止且之前并非 PAYMENT_UNCERTAIN，尝试走只读账单生成/核对（不发停止指令）。
        if (evidence?.observation == ActiveRunObservation.STOPPED &&
            run.pendingStopStatus != QiekjStopStatus.PAYMENT_UNCERTAIN.name &&
            (finalOrderNo.isNotBlank() || orderId != null)
        ) {
            return@withContext settleStoppedBill(req, run, finalOrderNo, orderId, payPrice, onProgress)
        }

        QiekjWaterStopResult(
            orderNo = finalOrderNo,
            orderId = orderId,
            autoPaid = false,
            payPriceYuan = payPrice,
            status = QiekjStopStatus.STOP_UNCERTAIN,
            message = "服务端状态仍未明确，请核对下方订单列表；确认已停水结清后可点击「清除卡片」",
        )
    }

    private suspend fun holdActiveRun(
        req: AccountRequest,
        run: QiekjActiveRun,
        orderNo: String,
        orderId: String?,
        payPrice: String?,
        status: QiekjStopStatus,
        message: String,
    ): QiekjWaterStopResult {
        val held = run.copy(
            orderNo = orderNo.ifBlank { run.orderNo },
            orderId = orderId?.takeIf { it.isNotBlank() } ?: run.orderId,
            pendingStopStatus = status.name,
            stopPendingConfirmation = true,
            ownerFingerprint = req.fingerprint,
        )
        accountMutex.withLock {
            ensureCurrent(req)
            persistActiveRun(held)
        }
        return QiekjWaterStopResult(
            orderNo = held.orderNo,
            orderId = held.orderId.ifBlank { null },
            autoPaid = false,
            payPriceYuan = payPrice,
            status = status,
            message = message,
        )
    }

    private suspend fun clearConfirmedActive(req: AccountRequest, run: QiekjActiveRun) {
        accountMutex.withLock {
            ensureCurrent(req)
            val stored = cacheStore.get(KEY_ACTIVE_RUN, QiekjActiveRun.serializer())?.value
            if (stored == null || (stored.device.goodsId == run.device.goodsId && stored.startedAtMillis == run.startedAtMillis)) {
                persistActiveRun(null)
            }
        }
    }

    /** 调用方必须持有 accountMutex；已有任意后付活跃会话时拒绝新的 unlock，保持单活跃模型。 */
    private suspend fun requireNoActiveAfterpayRun() {
        if (cacheStore.get(KEY_ACTIVE_RUN, QiekjActiveRun.serializer())?.value != null) {
            throw AppError.Business(QiekjOperationLogic.ACTIVE_AFTERPAY_BLOCK_MESSAGE)
        }
    }

    private suspend fun fetchOrderDetailForDecision(orderId: String, req: AccountRequest): JsonObject? {
        val res = try {
            postForm("/order/detail", mapOf("orderId" to orderId, "token" to req.token), req.token)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError.ReLoginRequired) {
            throw e
        } catch (e: Throwable) {
            return null
        }
        ensureCurrent(req)
        return if (isEnvelopeOk(res)) res["data"] as? JsonObject else null
    }

    private fun fetchOrderDetail(orderId: String, token: String): JsonObject? {
        val res = postForm("/order/detail", mapOf("orderId" to orderId, "token" to token), token)
        return if (isEnvelopeOk(res)) res["data"] as? JsonObject else null
    }

    /**
     * 同一订单每轮只尝试一个通道一次：prePay 成功后才调用统一的确认支付接口。
     * 任一阶段结果不明立即停止；不换 payType、不走 withBalance、不在循环中重试。
     */
    private fun attemptAutomaticPayment(orderNo: String, req: AccountRequest): QiekjPaymentResult {
        ensureCurrent(req)
        val token = req.token
        return QiekjOperationLogic.attemptConfirmedPayment(
            orderNo = orderNo,
            prePay = {
                try {
                    val res = postForm(
                        "/pay/unify/prePay",
                        mapOf(
                            "orderNo" to orderNo,
                            "payType" to QiekjOperationLogic.UNIFIED_PAY_TYPE,
                            "againFlag" to "false",
                            "outVoucherId" to "",
                            "thirdChannel" to "",
                            "channelDiscountToken" to "",
                            "token" to token,
                        ),
                        token,
                    )
                    val msg = res.str("msg") ?: res.str("message").orEmpty()
                    if (!isEnvelopeOk(res) && isReLoginRejection(res, msg)) {
                        throw AppError.ReLoginRequired("胖乖登录状态已失效（$msg），请重新登录")
                    }
                    QiekjOperationLogic.classifyPaymentEnvelope(res)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AppError.ReLoginRequired) {
                    throw e
                } catch (e: Throwable) {
                    QiekjPaymentResult(QiekjPaymentStatus.UNCERTAIN, "预支付请求结果未确认，请核对订单，切勿重复支付")
                }
            },
            pay = {
                ensureCurrent(req)
                try {
                    val res = postForm(
                        "/pay/unify/pay",
                        mapOf("orderNo" to orderNo, "payType" to QiekjOperationLogic.UNIFIED_PAY_TYPE, "token" to token),
                        token,
                    )
                    val msg = res.str("msg") ?: res.str("message").orEmpty()
                    if (!isEnvelopeOk(res) && isReLoginRejection(res, msg)) {
                        throw AppError.ReLoginRequired("胖乖登录状态已失效（$msg），请重新登录")
                    }
                    QiekjOperationLogic.classifyPaymentEnvelope(res)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AppError.ReLoginRequired) {
                    throw e
                } catch (e: Throwable) {
                    QiekjPaymentResult(QiekjPaymentStatus.UNCERTAIN, "支付请求已发出但结果未确认，请核对订单，切勿重复支付")
                }
            },
        )
    }

    data class PrepayOutcome(
        val orderNo: String,
        val paidAndStarted: Boolean,
        /** CONFIRMED 也可能 paidAndStarted=false（已扣款但启动被拒/待核对），此时绝不可再次支付。 */
        val paymentStatus: QiekjPaymentStatus = if (paidAndStarted) QiekjPaymentStatus.CONFIRMED else QiekjPaymentStatus.REJECTED,
        val message: String = "",
    ) {
        val canRetryPaymentManually: Boolean
            get() = !paidAndStarted && paymentStatus == QiekjPaymentStatus.REJECTED
    }

    /** 启动预付费设备（洗衣机 / 吹风机 / 烘干机 / 洗鞋机）：下单并写前落盘 WAL → 小票/余额自动支付 → 确认启动；防崩溃丢单重扣。 */
    suspend fun startPrepayDevice(device: QiekjDevice, sku: QiekjSkuOption): PrepayOutcome = withContext(Dispatchers.IO) {
        controlPlane.requireNativeWriteAllowed(ControlPlaneModuleIds.QIEKJ)
        val req = beginRequest()
        val tk = req.token
        ensureAccountScope(req)
        // 若已有未结清/未确认启动的预付费 WAL，阻止重复下单。
        val existingWal = accountMutex.withLock {
            ensureCurrent(req)
            cacheStore.get(KEY_PENDING_PREPAY, QiekjPendingPrepay.serializer())?.value
                ?.takeIf { it.ownerFingerprint == req.fingerprint }
        }
        if (existingWal != null && existingWal.deviceGoodsId == device.goodsId) {
            throw AppError.Business("该设备有一笔待核对/待启动订单（${existingWal.orderNo}），请先在上方卡片核对处理，切勿重复下单扣款")
        }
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
        val orderId = cData?.str("orderId") ?: cData?.str("id").orEmpty()
        if (orderNo.isBlank()) throw AppError.Parse("下单成功但未返回订单号")
        val phone = tokenStore.getSecret(SEC_ACCOUNT_PHONE).orEmpty()
        val walBase = QiekjPendingPrepay(
            orderNo = orderNo,
            orderId = orderId,
            deviceGoodsId = device.goodsId,
            deviceName = device.goodsName,
            skuName = sku.name,
            priceYuan = sku.priceYuan,
            paymentStatus = QiekjPaymentStatus.UNCERTAIN,
            message = "订单已创建，支付结果待核对，请勿重复支付",
            ownerFingerprint = req.fingerprint,
            accountPhone = phone,
        )
        // 写前落盘（WAL）：发起支付前先落盘 orderNo，防止支付期间崩溃/离页丢失订单号。
        accountMutex.withLock {
            ensureCurrent(req)
            persistPendingPrepay(walBase)
        }
        val payment = attemptAutomaticPayment(orderNo, req)
        accountMutex.withLock {
            ensureCurrent(req)
            persistPendingPrepay(walBase.copy(paymentStatus = payment.status, message = payment.message))
        }
        val outcome = finishPrepayOutcome(req, orderNo, payment)
        updatePrepayWalAfterOutcome(req, walBase, outcome)
        outcome
    }

    /**
     * 仅供用户手动重试“上一轮明确未扣款”的待支付订单。
     * 已确认扣款或结果待核对的订单不得调用此方法；其启动结果核对见 [retryPrepayStart]。
     */
    suspend fun retryPendingPayment(orderNo: String): PrepayOutcome = withContext(Dispatchers.IO) {
        val req = beginRequest()
        ensureAccountScope(req)
        if (orderNo.isBlank()) {
            return@withContext PrepayOutcome(
                orderNo = orderNo,
                paidAndStarted = false,
                paymentStatus = QiekjPaymentStatus.REJECTED,
                message = "缺少订单号，无法手动重试支付",
            )
        }
        val wal = accountMutex.withLock {
            ensureCurrent(req)
            cacheStore.get(KEY_PENDING_PREPAY, QiekjPendingPrepay.serializer())?.value
                ?.takeIf { it.ownerFingerprint == req.fingerprint && it.orderNo == orderNo }
        }
        if (wal != null && !wal.canRetryPaymentManually) {
            return@withContext PrepayOutcome(
                orderNo = orderNo,
                paidAndStarted = false,
                paymentStatus = wal.paymentStatus,
                message = if (wal.paymentStatus == QiekjPaymentStatus.CONFIRMED) {
                    "该订单已确认扣款，禁止重复支付；请点击「核对并重试启动」"
                } else {
                    "该订单支付结果待核对，禁止重复支付；请先核对订单列表"
                },
            )
        }
        val payment = settleUnpaidOrderRequested(orderNo, wal?.orderId?.ifBlank { null }, req)
        val outcome = finishPrepayOutcome(req, orderNo, payment)
        if (wal != null) updatePrepayWalAfterOutcome(req, wal, outcome)
        outcome
    }

    /** 用户手动“重试启动”：只查设备状态并按需补发启动指令，绝不再次调用支付。 */
    suspend fun retryPrepayStart(orderNo: String): PrepayOutcome = withContext(Dispatchers.IO) {
        val req = beginRequest()
        ensureAccountScope(req)
        if (orderNo.isBlank()) {
            return@withContext PrepayOutcome(
                orderNo = orderNo,
                paidAndStarted = false,
                paymentStatus = QiekjPaymentStatus.CONFIRMED,
                message = "缺少订单号，无法核对设备启动状态",
            )
        }
        val wal = accountMutex.withLock {
            ensureCurrent(req)
            cacheStore.get(KEY_PENDING_PREPAY, QiekjPendingPrepay.serializer())?.value
                ?.takeIf { it.ownerFingerprint == req.fingerprint && it.orderNo == orderNo }
        }
        val outcome = finishPrepayOutcome(req, orderNo, QiekjPaymentResult(QiekjPaymentStatus.CONFIRMED, "订单已支付"))
        if (wal != null) updatePrepayWalAfterOutcome(req, wal, outcome)
        outcome
    }

    private suspend fun updatePrepayWalAfterOutcome(
        req: AccountRequest,
        walBase: QiekjPendingPrepay,
        outcome: PrepayOutcome,
    ) {
        accountMutex.withLock {
            ensureCurrent(req)
            if (outcome.paidAndStarted) {
                persistPendingPrepay(null)
            } else {
                persistPendingPrepay(
                    walBase.copy(
                        paymentStatus = outcome.paymentStatus,
                        message = outcome.message.ifBlank { walBase.message },
                    ),
                )
            }
        }
    }

    private suspend fun finishPrepayOutcome(
        req: AccountRequest,
        orderNo: String,
        payment: QiekjPaymentResult,
    ): PrepayOutcome {
        ensureCurrent(req)
        if (payment.status != QiekjPaymentStatus.CONFIRMED) {
            val msg = when (payment.status) {
                QiekjPaymentStatus.REJECTED -> "自动支付未成功：${payment.message.ifBlank { "订单待支付" }}。订单尚未扣款，可手动重试余额支付或使用支付宝直付该订单"
                QiekjPaymentStatus.UNCERTAIN -> "支付结果待核对：${payment.message.ifBlank { "请勿重复支付" }}"
                QiekjPaymentStatus.CONFIRMED -> ""
            }
            return PrepayOutcome(orderNo = orderNo, paidAndStarted = false, paymentStatus = payment.status, message = msg)
        }

        delay(600L)
        var startAccepted = false
        var lastReject: String? = null
        for (attempt in 1..4) {
            ensureCurrent(req)
            val st = try {
                postForm("/machine/device_is_start", mapOf("orderNo" to orderNo, "token" to req.token), req.token)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError.ReLoginRequired) {
                throw e
            } catch (e: Throwable) {
                null
            }
            if (isEnvelopeOk(st)) {
                val sd = st?.get("data") as? JsonObject
                val started = sd?.bool("isStart") == true || sd?.bool("start") == true || (sd?.int("status") ?: 0) == 1
                if (started) {
                    ensureCurrent(req)
                    return PrepayOutcome(orderNo, paidAndStarted = true, paymentStatus = QiekjPaymentStatus.CONFIRMED, message = "已支付并启动")
                }
                // 首次查询可能恰好遇到网络抖动；只要还没明确受理过启动，后续轮询看到 isStart=false
                // 仍可补发一次。startAccepted 保证整个确认过程最多调用一次 /trade/order/start。
                if (!startAccepted) {
                    val startRes = try {
                        postForm("/trade/order/start", mapOf("orderNo" to orderNo, "token" to req.token), req.token)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: AppError.ReLoginRequired) {
                        throw e
                    } catch (e: Throwable) {
                        return PrepayOutcome(
                            orderNo, paidAndStarted = false, paymentStatus = QiekjPaymentStatus.CONFIRMED,
                            message = "已扣款，但启动请求结果待核对；请勿重复支付，请核对设备状态后再手动重试启动",
                        )
                    }
                    if (!isEnvelopeOk(startRes)) {
                        val rejectMsg = startRes.str("msg") ?: startRes.str("message") ?: "服务端拒绝启动"
                        if (isReLoginRejection(startRes, rejectMsg)) {
                            throw AppError.ReLoginRequired("胖乖登录状态已失效（$rejectMsg），请重新登录")
                        }
                        lastReject = rejectMsg
                        return PrepayOutcome(
                            orderNo, paidAndStarted = false, paymentStatus = QiekjPaymentStatus.CONFIRMED,
                            message = "已扣款，但设备启动未成功：$lastReject。请勿重复支付，可核对设备状态后手动重试启动",
                        )
                    }
                    startAccepted = true
                }
            }
            if (attempt < 4) delay(500L)
        }
        ensureCurrent(req)
        val tail = if (startAccepted) "启动指令已受理，但设备尚未确认启动" else "暂无法确认设备启动状态"
        return PrepayOutcome(
            orderNo, paidAndStarted = false, paymentStatus = QiekjPaymentStatus.CONFIRMED,
            message = "已扣款，$tail；请勿重复支付，可核对设备状态后手动重试启动",
        )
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
            .url("${apiBaseUrl()}$normPath")
            .header("User-Agent", QiekjSigner.USER_AGENT)
            .header("channel", QiekjSigner.CHANNEL)
            .header("Version", QiekjSigner.VERSION)
            .header("phoneBrand", QiekjSigner.PHONE_BRAND)
            .header("deviceId", QiekjSigner.DEVICE_ID)
            .header("timestamp", ts)
            .header("sign", sign)
            .header("Authorization", token)
            .apply {
                if (token.isNotBlank()) header("token", token)
                if (riskMeta != null) {
                    header("categoryCode", riskMeta.categoryCode)
                    header("imei", riskMeta.imei)
                    header("lat", riskMeta.lat)
                    header("lng", riskMeta.lng)
                    header("orderRiskTimestamp", ts)
                    header(
                        "orderRiskSign",
                        QiekjSigner.signOrderRisk(
                            encodedPath = normPath,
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
                if (r.code == 401 || r.code == 403) {
                    throw AppError.ReLoginRequired("胖乖登录状态已失效，请重新登录")
                }
                if (!r.isSuccessful) throw AppError.Server(r.code, "胖乖服务返回 HTTP ${r.code}")
                txt
            }
        } catch (e: IOException) {
            throw AppError.Network("无法连接胖乖服务：${TransportFailure.userReason(e)}", e)
        }
        val parsed = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: throw AppError.Parse("胖乖接口返回非 JSON 响应")
        return parsed
    }

    private fun isEnvelopeOk(obj: JsonObject?): Boolean {
        return QiekjOperationLogic.isActionAccepted(obj)
    }

    private fun ensureOk(obj: JsonObject, fallback: String) {
        if (isEnvelopeOk(obj)) return
        val msg = obj.str("msg") ?: obj.str("message") ?: fallback
        if (isReLoginRejection(obj, msg)) {
            throw AppError.ReLoginRequired("胖乖登录状态已失效（$msg），请重新登录")
        }
        throw AppError.Business(msg)
    }

    private fun <T> refreshAttempt(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private fun selectRefreshFailure(failures: List<Throwable>): Throwable =
        failures.firstOrNull { it is AppError.ReLoginRequired }
            ?: failures.firstOrNull()
            ?: AppError.Parse("刷新失败：服务端未返回可用数据")

    private fun isReLoginRejection(obj: JsonObject, msg: String): Boolean =
        obj.int("code") == CODE_NOT_LOGIN ||
            msg.contains("未登录") || msg.contains("登录失效") || msg.contains("token", ignoreCase = true)

    private fun requireToken(): String =
        currentToken() ?: throw AppError.ReLoginRequired("请先登录胖乖账号或导入 Token")

    companion object {
        private const val SEC_TOKEN = "qiekj_token"
        private const val SEC_ACCOUNT_FP = "qiekj_account_fp_v1"
        private const val SEC_ACCOUNT_PHONE = "qiekj_account_phone_v1"
        private const val CACHE_KEY = "qiekj_dashboard_v1"
        private const val KEY_ACTIVE_RUN = "qiekj_active_run_v1"
        private const val KEY_PENDING_PREPAY = "qiekj_pending_prepay_v1"
        private const val CODE_NOT_LOGIN = 2
        private const val CODE_UNPAID_ORDER = 2128
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        internal fun extractUnpaidOrder(
            skuRes: JsonObject,
            device: QiekjDevice,
        ): QiekjInspectResult.UnpaidOrder? {
            val code = skuRes.int("code")
            val dataObj = skuRes["data"] as? JsonObject
            val orderNo = dataObj?.str("incompleteOrderNo").orEmpty()
            val orderId = dataObj?.str("incompleteOrderId")
            if (code != CODE_UNPAID_ORDER && orderNo.isBlank()) return null
            val msg = skuRes.str("msg") ?: skuRes.str("message") ?: "账号存在未支付订单，结清后即可启动设备"
            return QiekjInspectResult.UnpaidOrder(
                device = device,
                orderNo = orderNo,
                orderId = orderId,
                payPriceYuan = null,
                message = msg,
            )
        }

        internal fun resolveMeteredUnit(det: JsonObject?, category: QiekjCategory): String {
            if (category != QiekjCategory.WATER && category != QiekjCategory.SHOWER) return ""
            val extObj = parseJsonObjectOrString(det?.get("extAttr"))
            return if ((extObj?.int("flowmeter") ?: 0) == 1) "/L" else "/秒"
        }

        private fun parseJsonObjectOrString(el: JsonElement?): JsonObject? = when (el) {
            is JsonObject -> el
            is JsonPrimitive -> el.contentOrNull?.trim()?.takeIf { it.startsWith("{") }?.let { raw ->
                runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            }
            else -> null
        }

        private fun mergeDevices(primary: List<QiekjDevice>, secondary: List<QiekjDevice>): List<QiekjDevice> {
            val map = LinkedHashMap<String, QiekjDevice>()
            primary.forEach { map[it.goodsId] = it }
            secondary.forEach { d ->
                val existing = map[d.goodsId]
                if (existing == null) map[d.goodsId] = d
                else map[d.goodsId] = existing.copy(
                    workStatus = if (existing.workStatus != 0) existing.workStatus else d.workStatus,
                    favorite = existing.favorite || d.favorite,
                )
            }
            return map.values.toList()
        }

        private fun requireRefreshDataObject(obj: JsonObject, label: String): JsonObject =
            obj["data"] as? JsonObject ?: throw AppError.Parse("$label 响应 data 缺失或格式异常")

        private fun parseTodaySignedIn(obj: JsonObject): Boolean {
            val data = obj["data"] as? JsonObject ?: throw AppError.Parse("签到状态响应 data 缺失或格式异常")
            val value = data["isSignIn"] ?: throw AppError.Parse("签到状态响应缺少 isSignIn")
            val primitive = value as? JsonPrimitive ?: throw AppError.Parse("签到状态格式异常")
            primitive.booleanOrNull?.let { return it }
            return when (primitive.contentOrNull?.trim()?.lowercase()) {
                "1", "true" -> true
                "0", "false" -> false
                else -> throw AppError.Parse("签到状态格式异常")
            }
        }

        private fun extractRefreshListArray(el: JsonElement?): JsonArray? = when (el) {
            is JsonArray -> el
            is JsonObject -> (el["list"] as? JsonArray) ?: (el["records"] as? JsonArray) ?: (el["items"] as? JsonArray)
            else -> null
        }

        private fun parseDevicesStrict(el: JsonElement?): List<QiekjDevice> {
            val arr = extractRefreshListArray(el) ?: throw AppError.Parse("常用设备列表响应格式异常")
            if (arr.isEmpty()) return emptyList()
            val parsed = parseDeviceList(arr)
            if (parsed.size != arr.size) throw AppError.Parse("常用设备列表存在无法解析的条目")
            return parsed
        }

        private fun parseOrdersStrict(el: JsonElement?): List<QiekjOrderItem> {
            val arr = extractRefreshListArray(el) ?: throw AppError.Parse("订单列表响应格式异常")
            if (arr.isEmpty()) return emptyList()
            val parsed = parseOrders(arr)
            if (parsed.size != arr.size) throw AppError.Parse("订单列表存在无法解析的条目")
            return parsed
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

        internal fun parseSkus(el: JsonElement?, meteredUnit: String = ""): List<QiekjSkuOption> {
            val arr = when (el) {
                is JsonArray -> el
                is JsonObject -> (el["skus"] as? JsonArray)
                    ?: (el["goodsSkus"] as? JsonArray)
                    ?: (el["skuList"] as? JsonArray)
                    ?: (el["skuVoList"] as? JsonArray)
                    ?: (el["functionList"] as? JsonArray)
                    ?: (el["list"] as? JsonArray)
                    ?: (el["items"] as? JsonArray)
                else -> null
            } ?: return emptyList()
            return arr.mapNotNull { item ->
                val o = item as? JsonObject ?: return@mapNotNull null
                val skuId = o.str("skuId") ?: o.str("id") ?: o.str("goodsSkuId") ?: return@mapNotNull null
                val name = o.str("name") ?: o.str("skuName") ?: o.str("desc") ?: "标准模式"
                val meteredPrice = extractMeteredLevelPrice(o["extAttr"])
                val price = meteredPrice ?: o.str("price") ?: o.str("salePrice") ?: o.str("markPrice") ?: "0.00"
                val unit = if (meteredPrice != null) meteredUnit else ""
                val dur = o.str("time") ?: o.str("realTime") ?: ""
                val available = o.bool("scanAvailable") != false
                QiekjSkuOption(
                    skuId = skuId,
                    name = name,
                    priceYuan = price,
                    durationLabel = dur,
                    billingUnit = unit,
                    available = available,
                )
            }
        }

        private fun extractMeteredLevelPrice(extEl: JsonElement?): String? {
            val ext = parseJsonObjectOrString(extEl) ?: return null
            val levels = ext["level"] as? JsonArray ?: return null
            val first = levels.firstOrNull() as? JsonObject ?: return null
            return first.str("price")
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
