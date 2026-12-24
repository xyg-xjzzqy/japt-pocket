package com.japt.pocket.v2.data.library

import com.japt.pocket.v2.core.security.AccountEpochGuard
import com.japt.pocket.v2.core.security.RequestOriginPolicy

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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    // syncedCasVersion 绑定的是“账号代次”，静默续签同一账号不会使业务结果失效；
    // syncedSessionVersion 单独跟踪底层 SSO/Cookie 会话，用于决定何时重建图书馆会话。
    @Volatile private var syncedCasVersion = -1L
    @Volatile private var syncedSessionVersion = -1L
    @Volatile private var currentLoansPath: String? = null
    @Volatile private var cachedHotKeywords: List<String> = emptyList()
    private val epochGuard = AccountEpochGuard<Long>()
    private val epochLock = Any()
    private val accountOpMutex = Mutex()
    private val sessionMutex = Mutex()

    /**
     * 共享的 @LibHttp 自动跟随重定向，且注册了 GET 瞬断重试拦截器。
     * 这里派生本地客户端：只读 GET 可重试，但重定向全部显式逐跳校验同源；
     * 单次发送客户端仅去掉传输层重试，GET 续借动作与一次性 CAS 票据都不会被自动重放。
     */
    private val readHttp: OkHttpClient by lazy {
        http.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
    }
    /**
     * 单次发送客户端：仅移除传输层 GET 自动重试拦截器，保留 CookieJar 会话代次绑定与 TLS 配置。
     * 仅供续借动作与一次性 CAS 票据回调使用；票据可能只能用一次，瞬断后重放只会得到失败页。
     */
    private val singleShotHttp: OkHttpClient by lazy {
        readHttp.newBuilder().apply {
            val kept = interceptors().filterNot { it.javaClass.simpleName.contains("TransportRetry") }
            interceptors().clear()
            interceptors().addAll(kept)
        }.build()
    }

    fun observeCachedLoans(): Flow<CachedSnapshot<LibLoansSnapshot>?> =
        cacheStore.observe(KEY_LOANS, LibLoansSnapshot.serializer())

    fun resetSession() {
        synchronized(epochLock) { epochGuard.reset(newEpoch = null, activeNow = false) }
        sessionReady = false
        syncedCasVersion = -1L
        syncedSessionVersion = -1L
        currentLoansPath = null
        runCatching { cookieJar.clear() }
    }

    private fun beginAccountOperation(): AccountEpochGuard.Token<Long> {
        val version = authSession.currentCasAccountEpoch()
        synchronized(epochLock) {
            val current = epochGuard.capture()
            return if (current.active && current.epoch == version) {
                current
            } else {
                epochGuard.reset(newEpoch = version, activeNow = true)
            }
        }
    }

    private fun ensureAccount(token: AccountEpochGuard.Token<Long>) {
        if (!epochGuard.isCurrent(token) || token.epoch != authSession.currentCasAccountEpoch()) {
            throw CancellationException("图书馆账号会话已变更，已丢弃旧请求结果")
        }
    }

    private fun isSessionSynced(accountVersion: Long): Boolean =
        sessionReady &&
            syncedCasVersion == accountVersion &&
            syncedSessionVersion == authSession.casSessionVersion.value

    /**
     * 双源读取在借图书：
     * 1. 主链路走图书馆 OPAC（支持续借参数）；
     * 2. 若 OPAC 抓取失败或返回空，自动通过智慧门户原生 JSON 接口
     *    （`api/uppcard/library/currentBorrow` 与 `api/uppexcard/bookBorrow/getBookBorrow/`）交叉补全。
     */
    suspend fun currentLoans(): List<LibLoan> {
        return withContext(Dispatchers.IO) {
            accountOpMutex.withLock {
                val token = beginAccountOperation()
                val accountVersion = token.epoch!!
                ensureSession(token, force = false)
                ensureAccount(token)
                val wasReady = isSessionSynced(accountVersion)

                var opac = OpacLoans(emptyList(), confirmed = false)
                var opacError: Throwable? = null
                try {
                    opac = try {
                        fetchOpacLoans(token)
                    } catch (e: AppError.ReLoginRequired) {
                        if (!wasReady) throw e
                        ensureAccount(token)
                        ensureSession(token, force = true)
                        ensureAccount(token)
                        fetchOpacLoans(token)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    opacError = e
                }

                ensureAccount(token)
                if (opac.loans.isNotEmpty()) {
                    cacheStore.put(
                        KEY_LOANS,
                        AuthKind.CAS,
                        LibLoansSnapshot(opac.loans, accountVersion),
                        LibLoansSnapshot.serializer(),
                    )
                    return@withLock opac.loans
                }

                // 双源互补：尝试智慧门户 JSON 接口（稳定且不依赖 OPAC JSP 表格）
                val portalLoans = fetchPortalLoansJson(token)
                ensureAccount(token)
                if (portalLoans.isNotEmpty()) {
                    val sorted = portalLoans.sortedBy { it.urgencySortKey() }
                    cacheStore.put(
                        KEY_LOANS,
                        AuthKind.CAS,
                        LibLoansSnapshot(sorted, accountVersion),
                        LibLoansSnapshot.serializer(),
                    )
                    return@withLock sorted
                }

                (opacError ?: opac.error)?.let { err ->
                    if (err is AppError.ReLoginRequired) throw err
                    if (!opac.confirmed) throw err
                }
                if (opac.confirmed) {
                    cacheStore.put(
                        KEY_LOANS,
                        AuthKind.CAS,
                        LibLoansSnapshot(emptyList(), accountVersion),
                        LibLoansSnapshot.serializer(),
                    )
                }
                emptyList()
            }
        }
    }

    private data class OpacLoans(
        val loans: List<LibLoan>,
        val confirmed: Boolean,
        val error: Throwable? = null,
    )

    /** OPAC 在借主链路；单个候选路径 404/5xx 只记为失败候选，不把失败误写成“空在借”。 */
    private suspend fun fetchOpacLoans(token: AccountEpochGuard.Token<Long>): OpacLoans {
        var confirmed = false
        var lastError: Throwable? = null
        val space = fetch(SchoolConfig.LIBRARY_SPACE_PATH, token)
        ensureAccount(token)
        requireAlive(space)
        if (space.code !in 200..299) {
            throw AppError.Server(space.code, "图书馆在借查询返回 HTTP ${space.code}")
        }
        val discovered = LibParser.internalPaths(space.body)
        val candidates = buildCandidates(currentLoansPath, discovered)
        // 仅明确的空结果提示才算“确认无在借”；已登录页眉不能证明列表请求成功，
        // 否则候选端点断网/500 时会把旧缓存误覆盖为空列表。
        confirmed = LibParser.looksLikeEmptyResult(space.body)
        for (path in candidates) {
            val fetched = if (path == SchoolConfig.LIBRARY_SPACE_PATH) {
                space
            } else {
                try {
                    fetch(path, token)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (lastError == null) lastError = e
                    continue
                }
            }
            ensureAccount(token)
            requireAlive(fetched)
            if (fetched.code !in 200..299) {
                if (lastError == null) {
                    lastError = AppError.Server(fetched.code, "图书馆在借查询返回 HTTP ${fetched.code}")
                }
                continue
            }
            if (LibParser.looksLikeEmptyResult(fetched.body)) {
                confirmed = true
            }
            val loans = LibParser.parseLoans(fetched.body, SchoolConfig.LIBRARY_BASE)
            if (loans.isNotEmpty()) {
                currentLoansPath = path
                return OpacLoans(loans.sortedBy { it.urgencySortKey() }, confirmed = true)
            }
        }
        return OpacLoans(emptyList(), confirmed, lastError)
    }

    private suspend fun fetchPortalLoansJson(token: AccountEpochGuard.Token<Long>): List<LibLoan> {
        val candidates = listOf(
            "api/uppcard/library/currentBorrow" to mapOf("pageNum" to "1", "pageSize" to "50"),
            "api/uppexcard/bookBorrow/getBookBorrow/" to emptyMap(),
        )
        for ((path, params) in candidates) {
            ensureAccount(token)
            val env = try {
                portalClient.get(path, params)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                continue
            }
            ensureAccount(token)
            if (env.success && env.data != null) {
                val parsed = LibParser.parseJsonLoans(env.data.toString())
                ensureAccount(token)
                if (parsed.isNotEmpty()) return parsed
            }
        }
        return emptyList()
    }

    /** 拉取学校图书馆 OPAC `/opac/hotsearch` 全校实时热搜词（免登录，会话内缓存）。 */
    suspend fun fetchHotKeywords(): List<String> = withContext(Dispatchers.IO) {
        if (cachedHotKeywords.isNotEmpty()) return@withContext cachedHotKeywords
        val fetched = try {
            fetchUrl("${SchoolConfig.LIBRARY_BASE}/opac/hotsearch")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        val parsed = fetched?.body?.let { LibParser.parseHotSearchKeywords(it, limit = 10) }.orEmpty()
        if (parsed.isNotEmpty()) cachedHotKeywords = parsed
        parsed
    }

    /**
     * 续借为非幂等写操作：只发送一次确定请求，不做任何网络/会话/端点自动重试。
     * 超时、断线、登录态失效或无法识别的响应都返回 ok=null 的待核对结果。
     */
    suspend fun renew(loan: LibLoan): LibRenewResult = withContext(Dispatchers.IO) {
        accountOpMutex.withLock {
            val token = beginAccountOperation()
            ensureAccount(token)
            val plan = LibRequestPolicy.renewPlan(loan, SchoolConfig.LIBRARY_BASE)
            if (plan == null) {
                if (!loan.renewUrl.isNullOrBlank()) {
                    throw AppError.Business("续借链接不属于图书馆站点，已拒绝发送")
                }
                return@withLock LibRenewResult(null, "缺少有效的续借标识，请刷新在借列表后重试")
            }
            ensureSession(token, force = false)
            ensureAccount(token)
            sendRenewOnce(plan, token)
        }
    }

    /** 诊断在借图书链路（不含任何 Cookie/票据，仅输出状态与解析摘要）。 */
    suspend fun diagnoseLoans(): String = withContext(Dispatchers.IO) {
        accountOpMutex.withLock {
            val token = beginAccountOperation()
            val sb = StringBuilder()
            sb.appendLine("== 图书馆在借诊断 ==")
            sb.appendLine("认证状态：${authSession.describeCasSessionForDiag()}")
            val sessionErr = try {
                ensureSession(token, force = true)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                e
            }
            if (sessionErr != null) {
                sb.appendLine("SSO 建会话失败：${sessionErr.message}")
                return@withLock sb.toString().trim()
            }
            sb.appendLine("SSO 建会话：成功")
            val space = try {
                fetch(SchoolConfig.LIBRARY_SPACE_PATH, token)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                sb.appendLine("读者空间请求失败：${e.message}")
                return@withLock sb.toString().trim()
            }
            sb.appendLine("读者空间：HTTP ${space.code} 终址=${space.finalUrl.substringBefore('?')} 已登录标志=${LibParser.looksSignedIn(space.body)}")
            val discovered = LibParser.internalPaths(space.body)
            val candidates = buildCandidates(currentLoansPath, discovered)
            var firstInspect: Pair<String, String>? = null
            for (path in candidates.take(8)) {
                ensureAccount(token)
                val fetched = try {
                    if (path == SchoolConfig.LIBRARY_SPACE_PATH) space else fetch(path, token)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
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
            ensureAccount(token)
            sb.toString().trim()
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
        val holdingRaw = try {
            fetchAjax("${SchoolConfig.LIBRARY_BASE}/opac/api/holding/$recno?limitLibcodes=&isCluster=false").body
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            ""
        }
        val copies = LibParser.parseHolding(holdingRaw, recno)
        LibParser.parseBookDetail(page.body, recno, copies, webUrl)
    }

    /**
     * 读取官方预约 / 预借 / 借书易页面并解析为 Compose 可绘制的原生表单。
     * 这里全部是只读 GET；真正会修改借阅状态的请求只在 submitBorrowForm 中单次发送。
     */
    suspend fun loadBorrowPage(bookRecno: String, kind: LibBorrowKind): LibBorrowPage =
        withContext(Dispatchers.IO) {
            val recno = bookRecno.trim()
            if (!recno.matches(Regex("[A-Za-z0-9_-]{1,40}"))) throw AppError.Parse("书目记录号格式无效")
            accountOpMutex.withLock {
                val token = beginAccountOperation()
                ensureSession(token, force = false)
                ensureAccount(token)
                val html = when (kind) {
                    LibBorrowKind.EXPRESS -> {
                        val page = fetch("/opac/reader/expressLoan/list?bookrecno=$recno", token)
                        requireAlive(page)
                        ensureAccount(token)
                        if (page.code !in 200..299) throw AppError.Parse("借书易页面返回异常（HTTP ${page.code}）")
                        page.body
                    }
                    LibBorrowKind.RESERVATION, LibBorrowKind.PRELEND -> {
                        val book = fetch("/opac/book/$recno", token)
                        requireAlive(book)
                        ensureAccount(token)
                        if (book.code !in 200..299) throw AppError.Parse("图书详情返回异常（HTTP ${book.code}）")
                        // 官方图书详情页的“预借”入口会回退到预约分馆下拉框，并用 simp=1 打开
                        // 预借页。账号未单独配置预借分馆时，仍可走官方这个兼容入口。
                        val candidates = LibraryActionParser.borrowLibraryCandidates(book.body, kind)
                        if (candidates.isEmpty()) {
                            return@withLock LibBorrowPage.Unavailable(
                                kind,
                                if (kind == LibBorrowKind.RESERVATION) {
                                    "当前账号没有可用的预约分馆，暂时不能在线预约。"
                                } else {
                                    "当前账号尚未配置可用的预借分馆，暂时不能在线预借。"
                                },
                            )
                        }
                        var resultBody: String? = null
                        for ((libCode, usingReservationFallback) in candidates) {
                            val path = if (kind == LibBorrowKind.RESERVATION) {
                                "/opac/reservation/canReservationList/${encodePath(libCode)}/$recno"
                            } else {
                                "/opac/prelend/canPrelendList/${encodePath(libCode)}/$recno" +
                                    if (usingReservationFallback) "?simp=1" else ""
                            }
                            val page = fetch(path, token)
                            requireAlive(page)
                            ensureAccount(token)
                            if (page.code !in 200..299) throw AppError.Parse("${kind.label}页面返回异常（HTTP ${page.code}）")
                            resultBody = page.body
                            if (kind == LibBorrowKind.RESERVATION || candidates.size == 1) break
                            val parsed = LibraryActionParser.parseForm(page.body, kind)
                            if (parsed !is LibBorrowPage.Unavailable) break
                            if (parsed.message != LibraryActionParser.PRELEND_BRANCH_UNAVAILABLE) break
                        }
                        resultBody ?: return@withLock LibBorrowPage.Unavailable(kind, "图书馆未返回可办理的页面")
                    }
                }
                val result = if (kind == LibBorrowKind.EXPRESS) {
                    LibraryActionParser.parseExpress(html)
                } else {
                    LibraryActionParser.parseForm(html, kind)
                }
                ensureAccount(token)
                result
            }
        }

    /**
     * 用户选择借书易复本后，由官方页面自己的 GET 动作把该复本放入借书车，
     * 再解析返回的确认表单。该 GET 有副作用，所以只允许一次点击触发且不自动重试。
     */
    suspend fun prepareExpressTrolley(bookRecno: String, barcode: String): LibBorrowPage =
        withContext(Dispatchers.IO) {
            val recno = bookRecno.trim()
            val safeBarcode = barcode.trim()
            if (!recno.matches(Regex("[A-Za-z0-9_-]{1,40}"))) throw AppError.Parse("书目记录号格式无效")
            if (safeBarcode.isEmpty() || safeBarcode.length > 80 || safeBarcode.any { it.isControlChar() }) {
                throw AppError.Parse("复本条码格式无效")
            }
            accountOpMutex.withLock {
                val token = beginAccountOperation()
                ensureSession(token, force = false)
                ensureAccount(token)
                val page = try {
                    fetch(
                        "/opac/reader/expressLoan/trolley?barcode=${URLEncoder.encode(safeBarcode, "UTF-8")}&number=1",
                        token,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AppError.Network) {
                    ensureAccount(token)
                    return@withLock LibBorrowPage.Unavailable(
                        LibBorrowKind.EXPRESS,
                        "网络中断，无法确认复本是否已加入借书车。请先到图书馆“借书车”核对，避免重复添加。",
                    )
                }
                requireAlive(page)
                ensureAccount(token)
                if (page.code !in 200..299) throw AppError.Parse("借书车返回异常（HTTP ${page.code}）")
                val form = LibraryActionParser.parseForm(page.body, LibBorrowKind.EXPRESS)
                ensureAccount(token)
                form
            }
        }

    /**
     * 一次性提交原生表单。仅允许向图书馆同源地址 POST；网络中断或页面没有明确结论时
     * 返回 Pending，让用户先核对结果，绝不自动重放。
     */
    suspend fun submitBorrowForm(
        form: LibBorrowPage.Form,
        values: Map<String, String>,
    ): LibActionResult = withContext(Dispatchers.IO) {
        if (!form.method.equals("POST", ignoreCase = true)) {
            throw AppError.Parse("图书馆返回了不支持的提交方式，已停止办理")
        }
        val resolved = RequestOriginPolicy.resolveRedirect(
            SchoolConfig.LIBRARY_BASE.trimEnd('/') + "/",
            form.actionUrl,
        )
        if (!resolved.canFollowSameOrigin) {
            throw AppError.Parse("图书馆表单提交地址不属于本站，已拒绝发送")
        }
        val actionUrl = resolved.nextUrl
            ?: throw AppError.Parse("图书馆表单缺少提交地址，已停止办理")
        LibraryActionParser.submissionError(form, values)?.let { problem ->
            throw AppError.Parse("$problem，已停止提交")
        }
        val payload = LibraryActionParser.buildSubmissionPayload(form, values)
        accountOpMutex.withLock {
            val token = beginAccountOperation()
            ensureSession(token, force = false)
            ensureAccount(token)
            val body = FormBody.Builder().apply {
                payload.forEach { (key, value) -> add(key, value) }
                if (form.kind == LibBorrowKind.RESERVATION &&
                    isBlank(payload["cancelDate"])
                ) {
                    payload["currentCancelDate"]?.takeIf { it.isNotBlank() }?.let { add("cancelDate", it) }
                }
            }.build()
            val request = Request.Builder()
                .url(actionUrl)
                .headers(headers().build())
                .post(body)
                .build()
            val response = try {
                singleShotHttp.newCall(request).execute()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                ensureAccount(token)
                return@withLock LibActionResult.Pending(
                    "请求可能已送达，但网络中断，无法确认图书馆是否受理。请先到“我的图书馆”核对，不要立即重复提交。",
                )
            }
            val code: Int
            val responseBody: String
            val location: String?
            try {
                code = response.code
                location = response.header("Location")
                responseBody = response.body?.string().orEmpty()
            } catch (e: IOException) {
                ensureAccount(token)
                return@withLock LibActionResult.Pending(
                    "图书馆已响应，但结果页面没有传完。请先到“我的图书馆”核对，不要立即重复提交。",
                )
            } finally {
                response.close()
            }
            ensureAccount(token)
            if (code == 401 || code == 403 ||
                LibParser.looksLikeCasLogin(actionUrl, responseBody) ||
                LibParser.looksLikeReaderLogin(responseBody)
            ) {
                sessionReady = false
                throw AppError.ReLoginRequired("图书馆会话已失效，请重新登录统一身份认证")
            }
            if (code in REDIRECT_CODES) {
                // 写请求已经发出且服务器已响应；不重发 POST。仅对同源结果页做一次只读 GET。
                val target = location?.let { RequestOriginPolicy.resolveRedirect(actionUrl, it) }
                val next = target?.takeIf { it.canFollowSameOrigin }?.nextUrl
                if (next == null) {
                    return@withLock LibActionResult.Pending(
                        "图书馆已接受请求，但结果页无法在应用内确认。请到“我的图书馆”核对是否办理成功。",
                    )
                }
                val resultPage = try {
                    fetch(next, token)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AppError.Network) {
                    ensureAccount(token)
                    return@withLock LibActionResult.Pending(
                        "请求已提交，但结果页暂时无法打开。请到“我的图书馆”核对是否办理成功。",
                    )
                }
                requireAlive(resultPage)
                ensureAccount(token)
                return@withLock LibraryActionParser.parseOutcome(resultPage.body, resultPage.code)
            }
            LibraryActionParser.parseOutcome(responseBody, code)
        }
    }

    private fun isBlank(value: String?): Boolean = value.isNullOrBlank()

    private fun encodePath(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun Char.isControlChar(): Boolean = this.code < 0x20 || this.code == 0x7f

    private suspend fun ensureSession(token: AccountEpochGuard.Token<Long>, force: Boolean) {
        ensureAccount(token)
        val expectedVersion = token.epoch!!
        if (!force && isSessionSynced(expectedVersion)) return
        sessionMutex.withLock {
            ensureAccount(token)
            if (!force && isSessionSynced(expectedVersion)) return@withLock
            val currentSessionVersion = authSession.casSessionVersion.value
            if (force || !sessionReady || syncedCasVersion != expectedVersion || syncedSessionVersion != currentSessionVersion) {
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
            ensureAccount(token)

            val service = LibParser.casServiceFromLocation(probe.second)
            if (service == null) {
                if (probe.first in 200..299) {
                    ensureAccount(token)
                    syncedCasVersion = expectedVersion
                    syncedSessionVersion = authSession.casSessionVersion.value
                    sessionReady = true
                    return@withLock
                }
                val internal = RequestOriginPolicy.resolveRedirect(SchoolConfig.LIBRARY_SSO_URL, probe.second)
                if (probe.first in REDIRECT_CODES && internal.canFollowSameOrigin &&
                    LibParser.isInternalRedirect(probe.second)
                ) {
                    ensureAccount(token)
                    syncedCasVersion = expectedVersion
                    syncedSessionVersion = authSession.casSessionVersion.value
                    sessionReady = true
                    return@withLock
                }
                if (probe.first in REDIRECT_CODES && probe.second != null) {
                    throw AppError.Parse("图书馆统一认证入口跳转到了站外或无效地址，已拒绝继续")
                }
                throw AppError.Parse("图书馆统一认证入口返回异常（HTTP ${probe.first}）")
            }
            if (!RequestOriginPolicy.isSameOrigin(SchoolConfig.LIBRARY_BASE, service)) {
                throw AppError.Parse("图书馆统一认证回调地址不属于图书馆站点，已拒绝发送票据")
            }
            ensureAccount(token)

            val st = authSession.requireServiceTicket(service)
            ensureAccount(token)
            val landed = fetchUrl(appendCasTicket(service, st), token, singleShotHttp)
            ensureAccount(token)
            if (landed.code in REDIRECT_CODES ||
                LibParser.looksLikeCasLogin(landed.finalUrl, landed.body) ||
                LibParser.looksLikeReaderLogin(landed.body)
            ) {
                sessionReady = false
                throw AppError.ReLoginRequired("图书馆未接受统一认证票据，请重新登录统一身份认证")
            }
            if (landed.code !in 200..299) {
                throw AppError.Parse("图书馆统一认证回调返回异常（HTTP ${landed.code}）")
            }
            ensureAccount(token)
            syncedCasVersion = expectedVersion
            syncedSessionVersion = authSession.casSessionVersion.value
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

    private fun fetch(path: String, token: AccountEpochGuard.Token<Long>? = null): Fetched {
        val resolved = RequestOriginPolicy.resolveRedirect(
            SchoolConfig.LIBRARY_BASE.trimEnd('/') + "/",
            path,
        )
        if (!resolved.canFollowSameOrigin) {
            throw AppError.Parse("图书馆返回了站外或无效地址，已拒绝访问")
        }
        return fetchUrl(resolved.nextUrl!!, token)
    }

    private fun fetchUrl(
        url: String,
        token: AccountEpochGuard.Token<Long>? = null,
        client: OkHttpClient = readHttp,
    ): Fetched {
        if (!RequestOriginPolicy.isSameOrigin(SchoolConfig.LIBRARY_BASE, url)) {
            throw AppError.Parse("请求地址不属于图书馆站点，已拒绝发送")
        }
        val req = Request.Builder().url(url).headers(headers().build()).get().build()
        return executeManualGet(client, req, token)
    }

    /** 只读 GET：由本地客户端负责同源逐跳校验；跨域 Location 原样返回给调用方，不携带凭据继续。 */
    private fun executeManualGet(
        client: OkHttpClient,
        initial: Request,
        token: AccountEpochGuard.Token<Long>?,
    ): Fetched {
        var currentUrl = initial.url.toString()
        var hops = 0
        while (true) {
            token?.let(::ensureAccount)
            val req = initial.newBuilder().url(currentUrl).get().build()
            val response = try {
                client.newCall(req).execute()
            } catch (e: IOException) {
                token?.let(::ensureAccount)
                throw networkErrorOf(currentUrl, e)
            }
            val code: Int
            val location: String?
            try {
                token?.let(::ensureAccount)
                code = response.code
                location = response.header("Location")
            } catch (e: Throwable) {
                response.close()
                throw e
            }
            if (code in REDIRECT_CODES && location != null) {
                response.close()
                if (hops >= MAX_REDIRECTS) return Fetched(code, "", currentUrl)
                val resolution = RequestOriginPolicy.resolveRedirect(currentUrl, location)
                if (!resolution.canFollowSameOrigin) return Fetched(code, "", currentUrl)
                currentUrl = resolution.nextUrl!!
                hops += 1
                continue
            }
            val body = try {
                response.body?.string().orEmpty()
            } catch (e: IOException) {
                throw networkErrorOf(currentUrl, e)
            } finally {
                response.close()
            }
            token?.let(::ensureAccount)
            return Fetched(code, body, currentUrl)
        }
    }

    private fun fetchAjax(url: String): Fetched {
        if (!RequestOriginPolicy.isSameOrigin(SchoolConfig.LIBRARY_BASE, url)) {
            throw AppError.Parse("请求地址不属于图书馆站点，已拒绝发送")
        }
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
        return executeManualGet(readHttp, req, token = null)
    }

    /**
     * 续借写请求只执行一次。仅 GET 动作允许跟随不重复的同源结果跳转；POST 的任何 3xx 都不改写方法重发。
     */
    private suspend fun sendRenewOnce(
        plan: LibRenewPlan,
        token: AccountEpochGuard.Token<Long>,
    ): LibRenewResult {
        val form = FormBody.Builder().apply {
            plan.fields.forEach { (k, v) -> add(k, v) }
        }.build()
        val initialBuilder = Request.Builder().url(plan.url).headers(headers().build())
        if (plan.method.equals("POST", ignoreCase = true)) {
            initialBuilder.post(form)
        } else {
            initialBuilder.get()
        }
        val initial = initialBuilder.build()
        val visited = mutableSetOf(plan.url)
        var request = initial
        var hops = 0
        while (true) {
            ensureAccount(token)
            val code: Int
            val responseBody: String
            val location: String?
            try {
                singleShotHttp.newCall(request).execute().use { response ->
                    code = response.code
                    location = response.header("Location")
                    responseBody = response.body?.string().orEmpty()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                ensureAccount(token)
                return LibRenewResult(null, LibRequestPolicy.RENEW_PENDING_MESSAGE)
            }
            ensureAccount(token)
            if (code == 401 || code == 403 ||
                LibParser.looksLikeCasLogin(request.url.toString(), responseBody) ||
                LibParser.looksLikeReaderLogin(responseBody)
            ) {
                return LibRenewResult(null, LibRequestPolicy.RENEW_EXPIRED_PENDING_MESSAGE)
            }
            if (code in REDIRECT_CODES) {
                if (!plan.method.equals("GET", ignoreCase = true) || location == null) {
                    return LibRenewResult(null, LibRequestPolicy.RENEW_PENDING_MESSAGE)
                }
                val resolution = RequestOriginPolicy.resolveRedirect(request.url.toString(), location)
                val next = resolution.nextUrl
                if (!resolution.canFollowSameOrigin || next == null || next in visited || hops >= MAX_RENEW_REDIRECTS) {
                    return LibRenewResult(null, LibRequestPolicy.RENEW_PENDING_MESSAGE)
                }
                visited += next
                hops += 1
                request = Request.Builder().url(next).headers(initial.headers).get().build()
                continue
            }
            val parsed = LibParser.parseRenewResult(responseBody, code)
            return if (parsed.ok == null) {
                LibRenewResult(null, LibRequestPolicy.RENEW_PENDING_MESSAGE)
            } else {
                parsed
            }
        }
    }

    private fun buildCandidates(cached: String?, discovered: List<String>): List<String> {
        val out = linkedSetOf<String>()
        cached?.takeIf { LibRequestPolicy.isSafeDiscoveredLoanRead(it) }?.let { out += it }
        val spaceTabPrefix = SchoolConfig.LIBRARY_SPACE_PATH + "?"
        val matched = discovered
            .filter { p -> LOAN_HINTS.any { p.contains(it, true) } }
            .filter { p -> BAD_PATHS.none { p.contains(it, true) } }
            .filter { p -> LibRequestPolicy.isSafeDiscoveredLoanRead(p) }
        matched.filter { it.startsWith(spaceTabPrefix) }.forEach { out += it }
        matched.filterNot { it.startsWith(spaceTabPrefix) }.forEach { out += it }
        CURRENT_CANDIDATES.forEach { out += it }
        return out.take(12)
    }

    companion object {
        // 版本化键：旧版缓存以 casSessionVersion 标记，切换到账号代次后不得误命中旧账号数据。
        const val KEY_LOANS = "lib_loans_v3"
        private const val MAX_REDIRECTS = 4
        private const val MAX_RENEW_REDIRECTS = 3
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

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
