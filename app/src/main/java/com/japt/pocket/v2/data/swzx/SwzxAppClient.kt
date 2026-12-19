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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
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
                message.contains("请先登录") || message.contains("未登录")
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
    ): SwzxEnvelope = guarded(contextPath, relPath) {
        val ctx = sessionFor(contextPath)
        ensureSession(ctx, force = false)
        val first = getOnce(ctx, relPath, params)
        if (!first.needsRelogin) return@guarded first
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
    ): SwzxEnvelope = guarded(contextPath, relPath) {
        val ctx = sessionFor(contextPath)
        ensureSession(ctx, force = false)
        val first = postJsonOnce(ctx, relPath, bodyJson)
        if (!first.needsRelogin) return@guarded first
        ensureSession(ctx, force = true)
        val second = postJsonOnce(ctx, relPath, bodyJson)
        if (second.needsRelogin) {
            throw AppError.ReLoginRequired("校园业务会话已失效，请重新连接统一身份认证")
        }
        second
    }

    private fun sessionFor(contextPath: String): ContextSession {
        val normalized = normalizeContext(contextPath)
        return contexts.computeIfAbsent(normalized) { key ->
            val jar = MemoryCookieJar()
            val http = webHttp.newBuilder().cookieJar(jar).followRedirects(true).build()
            val probe = http.newBuilder().followRedirects(false).followSslRedirects(false).build()
            ContextSession(key, jar, http, probe)
        }
    }

    private suspend fun <T> guarded(contextPath: String, relPath: String, block: suspend () -> T): T {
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
                    .headers(baseHeaders(ctx, navigation = true))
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
                .headers(baseHeaders(ctx, navigation = true))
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
    ): SwzxEnvelope {
        var currentUrl = upgradeSwzxHttps(initialUrl)
        var currentMethod = method
        var currentBody = body
        repeat(6) {
            val reqBuilder = Request.Builder()
                .url(currentUrl)
                .headers(baseHeaders(ctx, navigation = navigation))
            if (currentMethod == "POST" && currentBody != null) {
                reqBuilder.post(currentBody)
            } else {
                reqBuilder.get()
            }
            ctx.probeHttp.newCall(reqBuilder.build()).execute().use { resp ->
                val loc = resp.header("Location")
                if (resp.code in REDIRECT_CODES && !loc.isNullOrBlank()) {
                    resp.body?.close()
                    val resolved = resp.request.url.resolve(loc)?.toString().orEmpty()
                    if (PortalWire.looksLikeCasLogin(resolved) || resolved.contains("shiro-cas")) {
                        return SwzxEnvelope(
                            success = false,
                            code = 302,
                            message = "会话已失效，需重新登录",
                            data = null,
                            httpCode = resp.code,
                        )
                    }
                    val upgraded = upgradeSwzxHttps(resolved)
                    if (upgraded.isBlank()) {
                        return SwzxEnvelope(false, resp.code, "无效跳转地址", null, resp.code)
                    }
                    currentUrl = upgraded
                    if (resp.code != 307 && resp.code != 308 && currentMethod == "POST") {
                        currentMethod = "GET"
                        currentBody = null
                    }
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

    private fun baseHeaders(ctx: ContextSession, navigation: Boolean): Headers {
        val now = System.currentTimeMillis()
        return Headers.Builder()
            .add("User-Agent", uaHolder.resolveOrFallback())
            .add(
                "Accept",
                if (navigation) "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
                else "application/json, text/plain, */*",
            )
            .add("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .add("Referer", "${SchoolConfig.PORTAL_BASE}/${ctx.contextPath}/")
            .add("Origin", SchoolConfig.PORTAL_BASE)
            .apply {
                if (!navigation) {
                    add("X-Requested-With", "XMLHttpRequest")
                    add("csrfTimestamp", now.toString())
                    add("csrfToken", PortalClient.csrfToken(now))
                }
                ctx.tokenId?.takeIf { it.isNotBlank() }?.let { add("Authorization", it) }
                if (ctx.userId.isNotBlank()) add("loginUserId", ctx.userId)
                if (ctx.orgId.isNotBlank()) add("loginUserOrgId", ctx.orgId)
            }
            .build()
    }

    private fun parseEnvelope(body: String, httpCode: Int): SwzxEnvelope {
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
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return SwzxEnvelope(false, httpCode, body.take(120), null, httpCode)
        val meta = obj["meta"] as? JsonObject
        val code = (obj["code"] as? JsonPrimitive)?.intOrNull
            ?: (meta?.get("statusCode") as? JsonPrimitive)?.intOrNull
            ?: httpCode
        val msg = (obj["message"] as? JsonPrimitive)?.contentOrNull
            ?: (obj["msg"] as? JsonPrimitive)?.contentOrNull
            ?: (meta?.get("message") as? JsonPrimitive)?.contentOrNull
            ?: ""
        val metaSuccess = (meta?.get("success") as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
        val success = when {
            metaSuccess != null -> metaSuccess
            code == 200 || code == 0 -> true
            else -> httpCode in 200..299 && obj["data"] != null && code !in setOf(302, 401, 403, 500)
        }
        return SwzxEnvelope(
            success = success,
            code = code,
            message = msg,
            data = obj["data"] ?: obj,
            httpCode = httpCode,
        )
    }

    private fun normalizeContext(raw: String): String = raw.trim().trim('/')

    companion object {
        private const val SWZX_HOST = "swzx.japt.com.cn"
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        /** 将学校反代错误下发的 `http://swzx.japt.com.cn/...` 升级为 `https://swzx.japt.com.cn/...`。 */
        fun upgradeSwzxHttps(url: String): String {
            val trimmed = url.trim()
            return when {
                trimmed.startsWith("http://$SWZX_HOST/", ignoreCase = true) ||
                    trimmed.equals("http://$SWZX_HOST", ignoreCase = true) ||
                    trimmed.startsWith("http://$SWZX_HOST:", ignoreCase = true) ->
                    "https://" + trimmed.removePrefix("http://").removePrefix("HTTP://")
                else -> trimmed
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
