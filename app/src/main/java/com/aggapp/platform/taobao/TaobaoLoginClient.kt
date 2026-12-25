package com.aggapp.platform.taobao

import com.aggapp.core.model.Platform
import com.aggapp.core.model.PlatformError
import com.aggapp.platform.api.AppLog
import okhttp3.FormBody
import okhttp3.OkHttpClient
import java.io.IOException

internal const val TB_LOGIN_PAGE_PARSE_FAILED_MESSAGE = "登录页解析失败，请稍后重试"
internal const val TB_SMS_SEND_FAILED_MESSAGE = "发送验证码失败，请稍后重试"
internal const val TB_SMS_CODE_REQUIRED_MESSAGE = "请先获取短信验证码"
internal const val TB_SMS_CODE_FORMAT_MESSAGE = "验证码须为 4–8 位数字"
internal const val TB_LOGIN_REJECTED_MESSAGE = "登录未成功，请检查验证码后重试"
internal const val TB_LOGIN_INCOMPLETE_MESSAGE = "登录未完成，请重新登录"
internal const val TB_ACCOUNT_SELECT_PARSE_FAILED_MESSAGE = "账号选择页解析失败，请重新登录"
internal const val TB_ACCOUNT_SESSION_EXPIRED_MESSAGE = "登录会话已失效，请重新获取验证码"
internal const val TB_NETWORK_ERROR_MESSAGE = "网络连接失败，请检查网络后重试"

/**
 * 淘宝 PC 短信协议登录（docs/platform/taobao/taobao.md §3.4，逐请求移植 taobao/js/protocol_login.js）。
 *
 * 链路：
 *   1. GET  havanaone/login/login.htm?bizName=taobao          → 种 Cookie + 从 HTML 解析 _csrf
 *   2. POST havanaone/loginLegacy/sms/sendSms.do              → {"smsToken":"sm2_xxx"}（验证码发到手机）
 *   3. POST havanaone/loginLegacy/sms/login.do                → {"loginResult":"success"}，
 *      Set-Cookie 落全套登录态（含 httpOnly cookie2/unb/skt/sg/_l_g_/tracknick）
 *
 * 实测约束（§3.4）：
 * - 接口无 baxia 反爬：ua / umidToken 传空串即可，无滑块/验证码图片；
 * - smsToken 分钟级时效，send 与 login 必须同一会话（Cookie 连续）；
 * - _csrf 会话级、从登录页 HTML 解析，禁止写死。
 */
/** 多账号候选项（multiAccountSelect 页 mutiAccountDOS 逐对象解析） */
data class TbAccountOption(
    val uniqId: String,
    val nick: String,
    val avatarUrl: String,
    val mostFrequent: Boolean,
    val lastActiveTime: String,
)

/** 短信登录结果：Cookie 直接落地（Done）/ 需选账号（NeedSelectAccount）/ 命中身份验证页需人工过（RiskCheck） */
internal sealed class SmsLoginOutcome {
    data class Done(val cookies: TaobaoCookieStore) : SmsLoginOutcome()
    data class NeedSelectAccount(val accounts: List<TbAccountOption>) : SmsLoginOutcome()
    data class RiskCheck(val url: String) : SmsLoginOutcome()
}

/** 选账号收尾结果：登录态落地（Done）或命中 iv 风控页需用户过验证（RiskCheck，浏览器实测
 *  风控放行后重试 continue.htm&uniqId 可直接 200 落登录态，2026-10-22 CDP 抓包） */
internal sealed class SelectOutcome {
    data class Done(val cookies: TaobaoCookieStore) : SelectOutcome()
    data class RiskCheck(val url: String) : SelectOutcome()
}

internal class TaobaoLoginClient(private val http: OkHttpClient) {

    /** 会话 Cookie（send → login 同会话）。含 httpOnly；Android OkHttp 直读无 WebView/Node 的限制 */
    val cookies = TaobaoCookieStore()

    /** 登录页 _csrf（会话级，openLoginPage 时解析） */
    private var csrf: String = ""

    /** sendSms.do 返回的 smsToken（sm2_ 前缀） */
    var smsToken: String = ""
        private set

