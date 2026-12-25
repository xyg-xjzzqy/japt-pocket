package com.japt.pocket.v2.feature.parcel.auth

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.graphics.Color as AndroidColor
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.webkit.ClientCertRequest
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.webkit.WebViewAssetLoader
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import com.japt.pocket.v2.BuildConfig

/**
 * 登录 WebView 的唯一允许列表与资源策略。这里只做 HTTPS 官方域名/本地 asset 判断，
 * 不把 URL（可能带 ticket/VAT）写日志。重定向目标同样重新校验。
 */
internal object ParcelWebPolicy {
    private const val ASSET_HOST = "appassets.androidplatform.net"
    private const val SF_ASSET_PATH = "/assets/sf_geetest.html"
    private const val JD_CAPTCHA_PAGE = "/jcap/jcap/html/wx-captcha-v1.html"
    const val SF_CAPTCHA_URL = "https://appassets.androidplatform.net/assets/sf_geetest.html"

    private val TAOBAO_MAIN = setOf("taobao.com", "tmall.com")
    private val TAOBAO_EXACT_ALIBABA_HOSTS = setOf(
        "passport.alibaba.com",
        "login.alibaba.com",
        "passport.m.alibaba.com",
        "login.m.alibaba.com",
        "iv.alibaba.com",
        "aq.alibaba.com",
        "sec.alibaba.com",
        "havana.alibaba.com",
        "accounts.alibaba.com",
        "passport.cainiao.com",
        "login.cainiao.com",
    )
    private val TAOBAO_RESOURCE = setOf(
        "taobao.com", "tmall.com", "alicdn.com", "alibaba.com",
        "aliyuncs.com", "tbcdn.cn", "taobaocdn.com", "mmstat.com", "cainiao.com",
    )
    private val JD_RESOURCE = setOf("jd.com", "360buyimg.com", "jd.hk")
    private val PDD_MAIN = setOf("yangkeduo.com", "pinduoduo.com")
    private val PDD_RESOURCE = setOf("yangkeduo.com", "pinduoduo.com", "pddpic.com", "t00img.com")
    private val GEETEST = setOf("geetest.com")

    fun isAllowedAssetUrl(raw: String): Boolean {
        val u = parseHttpsUri(raw) ?: return false
        return u.host.equals(ASSET_HOST, ignoreCase = true) && u.path == SF_ASSET_PATH
    }

    fun isAllowedJdCaptchaUrl(raw: String): Boolean {
        val u = parseHttpsUri(raw) ?: return false
        return u.host.equals("wxapplogin.m.jd.com", ignoreCase = true) &&
            u.path == JD_CAPTCHA_PAGE
    }

    fun isAllowedJdNavigation(raw: String): Boolean = isAllowedJdCaptchaUrl(raw)

    fun isAllowedJdResource(raw: String): Boolean {
        val u = parseHttpsUri(raw) ?: return false
        return hostMatches(u.host, JD_RESOURCE)
    }

    fun isAllowedTaobaoRiskUrl(raw: String): Boolean {
        val u = parseHttpsUri(raw) ?: return false
        return isTaobaoMainHost(u.host)
    }

    fun isAllowedTaobaoNavigation(raw: String): Boolean {
        val u = parseHttpsUri(raw) ?: return false
        return isTaobaoMainHost(u.host)
    }

    private fun isTaobaoMainHost(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return h in TAOBAO_EXACT_ALIBABA_HOSTS || hostMatches(h, TAOBAO_MAIN)
    }

    fun isAllowedTaobaoResource(raw: String): Boolean {
        val u = parseHttpsUri(raw) ?: return false
        return hostMatches(u.host, TAOBAO_RESOURCE)
    }

    fun isAllowedPddNavigation(raw: String): Boolean {
        val u = parseHttpsUri(raw) ?: return false
        return hostMatches(u.host, PDD_MAIN)
    }

    fun isAllowedPddResource(raw: String): Boolean {
        val u = parseHttpsUri(raw) ?: return false
        return hostMatches(u.host, PDD_RESOURCE)
    }

    /** 知识题图片同样只允许拼多多官方 HTTPS 资源，独立于 WebView，禁止任意 URL 拉取。 */
    fun isAllowedPddImageUrl(raw: String): Boolean {
        val u = parseHttpsUri(raw) ?: return false
        return hostMatches(u.host, PDD_RESOURCE)
    }

    fun isAllowedGeetestResource(raw: String): Boolean {
        val u = parseHttpsUri(raw) ?: return false
        return hostMatches(u.host, GEETEST)
    }

