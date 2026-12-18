package com.japt.pocket.v2.data.notice

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.WebHttp
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.nio.charset.Charset
import javax.inject.Inject
import javax.inject.Singleton

data class OfficialSearchPage(
    val keyword: String,
    val items: List<NoticeItem>,
    val total: Int,
    val pageIndex: Int,
    val hasMore: Boolean,
)

@Singleton
class NoticeRepository @Inject constructor(
    @WebHttp private val http: OkHttpClient,
    private val cacheStore: EncryptedCacheStore,
) {
    fun observeList(channelId: String): Flow<CachedSnapshot<NoticeListSnapshot>?> =
        cacheStore.observe(listKey(channelId), NoticeListSnapshot.serializer())

    fun observeReadIds(): Flow<Set<String>> =
        cacheStore.observe(KEY_READ_IDS, ReadNoticeIdsSnapshot.serializer()).map { it?.value?.ids.orEmpty() }

    suspend fun markRead(id: String) {
        if (id.isBlank()) return
        val existing = cacheStore.get(KEY_READ_IDS, ReadNoticeIdsSnapshot.serializer())?.value?.ids.orEmpty()
        if (id in existing) return
        cacheStore.put(KEY_READ_IDS, null, ReadNoticeIdsSnapshot(existing + id), ReadNoticeIdsSnapshot.serializer())
    }

    suspend fun markAllRead(ids: Collection<String>) {
        val clean = ids.filter { it.isNotBlank() }
        if (clean.isEmpty()) return
        val existing = cacheStore.get(KEY_READ_IDS, ReadNoticeIdsSnapshot.serializer())?.value?.ids.orEmpty()
        val merged = existing + clean
        if (merged.size == existing.size) return
        cacheStore.put(KEY_READ_IDS, null, ReadNoticeIdsSnapshot(merged), ReadNoticeIdsSnapshot.serializer())
    }

    suspend fun refreshChannel(channelId: String): List<NoticeItem> {
        val items = if (channelId == NOTICE_CHANNEL_ALL) {
            coroutineScope {
                val results = NOTICE_CHANNELS.map { ch ->
                    async { runCatching { fetchPage(ch.listUrl, ch).items } }
                }.awaitAll()
                val merged = results.mapNotNull { it.getOrNull() }
                    .flatten()
                    .sortedByDescending { it.dateKey }
                    .distinctBy { it.id }
                    .distinctBy { it.title.trim() }
                if (merged.isEmpty()) {
                    results.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
                }
                merged
            }
        } else {
            val channel = NOTICE_CHANNELS.firstOrNull { it.id == channelId }
                ?: throw AppError.Parse("未知公告栏目：$channelId")
            fetchPage(channel.listUrl, channel).items
        }
        if (items.isNotEmpty()) {
            cacheStore.put(listKey(channelId), null, NoticeListSnapshot(items), NoticeListSnapshot.serializer())
        }
        return items
    }

    suspend fun fetchDetail(url: String): NoticeDetail {
        val html = getHtml(url)
        return withContext(Dispatchers.Default) {
            NoticeParser.parseDetail(html, url)
        }
    }

    /** 原生下载公告内嵌图片字节（上限 4MB），供 Compose 直接渲染，无需跳转外部浏览器。 */
    suspend fun fetchImageBytes(url: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(url)
                .header("Referer", SchoolConfig.NOTICE_SITE)
                .get()
                .build()
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val len = r.body?.contentLength() ?: -1L
                if (len > 4 * 1024 * 1024L) return@use null
                r.body?.bytes()?.takeIf { it.isNotEmpty() && it.size <= 4 * 1024 * 1024 }
            }
        }.getOrNull()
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
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw AppError.Server(r.code, "官网全站搜索暂不可用（HTTP ${r.code}）")
                r.body?.string().orEmpty()
            }
        } catch (e: IOException) {
            throw AppError.Network("无法连接学校官网搜索服务：${e.message ?: e.javaClass.simpleName}", e)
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
            http.newCall(Request.Builder().url(url).get().build()).execute()
        } catch (e: IOException) {
            throw AppError.Network("无法连接学校官网：${e.message ?: e.javaClass.simpleName}", e)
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
        private const val KEY_READ_IDS = "notice_read_ids"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val searchJson = Json { ignoreUnknownKeys = true; isLenient = true }

        internal fun parseOfficialSearchResponse(
            raw: String,
            keyword: String,
            pageIndex: Int,
            pageSize: Int,
        ): OfficialSearchPage {
            val root = runCatching { searchJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                ?: throw AppError.Parse("官网搜索返回格式异常")
            val data = root["data"] as? JsonObject
            val pageObj = data?.get("page") as? JsonObject
            val total = (pageObj?.get("total") as? JsonPrimitive)?.intOrNull ?: 0
            val records = pageObj?.get("records") as? JsonArray ?: JsonArray(emptyList())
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
