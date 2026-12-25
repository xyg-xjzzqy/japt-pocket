package com.japt.pocket.v2.feature.parcel.auth

import com.aggapp.core.model.Credential
import com.aggapp.core.model.Platform
import com.japt.pocket.v2.feature.parcel.data.ParcelLoginGateway
import com.japt.pocket.v2.feature.parcel.data.ParcelPddAuthResult
import com.japt.pocket.v2.feature.parcel.data.ParcelQrCheckResult
import com.japt.pocket.v2.feature.parcel.data.ParcelTbSelectResult
import com.japt.pocket.v2.feature.parcel.data.ParcelTbSmsResult
import com.japt.pocket.v2.feature.parcel.data.PlatformRegistry
import com.japt.pocket.v2.feature.parcel.data.SessionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.Base64
import javax.inject.Inject

/**
 * 四平台取件登录编排：淘宝短信 + 多账号/iv 风控，京东 JCAP 滑块短信/Cookie，
 * 顺丰极验 v4 + MIMP 短信/YJY-Auth，拼多多 AUTH_LOGIN 扫码 + 二次验证。
 *
 * 这里只编排状态，不复制平台协议。会话由 [SessionRepository] 持久化；
 * 不导出调试日志、不打印 URL/Cookie/短信码，也不启用 WebView 远程调试。
 */