    private fun parseHttpsUri(raw: String): URI? {
        if (raw.isBlank() || raw.any { it.isISOControl() || it.isWhitespace() || it == '\\' }) return null
        val basePart = raw.substringBefore('?').substringBefore('#')
        val u = runCatching { URI(basePart) }.getOrNull() ?: return null
        if (!u.isAbsolute || u.isOpaque) return null
        if (!u.scheme.equals("https", ignoreCase = true)) return null
        val host = u.host?.lowercase() ?: return null
        val authority = u.rawAuthority?.lowercase() ?: return null
        if (authority != host && authority != "$host:443") return null
        if (u.userInfo != null) return null
        if (u.port != -1 && u.port != 443) return null
        return u
    }

    private fun hostMatches(host: String?, roots: Set<String>): Boolean {
        val h = host?.lowercase() ?: return false
        return roots.any { h == it || h.endsWith(".$it") }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun WebView.applyLoginHardening(
    desktopUa: Boolean = false,
    stripWebViewMarker: Boolean = false,
    softwareLayer: Boolean = false,
) {
    WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
    setBackgroundColor(AndroidColor.WHITE)
    overScrollMode = View.OVER_SCROLL_NEVER
    if (softwareLayer) setLayerType(View.LAYER_TYPE_SOFTWARE, null)
    val s = settings
    s.javaScriptEnabled = true
    s.domStorageEnabled = true
    s.databaseEnabled = false
    s.allowFileAccess = false
    s.allowContentAccess = false
    s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    s.setSupportMultipleWindows(false)
    s.javaScriptCanOpenWindowsAutomatically = false
    s.setGeolocationEnabled(false)
    s.mediaPlaybackRequiresUserGesture = !desktopUa
    s.safeBrowsingEnabled = true
    s.setSupportZoom(false)
    s.builtInZoomControls = false
    s.loadsImagesAutomatically = true
    if (desktopUa) {
        s.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
    } else if (stripWebViewMarker) {
        s.userAgentString = s.userAgentString.replace("; wv", "")
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
    }
    val cookies = CookieManager.getInstance()
    cookies.setAcceptCookie(true)
    cookies.setAcceptThirdPartyCookies(this, false)
}

/** 对禁止的主文档/子资源统一回 403，不回显原始 URL。 */
private fun blockedWebResponse(status: Int = 403): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "utf-8",
    status,
    if (status == 403) "Forbidden" else "Blocked",
    emptyMap(),
    ByteArrayInputStream(ByteArray(0)),
)

private fun WebChromeClient.denySensitiveRequests(): WebChromeClient =
    object : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) {
            request.deny()
        }

        override fun onGeolocationPermissionsShowPrompt(
            origin: String?,
            callback: android.webkit.GeolocationPermissions.Callback,
        ) {
            callback.invoke(origin, false, false)
        }

        override fun onConsoleMessage(consoleMessage: android.webkit.ConsoleMessage?): Boolean {
            return true
        }
    }

private open class HardenedNavigationClient(
    private val allowedNavigation: (String) -> Boolean,
    private val allowedResource: (String) -> Boolean,
    private val onFinished: ((WebView, String) -> Unit)? = null,
) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
        !allowedNavigation(request.url.toString())

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val u = request.url
        val raw = u.toString()
        if (!u.scheme.equals("https", ignoreCase = true) || u.userInfo != null ||
            (u.port != -1 && u.port != 443) || !allowedResource(raw)
        ) {
            return blockedWebResponse()
        }
        // 子资源白名单可能比主文档宽（如淘宝静态资源域）；主框架跳转必须同时通过导航白名单。
        if (request.isForMainFrame && !allowedNavigation(raw)) {
            return blockedWebResponse()
        }
        return null
    }

    override fun onPageFinished(view: WebView, url: String) {
        if (!allowedNavigation(url)) {
            view.stopLoading()
            return
        }
        onFinished?.invoke(view, url)
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError,
    ) {
        // 主文档加载失败时停在空白页，不记录可能带挑战参数的 URL。
        if (request.isForMainFrame) {
            view.stopLoading()
            view.loadUrl("about:blank")
        }
    }

    override fun onReceivedHttpError(
        view: WebView,
        request: WebResourceRequest,
        errorResponse: WebResourceResponse,
    ) {
        // 错误页可能包含账号或挑战参数，仅交给 WebView 自身处理，不写入日志。
    }

    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        handler.cancel()
    }

    override fun onReceivedHttpAuthRequest(
        view: WebView,
        handler: HttpAuthHandler,
        host: String?,
        realm: String?,
    ) {
        handler.cancel()
    }

    override fun onReceivedClientCertRequest(view: WebView, request: ClientCertRequest) {
        request.cancel()
    }
}

