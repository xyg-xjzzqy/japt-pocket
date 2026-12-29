package com.japt.pocket.v2.data.chat

import com.japt.pocket.v2.core.network.NetworkClientFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import okhttp3.ConnectionSpec
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class ControlPlaneRawResponse(
    val statusCode: Int,
    val body: String? = null,
    val etag: String? = null,
)

/**
 * 聊天专用 HTTPS 客户端。
 *
 * 只信任固定公钥指纹对应的那一张自签叶子证书，不复用任何校园服务 Cookie，
 * 也不接受系统根证书下的其他主机证书。
 */
@Singleton
class ChatClient @Inject constructor() {
    private val json = chatJson

    // 仅保存运行时还原的 HttpUrl，不把地址复制到日志、提示或序列化对象里。
    private val baseUrl: HttpUrl = ChatEndpoint.resolve()

    private fun endpoint(vararg segments: String): HttpUrl = baseUrl.newBuilder().apply {
        segments.forEach(::addPathSegment)
    }.build()

    private val expectedPin = Base64.getDecoder().decode(CERT_SHA256_BASE64)
    private val pinningTrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("聊天客户端不验证客户端证书")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("聊天服务器未提供证书")
            val digest = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
            if (!MessageDigest.isEqual(digest, expectedPin)) {
                throw CertificateException("聊天服务器证书指纹不匹配")
            }
            leaf.checkValidity()
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private val sslContext: SSLContext by lazy {
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(pinningTrustManager), null)
        }
    }

    private val client: OkHttpClient by lazy {
        NetworkClientFactory.sharedNewBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(16, TimeUnit.SECONDS)
            .sslSocketFactory(sslContext.socketFactory, pinningTrustManager)
            .connectionSpecs(listOf(ConnectionSpec.RESTRICTED_TLS))
            .retryOnConnectionFailure(false)
            .build()
    }

    private val mediaClient: OkHttpClient by lazy {
        client.newBuilder()
            .readTimeout(24, TimeUnit.SECONDS)
            .writeTimeout(24, TimeUnit.SECONDS)
            .callTimeout(36, TimeUnit.SECONDS)
            .build()
    }

    internal suspend fun applyAccess(
        studentId: String,
        deviceId: String,
        casTicket: String,
    ): ChatAccessResponse =
        withContext(Dispatchers.IO) {
            val body = json.encodeToString(
                ChatAccessRequest(studentId = studentId, deviceId = deviceId, casTicket = casTicket),
            )
                .toRequestBody(JSON_MEDIA)
            execute(
                Request.Builder()
                    .url(endpoint("api", "v1", "chat", "access", "apply"))
                    .post(body)
                    .build(),
            )
        }

    internal suspend fun accessStatus(
        studentId: String,
        deviceId: String,
        casTicket: String,
    ): ChatAccessResponse =
        withContext(Dispatchers.IO) {
            val body = json.encodeToString(
                ChatAccessRequest(studentId = studentId, deviceId = deviceId, casTicket = casTicket),
            )
                .toRequestBody(JSON_MEDIA)
            execute(
                Request.Builder()
                    .url(endpoint("api", "v1", "chat", "access", "status"))
                    .post(body)
                    .build(),
            )
        }

    internal suspend fun enterAccess(
        studentId: String,
        deviceId: String,
        casTicket: String,
    ): ChatLoginResponse =
        withContext(Dispatchers.IO) {
            val body = json.encodeToString(
                ChatAccessRequest(studentId = studentId, deviceId = deviceId, casTicket = casTicket),
            )
                .toRequestBody(JSON_MEDIA)
            execute(
                Request.Builder()
                    .url(endpoint("api", "v1", "chat", "access", "enter"))
                    .post(body)
                    .build(),
            )
        }

    internal suspend fun deleteAccount(studentId: String, casTicket: String): ChatOkResponse =
        withContext(Dispatchers.IO) {
            val body = json.encodeToString(
                ChatDeleteAccountRequest(studentId = studentId, casTicket = casTicket),
            ).toRequestBody(JSON_MEDIA)
            execute(
                Request.Builder()
                    .url(endpoint("api", "v1", "chat", "account", "delete"))
                    .post(body)
                    .build(),
            )
        }

    internal suspend fun listMessages(token: String, afterId: Long?, limit: Int): ChatMessagesResponse =
        withContext(Dispatchers.IO) {
            val url = endpoint("api", "v1", "chat", "messages").newBuilder().apply {
                if (afterId != null) addQueryParameter("after", afterId.toString())
                addQueryParameter("limit", limit.coerceIn(1, 100).toString())
            }.build()
            execute(
                Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build(),
            )
        }

    internal suspend fun sendMessage(
        token: String,
        text: String,
        clientId: String,
        replyToId: Long? = null,
        msgType: String = "text",
        mediaId: String? = null,
    ): ChatSendResponse =
        withContext(Dispatchers.IO) {
            val body = json.encodeToString(
                ChatSendRequest(
                    text = text,
                    clientId = clientId,
                    replyToId = replyToId,
                    msgType = msgType,
                    mediaId = mediaId,
                ),
            ).toRequestBody(JSON_MEDIA)
            execute(
                Request.Builder()
                    .url(endpoint("api", "v1", "chat", "messages"))
                    .header("Authorization", "Bearer $token")
                    .post(body)
                    .build(),
            )
        }

    internal suspend fun uploadMedia(
        token: String,
        bytes: ByteArray,
        mime: String,
        width: Int,
        height: Int,
        kind: String,
    ): ChatMediaUploadResponse =
        withContext(Dispatchers.IO) {
            val body = bytes.toRequestBody(mime.toMediaType())
            val request = Request.Builder()
                .url(endpoint("api", "v1", "chat", "media"))
                .header("Authorization", "Bearer $token")
                .header("X-Media-Kind", kind)
                .header("X-Media-Width", width.coerceAtLeast(0).toString())
                .header("X-Media-Height", height.coerceAtLeast(0).toString())
                .post(body)
                .build()
            mediaClient.newCall(request).execute().use { response ->
                parseResponse<ChatMediaUploadResponse>(response)
            }
        }

    internal suspend fun downloadMedia(
        token: String,
        mediaId: String,
    ): Pair<ByteArray, String> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(endpoint("api", "v1", "chat", "media", mediaId))
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            mediaClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val raw = response.body?.string().orEmpty()
                    val parsedError = runCatching { json.decodeFromString<ChatErrorResponse>(raw).error }.getOrNull()
                    val fallback = when (response.code) {
                        401 -> "聊天登录状态已失效，请在设置中重新开启"
                        404 -> "图片不存在或已过期"
                        else -> "图片加载失败"
                    }
                    throw ChatHttpException(response.code, parsedError?.takeIf { it.isNotBlank() } ?: fallback)
                }
                val bytes = response.body?.bytes() ?: ByteArray(0)
                if (bytes.isEmpty()) throw ChatHttpException(502, "图片内容为空")
                val mime = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
                    ?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
                bytes to mime
            }
        }

    internal suspend fun updateNickname(token: String, nickname: String): ChatUserResponse =
        withContext(Dispatchers.IO) {
            val body = json.encodeToString(ChatNicknameRequest(nickname = nickname)).toRequestBody(JSON_MEDIA)
            execute(
                Request.Builder()
                    .url(endpoint("api", "v1", "chat", "me"))
                    .header("Authorization", "Bearer $token")
                    .patch(body)
                    .build(),
            )
        }

    internal suspend fun updateAvatar(token: String, avatar: String): ChatUserResponse =
        withContext(Dispatchers.IO) {
            val body = json.encodeToString(ChatAvatarRequest(avatar = avatar)).toRequestBody(JSON_MEDIA)
            execute(
                Request.Builder()
                    .url(endpoint("api", "v1", "chat", "me"))
                    .header("Authorization", "Bearer $token")
                    .patch(body)
                    .build(),
            )
        }

    internal suspend fun recallMessage(token: String, messageId: Long): ChatSendResponse =
        withContext(Dispatchers.IO) {
            execute(
                Request.Builder()
                    .url(endpoint("api", "v1", "chat", "messages", messageId.toString(), "recall"))
                    .header("Authorization", "Bearer $token")
                    .post(ByteArray(0).toRequestBody(null))
                    .build(),
            )
        }

    internal suspend fun editMessage(token: String, messageId: Long, text: String): ChatSendResponse =
        withContext(Dispatchers.IO) {
            val body = json.encodeToString(ChatEditRequest(text = text)).toRequestBody(JSON_MEDIA)
            execute(
                Request.Builder()
                    .url(endpoint("api", "v1", "chat", "messages", messageId.toString(), "edit"))
                    .header("Authorization", "Bearer $token")
                    .post(body)
                    .build(),
            )
        }

    internal suspend fun toggleReaction(token: String, messageId: Long, emoji: String): ChatSendResponse =
        withContext(Dispatchers.IO) {
            val body = json.encodeToString(ChatReactionRequest(emoji = emoji)).toRequestBody(JSON_MEDIA)
            execute(
                Request.Builder()
                    .url(endpoint("api", "v1", "chat", "messages", messageId.toString(), "reactions"))
                    .header("Authorization", "Bearer $token")
                    .post(body)
                    .build(),
            )
        }

    internal suspend fun listUsers(token: String, userIds: Set<String>): ChatUsersResponse =
        withContext(Dispatchers.IO) {
            val url = endpoint("api", "v1", "chat", "users").newBuilder()
                .addQueryParameter("ids", userIds.joinToString(","))
                .build()
            execute(
                Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build(),
            )
        }

    suspend fun listServerExamClasses(query: String = ""): ServerExamClassesPayload =
        withContext(Dispatchers.IO) {
            val url = endpoint("api", "v1", "exams", "classes").newBuilder().apply {
                val q = query.trim()
                if (q.isNotEmpty()) addQueryParameter("q", q)
            }.build()
            val resp = execute<ServerExamClassesResponse>(
                Request.Builder()
                    .url(url)
                    .get()
                    .build(),
            )
            ServerExamClassesPayload(
                batch = resp.batch,
                classes = resp.classes,
            )
        }

    suspend fun queryServerExams(
        className: String,
        studentId: String = "",
    ): ServerExamQueryPayload =
        withContext(Dispatchers.IO) {
            val url = endpoint("api", "v1", "exams", "query").newBuilder()
                .addQueryParameter("className", className.trim())
                .apply {
                    val sid = studentId.trim()
                    if (sid.isNotEmpty()) addQueryParameter("studentId", sid)
                }
                .build()
            val resp = execute<ServerExamQueryResponse>(
                Request.Builder()
                    .url(url)
                    .get()
                    .build(),
            )
            ServerExamQueryPayload(
                batch = resp.batch,
                requestedClassName = resp.requestedClassName,
                matchedClassName = resp.matchedClassName,
                matchedClassKey = resp.matchedClassKey,
                matchedByStudentId = resp.matchedByStudentId,
                exams = resp.exams,
            )
        }

    suspend fun fetchActiveAnnouncements(): List<ServerAnnouncementDto> =
        withContext(Dispatchers.IO) {
            val url = endpoint("api", "v1", "announcements", "active")
            val resp = execute<ServerAnnouncementsResponse>(
                Request.Builder()
                    .url(url)
                    .get()
                    .build(),
            )
            resp.announcements
        }

    suspend fun fetchControlPlaneRaw(ifNoneMatch: String? = null): ControlPlaneRawResponse =
        withContext(Dispatchers.IO) {
            val reqBuilder = Request.Builder()
                .url(endpoint("api", "v1", "config", "control-plane"))
                .header("Accept", "application/json")
                .get()
            if (!ifNoneMatch.isNullOrBlank()) {
                reqBuilder.header("If-None-Match", ifNoneMatch)
            }
            client.newCall(reqBuilder.build()).execute().use { response ->
                val code = response.code
                val etag = response.header("ETag")
                val body = if (code == 200) response.body?.string() else null
                ControlPlaneRawResponse(statusCode = code, body = body, etag = etag)
            }
        }

    internal suspend fun logout(token: String): ChatOkResponse {
        val request = Request.Builder()
            .url(endpoint("api", "v1", "chat", "logout"))
            .header("Authorization", "Bearer $token")
            .post(ByteArray(0).toRequestBody(null))
            .build()
        // 注销可以被外层 2.5 秒超时真正取消：enqueue + invokeOnCancellation(call.cancel)，
        // 而不是在 IO 线程里执行不可中断的阻塞 Call.execute()。
        return awaitResponse(client, request) { response ->
            parseResponse<ChatOkResponse>(response)
        }
    }

    private inline fun <reified T : ChatEnvelope> execute(request: Request): T {
        return client.newCall(request).execute().use { response ->
            parseResponse<T>(response)
        }
    }

    private inline fun <reified T : ChatEnvelope> parseResponse(response: Response): T {
        val raw = response.body?.string().orEmpty()
        val payload = runCatching { json.decodeFromString<T>(raw) }.getOrNull()
        val fallback = when (response.code) {
            401 -> "聊天登录状态已失效，请在设置中重新开启"
            413 -> "消息内容过长"
            429 -> "请求过于频繁，请稍后再试"
            else -> "聊天服务器暂时不可用，请稍后重试"
        }
        if (payload == null) {
            val parsedError = runCatching { json.decodeFromString<ChatErrorResponse>(raw).error }.getOrNull()
            if (!response.isSuccessful) throw ChatHttpException(response.code, parsedError ?: fallback)
            throw ChatHttpException(response.code, parsedError ?: "聊天服务器返回的数据无法识别")
        }
        if (!response.isSuccessful || !payload.ok) {
            throw ChatHttpException(response.code, payload.error?.takeIf { it.isNotBlank() } ?: fallback)
        }
        return payload
    }

    private companion object {
        const val CERT_SHA256_BASE64 = "0PW15NF+IRMRKu/52CRAFaBxFeYIxcb2PhU20+RPG4I="
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}

/**
 * 可取消的异步 OkHttp 桥接。调用方协程取消时同步 call.cancel()，因此 withTimeout 可准时返回；
 * 解析仍在 OkHttp 回调线程完成，不占用挂起协程线程。
 */
internal suspend fun <T> awaitResponse(
    client: OkHttpClient,
    request: Request,
    parse: (Response) -> T,
): T = suspendCancellableCoroutine { continuation ->
    val call = client.newCall(request)
    continuation.invokeOnCancellation { runCatching { call.cancel() } }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            response.use { res ->
                val parsed = runCatching { parse(res) }
                if (!continuation.isActive) return@use
                parsed.fold(
                    onSuccess = { continuation.resume(it) },
                    onFailure = { continuation.resumeWithException(it) },
                )
            }
        }
    })
}
