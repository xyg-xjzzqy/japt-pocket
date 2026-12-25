package com.japt.pocket.v2.data.notice

import com.japt.pocket.v2.core.json.AppJson

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.WebHttp
import com.japt.pocket.v2.core.network.TransportFailure
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class OfficialSearchPage(
    val keyword: String,
    val items: List<NoticeItem>,
    val total: Int,
    val pageIndex: Int,
    val hasMore: Boolean,
)

/**
 * 公告专用客户端：不共享校园服务的 keep-alive 连接池，避免偶发选中已被官网关闭的连接。
 * 其余 DNS、超时、重试、限速与拦截器策略从共享客户端继承。
 */
internal fun newNoticeHttpClient(base: OkHttpClient): OkHttpClient = base.newBuilder()
    .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
    .build()

@Singleton
class NoticeRepository @Inject constructor(
    @WebHttp private val http: OkHttpClient,
    private val cacheStore: EncryptedCacheStore,
) {
    /**
     * 官网前端服务器的 keep-alive 连接经常在服务端静默失效。共享 OkHttp 连接池会反复选中
     * 这些已被对端关闭的连接，表现为列表偶发超时、正文刷新报 "unexpected end of stream"。
     * 公告请求量很小，禁用连接复用、按需新建连接更稳定；保留外层 IPv4 优先与瞬时故障重试。
     */
    private val client: OkHttpClient = newNoticeHttpClient(http)
    // 图片请求手动校验每一跳重定向，避免允许的学校主机把请求带到任意目标。
    private val imageClient: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    // 已读集在内存里合并后整体写回缓存；单条/全部已读可能并发，必须串行化读-改-写。
    private val readIdsMutex = Mutex()

    fun observeList(channelId: String): Flow<CachedSnapshot<NoticeListSnapshot>?> =
        cacheStore.observe(listKey(channelId), NoticeListSnapshot.serializer())

    fun observeReadIds(): Flow<Set<String>> =
        cacheStore.observe(KEY_READ_IDS, ReadNoticeIdsSnapshot.serializer()).map { it?.value?.ids.orEmpty() }

    suspend fun markRead(id: String) {
        if (id.isBlank()) return
        readIdsMutex.withLock {
            val existing = cacheStore.get(KEY_READ_IDS, ReadNoticeIdsSnapshot.serializer())?.value?.ids.orEmpty()
            if (id in existing) return@withLock
            cacheStore.put(KEY_READ_IDS, null, ReadNoticeIdsSnapshot(existing + id), ReadNoticeIdsSnapshot.serializer())
        }
    }

    suspend fun markAllRead(ids: Collection<String>) {
        val clean = ids.filter { it.isNotBlank() }
        if (clean.isEmpty()) return
        readIdsMutex.withLock {
            val existing = cacheStore.get(KEY_READ_IDS, ReadNoticeIdsSnapshot.serializer())?.value?.ids.orEmpty()
            val merged = existing + clean
            if (merged.size == existing.size) return@withLock
            cacheStore.put(KEY_READ_IDS, null, ReadNoticeIdsSnapshot(merged), ReadNoticeIdsSnapshot.serializer())
        }
    }

    suspend fun refreshChannel(channelId: String): List<NoticeItem> {
        val outcome = if (channelId == NOTICE_CHANNEL_ALL) {
            coroutineScope {
                val results = NOTICE_CHANNELS.map { ch ->
                    async { captureResult { fetchPage(ch.listUrl, ch).items } }
                }.awaitAll()
                NoticeRefreshPolicy.merge(NOTICE_CHANNELS.map { it.name }, results)
            }
        } else {
            val channel = NOTICE_CHANNELS.firstOrNull { it.id == channelId }
                ?: throw AppError.Parse("未知公告栏目：$channelId")
            NoticeRefreshPolicy.merge(
                listOf(channel.name),
                listOf(captureResult { fetchPage(channel.listUrl, channel).items }),
            )
        }
        return when (outcome) {
            is NoticeRefreshOutcome.Complete -> {
                // 只有全部栏目都成功且解析出非空列表才替换缓存；空结果按解析异常处理，失败/部分成功保留旧完整数据。
                if (NoticeRefreshPolicy.shouldReplaceCache(outcome)) {
                    cacheStore.put(
                        listKey(channelId),
                        null,
                        NoticeListSnapshot(outcome.items),
                        NoticeListSnapshot.serializer(),
                    )
                }
                outcome.items
            }
            is NoticeRefreshOutcome.Partial -> throw NoticeRefreshException(
                partialItems = outcome.items,
                failedChannels = outcome.failedChannels,
                cause = outcome.firstError,
            )
            is NoticeRefreshOutcome.Failed -> throw outcome.error
        }
    }

    suspend fun fetchDetail(url: String): NoticeDetail {
        val html = getHtml(url)
        val detail = withContext(Dispatchers.Default) {
            NoticeParser.parseDetail(html, url)
        }
        if (detail.rejectedReason.isNotBlank()) {
            throw AppError.Parse("返回内容不是公告正文（${detail.rejectedReason}），请稍后重试或改用浏览器打开原文")
        }
        return detail
    }

    private suspend fun <T> captureResult(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    /**
     * 原生下载公告内嵌图片字节（上限 16MB），供 Compose 直接渲染，无需跳转外部浏览器。
     * 学校官网新闻配图经常是未压缩的 1–6MB 原图，旧上限 4MB 会把正常配图直接判成加载失败。
     */
    suspend fun fetchImageBytes(url: String): ByteArray? = withContext(Dispatchers.IO) {
        try {
            val target = url.toHttpUrlOrNull() ?: return@withContext null
            if (!isAllowedNoticeImageUrl(target)) return@withContext null
            fetchAllowedImageBytes(target)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    private suspend fun fetchAllowedImageBytes(initial: HttpUrl): ByteArray? {
        var target = initial
        var redirects = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val request = Request.Builder()
                .url(target)
                .header("Referer", SchoolConfig.NOTICE_SITE)
                .get()
                .build()
            var next: HttpUrl? = null
            val bytes = imageClient.newCall(request).execute().use { response ->
                if (response.isRedirect) {
                    val location = response.header("Location") ?: return@use null
                    val resolved = target.resolve(location) ?: return@use null
                    if (!isAllowedNoticeImageUrl(resolved)) return@use null
                    next = resolved
                    return@use null
                }
                readBoundedImageBytes(response)
            }
            val redirectTarget = next
            if (redirectTarget != null) {
                if (redirects >= MAX_NOTICE_IMAGE_REDIRECTS) return null
                redirects++
                target = redirectTarget
                continue
            }
            return bytes
        }
    }

    private suspend fun readBoundedImageBytes(response: Response): ByteArray? {
        if (!response.isSuccessful) return null
        val body = response.body ?: return null
        val contentType = body.contentType() ?: return null
        if (!contentType.type.equals("image", ignoreCase = true)) return null
        val declaredLength = body.contentLength()
        if (declaredLength > MAX_NOTICE_IMAGE_BYTES) return null

        val out = ByteArrayOutputStream(8 * 1024)
        val buffer = ByteArray(8 * 1024)
        val source = body.source()
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            // chunked/gzip 的 contentLength 为 -1：每次最多读到“上限 + 1”，超限立即放弃且不整包缓存。
            val remaining = MAX_NOTICE_IMAGE_BYTES - total
            val maxToRead = minOf(buffer.size.toLong(), remaining + 1L).toInt()
            val read = source.read(buffer, 0, maxToRead)
            currentCoroutineContext().ensureActive()
            if (read == -1) break
            if (read == 0) continue
            total += read
            if (total > MAX_NOTICE_IMAGE_BYTES) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    /**
     * 调用学校官网（www.japt.com.cn）实时全站搜索引擎 JSON 接口（免登录，约 80ms 响应），
     * 可直接检索数千条官网历史通知、文件、招聘与公示。
     */
    suspend fun searchOfficialSite(
        keyword: String,
        pageIndex: Int = 0,
        pageSize: Int = 15,
    ): OfficialSearchPage = withContext(Dispatchers.IO) {
        val q = keyword.trim()
        if (q.isEmpty()) {
            return@withContext OfficialSearchPage("", emptyList(), 0, 0, false)
        }
        val payload = buildJsonObject {
            put("aliasName", "article_data,open_data")
            put("keyWord", q)
            put("showId", SchoolConfig.OFFICIAL_SEARCH_SHOW_ID)
            put("orderType", "date")
            put("searchType", "text")
            put("searchScope", "1")
            put("searchOperator", 1)
            put("searchDateType", "")
            put("auditing", buildJsonArray { add(JsonPrimitive("1")); add(JsonPrimitive("5")) })
            put("owner", SchoolConfig.OFFICIAL_SEARCH_OWNER)
            put("token", "tourist")
            put("urlPrefix", "/aop_component/")
            put(
                "filterTerm",
                buildJsonObject {
                    put("wbsourceid", buildJsonArray { add(JsonPrimitive("0")); add(JsonPrimitive("6")) })
                },
            )
            put(
                "page",
                buildJsonObject {
                    put("current", pageIndex)
                    put("size", pageSize)
                },
            )
            put("lang", "i18n_zh_CN")
        }.toString()

        val req = Request.Builder()
            .url(SchoolConfig.OFFICIAL_SEARCH_URL)
            .header("Authorization", "tourist")
            .header("owner", SchoolConfig.OFFICIAL_SEARCH_OWNER)
            .header("appId", "app-search")
            .header("Referer", "${SchoolConfig.NOTICE_SITE}/aop_views/search/modules/resultpc/soso.html")
            .post(payload.toRequestBody(JSON_MEDIA))
            .build()

        val raw = try {
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw AppError.Server(r.code, "官网全站搜索暂不可用（HTTP ${r.code}）")
                r.body?.string().orEmpty()
            }
        } catch (e: IOException) {
            throw AppError.Network("搜索学校官网失败：${TransportFailure.userReason(e)}", e)
        }

        parseOfficialSearchResponse(raw, q, pageIndex, pageSize)
    }

    private suspend fun fetchPage(url: String, channel: NoticeChannel): NoticePage {
        val html = getHtml(url)
        val page = NoticeParser.parseList(html, url, channel)
        if (page.isEmpty) throw AppError.Parse("该栏目页暂未能解析出公告列表")
        return page
    }

    private suspend fun getHtml(url: String): String = withContext(Dispatchers.IO) {
        val resp = try {
            client.newCall(Request.Builder().url(url).get().build()).execute()
        } catch (e: IOException) {
            throw AppError.Network("连接学校官网失败：${TransportFailure.userReason(e)}", e)
        }
        resp.use { r ->
            val bytes = r.body?.bytes() ?: ByteArray(0)
            if (!r.isSuccessful) throw AppError.Parse("官网返回 HTTP ${r.code}")
            if (bytes.isEmpty()) throw AppError.Parse("官网返回空响应")
            decode(bytes, r.header("Content-Type"))
        }
    }

    private fun listKey(channelId: String) = "notice_list_$channelId"

    companion object {
        internal const val KEY_READ_IDS = "notice_read_ids"
        internal const val MAX_NOTICE_IMAGE_BYTES = 16L * 1024 * 1024
        private const val MAX_NOTICE_IMAGE_REDIRECTS = 3
        private const val NOTICE_IMAGE_ROOT_DOMAIN = "japt.com.cn"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val searchJson = AppJson.Lenient

        /**
         * 公告正文图片只来自学校官网同域。允许 http/https（官网老文章会写死 http 图片地址），
         * 但拒绝任何校外主机、IP 字面量、伪造后缀域名以及非 http(s) 协议。
         */
        internal fun isAllowedNoticeImageUrl(url: HttpUrl): Boolean {
            val scheme = url.scheme.lowercase()
            if (scheme != "http" && scheme != "https") return false
            val host = url.host.lowercase()
            return host == NOTICE_IMAGE_ROOT_DOMAIN || host.endsWith(".$NOTICE_IMAGE_ROOT_DOMAIN")
        }

        internal fun parseOfficialSearchResponse(
            raw: String,
            keyword: String,
            pageIndex: Int,
            pageSize: Int,
        ): OfficialSearchPage {
            val root = runCatching { searchJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                ?: throw AppError.Parse("官网搜索返回格式异常")
            val data = root["data"] as? JsonObject
                ?: throw AppError.Parse("官网搜索返回缺少 data")
            val pageObj = data["page"] as? JsonObject
                ?: throw AppError.Parse("官网搜索返回缺少分页信息")
            val total = (pageObj["total"] as? JsonPrimitive)?.intOrNull
                ?: throw AppError.Parse("官网搜索返回缺少结果总数")
            val recordsEl = pageObj["records"]
            val records = when (recordsEl) {
                is JsonArray -> recordsEl
                // 真实零命中可能省略 records，但必须同时明确 total=0；其它类型/字段缺失一律按坏响应处理。
                null -> if (total == 0) JsonArray(emptyList()) else throw AppError.Parse("官网搜索返回缺少结果列表")
                else -> throw AppError.Parse("官网搜索结果列表格式异常")
            }
            val items = records.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                fun str(k: String) = (obj[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val rawTitle = stripHtmlHighlight(str("title"))
                val rawUrl = str("url")
                if (rawTitle.isBlank() || rawUrl.isBlank()) return@mapNotNull null
                val fullUrl = when {
                    rawUrl.startsWith("http://") || rawUrl.startsWith("https://") -> rawUrl
                    rawUrl.startsWith("//") -> "https:$rawUrl"
                    rawUrl.startsWith("/") -> "${SchoolConfig.NOTICE_SITE}$rawUrl"
                    else -> "${SchoolConfig.NOTICE_SITE}/$rawUrl"
                }
                val date = str("createDate").take(10)
                val id = str("id").ifBlank { fullUrl.hashCode().toString() }
                NoticeItem(
                    id = "search_$id",
                    title = rawTitle,
                    url = fullUrl,
                    date = date,
                    summary = stripHtmlHighlight(str("intro")),
                    channelId = "official_search",
                    channelName = str("columnName").ifBlank { "全站检索" },
                    source = str("source").ifBlank { "学校官网" },
                    pinned = ((obj["top"] as? JsonPrimitive)?.intOrNull ?: 0) > 0,
                )
            }
            val loadedSoFar = pageIndex * pageSize + items.size
            return OfficialSearchPage(
                keyword = keyword,
                items = items,
                total = total.coerceAtLeast(items.size),
                pageIndex = pageIndex,
                hasMore = items.isNotEmpty() && loadedSoFar < total,
            )
        }

        private fun stripHtmlHighlight(raw: String): String =
            raw.replace(Regex("<[^>]+>"), "")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace(Regex("\\s+"), " ")
                .trim()

        internal fun decode(bytes: ByteArray, contentType: String?): String {
            val fromHeader = charsetOf(contentType)
            val fromMeta = charsetOf(String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1))
            val preferred = fromHeader ?: fromMeta
            if (preferred != null) {
                runCatching { return String(bytes, Charset.forName(preferred)) }
            }
            val utf8 = String(bytes, Charsets.UTF_8)
            if (utf8.count { it == '\uFFFD' } <= 2) return utf8
            val gbk = runCatching { String(bytes, Charset.forName("GB18030")) }.getOrNull()
            return if (gbk != null && gbk.count { it == '\uFFFD' } < utf8.count { it == '\uFFFD' }) gbk else utf8
        }

        private fun charsetOf(header: String?): String? {
            if (header.isNullOrBlank()) return null
            return Regex("""charset\s*=\s*["']?\s*([A-Za-z0-9_\-]+)""", RegexOption.IGNORE_CASE)
                .find(header)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
        }
    }
}