@Composable
private fun FullScreenWebDialog(
    title: String,
    tip: String,
    canClose: Boolean,
    onDismiss: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = { if (canClose) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(
                Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        trailing?.invoke()
                        TextButton(onClick = onDismiss, enabled = canClose) { Text("关闭") }
                    }
                }
                Text(
                    tip,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Box(Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp)) { content() }
            }
        }
    }
}

// -------------------------------------------------------------------------
// 京东 JCAP：官方 wx-captcha-v1.html + 只读 AndroidCaptcha.onCaptcha 桥
// -------------------------------------------------------------------------

private const val JD_BRIDGE_NAME = "AndroidCaptcha"

/** 仅安装 postMessage 兼容层；不提供文件、设备信息、Cookie 或其他可被页面调用的能力。 */
private const val JD_WX_SHIM_JS =
    "(function(){try{window.__CAP_VT=null;window.wx={miniProgram:{" +
        "postMessage:function(m){try{window.__CAP_MSG=m;" +
        "if(m&&m.data&&m.data.data&&m.data.data.vt)window.__CAP_VT=m.data.data.vt;" +
        "if(window.AndroidCaptcha&&typeof AndroidCaptcha.onCaptcha==='function')" +
        "AndroidCaptcha.onCaptcha(JSON.stringify(m&&m.data));}catch(e){}}," +
        "navigateBack:function(){}},navigateBack:function(){}};}catch(e){}})()"

@Composable
internal fun JdCaptchaWebDialog(
    captchaUrl: String,
    busy: Boolean,
    onCaptcha: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val currentOnCaptcha = rememberUpdatedState(onCaptcha)
    val currentOnDismiss = rememberUpdatedState(onDismiss)
    val safeUrl = remember(captchaUrl) {
        captchaUrl.takeIf(ParcelWebPolicy::isAllowedJdCaptchaUrl)
    }
    val activity = remember(context) { context.findActivity() }
    val controller = remember { JdCaptchaController() }

    // 原生 android.app.Dialog（普通 View 树）覆盖在当前京东登录页上方，不启动 Activity、不换页。
    // 底层表单与 ViewModel 状态保持不动；仅由 jdCaptchaUrl 驱动打开/关闭。
    LaunchedEffect(controller, safeUrl, busy, activity) {
        if (safeUrl == null) {
            controller.dismissSilently()
            currentOnDismiss.value()
            return@LaunchedEffect
        }
        if (busy) {
            controller.dismissSilently()
            return@LaunchedEffect
        }
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            controller.dismissSilently()
            currentOnDismiss.value()
            return@LaunchedEffect
        }
        controller.show(
            activity = activity,
            url = safeUrl,
            onCaptcha = { payload -> currentOnCaptcha.value(payload) },
            onDismiss = { currentOnDismiss.value() },
        )
    }
    DisposableEffect(controller) {
        onDispose { controller.dismissSilently() }
    }
}

// -------------------------------------------------------------------------
// 顺丰极验 v4：assets/sf_geetest.html，经 WebViewAssetLoader 映射 HTTPS。
// 与京东一致使用原生模态小卡片，底层登录表单保持挂载，手机号由 ViewModel 保存。
// -------------------------------------------------------------------------

@Composable
internal fun SfGeetestWebDialog(
    busy: Boolean,
    onCaptcha: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val currentOnCaptcha = rememberUpdatedState(onCaptcha)
    val currentOnDismiss = rememberUpdatedState(onDismiss)
    val activity = remember(context) { context.findActivity() }
    val controller = remember { SfCaptchaController() }

    // 与京东相同的普通 android.app.Dialog：只覆盖在短信表单上方，不切页、不移除底部表单。
    LaunchedEffect(controller, busy, activity) {
        if (busy) {
            controller.dismissSilently()
            return@LaunchedEffect
        }
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            controller.dismissSilently()
            currentOnDismiss.value()
            return@LaunchedEffect
        }
        controller.show(
            activity = activity,
            onCaptcha = { payload -> currentOnCaptcha.value(payload) },
            onDismiss = { currentOnDismiss.value() },
        )
    }
    DisposableEffect(controller) {
        onDispose { controller.dismissSilently() }
    }
}

private const val GEETEST_BODY_LIMIT = 2 * 1024 * 1024

