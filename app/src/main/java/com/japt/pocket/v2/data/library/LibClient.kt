package com.japt.pocket.v2.data.library

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.LibCookies
import com.japt.pocket.v2.core.network.LibHttp
import com.japt.pocket.v2.core.network.LibProbeHttp
import com.japt.pocket.v2.core.network.MemoryCookieJar
import com.japt.pocket.v2.core.network.AppUserAgent
import com.japt.pocket.v2.core.network.networkErrorOf
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.db.CachedSnapshot
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.portal.PortalClient
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.auth.appendCasTicket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LibClient @Inject constructor(
    @LibHttp private val http: OkHttpClient,
    @LibProbeHttp private val probeHttp: OkHttpClient,
    private val authSession: AuthSessionController,
    private val portalClient: PortalClient,
    @LibCookies private val cookieJar: MemoryCookieJar,
    private val uaHolder: AppUserAgent,
    private val cacheStore: EncryptedCacheStore,
) {
    @Volatile private var sessionReady = false
    @Volatile private var syncedCasVersion = -1L
    @Volatile private var currentLoansPath: String? = null
    @Volatile private var cachedHotKeywords: List<String> = emptyList()

    fun observeCachedLoans(): Flow<CachedSnapshot<LibLoansSnapshot>?> =
        cacheStore.observe(KEY_LOANS, LibLoansSnapshot.serializer())

    fun resetSession() {
        sessionReady = false
        syncedCasVersion = -1L
        currentLoansPath = null
        runCatching { cookieJar.clear() }
    }

    /**
     * 双源读取在借图书：
     * 1. 主链路走图书馆 OPAC（支持续借参数）；
     * 2. 若 OPAC 抓取失败或返回空，自动通过智慧门户原生 JSON 接口
     *    （`api/uppcard/library/currentBorrow` 与 `api/uppexcard/bookBorrow/getBookBorrow/`）交叉补全。
     */
    suspend fun currentLoans(): List<LibLoan> {
        val opacAttempt = runCatching {
            withSessionRetry {
                val space = fetch(SchoolConfig.LIBRARY_SPACE_PATH)
                requireAlive(space)
                val discovered = LibParser.internalPaths(space.body)
                val candidates = buildCandidates(currentLoansPath, discovered)
                var result: List<LibLoan> = emptyList()
                var confirmedAliveOrEmpty = LibParser.looksSignedIn(space.body) || LibParser.looksLikeEmptyResult(space.body)
                for (path in candidates) {
                    val fetched = if (path == SchoolConfig.LIBRARY_SPACE_PATH) space else fetch(path)
                    requireAlive(fetched)
                    if (LibParser.looksSignedIn(fetched.body) || LibParser.looksLikeEmptyResult(fetched.body)) {
                        confirmedAliveOrEmpty = true
                    }
                    val loans = LibParser.parseLoans(fetched.body, SchoolConfig.LIBRARY_BASE)
                    if (loans.isNotEmpty()) {
                        currentLoansPath = path
                        result = loans.sortedBy { it.urgencySortKey() }
                        break
                    }
                }
                result to confirmedAliveOrEmpty
            }
        }

        val (opacLoans, confirmed) = opacAttempt.getOrDefault(emptyList<LibLoan>() to false)
        if (opacLoans.isNotEmpty()) {
            cacheStore.put(KEY_LOANS, AuthKind.CAS, LibLoansSnapshot(opacLoans), LibLoansSnapshot.serializer())
            return opacLoans
        }

        // 双源互补：尝试智慧门户 JSON 接口（稳定且不依赖 OPAC JSP 表格）
        val portalLoans = fetchPortalLoansJson()
        if (portalLoans.isNotEmpty()) {
            val sorted = portalLoans.sortedBy { it.urgencySortKey() }
            cacheStore.put(KEY_LOANS, AuthKind.CAS, LibLoansSnapshot(sorted), LibLoansSnapshot.serializer())
            return sorted
        }

        opacAttempt.exceptionOrNull()?.let { err ->
            if (err is AppError.ReLoginRequired) throw err
            if (!confirmed) throw err
        }
        if (confirmed) {
            cacheStore.put(KEY_LOANS, AuthKind.CAS, LibLoansSnapshot(emptyList()), LibLoansSnapshot.serializer())
        }
        return emptyList()
    }

    private suspend fun fetchPortalLoansJson(): List<LibLoan> {
        val candidates = listOf(
            "api/uppcard/library/currentBorrow" to mapOf("pageNum" to "1", "pageSize" to "50"),
            "api/uppexcard/bookBorrow/getBookBorrow/" to emptyMap(),
        )
        for ((path, params) in candidates) {
            val env = runCatching { portalClient.get(path, params) }.getOrNull() ?: continue
            if (env.success && env.data != null) {
                val parsed = LibParser.parseJsonLoans(env.data.toString())
                if (parsed.isNotEmpty()) return parsed
            }
        }
        return emptyList()
    }

    /** 拉取学校图书馆 OPAC `/opac/hotsearch` 全校实时热搜词（免登录，会话内缓存）。 */
    suspend fun fetchHotKeywords(): List<String> = withContext(Dispatchers.IO) {
        if (cachedHotKeywords.isNotEmpty()) return@withContext cachedHotKeywords
        val fetched = runCatching { fetchUrl("${SchoolConfig.LIBRARY_BASE}/opac/hotsearch") }.getOrNull()
        val parsed = fetched?.body?.let { LibParser.parseHotSearchKeywords(it, limit = 10) }.orEmpty()
        if (parsed.isNotEmpty()) cachedHotKeywords = parsed
        parsed
    }

    suspend fun renew(loan: LibLoan): LibRenewResult = withSessionRetry {
        val attempts = mutableListOf<Triple<String, String, Map<String, String>>>()
        loan.renewUrl?.takeIf { it.isNotBlank() }?.let { url ->
            attempts += Triple("GET", url, emptyMap())
            attempts += Triple("POST", url, emptyMap())
        }
        val id = loan.renewArg?.takeIf { it.isNotBlank() } ?: loan.barcode.takeIf { it.isNotBlank() }
        if (id != null) {
            listOf("/opac/loan/renew", "/opac/reader/renew").forEach { path ->
                listOf("barcode", "loanid").forEach { param ->
                    attempts += Triple("POST", SchoolConfig.LIBRARY_BASE + path, mapOf(param to id))
                }
            }
        }
        for ((method, url, fields) in attempts) {
            val req = Request.Builder().url(url).headers(headers().build()).apply {
                if (method == "POST") {
                    post(FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build())
                } else {
                    get()
                }
            }.build()
            val (code, body) = try {
                http.newCall(req).execute().use { it.code to it.body?.string().orEmpty() }
            } catch (e: IOException) {
                throw networkErrorOf(url, e)
            }
            if (code == 401 || code == 403 || LibParser.looksLikeCasLogin("", body) || LibParser.looksLikeReaderLogin(body)) {
                sessionReady = false
                throw AppError.ReLoginRequired("图书馆会话已失效，请重新连接统一身份认证")
            }
            val parsed = LibParser.parseRenewResult(body, code)
            if (parsed.ok != null) return@withSessionRetry parsed
        }
        LibRenewResult(null, "未收到明确续借结果，请下拉刷新确认应还日期")
    }

    /** 诊断在借图书链路（不含任何 Cookie/票据，仅输出状态与解析摘要）。 */
    suspend fun diagnoseLoans(): String = withContext(Dispatchers.IO) {
        val sb = StringBuilder()
        sb.appendLine("== 图书馆在借诊断 ==")
        sb.appendLine("认证状态：${authSession.describeCasSessionForDiag()}")
        val sessionErr = runCatching { ensureSession(force = true) }.exceptionOrNull()
        if (sessionErr != null) {
            sb.appendLine("SSO 建会话失败：${sessionErr.message}")
            return@withContext sb.toString().trim()
        }
        sb.appendLine("SSO 建会话：成功")
        val space = runCatching { fetch(SchoolConfig.LIBRARY_SPACE_PATH) }.getOrElse {
            sb.appendLine("读者空间请求失败：${it.message}")
            return@withContext sb.toString().trim()
        }
        sb.appendLine("读者空间：HTTP ${space.code} 终址=${space.finalUrl.substringBefore('?')} 已登录标志=${LibParser.looksSignedIn(space.body)}")
        val discovered = LibParser.internalPaths(space.body)
        val candidates = buildCandidates(currentLoansPath, discovered)
        var firstInspect: Pair<String, String>? = null
        for (path in candidates.take(8)) {
            val fetched = runCatching {
                if (path == SchoolConfig.LIBRARY_SPACE_PATH) space else fetch(path)
            }.getOrNull()
            if (fetched == null) {
                sb.appendLine("  ERR  $path")
                continue
            }
            val loans = LibParser.parseLoans(fetched.body, SchoolConfig.LIBRARY_BASE)
            val emptyHint = LibParser.looksLikeEmptyResult(fetched.body)
            sb.appendLine("  ${fetched.code}  $path -> 在借=${loans.size} 空提示=$emptyHint")
            if (loans.isNotEmpty() || firstInspect == null) {
                firstInspect = path to LibParser.inspect(fetched.body, SchoolConfig.LIBRARY_BASE)
                if (loans.isNotEmpty()) break
            }
        }
        firstInspect?.let { (p, report) ->
            sb.appendLine()
            sb.appendLine("== 解析抽样 $p ==")
            sb.appendLine(report)
        }
        sb.toString().trim()
    }

    private suspend fun <T> withSessionRetry(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        val wasReady = sessionReady && syncedCasVersion == authSession.casSessionVersion.value
        ensureSession(force = false)
        try {
            block()
        } catch (e: AppError.ReLoginRequired) {
            if (!wasReady) throw e
            // 仅当使用旧图书馆会话被弹回登录页时，自动用当前 CAS TGT 重新换票再试一次
            ensureSession(force = true)
            block()
        }
    }

    suspend fun search(spec: LibSearchSpec): LibSearchPage = withContext(Dispatchers.IO) {
        val q = spec.keyword.trim()
        if (q.isEmpty()) return@withContext LibSearchPage(emptyList(), spec.page)
        val body = fetchAjax(searchUrl(spec)).body
        LibParser.parseSearchPage(body, SchoolConfig.LIBRARY_BASE, spec.page)
    }

    suspend fun browse(classNo: String, spec: LibSearchSpec): LibSearchPage =
        search(spec.copy(keyword = classNo, field = SearchField.CLASS))

    /**
     * 随机馆藏漫游（免登录）：
     * 从中图法热门大类中随机抽取一个分类、排序方式和页码拉取真实馆藏，并洗牌去重；
     * 若随机页超出该类目总页数则自动回落第 1 页，确保空搜索词时稳定展示随机图书。
     */
    suspend fun randomDiscovery(
        count: Int = 10,
        excludeCode: String? = null,
        random: kotlin.random.Random = kotlin.random.Random.Default,
    ): LibDiscoveryBatch = withContext(Dispatchers.IO) {
        val pool = DISCOVERY_CATEGORIES.filterNot { it.first == excludeCode }.ifEmpty { DISCOVERY_CATEGORIES }
        val (code, label) = pool[random.nextInt(pool.size)]
        val sortChoices = listOf(SortBy.LOANNUM, SortBy.PUBDATE, SortBy.RELEVANCE, SortBy.TITLE)
        val sort = sortChoices[random.nextInt(sortChoices.size)]
        val randomPage = random.nextInt(1, 7)

        var pickedCode = code
        var pickedLabel = label
        var hits = search(
            LibSearchSpec(
                keyword = code,
                field = SearchField.CLASS,
                sort = sort,
                onlyHolding = true,
                page = randomPage,
                rows = 20,
            ),
        ).hits

        if (hits.isEmpty() && randomPage > 1) {
            hits = search(
                LibSearchSpec(
                    keyword = code,
                    field = SearchField.CLASS,
                    sort = sort,
                    onlyHolding = true,
                    page = 1,
                    rows = 20,
                ),
            ).hits
        }

        if (hits.isEmpty()) {
            val fallback = DISCOVERY_CATEGORIES.first()
            pickedCode = fallback.first
            pickedLabel = fallback.second
            hits = search(
                LibSearchSpec(
                    keyword = fallback.first,
                    field = SearchField.CLASS,
                    sort = SortBy.LOANNUM,
                    onlyHolding = false,
                    page = 1,
                    rows = 20,
                ),
            ).hits
        }

        val uniqueShuffled = hits
            .distinctBy { it.bookRecno.ifBlank { it.title } }
            .shuffled(random)
            .take(count)

        LibDiscoveryBatch(
            categoryCode = pickedCode,
            categoryLabel = pickedLabel,
            hits = uniqueShuffled,
        )
    }

    suspend fun categories(parentId: String = "0"): List<LibCategory> = withContext(Dispatchers.IO) {
        val url = "${SchoolConfig.LIBRARY_BASE}/opac/browse/query?category=cls&id=${URLEncoder.encode(parentId, "UTF-8")}"
        LibParser.parseCategoryTree(fetchAjax(url).body)
    }

    suspend fun bookDetail(bookRecno: String): LibBookDetail = withContext(Dispatchers.IO) {
        val recno = bookRecno.trim()
        if (recno.isEmpty()) throw AppError.Parse("缺少书目记录号")
        val webUrl = "${SchoolConfig.LIBRARY_BASE}/opac/book/$recno"
        val page = fetchUrl(webUrl)
        val holdingRaw = runCatching {
            fetchAjax("${SchoolConfig.LIBRARY_BASE}/opac/api/holding/$recno?limitLibcodes=&isCluster=false").body
        }.getOrDefault("")
        val copies = LibParser.parseHolding(holdingRaw, recno)
        LibParser.parseBookDetail(page.body, recno, copies, webUrl)
    }

    private suspend fun ensureSession(force: Boolean) {
        val currentVersion = authSession.casSessionVersion.value
        if (sessionReady && !force && syncedCasVersion == currentVersion) return
        withContext(Dispatchers.IO) {
            if (force || syncedCasVersion != currentVersion) {
                sessionReady = false
                currentLoansPath = null
                cookieJar.clear()
            }
            val probe = try {
                probeHttp.newCall(
                    Request.Builder().url(SchoolConfig.LIBRARY_SSO_URL).headers(headers().build()).get().build(),
                ).execute().use { it.code to it.header("Location") }
            } catch (e: IOException) {
                throw networkErrorOf(SchoolConfig.LIBRARY_SSO_URL, e)
            }

            val service = LibParser.casServiceFromLocation(probe.second)
            if (service == null) {
                if (probe.first in 200..299 || LibParser.isInternalRedirect(probe.second)) {
                    syncedCasVersion = currentVersion
                    sessionReady = true
                    return@withContext
                }
                throw AppError.Parse("图书馆统一认证入口返回异常（HTTP ${probe.first}）")
            }

            val st = authSession.requireServiceTicket(service)
            val landed = fetchUrl(appendCasTicket(service, st))
            if (LibParser.looksLikeCasLogin(landed.finalUrl, landed.body)) {
                throw AppError.ReLoginRequired("图书馆未接受统一认证票据，请重新登录统一身份认证")
            }
            syncedCasVersion = currentVersion
            sessionReady = true
        }
    }

    private fun requireAlive(fetched: Fetched) {
        if (fetched.finalUrl.contains("lyuapServer/login", true) ||
            fetched.finalUrl.contains("/opac/reader/login", true)
        ) {
            sessionReady = false
            throw AppError.ReLoginRequired("图书馆会话已失效，请重新登录统一身份认证")
        }
        if (LibParser.looksSignedIn(fetched.body)) return
        if (LibParser.looksLikeCasLogin(fetched.finalUrl, fetched.body) || LibParser.looksLikeReaderLogin(fetched.body)) {
            sessionReady = false
            throw AppError.ReLoginRequired("图书馆会话已失效，请重新登录统一身份认证")
        }
    }

    private data class Fetched(val code: Int, val body: String, val finalUrl: String)

    private fun headers(): Headers.Builder = Headers.Builder()
        .add("User-Agent", uaHolder.resolveOrFallback())
        .add("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .add("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
        .add("Referer", SchoolConfig.LIBRARY_URL)

    private fun fetch(path: String): Fetched =
        fetchUrl(if (path.startsWith("http")) path else SchoolConfig.LIBRARY_BASE + path)

    private fun fetchUrl(url: String): Fetched {
        val req = Request.Builder().url(url).headers(headers().build()).get().build()
        return try {
            http.newCall(req).execute().use { Fetched(it.code, it.body?.string().orEmpty(), it.request.url.toString()) }
        } catch (e: IOException) {
            throw networkErrorOf(url, e)
        }
    }

    private fun fetchAjax(url: String): Fetched {
        val req = Request.Builder()
            .url(url)
            .headers(
                headers()
                    .set("Accept", "application/json, text/javascript, application/xml, text/xml, */*; q=0.01")
                    .add("X-Requested-With", "XMLHttpRequest")
                    .build(),
            )
            .get()
            .build()
        return try {
            http.newCall(req).execute().use { Fetched(it.code, it.body?.string().orEmpty(), it.request.url.toString()) }
        } catch (e: IOException) {
            throw networkErrorOf(url, e)
        }
    }

    private fun buildCandidates(cached: String?, discovered: List<String>): List<String> {
        val out = linkedSetOf<String>()
        cached?.let { out += it }
        val spaceTabPrefix = SchoolConfig.LIBRARY_SPACE_PATH + "?"
        val matched = discovered
            .filter { p -> LOAN_HINTS.any { p.contains(it, true) } }
            .filter { p -> BAD_PATHS.none { p.contains(it, true) } }
        matched.filter { it.startsWith(spaceTabPrefix) }.forEach { out += it }
        matched.filterNot { it.startsWith(spaceTabPrefix) }.forEach { out += it }
        CURRENT_CANDIDATES.forEach { out += it }
        return out.take(12)
    }

    companion object {
        const val KEY_LOANS = "lib_loans_v2"

        internal fun searchUrl(spec: LibSearchSpec): String {
            val params = mutableListOf<Pair<String, String>>()
            params += "q" to spec.keyword.trim()
            spec.field.way?.let { params += "searchWay" to it }
            params += "scWay" to spec.match.param
            params += "sortWay" to spec.sort.way
            params += "sortOrder" to if (spec.sort == SortBy.TITLE) "asc" else "desc"
            params += "rows" to spec.rows.toString()
            params += "page" to spec.page.toString()
            params += "isFacet" to "false"
            if (spec.onlyHolding) params += "hasholding" to "1"
            return SchoolConfig.LIBRARY_BASE + "/opac/search?" +
                params.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        }

        private val CURRENT_CANDIDATES = listOf(
            SchoolConfig.LIBRARY_SPACE_PATH + "?loanType=1&reservationType=1",
            SchoolConfig.LIBRARY_SPACE_PATH + "?loanType=1&reservationType=2",
            SchoolConfig.LIBRARY_SPACE_PATH + "?loanType=2&reservationType=1",
            "/opac/loan/currentLoanList",
            "/opac/loan/currentSpecLoanList",
            "/opac/loan/renewList",
            SchoolConfig.LIBRARY_SPACE_PATH,
        )
        private val LOAN_HINTS = listOf("loan", "borrow", "借阅", "在借", "currentloan")
        private val BAD_PATHS = listOf("login", "logout", "/opac/search", "/opac/reservation/", "/opac/recommend/", "/opac/media/", "/opac/special/")
        private val DISCOVERY_CATEGORIES = listOf(
            "I" to "I 文学",
            "T" to "T 工业技术",
            "K" to "K 历史地理",
            "F" to "F 经济",
            "H" to "H 语言文字",
            "B" to "B 哲学心理",
            "G" to "G 文化教育",
            "J" to "J 艺术",
            "C" to "C 社会科学",
            "D" to "D 政治法律",
            "O" to "O 数理科学",
            "R" to "R 医药卫生",
        )
    }
}
