package com.japt.pocket.v2.data.qzxy

import android.content.Context
import com.japt.pocket.v2.core.error.AppError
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

    fun logout() {
        bleController.disconnect()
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
        val plain = QzxyCrypto.normalizeMacPlain(rawMacOrQr)
            ?: throw AppError.Parse("无法识别设备 MAC，请扫设备贴纸或输入 12 位 MAC 地址")
        val colon = QzxyCrypto.normalizeMacColon(plain) ?: plain
        val obj = getAuthed("/device/info/mac", s, extraQuery = mapOf("macAddress" to colon))
        ensureSuccess(obj, "查询设备信息失败")
        val d = obj["data"] as? JsonObject ?: throw AppError.Parse("未查到该 MAC 对应的趣智设备")
        val device = QzxyDevice(
            deviceId = d.str("deviceId").orEmpty(),
            deviceName = d.str("deviceName").orEmpty().ifBlank { "趣智设备 $plain" },
            snCode = d.str("snCode").orEmpty().ifBlank { plain },
            macPlain = plain,
            projectId = d.str("projectId").orEmpty().ifBlank { s.projectId },
            bigTypeId = d.int("bigTypeId") ?: 0,
            smallTypeId = d.int("smallTypeId") ?: 0,
            withholdMoney = d.dbl("withholdMoney") ?: 0.0,
            onlineStatusId = d.int("onlineStatusId") ?: 1,
            isBle = d.bool("isBle") == true || (d.int("isBle") ?: 0) == 1 || (d.int("communicationTypeId") == 1),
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
        repeat(8) { attempt ->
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
                return@repeat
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
            confirmedOrderNo = (using?.get("data") as? JsonObject)?.str("orderNo").orEmpty()
        }
        QzxyActiveOrder(
            device = device,
            orderNo = confirmedOrderNo,
            startedAtMillis = System.currentTimeMillis(),
            viaBle = false,
        )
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
            (using?.get("data") as? JsonObject)?.str("orderNo").orEmpty()
        }
        if (orderNo.isBlank()) throw AppError.Parse("未获取到进行中的订单号，请稍后重试或到账单核对")

        val closeObj = postAuthed(
            path = "/order/tcpDevice/closeOrder",
            session = s,
            extraFields = mapOf("snCode" to active.device.snCode, "orderNo" to orderNo),
            targetProjectId = active.device.projectId,
        )
        val closeCode = closeObj.int("errorCode") ?: 0
        if (closeObj.bool("success") != true && closeCode != 307) {
            throw AppError.Parse(closeObj.str("errorMessage") ?: "关水指令未受理")
        }

        // 轮询 queryUsing 确认空闲（最多 8 次）
        repeat(8) {
            delay(850L)
            val using = runCatching {
                postAuthed(
                    path = "/order/tcpDevice/query/rateOrder/using",
                    session = s,
                    extraFields = mapOf("xfModel" to "0", "snCode" to active.device.snCode),
                    targetProjectId = active.device.projectId,
                )
            }.getOrNull()
            val uOrder = (using?.get("data") as? JsonObject)?.str("orderNo").orEmpty()
            if (uOrder.isBlank() || uOrder != orderNo) return@repeat
        }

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

    /** 蓝牙水表直连开阀：GATT 连接 → 0x23 查状态 → 签名请求下发费率包 → 0x21 写费率开阀。 */
    suspend fun startBleMeter(device: QzxyDevice): QzxyActiveOrder = withContext(Dispatchers.IO) {
        val s = requireSession()
        when (val conn = bleController.connect(device.macPlain)) {
            BleConnectOutcome.Ready -> Unit
            BleConnectOutcome.NoWaterService -> {
                toggleDeviceBleMode(device.macPlain, useBle = false)
                throw AppError.Parse("该设备不是蓝牙水控表，已自动切回云端模式，请重新点击开启")
            }
            is BleConnectOutcome.Failed -> throw AppError.Network(conn.reason)
        }
        val qs = bleController.queryState()
            ?: run {
                bleController.disconnect()
                throw AppError.Network("未收到蓝牙水表状态应答，请靠近设备后重试")
            }
        val sig = QzxyCrypto.signBleRateOrder(
            loginCode = s.loginCode,
            telephone = s.telephone,
            deviceId = device.deviceId,
            xfModel = "0",
            randomNumber = qs.randomNumber,
        ) ?: throw AppError.Parse("蓝牙签名生成失败")

        val rateObj = postAuthed(
            path = "/order/downRate/bluetooth/rateOrder",
            session = s,
            extraFields = mapOf(
                "deviceId" to device.deviceId,
                "macAddress" to device.macPlain,
                "macType" to QzxyCrypto.macType(qs.devType, qs.a1),
                "bigTypeId" to device.bigTypeId.toString(),
                "smallTypeId" to device.smallTypeId.toString(),
                "protocolType" to qs.protocolType,
                "randomNumber" to qs.randomNumber,
                "xfModel" to "0",
                "signature" to sig,
            ),
            targetProjectId = device.projectId,
        )
        ensureSuccess(rateObj, "获取蓝牙费率包失败")
        val d = rateObj["data"] as? JsonObject ?: throw AppError.Parse("蓝牙费率包响应为空")
        val downHex = d.str("downData").orEmpty()
        val consumeDate = d.str("consumeDate").orEmpty()
        val downBytes = QzxyBleFrame.fromHex(downHex) ?: throw AppError.Parse("费率包 HEX 格式无效")

        if (!bleController.writeRate(downBytes)) {
            // 写费率失败，立即向服务端作废订单
            if (consumeDate.isNotBlank()) {
                runCatching { reportBleFail(s, device.projectId, consumeDate) }
            }
            bleController.disconnect()
            throw AppError.Network("蓝牙下发费率开阀未获设备确认，已尝试上报作废")
        }

        QzxyActiveOrder(
            device = device,
            orderNo = consumeDate.ifBlank { "BLE_${System.currentTimeMillis()}" },
            startedAtMillis = System.currentTimeMillis(),
            viaBle = true,
            bleConsumeDate = consumeDate,
            bleProtocolType = qs.protocolType,
            bleRandomNumber = qs.randomNumber,
        )
    }

    /** 蓝牙水表直连关阀并采集消费数据上传结算。 */
    suspend fun stopBleMeter(active: QzxyActiveOrder): Double? = withContext(Dispatchers.IO) {
        val s = requireSession()
        val conn = bleController.connect(active.device.macPlain)
        if (conn !is BleConnectOutcome.Ready) {
            throw AppError.Network("请靠近蓝牙水表保持蓝牙开启再点击结束结算")
        }
        try {
            bleController.closeValve()
            val collected = bleController.collectConsumeData()
                ?: throw AppError.Network("未能从蓝牙水表采集到消费数据，请重试")
            // 签名与表单均使用小写 HEX（防止 170 签名错误）
            val xfDataLower = QzxyBleFrame.toHex(collected).lowercase()
            val sig = QzxyCrypto.signBleUpload(s.loginCode, s.telephone, xfDataLower)
                ?: throw AppError.Parse("蓝牙结算签名失败")
            val upObj = postAuthed(
                path = "/order/upload/bluetooth/data",
                session = s,
                extraFields = mapOf(
                    "protocolType" to active.bleProtocolType,
                    "randomNumber" to active.bleRandomNumber,
                    "xfData" to xfDataLower,
                    "signature" to sig,
                ),
                targetProjectId = active.device.projectId,
            )
            ensureSuccess(upObj, "蓝牙结算上传失败")
            val d = upObj["data"] as? JsonObject
            val writeBackHex = d?.str("writeBackData") ?: d?.str("downData")
            if (!writeBackHex.isNullOrBlank()) {
                QzxyBleFrame.fromHex(writeBackHex)?.let { runCatching { bleController.writeBack(it) } }
            }
            d?.dbl("consumeMoney")?.let { it / 1000.0 }
        } finally {
            bleController.disconnect()
        }
    }

    private fun reportBleFail(s: QzxySession, projectId: String, consumeDate: String) {
        val sig = QzxyCrypto.signBleFail(s.loginCode, s.telephone, consumeDate) ?: return
        postAuthed(
            path = "/order/upload/bluetooth/fail",
            session = s,
            extraFields = mapOf("consumeDate" to consumeDate, "signature" to sig),
            targetProjectId = projectId,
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
    ): JsonObject {
        val fields = session.authFields(targetProjectId)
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
                    throw AppError.Parse("趣智登录状态已失效，请重新登录")
                }
                if (!r.isSuccessful) throw AppError.Server(r.code, "$errPrefix（HTTP ${r.code}）")
                text
            }
        } catch (e: IOException) {
            throw AppError.Network("$errPrefix：${e.message ?: e.javaClass.simpleName}", e)
        }
        return runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: throw AppError.Parse("$errPrefix：响应非 JSON 格式")
    }

    private fun ensureSuccess(obj: JsonObject, fallbackMsg: String) {
        if (obj.bool("success") == true) return
        val msg = obj.str("errorMessage") ?: obj.str("msg") ?: fallbackMsg
        if (SESSION_EXPIRED_HINTS.any { msg.contains(it, ignoreCase = true) }) {
            throw AppError.Parse("趣智会话已过期（$msg），请重新登录")
        }
        throw AppError.Parse(msg)
    }

    private fun requireSession(): QzxySession =
        _session.value.takeIf { it.isLoggedIn } ?: throw AppError.Parse("请先登录趣智校园账号")

    companion object {
        private const val BASE_URL = "https://v3-api.china-qzxy.cn"
        private const val SEC_SESSION = "qzxy_session_json"
        private const val KEY_DEVICES = "qzxy_saved_devices_v1"
        private const val KEY_WALLET = "qzxy_wallet_v1"
        private val SESSION_EXPIRED_HINTS = listOf("登录", "token", "失效", "过期", "认证", "未登录", "请重新")
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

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