/** 仅允许 GET、无凭据、不跟随重定向、响应上限 2 MiB；3xx 直接拒绝。 */
private fun proxyGeetestGet(rawUrl: String): WebResourceResponse {
    var conn: HttpURLConnection? = null
    return try {
        val u = Uri.parse(rawUrl)
        if (!ParcelWebPolicy.isAllowedGeetestResource(rawUrl) || u.userInfo != null) {
            return blockedWebResponse()
        }
        val c = (URL(rawUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 8_000
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("Accept", "application/javascript, text/javascript, */*;q=0.1")
        }
        conn = c
        val code = c.responseCode
        if (code !in 200..299) return blockedWebResponse(502)
        val body = readLimited(c.inputStream, GEETEST_BODY_LIMIT) ?: return blockedWebResponse(502)
        val rawType = c.contentType?.substringBefore(';')?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "application/javascript"
        val charset = Regex("""(?i)charset\s*=\s*["']?([\w-]+)""")
            .find(c.contentType.orEmpty())?.groupValues?.get(1) ?: "utf-8"
        WebResourceResponse(rawType, charset, ByteArrayInputStream(body))
    } catch (_: Exception) {
        blockedWebResponse(502)
    } finally {
        conn?.disconnect()
    }
}

private fun readLimited(input: InputStream, limit: Int): ByteArray? {
    input.use { stream ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8_192)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            if (total + n > limit) return null
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }
}

// -------------------------------------------------------------------------
// 淘宝 iv 风控：预置登录 Cookie，只读 CookieManager，检测 cookie2/unb
// -------------------------------------------------------------------------

private fun parseCookieHeader(header: String?): Map<String, String> {
    if (header.isNullOrBlank()) return emptyMap()
    return header.split(';').mapNotNull { part ->
        val text = part.trim()
        val eq = text.indexOf('=')
        if (eq > 0) text.substring(0, eq).trim() to text.substring(eq + 1).trim() else null
    }.toMap()
}

@Composable
internal fun TaobaoRiskWebDialog(
    riskUrl: String,
    presetCookies: List<Pair<String, String>>,
    busy: Boolean,
    onPassed: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val safeUrl = remember(riskUrl) { riskUrl.takeIf(ParcelWebPolicy::isAllowedTaobaoRiskUrl) }
    val holder = remember { mutableStateOf<WebView?>(null) }
    val delivered = remember { AtomicBoolean(false) }
    val cm = remember { CookieManager.getInstance() }

    fun checkCookies() {
        if (safeUrl == null || delivered.get()) return
        val merged = LinkedHashMap<String, String>()
        listOf(
            safeUrl,
            "https://login.m.taobao.com/",
            "https://m.taobao.com/",
            "https://www.taobao.com/",
            "https://h5api.m.taobao.com/",
        ).distinct().forEach { origin ->
            parseCookieHeader(cm.getCookie(origin)).forEach { (k, v) ->
                if (v.isNotBlank()) merged[k] = v
            }
        }
        if (!merged["cookie2"].isNullOrBlank() && !merged["unb"].isNullOrBlank()) {
            val header = merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
            if (delivered.compareAndSet(false, true)) onPassed(header)
        }
    }

    LaunchedEffect(safeUrl) {
        if (safeUrl == null) return@LaunchedEffect
        while (isActive && !delivered.get()) {
            delay(1_000)
            checkCookies()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            delivered.set(true)
            holder.value?.let { w -> w.stopLoading(); w.destroy() }
            holder.value = null
            runCatching {
                cm.removeAllCookies(null)
                cm.flush()
            }
        }
    }
    FullScreenWebDialog(
        title = "淘宝官方登录 / 身份验证",
        tip = "请在官方页面完成登录或身份验证；检测到登录态后自动返回，不记录页面内容",
        canClose = !busy,
        onDismiss = onDismiss,
    ) {
        if (safeUrl == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("验证页地址校验失败，已停止加载", color = MaterialTheme.colorScheme.error)
            }
            return@FullScreenWebDialog
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                // 清理旧登录态后再写入本次风控会话（只使用 adapter 已提供的预置对）。
                cm.removeAllCookies(null)
                cm.flush()
                presetCookies.forEach { (origin, cookie) -> cm.setCookie(origin, cookie) }
                cm.flush()
                WebView(ctx).apply {
                    applyLoginHardening(stripWebViewMarker = true)
                    // 淘宝/阿里跨子域登录与滑块验证需要第三方 Cookie 握手，仅在隔离验证页临时启用并在关闭时清空。
                    cm.setAcceptThirdPartyCookies(this, true)
                    webChromeClient = WebChromeClient().denySensitiveRequests()
                    webViewClient = HardenedNavigationClient(
                        allowedNavigation = ParcelWebPolicy::isAllowedTaobaoNavigation,
                        allowedResource = ParcelWebPolicy::isAllowedTaobaoResource,
                        onFinished = { _, _ -> checkCookies() },
                    )
                    loadUrl(safeUrl)
                    holder.value = this
                }
            },
        )
    }
}