    /** 调试导出：登录链路会话中间态全貌（_csrf / smsToken / 会话 Cookie） */
    fun debugDump(): String = buildString {
        appendLine("csrf=${if (csrf.isEmpty()) "missing" else "present"}")
        appendLine("smsToken=${if (smsToken.isEmpty()) "missing" else "present"}")
        appendLine("cookies=${cookies.header().length} chars (redacted)")
        appendLine("pendingAccounts=${pendingAccounts.size}")
    }

    /** 当前会话 Cookie 头（风控 WebView 预置注入用） */
    fun cookieHeader(): String = cookies.header()

    /** 合并外部（风控 WebView）Cookie 到会话存储并返回（WebView 内完成登录后收尾用） */
    fun mergeWebviewCookies(header: String): TaobaoCookieStore {
        header.split("; ").filter { it.contains("=") }.forEach {
            val i = it.indexOf('=')
            if (i > 0) cookies[it.substring(0, i).trim()] = it.substring(i + 1).trim()
        }
        return cookies
    }

    /** 步骤 1：GET 登录页，种 Cookie + 解析 _csrf（§3.4 步骤 1 / protocol_login.js Step 1） */
    suspend fun openLoginPage() {
        val resp = get(LOGIN_PAGE_URL)
        val html = resp.body
        csrf = Regex("\"csrfId\":\"([0-9a-f]+)\"").find(html)?.groupValues?.get(1)
            ?: Regex("_csrf[\"'=:\\s]+([0-9a-f]{32})").find(html)?.groupValues?.get(1)
            ?: throw PlatformError.ParseFailed(
                Platform.TAOBAO,
                TB_LOGIN_PAGE_PARSE_FAILED_MESSAGE,
            )
    }

