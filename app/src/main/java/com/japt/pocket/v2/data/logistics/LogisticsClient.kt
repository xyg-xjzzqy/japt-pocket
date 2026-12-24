package com.japt.pocket.v2.data.logistics

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.AppUserAgent
import com.japt.pocket.v2.core.network.TransportFailure
import com.japt.pocket.v2.core.network.WebHttp
import com.japt.pocket.v2.core.network.networkErrorOf
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.core.security.RequestOriginPolicy
import com.japt.pocket.v2.core.network.PortalWire
import com.japt.pocket.v2.domain.auth.appendCasTicket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 后勤综合服务平台（`https://bx.japt.com.cn`，FudEIIS）原生 JSON 客户端。
 *
 * 实测完整免密认证链路（来自 `module/config.js`、`module/admin.js`、`main/login.html`）：
 * 1. 通过统一身份认证 CAS 签发 `https://bx.japt.com.cn/api/member/ssologin` 的一次性 ST；
 * 2. 跟随 302 跳转解析出 `login.html?ssoid=<uuid>` 中的 `ssoid`；
 * 3. `POST /api/member/login` 携带 `{"logintype":"sso","canal":"weixin","loginname":"<ssoid>"}` 换取 `token` 与 `prikey`；
 * 4. 后续全部 `/api/...` 请求在 Header 携带 `token`、`timestamp`（整秒毫秒串）、`sign = MD5(token + timestamp + prikey)`；
 * 5. 自动识别 `resultCode == 10000` / `code == 10000` 会话失效并静默重签重试一次。
 */