// -------------------------------------------------------------------------
// 拼多多官方二次验证页：无 JS 桥，只读 PDDAccessToken/pdd_user_id Cookie
// -------------------------------------------------------------------------

@Composable
internal fun PddVerifyWebDialog(
    verifyUrl: String,
    busy: Boolean,
    onCookies: (Map<String, String>) -> Unit,
    onManualFinish: () -> Unit,
    onDismiss: () -> Unit,
) {
    val safeUrl = remember(verifyUrl) { verifyUrl.takeIf(ParcelWebPolicy::isAllowedPddNavigation) }
    val holder = remember { mutableStateOf<WebView?>(null) }
    val delivered = remember { AtomicBoolean(false) }
    val cm = remember { CookieManager.getInstance() }

    fun detect() {
        if (safeUrl == null || delivered.get()) return
        val cookies = parseCookieHeader(cm.getCookie(safeUrl))
        if (!cookies["PDDAccessToken"].isNullOrBlank()) {
            // VM 端还会做一次 detectLoginSuccess 与 active 校验，这里只防重复 UI 回调。
            if (delivered.compareAndSet(false, true)) onCookies(cookies)
        }
    }

    LaunchedEffect(safeUrl) {
        if (safeUrl == null) return@LaunchedEffect
        while (isActive && !delivered.get()) {
            delay(1_000)
            detect()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            delivered.set(true)
            holder.value?.let { w -> w.stopLoading(); w.destroy() }
            holder.value = null
        }
    }
    FullScreenWebDialog(
        title = "拼多多安全验证",
        tip = "在官方页面完成验证；若已通过但登录态尚未写入，可点“完成验证”重试收尾",
        canClose = !busy,
        onDismiss = onDismiss,
        trailing = {
            TextButton(onClick = onManualFinish, enabled = !busy) { Text("完成验证") }
        },
    ) {
        if (safeUrl == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("验证页地址校验失败，已停止加载", color = MaterialTheme.colorScheme.error)
            }
            return@FullScreenWebDialog
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                // 清除旧 PDD 验证 Cookie，避免过期 PDDAccessToken 导致误判。
                cm.removeAllCookies(null)
                cm.flush()
                WebView(ctx).apply {
                    applyLoginHardening(desktopUa = true, stripWebViewMarker = true, softwareLayer = true)
                    webChromeClient = WebChromeClient().denySensitiveRequests()
                    webViewClient = HardenedNavigationClient(
                        allowedNavigation = ParcelWebPolicy::isAllowedPddNavigation,
                        allowedResource = ParcelWebPolicy::isAllowedPddResource,
                        onFinished = { _, _ -> detect() },
                    )
                    loadUrl(safeUrl)
                    holder.value = this
                }
            },
        )
    }
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    var depth = 0
    while (current is ContextWrapper && depth < 32) {
        if (current is Activity) return current
        current = current.baseContext
        depth++
    }
    return current as? Activity
}

private enum class CaptchaProvider { JD, SF }

/**
 * 京东 JCAP / 顺丰极验共用的原生模态宿主。
 *
 * 不使用 Compose Dialog + AndroidView：官方验证页在 Compose 互操作层中可能出现 DOM 已加载但
 * WebView 不出帧的问题。这里直接创建普通 android.app.Dialog 窗口，以原生 View 树承载
 * WebView；对话框由当前 Activity 的窗口令牌管理，覆盖在正在显示的登录表单上方，
 * 不启动 Activity、不切页，底层表单与 ViewModel 状态均不丢失。
 *
 * 安全策略：仅允许官方 HTTPS 入口与资源、只读 AndroidCaptcha 桥；京东主文档加载完成后注入
 * postMessage 兼容层，顺丰仅加载本地映射的极验页面。两者均拒绝文件/混合内容/SSL 错误与未授权导航。
 */
