package com.japt.pocket.v2.data.qzxy

import android.content.Context
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.TransportFailure
import com.japt.pocket.v2.core.network.WebHttp
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
) {
    private val _session = MutableStateFlow(loadSession())
    val session: StateFlow<QzxySession> = _session.asStateFlow()

    private val bleController: QzxyBleController by lazy { QzxyBleController(context) }

    fun observeSavedDevices(): Flow<List<QzxyDevice>> =
        cacheStore.observe(KEY_DEVICES, QzxySavedDevices.serializer()).map { it?.value?.devices.orEmpty() }

    fun observeWallet(): Flow<QzxyWalletSnapshot?> =
        cacheStore.observe(KEY_WALLET, QzxyWalletSnapshot.serializer()).map { it?.value }

    fun observeActiveOrder(): Flow<QzxyActiveOrder?> =
        cacheStore.observe(KEY_ACTIVE_ORDER, QzxyActiveOrder.serializer()).map { it?.value }

    private suspend fun getActiveOrder(): QzxyActiveOrder? =
        cacheStore.get(KEY_ACTIVE_ORDER, QzxyActiveOrder.serializer())?.value

    private suspend fun persistActiveOrder(order: QzxyActiveOrder?) {
        if (order == null) {
            cacheStore.clearKey(KEY_ACTIVE_ORDER)
        } else {
            cacheStore.put(KEY_ACTIVE_ORDER, null, order, QzxyActiveOrder.serializer())
        }
    }

    private fun loadSession(): QzxySession {
        val raw = tokenStore.getSecret(SEC_SESSION) ?: return QzxySession()
        return runCatching { json.decodeFromString(QzxySession.serializer(), raw) }.getOrDefault(QzxySession())
    }

    private fun saveSession(s: QzxySession) {
        _session.value = s
        if (s.isLoggedIn) {
            tokenStore.putSecret(SEC_SESSION, json.encodeToString(s))
        } else {
            tokenStore.putSecret(SEC_SESSION, null)
        }
    }

    suspend fun clearLocalActiveOrder() {
        bleController.disconnect()
        persistActiveOrder(null)
    }

    suspend fun logout() {
        bleController.disconnect()
        persistActiveOrder(null)
        saveSession(QzxySession())
    }

    suspend fun sendSmsCode(phone: String, typeId: Int = 3) = withContext(Dispatchers.IO) {
        val clean = phone.trim()
        val secret = QzxyCrypto.smsSecret(clean)
        val url = "$BASE_URL/user/verification/code/get".toHttpUrl().newBuilder()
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
        val clean = phone.trim()
        val body = FormBody.Builder()
            .add("telephone", clean)
            .add("password", QzxyCrypto.encryptPassword(rawPassword))
            .add("phoneSystem", "android")
            .add("type", "0")
            .add("version", "6.5.28")
            .build()
        val req = Request.Builder().url("$BASE_URL/user/login").post(body).build()
        handleLoginResponse(clean, executeJson(req, "趣智登录失败"))
    }

    suspend fun loginWithSms(phone: String, smsCode: String): QzxySession = withContext(Dispatchers.IO) {
        val clean = phone.trim()
        val body = FormBody.Builder()
            .add("telephone", clean)
            .add("smsCode", smsCode.trim())
            .add("type", "5")
            .add("phoneSystem", "android")
            .add("version", "6.5.28")
            .build()
        val req = Request.Builder().url("$BASE_URL/user/registerAndLogin").post(body).build()
        handleLoginResponse(clean, executeJson(req, "短信登录失败"))
    }

    private suspend fun handleLoginResponse(phone: String, root: JsonObject): QzxySession {
        ensureSuccess(root, "趣智登录失败")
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
        saveSession(baseSession)

        // 顺带拉取学校名与多项目账户映射（不阻断登录成功）
        val projects = runCatching { fetchProjectAccounts(baseSession) }.getOrDefault(emptyMap())
        val schoolName = runCatching { fetchSchoolName(baseSession) }.getOrDefault("")
        val enriched = baseSession.copy(
            schoolName = schoolName.ifBlank { baseSession.schoolName },
            projectAccounts = projects + (baseSession.projectId to baseSession.accountId),
        )
        saveSession(enriched)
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
        val s = requireSession()
        val walletObj = runCatching { getAuthed("/account/wallet", s) }.getOrNull()
        val walletData = walletObj?.get("data") as? JsonObject
        val walletYuan = walletData?.dbl("money") ?: walletData?.dbl("accountRealMoney")

        val campusObj = runCatching { getAuthed("/settlement/campus/userInfo", s) }.getOrNull()
        val campusOk = campusObj?.bool("success") == true
        val campusData = if (campusOk) campusObj?.get("data") as? JsonObject else null
        val campusSigned = (campusData?.int("signStatus") ?: 0) == 1
        val campusYuan = if (campusSigned) campusData?.dbl("amount") else null

        val useCode = runCatching { parseUseCode(getAuthed("/account/useCode/new", s)) }.getOrNull()

        val ymNow = YearMonth.now()
        val ymPrev = ymNow.minusMonths(1)
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM")
        val bills = buildList {
            for (ym in listOf(ymNow, ymPrev)) {
                runCatching {
                    val bObj = getAuthed(
                        "/order/query/account/bill/list",
                        s,
                        extraQuery = mapOf("month" to ym.format(fmt), "billRequestType" to "2"),
                    )
                    addAll(parseBills(bObj))
                }
            }
        }.distinctBy { "${it.orderId}_${it.consumeDate}" }

        val snap = QzxyWalletSnapshot(
            walletYuan = walletYuan,
            campusCardYuan = campusYuan,
            campusSigned = campusSigned,
            useCode = useCode,
            bills = bills,
        )
        cacheStore.put(KEY_WALLET, null, snap, QzxyWalletSnapshot.serializer())
        snap
    }

    suspend fun generateCandidateUseCode(): Pair<String, Int> = withContext(Dispatchers.IO) {
        val s = requireSession()
        val obj = postAuthed("/account/useCode/new/generate", s)
        ensureSuccess(obj, "换码失败")
        val d = obj["data"] as? JsonObject ?: throw AppError.Parse("未返回候选使用码")
        val code = d.str("useCode").orEmpty()
        val remain = d.int("remainTimes") ?: 0
        if (code.isBlank()) throw AppError.Parse("候选使用码为空")
        code to remain
    }

    suspend fun commitUseCode(code: String) = withContext(Dispatchers.IO) {
        val s = requireSession()
        val obj = postAuthed("/account/useCode/new/set", s, mapOf("useCode" to code.trim()))
        ensureSuccess(obj, "领取使用码失败")
    }

    suspend fun toggleUseCode(enable: Boolean) = withContext(Dispatchers.IO) {
        val s = requireSession()
        val obj = postAuthed("/account/useCode/new/status/update", s, mapOf("useCodeStatus" to if (enable) "1" else "0"))
        ensureSuccess(obj, "更新使用码开关失败")
    }

    suspend fun lookupAndSaveDevice(rawMacOrQr: String): QzxyDevice = withContext(Dispatchers.IO) {
        val s = requireSession()
        val rawPlain = QzxyCrypto.normalizeMacPlain(rawMacOrQr)
            ?: throw AppError.Business("无法识别设备 MAC，请扫设备贴纸或输入 12 位 MAC 地址")
        val variants = QzxyCrypto.macLookupVariants(rawPlain)
        var matchedData: JsonObject? = null
        var matchedVariant = variants.first()
        var lastResponse: JsonObject? = null
        for (variant in variants) {
            val obj = getAuthed("/device/info/mac", s, extraQuery = mapOf("macAddress" to variant))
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
        upsertSavedDevice(device)
        device
    }

    suspend fun removeSavedDevice(macPlain: String) {
        val existing = cacheStore.get(KEY_DEVICES, QzxySavedDevices.serializer())?.value?.devices.orEmpty()
        val next = existing.filterNot { it.macPlain == macPlain }
        cacheStore.put(KEY_DEVICES, null, QzxySavedDevices(next), QzxySavedDevices.serializer())
    }

    suspend fun toggleDeviceBleMode(macPlain: String, useBle: Boolean) {
        val existing = cacheStore.get(KEY_DEVICES, QzxySavedDevices.serializer())?.value?.devices.orEmpty()
        val next = existing.map { if (it.macPlain == macPlain) it.copy(isBle = useBle) else it }
        cacheStore.put(KEY_DEVICES, null, QzxySavedDevices(next), QzxySavedDevices.serializer())
    }

    private suspend fun upsertSavedDevice(device: QzxyDevice) {
        val existing = cacheStore.get(KEY_DEVICES, QzxySavedDevices.serializer())?.value?.devices.orEmpty()
        val merged = listOf(device) + existing.filterNot { it.macPlain == device.macPlain }
        cacheStore.put(KEY_DEVICES, null, QzxySavedDevices(merged), QzxySavedDevices.serializer())
    }

    suspend fun fetchDryerModes(device: QzxyDevice): List<QzxyDryerMode> = withContext(Dispatchers.IO) {
        val s = requireSession()
        val obj = getAuthed(
            "/device/mode/list",
            s,
            targetProjectId = device.projectId,
            extraQuery = buildMap {
                put("smallTypeId", device.smallTypeId.toString())
                if (device.deviceId.isNotBlank()) put("deviceId", device.deviceId)
            },
        )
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
        val s = requireSession()
        val path = if (modeId != null) "/order/tcpDevice/downRate/modeOrder" else "/order/tcpDevice/downRate/rateOrder"
        val startObj = postAuthed(
            path = path,
            session = s,
            extraFields = mapOf("xfModel" to (modeId ?: 0).toString(), "snCode" to device.snCode),
            targetProjectId = device.projectId,
        )
        ensureSuccess(startObj, "开启设备失败")

        var confirmedOrderNo = ""
        for (attempt in 0 until 8) {
            delay(if (attempt == 0) 600L else 850L)
            val res = runCatching {
                postAuthed(
                    path = "/order/tcpDevice/query/downRateResult",
                    session = s,
                    extraFields = mapOf("snCode" to device.snCode),
                    targetProjectId = device.projectId,
                )
            }.getOrNull()
            val d = res?.get("data") as? JsonObject
            val ono = d?.str("orderNo").orEmpty()
            if (res?.bool("success") == true && ono.isNotBlank()) {
                confirmedOrderNo = ono
                break
            }
        }
        if (confirmedOrderNo.isBlank()) {
            // 兜底查一次 queryUsing
            val using = runCatching {
                postAuthed(
                    path = "/order/tcpDevice/query/rateOrder/using",
                    session = s,
                    extraFields = mapOf("xfModel" to "0", "snCode" to device.snCode),
                    targetProjectId = device.projectId,
                )
            }.getOrNull()
            if (using?.bool("success") == true) {
                confirmedOrderNo = (using["data"] as? JsonObject)?.str("orderNo").orEmpty()
            }
        }
        val order = QzxyActiveOrder(
            device = device,
            orderNo = confirmedOrderNo,
            startedAtMillis = System.currentTimeMillis(),
            viaBle = false,
        )
        persistActiveOrder(order)
        if (confirmedOrderNo.isBlank()) {
            // 保留“启动结果待核对”的本机状态，但不能向界面报开启成功或生成正常计时订单。
            throw AppError.Network("设备启动结果未知，尚未确认订单号，请核对设备状态，切勿重复启动")
        }
        order
    }

    /** 云端关阀 + 轮询复核设备空闲 + 查询消费结算金额（厘转元）。 */
    suspend fun stopCloudDevice(active: QzxyActiveOrder): Double? = withContext(Dispatchers.IO) {
        val s = requireSession()
        val orderNo = active.orderNo.ifBlank {
            val using = runCatching {
                postAuthed(
                    path = "/order/tcpDevice/query/rateOrder/using",
                    session = s,
                    extraFields = mapOf("xfModel" to "0", "snCode" to active.device.snCode),
                    targetProjectId = active.device.projectId,
                )
            }.getOrNull()
            if (using?.bool("success") == true) {
                (using["data"] as? JsonObject)?.str("orderNo").orEmpty()
            } else {
                ""
            }
        }
        if (orderNo.isBlank()) throw AppError.Business("未获取到进行中的订单号，请稍后重试或到账单核对")

        val closeObj = postAuthed(
            path = "/order/tcpDevice/closeOrder",
            session = s,
            extraFields = mapOf("snCode" to active.device.snCode, "orderNo" to orderNo),
            targetProjectId = active.device.projectId,
        )
        val closeCode = closeObj.int("errorCode") ?: 0
        if (closeObj.bool("success") != true && closeCode != 307) {
            throw AppError.Business(closeObj.str("errorMessage") ?: "关水指令未受理")
        }

        // 轮询 queryUsing 确认空闲（最多 8 次）；查询失败或仍在用都不能当作已停止。
        var confirmedIdle = false
        for (attempt in 0 until 8) {
            delay(850L)
            val using = runCatching {
                postAuthed(
                    path = "/order/tcpDevice/query/rateOrder/using",
                    session = s,
                    extraFields = mapOf("xfModel" to "0", "snCode" to active.device.snCode),
                    targetProjectId = active.device.projectId,
                )
            }.getOrNull()
            if (isQzxyCloudDeviceIdle(using, orderNo)) {
                confirmedIdle = true
                break
            }
        }
        if (!confirmedIdle) {
            // 关阀已受理但尚未确认停止：保留 active，提示核对，避免重复关水/丢失计费状态。
            throw AppError.Network("关水指令已受理，但尚未确认设备停止，已保留活跃订单；请核对设备状态后稍后重试，切勿重复关水")
        }

        persistActiveOrder(null)

        // 查询消费结果（⚠️ consumeMoney 单位为厘，1 元 = 1000 厘）
        repeat(4) {
            delay(700L)
            val settle = runCatching {
                postAuthed(
                    path = "/order/consumeOrder/result/query",
                    session = s,
                    extraFields = mapOf("snCode" to active.device.snCode, "orderNo" to orderNo),
                    targetProjectId = active.device.projectId,
                )
            }.getOrNull()
            val d = settle?.get("data") as? JsonObject
            val li = d?.dbl("consumeMoney")
            if (settle?.bool("success") == true && li != null) {
                return@withContext li / 1000.0
            }
        }
        null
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
        val s = requireSession()
        val connectMac = device.bleConnectMac
        onProgress("正在连接蓝牙水表…")
        when (val conn = bleController.connect(connectMac)) {
            BleConnectOutcome.Ready -> Unit
            BleConnectOutcome.NoWaterService -> {
                toggleDeviceBleMode(device.macPlain, useBle = false)
                throw AppError.Business("该设备不是蓝牙水控表，已自动切回联网模式，请重新点击开启")
            }
            is BleConnectOutcome.Failed -> throw AppError.Network(conn.reason)
        }

        var keepConnected = false
        try {
            onProgress("正在读取水表状态…")
            val qs = queryBleStateWithRetry()
                ?: throw AppError.Network("未收到蓝牙水表状态应答，请靠近设备后重试")

            // ① 设备存在遗留未结算记录（state=3 或 state=6）：先自动采集上传并 0x86 写回清表
            if (qs.state == BLE_STATE_PENDING_SETTLE || qs.state == BLE_STATE_PENDING_SETTLE_ALT) {
                onProgress("发现遗留未结算记录，正在自动结清…")
                val settle = settleBleRecord(s, device, qs, onProgress)
                if (!settle.recordCleared) {
                    throw AppError.Business("上一笔遗留账单已上传结算，但设备清理未确认；已保留活跃订单，请靠近水表重试并先核对账单，切勿重复结算")
                }
                val existing = getActiveOrder()
                if (shouldClearQzxyBleActiveOrder(settle.recordCleared, existing?.device?.macPlain == device.macPlain)) {
                    persistActiveOrder(null)
                }
                return@withContext QzxyBleStartResult.Recovered(
                    "已自动结清上一笔遗留账单，请再次点击一键开水",
                )
            }

            // ② 设备非空闲（通常为 state=1 正在出水）：若是本机未关闭的订单直接恢复，否则拦截提示确认
            if (qs.state != 0) {
                val existing = getActiveOrder()
                if (existing != null && existing.viaBle && existing.device.macPlain == device.macPlain) {
                    val resumed = existing.copy(
                        device = device,
                        bleProtocolType = qs.protocolType,
                        bleRandomNumber = qs.randomNumber.lowercase(),
                        bleConnectMac = connectMac,
                    )
                    persistActiveOrder(resumed)
                    keepConnected = true
                    return@withContext QzxyBleStartResult.Started(resumed, resumed = true)
                }
                return@withContext QzxyBleStartResult.Occupied(
                    device = device,
                    stateCode = qs.state,
                    message = "该水表当前正在出水中（状态码 ${qs.state}），可能是上次未正常关水或他人正在使用。",
                )
            }

            // ③ 空闲态（state=0）：向服务端请求蓝牙费率包（走 ios/6.5.34 兼容通道，randomNumber 统一小写）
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
            ensureSuccess(rateObj, "获取蓝牙费率包失败")
            val d = rateObj["data"] as? JsonObject ?: throw AppError.Parse("蓝牙费率包响应为空")
            val downHex = d.str("downData").orEmpty()
            val consumeDate = d.str("consumeDate").orEmpty()
            val serverOrderNo = d.str("orderNo") ?: d.str("liquidOrderNo")
            val downBytes = QzxyBleFrame.fromHex(downHex)?.takeIf { it.isNotEmpty() }
                ?: throw AppError.Parse("费率包 HEX 格式无效")

            // ④ 写 0x21 费率包开阀
            onProgress("正在向水表下发开阀指令…")
            if (!bleController.writeRate(downBytes)) {
                if (consumeDate.isNotBlank()) {
                    runCatching { reportBleFail(s, device.projectId, consumeDate) }
                }
                throw AppError.Network("蓝牙下发费率开阀未获设备确认，已尝试上报作废，请核对水表是否出水")
            }

            val activeOrder = QzxyActiveOrder(
                device = device,
                orderNo = serverOrderNo ?: consumeDate.ifBlank { "BLE_${System.currentTimeMillis()}" },
                startedAtMillis = System.currentTimeMillis(),
                viaBle = true,
                bleConsumeDate = consumeDate,
                bleProtocolType = qs.protocolType,
                bleRandomNumber = randomLower,
                bleConnectMac = connectMac,
            )
            persistActiveOrder(activeOrder)
            keepConnected = true
            QzxyBleStartResult.Started(activeOrder, resumed = false)
        } finally {
            if (!keepConnected) bleController.disconnect()
        }
    }

    /** 蓝牙水表直连关阀 → 断连重连读取最新状态 → 采集上传结算 → AES 解密 clData 写回 0x86 清表。 */
    suspend fun stopBleMeter(
        active: QzxyActiveOrder,
        onProgress: (String) -> Unit = {},
    ): BleSettleOutcome = withContext(Dispatchers.IO) {
        val connectMac = active.bleConnectMac.ifBlank { active.device.bleConnectMac }
        closeAndSettleBleDevice(
            device = active.device,
            connectMac = connectMac,
            consumeDateForFail = active.bleConsumeDate,
            onProgress = onProgress,
        )
    }

    /** 用户在占用二次确认弹窗中主动选择「直接关水结算」。 */
    suspend fun forceStopOccupiedBleMeter(
        device: QzxyDevice,
        onProgress: (String) -> Unit = {},
    ): BleSettleOutcome = withContext(Dispatchers.IO) {
        closeAndSettleBleDevice(
            device = device,
            connectMac = device.bleConnectMac,
            consumeDateForFail = "",
            onProgress = onProgress,
        )
    }

    private suspend fun closeAndSettleBleDevice(
        device: QzxyDevice,
        connectMac: String,
        consumeDateForFail: String,
        onProgress: (String) -> Unit,
    ): BleSettleOutcome {
        val s = requireSession()
        onProgress("正在连接蓝牙水表…")
        val conn = bleController.ensureConnected(connectMac)
        if (conn !is BleConnectOutcome.Ready) {
            throw AppError.Network("请靠近蓝牙水表保持蓝牙开启再点击结束结算")
        }
        try {
            // ① 发 0x22 关阀
            onProgress("正在关闭阀门…")
            if (!bleController.closeValve()) {
                if (consumeDateForFail.isNotBlank()) {
                    runCatching { reportBleFail(s, device.projectId, consumeDateForFail) }
                }
                throw AppError.Network("蓝牙关阀未获水表确认，请靠近水表重试")
            }

            // ② 必须断开重连后再查状态并采集（同连接立刻采集会被服务端判 226 加密校验失败）
            onProgress("已关阀，正在重连读取消费数据…")
            val reconnected = reconnectBleWithRetry(connectMac)
            if (!reconnected) {
                throw AppError.Network("水表已关阀，但重连读取消费数据失败，请靠近水表再点一次停止结算")
            }

            var st = queryBleStateWithRetry()
            if (st != null && st.state == 1) {
                for (poll in 1..4) {
                    delay(600L)
                    val again = bleController.queryState(timeoutMs = 4_000L) ?: continue
                    st = again
                    if (again.state != 1) break
                }
            }
            if (st == null) {
                throw AppError.Network("水表已关阀，但未收到状态应答，请靠近水表重试")
            }
            if (st.state == 0) {
                val existing = getActiveOrder()
                if (shouldClearQzxyBleActiveOrder(true, existing?.device?.macPlain == device.macPlain)) {
                    persistActiveOrder(null)
                }
                return BleSettleOutcome(costYuan = null, recordCleared = true)
            }

            // ③ 采集 0x85 → 上传结算（ios/6.5.34） → AES 解密 clData 写回 0x86 并确认空闲
            // 上传发出后结果可能已被服务端受理；此时无论超时、拒收还是清表未确认，都不能再自动上报 fail 作废账单。
            val settle = settleBleRecord(s, device, st, onProgress)
            if (!settle.recordCleared) {
                throw AppError.Business("账单已上传，但水表本地记录清理未确认；已保留活跃订单，请靠近水表重试并核对账单，切勿重复关阀或结算")
            }
            val existing = getActiveOrder()
            if (shouldClearQzxyBleActiveOrder(settle.recordCleared, existing?.device?.macPlain == device.macPlain)) {
                persistActiveOrder(null)
            }
            return settle
        } finally {
            bleController.disconnect()
        }
    }

    private suspend fun settleBleRecord(
        s: QzxySession,
        device: QzxyDevice,
        st: QzxyBleQueryState,
        onProgress: (String) -> Unit,
    ): BleSettleOutcome {
        onProgress("正在采集水表消费数据…")
        val collected = bleController.collectConsumeData()
            ?: throw AppError.Network("未能从蓝牙水表采集到消费数据，请靠近重试")
        if (collected.size < BLE_CONSUMPTION_MIN_BYTES || (collected[0].toInt() and 0xFF) != BLE_ACK_OK) {
            throw AppError.Network("设备返回的消费数据无效（${collected.size}B），请靠近水表重试")
        }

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
        val recordCleared = confirmBleCleanup(backBytes)
        val rawMoney = d?.dbl("upMoney") ?: d?.dbl("consumeMoney")
        return BleSettleOutcome(
            costYuan = rawMoney?.let { it / 1000.0 },
            recordCleared = recordCleared,
        )
    }

    private suspend fun confirmBleCleanup(backBytes: ByteArray?): Boolean {
        if (backBytes == null || backBytes.isEmpty()) return false
        repeat(2) { attempt ->
            val accepted = runCatching { bleController.writeBack(backBytes) }.getOrDefault(false)
            if (accepted) {
                val state = runCatching { bleController.queryState(timeoutMs = 4_000L)?.state }.getOrNull()
                if (isQzxyBleRecordCleared(accepted, state)) return true
            }
            if (attempt == 0) delay(400L)
        }
        return false
    }

    private suspend fun queryBleStateWithRetry(): QzxyBleQueryState? {
        for (attempt in 1..3) {
            val st = bleController.queryState(timeoutMs = 4_000L)
            if (st != null) return st
            if (attempt < 3) delay(600L)
        }
        return null
    }

    private suspend fun reconnectBleWithRetry(connectMac: String): Boolean {
        bleController.disconnect()
        delay(600L)
        for (attempt in 1..3) {
            val outcome = runCatching { bleController.connect(connectMac) }.getOrNull()
            if (outcome is BleConnectOutcome.Ready) return true
            if (attempt < 3) delay(500L)
        }
        return false
    }

    private fun reportBleFail(s: QzxySession, projectId: String, consumeDate: String) {
        val sig = QzxyCrypto.signBleFail(s.loginCode, s.telephone, consumeDate) ?: return
        postAuthed(
            path = "/order/upload/bluetooth/fail",
            session = s,
            extraFields = buildBleFailFields(consumeDate = consumeDate, signature = sig),
            targetProjectId = projectId,
            bleCompat = true,
        )
    }

    private fun getAuthed(
        path: String,
        session: QzxySession,
        targetProjectId: String? = null,
        extraQuery: Map<String, String> = emptyMap(),
    ): JsonObject {
        val fields = session.authFields(targetProjectId)
        val urlBuilder = "$BASE_URL$path".toHttpUrl().newBuilder()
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
            .url("$BASE_URL$path")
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

    private fun requireSession(): QzxySession =
        _session.value.takeIf { it.isLoggedIn } ?: throw AppError.ReLoginRequired("请先登录趣智校园账号")

    companion object {
        private const val BASE_URL = "https://v3-api.china-qzxy.cn"
        private const val SEC_SESSION = "qzxy_session_json"
        private const val KEY_DEVICES = "qzxy_saved_devices_v1"
        private const val KEY_WALLET = "qzxy_wallet_v1"
        private const val KEY_ACTIVE_ORDER = "qzxy_active_order_v1"
        private const val BLE_STATE_PENDING_SETTLE = 3
        private const val BLE_STATE_PENDING_SETTLE_ALT = 6
        private const val BLE_CONSUMPTION_MIN_BYTES = 42
        private const val BLE_ACK_OK = 0x80
        private const val BLE_ERR_SIGNATURE_REJECTED = 170
        private val BLE_UPLOAD_OK_CODES = setOf(0, 206, 209)
        private val SESSION_EXPIRED_HINTS = listOf("登录", "token", "失效", "过期", "认证", "未登录", "请重新")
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
