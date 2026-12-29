package com.japt.pocket.v2.data.campuscode

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.crypto.WanxiaoCrypto
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.TransportFailure
import com.japt.pocket.v2.core.network.WebHttp
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.wanxiao.WanxiaoCardRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 吉职码纯原生仓库（完美校园虚拟卡 `ecardh5.17wanxiao.com` `HB_2DCode`）：
 * - 复用 `WanxiaoCardRepository` 的完美校园登录态（支持密码自动续期），通过
 *   `hub.17wanxiao.com/bsacs/light.action?flag=wanxiao_ecardh5&ecardFunc=HB_2DCode&token=...`
 *   -> `/bsacs/redirect.action` 建立独立隔离的 `ECARD_H5_SESSION` 会话；
 * - 全流程纯 JSON 调用 `/ecardh5/bootcallback`（`userInfo` / `onlyOutid` / `VCARD_SECURITY_VALIDATE` /
 *   `vcard_pay_deviceid` / `vcard_activate_status` / `vcard_activate_type` / `vcard_activate_nopass` /
 *   `VCARD_ACTIVATE_ENCRYPT` / `vcard_pay_code`），零 WebView；
 * - 动态码绝不缓存落盘复用，仅按账号隔离持久化 `deviceid`（退出/换号立即失效）。
 */