private class CompactCaptchaDialog(
    activity: Activity,
    private val safeUrl: String,
    private val onCaptcha: (String) -> Unit,
    private val onDismiss: () -> Unit,
    private val provider: CaptchaProvider = CaptchaProvider.JD,
) : Dialog(activity) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private var webView: WebView? = null
    private lateinit var loadingView: View
    private lateinit var errorView: View
    private var terminal = false
    private var mainFrameFailed = false

    @Volatile
    private var destroyed = false

    private fun dp(value: Int): Int = (value * density + 0.5f).toInt()

    private val loadTimeout = Runnable {
        if (!destroyed && !terminal && ::loadingView.isInitialized &&
            loadingView.visibility == View.VISIBLE
        ) {
            showError()
        }
    }

    init {
        setCancelable(true)
        setCanceledOnTouchOutside(true)
        window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            attributes = attributes.apply { dimAmount = 0.55f }
            setGravity(Gravity.CENTER)
            setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED,
            )
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        val ink = AndroidColor.rgb(27, 27, 31)
        val secondary = AndroidColor.rgb(90, 90, 95)
        val cardColor = AndroidColor.rgb(255, 255, 255)
        val accent = if (provider == CaptchaProvider.SF) {
            AndroidColor.rgb(255, 106, 0)
        } else {
            AndroidColor.rgb(215, 25, 32)
        }
        val titleText = if (provider == CaptchaProvider.SF) "顺丰安全验证" else "京东安全验证"

        val root = CompactCaptchaFrame(context).apply {
            // 点击卡片外的暗色区域也可关闭；返回键由 Dialog 的取消监听处理。
            setOnClickListener { userDismiss() }
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(cardColor)
            }
            clipToOutline = true
            isClickable = true
            // 消费卡片内空白区域的点击，避免冒泡到根布局触发“点击外部关闭”。
            setOnClickListener { }
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(8), dp(8), dp(2))
        }
        val title = TextView(context).apply {
            text = titleText
            textSize = 18f
            setTextColor(ink)
            paint.isFakeBoldText = true
        }
        val close = TextView(context).apply {
            text = "关闭"
            textSize = 15f
            setTextColor(secondary)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(10), dp(14), dp(10))
            contentDescription = "关闭$titleText"
            setOnClickListener { userDismiss() }
        }
        header.addView(
            title,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        header.addView(
            close,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        card.addView(header)

        val content = FrameLayout(context)
        card.addView(
            content,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        val web = WebView(context).apply {
            applyLoginHardening(stripWebViewMarker = true)
            // 与原小程序验证页保持一致：验证媒体资源无需二次手势触发。
            settings.mediaPlaybackRequiresUserGesture = false
            webChromeClient = WebChromeClient().denySensitiveRequests()
        }
        content.addView(
            web,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        webView = web

        val loading = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(cardColor)
            // 加载遮罩同时拦截触摸，避免误触底层尚未显现的验证页。
            isClickable = true
        }
        val progress = ProgressBar(context).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(accent)
        }
        loading.addView(progress, LinearLayout.LayoutParams(dp(36), dp(36)))
        val loadingText = TextView(context).apply {
            text = "正在加载安全验证…"
            textSize = 14f
            setTextColor(secondary)
        }
        loading.addView(
            loadingText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) },
        )
        content.addView(
            loading,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        loadingView = loading

        val error = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(cardColor)
            visibility = View.GONE
            isClickable = true
        }
        val errorText = TextView(context).apply {
            text = "验证页加载失败，请检查网络后重试"
            textSize = 14f
            setTextColor(secondary)
            gravity = Gravity.CENTER
            setPadding(dp(24), 0, dp(24), 0)
        }
        error.addView(
            errorText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        val retry = TextView(context).apply {
            text = "重新加载"
            textSize = 15f
            setTextColor(AndroidColor.WHITE)
            gravity = Gravity.CENTER
            paint.isFakeBoldText = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(accent)
            }
            setPadding(dp(24), dp(10), dp(24), dp(10))
            isClickable = true
            setOnClickListener { retryLoad() }
        }
        error.addView(
            retry,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16) },
        )
        content.addView(
            error,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        errorView = error

        root.addView(card)
        setContentView(root)
        setOnCancelListener { userDismiss() }
        setOnDismissListener { cleanup() }

        val bridge = object {
            @JavascriptInterface
            fun onCaptcha(dataJson: String?) {
                val payload = dataJson ?: return
                if (payload.length > 65_536) return
                mainHandler.post {
                    if (destroyed || terminal) return@post
                    deliverCaptcha(payload)
                }
            }
        }
        web.addJavascriptInterface(bridge, JD_BRIDGE_NAME)
        if (provider == CaptchaProvider.SF) {
            configureSfWebClient(web)
        } else {
            configureJdWebClient(web)
        }
        loadCaptcha()
    }

    private fun configureJdWebClient(web: WebView) {
        web.webViewClient = object : HardenedNavigationClient(
            allowedNavigation = ParcelWebPolicy::isAllowedJdNavigation,
            allowedResource = ParcelWebPolicy::isAllowedJdResource,
            onFinished = { view, _ ->
                if (mainFrameFailed) {
                    showError()
                } else {
                    view.evaluateJavascript(JD_WX_SHIM_JS, null)
                    showContent()
                }
            },
        ) {
            override fun onPageFinished(view: WebView, url: String) {
                if (!ParcelWebPolicy.isAllowedJdNavigation(url)) {
                    showError()
                    super.onPageFinished(view, url)
                    return
                }
                if (mainFrameFailed) {
                    showError()
                    return
                }
                super.onPageFinished(view, url)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                super.onReceivedError(view, request, error)
                if (request.isForMainFrame) {
                    mainFrameFailed = true
                    showError()
                }
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse,
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request.isForMainFrame) {
                    mainFrameFailed = true
                    showError()
                }
            }

            override fun onReceivedSslError(
                view: WebView,
                handler: SslErrorHandler,
                error: SslError,
            ) {
                super.onReceivedSslError(view, handler, error)
                mainFrameFailed = true
                showError()
            }
        }
    }

    private fun configureSfWebClient(web: WebView) {
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()
        val isSfPage: (String) -> Boolean = ParcelWebPolicy::isAllowedAssetUrl
        web.webViewClient = object : HardenedNavigationClient(
            allowedNavigation = { raw ->
                isSfPage(raw) || ParcelWebPolicy.isAllowedGeetestResource(raw)
            },
            allowedResource = { raw ->
                isSfPage(raw) || ParcelWebPolicy.isAllowedGeetestResource(raw)
            },
            onFinished = { _, url ->
                if (isSfPage(url)) {
                    if (mainFrameFailed) showError() else showContent()
                }
            },
        ) {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                val u = request.url
                val raw = u.toString()
                if (isSfPage(raw)) {
                    return loader.shouldInterceptRequest(u) ?: blockedWebResponse(404)
                }
                if (!ParcelWebPolicy.isAllowedGeetestResource(raw)) return blockedWebResponse()
                // 极验 JSONP 在部分 WebView 中被 ORB 拦截；仅对官方脚本端点做受限原生 GET。
                if (request.method == "GET" &&
                    (u.host.equals("gcaptcha4.geetest.com", true) ||
                        u.host.equals("gstatic.geetest.com", true))
                ) {
                    return proxyGeetestGet(raw)
                }
                return null
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (!isSfPage(url)) {
                    showError()
                    return
                }
                super.onPageFinished(view, url)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                super.onReceivedError(view, request, error)
                if (request.isForMainFrame) {
                    mainFrameFailed = true
                    showError()
                }
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse,
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request.isForMainFrame) {
                    mainFrameFailed = true
                    showError()
                }
            }

            override fun onReceivedSslError(
                view: WebView,
                handler: SslErrorHandler,
                error: SslError,
            ) {
                handler.cancel()
                mainFrameFailed = true
                showError()
            }
        }
    }

    private fun loadCaptcha() {
        if (destroyed || terminal) return
        val web = webView ?: return
        loadingView.visibility = View.VISIBLE
        errorView.visibility = View.GONE
        mainFrameFailed = false
        mainHandler.removeCallbacks(loadTimeout)
        mainHandler.postDelayed(loadTimeout, LOAD_TIMEOUT_MS)
        web.stopLoading()
        web.loadUrl(safeUrl)
    }

    private fun retryLoad() {
        if (destroyed || terminal) return
        loadCaptcha()
    }

    private fun showContent() {
        if (destroyed || terminal) return
        mainHandler.removeCallbacks(loadTimeout)
        loadingView.visibility = View.GONE
        errorView.visibility = View.GONE
    }

    private fun showError() {
        if (destroyed || terminal) return
        mainHandler.removeCallbacks(loadTimeout)
        loadingView.visibility = View.GONE
        errorView.visibility = View.VISIBLE
    }

    /** 验证成功：只回调一次，先关闭并清理 WebView，再交给 ViewModel 提取一次性 vt。 */
    private fun deliverCaptcha(payload: String) {
        if (terminal || destroyed) return
        terminal = true
        runCatching { dismiss() }
        cleanup()
        onCaptcha(payload)
    }

    /** 用户关闭：返回键、外部区域或“关闭”按钮均可触发，只回调一次 jdDismissCaptcha。 */
    private fun userDismiss() {
        if (terminal || destroyed) return
        terminal = true
        runCatching { dismiss() }
        cleanup()
        onDismiss()
    }

    /** Compose 侧撤下（jdCaptchaUrl 置 null、离开页面等）：静默关闭，不重复回调。 */
    fun dismissSilently() {
        terminal = true
        if (!destroyed) runCatching { dismiss() }
        cleanup()
    }

    /** show() 失败时兜底，确保已创建的 WebView 不泄漏。 */
    fun abortShow() {
        terminal = true
        runCatching { dismiss() }
        cleanup()
    }

    private fun cleanup() {
        if (destroyed) return
        destroyed = true
        mainHandler.removeCallbacksAndMessages(null)
        webView?.let { web ->
            runCatching { web.stopLoading() }
            runCatching { web.removeJavascriptInterface(JD_BRIDGE_NAME) }
            runCatching { web.destroy() }
        }
        webView = null
    }
}