@HiltViewModel
class ParcelLoginViewModel @Inject constructor(
    private val gateway: ParcelLoginGateway,
    private val session: SessionRepository,
) : ViewModel() {

    /** 单测注入假 PlatformRegistry 的兼容入口；生产由 Hilt 走主构造注入 [ParcelLoginGateway]。 */
    constructor(registry: PlatformRegistry, session: SessionRepository) :
        this(ParcelLoginGateway(registry), session)

    private val _state = MutableStateFlow(ParcelLoginUiState())
    val state: StateFlow<ParcelLoginUiState> = _state.asStateFlow()

    private var smsPhone = ""
    private var sfPhone = ""
    private var lastTbUniqId = ""

    private var pddQrJob: Job? = null
    private var pddSecretKey = ""
    private var pddTicket = ""
    private var pddVat = ""
    private var pddSalt = ""

    init {
        viewModelScope.launch {
            session.loginStates.collect { states ->
                _state.value = _state.value.copy(loginStates = states)
            }
        }
        refreshLoginStates()
    }

    // ---------------------------------------------------------------------
    // 弹窗生命周期 / 登录态
    // ---------------------------------------------------------------------

    /** 打开某平台的登录弹窗。拼多多会立即开始生成二维码；其他平台等待用户输入。 */
    fun openLogin(platform: Platform) {
        when (platform) {
            Platform.PDD -> startPddQrLogin()
            Platform.TAOBAO, Platform.JD, Platform.SF -> {
                if (_state.value.activePlatform == platform && !_state.value.busy) return
                begin(platform)
            }
        }
    }

    /** 关闭弹窗并清除临时挑战材料。网络请求进行中时不接受关闭，避免结果落到已关闭的界面。 */
    fun closeLogin() {
        if (_state.value.busy) return
        resetTransient(active = null)
    }

    /** 是否已有本平台凭据（持久化读取，不等同于 checkAlive 通过）。 */
    fun isLoggedIn(platform: Platform): Boolean = session.credentials.value.containsKey(platform)

    fun refreshLoginStates(force: Boolean = false) {
        gateway.verifyAll(session, force = force)
    }

    fun consumeMessage() {
        if (_state.value.message != null) {
            _state.value = _state.value.copy(message = null, messageIsError = false)
        }
    }

    fun logout(platform: Platform) {
        if (_state.value.busy) return
        if (_state.value.activePlatform == platform) resetTransient(active = null)
        viewModelScope.launch {
            session.clear(platform)
            _state.value = _state.value.copy(message = "${platform.label}登录态已清除")
            refreshLoginStates(force = true)
        }
    }

    /** 开始一个新的弹窗流程；清空上一平台留在内存里的所有临时字段。 */
    private fun begin(platform: Platform): Boolean {
        if (_state.value.busy) {
            _state.value = _state.value.copy(message = "正在处理，请稍候")
            return false
        }
        resetTransient(active = platform)
        return true
    }

    private fun resetTransient(active: Platform?) {
        pddQrJob?.cancel()
        pddQrJob = null
        clearPddChallenge()
        smsPhone = ""
        sfPhone = ""
        lastTbUniqId = ""
        _state.value = ParcelLoginUiState(
            loginStates = _state.value.loginStates,
            activePlatform = active,
        )
    }

    private fun clearPddChallenge() {
        pddSecretKey = ""
        pddTicket = ""
        pddVat = ""
        pddSalt = ""
    }

    // ---------------------------------------------------------------------
    // 淘宝：短信协议登录 → 多账号 → 官方 iv 风控 / 官方网页兜底
    // ---------------------------------------------------------------------

    fun tbUpdatePhone(phone: String) {
        if (_state.value.busy) return
        val normalized = phone.filter(Char::isDigit).take(11)
        val current = _state.value
        if (normalized == current.tbPhoneInput) return
        if (normalized != smsPhone) smsPhone = ""
        _state.value = current.copy(
            tbPhoneInput = normalized,
            smsSent = false,
            message = null,
            messageIsError = false,
        )
    }

    fun sendTaobaoSms(phone: String) {
        val p = phone.trim()
        if (!p.isPhoneNumber()) {
            _state.value = _state.value.copy(message = "请输入 11 位手机号", messageIsError = true)
            return
        }
        if (!begin(Platform.TAOBAO)) return
        smsPhone = p
        _state.value = _state.value.copy(tbPhoneInput = p)
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, message = null, messageIsError = false)
            try {
                gateway.taobaoSendSms(p)
                _state.value = _state.value.copy(
                    busy = false, smsSent = true, message = "验证码已发送", messageIsError = false,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    busy = false, smsSent = false,
                    message = "发送失败：${safeError(e)}", messageIsError = true,
                )
            }
        }
    }

    fun loginTaobao(smsCode: String) {
        val code = smsCode.trim()
        if (smsPhone.isEmpty()) {
            _state.value = _state.value.copy(message = "请先获取验证码", messageIsError = true)
            return
        }
        if (code.isEmpty()) {
            _state.value = _state.value.copy(message = "请输入短信验证码", messageIsError = true)
            return
        }
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, message = null, messageIsError = false)
            try {
                when (val r = gateway.taobaoSmsLogin(smsPhone, code)) {
                    is ParcelTbSmsResult.Done -> {
                        session.upsert(r.credential)
                        smsPhone = ""
                        _state.value = ParcelLoginUiState(
                            loginStates = _state.value.loginStates,
                            message = "淘宝登录成功",
                        )
                        refreshLoginStates()
                    }
                    is ParcelTbSmsResult.NeedSelect -> {
                        _state.value = _state.value.copy(
                            busy = false, smsSent = false, tbAccounts = r.accounts,
                            message = null, messageIsError = false,
                        )
                    }
                    is ParcelTbSmsResult.RiskCheck -> enterTbRiskCheck(r.url)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    busy = false,
                    message = "登录失败：${safeError(e)}",
                    messageIsError = true,
                )
            }
        }
    }

    /** 协议短信登录受限时，打开淘宝官方 H5 登录页（独立隔离 WebView），验证通过后回传登录态。 */
    fun openTaobaoWebLogin() {
        if (_state.value.busy) return
        val savedPhone = _state.value.tbPhoneInput
        val url = gateway.taobaoLoginUrl()
        if (!ParcelWebPolicy.isAllowedTaobaoRiskUrl(url)) {
            _state.value = _state.value.copy(
                message = "官方登录页地址校验失败", messageIsError = true,
            )
            return
        }
        _state.value = _state.value.copy(
            activePlatform = Platform.TAOBAO,
            tbPhoneInput = savedPhone,
            busy = false,
            tbAccounts = emptyList(),
            tbRiskUrl = url,
            tbWebviewCookies = emptyList(),
            message = null,
            messageIsError = false,
        )
    }

    /** 手机号绑定多个淘宝账号时由用户选定一个，再走 continue.htm 收尾。 */
    fun tbSelectAccount(uniqId: String) {
        if (uniqId.isBlank() || _state.value.busy) return
        lastTbUniqId = uniqId
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, message = null)
            try {
                when (val r = gateway.taobaoSelectAccount(lastTbUniqId)) {
                    is ParcelTbSelectResult.Done -> {
                        session.upsert(r.credential)
                        lastTbUniqId = ""
                        smsPhone = ""
                        _state.value = ParcelLoginUiState(
                            loginStates = _state.value.loginStates,
                            message = "淘宝登录成功",
                        )
                        refreshLoginStates()
                    }
                    is ParcelTbSelectResult.RiskCheck -> enterTbRiskCheck(r.url)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 保留 activePlatform=TAOBAO，让用户能重新发码。
                _state.value = _state.value.copy(
                    busy = false, tbAccounts = emptyList(), tbRiskUrl = null,
                    tbWebviewCookies = emptyList(),
                    message = "账号登录失败：${safeError(e)}，可重新发送验证码",
                    messageIsError = true,
                )
            }
        }
    }

    private fun enterTbRiskCheck(url: String) {
        if (!ParcelWebPolicy.isAllowedTaobaoRiskUrl(url)) {
            _state.value = _state.value.copy(
                busy = false, tbAccounts = emptyList(), tbRiskUrl = null,
                tbWebviewCookies = emptyList(),
                message = "验证页地址不受信任，已停止加载",
                messageIsError = true,
            )
            return
        }
        // Cookie 只放入内存态供 WebView 宿主写入 CookieManager，不写入任何日志。
        val cookies = gateway.taobaoLoginCookieHeader.split("; ").filter { it.contains('=') }
            .map { "https://www.taobao.com/" to "$it; Domain=.taobao.com; Path=/" }
        _state.value = _state.value.copy(
            busy = false, tbAccounts = emptyList(), tbRiskUrl = url, tbWebviewCookies = cookies,
            message = null, messageIsError = false,
        )
    }

    /**
     * 风控 WebView 检测到 cookie2 与 unb 后调用。先同步消费 URL，挡住并发轮询的重复提交；
     * contextToken 已消费，不能重试 selectAccount。
     */
    fun tbRiskCheckPassed(webviewCookieHeader: String) {
        if (_state.value.tbRiskUrl.isNullOrEmpty()) return
        _state.value = _state.value.copy(tbRiskUrl = null)
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, message = null, messageIsError = false)
            try {
                val cred = gateway.taobaoCompleteRiskCheck(webviewCookieHeader)
                session.upsert(cred)
                smsPhone = ""
                _state.value = ParcelLoginUiState(
                    loginStates = _state.value.loginStates,
                    message = "淘宝登录成功",
                )
                refreshLoginStates()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    busy = false, tbRiskUrl = null, tbWebviewCookies = emptyList(),
                    message = "淘宝登录失败：${safeError(e)}，可重新发送验证码",
                    messageIsError = true,
                )
            }
        }
    }

    fun tbDismissRiskCheck() {
        if (_state.value.busy) return
        _state.value = _state.value.copy(
            tbRiskUrl = null, tbWebviewCookies = emptyList(),
            message = "已取消，可重新发送验证码",
        )
    }

    fun tbDismissAccountSelect() {
        if (_state.value.busy) return
        _state.value = _state.value.copy(tbAccounts = emptyList(), message = "已取消，可重新发送验证码")
    }

    // ---------------------------------------------------------------------
    // 拼多多：二维码 → auth/ticket → 短信二次验证 / 知识题 / 官方验证页
    // ---------------------------------------------------------------------

    fun startPddQrLogin() {
        if (!begin(Platform.PDD)) return
        _state.value = _state.value.copy(pddQrOpen = true, pddQrHint = "正在生成二维码…")
        pddQrJob = viewModelScope.launch {
            try {
                genLoop@ while (kotlin.coroutines.coroutineContext.isActive) {
                    val qr = gateway.pddGenQr()
                    if (!isPddDialogAlive()) return@launch
                    pddSecretKey = qr.secretKey
                    _state.value = _state.value.copy(
                        pddQrContent = qr.qrContent,
                        pddQrHint = "在拼多多 App 中扫码并确认登录；二维码过期会自动刷新",
                    )
                    val ticket = pollPddQr(qr.secretKey) ?: return@launch
                    if (ticket.isEmpty()) {
                        if (isPddDialogAlive()) {
                            _state.value = _state.value.copy(
                                pddQrHint = "二维码已过期，正在刷新…", pddQrContent = null,
                            )
                        }
                        continue@genLoop
                    }
                    if (!isPddDialogAlive()) return@launch
                    pddTicket = ticket
                    _state.value = _state.value.copy(pddQrHint = "已确认，正在换取登录态…")
                    when (val auth = gateway.pddAuthTicket(pddTicket, qr.secretKey)) {
                        is ParcelPddAuthResult.Ok -> {
                            onPddQrSuccess(auth.credential)
                            return@launch
                        }
                        is ParcelPddAuthResult.NeedVerify -> {
                            if (isPddDialogAlive()) handlePddVerify(auth.verifyAuthToken)
                            return@launch
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isPddDialogAlive()) {
                    _state.value = ParcelLoginUiState(
                        loginStates = _state.value.loginStates,
                        message = "扫码登录失败：${safeError(e)}",
                    )
                    clearPddChallenge()
                }
            }
        }
    }

    private fun isPddDialogAlive(): Boolean =
        _state.value.activePlatform == Platform.PDD && _state.value.pddQrOpen

    /** 轮询同一二维码；弹窗关闭/切平台返回 null，过期返回空串触发重新 genQr。 */
    private suspend fun pollPddQr(secretKey: String): String? {
        while (kotlin.coroutines.coroutineContext.isActive) {
            if (!isPddDialogAlive()) return null
            when (val r = gateway.pddCheckQr(secretKey)) {
                is ParcelQrCheckResult.Ticket -> return r.ticket
                is ParcelQrCheckResult.Expired -> return ""
                is ParcelQrCheckResult.Waiting -> delay(3_000)
            }
        }
        return null
    }

    /** 54002：Text(1..3) 原生短信二次验证；type 101 拉知识题；其余走官方验证页。 */
    private suspend fun handlePddVerify(vat: String) {
        pddVat = vat
        var type = -1
        try {
            pddSalt = gateway.pddVcPreCkSalt(vat)
            type = gateway.pddObtainCaptcha(vat, pddSalt)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // obtainCaptcha 被拒时保留官方 WebView 兜底，不把响应写入日志。
        }
        if (type in 1..3) {
            _state.value = _state.value.copy(
                pddSmsVerifySent = true, pddQrHint = "安全验证：短信验证码已发送到绑定手机号",
                message = null,
            )
            return
        }
        val quiz = try {
            gateway.pddChallengeCaptcha(vat, pddSalt)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (quiz != null) {
            _state.value = _state.value.copy(
                pddQrHint = "安全验证：请选择正确答案", pddQuiz = quiz,
                pddQuizOrder = if (quiz.questionOrder > 0) quiz.questionOrder else 1,
                pddQuizMsg = null, pddQuizMsgIsError = false, message = null, messageIsError = false,
            )
            return
        }
        // 题目拉取失败：按参考实现刷新一次 vat，再回退到官方验证页；不把 URL 写日志。
        pddVat = try {
            when (val again = gateway.pddAuthTicket(pddTicket, pddSecretKey)) {
                is ParcelPddAuthResult.NeedVerify -> again.verifyAuthToken
                is ParcelPddAuthResult.Ok -> {
                    onPddQrSuccess(again.credential)
                    return
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            vat
        }
        if (isPddDialogAlive()) {
            _state.value = _state.value.copy(
                pddQrOpen = false, pddVerifyUrl = pddVerifyPageUrl(),
                pddQrHint = null, pddQuiz = null,
            )
        }
    }

    /**
     * type=101：提交所选选项；0=全部通过收尾，3002=拉取下一题（多题验证第 1 题答对也会返回 3002，
     * 须结合服务端题号推进与提示词区分“继续下一题”与“答案不正确”，不可把第 1 题答对误报为答错）。
     */
    fun pddAnswerQuiz(optionKeys: List<String>) {
        val q = _state.value.pddQuiz ?: return
        if (_state.value.busy) return
        val keys = optionKeys.distinct()
        if (keys.isEmpty() || keys.any { it !in q.options }) {
            _state.value = _state.value.copy(pddQuizMsg = "请选择有效选项", pddQuizMsgIsError = true)
            return
        }
        viewModelScope.launch {
            _state.value = _state.value.copy(
                busy = true, pddQuizMsg = null, pddQuizMsgIsError = false,
                message = null, messageIsError = false,
            )
            try {
                val verify = gateway.pddChallengeVerifyDetailed(
                    vat = pddVat,
                    salt = pddSalt,
                    questionId = q.questionId,
                    optionKeys = keys,
                    questionOrderNumber = _state.value.pddQuizOrder,
                )
                when (verify.code) {
                    0 -> when (val auth = gateway.pddAuthTicket(pddTicket, pddSecretKey, pddVat, 1)) {
                        is ParcelPddAuthResult.Ok -> onPddQrSuccess(auth.credential)
                        is ParcelPddAuthResult.NeedVerify -> {
                            _state.value = _state.value.copy(
                                busy = false, pddQuiz = null,
                                message = "验证通过但服务端仍要求验证，请重新扫码",
                                messageIsError = true,
                            )
                        }
                    }
                    3002 -> {
                        val next = verify.nextQuestion ?: gateway.pddChallengeCaptcha(pddVat, pddSalt)
                        _state.value = if (next != null) {
                            val serverSaidWrong = isPddQuizWrongMessage(verify.message)
                            val stayedSameStep = q.questionOrder > 0 &&
                                next.questionOrder > 0 &&
                                next.questionOrder <= q.questionOrder
                            val isWrong = serverSaidWrong || stayedSameStep
                            val nextOrder = if (next.questionOrder > 0) {
                                next.questionOrder
                            } else {
                                _state.value.pddQuizOrder + 1
                            }
                            val prompt = when {
                                isWrong -> verify.message.ifBlank { "答案不正确，请重新作答" }
                                next.questionOrder > 1 -> "第 ${next.questionOrder - 1} 题已提交，请继续回答第 ${next.questionOrder} 题"
                                else -> "上一题已提交，请继续完成下一题验证"
                            }
                            _state.value.copy(
                                busy = false,
                                pddQuiz = next,
                                pddQuizOrder = nextOrder,
                                pddQuizMsg = prompt,
                                pddQuizMsgIsError = isWrong,
                            )
                        } else {
                            _state.value.copy(
                                busy = false, pddQuiz = null,
                                message = "验证异常，请关闭后重新扫码",
                                messageIsError = true,
                            )
                        }
                    }
                    else -> _state.value = _state.value.copy(
                        busy = false,
                        pddQuizMsg = verify.message.ifBlank { "提交失败（code=${verify.code}），请重试" },
                        pddQuizMsgIsError = true,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    busy = false,
                    pddQuizMsg = "提交失败：${safeError(e)}",
                    pddQuizMsgIsError = true,
                )
            }
        }
    }

    private fun isPddQuizWrongMessage(raw: String): Boolean {
        if (raw.isBlank()) return false
        val lower = raw.lowercase()
        return listOf("错误", "不正确", "有误", "答错", "失败", "wrong", "incorrect", "invalid")
            .any { it in lower }
    }

    /** 官方二次验证页；参数供页面自身定位，必须 URL 编码，且只存于内存。 */
    private fun pddVerifyPageUrl(): String {
        fun q(v: String): String = java.net.URLEncoder.encode(v, "UTF-8")
        return "https://mobile.yangkeduo.com/psnl_verification.html" +
            "?VerifyAuthToken=${q(pddVat)}&secret_key=${q(pddSecretKey)}" +
            "&ticket=${q(pddTicket)}&from=qr_code_login"
    }

    /** 拼多多短信二次验证：userVerify → auth/ticket(status=1) → 原生凭据落库。 */
    fun pddVerifySms(code: String) {
        val sms = code.trim()
        if (sms.isEmpty()) {
            _state.value = _state.value.copy(message = "请输入短信验证码")
            return
        }
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, message = null)
            try {
                if (!gateway.pddUserVerify(pddVat, pddSalt, sms)) {
                    _state.value = _state.value.copy(
                        busy = false, message = "验证码校验未通过，请重试",
                    )
                    return@launch
                }
                when (val auth = gateway.pddAuthTicket(pddTicket, pddSecretKey, pddVat, 1)) {
                    is ParcelPddAuthResult.Ok -> onPddQrSuccess(auth.credential)
                    is ParcelPddAuthResult.NeedVerify -> {
                        _state.value = _state.value.copy(
                            busy = false, pddQrOpen = false, pddVerifyUrl = pddVerifyPageUrl(),
                            pddSmsVerifySent = false, pddQuiz = null, message = null,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    busy = false, message = "验证失败：${safeError(e)}",
                )
            }
        }
    }

    /** 仅官方拼多多验证页的 Cookie 检测命中后由宿主调用；凭据直接 upsert，不经过提示/日志。 */
    fun onPddWebViewCookies(cookies: Map<String, String>) {
        if (_state.value.busy || _state.value.activePlatform != Platform.PDD ||
            _state.value.pddVerifyUrl == null
        ) return
        val cred = gateway.pddDetectLogin(cookies) ?: return
        onPddWebViewCredential(cred)
    }

    fun onPddWebViewCredential(cred: Credential) {
        if (cred.platform != Platform.PDD || _state.value.busy ||
            _state.value.activePlatform != Platform.PDD || _state.value.pddVerifyUrl == null
        ) return
        // 同步占用 busy，挡住 Cookie 轮询和“完成验证”按钮的重复收尾。
        _state.value = _state.value.copy(busy = true)
        viewModelScope.launch {
            session.upsert(cred)
            pddQrJob = null
            clearPddChallenge()
            _state.value = ParcelLoginUiState(
                loginStates = _state.value.loginStates,
                message = "拼多多登录成功",
            )
            refreshLoginStates()
        }
    }

    /** WebView 已过验证但页面未落 Cookie 时，用同一组内存挑战参数补发 auth/ticket(status=1)。 */
    fun pddManualFinishVerify() {
        if (_state.value.busy) return
        if (pddTicket.isEmpty() || pddVat.isEmpty()) {
            _state.value = _state.value.copy(message = "验证会话已失效，请重新扫码")
            return
        }
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, message = null)
            try {
                when (val auth = gateway.pddAuthTicket(pddTicket, pddSecretKey, pddVat, 1)) {
                    is ParcelPddAuthResult.Ok -> onPddQrSuccess(auth.credential)
                    is ParcelPddAuthResult.NeedVerify -> {
                        _state.value = _state.value.copy(
                            busy = false,
                            message = "服务端仍要求验证（可能已过期），请关闭后重新扫码",
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    busy = false, message = "收尾失败：${safeError(e)}",
                )
            }
        }
    }

    fun pddDismissVerifyUrl() {
        if (_state.value.busy) return
        resetTransient(active = null)
        _state.value = _state.value.copy(message = "已取消验证，可重新扫码")
    }

    private suspend fun onPddQrSuccess(cred: Credential) {
        session.upsert(cred)
        pddQrJob = null
        clearPddChallenge()
        _state.value = ParcelLoginUiState(
            loginStates = _state.value.loginStates,
            message = "拼多多登录成功",
        )
        refreshLoginStates()
    }

    fun dismissPddQr() {
        if (_state.value.busy) return
        resetTransient(active = null)
    }

    // ---------------------------------------------------------------------
    // 京东：prepare → JCAP 滑块 → vt 发码 → 验码；手工 pt_key + pin
    // ---------------------------------------------------------------------

    fun jdUpdatePhone(phone: String) {
        if (_state.value.busy) return
        val normalized = phone.filter(Char::isDigit).take(11)
        val current = _state.value
        if (normalized == current.jdPhoneInput) return
        _state.value = current.copy(
            jdPhoneInput = normalized,
            jdSmsSent = false,
            message = null,
            messageIsError = false,
        )
    }

    fun jdPrepareSms(phone: String) {
        val p = phone.trim()
        if (!p.isPhoneNumber()) {
            _state.value = _state.value.copy(message = "请输入 11 位手机号", messageIsError = true)
            return
        }
        if (!begin(Platform.JD)) return
        _state.value = _state.value.copy(jdPhoneInput = p)
        viewModelScope.launch {
            _state.value = _state.value.copy(
                busy = true, message = null, messageIsError = false, jdSmsSent = false,
            )
            try {
                val url = gateway.jdPrepareSms(p)
                if (!ParcelWebPolicy.isAllowedJdCaptchaUrl(url)) {
                    error("验证页地址校验失败")
                }
                _state.value = _state.value.copy(busy = false, jdCaptchaUrl = url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    busy = false, message = "准备失败：${safeError(e)}", messageIsError = true,
                )
            }
        }
    }

    /** JCAP 页面 postMessage → AndroidCaptcha → 这里提取 vt；支持三种 data 包裹层级。 */
    fun jdOnCaptchaResult(dataJson: String) {
        if (_state.value.busy || _state.value.jdCaptchaUrl == null) return
        // 同步关桥并占用 busy：一次滑块只允许换一次 vt / 发一次短信。
        _state.value = _state.value.copy(busy = true, jdCaptchaUrl = null, message = null)
        if (dataJson.length > 65_536) {
            _state.value = _state.value.copy(busy = false, message = "验证回调异常，请重试")
            return
        }
        viewModelScope.launch {
            try {
                val root = org.json.JSONObject(dataJson)
                val vt = root.optString("vt").ifEmpty {
                    root.optJSONObject("data")?.optString("vt").orEmpty()
                }.ifEmpty {
                    root.optJSONObject("data")?.optJSONObject("data")?.optString("vt").orEmpty()
                }
                if (vt.isBlank() || vt.length > 8_192) {
                    _state.value = _state.value.copy(busy = false, message = "验证未通过，请重试")
                    return@launch
                }
                gateway.jdSendSmsWithVt(vt)
                _state.value = _state.value.copy(
                    busy = false, jdSmsSent = true, message = "验证码已发送",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    busy = false, jdCaptchaUrl = null,
                    message = "发送验证码失败：${safeError(e)}", messageIsError = true,
                )
            }
        }
    }

    fun jdDismissCaptcha() {
        if (_state.value.busy) return
        _state.value = _state.value.copy(jdCaptchaUrl = null)
    }

    fun jdVerifySms(smsCode: String) {
        val code = smsCode.trim()
        if (code.isEmpty()) {
            _state.value = _state.value.copy(message = "请输入短信验证码", messageIsError = true)
            return
        }
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, message = null, messageIsError = false)
            try {
                val cred = gateway.jdVerifySms(code)
                session.upsert(cred)
                _state.value = ParcelLoginUiState(
                    loginStates = _state.value.loginStates,
                    message = "京东登录成功",
                )
                refreshLoginStates()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    busy = false, message = "登录失败：${safeError(e)}", messageIsError = true,
                )
            }
        }
    }

    fun loginJd(ptKey: String, pin: String) {
        val key = ptKey.trim()
        val name = pin.trim()
        if (key.isEmpty() || name.isEmpty()) {
            _state.value = _state.value.copy(message = "pt_key 与 pin 均必填")
            return
        }
        if (!begin(Platform.JD)) return
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, message = null)
            try {
                val cred = gateway.jdLoginWithCookie(key, name)
                session.upsert(cred)
                _state.value = ParcelLoginUiState(
                    loginStates = _state.value.loginStates,
                    message = "京东凭据已保存",
                )
                refreshLoginStates()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    busy = false, message = "保存失败：${safeError(e)}",
                )
            }
        }
    }

    // ---------------------------------------------------------------------
    // 顺丰：极验 v4 → MIMP 短信；手工 YJY-Auth
    // ---------------------------------------------------------------------

    fun sfUpdatePhone(phone: String) {
        if (_state.value.busy) return
        val normalized = phone.filter(Char::isDigit).take(11)
        val current = _state.value
        if (normalized == current.sfPhoneInput) return
        // 验证码/验证结果都绑定原手机号；号码一改就要求重新获取，避免用 A 的验证码登录 B。
        if (normalized != sfPhone) sfPhone = ""
        _state.value = current.copy(
            sfPhoneInput = normalized,
            sfSmsSent = false,
            message = null,
        )
    }

    fun sfStartCaptcha(phone: String) {
        val p = phone.trim()
        if (!p.isPhoneNumber()) {
            _state.value = _state.value.copy(message = "请输入 11 位手机号")
            return
        }
        if (!begin(Platform.SF)) return
        sfPhone = p
        _state.value = _state.value.copy(
            sfPhoneInput = p,
            sfGeetestOpen = true,
            message = null,
        )
    }

    /** 极验四件套回调；pass_token 一次性，收到回调即关闭 WebView，失败后需重新过滑块。 */
    fun sfOnCaptchaResult(dataJson: String) {
        if (_state.value.busy || !_state.value.sfGeetestOpen) return
        // pass_token 一次性：在任何挂起之前同步关桥并占用 busy，挡住重复回调。
        _state.value = _state.value.copy(busy = true, sfGeetestOpen = false, message = null)
        if (dataJson.length > 65_536) {
            _state.value = _state.value.copy(busy = false, message = "验证回调异常，请重试")
            return
        }
        viewModelScope.launch {
            try {
                val r = org.json.JSONObject(dataJson)
                val gt = mapOf(
                    "lot_number" to r.optString("lot_number"),
                    "captcha_output" to r.optString("captcha_output"),
                    "pass_token" to r.optString("pass_token"),
                    "gen_time" to r.optString("gen_time"),
                )
                if (gt.values.any { it.isBlank() } || gt.values.any { it.length > 8_192 }) {
                    _state.value = _state.value.copy(
                        busy = false, sfSmsSent = false, message = "验证未通过，请重试",
                    )
                    return@launch
                }
                gateway.sfSendSms(sfPhone, gt)
                _state.value = _state.value.copy(
                    busy = false, sfSmsSent = true, message = "验证码已发送",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    busy = false, sfGeetestOpen = false, sfSmsSent = false,
                    message = "发送失败：${safeError(e)}", messageIsError = true,
                )
            }
        }
    }

    fun sfDismissCaptcha() {
        if (_state.value.busy) return
        _state.value = _state.value.copy(sfGeetestOpen = false)
    }

    fun loginSfSms(smsCode: String) {
        val code = smsCode.trim()
        if (sfPhone.isEmpty()) {
            _state.value = _state.value.copy(message = "请先获取验证码", messageIsError = true)
            return
        }
        if (code.isEmpty()) {
            _state.value = _state.value.copy(message = "请输入短信验证码", messageIsError = true)
            return
        }
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, message = null, messageIsError = false)
            try {
                val cred = gateway.sfLoginWithSms(sfPhone, code)
                session.upsert(cred)
                sfPhone = ""
                _state.value = ParcelLoginUiState(
                    loginStates = _state.value.loginStates,
                    message = if (cred.extra.containsKey("staticSeg")) {
                        "顺丰登录成功（身份码可本地生成）"
                    } else {
                        "顺丰登录成功（静态段稍后自动重试）"
                    },
                )
                refreshLoginStates()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    busy = false, message = "登录失败：${safeError(e)}", messageIsError = true,
                )
            }
        }
    }

    fun loginSf(token: String, onSuccess: suspend (Credential) -> Unit = {}) {
        val t = token.trim()
        if (t.isEmpty()) {
            _state.value = _state.value.copy(message = "请粘贴 YJY-Auth token")
            return
        }
        if (!begin(Platform.SF)) return
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, message = null)
            try {
                val exp = decodeJwtExp(t)
                val cred = Credential(
                    platform = Platform.SF,
                    token = t,
                    extra = if (exp != null) mapOf("exp" to exp.toString()) else emptyMap(),
                    capturedAt = System.currentTimeMillis(),
                )
                val saved = try {
                    val staticSeg = gateway.sfFetchStaticSeg(cred)
                    cred.copy(extra = cred.extra + ("staticSeg" to staticSeg))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // 即使暂未取到静态段也保存；后续 checkAlive 会标出失效态，便于用户重登。
                    cred
                }
                session.upsert(saved)
                onSuccess(saved)
                _state.value = ParcelLoginUiState(
                    loginStates = _state.value.loginStates,
                    message = "顺丰凭据已保存",
                )
                refreshLoginStates()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    busy = false, message = "保存失败：${safeError(e)}",
                )
            }
        }
    }

    // ---------------------------------------------------------------------
    // 内部工具：仅在内存里解析，不记录输入或异常原文
    // ---------------------------------------------------------------------

    private fun String.isPhoneNumber(): Boolean = length == 11 && all { it in '0'..'9' }

    /** HS256 JWT payload 的 exp；仅用于本地记录过期时间，不验签、不输出 token。 */
    private fun decodeJwtExp(token: String): Long? {
        return try {
            val parts = token.split('.')
            if (parts.size < 2) return null
            val payload = parts[1]
            if (payload.length > 16_384) return null
            val json = String(Base64.getUrlDecoder().decode(padBase64(payload)))
            Regex("\"exp\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toLongOrNull()
        } catch (_: Exception) {
            null
        }
    }

    private fun padBase64(s: String): String {
        val b = s.replace('-', '+').replace('_', '/')
        return b + "=".repeat((4 - b.length % 4) % 4)
    }

    private fun safeError(e: Throwable): String {
        val raw = e.message?.trim().orEmpty()
        if (raw.isEmpty()) return "操作未完成"
        var clean = raw.replace(secretAssignment) { m -> "${m.groupValues[1]}=***" }
        clean = clean.replace(longOpaqueValue, "***")
        return clean.take(160)
    }

    companion object {
        private val secretAssignment = Regex(
            """(?i)\b(token|cookie|pt_key|pt_pin|passwd|passcode|smscode|sms_code|verify_token|VerifyAuthToken|secret_key|ticket|mobile|phone|password)\b\s*[=:]\s*[^\s,;&}\]"']+""",
        )
        private val longOpaqueValue = Regex("""[A-Za-z0-9+/_\-]{40,}={0,2}""")
    }
}