@Singleton
class CampusCodeRepository @Inject constructor(
    @WebHttp private val baseHttp: OkHttpClient,
    private val wanxiaoCardRepository: WanxiaoCardRepository,
    private val tokenStore: TokenStore,
    private val authSession: AuthSessionController,
) {
    private class DomainCookieJar : CookieJar {
        private val lock = Any()
        private val cookies = LinkedHashMap<String, Cookie>()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            if (cookies.isEmpty()) return
            val now = System.currentTimeMillis()
            synchronized(lock) {
                cookies.forEach { cookie ->
                    val key = "${cookie.domain}|${cookie.path}|${cookie.name}"
                    if (cookie.expiresAt <= now) {
                        this.cookies.remove(key)
                    } else {
                        this.cookies[key] = cookie
                    }
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            return synchronized(lock) {
                val it = cookies.entries.iterator()
                val matched = mutableListOf<Cookie>()
                while (it.hasNext()) {
                    val cookie = it.next().value
                    if (cookie.expiresAt <= now) {
                        it.remove()
                    } else if (cookie.matches(url)) {
                        matched += cookie
                    }
                }
                matched
            }
        }

        fun clear() = synchronized(lock) { cookies.clear() }
    }

    private val cookieJar = DomainCookieJar()
    private val ecardHttp: OkHttpClient = baseHttp.newBuilder()
        .cookieJar(cookieJar)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val sessionMutex = Mutex()
    private val sessionGeneration = AtomicLong(0L)
    private val inFlightCalls: MutableSet<Call> = ConcurrentHashMap.newKeySet()

    @Volatile private var sessionReady = false
    @Volatile private var boundAccountTag: String? = null
    @Volatile private var boundCasEpoch: Long = Long.MIN_VALUE
    @Volatile private var cachedUserInfo: CampusCodeUserInfo? = null
    @Volatile private var activeDeviceId: String? = null

    fun resetSession() {
        sessionGeneration.incrementAndGet()
        val calls = inFlightCalls.toList()
        inFlightCalls.clear()
        calls.forEach { runCatching { it.cancel() } }
        runCatching { cookieJar.clear() }
        sessionReady = false
        boundAccountTag = null
        boundCasEpoch = Long.MIN_VALUE
        cachedUserInfo = null
        activeDeviceId = null
    }

    private fun ensureGeneration(gen: Long, expectedTag: String?, expectedCasEpoch: Long) {
        if (sessionGeneration.get() != gen ||
            authSession.currentCasAccountEpoch() != expectedCasEpoch ||
            wanxiaoCardRepository.currentAccountTag() != expectedTag
        ) {
            throw CancellationException("吉职码账号会话已重置或切换，已忽略旧结果")
        }
    }

    /**
     * 首页/工具页后台静默预热 ecardh5 会话（仅建立 Cookie 与 userInfo，不提前拉取动态码），
     * 让用户点进「吉职码」时只需 1 次 `vcard_pay_code` 请求即可出码。
     */
    suspend fun prewarmSessionIfConnected() = withContext(Dispatchers.IO) {
        if (!wanxiaoCardRepository.hasLoginSession()) return@withContext
        runCatching {
            sessionMutex.withLock {
                reconcileAccountBoundary()
                if (sessionReady && cachedUserInfo != null) return@withLock
                bootstrapEcardSessionLocked(allowTokenRenew = false)
            }
        }
    }

    /**
     * 完整加载或重建吉职码会话并获取最新动态码。
     * 若学校要求预留手机号短信核验或 6 位校园卡消费密码激活，返回对应状态由 UI 原生承接。
     */
    suspend fun loadOrRefreshCode(forceSessionBootstrap: Boolean = false): CampusCodeStep =
        withContext(Dispatchers.IO) {
            sessionMutex.withLock {
                reconcileAccountBoundary()
                if (forceSessionBootstrap || !sessionReady || cachedUserInfo == null) {
                    bootstrapEcardSessionLocked(allowTokenRenew = true)
                }
                resolveCodeAfterBootstrapLocked(allowRetryBootstrap = true)
            }
        }

    /** 定时器或轻点二维码触发的轻量刷新：会话已暖时仅发 1 次 `vcard_pay_code`。 */
    suspend fun refreshPayCodeOnly(): CampusCodeStep = withContext(Dispatchers.IO) {
        sessionMutex.withLock {
            reconcileAccountBoundary()
            val userInfo = cachedUserInfo
            val deviceId = activeDeviceId
            if (!sessionReady || userInfo == null || deviceId.isNullOrBlank()) {
                bootstrapEcardSessionLocked(allowTokenRenew = true)
                return@withContext resolveCodeAfterBootstrapLocked(allowRetryBootstrap = true)
            }
            val env = postBootCallback("vcard_pay_code", mapOf("deviceid" to deviceId))
            if (env.sessionExpired) {
                bootstrapEcardSessionLocked(allowTokenRenew = true)
                return@withContext resolveCodeAfterBootstrapLocked(allowRetryBootstrap = false)
            }
            if (!env.ok) {
                // 设备激活态可能在别处变更，回退完整检查一次。
                return@withContext resolveCodeAfterBootstrapLocked(allowRetryBootstrap = true)
            }
            val payload = CampusCodeProtocol.parsePayCode(
                env = env,
                nowMillis = System.currentTimeMillis(),
                userInfo = userInfo,
                deviceId = deviceId,
            ) ?: throw AppError.Parse("未从吉职码接口解析到有效二维码内容")
            CampusCodeStep.Ready(payload)
        }
    }

    /** 发送一卡通预留手机号安全核验短信（`SEND_VCARD_SMS`）。 */
    suspend fun sendVcardSms(mobile: String): String = withContext(Dispatchers.IO) {
        val clean = mobile.trim()
        if (clean.length != 11) throw AppError.Parse("请输入 11 位一卡通预留手机号")
        sessionMutex.withLock {
            reconcileAccountBoundary()
            if (!sessionReady) bootstrapEcardSessionLocked(allowTokenRenew = true)
            val env = postBootCallback("SEND_VCARD_SMS", mapOf("mobile" to clean))
            if (env.sessionExpired) {
                bootstrapEcardSessionLocked(allowTokenRenew = true)
                val retry = postBootCallback("SEND_VCARD_SMS", mapOf("mobile" to clean))
                if (!retry.ok) {
                    throw AppError.Server(200, retry.message.ifBlank { "发送核验短信失败，请稍后重试" })
                }
                return@withContext retry.message.ifBlank { "验证码已发送至 ${CampusCodeProtocol.maskMobile(clean)}" }
            }
            if (!env.ok) {
                throw AppError.Server(200, env.message.ifBlank { "发送核验短信失败，请稍后重试" })
            }
            env.message.ifBlank { "验证码已发送至 ${CampusCodeProtocol.maskMobile(clean)}" }
        }
    }

    /** 提交一卡通预留手机号核验短信（`VALIDATE_VCARD_SMS`），验证通过后自动继续出码。 */
    suspend fun validateVcardSms(smsCode: String): CampusCodeStep = withContext(Dispatchers.IO) {
        val clean = smsCode.trim()
        if (clean.length < 4) throw AppError.Parse("请输入收到的短信验证码")
        sessionMutex.withLock {
            reconcileAccountBoundary()
            if (!sessionReady) bootstrapEcardSessionLocked(allowTokenRenew = true)
            val env = postBootCallback("VALIDATE_VCARD_SMS", mapOf("smsCode" to clean))
            if (!env.ok) {
                throw AppError.Server(200, env.message.ifBlank { "短信验证码校验未通过，请重新核对" })
            }
            resolveCodeAfterBootstrapLocked(allowRetryBootstrap = true)
        }
    }

    /** 使用 6 位校园卡查询/消费密码 RSA 加密激活当前设备（`VCARD_ACTIVATE_ENCRYPT`）。 */
    suspend fun activateWithCardPassword(password: String): CampusCodeStep = withContext(Dispatchers.IO) {
        val cleanPwd = password.trim()
        if (cleanPwd.length < 6) throw AppError.Parse("请输入 6 位校园卡消费密码")
        sessionMutex.withLock {
            reconcileAccountBoundary()
            if (!sessionReady || cachedUserInfo == null) {
                bootstrapEcardSessionLocked(allowTokenRenew = true)
            }
            val userInfo = cachedUserInfo ?: throw AppError.Parse("尚未获取到校园卡公钥信息，请刷新重试")
            val deviceId = activeDeviceId ?: resolveDeviceIdLocked()
            val pubKey = userInfo.rsaPublicKey
            if (pubKey.isBlank()) {
                throw AppError.Parse("服务端未下发加密公钥，请刷新页面后重试")
            }
            val encryptedPwd = runCatching {
                WanxiaoCrypto.rsaEncryptWithPublicKey(cleanPwd, pubKey)
            }.getOrElse { e ->
                throw AppError.Parse("校园卡密码加密失败，请重试", e)
            }
            val env = postBootCallback(
                "VCARD_ACTIVATE_ENCRYPT",
                mapOf("password" to encryptedPwd, "deviceid" to deviceId),
            )
            if (env.sessionExpired) {
                throw AppError.ReLoginRequired("校园码会话已过期，请刷新后重新验证")
            }
            val accepted = env.ok && (env.code == null || env.code == 0 || env.code == 1)
            if (!accepted) {
                throw AppError.Server(200, env.message.ifBlank { "虚拟校园卡激活失败，请核对校园卡密码" })
            }
            fetchPayCodeStepLocked(userInfo, deviceId)
        }
    }

    /**
     * 监听实时扫码核销 / 扣款结果推送（`wss://vcmessage.17wanxiao.com/websocket/payresult`）。
     * 仅在吉职码前台展示期间收集；离开页面取消协程即自动断开 WebSocket。
     */
    fun observePayResults(schoolId: String, fullOutId: String): Flow<CampusCodePayResult> = callbackFlow {
        val sid = schoolId.trim()
        val oid = fullOutId.trim()
        if (sid.isBlank() || oid.isBlank()) {
            close()
            return@callbackFlow
        }
        val req = Request.Builder()
            .url(SchoolConfig.WANXIAO_VCARD_PAY_RESULT_WS_URL)
            .header("User-Agent", ECARD_UA)
            .header("Origin", "https://ecardh5.17wanxiao.com")
            .build()
        var pingJob: kotlinx.coroutines.Job? = null
        val ws = baseHttp.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(CampusCodeProtocol.buildWsSubscribePayload(sid, oid))
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    when (val event = CampusCodeProtocol.parsePayResultWsMessage(text)) {
                        CampusCodeProtocol.WsEvent.LoginOk -> {
                            pingJob?.cancel()
                            pingJob = launch {
                                while (isActive) {
                                    delay(WS_PING_INTERVAL_MS)
                                    if (!webSocket.send(CampusCodeProtocol.buildWsPingPayload())) break
                                }
                            }
                        }
                        is CampusCodeProtocol.WsEvent.PayResult -> {
                            trySend(event.result)
                        }
                        CampusCodeProtocol.WsEvent.Ping,
                        CampusCodeProtocol.WsEvent.Ignored -> Unit
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    pingJob?.cancel()
                    close()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    pingJob?.cancel()
                    close()
                }
            },
        )
        awaitClose {
            pingJob?.cancel()
            runCatching { ws.close(1000, "screen_closed") }
        }
    }

    private fun reconcileAccountBoundary() {
        val nowEpoch = authSession.currentCasAccountEpoch()
        val nowTag = wanxiaoCardRepository.currentAccountTag()
        if (nowEpoch != boundCasEpoch || nowTag != boundAccountTag) {
            resetSession()
            boundCasEpoch = nowEpoch
            boundAccountTag = nowTag
        }
    }

    private suspend fun bootstrapEcardSessionLocked(allowTokenRenew: Boolean) {
        val tag = wanxiaoCardRepository.currentAccountTag()
            ?: throw AppError.ReLoginRequired("请先绑定完美校园账号后使用吉职码")
        val casEpoch = authSession.currentCasAccountEpoch()
        val gen = sessionGeneration.get()
        var token = wanxiaoCardRepository.acquireActiveToken(forceRenew = false)
        ensureGeneration(gen, tag, casEpoch)

        var redirect = performHubRedirect(token, includeEcardFunc = false)
        ensureGeneration(gen, tag, casEpoch)
        if (!redirect.ok && redirect.sessionExpired && allowTokenRenew) {
            token = wanxiaoCardRepository.acquireActiveToken(forceRenew = true)
            ensureGeneration(gen, tag, casEpoch)
            redirect = performHubRedirect(token, includeEcardFunc = false)
            ensureGeneration(gen, tag, casEpoch)
        }
        if (!redirect.ok) {
            if (redirect.sessionExpired) {
                throw AppError.ReLoginRequired(redirect.message.ifBlank { "完美校园登录态已失效，请重新验证登录" })
            }
            throw AppError.Server(200, redirect.message.ifBlank { "无法建立吉职码会话" })
        }

        // 访问 redirect.action 返回的 ecardh5 入口地址以写入 ECARD_H5_SESSION / SESSION Cookie。
        val landingReq = Request.Builder()
            .url(redirect.url)
            .header("User-Agent", ECARD_UA)
            .header("Referer", "https://hub.17wanxiao.com/")
            .get()
            .build()
        executeText(landingReq, "建立吉职码会话失败")
        ensureGeneration(gen, tag, casEpoch)

        val userEnv = postBootCallback("userInfo", emptyMap())
        ensureGeneration(gen, tag, casEpoch)
        if (!userEnv.ok) {
            if (userEnv.sessionExpired) {
                throw AppError.ReLoginRequired("吉职码会话未建立成功，请重新验证完美校园账号")
            }
            throw AppError.Server(200, userEnv.message.ifBlank { "获取吉职码用户信息失败" })
        }
        val fullOutId = runCatching {
            val outEnv = postBootCallback("onlyOutid", emptyMap())
            if (outEnv.ok) CampusCodeProtocol.parseOnlyOutId(outEnv) else ""
        }.getOrDefault("")
        ensureGeneration(gen, tag, casEpoch)

        cachedUserInfo = CampusCodeProtocol.parseUserInfo(userEnv, fullOutId = fullOutId)
        boundAccountTag = tag
        boundCasEpoch = casEpoch
        sessionReady = true
    }

    private fun performHubRedirect(
        token: String,
        includeEcardFunc: Boolean,
    ): CampusCodeProtocol.RedirectResult {
        cookieJar.clear()
        val lightUrl = SchoolConfig.WANXIAO_ECARD_HUB_LIGHT_URL.toHttpUrl().newBuilder()
            .addQueryParameter("flag", CampusCodeProtocol.FLAG_WANXIAO_ECARDH5)
            .apply {
                if (includeEcardFunc) {
                    addQueryParameter("ecardFunc", CampusCodeProtocol.ECARD_FUNC_2D_CODE)
                }
            }
            .addQueryParameter("token", token)
            .addQueryParameter("systemType", "Android")
            .addQueryParameter("UAinfo", "wanxiao")
            .build()
        val lightReq = Request.Builder()
            .url(lightUrl)
            .header("User-Agent", ECARD_UA)
            .get()
            .build()
        val lightHtml = executeText(lightReq, "连接吉职码认证入口失败")
        val formData = CampusCodeProtocol.extractLightRedirectData(lightHtml)
        val redirectReq = Request.Builder()
            .url(SchoolConfig.WANXIAO_ECARD_HUB_REDIRECT_URL)
            .header("User-Agent", ECARD_UA)
            .header("Referer", lightUrl.toString())
            .header("Origin", "https://hub.17wanxiao.com")
            .header("X-Requested-With", "XMLHttpRequest")
            .post(formData.toRequestBody(FORM_MEDIA))
            .build()
        val redirectRaw = executeText(redirectReq, "获取吉职码跳转凭证失败")
        return CampusCodeProtocol.parseRedirectResult(redirectRaw)
    }

    private suspend fun resolveCodeAfterBootstrapLocked(allowRetryBootstrap: Boolean): CampusCodeStep {
        val userInfo = cachedUserInfo
            ?: throw AppError.Parse("未获取到校园码用户信息，请刷新重试")

        val secEnv = postBootCallback("VCARD_SECURITY_VALIDATE", emptyMap())
        if (secEnv.sessionExpired && allowRetryBootstrap) {
            bootstrapEcardSessionLocked(allowTokenRenew = true)
            return resolveCodeAfterBootstrapLocked(allowRetryBootstrap = false)
        }
        if (secEnv.ok) {
            val (needSms, mobile) = CampusCodeProtocol.parseSecurityValidate(secEnv)
            if (needSms) {
                return CampusCodeStep.NeedsSmsVerification(mobile = mobile, userInfo = userInfo)
            }
        }

        val deviceId = resolveDeviceIdLocked()
        val statusEnv = postBootCallback("vcard_activate_status", mapOf("deviceid" to deviceId))
        if (statusEnv.sessionExpired && allowRetryBootstrap) {
            bootstrapEcardSessionLocked(allowTokenRenew = true)
            return resolveCodeAfterBootstrapLocked(allowRetryBootstrap = false)
        }
        if (!statusEnv.ok) {
            throw AppError.Server(200, statusEnv.message.ifBlank { "查询虚拟校园卡激活状态失败" })
        }
        val (isActivated, agreementAccepted) = CampusCodeProtocol.parseActiveStatus(statusEnv)
        if (!isActivated) {
            val typeEnv = postBootCallback("vcard_activate_type", mapOf("deviceid" to deviceId))
            val activateType = if (typeEnv.ok) CampusCodeProtocol.parseActivateType(typeEnv) else 1
            if (activateType == 2) {
                val nopassEnv = postBootCallback("vcard_activate_nopass", mapOf("deviceid" to deviceId))
                if (!nopassEnv.ok) {
                    return CampusCodeStep.NeedsPasswordActivation(
                        userInfo = userInfo,
                        deviceId = deviceId,
                        agreementRequired = !agreementAccepted,
                        tips = userInfo.pwdTips,
                    )
                }
            } else {
                return CampusCodeStep.NeedsPasswordActivation(
                    userInfo = userInfo,
                    deviceId = deviceId,
                    agreementRequired = !agreementAccepted,
                    tips = userInfo.pwdTips,
                )
            }
        }

        return fetchPayCodeStepLocked(userInfo, deviceId)
    }

    private fun resolveDeviceIdLocked(): String {
        val key = deviceKeyForCurrentAccount()
        val saved = key?.let { tokenStore.getSecret(it)?.trim() }.orEmpty()
        if (saved.isNotBlank()) {
            activeDeviceId = saved
            return saved
        }
        val env = postBootCallback("vcard_pay_deviceid", emptyMap())
        if (!env.ok) {
            throw AppError.Server(200, env.message.ifBlank { "申请虚拟校园卡设备标识失败" })
        }
        val fresh = CampusCodeProtocol.parseDeviceId(env)
        if (fresh.isBlank()) {
            throw AppError.Parse("服务端未返回有效的虚拟卡设备标识")
        }
        if (key != null) tokenStore.putSecret(key, fresh)
        activeDeviceId = fresh
        return fresh
    }

    private fun fetchPayCodeStepLocked(
        userInfo: CampusCodeUserInfo,
        deviceId: String,
    ): CampusCodeStep {
        val gen = sessionGeneration.get()
        val tag = boundAccountTag
        val casEpoch = boundCasEpoch
        val codeEnv = postBootCallback("vcard_pay_code", mapOf("deviceid" to deviceId))
        ensureGeneration(gen, tag, casEpoch)
        if (codeEnv.sessionExpired) {
            throw AppError.ReLoginRequired("吉职码会话已过期，请重新刷新")
        }
        if (!codeEnv.ok) {
            throw AppError.Server(200, codeEnv.message.ifBlank { "获取吉职码失败，请稍后重试" })
        }
        val payload = CampusCodeProtocol.parsePayCode(
            env = codeEnv,
            nowMillis = System.currentTimeMillis(),
            userInfo = userInfo,
            deviceId = deviceId,
        ) ?: throw AppError.Parse("吉职码接口响应缺少有效二维码数据")
        return CampusCodeStep.Ready(payload)
    }

    private fun postBootCallback(
        gotowhere: String,
        params: Map<String, String>,
    ): CampusCodeProtocol.BootEnvelope {
        val form = FormBody.Builder()
            .add("gotowhere", gotowhere)
            .apply { params.forEach { (k, v) -> add(k, v) } }
            .build()
        val req = Request.Builder()
            .url(SchoolConfig.WANXIAO_ECARD_BOOTCALLBACK_URL)
            .header("User-Agent", ECARD_UA)
            .header("Origin", "https://ecardh5.17wanxiao.com")
            .header("Referer", "https://ecardh5.17wanxiao.com/ecardh5/ecard_t/virtualCard.html")
            .header("X-Requested-With", "XMLHttpRequest")
            .post(form)
            .build()
        val raw = executeText(req, "吉职码接口($gotowhere)请求失败")
        return CampusCodeProtocol.parseBootEnvelope(raw)
    }

    private fun executeText(req: Request, errPrefix: String): String =
        executeWithUrl(req, errPrefix).second

    private fun executeWithUrl(req: Request, errPrefix: String): Pair<String, String> {
        val call = ecardHttp.newCall(req)
        inFlightCalls.add(call)
        try {
            call.execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw AppError.Server(resp.code, "$errPrefix（HTTP ${resp.code}）")
                }
                return resp.request.url.toString() to text
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError) {
            throw e
        } catch (e: IOException) {
            throw AppError.Network("$errPrefix：${TransportFailure.userReason(e)}", e)
        } finally {
            inFlightCalls.remove(call)
        }
    }

    private fun deviceKeyForCurrentAccount(): String? {
        val tag = wanxiaoCardRepository.currentAccountTag()?.takeIf { it.isNotBlank() } ?: return null
        return "${SEC_VCARD_DEVICE_PREFIX}$tag"
    }

    companion object {
        private const val SEC_VCARD_DEVICE_PREFIX = "wanxiao_vcard_device_"
        private const val WS_PING_INTERVAL_MS = 40_000L
        private const val ECARD_UA =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/127.0.0.0 Mobile Safari/537.36 Wanxiao/5.8.6"
        private val FORM_MEDIA = "application/x-www-form-urlencoded; charset=UTF-8".toMediaType()
    }
}