private class JdCaptchaController {
    private var dialog: CompactCaptchaDialog? = null

    fun show(
        activity: Activity,
        url: String,
        onCaptcha: (String) -> Unit,
        onDismiss: () -> Unit,
    ) {
        dismissSilently()
        val created = CompactCaptchaDialog(
            activity, url, onCaptcha, onDismiss, CaptchaProvider.JD,
        )
        dialog = created
        try {
            created.show()
        } catch (_: Exception) {
            dialog = null
            created.abortShow()
            onDismiss()
        }
    }

    fun dismissSilently() {
        val current = dialog ?: return
        dialog = null
        current.dismissSilently()
    }
}

private class SfCaptchaController {
    private var dialog: CompactCaptchaDialog? = null

    fun show(
        activity: Activity,
        onCaptcha: (String) -> Unit,
        onDismiss: () -> Unit,
    ) {
        dismissSilently()
        val created = CompactCaptchaDialog(
            activity,
            ParcelWebPolicy.SF_CAPTCHA_URL,
            onCaptcha,
            onDismiss,
            CaptchaProvider.SF,
        )
        dialog = created
        try {
            created.show()
        } catch (_: Exception) {
            dialog = null
            created.abortShow()
            onDismiss()
        }
    }

    fun dismissSilently() {
        val current = dialog ?: return
        dialog = null
        current.dismissSilently()
    }
}