@Singleton
class LogisticsClient @Inject constructor(
    @WebHttp private val webHttp: OkHttpClient,
    private val auth: AuthSessionController,
    private val tokenStore: TokenStore,
    private val uaHolder: AppUserAgent,
    private val json: Json,
) {
    data class BxEnvelope(
        val resultCode: Int,
        val message: String,
        val data: JsonElement?,
        val httpCode: Int = 200,
    ) {
        val isSuccess: Boolean get() = resultCode == 0
        val isSessionExpired: Boolean get() = resultCode == CODE_EXPIRED
    }

    /**
     * 业务 POST 一律不自动跟随重定向、不让 OkHttp 自行重试连接：
     * 写请求一旦发出只能有一次；同源跳转由客户端显式判断，跨域直接拒绝。
     * 共享拦截器只会重试 GET/HEAD；本客户端所有业务请求均为 POST，不会被其重放。
     */
    private val apiHttp: OkHttpClient by lazy {
        webHttp.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
    }
    /** 探测与一次性 CAS 票据回调同样只发送一次；保留请求头、限速、脱敏日志与 Cookie 代次绑定。 */
    private val probeHttp: OkHttpClient by lazy {
        apiHttp.newBuilder().apply {
            val kept = interceptors().filterNot { it.javaClass.simpleName.contains("TransportRetry") }
            interceptors().clear()
            interceptors().addAll(kept)
        }.build()
    }
    private val authMutex = Mutex()

    @Volatile
    private var cachedSession: LogisticsSession? = null

    fun resetSession() {
        cachedSession = null
        tokenStore.putSecret(SECRET_KEY_SESSION, null)
    }

    fun currentSessionHint(): LogisticsSession? = loadSession()

    /** 供仓储层为缓存/回写绑定账号；静默续签不改变账号代次，显式切换/退出才会递增。 */
    fun currentAccountVersion(): Long = auth.currentCasAccountEpoch()

    fun isAccountVersionCurrent(version: Long): Boolean = auth.currentCasAccountEpoch() == version

    /**
     * 白名单只读查询最多重试一次；业务写入绝不自动重放。
     * 写入在发送后遇到断线/超时无法判断服务端是否已落库，明确提示用户稍后刷新核对。
     */
    suspend fun post(path: String, bodyJson: String = ""): BxEnvelope {
        val expectedVersion = auth.currentCasAccountEpoch()
        try {
            return if (LogisticsRequestPolicy.isRetryableRead(path)) {
                readWithRetry(path, bodyJson, expectedVersion)
            } else {
                postWriteOnce(path, bodyJson, expectedVersion)
            }
        } catch (e: AppError) {
            throw e
        } catch (e: IOException) {
            throw networkErrorOf("后勤服务 $path", e)
        }
    }

    private suspend fun readWithRetry(path: String, bodyJson: String, expectedVersion: Long): BxEnvelope =
        withContext(Dispatchers.IO) {
            var lastIo: IOException? = null
            for (attempt in 0 until 2) {
                try {
                    val session = ensureSession(force = false, expectedVersion = expectedVersion)
                    var env = postOnce(path, bodyJson, session, expectedVersion)
                    if (env.isSessionExpired) {
                        resetSessionForVersion(expectedVersion)
                        val refreshed = ensureSession(force = true, expectedVersion = expectedVersion)
                        env = postOnce(path, bodyJson, refreshed, expectedVersion)
                        if (env.isSessionExpired) {
                            throw AppError.ReLoginRequired("后勤服务登录态已失效，请重新连接统一身份认证")
                        }
                    }
                    return@withContext env
                } catch (e: IOException) {
                    if (!TransportFailure.isTransient(e)) throw networkErrorOf("后勤服务 $path", e)
                    lastIo = e
                    if (attempt == 1) {
                        throw networkErrorOf("后勤服务 $path", e, "重试后仍无法连接后勤平台")
                    }
                }
            }
            throw networkErrorOf("后勤服务 $path", lastIo ?: IOException("unknown"))
        }

    private suspend fun postWriteOnce(path: String, bodyJson: String, expectedVersion: Long): BxEnvelope {
        // 发送前的建会话失败说明写请求尚未发出，按普通网络错误提示。
        val session = ensureSession(force = false, expectedVersion = expectedVersion)
        val env = try {
            postOnce(path, bodyJson, session, expectedVersion)
        } catch (_: IOException) {
            // 写请求已交给 HTTP 栈：响应可能丢失，但服务端可能已处理，绝不重发。
            throw AppError.Business(
                LogisticsRequestPolicy.pendingWriteMessage(LogisticsRequestPolicy.writeActionLabel(path)),
            )
        }
        if (env.isSessionExpired) {
            resetSessionForVersion(expectedVersion)
            throw AppError.Business(
                "后勤服务登录态已失效，本次${LogisticsRequestPolicy.writeActionLabel(path)}结果未确认；" +
                    "请重新连接后先刷新列表核对，勿立即重复操作",
            )
        }
        return env
    }

    /** 与 ensureSession 串行，避免旧账号请求晚到的过期结果清掉新账号刚建立的会话。 */
    private suspend fun resetSessionForVersion(expectedVersion: Long) {
        authMutex.withLock {
            ensureEpoch(expectedVersion)
            resetSession()
        }
    }

    private fun ensureEpoch(expectedVersion: Long) {
        if (auth.currentCasAccountEpoch() != expectedVersion) {
            throw CancellationException("账号已切换，已丢弃旧账号的后勤请求")
        }
    }

    private suspend fun ensureSession(force: Boolean, expectedVersion: Long): LogisticsSession {
        ensureEpoch(expectedVersion)
        val existing = loadSession()
        if (!force && existing != null && existing.isValid && existing.casVersion == expectedVersion) {
            return existing
        }
        return authMutex.withLock {
            ensureEpoch(expectedVersion)
            val current = loadSession()
            if (!force && current != null && current.isValid && current.casVersion == expectedVersion) {
                return@withLock current
            }
            withContext(Dispatchers.IO) {
                ensureEpoch(expectedVersion)
                if (force || (current != null && current.casVersion != expectedVersion)) resetSession()
                val ssoId = acquireSsoId(expectedVersion)
                ensureEpoch(expectedVersion)
                val loginPayload = buildJsonObject {
                    put("logintype", "sso")
                    put("canal", "weixin")
                    put("loginname", ssoId)
                }.toString()
                val loginEnv = postRaw("/api/member/login", loginPayload, session = null, expectedVersion = expectedVersion)
                if (!loginEnv.isSuccess) {
                    val msg = loginEnv.message.ifBlank { "后勤服务统一认证登录失败（${loginEnv.resultCode}）" }
                    throw AppError.Server(loginEnv.httpCode, msg)
                }
                ensureEpoch(expectedVersion)
                val parsed = parseLoginSession(loginEnv.data, expectedVersion)
                    ?: throw AppError.Server(loginEnv.httpCode, "后勤服务未返回有效会话令牌")
                saveSession(parsed)
                parsed
            }
        }
    }

    private suspend fun acquireSsoId(expectedVersion: Long): String {
        // 1. 探测 /api/member/ssologin 获取准确 CAS service 参数
        val probeReq = Request.Builder()
            .url(SchoolConfig.BX_SSO_URL)
            .header("User-Agent", uaHolder.resolveOrFallback())
            .header("Accept", "text/html,application/xhtml+xml,*/*")
            .get()
            .build()
        val service = probeHttp.newCall(probeReq).execute().use { resp ->
            ensureEpoch(expectedVersion)
            val loc = resp.header("Location")
            val decision = RequestOriginPolicy.resolveRedirect(SchoolConfig.BX_SSO_URL, loc)
            if (decision.canFollowSameOrigin) {
                val directSso = extractSsoIdFromUrl(decision.nextUrl)
                if (!directSso.isNullOrBlank()) return directSso
            }
            val isCas = PortalWire.looksLikeCasLogin(loc)
            val serviceFromLocation = PortalWire.casServiceFrom(loc)
            if (!loc.isNullOrBlank() && !decision.canFollowSameOrigin && !isCas && serviceFromLocation == null) {
                throw AppError.Business("后勤单点登录返回了非预期跳转，已停止以保护账号会话")
            }
            serviceFromLocation ?: SchoolConfig.BX_SSO_URL
        }

        // 2. 向 CAS 申请一次性 ST，携带 ST 访问 ssologin 并提取 302 里的 ssoid
        ensureEpoch(expectedVersion)
        if (!RequestOriginPolicy.isSameOrigin(SchoolConfig.BX_BASE, service)) {
            throw AppError.Business("后勤单点登录回调到了非预期站点，已停止以保护认证票据")
        }
        val st = auth.requireServiceTicket(service)
        ensureEpoch(expectedVersion)
        var currentUrl = appendCasTicket(service, st)
        if (!RequestOriginPolicy.isSameOrigin(SchoolConfig.BX_SSO_URL, currentUrl)) {
            throw AppError.Business("后勤单点登录回调到了非预期站点，已停止以保护认证票据")
        }
        repeat(6) {
            ensureEpoch(expectedVersion)
            val req = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", uaHolder.resolveOrFallback())
                .header("Accept", "text/html,application/xhtml+xml,*/*")
                .get()
                .build()
            probeHttp.newCall(req).execute().use { resp ->
                ensureEpoch(expectedVersion)
                val loc = resp.header("Location")
                val fromUrl = extractSsoIdFromUrl(resp.request.url.toString())
                if (!fromUrl.isNullOrBlank()) return fromUrl
                if (loc.isNullOrBlank()) {
                    val bodySso = SSOID_BODY_REGEX.find(resp.body?.string().orEmpty())?.groupValues?.getOrNull(1)
                    if (!bodySso.isNullOrBlank()) return bodySso
                    throw AppError.ReLoginRequired("后勤服务未接受统一认证票据，请重新登录统一身份认证")
                }
                if (PortalWire.looksLikeCasLogin(loc)) {
                    throw AppError.ReLoginRequired("统一身份认证会话已过期，请重新登录")
                }
                val decision = RequestOriginPolicy.resolveRedirect(currentUrl, loc)
                if (!decision.valid) {
                    throw AppError.Server(resp.code, "后勤单点登录跳转地址无效")
                }
                if (!decision.sameOrigin) {
                    throw AppError.Business("后勤单点登录跳转到了非预期站点，已停止以保护认证票据")
                }
                val nextUrl = decision.nextUrl
                    ?: throw AppError.Server(resp.code, "后勤单点登录跳转地址无效")
                val fromLoc = extractSsoIdFromUrl(nextUrl)
                if (!fromLoc.isNullOrBlank()) return fromLoc
                currentUrl = nextUrl
            }
        }
        throw AppError.ReLoginRequired("后勤服务单点登录跳转过多，请重新连接统一身份认证")
    }

    private suspend fun postOnce(
        path: String,
        bodyJson: String,
        session: LogisticsSession,
        expectedVersion: Long,
    ): BxEnvelope = withContext(Dispatchers.IO) { postRaw(path, bodyJson, session, expectedVersion) }

    private fun postRaw(
        path: String,
        bodyJson: String,
        session: LogisticsSession?,
        expectedVersion: Long,
    ): BxEnvelope {
        val url = "${SchoolConfig.BX_BASE}/${path.trimStart('/')}"
        val ts = bxTimestampMillis()
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", uaHolder.resolveOrFallback())
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", "${SchoolConfig.BX_BASE}/main/index.html")
            .header("Origin", SchoolConfig.BX_BASE)
            .post(bodyJson.toRequestBody(JQUERY_FORM_MEDIA))
        if (session != null && session.isValid) {
            reqBuilder.header("token", session.token)
            reqBuilder.header("timestamp", ts)
            reqBuilder.header("sign", sign(session.token, ts, session.prikey))
        }
        return apiHttp.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            ensureEpoch(expectedVersion)
            if (resp.code == 401 || resp.code == 403) {
                return BxEnvelope(resultCode = CODE_EXPIRED, message = "后勤服务登录态已失效", data = null, httpCode = resp.code)
            }
            if (resp.code in 300..399) {
                val loc = resp.header("Location").orEmpty()
                if (PortalWire.looksLikeCasLogin(loc) || loc.contains("login", ignoreCase = true)) {
                    return BxEnvelope(resultCode = CODE_EXPIRED, message = "后勤服务登录态已失效", data = null, httpCode = resp.code)
                }
                return BxEnvelope(
                    resultCode = -1,
                    message = "后勤平台返回了非预期重定向（HTTP ${resp.code}），已停止",
                    data = null,
                    httpCode = resp.code,
                )
            }
            parseEnvelope(raw, resp.code)
        }
    }

    private fun parseEnvelope(raw: String, httpCode: Int): BxEnvelope {
        val trimmed = raw.trimStart()
        if (trimmed.startsWith("<")) {
            return BxEnvelope(resultCode = -1, message = "后勤平台返回异常页面（HTTP $httpCode）", data = null, httpCode = httpCode)
        }
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return BxEnvelope(resultCode = -1, message = raw.take(120).ifBlank { "响应解析失败" }, data = null, httpCode = httpCode)
        val rc = (obj["resultCode"] as? JsonPrimitive)?.intOrNull
            ?: (obj["code"] as? JsonPrimitive)?.intOrNull
            ?: if (httpCode in 200..299 && obj["data"] != null) 0 else -1
        val msg = (obj["message"] as? JsonPrimitive)?.contentOrNull
            ?: (obj["msg"] as? JsonPrimitive)?.contentOrNull
            ?: ""
        return BxEnvelope(resultCode = rc, message = msg, data = obj["data"], httpCode = httpCode)
    }

    private fun loadSession(): LogisticsSession? {
        cachedSession?.let { return it }
        val raw = tokenStore.getSecret(SECRET_KEY_SESSION) ?: return null
        return runCatching { json.decodeFromString(LogisticsSession.serializer(), raw) }
            .getOrNull()
            ?.also { cachedSession = it }
    }

    private fun saveSession(session: LogisticsSession) {
        cachedSession = session
        val encoded = json.encodeToString(LogisticsSession.serializer(), session)
        tokenStore.putSecret(SECRET_KEY_SESSION, encoded)
    }

    companion object {
        const val CODE_EXPIRED = 10000
        private const val SECRET_KEY_SESSION = "bx_logistics_session_v1"
        private val JQUERY_FORM_MEDIA = "application/x-www-form-urlencoded; charset=UTF-8".toMediaType()
        private val SSOID_BODY_REGEX = Regex("""ssoid=([A-Za-z0-9_-]{8,128})""")

        /** 严格复刻 `module/config.js` 的 `Date.parse(new Date()).toString()`（整秒毫秒戳）。 */
        fun bxTimestampMillis(nowMillis: Long = System.currentTimeMillis()): String =
            ((nowMillis / 1000L) * 1000L).toString()

        /** 严格复刻 `module/config.js`：`$.md5(token + timestamp + prikey)`（32 位小写十六进制）。 */
        fun sign(token: String, timestamp: String, prikey: String): String {
            val digest = MessageDigest.getInstance("MD5")
                .digest((token + timestamp + prikey).toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun extractSsoIdFromUrl(url: String?): String? {
            if (url.isNullOrBlank()) return null
            val parsed = runCatching {
                val abs = if (url.startsWith("http://") || url.startsWith("https://")) url
                else "${SchoolConfig.BX_BASE}/${url.trimStart('/')}"
                abs.toHttpUrl()
            }.getOrNull()
            val param = parsed?.queryParameter("ssoid")?.takeIf { it.isNotBlank() }
            if (param != null) return param
            return SSOID_BODY_REGEX.find(url)?.groupValues?.getOrNull(1)
        }

        fun parseLoginSession(data: JsonElement?, casVersion: Long): LogisticsSession? {
            val root = data as? JsonObject ?: return null
            val tokenObj = root["token"] as? JsonObject ?: root
            val token = (tokenObj["token"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val prikey = (tokenObj["prikey"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (token.isBlank() || prikey.isBlank()) return null
            val exp = (tokenObj["exp"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val user = root["userinfo"] as? JsonObject
            return LogisticsSession(
                token = token,
                prikey = prikey,
                exp = exp,
                username = (user?.get("username") as? JsonPrimitive)?.contentOrNull.orEmpty(),
                mobile = (user?.get("mobile") as? JsonPrimitive)?.contentOrNull.orEmpty(),
                school = (user?.get("school") as? JsonPrimitive)?.contentOrNull.orEmpty(),
                casVersion = casVersion,
            )
        }
    }
}