    /** 步骤 2：POST sendSms.do 发送 4 位短信验证码（§3.4 步骤 2 / protocol_login.js Step 2） */
    suspend fun sendSms(phone: String) {
        if (csrf.isEmpty()) openLoginPage()
        val form = FormBody.Builder()
            .apply { commonFields().forEach { (k, v) -> add(k, v) } }
            .add("phoneCode", "86")
            .add("loginId", phone)
            .add("loginId2", "")
            .add("countryCode", "CN")
            .add("codeLength", "4")
            .build()
        val body = post(SEND_SMS_URL, form).body
        // 频率限制等业务拒绝（hasError=false 但 titleMsg 有内容，2026-10-22 真机实测：
        // {"titleMsg":"获取次数已达上限，请24小时后再试","resultCode":100}）→ 直接提示
        Regex("\"titleMsg\"\\s*:\\s*\"([^\"]+)\"").find(body)?.let {
            throw PlatformError.ParseFailed(Platform.TAOBAO, TB_SMS_SEND_FAILED_MESSAGE)
        }
        // 与 Node 脚本同款正则提取，容忍响应结构差异
        smsToken = Regex("\"smsToken\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
            ?: throw PlatformError.ParseFailed(
                Platform.TAOBAO,
                TB_SMS_SEND_FAILED_MESSAGE,
            )
    }

    /** 步骤 3：POST sms/login.do 完成登录（§3.4 步骤 3 / protocol_login.js Step 4）。
     *  直接成功 → Done（Cookie 已落 store）；redirect 到 multiAccountSelect → NeedSelectAccount
     *  （手机号绑定多个淘宝账号，服务端要求先选账号才下发登录态）。 */
    suspend fun login(phone: String, smsCode: String): SmsLoginOutcome {
        if (smsToken.isEmpty()) {
            throw PlatformError.ParseFailed(Platform.TAOBAO, TB_SMS_CODE_REQUIRED_MESSAGE)
        }
        if (!Regex("^\\d{4,8}$").matches(smsCode)) {
            throw PlatformError.ParseFailed(Platform.TAOBAO, TB_SMS_CODE_FORMAT_MESSAGE)
        }
        val form = FormBody.Builder()
            .apply { commonFields().forEach { (k, v) -> add(k, v) } }
            .add("loginId", phone)
            .add("loginId2", "")
            .add("phoneCode", "86")
            .add("countryCode", "CN")
            .add("smsCode", smsCode)
            .add("smsToken", smsToken)
            .add("keepLogin", "true")
            .add("contextToken", "")
            .build()
        val body = post(LOGIN_URL, form).body

        // 成功判定双格式兼容（2026-09-29 真机实测出现新版 havana 响应）：
        // - 旧格式 {"loginResult":"success",...}
        // - 新格式 {"hasError":false,"content":{...}}（无 loginResult 字段）
        // - 风控挑战有时伴随 hasError:true + iframeRedirectUrl/h5Url/redirectUrl，需优先识别可信风控地址
        val loginResult = Regex("\"loginResult\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
        val hasError = Regex("\"hasError\"\\s*:\\s*(true|false)").find(body)?.groupValues?.get(1)
        val rawRedirectUrl = extractRedirectUrl(body)
        if (loginResult != "success" && hasError != "false") {
            if (rawRedirectUrl != null) {
                val trustedRisk = resolveTrustedLoginRedirect(LOGIN_URL, rawRedirectUrl)
                if (isRiskChallengeUrl(trustedRisk)) {
                    return SmsLoginOutcome.RiskCheck(trustedRisk)
                }
            }
            throw PlatformError.ParseFailed(
                Platform.TAOBAO,
                TB_LOGIN_REJECTED_MESSAGE,
            )
        }
        // 业务拒绝提示（hasError=false/success=true 但 titleMsg 有内容：校验码已失效、频率上限等）
        if (rawRedirectUrl == null && Regex("\"titleMsg\"\\s*:\\s*\"([^\"]+)\"").find(body) != null) {
            throw PlatformError.ParseFailed(Platform.TAOBAO, TB_LOGIN_REJECTED_MESSAGE)
        }

        // 若 login.do 本身已通过 Set-Cookie 完整下发 cookie2 与 unb，且非多账号/风控挑战，直接收尾，
        // 避免跟随 wap_tb 落地跳转（如 http://m.taobao.com 或 tbopen://）误触发跳转校验失败。
        if (hasFullLoginCookies() &&
            (rawRedirectUrl == null || (!rawRedirectUrl.contains("multiAccountSelect.htm") && !isRiskChallengeUrl(rawRedirectUrl)))
        ) {
            return SmsLoginOutcome.Done(cookies)
        }

        // 异步收尾分支：
        // - 多账号：redirectUrl=multiAccountSelect.htm?contextToken=... → 解析候选账号，
        //   由 UI 弹原生选择弹窗，用户选中后 selectAccount(uniqId) 收尾
        // - 风控/验证页：直接命中 iv/verify_modes、aq/sec/punish → 立即转 WebView
        // - iv 校验：redirectUrl=login_check.htm?havana_iv_token=... → 逐跳跟随落地完整登录态
        if (rawRedirectUrl != null) {
            val trustedRedirect = resolveTrustedLoginRedirect(LOGIN_URL, rawRedirectUrl)
            if (trustedRedirect.contains("multiAccountSelect.htm")) {
                parseAccountSelectPage(trustedRedirect)
                return SmsLoginOutcome.NeedSelectAccount(pendingAccounts)
            }
            if (isRiskChallengeUrl(trustedRedirect)) {
                return SmsLoginOutcome.RiskCheck(trustedRedirect)
            }
            var ivCur: String = trustedRedirect
            var ivSteps = 0
            while (ivSteps < 5) {
                ivSteps += 1
                val cur = ivCur
                val r = loginGetNoRedirect(cur)
                cookies.store(r.setCookies)
                val l = r.location
                if (r.code in 300..399 && !l.isNullOrBlank()) {
                    // 中间跳（如 login_check.htm）已落全套 cookie2/unb，下一跳只是 H5 首页或端内协议时直接成功返回。
                    if (hasFullLoginCookies() && !l.contains("multiAccountSelect.htm") && !isRiskChallengeUrl(l)) {
                        return SmsLoginOutcome.Done(cookies)
                    }
                    ivCur = resolveTrustedLoginRedirect(cur, l)
                    if (ivCur.contains("multiAccountSelect.htm")) {
                        parseAccountSelectPage(ivCur)
                        return SmsLoginOutcome.NeedSelectAccount(pendingAccounts)
                    }
                    if (isRiskChallengeUrl(ivCur)) {
                        AppLog.d("TB", "smsLogin: risk check required (302)")
                        return SmsLoginOutcome.RiskCheck(ivCur)
                    }
                    continue
                }
                if (isRiskChallengePage(cur, r.body)) {
                    AppLog.d("TB", "smsLogin: iv verification page (200)")
                    return SmsLoginOutcome.RiskCheck(cur)
                }
                // 200 "Loading..." 落地页若尚未拿到完整登录 Cookie 且含 JS havana_iv_token 跳转，继续跟随
                if (!hasFullLoginCookies()) {
                    val jsIvUrl = Regex("https://passport\\.taobao\\.com/iv/[^\"'\\s]+havana_iv_token=[A-Za-z0-9\\-_]+")
                        .find(r.body)?.value
                    if (jsIvUrl != null) {
                        ivCur = resolveTrustedLoginRedirect(cur, jsIvUrl)
                        continue
                    }
                }
                break
            }
        }

        // 业务拒绝提示（hasError=false/success=true 但 titleMsg 有内容：校验码已失效、频率上限等）
        Regex("\"titleMsg\"\\s*:\\s*\"([^\"]+)\"").find(body)?.let {
            throw PlatformError.ParseFailed(Platform.TAOBAO, TB_LOGIN_REJECTED_MESSAGE)
        }

        // 成功加固判定（文档 §3.3）：cookie2 与 unb 必须同时非空。
        // 错误仅保留稳定业务文案，Cookie/响应体绝不进入异常、UI 或日志。
        if (!hasFullLoginCookies()) {
            throw PlatformError.ParseFailed(
                Platform.TAOBAO,
                TB_LOGIN_INCOMPLETE_MESSAGE,
            )
        }
        return SmsLoginOutcome.Done(cookies)
    }

    /** 多账号选择中间态（NeedSelectAccount 后非空，selectAccount 消费） */
    var pendingAccounts: List<TbAccountOption> = emptyList()
        private set

    /** 选账号收尾 URL（multiAccountSelect 页 viewData.returnUrl，含 contextToken） */
    private var selectReturnUrl: String = ""

    /**
     * 解析 multiAccountSelect 页：window.viewData.mutiAccountDOS → 候选账号列表 +
     * returnUrl（passport.taobao.com/havanaone/login/continue.htm?...contextToken=...）。
     * 选账号页（viewConfig={}）点击账号即 location.replace(returnUrl + "&uniqId=" + uniqId)。
     */
    private suspend fun parseAccountSelectPage(selectUrl: String) {
        val page = get(selectUrl).body
        // 账号对象含一层嵌套（extra:{}），正则容忍一层大括号
        val objs = Regex("\\{[^{}]*(?:\\{[^{}]*\\})?[^{}]*\\}").findAll(page)
            .filter { it.value.contains("\"uniqId\"") }
        val accounts = objs.mapNotNull { o ->
            fun f(k: String) =
                Regex("\"$k\"\\s*:\\s*\"([^\"]*)\"").find(o.value)?.groupValues?.get(1)?.replace("\\/", "/") ?: ""
            val uniqId = f("uniqId")
            if (uniqId.isEmpty()) return@mapNotNull null
            TbAccountOption(
                uniqId = uniqId,
                nick = f("taobaoNick"),
                avatarUrl = f("imageUrl"),
                mostFrequent = o.value.contains("\"isMostFrequently\"\\s*:\\s*true".toRegex()) ||
                    o.value.contains("\"isMostFrequently\":true"),
                lastActiveTime = f("lastActiveTime"),
            )
        }.toList()
        if (accounts.isEmpty()) {
            throw PlatformError.ParseFailed(Platform.TAOBAO, TB_ACCOUNT_SELECT_PARSE_FAILED_MESSAGE)
        }
        val rawReturnUrl = Regex("\"returnUrl\"\\s*:\\s*\"([^\"]+)\"").find(page)
            ?.groupValues?.get(1)?.let(::unescapeJsonUrl)
            ?: throw PlatformError.ParseFailed(Platform.TAOBAO, TB_ACCOUNT_SELECT_PARSE_FAILED_MESSAGE)
        selectReturnUrl = resolveTrustedLoginRedirect(selectUrl, rawReturnUrl)
        pendingAccounts = accounts
        AppLog.d("TB", "multi-account: ${accounts.size} candidates")
    }

    /**
     * 用户选中账号后收尾：GET returnUrl + "&uniqId="（continue.htm 落最终登录态）。
     * 逐跳跟随重定向并逐跳收 Set-Cookie（OkHttp 自动重定向会丢中间跳 Set-Cookie）。
     * 命中 iv 风控页（verify_modes.htm，风控触发、条件性出现）→ 返回 RiskCheck 交 UI
     * 弹 WebView 让用户手动过风控；放行后重试本方法即可直接落登录态（浏览器实测）。
     */
    suspend fun selectAccount(uniqId: String): SelectOutcome {
        if (selectReturnUrl.isEmpty()) {
            throw PlatformError.ParseFailed(Platform.TAOBAO, TB_ACCOUNT_SESSION_EXPIRED_MESSAGE)
        }
        val safeUniqId = uniqId.takeIf { it.isNotBlank() }
            ?: throw PlatformError.ParseFailed(Platform.TAOBAO, TaobaoUrlPolicy.APPEND_ACCOUNT_ERROR_MESSAGE)
        var url = TaobaoUrlPolicy.appendAccountQuery(selectReturnUrl, safeUniqId)
        var lastCode = 0
        var lastBody = ""
        repeat(5) {
            val resp = loginGetNoRedirect(url)
            cookies.store(resp.setCookies)
            lastCode = resp.code
            lastBody = resp.body
            val loc = resp.location
            if (resp.code in 300..399 && !loc.isNullOrBlank()) {
                if (hasFullLoginCookies() && !isRiskChallengeUrl(loc)) {
                    pendingAccounts = emptyList()
                    selectReturnUrl = ""
                    return SelectOutcome.Done(cookies)
                }
                url = resolveTrustedLoginRedirect(url, loc)
                // 302 直达风控页 → 不再跟随，交 WebView（注意：login_check.htm 是 iv 校验非风控，继续跟）
                if (isRiskChallengeUrl(url)) {
                    AppLog.d("TB", "selectAccount: risk check required (302)")
                    return SelectOutcome.RiskCheck(url)
                }
                return@repeat
            }
            // 200 落地页即风控页（页面自检/自动续登场景）→ 交 WebView
            if (isRiskChallengePage(url, lastBody)) {
                AppLog.d("TB", "selectAccount: risk check required (200)")
                return SelectOutcome.RiskCheck(url)
            }
            // 200 "Loading..." 落地页：JS 跳转到 iv 二次校验（login_check.htm?havana_iv_token=...，
            // 2026-10-22 真机实测多账号收尾必现）——unb/skt 登录态在该跳 Set-Cookie 落地，必须跟随
            val ivUrl = Regex("https://passport\\.taobao\\.com/iv/[^\"'\\s]+havana_iv_token=[A-Za-z0-9\\-_]+")
                .find(lastBody)?.value
            if (ivUrl != null) {
                AppLog.d("TB", "selectAccount: follow iv check")
                var ivCur: String = resolveTrustedLoginRedirect(url, ivUrl)
                var ivSteps = 0
                while (ivSteps < 5) {
                    ivSteps += 1
                    val r = loginGetNoRedirect(ivCur)
                    cookies.store(r.setCookies)
                    lastCode = r.code
                    lastBody = r.body
                    val l = r.location
                    if (r.code in 300..399 && !l.isNullOrBlank()) {
                        if (hasFullLoginCookies() && !isRiskChallengeUrl(l)) {
                            pendingAccounts = emptyList()
                            selectReturnUrl = ""
                            return SelectOutcome.Done(cookies)
                        }
                        ivCur = resolveTrustedLoginRedirect(ivCur, l)
                        // iv 链中途被要求风控 → 交 WebView
                        if (isRiskChallengeUrl(ivCur)) {
                            AppLog.d("TB", "selectAccount: risk check required (in iv chain)")
                            return SelectOutcome.RiskCheck(ivCur)
                        }
                        continue
                    }
                    // iv 200 落地页含 ivModel（身份验证选择页，需用户操作，2026-10-22 真机实测）
                    // → 交 WebView 人工过验证；放行后登录在 WebView 内完成，由
                    // mergeWebviewCookies 合并收尾（contextToken 已消费，重试会报校验码失效）
                    if (isRiskChallengePage(ivCur, lastBody)) {
                        AppLog.d("TB", "selectAccount: iv verification page (200)")
                        return SelectOutcome.RiskCheck(ivCur)
                    }
                    break
                }
            }
            AppLog.d("TB", "selectAccount done: HTTP=$lastCode")
            // 收尾成功判定：cookie2 与 unb 必须同时落地
            if (cookies["cookie2"].isNullOrBlank() || cookies["unb"].isNullOrBlank()) {
                throw PlatformError.ParseFailed(
                    Platform.TAOBAO,
                    TB_LOGIN_INCOMPLETE_MESSAGE,
                )
            }
            pendingAccounts = emptyList()
            selectReturnUrl = ""
            return SelectOutcome.Done(cookies)
        }
        throw PlatformError.ParseFailed(
            Platform.TAOBAO,
            TaobaoUrlPolicy.TOO_MANY_REDIRECTS_MESSAGE,
        )
    }

    private fun hasFullLoginCookies(): Boolean =
        !cookies["cookie2"].isNullOrBlank() && !cookies["unb"].isNullOrBlank()

    /**
     * 按优先级提取登录/风控跳转地址（redirectUrl > iframeRedirectUrl > h5Url），
     * 解码常见 JSON 转义（\/、\u0026、\u003d、\u003f），避免误触发非法反斜杠拒绝。
     */
    private fun extractRedirectUrl(body: String): String? {
        for (key in listOf("redirectUrl", "iframeRedirectUrl", "h5Url")) {
            val raw = Regex("\"$key\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
            if (!raw.isNullOrBlank()) {
                return unescapeJsonUrl(raw).trim().takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    /** 解析登录跳转地址：支持相对路径与 // 协议相对地址；对可信淘宝域的旧 http:// 自动升 HTTPS，绝不降级明文传输。 */
    private fun resolveTrustedLoginRedirect(baseUrl: String, raw: String): String {
        val candidate = raw.trim()
        if (candidate.startsWith("http://", ignoreCase = true)) {
            val upgraded = "https://" + candidate.substring("http://".length)
            TaobaoUrlPolicy.normalizeTrustedLoginUrl(upgraded)?.let { return it }
        }
        return TaobaoUrlPolicy.resolveTrustedLoginUrl(baseUrl, candidate)
    }

    private fun unescapeJsonUrl(raw: String): String = raw
        .replace("\\/", "/")
        .replace("\\u0026", "&", ignoreCase = true)
        .replace("\\u003d", "=", ignoreCase = true)
        .replace("\\u003f", "?", ignoreCase = true)
        .replace("\\u002f", "/", ignoreCase = true)
        .replace("\\u003a", ":", ignoreCase = true)

    private fun isRiskChallengeUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("iv/verify_modes") ||
            lower.contains("aq.taobao.com") ||
            lower.contains("sec.taobao.com") ||
            lower.contains("punish") ||
            lower.contains("validate.htm") ||
            lower.contains("baxia")
    }

    private fun isRiskChallengePage(url: String, body: String): Boolean =
        isRiskChallengeUrl(url) ||
            body.contains("window.ivModel") ||
            body.contains("list_strategy_tpl") ||
            body.contains("/iv/verify_modes") ||
            body.contains("nc_1_n1z") ||
            body.contains("baxia-dialog")

    /** 登录页公共字段（H5 入口形态，对拍 taobao/js/test_h5_login.js；ua/umidToken 可为空） */
    private fun commonFields(): List<Pair<String, String>> = listOf(
        "isIframe" to "false",
        "banThirdPartyCookie" to "false",
        "documentReferer" to "",
        "defaultView" to "sms",
        "ua" to "",
        "umidGetStatusVal" to "",
        "screenPixel" to "399x683",
        "navlanguage" to "zh-CN",
        "navUserAgent" to LOGIN_UA,
        "navPlatform" to "Linux armv8l",
        "hitRSA2048Gray" to "true",
        "bizEntrance" to "taobao_h5",
        "bizName" to "taobao",
        "_csrf" to csrf,
        "lang" to "zh_CN",
        "umidToken" to "",
        "umidTag" to "NOT_INIT",
        "weiBoMpBridge" to "",
        "jsVersion" to "0.10.37",
        "deviceId" to (cookies["cna"] ?: ""),
        "pageTraceId" to "215046e1${System.currentTimeMillis()}a324ad",
    )

    /** 每跳先验可信登录域，再携带 Cookie；底层网络异常一律收敛为不含 URL/异常文本的固定文案。 */
    private suspend fun loginGetNoRedirect(url: String): TaobaoHttpResponse {
        val safeUrl = TaobaoUrlPolicy.requireTrustedLoginUrl(url)
        return try {
            taobaoGetNoRedirect(http, safeUrl, cookies.header(), LOGIN_PAGE_URL, LOGIN_UA)
        } catch (e: PlatformError.NetworkError) {
            throw stableNetworkError()
        }
    }

    private fun stableNetworkError(): PlatformError.NetworkError =
        PlatformError.NetworkError(Platform.TAOBAO, IOException(TB_NETWORK_ERROR_MESSAGE))

    /** GET + 收 Set-Cookie + 非 2xx 归一 NetworkError（登录链路统一手机 UA） */
    private suspend fun get(url: String): TaobaoHttpResponse {
        val safeUrl = TaobaoUrlPolicy.requireTrustedLoginUrl(url)
        val resp = try {
            taobaoGet(http, safeUrl, cookies.header(), LOGIN_PAGE_URL, LOGIN_UA)
        } catch (e: PlatformError.NetworkError) {
            throw stableNetworkError()
        }
        cookies.store(resp.setCookies)
        if (resp.code !in 200..299) {
            throw stableNetworkError()
        }
        return resp
    }

    /** POST + 收 Set-Cookie + 非 2xx 归一 NetworkError（登录链路统一手机 UA） */
    private suspend fun post(url: String, form: FormBody): TaobaoHttpResponse {
        val safeUrl = TaobaoUrlPolicy.requireTrustedLoginUrl(url)
        val resp = try {
            taobaoPost(http, safeUrl, form, cookies.header(), LOGIN_PAGE_URL, "https://login.m.taobao.com", LOGIN_UA)
        } catch (e: PlatformError.NetworkError) {
            throw stableNetworkError()
        }
        cookies.store(resp.setCookies)
        if (resp.code !in 200..299) {
            throw stableNetworkError()
        }
        return resp
    }

    private companion object {
        /**
         * 2026-09-29 真机实测：PC 入口（login.taobao.com + bizEntrance=taobao_pc）被 havana 风控
         * 判定为无指纹客户端 → resultCode 100 强制 iv 二次校验（纯协议无法过）。
         * H5 入口（login.m.taobao.com + taobao_h5 + 手机 UA）实测 login.do 一次直落完整登录态
         * （unb/cookie2/skt 等全 Set-Cookie），无 iv。Node 对拍脚本 taobao/js/test_h5_login.js。
         */
        const val LOGIN_UA: String =
            "Mozilla/5.0 (Linux; Android 6.0; Nexus 5 Build/MRA58N) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

        /** §3.4 步骤 1 登录页（H5 入口） */
        const val LOGIN_PAGE_URL =
            "https://login.m.taobao.com/havanaone/login/login.htm?bizEntrance=taobao_h5&bizName=taobao&loginFrom=wap_tb"

        /** §3.4 步骤 2 发验证码（H5 入口） */
        const val SEND_SMS_URL =
            "https://login.m.taobao.com/havanaone/loginLegacy/sms/sendSms.do?bizEntrance=taobao_h5&bizName=taobao"

        /** §3.4 步骤 3 短信登录（H5 入口） */
        const val LOGIN_URL =
            "https://login.m.taobao.com/havanaone/loginLegacy/sms/login.do?bizEntrance=taobao_h5&bizName=taobao"
    }
}