private const val LOAD_TIMEOUT_MS = 30_000L

/**
 * 模态卡片容器：根布局铺满 Dialog 窗口以接收卡片外点击，白色卡片本身只占居中一小块。
 * 验证页是固定版式的轻量弹层，不需要铺满整屏；卡片按约 360dp 的紧凑高度呈现，
 * 足以完整承载标题与 JCAP 验证内容。屏幕过矮（如横屏/IME 弹出）时才按可用高度收缩。
 */
private class CompactCaptchaFrame(context: Context) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private val horizontalMargin = (16 * density + 0.5f).toInt()
    private val verticalMargin = (24 * density + 0.5f).toInt()
    private val maxCardWidth = (380 * density + 0.5f).toInt()
    private val preferredCardHeight = (360 * density + 0.5f).toInt()

    init {
        fitsSystemWindows = true
        clipChildren = false
        clipToPadding = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val heightSize = MeasureSpec.getSize(heightMeasureSpec)
        val availableWidth = (widthSize - paddingLeft - paddingRight).coerceAtLeast(0)
        val availableHeight = (heightSize - paddingTop - paddingBottom).coerceAtLeast(0)
        val cardWidth = (availableWidth - horizontalMargin * 2)
            .coerceAtLeast(0)
            .coerceAtMost(maxCardWidth)
        val cardHeight = (availableHeight - verticalMargin * 2)
            .coerceAtMost(preferredCardHeight)
            .coerceAtLeast(0)
        for (index in 0 until childCount) {
            getChildAt(index).measure(
                MeasureSpec.makeMeasureSpec(cardWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(cardHeight, MeasureSpec.EXACTLY),
            )
        }
        setMeasuredDimension(widthSize, heightSize)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val width = right - left
        val height = bottom - top
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val childWidth = child.measuredWidth
            val childHeight = child.measuredHeight
            val childLeft = paddingLeft + (width - paddingLeft - paddingRight - childWidth) / 2
            val childTop = paddingTop + (height - paddingTop - paddingBottom - childHeight) / 2
            child.layout(childLeft, childTop, childLeft + childWidth, childTop + childHeight)
        }
    }
}
