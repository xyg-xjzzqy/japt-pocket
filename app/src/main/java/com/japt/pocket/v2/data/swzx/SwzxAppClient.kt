package com.japt.pocket.v2.data.swzx

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.AppUserAgent
import com.japt.pocket.v2.core.network.MemoryCookieJar
import com.japt.pocket.v2.core.network.TransportFailure
import com.japt.pocket.v2.core.network.WebHttp
import com.japt.pocket.v2.core.network.networkErrorOf
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.portal.PortalClient
import com.japt.pocket.v2.data.portal.PortalWire
import com.japt.pocket.v2.domain.auth.appendCasTicket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 联奕 `https://swzx.japt.com.cn` 子应用通用 CAS 网关客户端（复用于 `/ydxg` 节假日离校登记与 `/zyfwgl` 团委志愿服务）。
 *
 * 每个子应用上下文拥有独立隔离的 [MemoryCookieJar] 与 `tokenId`/`userId`，避免与 `/restfulBpm` 的 Shiro Cookie 冲突。
 */
@Singleton
class SwzxAppClient @Inject constructor(
    @WebHttp private val webHttp: OkHttpClient,
    private val auth: AuthSessionController,
    private val uaHolder: AppUserAgent,
    private val json: Json,
) {
    data class SwzxEnvelope(
        val success: Boolean,
        val code: Int,
        val message: String,
        val data: JsonElement?,
        val httpCode: Int = 200,
    ) {
        val needsRelogin: Boolean
            get() = httpCode == 401 || code == 302 || code == 401 || code == 53000010 ||
                message.contains("请先登录") || message.contains("未登录") ||
                message.contains("会话已失效") || message.contains("会话失效") ||
                message.contains("登录超时") || message.contains("登录已过期") ||
                message.contains("重新登录")
    }

    private class ContextSession(
        val contextPath: String,
        val cookieJar: MemoryCookieJar,
        val http: OkHttpClient,
        val probeHttp: OkHttpClient,
    ) {
        val mutex = Mutex()
        @Volatile var ready: Boolean = false
        @Volatile var casVersion: Long = -1L
        @Volatile var tokenId: String? = null
        @Volatile var userId: String = ""
        @Volatile var orgId: String = ""

        fun reset() {
            runCatching { cookieJar.clear() }
            ready = false
            casVersion = -1L
            tokenId = null
            userId = ""
            orgId = ""
        }
    }

    private val contexts = ConcurrentHashMap<String, ContextSession>()

    fun resetAll() {
        contexts.values.forEach { it.reset() }
    }

    fun resetContext(contextPath: String) {
        contexts[normalizeContext(contextPath)]?.reset()
    }

    suspend fun currentUserId(contextPath: String): String {
        val ctx = sessionFor(contextPath)
        ensureSession(ctx, force = false)
        return ctx.userId.ifBlank { auth.prefilledAccount(com.japt.pocket.v2.domain.auth.AuthKind.CAS) }
    }

    suspend fun get(
        contextPath: String,
        relPath: String,
        params: Map<String, String> = emptyMap(),
    ): SwzxEnvelope = guardedRead(contextPath, relPath) {
        val ctx = sessionFor(contextPath)
        ensureSession(ctx, force = false)
        val first = getOnce(ctx, relPath, params)
        if (!first.needsRelogin) return@guardedRead first
        ensureSession(ctx, force = true)
        val second = getOnce(ctx, relPath, params)
        if (second.needsRelogin) {
            throw AppError.ReLoginRequired("校园业务会话已失效，请重新连接统一身份认证")
        }
        second
    }

    suspend fun postJson(
        contextPath: String,
        relPath: String,
        bodyJson: String = "{}",
    ): SwzxEnvelope {
        val ctx = sessionFor(contextPath)
        ensureSessionForWrite(ctx, contextPath, relPath, force = false)
        val first = executeWrite(contextPath, relPath) { postJsonOnce(ctx, relPath, bodyJson) }
        if (!first.needsRelogin) return first
        // 仅当网关明确以未登录拒绝（请求未进入业务处理）时才重登并补发一次；
        // 网络瞬断/超时一律不重放非幂等 POST。
        ensureSessionForWrite(ctx, contextPath, relPath, force = true)
        val second = executeWrite(contextPath, relPath) { postJsonOnce(ctx, relPath, bodyJson) }
        if (second.needsRelogin) {
            throw AppError.ReLoginRequired("校园业务会话已失效，请重新连接统一身份认证")
        }
        return second
    }

    private suspend fun ensureSessionForWrite(
        ctx: ContextSession,
        contextPath: String,
        relPath: String,
        force: Boolean,
    ) {
        try {
            ensureSession(ctx, force)
        } catch (e: AppError) {
            throw e
        } catch (e: IOException) {
            // 此时尚未发送业务写请求，可如实提示普通网络失败。
            throw networkErrorOf("$contextPath $relPath", e)
        }
    }

    /** 写请求在网络层中断时结果未知：绝不自动重放，提示用户先核对办理记录。 */
    private suspend fun <T> executeWrite(contextPath: String, relPath: String, block: suspend () -> T): T {
        try {
            return block()
        } catch (e: AppError) {
            throw e
        } catch (e: IOException) {
            throw AppError.Network(
                "提交结果未知：网络在获取响应时中断，服务端可能已受理本次操作。请先核对办理记录/申请状态是否已成功，确认未成功后再重试，避免重复提交。\n原因：${e.message ?: e.javaClass.simpleName}",
                e,
            )
        }
    }

    private fun sessionFor(contextPath: String): ContextSession {
        val normalized = normalizeContext(contextPath)
        return contexts.computeIfAbsent(normalized) { key ->
            val jar = MemoryCookieJar()
            // 关闭 OkHttp 自动重定向，所有 30x 由本类手动处理，以便逐跳检查同源并按方法决定是否允许跟随。
            val http = webHttp.newBuilder()
                .cookieJar(jar)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
            val probe = http.newBuilder().build()
            ContextSession(key, jar, http, probe)
        }
    }

    /** 仅幂等 GET 使用：瞬断时重建会话并最多重发一次。 */
    private suspend fun <T> guardedRead(contextPath: String, relPath: String, block: suspend () -> T): T {
        try {
            return block()
        } catch (e: AppError) {
            throw e
        } catch (e: IOException) {
            if (!TransportFailure.isTransient(e)) throw networkErrorOf("$contextPath $relPath", e)
            resetContext(contextPath)
            return try {
                block()
            } catch (e2: AppError) {
                throw e2
            } catch (e2: IOException) {
                throw networkErrorOf("$contextPath $relPath", e2, "自动重建会话重试仍失败")
            }
        }
    }

    private suspend fun ensureSession(ctx: ContextSession, force: Boolean) {
        val ver = auth.casSessionVersion.value
        if (ctx.ready && !force && ctx.casVersion == ver) return
        ctx.mutex.withLock {
            val latestVer = auth.casSessionVersion.value
            if (ctx.ready && !force && ctx.casVersion == latestVer) return
            withContext(Dispatchers.IO) {
                if (force || ctx.casVersion != latestVer) ctx.reset()
                val ssoUrl = "${SchoolConfig.PORTAL_BASE}/${ctx.contextPath}/shiro-cas"
                val probeReq = Request.Builder()
                    .url(ssoUrl)
                    .headers(baseHeaders(ctx, navigation = true, targetUrl = ssoUrl))
                    .get()
                    .build()
                val probeLoc = ctx.probeHttp.newCall(probeReq).execute().use { resp ->
                    resp.body?.close()
                    resp.header("Location")
                }
                if (PortalWire.looksLikeCasLogin(probeLoc) || !ctx.cookieJar.hasCookiesFor(SWZX_HOST)) {
                    val service = PortalWire.casServiceFrom(probeLoc) ?: ssoUrl
                    val st = auth.requireServiceTicket(service)
                    val firstHopUrl = upgradeSwzxHttps(appendCasTicket(service, st))
                    val finalUrl = navigateFollowingSwzxHttps(ctx, firstHopUrl)
                    if (PortalWire.looksLikeCasLogin(finalUrl)) {
                        throw AppError.ReLoginRequired("校园业务平台未接受统一认证票据，请重新登录")
                    }
                }

                // 调用子应用的 tryLoginUserInfo 拿 tokenId 与 userId
                val infoUrls = listOf(
                    "${SchoolConfig.PORTAL_BASE}/${ctx.contextPath}/tryLoginUserInfo",
                    "${SchoolConfig.PORTAL_BASE}/${ctx.contextPath}/tryLoginUserInfo?priority=token",
                )
                for (u in infoUrls) {
                    val info = runCatching {
                        executeFollowingSwzxHttps(
                            ctx = ctx,
                            initialUrl = u,
                            method = "POST",
                            body = FormBody.Builder().build(),
                            navigation = false,
                            allowPostRedirectAsGet = true,
                        )
                    }.getOrNull() ?: continue
                    if (!info.needsRelogin && info.data != null) {
                        val tok = info.data.deepString("tokenId") ?: info.data.deepString("accessToken")
                        val uid = info.data.deepString("userId") ?: info.data.deepString("yhbh")
                        val oid = info.data.deepString("orgId") ?: info.data.deepString("bmid")
                        if (!tok.isNullOrBlank()) ctx.tokenId = tok
                        if (!uid.isNullOrBlank()) ctx.userId = uid
                        if (!oid.isNullOrBlank()) ctx.orgId = oid
                        break
                    }
                }

                if (ctx.tokenId != null || ctx.cookieJar.hasCookiesFor(SWZX_HOST)) {
                    ctx.casVersion = latestVer
                    ctx.ready = true
                } else {
                    throw AppError.ReLoginRequired("未能建立校园子系统会话，请重新连接统一身份认证")
                }
            }
        }
    }

    private suspend fun getOnce(
        ctx: ContextSession,
        relPath: String,
        params: Map<String, String>,
    ): SwzxEnvelope = withContext(Dispatchers.IO) {
        val url = buildUrl(ctx.contextPath, relPath, params)
        executeFollowingSwzxHttps(ctx, url, method = "GET", body = null, navigation = false)
    }

    private suspend fun postJsonOnce(
        ctx: ContextSession,
        relPath: String,
        bodyJson: String,
    ): SwzxEnvelope = withContext(Dispatchers.IO) {
        val url = buildUrl(ctx.contextPath, relPath, emptyMap())
        executeFollowingSwzxHttps(
            ctx = ctx,
            initialUrl = url,
            method = "POST",
            body = bodyJson.toRequestBody(JSON_MEDIA),
            navigation = false,
        )
    }

    /**
     * 手动跟随 `swzx.japt.com.cn` 的 30x 跳转，并将学校反向代理下发的同域明文 `http://swzx.japt.com.cn`
     * 自动升级为 `https://swzx.japt.com.cn`，彻底避免触发 Android 明文流量策略拦截。
     */
    private fun navigateFollowingSwzxHttps(ctx: ContextSession, startUrl: String): String {
        var current = upgradeSwzxHttps(startUrl)
        repeat(8) {
            val req = Request.Builder()
                .url(current)
                .headers(baseHeaders(ctx, navigation = true, targetUrl = current))
                .get()
                .build()
            ctx.probeHttp.newCall(req).execute().use { resp ->
                val loc = resp.header("Location")
                resp.body?.close()
                if (resp.code !in REDIRECT_CODES || loc.isNullOrBlank()) {
                    return resp.request.url.toString()
                }
                val resolved = resp.request.url.resolve(loc)?.toString() ?: return current
                if (PortalWire.looksLikeCasLogin(resolved)) return resolved
                current = upgradeSwzxHttps(resolved)
            }
        }
        return current
    }

    private fun executeFollowingSwzxHttps(
        ctx: ContextSession,
        initialUrl: String,
        method: String,
        body: okhttp3.RequestBody?,
        navigation: Boolean,
        allowPostRedirectAsGet: Boolean = false,
    ): SwzxEnvelope {
        var currentUrl = upgradeSwzxHttps(initialUrl)
        if (!isSameOrigin(currentUrl, SchoolConfig.PORTAL_BASE)) {
            return SwzxEnvelope(false, ABORTED_REQUEST_CODE, "请求目标不是受信的校园服务域名，已中止", null, 0)
        }
        var currentMethod = method
        var currentBody = body
        repeat(6) {
            val reqBuilder = Request.Builder()
                .url(currentUrl)
                .headers(baseHeaders(ctx, navigation = navigation, targetUrl = currentUrl))
            val postBody = currentBody
            if (currentMethod == "POST" && postBody != null) {
                reqBuilder.post(postBody)
            } else {
                reqBuilder.get()
            }
            ctx.probeHttp.newCall(reqBuilder.build()).execute().use { resp ->
                val loc = resp.header("Location")
                if (resp.code in REDIRECT_CODES && !loc.isNullOrBlank()) {
                    resp.body?.close()
                    val resolved = resp.request.url.resolve(loc)?.toString().orEmpty()
                    when (decideRedirect(resp.code, currentMethod, resolved, allowPostRedirectAsGet)) {
                        SwzxRedirectAction.SESSION_EXPIRED -> {
                            return SwzxEnvelope(
                                success = false,
                                code = 302,
                                message = "会话已失效，需重新登录",
                                data = null,
                                httpCode = resp.code,
                            )
                        }
                        SwzxRedirectAction.ABORT_CROSS_ORIGIN -> {
                            return SwzxEnvelope(
                                false,
                                ABORTED_REQUEST_CODE,
                                "服务发生跨域跳转，已中止请求以保护登录凭据",
                                null,
                                resp.code,
                            )
                        }
                        SwzxRedirectAction.ABORT_UNSAFE_POST_REDIRECT -> {
                            return SwzxEnvelope(
                                false,
                                ABORTED_REQUEST_CODE,
                                "请求被重定向，已中止自动重发；请先核对办理结果，避免重复提交",
                                null,
                                resp.code,
                            )
                        }
                        SwzxRedirectAction.INVALID -> {
                            return SwzxEnvelope(false, ABORTED_REQUEST_CODE, "无效跳转地址", null, resp.code)
                        }
                        SwzxRedirectAction.FOLLOW_GET -> {
                            // 仅登录握手 POST 允许按浏览器惯例把 301/302/303 转成同源 GET；业务写请求绝不跟随。
                            currentMethod = "GET"
                            currentBody = null
                        }
                        SwzxRedirectAction.FOLLOW_SAME_METHOD -> Unit
                    }
                    currentUrl = upgradeSwzxHttps(resolved)
                } else {
                    return parseEnvelope(resp.body?.string().orEmpty(), resp.code)
                }
            }
        }
        return SwzxEnvelope(false, 302, "跳转次数过多，请重新连接统一身份认证", null, 302)
    }

    private fun buildUrl(contextPath: String, relPath: String, params: Map<String, String>): String {
        val now = System.currentTimeMillis()
        val full = "${SchoolConfig.PORTAL_BASE}/$contextPath/${relPath.trimStart('/')}"
        val builder = full.toHttpUrl().newBuilder()
        params.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        builder.addQueryParameter("csrfTimestamp", now.toString())
        builder.addQueryParameter("csrfToken", PortalClient.csrfToken(now))
        return builder.build().toString()
    }

    private fun baseHeaders(ctx: ContextSession, navigation: Boolean, targetUrl: String): Headers {
        val now = System.currentTimeMillis()
        return buildHeadersForTarget(
            targetUrl = targetUrl,
            originUrl = SchoolConfig.PORTAL_BASE,
            contextPath = ctx.contextPath,
            navigation = navigation,
            userAgent = uaHolder.resolveOrFallback(),
            tokenId = ctx.tokenId,
            userId = ctx.userId,
            orgId = ctx.orgId,
            csrfTimestamp = now,
            csrfToken = PortalClient.csrfToken(now),
        )
    }

    private fun normalizeContext(raw: String): String = raw.trim().trim('/')

    internal enum class SwzxRedirectAction {
        FOLLOW_GET,
        FOLLOW_SAME_METHOD,
        SESSION_EXPIRED,
        ABORT_CROSS_ORIGIN,
        ABORT_UNSAFE_POST_REDIRECT,
        INVALID,
    }

    companion object {
        private const val SWZX_HOST = "swzx.japt.com.cn"
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val SUCCESS_CODES = setOf(0, 200)
        // 本地中止重定向时的占位业务码：不能复用 302/401，否则会被误判为会话失效而触发写请求重放。
        private const val ABORTED_REQUEST_CODE = -1
        private val ENVELOPE_JSON = Json { ignoreUnknownKeys = true; isLenient = true }

        /**
         * 手动重定向决策（纯函数，供单测）：
         * - 登录失效/CAS 跳转 → SESSION_EXPIRED；
         * - 跨域 → 中止且不转发凭据；
         * - POST 只有登录握手的 301/302/303 可降级为同源 GET，其余 301/302/303/307/308 一律中止，绝不重放写请求；
         * - GET 仅跟随同源跳转。
         */
        internal fun decideRedirect(
            code: Int,
            currentMethod: String,
            resolvedUrl: String,
            allowPostRedirectAsGet: Boolean = false,
        ): SwzxRedirectAction {
            val raw = resolvedUrl.trim()
            if (raw.isBlank()) return SwzxRedirectAction.INVALID
            val normalized = upgradeSwzxHttps(raw)
            // Location 可能是相对路径（"/ydxg/..."）或协议相对地址（"//host/..."），必须基于受信门户地址解析后再判断同源；
            // 直接对相对地址调用 toHttpUrlOrNull 会得到 null，从而被误判为跨域。
            val absolute = normalized.toHttpUrlOrNull()?.toString()
                ?: (SchoolConfig.PORTAL_BASE.trimEnd('/') + "/").toHttpUrlOrNull()
                    ?.resolve(normalized)?.toString()
                ?: return SwzxRedirectAction.INVALID
            if (PortalWire.looksLikeCasLogin(absolute) || absolute.contains("shiro-cas", ignoreCase = true)) {
                return SwzxRedirectAction.SESSION_EXPIRED
            }
            if (!isSameOrigin(absolute, SchoolConfig.PORTAL_BASE)) {
                return SwzxRedirectAction.ABORT_CROSS_ORIGIN
            }
            if (currentMethod.equals("POST", ignoreCase = true)) {
                val canFollowAsGet = allowPostRedirectAsGet && code in setOf(301, 302, 303)
                return if (canFollowAsGet) SwzxRedirectAction.FOLLOW_GET
                else SwzxRedirectAction.ABORT_UNSAFE_POST_REDIRECT
            }
            return SwzxRedirectAction.FOLLOW_SAME_METHOD
        }

        /**
         * 严格同源判断：协议、主机（不区分大小写）、有效端口完全一致才视为同一来源。
         * 无法解析的地址一律视为跨域，避免把凭据发给未知目标。
         */
        internal fun isSameOrigin(targetUrl: String, originUrl: String): Boolean {
            val target = targetUrl.trim().toHttpUrlOrNull() ?: return false
            val origin = originUrl.trim().toHttpUrlOrNull() ?: return false
            return target.scheme.equals(origin.scheme, ignoreCase = true) &&
                target.host.equals(origin.host, ignoreCase = true) &&
                target.port == origin.port
        }

        /**
         * 构造发往任意一跳的请求头：只有目标与校园门户同源时才携带登录态头
         * （Authorization/loginUserId/loginUserOrgId）、Origin/Referer 及 CSRF 头。
         * Cookie 由 OkHttp CookieJar 按域匹配，不在此处手工注入。
         */
        internal fun buildHeadersForTarget(
            targetUrl: String,
            originUrl: String,
            contextPath: String,
            navigation: Boolean,
            userAgent: String,
            tokenId: String?,
            userId: String,
            orgId: String,
            csrfTimestamp: Long = 0L,
            csrfToken: String = "",
        ): Headers {
            val base = originUrl.trimEnd('/')
            val builder = Headers.Builder()
                .add("User-Agent", userAgent)
                .add(
                    "Accept",
                    if (navigation) "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
                    else "application/json, text/plain, */*",
                )
                .add("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            if (isSameOrigin(targetUrl, originUrl)) {
                builder.add("Referer", "$base/${contextPath.trim('/')}/")
                builder.add("Origin", base)
                if (!navigation) {
                    builder.add("X-Requested-With", "XMLHttpRequest")
                    builder.add("csrfTimestamp", csrfTimestamp.toString())
                    builder.add("csrfToken", csrfToken)
                }
                tokenId?.takeIf { it.isNotBlank() }?.let { builder.add("Authorization", it) }
                if (userId.isNotBlank()) builder.add("loginUserId", userId)
                if (orgId.isNotBlank()) builder.add("loginUserOrgId", orgId)
            }
            return builder.build()
        }

        /**
         * 统一响应包络判定（纯函数，供单测）：
         * - HTTP 必须为 2xx；HTML/空体/非 JSON 一律失败。
         * - 顶层 success、顶层 code、嵌套 meta.success/statusCode/code 中任一给出失败证据即失败；
         *   未知业务 code、未知/缺失 success 布尔值、缺 code 且缺 success 均不算成功证据。
         * - 失败时 data 必须为 null，避免调用方把错误对象当业务数据解析。
         * - 认证类 code（302/401/53000010）与登录失效文案归入 needsRelogin，其余为业务/服务失败。
         */
        internal fun parseEnvelope(body: String, httpCode: Int = 200): SwzxEnvelope {
            val trimmed = body.trimStart()
            if (trimmed.startsWith("<")) {
                return SwzxEnvelope(
                    success = false,
                    code = if (trimmed.contains("cas", ignoreCase = true)) 401 else httpCode,
                    message = "服务返回了网页而非数据（HTTP $httpCode）",
                    data = null,
                    httpCode = httpCode,
                )
            }
            if (trimmed.isBlank()) {
                return SwzxEnvelope(false, httpCode, "服务返回了空响应（HTTP $httpCode）", null, httpCode)
            }
            val obj = runCatching { ENVELOPE_JSON.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return SwzxEnvelope(false, httpCode, body.trim().take(120), null, httpCode)
            val meta = obj["meta"] as? JsonObject
            val topCodeEl: JsonElement? = obj["code"]
            val metaCodeEl: JsonElement? = meta?.get("statusCode") ?: meta?.get("code")
            val topCodeRaw = topCodeEl as? JsonPrimitive
            val metaCodeRaw = metaCodeEl as? JsonPrimitive
            val topCode = topCodeRaw?.contentOrNull?.trim()?.toIntOrNull()
            val metaCode = metaCodeRaw?.contentOrNull?.trim()?.toIntOrNull()
            val topCodeMalformed = topCodeEl != null && topCodeEl !is JsonNull && (topCodeRaw == null || topCode == null)
            val metaCodeMalformed = metaCodeEl != null && metaCodeEl !is JsonNull && (metaCodeRaw == null || metaCode == null)
            val topSuccess = parseFlexibleFlag(obj["success"])
            val metaSuccess = parseFlexibleFlag(meta?.get("success"))
            val msg = (obj["message"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: (obj["msg"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: (meta?.get("message") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: (meta?.get("msg") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: ""
            val authCodes = setOf(302, 401, 53000010)
            val code = when {
                topCode != null && topCode in authCodes -> topCode
                metaCode != null && metaCode in authCodes -> metaCode
                httpCode == 401 -> 401
                else -> topCode ?: metaCode ?: httpCode
            }
            val httpOk = httpCode in 200..299
            val positiveCode = (topCode != null && topCode in SUCCESS_CODES) ||
                (metaCode != null && metaCode in SUCCESS_CODES)
            val positiveFlag = topSuccess == true || metaSuccess == true
            val negativeFlag = topSuccess == false || metaSuccess == false
            val negativeCode = topCodeMalformed || metaCodeMalformed ||
                (topCode != null && topCode !in SUCCESS_CODES) ||
                (metaCode != null && metaCode !in SUCCESS_CODES)
            val success = httpOk && !negativeFlag && !negativeCode && (positiveFlag || positiveCode)
            // 顶层 data:null 不等同于“有数据”；否则 ensureSession 会把 JsonNull 误当成登录信息并提前结束。
            val data = if (!success) null else if (obj.containsKey("data")) obj["data"]?.takeIf { it !is JsonNull } else obj
            return SwzxEnvelope(
                success = success,
                code = code,
                message = msg,
                data = data,
                httpCode = httpCode,
            )
        }

        private fun parseFlexibleFlag(el: JsonElement?): Boolean? {
            val prim = el as? JsonPrimitive ?: return null
            if (prim is JsonNull) return null
            return when (prim.contentOrNull?.trim()?.lowercase()) {
                "true", "1" -> true
                "false", "0" -> false
                else -> null
            }
        }

        /** 将学校反代错误下发的 `http://swzx.japt.com.cn/...` 升级为 `https://swzx.japt.com.cn/...`。 */
        fun upgradeSwzxHttps(url: String): String {
            val trimmed = url.trim()
            if (!trimmed.startsWith("http://", ignoreCase = true)) return trimmed
            val rest = trimmed.substring("http://".length)
            val boundary = rest.getOrNull(SWZX_HOST.length)
            val isSwzxHost = rest.startsWith(SWZX_HOST, ignoreCase = true) &&
                (boundary == null || boundary == '/' || boundary == ':' || boundary == '?' || boundary == '#')
            return if (isSwzxHost) {
                "https://$rest"
            } else {
                trimmed
            }
        }
    }
}

private fun JsonElement.deepString(key: String): String? = when (this) {
    is JsonPrimitive -> contentOrNull
    is JsonObject -> (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        ?: (this[key] as? JsonObject)?.deepString(key)
        ?: (this["data"] as? JsonObject)?.deepString(key)
        ?: (this["user"] as? JsonObject)?.deepString(key)
    is JsonArray -> firstNotNullOfOrNull { it.deepString(key) }
}
