package com.japt.pocket.v2.data.qzxy

import android.content.Context
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.TransportFailure
import com.japt.pocket.v2.core.network.WebHttp
import com.japt.pocket.v2.core.usage.ActiveRunObservation
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.domain.controlplane.ControlPlaneGateway
import com.japt.pocket.v2.domain.controlplane.ControlPlaneModuleIds
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 趣智校园纯原生仓库（基于 MIT 开源项目 yehu-imei/linyu 协议文档）：
 * - 短信验证码 / 密码登录 + 硬件加密会话保存；
 * - 钱包余额 + 一卡通真实余额 + 近两月消费账单 + 8 位使用码完整三步流；
 * - 云端 TCP 控水/直饮水/联网吹风机套餐 + 按需蓝牙水表直连开/关阀、采集结算与失败作废上报。
 */
@Singleton
class QzxyRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    @WebHttp private val http: OkHttpClient,
    private val tokenStore: TokenStore,
    private val cacheStore: EncryptedCacheStore,
    private val controlPlane: ControlPlaneGateway,
) {
    internal constructor(
        context: Context,
        http: OkHttpClient,
        tokenStore: TokenStore,
        cacheStore: EncryptedCacheStore,
    ) : this(context, http, tokenStore, cacheStore, ControlPlaneGateway.PASS_THROUGH)

    private fun apiBaseUrl(): String =
        controlPlane.endpoint(ControlPlaneModuleIds.QZXY, "apiBase", BASE_URL)
    private val _session = MutableStateFlow(loadSession())
    val session: StateFlow<QzxySession> = _session.asStateFlow()

    private val bleController: QzxyBleController by lazy { QzxyBleController(context) }
    private val accountLock = Any()
    private val accountMutex = Mutex()
    private val bleOperationMutex = Mutex()
    private val accountEpoch = AtomicLong(0L)
    private val authAttempt = AtomicLong(0L)

    /** A request is only allowed to commit while both its captured session and epoch are current. */
    private data class AccountRequest(
        val session: QzxySession,
        val epoch: Long,
    )

    private fun accountOwner(session: QzxySession): String =
        session.cacheOwnerKey()

    private fun saveSessionLocked(s: QzxySession) {
        _session.value = s
        if (s.isLoggedIn) {
            tokenStore.putSecret(SEC_SESSION, json.encodeToString(s))
        } else {
            tokenStore.putSecret(SEC_SESSION, null)
        }
    }

    private fun currentRequestLocked(): AccountRequest {
        val s = _session.value
        if (!s.isLoggedIn) throw AppError.ReLoginRequired("请先登录趣智校园账号")
        return AccountRequest(s, accountEpoch.get())
    }

    private fun isCurrent(req: AccountRequest): Boolean = synchronized(accountLock) {
        req.session.isLoggedIn &&
            accountEpoch.get() == req.epoch &&
            _session.value.isLoggedIn &&
            accountOwner(_session.value) == accountOwner(req.session)
    }

    private fun ensureCurrent(req: AccountRequest) {
        if (!isCurrent(req)) {
            throw CancellationException("趣智账号已退出或切换，已忽略旧请求结果")
        }
    }

    private fun ensureLoginAttempt(attempt: Long) {
        if (authAttempt.get() != attempt) {
            throw CancellationException("趣智登录已取消或被新的登录替代")
        }
    }

    private suspend fun beginAccountRequest(): AccountRequest = accountMutex.withLock {
        synchronized(accountLock) { currentRequestLocked() }
    }

    fun observeSavedDevices(): Flow<List<QzxyDevice>> =
        cacheStore.observe(KEY_DEVICES, QzxySavedDevices.serializer()).map { it?.value?.devices.orEmpty() }

    fun observeWallet(): Flow<QzxyWalletSnapshot?> =
        combine(_session, cacheStore.observe(KEY_WALLET, QzxyWalletSnapshot.serializer())) { session, cached ->
            // 归属标记同时挡住 Room 尚未消化删除时的旧缓存发射；迟到刷新由 epoch 提交门拦截。
            cached?.value?.visibleTo(session)
        }.distinctUntilChanged()

    fun observeActiveOrder(): Flow<QzxyActiveOrder?> =
        combine(_session, cacheStore.observe(KEY_ACTIVE_ORDER, QzxyActiveOrder.serializer())) { session, cached ->
            cached?.value?.visibleTo(session)
        }.distinctUntilChanged()

    private suspend fun getActiveOrder(req: AccountRequest): QzxyActiveOrder? = accountMutex.withLock {
        ensureCurrent(req)
        cacheStore.get(KEY_ACTIVE_ORDER, QzxyActiveOrder.serializer())?.value?.visibleTo(req.session)
    }

    private suspend fun persistActiveOrder(req: AccountRequest, order: QzxyActiveOrder?) {
        accountMutex.withLock {
            ensureCurrent(req)
            if (order == null) {
                cacheStore.clearKey(KEY_ACTIVE_ORDER)
            } else {
                val scoped = order.copy(ownerKey = accountOwner(req.session))
                cacheStore.put(KEY_ACTIVE_ORDER, null, scoped, QzxyActiveOrder.serializer())
            }
        }
    }

    private fun loadSession(): QzxySession {
        val raw = tokenStore.getSecret(SEC_SESSION) ?: return QzxySession()
        return runCatching { json.decodeFromString(QzxySession.serializer(), raw) }.getOrDefault(QzxySession())
    }

    suspend fun clearLocalActiveOrder() {
        val startedAtEpoch = synchronized(accountLock) { accountEpoch.get() }
        accountMutex.withLock {
            // 排队期间若已登录另一账号，旧的“清除本机订单”不能删掉新账号订单。
            if (synchronized(accountLock) { accountEpoch.get() != startedAtEpoch }) return@withLock
            bleController.disconnect()
            cacheStore.clearKey(KEY_ACTIVE_ORDER)
        }
    }

    /**
     * 同步撤销当前内存/持久化会话并使全部旧请求及登录增强失效。
     * 退出 UI 应先调用本方法，再异步调用 [completeLogout] 清理磁盘缓存，避免阻塞主线程。
     */
    fun invalidateSessionNow(): Long {
        // 先让旧 GATT 会话和在途发送失效，旧页面的迟到回调不能再完成一次开/关阀操作。
        bleController.disconnect()
        return synchronized(accountLock) {
            authAttempt.incrementAndGet()
            val revokedEpoch = accountEpoch.incrementAndGet()
            saveSessionLocked(QzxySession())
            revokedEpoch
        }
    }

    /** 供界面层丢弃跨退出/换号协程的迟到更新；与仓库写入校验使用同一代次。 */
    fun accountEpochSnapshot(): Long = accountEpoch.get()

    /** 只清理仍属于 [revokedEpoch] 的缓存；若期间已有新登录成功，不得清掉新账号数据。 */
    suspend fun completeLogout(revokedEpoch: Long) {
        accountMutex.withLock {
            val stillRevoked = synchronized(accountLock) {
                accountEpoch.get() == revokedEpoch && !_session.value.isLoggedIn
            }
            if (!stillRevoked) return@withLock
            bleController.disconnect()
            cacheStore.clearKey(KEY_WALLET)
            cacheStore.clearKey(KEY_ACTIVE_ORDER)
        }
    }

    suspend fun logout() {
        completeLogout(invalidateSessionNow())
    }

    suspend fun sendSmsCode(phone: String, typeId: Int = 3) = withContext(Dispatchers.IO) {
        val clean = phone.trim()
        val secret = QzxyCrypto.smsSecret(clean)
        val url = "${apiBaseUrl()}/user/verification/code/get".toHttpUrl().newBuilder()
            .addQueryParameter("telephone", clean)
            .addQueryParameter("secret", secret)
            .addQueryParameter("typeId", typeId.toString())
            .addQueryParameter("platform", "1")
            .build()
        val req = Request.Builder().url(url).get().build()
        val obj = executeJson(req, "发送验证码失败")
        ensureSuccess(obj, "验证码发送失败")
    }

    suspend fun loginWithPassword(phone: String, rawPassword: String): QzxySession = withContext(Dispatchers.IO) {
        val attempt = authAttempt.incrementAndGet()
        val clean = phone.trim()
        val body = FormBody.Builder()
            .add("telephone", clean)
            .add("password", QzxyCrypto.encryptPassword(rawPassword))
            .add("phoneSystem", "android")
            .add("type", "0")
            .add("version", "6.5.28")
            .build()
        val req = Request.Builder().url("${apiBaseUrl()}/user/login").post(body).build()
        handleLoginResponse(clean, executeJson(req, "趣智登录失败"), attempt)
    }

    suspend fun loginWithSms(phone: String, smsCode: String): QzxySession = withContext(Dispatchers.IO) {
        val attempt = authAttempt.incrementAndGet()
        val clean = phone.trim()
        val body = FormBody.Builder()
            .add("telephone", clean)
            .add("smsCode", smsCode.trim())
            .add("type", "5")
            .add("phoneSystem", "android")
            .add("version", "6.5.28")
            .build()
        val req = Request.Builder().url("${apiBaseUrl()}/user/registerAndLogin").post(body).build()
        handleLoginResponse(clean, executeJson(req, "短信登录失败"), attempt)
    }

    private suspend fun handleLoginResponse(phone: String, root: JsonObject, attempt: Long): QzxySession {
        ensureSuccess(root, "趣智登录失败")
        ensureLoginAttempt(attempt)
        val data = root["data"] as? JsonObject ?: throw AppError.Parse("登录响应缺少 data")
        val acc = data["userAccount"] as? JsonObject
        val baseSession = QzxySession(
            loginCode = data.str("loginCode").orEmpty(),
            userId = data.str("userId").orEmpty(),
            accountId = acc?.str("accountId") ?: data.str("accountId").orEmpty(),
            projectId = acc?.str("projectId") ?: data.str("projectId").orEmpty(),
            telephone = phone,
            displayName = acc?.str("name").orEmpty(),
        )
        if (!baseSession.isLoggedIn) throw AppError.Parse("未获取到有效的趣智登录凭证")
        val baseReq = accountMutex.withLock {
            val nextOwner = accountOwner(baseSession)
            val prevActive = cacheStore.get(KEY_ACTIVE_ORDER, QzxyActiveOrder.serializer())?.value
            val prevWallet = cacheStore.get(KEY_WALLET, QzxyWalletSnapshot.serializer())?.value
            val prevOwner = prevActive?.ownerKey?.takeIf { it.isNotBlank() }
                ?: prevWallet?.ownerKey?.takeIf { it.isNotBlank() }
                ?: _session.value.takeIf { it.isLoggedIn }?.let(::accountOwner)
            val sameAccount = prevOwner == nextOwner
            synchronized(accountLock) {
                ensureLoginAttempt(attempt)
                // 先撤掉旧账号的可见性并换 epoch，随后才允许请求写钱包/订单。
                bleController.disconnect()
                accountEpoch.incrementAndGet()
                saveSessionLocked(QzxySession())
            }
            // 同账号过期重登保留未结算活跃订单与设备列表；切换其他账号时彻底隔离清空。
            cacheStore.clearKey(KEY_WALLET)
            if (!sameAccount) {
                cacheStore.clearKey(KEY_ACTIVE_ORDER)
                cacheStore.clearKey(KEY_DEVICES)
            }
            val epoch = synchronized(accountLock) {
                ensureLoginAttempt(attempt)
                saveSessionLocked(baseSession)
                accountEpoch.get()
            }
            AccountRequest(baseSession, epoch)
        }

        // 并发拉取学校名与多项目账户映射（不阻断登录成功）
        val (projects, schoolName) = coroutineScope {
            val projectsTask = async(Dispatchers.IO) {
                runCatching { fetchProjectAccounts(baseSession) }.getOrDefault(emptyMap())
            }
            val schoolTask = async(Dispatchers.IO) {
                runCatching { fetchSchoolName(baseSession) }.getOrDefault("")
            }
            projectsTask.await() to schoolTask.await()
        }
        ensureLoginAttempt(attempt)
        val enriched = baseSession.copy(
            schoolName = schoolName.ifBlank { baseSession.schoolName },
            projectAccounts = projects + (baseSession.projectId to baseSession.accountId),
        )
        accountMutex.withLock {
            synchronized(accountLock) {
                ensureLoginAttempt(attempt)
                if (_session.value != baseReq.session) {
                    throw CancellationException("趣智登录会话已被替换")
                }
                saveSessionLocked(enriched)
            }
        }
        return enriched
    }

    private fun fetchProjectAccounts(s: QzxySession): Map<String, String> {
        val obj = getAuthed("/user/project/list", s)
        val arr = obj["data"] as? JsonArray ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        arr.forEach { el ->
            val o = el as? JsonObject ?: return@forEach
            val pid = o.str("projectId").orEmpty()
            val aid = o.str("accountId").orEmpty()
            if (pid.isNotBlank() && aid.isNotBlank()) out[pid] = aid
        }
        return out
    }

    private fun fetchSchoolName(s: QzxySession): String {
        val obj = getAuthed("/project/info/triple", s)
        return (obj["data"] as? JsonObject)?.str("projectName").orEmpty()
    }

    suspend fun refreshWalletAndBills(): QzxyWalletSnapshot = withContext(Dispatchers.IO) {
        val req = beginAccountRequest()
        val s = req.session
        val failures = mutableListOf<Throwable>()
        var stopForRelogin = false

        fun record(result: Result<*>) {
            val error = result.exceptionOrNull() ?: return
            failures += error
            if (error is AppError.ReLoginRequired) stopForRelogin = true
        }

        // 单个子请求失败只影响自己对应的字段；只有明确成功才允许用新值（包括显式空结果）替换旧缓存。
        val walletResult = refreshAttempt {
            val obj = getAuthed("/account/wallet", s)
            ensureSuccess(obj, "获取钱包余额失败")
            parseWalletBalance(obj)
        }.also {
            currentCoroutineContext().ensureActive()
            ensureCurrent(req)
            record(it)
        }
        val walletOk = walletResult.isSuccess
        val walletYuan = walletResult.getOrNull()

        var campusOk = false
        var campusSignedNew = false
        var campusYuanNew: Double? = null
        var useCodeOk = false
        var useCodeNew: QzxyUseCode? = null
        var billsOk = false
        var billsNew: List<QzxyBillItem> = emptyList()

        if (!stopForRelogin) {
            // 第一阶段钱包请求已验证会话有效：剩余 4 路独立只读请求并发拉取（5 RTT → 2 RTT），
            // 按固定顺序归集结果与异常，完整保持单段失败保留旧缓存的语义。
            val ymNow = YearMonth.now()
            val ymPrev = ymNow.minusMonths(1)
            val fmt = DateTimeFormatter.ofPattern("yyyy-MM")
            val (campusResult, useCodeResult, billNowResult, billPrevResult) = coroutineScope {
                val campusTask = async(Dispatchers.IO) {
                    refreshAttempt {
                        val obj = getAuthed("/settlement/campus/userInfo", s)
                        if (isUnsupportedCampusPayment(obj)) {
                            // 学校没有接入一卡通免密支付时，该接口会返回 errorCode=12。
                            // 这是账户在该项目的稳定能力缺失，不是会话/网络故障，也不影响趣智钱包、使用码和账单。
                            null
                        } else {
                            ensureSuccess(obj, "获取校园卡信息失败")
                            parseCampusCardState(obj)
                        }
                    }
                }
                val useCodeTask = async(Dispatchers.IO) {
                    refreshAttempt {
                        val obj = getAuthed("/account/useCode/new", s)
                        ensureSuccess(obj, "获取使用码失败")
                        parseUseCodeResponse(obj)
                    }
                }
                val billNowTask = async(Dispatchers.IO) {
                    refreshAttempt {
                        val bObj = getAuthed(
                            "/order/query/account/bill/list",
                            s,
                            extraQuery = mapOf("month" to ymNow.format(fmt), "billRequestType" to "2"),
                        )
                        ensureSuccess(bObj, "获取消费账单失败")
                        parseBillsResponse(bObj)
                    }
                }
                val billPrevTask = async(Dispatchers.IO) {
                    refreshAttempt {
                        val bObj = getAuthed(
                            "/order/query/account/bill/list",
                            s,
                            extraQuery = mapOf("month" to ymPrev.format(fmt), "billRequestType" to "2"),
                        )
                        ensureSuccess(bObj, "获取消费账单失败")
                        parseBillsResponse(bObj)
                    }
                }
                listOf(campusTask.await(), useCodeTask.await(), billNowTask.await(), billPrevTask.await())
            }

            currentCoroutineContext().ensureActive()
            ensureCurrent(req)

            @Suppress("UNCHECKED_CAST")
            val typedCampus = campusResult as Result<Pair<Boolean, Double?>?>
            record(typedCampus)
            if (typedCampus.isSuccess) {
                campusOk = true
                // 与官方客户端一致：此配置不可用时清除旧的一卡通展示，回退到真实趣智钱包余额。
                // 仅清除该项快照；不把“未接入一卡通”扩散成全页刷新失败。
                val state = typedCampus.getOrNull()
                campusSignedNew = state?.first ?: false
                campusYuanNew = state?.second
            }

            @Suppress("UNCHECKED_CAST")
            val typedUseCode = useCodeResult as Result<QzxyUseCode?>
            record(typedUseCode)
            if (typedUseCode.isSuccess) {
                useCodeOk = true
                useCodeNew = typedUseCode.getOrThrow()
            }

            @Suppress("UNCHECKED_CAST")
            val typedBillNow = billNowResult as Result<List<QzxyBillItem>>
            @Suppress("UNCHECKED_CAST")
            val typedBillPrev = billPrevResult as Result<List<QzxyBillItem>>
            record(typedBillNow)
            record(typedBillPrev)
            if (typedBillNow.isSuccess && typedBillPrev.isSuccess) {
                billsOk = true
                billsNew = (typedBillNow.getOrThrow() + typedBillPrev.getOrThrow())
                    .distinctBy { "${it.orderId}_${it.consumeDate}" }
            }
        }

        currentCoroutineContext().ensureActive()
        ensureCurrent(req)
        if (!walletOk && !campusOk && !useCodeOk && !billsOk) throw selectRefreshFailure(failures)

        val merged = accountMutex.withLock {
            ensureCurrent(req)
            currentCoroutineContext().ensureActive()
            val old = cacheStore.get(KEY_WALLET, QzxyWalletSnapshot.serializer())?.value?.visibleTo(s)
            ensureCurrent(req)
            currentCoroutineContext().ensureActive()
            val snap = QzxyWalletSnapshot(
                walletYuan = if (walletOk) walletYuan else old?.walletYuan,
                campusCardYuan = if (campusOk) campusYuanNew else old?.campusCardYuan,
                campusSigned = if (campusOk) campusSignedNew else old?.campusSigned ?: false,
                useCode = if (useCodeOk) useCodeNew else old?.useCode,
                bills = if (billsOk) billsNew else old?.bills.orEmpty(),
                ownerKey = accountOwner(s),
            )
            ensureCurrent(req)
            currentCoroutineContext().ensureActive()
            cacheStore.put(KEY_WALLET, null, snap, QzxyWalletSnapshot.serializer())
            snap
        }
        if (failures.isNotEmpty()) throw selectRefreshFailure(failures)
        merged
    }

    suspend fun generateCandidateUseCode(): Pair<String, Int> = withContext(Dispatchers.IO) {
        val req = beginAccountRequest()
        ensureCurrent(req)
        val obj = postAuthed("/account/useCode/new/generate", req.session)
        ensureCurrent(req)
        ensureSuccess(obj, "换码失败")
        val d = obj["data"] as? JsonObject ?: throw AppError.Parse("未返回候选使用码")
        val code = d.str("useCode").orEmpty()
        val remain = d.int("remainTimes") ?: 0
        if (code.isBlank()) throw AppError.Parse("候选使用码为空")
        code to remain
    }

    suspend fun commitUseCode(code: String) = withContext(Dispatchers.IO) {
        val req = beginAccountRequest()
        ensureCurrent(req)
        val obj = postAuthed("/account/useCode/new/set", req.session, mapOf("useCode" to code.trim()))
        ensureCurrent(req)
        ensureSuccess(obj, "领取使用码失败")
    }

    suspend fun toggleUseCode(enable: Boolean) = withContext(Dispatchers.IO) {
        val req = beginAccountRequest()
        ensureCurrent(req)
        val obj = postAuthed(
            "/account/useCode/new/status/update",
            req.session,
            mapOf("useCodeStatus" to if (enable) "1" else "0"),
        )
        ensureCurrent(req)
        ensureSuccess(obj, "更新使用码开关失败")
    }

    suspend fun lookupAndSaveDevice(rawMacOrQr: String): QzxyDevice = withContext(Dispatchers.IO) {
        val req = beginAccountRequest()
        val s = req.session
        val rawPlain = QzxyCrypto.normalizeMacPlain(rawMacOrQr)
            ?: throw AppError.Business("无法识别设备 MAC，请扫设备贴纸或输入 12 位 MAC 地址")
        val variants = QzxyCrypto.macLookupVariants(rawPlain)
        var matchedData: JsonObject? = null
        var matchedVariant = variants.first()
        var lastResponse: JsonObject? = null
        for (variant in variants) {
            ensureCurrent(req)
            val obj = getAuthed("/device/info/mac", s, extraQuery = mapOf("macAddress" to variant))
            ensureCurrent(req)
            lastResponse = obj
            val d = obj["data"] as? JsonObject
            if (obj.bool("success") == true && d != null) {
                matchedData = d
                matchedVariant = variant
                break
            }
        }
        val d = matchedData ?: run {
            lastResponse?.let { ensureSuccess(it, "查询设备信息失败") }
            throw AppError.Business("未查到该 MAC 对应的趣智设备")
        }
        val ledgerMac = QzxyCrypto.normalizeMacPlain(d.str("macAddress").orEmpty())
            ?: QzxyCrypto.normalizeMacPlain(matchedVariant)
            ?: rawPlain
        val realMac = QzxyCrypto.normalizeMacPlain(d.str("realMac").orEmpty())
        val connectMac = realMac ?: if (rawPlain != ledgerMac) rawPlain else ""
        val device = QzxyDevice(
            deviceId = d.str("deviceId").orEmpty(),
            deviceName = d.str("deviceName").orEmpty().ifBlank { "趣智设备 $ledgerMac" },
            snCode = d.str("snCode").orEmpty().ifBlank { ledgerMac },
            macPlain = ledgerMac,
            projectId = d.str("projectId").orEmpty().ifBlank { s.projectId },
            bigTypeId = d.int("bigTypeId") ?: 0,
            smallTypeId = d.int("smallTypeId") ?: 0,
            withholdMoney = d.dbl("withholdMoney") ?: 0.0,
            onlineStatusId = d.int("onlineStatusId") ?: 1,
            isBle = d.bool("isBle") == true || (d.int("isBle") ?: 0) == 1 || (d.int("communicationTypeId") == 1),
            connectMac = connectMac,
        )
        upsertSavedDevice(req, device)
        device
    }

    suspend fun removeSavedDevice(macPlain: String) {
        val req = beginAccountRequest()
        accountMutex.withLock {
            ensureCurrent(req)
            val existing = cacheStore.get(KEY_DEVICES, QzxySavedDevices.serializer())?.value?.devices.orEmpty()
            val next = existing.filterNot { it.macPlain == macPlain }
            // get 在锁内仍可能挂起；invalidateSessionNow 不取 accountMutex，发布前再校验一次。
            ensureCurrent(req)
            cacheStore.put(KEY_DEVICES, null, QzxySavedDevices(next), QzxySavedDevices.serializer())
        }
    }

    suspend fun toggleDeviceBleMode(macPlain: String, useBle: Boolean) {
        val req = beginAccountRequest()
        accountMutex.withLock {
            toggleDeviceBleModeLocked(req, macPlain, useBle)
        }
    }

    /** 调用方必须已持有 [accountMutex]；读改写全程持锁并以 [req] 校验当前账号。 */
    private suspend fun toggleDeviceBleModeLocked(req: AccountRequest, macPlain: String, useBle: Boolean) {
        ensureCurrent(req)
        val existing = cacheStore.get(KEY_DEVICES, QzxySavedDevices.serializer())?.value?.devices.orEmpty()
        val next = existing.map { if (it.macPlain == macPlain) it.copy(isBle = useBle) else it }
        // get 在锁内仍可能挂起；invalidateSessionNow 不取 accountMutex，发布前再校验一次。
        ensureCurrent(req)
        cacheStore.put(KEY_DEVICES, null, QzxySavedDevices(next), QzxySavedDevices.serializer())
    }

    private suspend fun upsertSavedDevice(req: AccountRequest, device: QzxyDevice) {
        accountMutex.withLock {
            ensureCurrent(req)
            val existing = cacheStore.get(KEY_DEVICES, QzxySavedDevices.serializer())?.value?.devices.orEmpty()
            val merged = listOf(device) + existing.filterNot { it.macPlain == device.macPlain }
            cacheStore.put(KEY_DEVICES, null, QzxySavedDevices(merged), QzxySavedDevices.serializer())
        }
    }

    suspend fun fetchDryerModes(device: QzxyDevice): List<QzxyDryerMode> = withContext(Dispatchers.IO) {
        val req = beginAccountRequest()
        ensureCurrent(req)
        val s = req.session
        val obj = getAuthed(
            "/device/mode/list",
            s,
            targetProjectId = device.projectId,
            extraQuery = buildMap {
                put("smallTypeId", device.smallTypeId.toString())
                if (device.deviceId.isNotBlank()) put("deviceId", device.deviceId)
            },
        )
        ensureCurrent(req)
        ensureSuccess(obj, "获取吹风套餐失败")
        val arr = obj["data"] as? JsonArray ?: return@withContext emptyList()
        arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val mid = o.int("modeId") ?: return@mapNotNull null
            val moneyYuan = o.dbl("modeMoneyYuan") ?: ((o.dbl("modeMoney") ?: 0.0) / 1000.0)
            QzxyDryerMode(
                modeId = mid,
                modeName = o.str("modeName").orEmpty().ifBlank { "套餐 $mid" },
                priceYuan = moneyYuan,
                durationMinutes = o.str("modeTimeMinute").orEmpty(),
            )
        }
    }

    /** 云端 TCP 开阀（热水器 / 直饮水 / 联网吹风机套餐）并轮询 downRateResult 拿 orderNo。 */
    suspend fun startCloudDevice(device: QzxyDevice, modeId: Int? = null): QzxyActiveOrder = withContext(Dispatchers.IO) {
        controlPlane.requireNativeWriteAllowed(ControlPlaneModuleIds.QZXY)
        val req = beginAccountRequest()
        val s = req.session
        ensureCurrent(req)
        val existingActive = getActiveOrder(req)
        if (existingActive != null && existingActive.device.macPlain != device.macPlain) {
            throw AppError.Business(
                "当前有进行中/待核对的订单（${existingActive.device.deviceName.ifBlank { existingActive.device.macPlain }}），请先停止结算后再开启其他设备",
            )
        }
        val path = if (modeId != null) "/order/tcpDevice/downRate/modeOrder" else "/order/tcpDevice/downRate/rateOrder"
        val startObj = postAuthed(
            path = path,
            session = s,
            extraFields = mapOf("xfModel" to (modeId ?: 0).toString(), "snCode" to device.snCode),
            targetProjectId = device.projectId,
        )
        ensureCurrent(req)
        ensureSuccess(startObj, "开启设备失败")

        // 写前落盘（WAL）：云端开阀已受理，立即持久化待确认订单，避免轮询期间进程被杀丢失计费状态。
        val startedAt = System.currentTimeMillis()
        persistActiveOrder(
            req,
            QzxyActiveOrder(
                device = device,
                orderNo = "",
                startedAtMillis = startedAt,
                viaBle = false,
                ownerKey = accountOwner(s),
            ),
        )

        var confirmedOrderNo = ""
        for (attempt in 0 until 8) {
            delay(if (attempt == 0) 600L else 850L)
            ensureCurrent(req)
            val res = runCatching {
                postAuthed(
                    path = "/order/tcpDevice/query/downRateResult",
                    session = s,
                    extraFields = mapOf("snCode" to device.snCode),
                    targetProjectId = device.projectId,
                )
            }.getOrNull()
            ensureCurrent(req)
            val d = res?.get("data") as? JsonObject
            val ono = d?.str("orderNo").orEmpty()
            if (res?.bool("success") == true && ono.isNotBlank()) {
                confirmedOrderNo = ono
                break
            }
        }
        if (confirmedOrderNo.isBlank()) {
            // 兜底查一次 queryUsing
            ensureCurrent(req)
            val using = runCatching {
                postAuthed(
                    path = "/order/tcpDevice/query/rateOrder/using",
                    session = s,
                    extraFields = mapOf("xfModel" to "0", "snCode" to device.snCode),
                    targetProjectId = device.projectId,
                )
            }.getOrNull()
            ensureCurrent(req)
            if (using?.bool("success") == true) {
                confirmedOrderNo = (using["data"] as? JsonObject)?.str("orderNo").orEmpty()
            }
        }
        val order = QzxyActiveOrder(
            device = device,
            orderNo = confirmedOrderNo,
            startedAtMillis = startedAt,
            viaBle = false,
            ownerKey = accountOwner(s),
        )
        persistActiveOrder(req, order)
        if (confirmedOrderNo.isBlank()) {
            // 保留“启动结果待核对”的本机状态，但不能向界面报开启成功或生成正常计时订单。
            throw AppError.Network("设备启动结果未知，尚未确认订单号，请核对设备状态，切勿重复启动")
        }
        order
    }

    /** 云端关阀 + 轮询复核设备空闲 + 查询消费结算金额（厘转元）。 */
    suspend fun stopCloudDevice(active: QzxyActiveOrder): Double? = withContext(Dispatchers.IO) {
        val req = beginAccountRequest()
        val s = req.session
        ensureCurrent(req)
        var confirmedIdleWithoutOrder = false
        val orderNo = active.orderNo.ifBlank {
            ensureCurrent(req)
            val using = runCatching {
                postAuthed(
                    path = "/order/tcpDevice/query/rateOrder/using",
                    session = s,
                    extraFields = mapOf("xfModel" to "0", "snCode" to active.device.snCode),
                    targetProjectId = active.device.projectId,
                )
            }.getOrNull()
            ensureCurrent(req)
            if (using?.bool("success") == true) {
                val found = (using["data"] as? JsonObject)?.str("orderNo").orEmpty()
                if (found.isBlank() && using["data"] is JsonObject) {
                    confirmedIdleWithoutOrder = true
                }
                found
            } else {
                ""
            }
        }
        if (orderNo.isBlank()) {
            if (confirmedIdleWithoutOrder) {
                persistActiveOrder(req, null)
                return@withContext null
            }
            throw AppError.Business("未获取到进行中的订单号，请稍后重试或到账单核对")
        }

        val closeObj = postAuthed(
            path = "/order/tcpDevice/closeOrder",
            session = s,
            extraFields = mapOf("snCode" to active.device.snCode, "orderNo" to orderNo),
            targetProjectId = active.device.projectId,
        )
        ensureCurrent(req)
        val closeCode = closeObj.int("errorCode") ?: 0
        if (closeObj.bool("success") != true && closeCode != 307) {
            throw AppError.Business(closeObj.str("errorMessage") ?: "关水指令未受理")
        }

        // 轮询 queryUsing 确认空闲（最多 8 次）；查询失败或仍在用都不能当作已停止。
        var confirmedIdle = false
        for (attempt in 0 until 8) {
            delay(850L)
            ensureCurrent(req)
            val using = runCatching {
                postAuthed(
                    path = "/order/tcpDevice/query/rateOrder/using",
                    session = s,
                    extraFields = mapOf("xfModel" to "0", "snCode" to active.device.snCode),
                    targetProjectId = active.device.projectId,
                )
            }.getOrNull()
            ensureCurrent(req)
            if (isQzxyCloudDeviceIdle(using, orderNo)) {
                confirmedIdle = true
                break
            }
        }
        if (!confirmedIdle) {
            // 关阀已受理但尚未确认停止：保留 active，提示核对，避免重复关水/丢失计费状态。
            throw AppError.Network("关水指令已受理，但尚未确认设备停止，已保留活跃订单；请核对设备状态后稍后重试，切勿重复关水")
        }

        persistActiveOrder(req, null)

        // 查询消费结果（⚠️ consumeMoney 单位为厘，1 元 = 1000 厘）
        repeat(4) {
            delay(700L)
            ensureCurrent(req)
            val settle = runCatching {
                postAuthed(
                    path = "/order/consumeOrder/result/query",
                    session = s,
                    extraFields = mapOf("snCode" to active.device.snCode, "orderNo" to orderNo),
                    targetProjectId = active.device.projectId,
                )
            }.getOrNull()
            ensureCurrent(req)
            val d = settle?.get("data") as? JsonObject
            val li = d?.dbl("consumeMoney")
            if (settle?.bool("success") == true && li != null) {
                return@withContext li / 1000.0
            }
        }
        null
    }

    /**
     * 自动检测专用：只读查询设备是否仍在为当前订单工作，不关阀、不结算、不清卡、不修改待确认标记。
     * 云端必须拿到 success=true 且显式 data 对象；蓝牙每次独立连接后读取一次可信状态并断开。
     */
    suspend fun probeActiveOrder(active: QzxyActiveOrder): ActiveRunObservation = withContext(Dispatchers.IO) {
        if (active.viaBle) probeBleActiveOrder(active) else probeCloudActiveOrder(active)
    }

    private suspend fun probeCloudActiveOrder(active: QzxyActiveOrder): ActiveRunObservation {
        if (active.orderNo.isBlank()) return ActiveRunObservation.UNKNOWN
        val req = beginAccountRequest()
        if (active.ownerKey.isNotBlank() && active.ownerKey != accountOwner(req.session)) {
            return ActiveRunObservation.UNKNOWN
        }
        val using = try {
            postAuthed(
                path = "/order/tcpDevice/query/rateOrder/using",
                session = req.session,
                extraFields = mapOf("xfModel" to "0", "snCode" to active.device.snCode),
                targetProjectId = active.device.projectId,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError.ReLoginRequired) {
            throw e
        } catch (e: Throwable) {
            return ActiveRunObservation.UNKNOWN
        }
        ensureCurrent(req)
        return classifyQzxyCloudRunObservation(using, active.orderNo)
    }

    private suspend fun probeBleActiveOrder(active: QzxyActiveOrder): ActiveRunObservation =
        bleOperationMutex.withLock {
            val req = beginAccountRequest()
            ensureCurrent(req)
            val latest = getActiveOrder(req) ?: return@withLock ActiveRunObservation.UNKNOWN
            if (!latest.viaBle || latest.orderNo != active.orderNo ||
                latest.startedAtMillis != active.startedAtMillis ||
                latest.device.macPlain != active.device.macPlain ||
                latest.blePending != QzxyBlePending.NONE
            ) {
                return@withLock ActiveRunObservation.UNKNOWN
            }
            val connectMac = latest.bleConnectMac.ifBlank { latest.device.bleConnectMac }
            val wasReady = bleController.isReady
            val conn = try {
                bleController.ensureConnected(connectMac, timeoutMs = 5_000L)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                return@withLock ActiveRunObservation.UNKNOWN
            }
            try {
                ensureCurrent(req)
                if (conn !is BleConnectOutcome.Ready) return@withLock ActiveRunObservation.UNKNOWN
                val state = try {
                    bleController.queryState(timeoutMs = 4_000L)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    null
                } ?: return@withLock ActiveRunObservation.UNKNOWN
                ensureCurrent(req)
                when (state.state) {
                    1 -> ActiveRunObservation.RUNNING
                    // 0=空闲；3/6=已停止但有待结算记录。只确认“设备已停止”，不代替用户清账。
                    0, 3, 6 -> ActiveRunObservation.STOPPED
                    else -> ActiveRunObservation.UNKNOWN
                }
            } finally {
                if (!wasReady) bleController.disconnect()
            }
        }

    data class BleSettleOutcome(
        val costYuan: Double?,
        val recordCleared: Boolean,
    )

    /**
     * 蓝牙水表直连开阀：
     * GATT 连接 → 0x23 查状态（自动补结 state=3/6、恢复本机订单或拦截占用 state=1）
     * → ios/6.5.34 兼容签名请求下发费率包 → 0x21 写费率开阀并持久化活跃订单。
     */
    suspend fun startBleMeter(
        device: QzxyDevice,
        onProgress: (String) -> Unit = {},
    ): QzxyBleStartResult = withContext(Dispatchers.IO) {
        controlPlane.requireNativeWriteAllowed(ControlPlaneModuleIds.QZXY)
        bleOperationMutex.withLock {
            val req = beginAccountRequest()
            val s = req.session
            val connectMac = device.bleConnectMac
            ensureCurrent(req)
            // 另一台设备还有活跃或待确认的订单：禁止开新表，防止覆盖并丢失上一笔订单/预扣凭证。
            val otherActive = getActiveOrder(req)?.takeIf {
                it.device.macPlain != device.macPlain
            }
            if (otherActive != null) {
                throw AppError.Business(
                    "当前还有未结束的订单（${otherActive.device.deviceName.ifBlank { otherActive.device.macPlain }}），" +
                        "请先停止结算或刷新原设备状态后再开启其他设备",
                )
            }
            onProgress("正在连接蓝牙水表…")
            val conn = bleController.connect(connectMac)
            ensureCurrent(req)
            when (conn) {
                BleConnectOutcome.Ready -> Unit
                BleConnectOutcome.NoWaterService -> {
                    accountMutex.withLock {
                        toggleDeviceBleModeLocked(req, device.macPlain, useBle = false)
                    }
                    throw AppError.Business("该设备不是蓝牙水控表，已自动切回联网模式，请重新点击开启")
                }
                is BleConnectOutcome.Failed -> throw AppError.Network(conn.reason)
            }

            var keepConnected = false
            try {
                ensureCurrent(req)
                onProgress("正在读取水表状态…")
                val qs = queryBleStateWithRetry(req)
                    ?: throw AppError.Network("未收到蓝牙水表状态应答，请靠近设备后重试")
                ensureCurrent(req)

                // ① 设备存在遗留未结算记录（state=3 或 state=6）：先自动采集上传并 0x86 写回清表
                if (qs.state == BLE_STATE_PENDING_SETTLE || qs.state == BLE_STATE_PENDING_SETTLE_ALT) {
                    onProgress("发现遗留未结算记录，正在自动结清…")
                    val settle = settleBleRecord(req, device, qs, onProgress)
                    ensureCurrent(req)
                    if (!settle.recordCleared) {
                        throw AppError.Business("上一笔遗留账单已上传结算，但设备清理未确认；已保留活跃订单，请靠近水表重试并先核对账单，切勿重复结算")
                    }
                    val existing = getActiveOrder(req)
                    if (shouldClearQzxyBleActiveOrder(settle.recordCleared, existing?.device?.macPlain == device.macPlain)) {
                        persistActiveOrder(req, null)
                    }
                    return@withLock QzxyBleStartResult.Recovered(
                        "已自动结清上一笔遗留账单，请再次点击一键开水",
                    )
                }

                // ② 设备非空闲（通常为 state=1 正在出水）：若是本机未关闭的订单直接恢复，否则拦截提示确认
                if (qs.state != 0) {
                    val existing = getActiveOrder(req)
                    if (existing != null && existing.viaBle && existing.device.macPlain == device.macPlain) {
                        // 待确认订单只有 state=1（正在出水）才是可信的“已启动”证据；其它未知状态继续保持待确认。
                        if (existing.blePending != QzxyBlePending.NONE &&
                            resolveQzxyBlePendingState(existing.blePending, qs.state) != QzxyBlePendingResolution.RUNNING_CONFIRMED
                        ) {
                            throw AppError.Network(
                                "水表返回状态码 ${qs.state}，仍无法确认上一笔蓝牙订单是否已启动/停止；待确认状态已保留，请靠近水表稍后刷新，切勿重复开水",
                            )
                        }
                        val resumed = existing.copy(
                            device = device,
                            bleProtocolType = qs.protocolType,
                            bleRandomNumber = qs.randomNumber.lowercase(),
                            bleConnectMac = connectMac,
                            blePending = QzxyBlePending.NONE,
                        )
                        persistActiveOrder(req, resumed)
                        keepConnected = true
                        return@withLock QzxyBleStartResult.Started(resumed, resumed = true)
                    }
                    return@withLock QzxyBleStartResult.Occupied(
                        device = device,
                        stateCode = qs.state,
                        message = "该水表当前正在出水中（状态码 ${qs.state}），可能是上次未正常关水或他人正在使用。",
                    )
                }

                // ②.5 空闲态且本机有同表待确认订单：state=0 是新的可信证据，按开阀是否曾确认分别处理。
                val pendingExisting = getActiveOrder(req)?.takeIf {
                    it.viaBle && it.blePending != QzxyBlePending.NONE && it.device.macPlain == device.macPlain
                }
                if (pendingExisting != null) {
                    when (resolveQzxyBlePendingState(pendingExisting.blePending, qs.state)) {
                        QzxyBlePendingResolution.NOT_STARTED_VOID -> {
                            // 开阀从未确认，现在设备明确空闲：先作废未生效订单，成功后再清卡并允许重新开水。
                            onProgress("确认上次开阀未启动，正在作废未生效订单…")
                            voidBleOrderOrThrow(req, device.projectId, pendingExisting.bleConsumeDate)
                            ensureCurrent(req)
                            persistActiveOrder(req, null)
                        }
                        QzxyBlePendingResolution.STOPPED_NO_RECORD -> {
                            // 开阀此前已确认，只是关阀 ACK 丢失；现在明确空闲且无记录，直接清卡。
                            persistActiveOrder(req, null)
                        }
                        else -> throw AppError.Network("仍无法确认上一笔蓝牙订单状态（水表状态码 ${qs.state}），待确认状态已保留，请稍后刷新重试")
                    }
                }

                // ③ 空闲态（state=0）：向服务端请求蓝牙费率包（走 ios/6.5.34 兼容通道，randomNumber 统一小写）
                ensureCurrent(req)
                onProgress("正在获取蓝牙计费信息…")
                val randomLower = qs.randomNumber.lowercase()
                val sig = QzxyCrypto.signBleRateOrder(
                    loginCode = s.loginCode,
                    telephone = s.telephone,
                    deviceId = device.deviceId,
                    xfModel = "0",
                    randomNumber = randomLower,
                ) ?: throw AppError.Business("蓝牙签名生成失败，请重新登录")

                val rateObj = postAuthed(
                    path = "/order/downRate/bluetooth/rateOrder",
                    session = s,
                    extraFields = buildBleRateOrderFields(
                        device = device,
                        macType = QzxyCrypto.macType(qs.devType, qs.a1),
                        protocolType = qs.protocolType,
                        randomNumberLower = randomLower,
                        signature = sig,
                    ),
                    targetProjectId = device.projectId,
                    bleCompat = true,
                )
                ensureCurrent(req)
                ensureSuccess(rateObj, "获取蓝牙费率包失败")
                val d = rateObj["data"] as? JsonObject ?: throw AppError.Parse("蓝牙费率包响应为空")
                val downHex = d.str("downData").orEmpty()
                val consumeDate = d.str("consumeDate").orEmpty()
                val serverOrderNo = d.str("orderNo") ?: d.str("liquidOrderNo")
                val startedAt = System.currentTimeMillis()
                fun newActiveOrder(pending: QzxyBlePending) = QzxyActiveOrder(
                    device = device,
                    orderNo = serverOrderNo ?: consumeDate.ifBlank { "BLE_$startedAt" },
                    startedAtMillis = startedAt,
                    viaBle = true,
                    bleConsumeDate = consumeDate,
                    bleProtocolType = qs.protocolType,
                    bleRandomNumber = randomLower,
                    bleConnectMac = connectMac,
                    blePending = pending,
                    ownerKey = accountOwner(s),
                )

                // 写前落盘（WAL）：rateOrder 已扣预授权（如 ¥5），在解析/写 0x21 之前立即持久化 consumeDate，防崩丢钱。
                persistActiveOrder(req, newActiveOrder(QzxyBlePending.START_UNCONFIRMED))

                val downBytes = QzxyBleFrame.fromHex(downHex)?.takeIf { it.isNotEmpty() }
                if (downBytes == null) {
                    val voided = consumeDate.isNotBlank() && runCatching {
                        reportBleFail(s, device.projectId, consumeDate)
                    }.getOrDefault(false)
                    if (voided) persistActiveOrder(req, null)
                    throw AppError.Parse(
                        if (voided) "费率包格式无效，已作废本次预扣订单"
                        else "费率包格式无效，已保留待确认记录，请刷新水表状态退还预扣款",
                    )
                }

                // ④ 写 0x21 费率包开阀
                ensureCurrent(req)
                onProgress("正在向水表下发开阀指令…")
                val ack = try {
                    bleController.writeRate(downBytes)
                } catch (e: CancellationException) {
                    // WAL 已提前落盘为 START_UNCONFIRMED，取消时直接上抛即可保留现场。
                    throw e
                }
                ensureCurrent(req)
                val openPlan = planQzxyBleOpenAck(ack)
                if (openPlan.reportVoidNow) {
                    // 设备明确返回非成功状态码 = 明确拒绝/未启动：仅在服务端确认作废后才清 WAL；否则保留待确认供重试退预扣。
                    ensureCurrent(req)
                    val voided = if (consumeDate.isNotBlank()) {
                        runCatching { reportBleFail(s, device.projectId, consumeDate) }.getOrDefault(false)
                    } else {
                        true
                    }
                    ensureCurrent(req)
                    if (voided) {
                        persistActiveOrder(req, null)
                        throw AppError.Network("设备明确拒绝开阀（未启动），已作废未生效预扣单，请核对水表状态后重试")
                    } else {
                        throw AppError.Network("设备明确拒绝开阀，但作废上报暂未成功；已保留待确认订单，请点击「刷新状态」重试退还预扣款")
                    }
                }
                if (!openPlan.confirmedStarted) {
                    // ACK 超时/断连/取消/空载荷：设备可能已经出水，绝不上报作废，保留 WAL 为待确认订单。
                    val pendingOrder = newActiveOrder(openPlan.pending)
                    persistActiveOrder(req, pendingOrder)
                    return@withLock QzxyBleStartResult.Pending(
                        order = pendingOrder,
                        message = "开阀结果待确认：未收到水表明确应答，水表可能已开始出水。已保留待确认订单，请靠近水表点击「刷新水表状态」确认，切勿重复开水",
                    )
                }
                ensureCurrent(req)

                val activeOrder = newActiveOrder(QzxyBlePending.NONE)
                persistActiveOrder(req, activeOrder)
                keepConnected = true
                QzxyBleStartResult.Started(activeOrder, resumed = false)
            } finally {
                if (!keepConnected) bleController.disconnect()
            }
        }
    }

    /** 蓝牙水表直连关阀 → 断连重连读取最新状态 → 采集上传结算 → AES 解密 clData 写回 0x86 清表。 */
    suspend fun stopBleMeter(
        active: QzxyActiveOrder,
        onProgress: (String) -> Unit = {},
    ): BleSettleOutcome = withContext(Dispatchers.IO) {
        bleOperationMutex.withLock {
            val connectMac = active.bleConnectMac.ifBlank { active.device.bleConnectMac }
            closeAndSettleBleDevice(
                device = active.device,
                connectMac = connectMac,
                consumeDateForFail = active.bleConsumeDate,
                pending = active.blePending,
                onProgress = onProgress,
            )
        }
    }

    /** 用户在占用二次确认弹窗中主动选择「直接关水结算」。 */
    suspend fun forceStopOccupiedBleMeter(
        device: QzxyDevice,
        onProgress: (String) -> Unit = {},
    ): BleSettleOutcome = withContext(Dispatchers.IO) {
        bleOperationMutex.withLock {
            closeAndSettleBleDevice(
                device = device,
                connectMac = device.bleConnectMac,
                consumeDateForFail = "",
                pending = QzxyBlePending.NONE,
                onProgress = onProgress,
            )
        }
    }

    /**
     * 待确认蓝牙订单的用户主动核对（「刷新水表状态」）：
     * 只依据 0x23 可信状态推进——state=1 恢复为进行中；state=3/6 走原有可信结算；
     * state=0 时只有“开阀从未确认”才作废未生效订单，已确认开阀的只清卡；
     * 查询失败/超时/未知状态码/其它异常一律保留待确认，绝不作废订单或帮用户结束出水。
     */
    suspend fun reconcileBleActiveOrder(
        active: QzxyActiveOrder,
        onProgress: (String) -> Unit = {},
    ): QzxyBleReconcileResult = withContext(Dispatchers.IO) {
        bleOperationMutex.withLock {
            val req = beginAccountRequest()
            ensureCurrent(req)
            val latest = getActiveOrder(req)?.takeIf { it.viaBle }
                ?: return@withLock QzxyBleReconcileResult.Pending("当前没有蓝牙进行中订单")
            if (latest.orderNo != active.orderNo || latest.startedAtMillis != active.startedAtMillis ||
                latest.device.macPlain != active.device.macPlain
            ) {
                return@withLock QzxyBleReconcileResult.Pending("订单已发生变化，请以当前页面显示的状态为准")
            }
            if (latest.blePending == QzxyBlePending.NONE) {
                return@withLock QzxyBleReconcileResult.Pending("当前订单结果已明确，无需刷新水表状态")
            }
            val device = latest.device
            val connectMac = latest.bleConnectMac.ifBlank { device.bleConnectMac }
            onProgress("正在连接蓝牙水表…")
            val conn = bleController.connect(connectMac)
            try {
                ensureCurrent(req)
                when (conn) {
                    BleConnectOutcome.Ready -> Unit
                    BleConnectOutcome.NoWaterService ->
                        throw AppError.Network("该设备未提供蓝牙水控服务，待确认状态已保留；请在联网模式刷新并核对账单")
                    is BleConnectOutcome.Failed ->
                        throw AppError.Network("无法连接蓝牙水表（${conn.reason}），待确认状态已保留；请靠近水表保持蓝牙开启后重试")
                }
                onProgress("正在读取水表状态…")
                val st = queryBleStateWithRetry(req)
                    ?: throw AppError.Network("未收到水表状态应答，待确认状态已保留；请靠近水表后重试，切勿重复开水")
                ensureCurrent(req)

                when (val resolution = resolveQzxyBlePendingState(latest.blePending, st.state)) {
                    QzxyBlePendingResolution.RUNNING_CONFIRMED -> {
                        val confirmed = latest.copy(
                            device = device,
                            bleProtocolType = st.protocolType,
                            bleRandomNumber = st.randomNumber.lowercase(),
                            bleConnectMac = connectMac,
                            blePending = QzxyBlePending.NONE,
                        )
                        persistActiveOrder(req, confirmed)
                        val msg = when (latest.blePending) {
                            QzxyBlePending.STOP_UNCONFIRMED ->
                                "水表仍在出水：上次关阀未生效，已保留进行中订单，请再次停止用水并结算"
                            QzxyBlePending.START_AND_STOP_UNCONFIRMED ->
                                "已确认水表正在出水：开阀已生效、上次关阀未生效，已转为正常进行中订单，请再次停止用水并结算"
                            else ->
                                "已确认水表正在出水（开阀已生效），已转为正常进行中订单，可停止用水并结算"
                        }
                        QzxyBleReconcileResult.Running(confirmed, msg)
                    }
                    QzxyBlePendingResolution.SETTLE_REQUIRED -> {
                        onProgress("检测到待结算记录，正在采集账单…")
                        val settle = settleBleRecord(req, device, st, onProgress)
                        ensureCurrent(req)
                        if (!settle.recordCleared) {
                            throw AppError.Business("账单已上传，但水表本地记录清理未确认；已保留待确认订单，请靠近水表重试并核对账单，切勿重复结算")
                        }
                        val existing = getActiveOrder(req)
                        if (shouldClearQzxyBleActiveOrder(settle.recordCleared, existing?.device?.macPlain == device.macPlain)) {
                            persistActiveOrder(req, null)
                        }
                        QzxyBleReconcileResult.Settled(
                            costYuan = settle.costYuan,
                            message = settle.costYuan?.let { "已确认水表结算完成，本次消费 ¥${"%.2f".format(it)}" }
                                ?: "已确认水表结算完成，消费金额将在账单中同步",
                        )
                    }
                    QzxyBlePendingResolution.NOT_STARTED_VOID -> {
                        onProgress("水表处于空闲，正在作废未生效订单…")
                        val reported = voidBleOrderOrThrow(req, device.projectId, latest.bleConsumeDate)
                        ensureCurrent(req)
                        persistActiveOrder(req, null)
                        QzxyBleReconcileResult.NotStarted(
                            voided = reported,
                            message = if (reported) {
                                "已确认上次开阀未启动，未生效订单已作废并清除待确认状态"
                            } else {
                                "已确认上次开阀未启动并清除本机待确认状态；缺少作废凭证，未向服务端上报作废，请核对账单"
                            },
                        )
                    }
                    QzxyBlePendingResolution.STOPPED_NO_RECORD -> {
                        persistActiveOrder(req, null)
                        QzxyBleReconcileResult.Settled(null, "已确认水表已停止且无消费记录，已清除进行中状态")
                    }
                    QzxyBlePendingResolution.UNRESOLVED,
                    QzxyBlePendingResolution.NOT_PENDING,
                    -> QzxyBleReconcileResult.Pending(
                        "水表当前状态（${st.state}）仍无法确认上次操作结果，待确认状态已保留；请靠近水表稍后刷新，切勿重复开水",
                    )
                }
            } finally {
                bleController.disconnect()
            }
        }
    }

    private suspend fun closeAndSettleBleDevice(
        device: QzxyDevice,
        connectMac: String,
        consumeDateForFail: String,
        pending: QzxyBlePending,
        onProgress: (String) -> Unit,
    ): BleSettleOutcome {
        val req = beginAccountRequest()
        val s = req.session
        ensureCurrent(req)
        onProgress("正在连接蓝牙水表…")
        val conn = bleController.ensureConnected(connectMac)
        ensureCurrent(req)
        if (conn !is BleConnectOutcome.Ready) {
            throw AppError.Network("请靠近蓝牙水表保持蓝牙开启再点击结束结算")
        }
        try {
            // ⓪ 先查 0x23 现状：若水表已在待结算(3/6)直接采集结算；若已空闲(0)按开阀确认情况作废或清单，不盲发 0x22。
            ensureCurrent(req)
            onProgress("正在读取水表状态…")
            val preState = queryBleStateWithRetry(req)
            ensureCurrent(req)
            if (preState != null) {
                when (preState.state) {
                    BLE_STATE_PENDING_SETTLE, BLE_STATE_PENDING_SETTLE_ALT -> {
                        val settle = settleBleRecord(req, device, preState, onProgress)
                        ensureCurrent(req)
                        if (!settle.recordCleared) {
                            throw AppError.Business("账单已上传，但水表本地记录清理未确认；已保留活跃订单，请靠近水表重试并核对账单，切勿重复结算")
                        }
                        val existing = getActiveOrder(req)
                        if (shouldClearQzxyBleActiveOrder(settle.recordCleared, existing?.device?.macPlain == device.macPlain)) {
                            persistActiveOrder(req, null)
                        }
                        return settle
                    }
                    0 -> {
                        if (resolveQzxyBlePendingState(pending, 0) == QzxyBlePendingResolution.NOT_STARTED_VOID) {
                            onProgress("确认水表未启动，正在作废未生效订单…")
                            voidBleOrderOrThrow(req, device.projectId, consumeDateForFail)
                            ensureCurrent(req)
                        }
                        val existing = getActiveOrder(req)
                        if (shouldClearQzxyBleActiveOrder(true, existing?.device?.macPlain == device.macPlain)) {
                            persistActiveOrder(req, null)
                        }
                        return BleSettleOutcome(costYuan = null, recordCleared = true)
                    }
                }
            }

            // ① 发 0x22 关阀
            ensureCurrent(req)
            onProgress("正在关闭阀门…")
            val closeAck = try {
                bleController.closeValve()
            } catch (e: CancellationException) {
                // 关阀包可能已发出而结果未知：取消时也要把“可能仍在出水”的待确认标记落盘。
                withContext(NonCancellable) {
                    runCatching { markBlePendingAfterUnknownStop(req, device, connectMac) }
                }
                throw e
            }
            ensureCurrent(req)
            val closePlan = planQzxyBleCloseAck(pending, closeAck)
            if (!closePlan.confirmedClosed) {
                // 0x22 被拒绝或 ACK 未知：绝不调用 bleFail 作废（可能已出水或待结算），重查 0x23 或标为待确认。
                val afterReject = if (closeAck == QzxyBleAckOutcome.REJECTED) {
                    runCatching { queryBleStateWithRetry(req) }.getOrNull()
                } else {
                    null
                }
                ensureCurrent(req)
                if (afterReject != null && (afterReject.state == BLE_STATE_PENDING_SETTLE || afterReject.state == BLE_STATE_PENDING_SETTLE_ALT)) {
                    val settle = settleBleRecord(req, device, afterReject, onProgress)
                    ensureCurrent(req)
                    if (!settle.recordCleared) {
                        throw AppError.Business("账单已上传，但水表本地记录清理未确认；已保留活跃订单，请靠近水表重试并核对账单，切勿重复结算")
                    }
                    val existing = getActiveOrder(req)
                    if (shouldClearQzxyBleActiveOrder(settle.recordCleared, existing?.device?.macPlain == device.macPlain)) {
                        persistActiveOrder(req, null)
                    }
                    return settle
                }
                markBlePendingAfterUnknownStop(req, device, connectMac)
                throw AppError.Network(
                    if (closeAck == QzxyBleAckOutcome.REJECTED) {
                        "水表未受理关阀指令，已保留当前订单为待确认；请靠近水表刷新状态或重试，切勿重复开水"
                    } else {
                        "关阀结果待确认：未收到水表明确应答，水表可能仍在出水。已保留当前订单为待确认，请靠近水表刷新状态或重新停止，切勿重复开水"
                    },
                )
            }
            ensureCurrent(req)

            // ② 必须断开重连后再查状态并采集（同连接立刻采集会被服务端判 226 加密校验失败）
            onProgress("已关阀，正在重连读取消费数据…")
            val reconnected = reconnectBleWithRetry(req, connectMac)
            ensureCurrent(req)
            if (!reconnected) {
                markBlePendingAfterUnknownStop(req, device, connectMac)
                throw AppError.Network("水表已关阀，但重连读取消费数据失败；已标为待确认，请靠近水表点击「刷新状态」或重试结算")
            }

            var st = queryBleStateWithRetry(req)
            ensureCurrent(req)
            if (st != null && st.state == 1) {
                for (poll in 1..4) {
                    delay(600L)
                    ensureCurrent(req)
                    val again = bleController.queryState(timeoutMs = 4_000L) ?: continue
                    ensureCurrent(req)
                    st = again
                    if (again.state != 1) break
                }
            }
            if (st == null) {
                markBlePendingAfterUnknownStop(req, device, connectMac)
                throw AppError.Network("水表已关阀，但未收到状态应答；已标为待确认，请靠近水表点击「刷新状态」重试")
            }
            when (st.state) {
                0 -> {
                    // 可信空闲态：若开阀从未确认，必须先作废未生效订单再清卡；已确认开阀的只清卡。
                    if (resolveQzxyBlePendingState(pending, st.state) == QzxyBlePendingResolution.NOT_STARTED_VOID) {
                        onProgress("确认水表未启动，正在作废未生效订单…")
                        voidBleOrderOrThrow(req, device.projectId, consumeDateForFail)
                        ensureCurrent(req)
                    }
                    val existing = getActiveOrder(req)
                    if (shouldClearQzxyBleActiveOrder(true, existing?.device?.macPlain == device.macPlain)) {
                        persistActiveOrder(req, null)
                    }
                    return BleSettleOutcome(costYuan = null, recordCleared = true)
                }
                BLE_STATE_RUNNING -> {
                    // 关阀 ACK 已确认或原本待确认，但重连后仍报告正在出水：不能帮用户结束出水或结算。
                    markBlePendingAfterUnknownStop(req, device, connectMac)
                    throw AppError.Network(
                        "水表仍报告正在出水，关阀结果待确认；已保留当前订单，请靠近水表刷新状态或重新停止，切勿重复开水",
                    )
                }
                BLE_STATE_PENDING_SETTLE, BLE_STATE_PENDING_SETTLE_ALT -> Unit
                else -> {
                    // 未定义的设备状态码不是可信的“已停/待结算”：保守进入待确认。
                    markBlePendingAfterUnknownStop(req, device, connectMac)
                    throw AppError.Network(
                        "水表返回未知状态码 ${st.state}，关阀与消费记录待确认；已保留当前订单，请靠近水表稍后刷新，切勿重复开水",
                    )
                }
            }

            // ③ 采集 0x85 → 上传结算（ios/6.5.34） → AES 解密 clData 写回 0x86 并确认空闲
            // 上传发出后结果可能已被服务端受理；此时无论超时、拒收还是清表未确认，都不能再自动上报 fail 作废账单。
            val settle = settleBleRecord(req, device, st, onProgress)
            ensureCurrent(req)
            if (!settle.recordCleared) {
                throw AppError.Business("账单已上传，但水表本地记录清理未确认；已保留活跃订单，请靠近水表重试并核对账单，切勿重复关阀或结算")
            }
            val existing = getActiveOrder(req)
            if (shouldClearQzxyBleActiveOrder(settle.recordCleared, existing?.device?.macPlain == device.macPlain)) {
                persistActiveOrder(req, null)
            }
            return settle
        } finally {
            bleController.disconnect()
        }
    }

    private suspend fun settleBleRecord(
        req: AccountRequest,
        device: QzxyDevice,
        st: QzxyBleQueryState,
        onProgress: (String) -> Unit,
    ): BleSettleOutcome {
        val s = req.session
        ensureCurrent(req)
        onProgress("正在采集水表消费数据…")
        val collected = bleController.collectConsumeData()
            ?: throw AppError.Network("未能从蓝牙水表采集到消费数据，请靠近重试")
        ensureCurrent(req)
        if (collected.size < BLE_CONSUMPTION_MIN_BYTES || (collected[0].toInt() and 0xFF) != BLE_ACK_OK) {
            throw AppError.Network("设备返回的消费数据无效（${collected.size}B），请靠近水表重试")
        }

        ensureCurrent(req)
        onProgress("正在上传消费账单…")
        // 签名与表单均使用小写 HEX（防止 170 签名错误）
        val xfDataLower = QzxyBleFrame.toHex(collected).lowercase()
        val randomLower = st.randomNumber.lowercase()
        val sig = QzxyCrypto.signBleUpload(s.loginCode, s.telephone, xfDataLower)
            ?: throw AppError.Business("蓝牙结算签名失败，请重新登录")
        val upObj = postAuthed(
            path = "/order/upload/bluetooth/data",
            session = s,
            extraFields = buildBleUploadFields(
                protocolType = st.protocolType,
                randomNumberLower = randomLower,
                xfDataLower = xfDataLower,
                signature = sig,
            ),
            targetProjectId = device.projectId,
            bleCompat = true,
        )
        ensureCurrent(req)
        val decision = classifyQzxyBleUpload(upObj)
        when (decision.status) {
            QzxyBleUploadStatus.ACCEPTED -> Unit
            QzxyBleUploadStatus.SIGNATURE_REJECTED,
            QzxyBleUploadStatus.REJECTED,
            -> throw AppError.Business(decision.message)
            QzxyBleUploadStatus.UNCERTAIN -> throw AppError.Network(decision.message)
        }

        // 服务端已记账：解密 clData 并执行 0x86 写回清掉水表离线记录，避免卡在 state=3
        val d = upObj["data"] as? JsonObject
        val writeBackHex = d?.str("clData")?.let { QzxyCrypto.decryptBleWriteBackHex(it) }
            ?: d?.str("writeBackData")
            ?: d?.str("downData")
        val backBytes = writeBackHex?.let { QzxyBleFrame.fromHex(it) }?.takeIf { it.isNotEmpty() }

        onProgress("正在清理水表本地记录…")
        val recordCleared = confirmBleCleanup(req, backBytes)
        ensureCurrent(req)
        val rawMoney = d?.dbl("upMoney") ?: d?.dbl("consumeMoney")
        return BleSettleOutcome(
            costYuan = rawMoney?.let { it / 1000.0 },
            recordCleared = recordCleared,
        )
    }

    private suspend fun confirmBleCleanup(req: AccountRequest, backBytes: ByteArray?): Boolean {
        if (backBytes == null || backBytes.isEmpty()) return false
        repeat(2) { attempt ->
            ensureCurrent(req)
            val accepted = runCatching { bleController.writeBack(backBytes) }.getOrDefault(false)
            ensureCurrent(req)
            if (accepted) {
                val state = runCatching { bleController.queryState(timeoutMs = 4_000L)?.state }.getOrNull()
                ensureCurrent(req)
                if (isQzxyBleRecordCleared(accepted, state)) return true
            }
            if (attempt == 0) delay(400L)
        }
        return false
    }

    private suspend fun queryBleStateWithRetry(req: AccountRequest): QzxyBleQueryState? {
        for (attempt in 1..3) {
            ensureCurrent(req)
            val st = bleController.queryState(timeoutMs = 4_000L)
            ensureCurrent(req)
            if (st != null) return st
            if (attempt < 3) delay(600L)
        }
        return null
    }

    private suspend fun reconnectBleWithRetry(req: AccountRequest, connectMac: String): Boolean {
        ensureCurrent(req)
        bleController.disconnect()
        delay(600L)
        for (attempt in 1..3) {
            ensureCurrent(req)
            val outcome = runCatching { bleController.connect(connectMac) }.getOrNull()
            ensureCurrent(req)
            if (outcome is BleConnectOutcome.Ready) return true
            if (attempt < 3) delay(500L)
        }
        return false
    }

    /**
     * 把当前账号同表蓝牙订单标成“关阀结果待确认”（若原本是开阀未确认则升级为开/关阀都未确认）。
     * 只在调用方已确认账号/订单仍有效时调用；不发送任何作废上报，也不清卡。
     */
    private suspend fun markBlePendingAfterUnknownStop(req: AccountRequest, device: QzxyDevice, connectMac: String) {
        val existing = getActiveOrder(req) ?: return
        if (!existing.viaBle || existing.device.macPlain != device.macPlain) return
        val next = planQzxyBleCloseAck(existing.blePending, QzxyBleAckOutcome.UNKNOWN).pendingWhileOpenUnresolved
        persistActiveOrder(
            req,
            existing.copy(
                blePending = next,
                bleConnectMac = existing.bleConnectMac.ifBlank { connectMac },
            ),
        )
    }

    /**
     * 仅在设备已被可信状态确认“开阀未启动（state=0）”后调用：上报作废未生效订单。
     * 返回 false 表示缺少 consumeDate 凭证（无法上报）；签名失败或网络失败抛 Network 并保留待确认状态由用户重试。
     */
    private suspend fun voidBleOrderOrThrow(req: AccountRequest, projectId: String, consumeDate: String): Boolean {
        val date = consumeDate.trim()
        if (date.isEmpty()) return false
        ensureCurrent(req)
        val posted = try {
            reportBleFail(req.session, projectId, date)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            ensureCurrent(req)
            throw AppError.Network("已确认水表未启动，但未生效订单作废上报失败（${t.message ?: "网络异常"}）；待确认状态已保留，请稍后刷新重试")
        }
        ensureCurrent(req)
        if (!posted) {
            throw AppError.Network("已确认水表未启动，但作废上报签名失败；待确认状态已保留，请重新登录后再刷新重试")
        }
        return true
    }

    private fun reportBleFail(s: QzxySession, projectId: String, consumeDate: String): Boolean {
        val sig = QzxyCrypto.signBleFail(s.loginCode, s.telephone, consumeDate) ?: return false
        val res = postAuthed(
            path = "/order/upload/bluetooth/fail",
            session = s,
            extraFields = buildBleFailFields(consumeDate = consumeDate, signature = sig),
            targetProjectId = projectId,
            bleCompat = true,
        )
        // 必须校验服务端响应：只有明确 success=true（或已知幂等已作废码 206/209）才允许清掉本地 consumeDate。
        val success = res.bool("success") == true
        val errCode = res.int("errorCode")
        if (success && (errCode == null || errCode in setOf(0, 206, 209))) {
            return true
        }
        ensureSuccess(res, "作废未生效蓝牙订单失败")
        return true
    }

    private fun getAuthed(
        path: String,
        session: QzxySession,
        targetProjectId: String? = null,
        extraQuery: Map<String, String> = emptyMap(),
    ): JsonObject {
        val fields = session.authFields(targetProjectId)
        val urlBuilder = "${apiBaseUrl()}$path".toHttpUrl().newBuilder()
        fields.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
        extraQuery.forEach { (k, v) -> urlBuilder.setQueryParameter(k, v) }
        val pid = fields["projectId"].orEmpty()
        val req = Request.Builder()
            .url(urlBuilder.build())
            .applyProjectHeaders(pid)
            .get()
            .build()
        return executeJson(req, "请求趣智服务失败")
    }

    private fun postAuthed(
        path: String,
        session: QzxySession,
        extraFields: Map<String, String> = emptyMap(),
        targetProjectId: String? = null,
        bleCompat: Boolean = false,
    ): JsonObject {
        val fields = if (bleCompat) {
            session.bleCompatAuthFields(targetProjectId)
        } else {
            session.authFields(targetProjectId)
        }
        val form = FormBody.Builder()
        extraFields.forEach { (k, v) -> form.add(k, v) }
        fields.forEach { (k, v) -> if (k !in extraFields) form.add(k, v) }
        val pid = fields["projectId"].orEmpty()
        val req = Request.Builder()
            .url("${apiBaseUrl()}$path")
            .applyProjectHeaders(pid)
            .post(form.build())
            .build()
        return executeJson(req, "请求趣智服务失败")
    }

    private fun Request.Builder.applyProjectHeaders(projectId: String): Request.Builder {
        if (projectId.isNotBlank() && projectId != "0") {
            header("Config-Project", projectId)
            header(
                "Config-Keys",
                "module_list,advertise_type,question_list,service_phone_list,banner_list_app,activity_list_app,aliCard_popup_config",
            )
        }
        return this
    }

    private fun executeJson(req: Request, errPrefix: String): JsonObject {
        val raw = try {
            http.newCall(req).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (r.code == 401 || r.code == 403) {
                    throw AppError.ReLoginRequired("趣智登录状态已失效，请重新登录")
                }
                if (!r.isSuccessful) throw AppError.Server(r.code, "$errPrefix（HTTP ${r.code}）")
                text
            }
        } catch (e: IOException) {
            throw AppError.Network("$errPrefix：${TransportFailure.userReason(e)}", e)
        }
        return runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: throw AppError.Parse("$errPrefix：响应非 JSON 格式")
    }

    private fun ensureSuccess(obj: JsonObject, fallbackMsg: String) {
        if (obj.bool("success") == true) return
        val msg = obj.str("errorMessage") ?: obj.str("msg") ?: fallbackMsg
        if (SESSION_EXPIRED_HINTS.any { msg.contains(it, ignoreCase = true) }) {
            throw AppError.ReLoginRequired("趣智会话已过期（$msg），请重新登录")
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

    companion object {
        private const val BASE_URL = "https://v3-api.china-qzxy.cn"
        private const val SEC_SESSION = "qzxy_session_json"
        private const val KEY_DEVICES = "qzxy_saved_devices_v1"
        private const val KEY_WALLET = "qzxy_wallet_v1"
        private const val KEY_ACTIVE_ORDER = "qzxy_active_order_v1"
        private const val BLE_STATE_RUNNING = 1
        private const val BLE_STATE_PENDING_SETTLE = 3
        private const val BLE_STATE_PENDING_SETTLE_ALT = 6
        private const val BLE_CONSUMPTION_MIN_BYTES = 42
        private const val BLE_ACK_OK = 0x80
        private val SESSION_EXPIRED_HINTS = listOf("未登录", "登录失效", "登录过期", "登录状态", "token", "认证失败", "身份认证", "请重新登录")
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        internal fun buildBleRateOrderFields(
            device: QzxyDevice,
            macType: String,
            protocolType: String,
            randomNumberLower: String,
            signature: String,
        ): Map<String, String> = mapOf(
            "deviceId" to device.deviceId,
            "macAddress" to device.macPlain,
            "macType" to macType,
            "bigTypeId" to device.bigTypeId.toString(),
            "smallTypeId" to device.smallTypeId.toString(),
            "protocolType" to protocolType,
            "randomNumber" to randomNumberLower.lowercase(),
            "xfModel" to "0",
            "signature" to signature,
        )

        internal fun buildBleUploadFields(
            protocolType: String,
            randomNumberLower: String,
            xfDataLower: String,
            signature: String,
        ): Map<String, String> = mapOf(
            "protocolType" to protocolType,
            "randomNumber" to randomNumberLower.lowercase(),
            "xfData" to xfDataLower.lowercase(),
            "signature" to signature,
        )

        internal fun buildBleFailFields(
            consumeDate: String,
            signature: String,
        ): Map<String, String> = mapOf(
            "consumeDate" to consumeDate,
            "signature" to signature,
        )

        internal fun parseUseCode(obj: JsonObject): QzxyUseCode? {
            if (obj.bool("success") != true) return null
            val d = obj["data"] as? JsonObject ?: return null
            return QzxyUseCode(
                useCode = d.str("useCode").orEmpty(),
                enabled = (d.int("useCodeStatus") ?: 0) == 1,
                startTime = d.str("useCodeStartTime").orEmpty(),
                canResetToday = (d.int("resetAvailability") ?: 0) == 1,
                resetReason = d.str("resetAvailabilityWarMark").orEmpty(),
            )
        }

        internal fun parseBills(obj: JsonObject): List<QzxyBillItem> {
            val arr = obj["data"] as? JsonArray ?: return emptyList()
            return arr.mapNotNull { el ->
                val wrapper = el as? JsonObject ?: return@mapNotNull null
                val dto = (wrapper["consumeBillDTO"] as? JsonObject) ?: wrapper
                val date = dto.str("consumeDate").orEmpty()
                val money = dto.str("consumeMoney").orEmpty()
                val desc = dto.str("description").orEmpty()
                if (date.isBlank() && desc.isBlank()) return@mapNotNull null
                QzxyBillItem(
                    orderId = dto.str("orderId").orEmpty(),
                    consumeDate = date,
                    consumeMoneyYuan = money.ifBlank { "0.00" },
                    description = desc.ifBlank { "趣智校园消费" },
                )
            }
        }

        internal fun parseWalletBalance(obj: JsonObject): Double? {
            val dataEl = obj["data"] ?: throw AppError.Parse("钱包余额响应缺少 data")
            return when (dataEl) {
                is JsonNull -> null
                is JsonObject -> {
                    if (!dataEl.containsKey("money") && !dataEl.containsKey("accountRealMoney")) {
                        throw AppError.Parse("钱包余额响应缺少金额字段")
                    }
                    dataEl.strictDouble("money") ?: dataEl.strictDouble("accountRealMoney")
                }
                else -> throw AppError.Parse("钱包余额响应 data 格式异常")
            }
        }

        internal fun parseCampusCardState(obj: JsonObject): Pair<Boolean, Double?> {
            val dataEl = obj["data"] ?: throw AppError.Parse("校园卡响应缺少 data")
            return when (dataEl) {
                is JsonNull -> false to null
                is JsonObject -> {
                    if (!dataEl.containsKey("signStatus")) {
                        throw AppError.Parse("校园卡响应缺少 signStatus")
                    }
                    // 字段存在且为 null 才是明确的“未签约”；整个字段缺失按解析失败处理，不能清空旧状态。
                    val signed = (dataEl.strictInt("signStatus") ?: 0) == 1
                    val yuan = if (signed) {
                        dataEl.strictDouble("amount") ?: throw AppError.Parse("校园卡余额响应缺少金额字段")
                    } else {
                        null
                    }
                    signed to yuan
                }
                else -> throw AppError.Parse("校园卡响应 data 格式异常")
            }
        }

        /**
         * `errorCode=12` 的“无效支付配置”是学校未接入一卡通免密支付的业务能力缺失。
         * 必须同时匹配未成功、错误码与原始文案，避免吞掉其他业务失败或临时故障。
         */
        internal fun isUnsupportedCampusPayment(obj: JsonObject): Boolean {
            if (obj.bool("success") == true) return false
            if (obj.int("errorCode") != 12) return false
            val message = obj.str("errorMessage") ?: obj.str("msg") ?: obj.str("displayMessage")
            return message == "无效支付配置"
        }

        internal fun parseUseCodeResponse(obj: JsonObject): QzxyUseCode? {
            val dataEl = obj["data"] ?: throw AppError.Parse("使用码响应缺少 data")
            return when (dataEl) {
                is JsonNull -> null
                is JsonObject -> parseUseCode(obj) ?: throw AppError.Parse("使用码响应格式异常")
                else -> throw AppError.Parse("使用码响应 data 格式异常")
            }
        }

        internal fun parseBillsResponse(obj: JsonObject): List<QzxyBillItem> {
            val dataEl = obj["data"] ?: throw AppError.Parse("消费账单响应缺少 data")
            return when (dataEl) {
                is JsonNull -> emptyList()
                is JsonArray -> if (dataEl.isEmpty()) {
                    emptyList()
                } else {
                    parseBills(obj).ifEmpty { throw AppError.Parse("消费账单列表格式异常") }
                }
                else -> throw AppError.Parse("消费账单响应 data 格式异常")
            }
        }

        private fun JsonObject.strictDouble(k: String): Double? {
            val el = this[k] ?: return null
            if (el is JsonNull) return null
            val primitive = el as? JsonPrimitive ?: throw AppError.Parse("字段 $k 格式异常")
            val raw = primitive.contentOrNull?.trim().orEmpty()
            if (raw.isEmpty()) throw AppError.Parse("字段 $k 数值格式异常")
            return raw.toDoubleOrNull() ?: throw AppError.Parse("字段 $k 数值格式异常")
        }

        private fun JsonObject.strictInt(k: String): Int? {
            val el = this[k] ?: return null
            if (el is JsonNull) return null
            val primitive = el as? JsonPrimitive ?: throw AppError.Parse("字段 $k 格式异常")
            val raw = primitive.contentOrNull?.trim().orEmpty()
            if (raw.isEmpty()) throw AppError.Parse("字段 $k 数值格式异常")
            return raw.toIntOrNull() ?: throw AppError.Parse("字段 $k 数值格式异常")
        }

        private fun JsonObject.str(k: String): String? =
            (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

        private fun JsonObject.int(k: String): Int? =
            (this[k] as? JsonPrimitive)?.intOrNull ?: str(k)?.toIntOrNull()

        private fun JsonObject.dbl(k: String): Double? =
            (this[k] as? JsonPrimitive)?.doubleOrNull ?: str(k)?.toDoubleOrNull()

        private fun JsonObject.bool(k: String): Boolean? =
            (this[k] as? JsonPrimitive)?.booleanOrNull
    }
}
