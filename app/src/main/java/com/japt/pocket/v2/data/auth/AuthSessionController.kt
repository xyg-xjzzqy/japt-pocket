package com.japt.pocket.v2.data.auth

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.error.toUserMessage
import com.japt.pocket.v2.core.network.BpmCookies
import com.japt.pocket.v2.core.network.LibCookies
import com.japt.pocket.v2.core.network.MemoryCookieJar
import com.japt.pocket.v2.core.network.PortalCookies
import com.japt.pocket.v2.core.network.ZfCookies
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.domain.auth.AccountChangeGuard
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.auth.AuthIdentityPolicy
import com.japt.pocket.v2.domain.auth.CasCaptchaChallenge
import com.japt.pocket.v2.domain.auth.CasTokenPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class AuthAccountInfo(
    val initialized: Boolean = false,
    val casConnected: Boolean = false,
    val casAccountHint: String? = null,
    val casIssuedAt: Long = 0L,
    val zfConnected: Boolean = false,
    val zfAccountHint: String? = null,
    val zfLoginAt: Long = 0L,
    val autoReloginEnabled: Boolean = true,
    val hasSavedCredentials: Boolean = false,
    val lastSessionAlert: String? = null,
    val lastSessionAlertAt: Long = 0L,
) {
    val connectedKinds: Set<AuthKind>
        get() = buildSet {
            if (casConnected) add(AuthKind.CAS)
            if (zfConnected) add(AuthKind.ZF)
        }
}

data class UnifiedLoginReport(
    val casOk: Boolean,
    val zfOutcome: ZfLoginOutcome?,
)

/**
 * 2.1 纯原生双身份认证与无感保活中枢（零 WebView 依赖）。
 *
 * 并发约束：
 * - casEpoch / zfEpoch 是单调递增的“操作意图代次”。显式登录、退出会推进代次；
 *   在途的静默续签或旧响应只有在代次未变化时才允许写回 TokenStore 与 CookieJar。
 * - casAutoReloginEpoch / zfAutoReloginEpoch 是保活偏好的代次，关闭/修改保活会让在途静默续签失效，
 *   但不会作废在途的显式登录；显式登录提交时仍以提交时刻的当前偏好决定是否保存本次凭据。
 *   显式“不记住”只清除本套密码，不改全局保活开关，也不误删另一套会话的凭据。
 * - casAccountEpoch / zfAccountEpoch 是“账号代次”，只在显式切换/退出账号时递增，供各业务缓存隔离；
 *   后台静默续签同一账号不会推进它，也不应导致页面数据被清空。
 */
@Singleton
class AuthSessionController @Inject constructor(
    private val tokenStore: TokenStore,
    private val casClient: CasClient,
    private val zfAuthClient: ZfAuthClient,
    private val cacheStore: EncryptedCacheStore,
    @PortalCookies private val portalCookieJar: MemoryCookieJar,
    @LibCookies private val libCookieJar: MemoryCookieJar,
    @BpmCookies private val bpmCookieJar: MemoryCookieJar,
    @ZfCookies private val zfCookieJar: MemoryCookieJar,
    private val widgetAccountGuard: AccountChangeGuard = AccountChangeGuard.NoOp,
) {
    private val initScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val casReloginMutex = Mutex()
    private val zfReloginMutex = Mutex()
    /** 串行化“提交新身份 + 清理旧账号缓存”这一整段，避免旧登录的迟到清理删掉新账号缓存。 */
    private val sessionCommitMutex = Mutex()
    private val casStateLock = Any()
    private val zfStateLock = Any()

    @Volatile private var casEpoch = 0L
    @Volatile private var casAutoReloginEpoch = 0L
    @Volatile private var zfEpoch = 0L
    @Volatile private var zfAutoReloginEpoch = 0L
    @Volatile private var lastCasSilentAttemptAt = 0L
    @Volatile private var lastZfSilentAttemptAt = 0L

    private val _accountInfo = MutableStateFlow(AuthAccountInfo())
    val accountInfo: StateFlow<AuthAccountInfo> = _accountInfo.asStateFlow()

    private val _connectedKinds = MutableStateFlow<Set<AuthKind>>(emptySet())
    val connectedKinds: StateFlow<Set<AuthKind>> = _connectedKinds.asStateFlow()

    /** 登录态变化（含静默续签）时递增，用于刷新依赖连接状态的页面参数。 */
    private val _casSessionVersion = MutableStateFlow(0L)
    val casSessionVersion: StateFlow<Long> = _casSessionVersion.asStateFlow()

    private val _zfSessionVersion = MutableStateFlow(0L)
    val zfSessionVersion: StateFlow<Long> = _zfSessionVersion.asStateFlow()

    /** 只在显式切换/退出统一认证账号时递增；静默续签同一账号不递增。 */
    private val _casAccountEpoch = MutableStateFlow(0L)
    val casAccountEpoch: StateFlow<Long> = _casAccountEpoch.asStateFlow()

    /** 只在显式切换/退出教务账号时递增；静默续签同一账号不递增。 */
    private val _zfAccountEpoch = MutableStateFlow(0L)
    val zfAccountEpoch: StateFlow<Long> = _zfAccountEpoch.asStateFlow()

    fun currentCasAccountEpoch(): Long = _casAccountEpoch.value

    fun currentZfAccountEpoch(): Long = _zfAccountEpoch.value

    /**
     * 仅当当前 CAS 账号代次仍等于 [expectedAccountEpoch] 时，在会话提交锁内执行 [block]。
     *
     * 换号/退出的“推进 CAS 账号代次 + 清理 CAS 归属缓存”也持有同一把 [sessionCommitMutex]：
     * 因此 CAS 归属缓存的发布与清理不会交错——要么发布先完成、随后被换号/退出清掉；
     * 要么换号/退出先完成、这里发现代次已变而放弃发布，旧账号结果不会在清理后落盘。
     * 同一账号续连不推进账号代次，因此仍允许在途结果写入该账号自己的缓存。
     *
     * @return true 表示 [block] 已执行；false 表示发起请求的 CAS 账号已退出或切换，调用方应丢弃结果。
     */
    suspend fun commitCasCacheIfCurrent(
        expectedAccountEpoch: Long,
        block: suspend () -> Unit,
    ): Boolean = sessionCommitMutex.withLock {
        val current = synchronized(casStateLock) { _casAccountEpoch.value == expectedAccountEpoch }
        if (!current) return@withLock false
        block()
        true
    }

    init {
        initScope.launch {
            publish()
        }
    }

    fun isConnected(kind: AuthKind): Boolean = kind in _connectedKinds.value

    fun setAutoReloginEnabled(enabled: Boolean) {
        synchronized(casStateLock) {
            // 与 CAS / ZF 的显式登录提交共用状态锁，保证“读取当前偏好 + 保存/清理密码”是一个原子步骤。
            // 固定先 cas 再 zf；登录提交只持有各自的一把锁，不会形成反向加锁。
            synchronized(zfStateLock) {
                casAutoReloginEpoch += 1L
                zfAutoReloginEpoch += 1L
                lastCasSilentAttemptAt = 0L
                lastZfSilentAttemptAt = 0L
                tokenStore.autoReloginEnabled = enabled
                if (!enabled) tokenStore.clearSavedCredentials()
            }
        }
        zfAuthClient.cancelPending()
        publish()
    }

    /**
     * 在已持有对应 stateLock 的登录提交区里落地本次凭据保存策略。
     * - 请求方明确不记住（rememberRequested=false）只清本套密码，不修改全局保活开关，也不删除另一套会话凭据；
     * - 若提交时全局保活已关闭，则绝不重新落盘密码，并按全局关闭语义清掉所有已保存密码。
     */
    private fun applyCredentialPersistenceLocked(
        rememberRequested: Boolean,
        saveOwnPassword: () -> Unit,
        clearOwnPassword: () -> Unit,
    ) {
        val autoReloginEnabled = tokenStore.autoReloginEnabled
        if (rememberRequested && autoReloginEnabled) {
            saveOwnPassword()
        } else {
            clearOwnPassword()
            if (!autoReloginEnabled) tokenStore.clearSavedCredentials()
        }
    }

    fun prefilledAccount(kind: AuthKind): String = when (kind) {
        AuthKind.CAS -> tokenStore.casAccountHint?.takeIf { it.isNotBlank() }
            ?: tokenStore.zfAccountHint.orEmpty()
        AuthKind.ZF -> tokenStore.zfAccountHint?.takeIf { it.isNotBlank() }
            ?: tokenStore.casAccountHint.orEmpty()
    }

    fun prefilledPassword(kind: AuthKind): String {
        if (!tokenStore.autoReloginEnabled) return ""
        return when (kind) {
            // 统一认证密码与教务本地密码是两套凭据，不再互相回填，避免把“备用直登”误导成同一个密码
            AuthKind.CAS -> tokenStore.casSavedPassword.orEmpty()
            AuthKind.ZF -> tokenStore.zfSavedPassword.orEmpty()
        }
    }

    fun describeCasSessionForDiag(): String {
        val usable = CasTokenPolicy.isUsable(tokenStore.casTgt)
        val hint = tokenStore.casAccountHint?.takeIf { it.isNotBlank() }?.let { "（尾号 ${it.takeLast(4)}）" }.orEmpty()
        val keep = if (tokenStore.autoReloginEnabled && tokenStore.hasSavedCredentials()) " · 无感续签已就绪" else ""
        return if (usable) "已连接统一认证$hint$keep" else "未连接统一认证"
    }

    // ── CAS ──────────────────────────────────────────────────────────────────

    suspend fun fetchCasCaptcha(): CasCaptchaChallenge? =
        casClient.fetchKaptcha()?.let { CasCaptchaChallenge(uid = it.uid, content = it.content) }

    suspend fun loginCas(
        account: String,
        password: String,
        captcha: CasCaptchaChallenge?,
        captchaCode: String?,
        otpCode: String? = null,
        rememberCredentials: Boolean = tokenStore.autoReloginEnabled,
    ) {
        val trimmedAccount = account.trim()
        // 新登录立即取得新的操作代次，任何在途静默续签（CAS 或教务）都不得再写回旧账号状态。
        val epoch = synchronized(casStateLock) {
            casEpoch += 1L
            casEpoch
        }
        synchronized(zfStateLock) { zfEpoch += 1L }
        zfAuthClient.cancelPending()

        val result = casClient.login(
            account = trimmedAccount,
            password = password,
            service = SchoolConfig.CAS_DEFAULT_SERVICE,
            captcha = captcha?.let { CasClient.Captcha(uid = it.uid, content = it.content) },
            captchaCode = captchaCode?.trim(),
            otpCode = otpCode?.trim(),
        )
        sessionCommitMutex.withLock {
            val accountChanged = synchronized<Boolean?>(casStateLock) {
                if (casEpoch != epoch) {
                    null
                } else {
                    // 同一账号重新认证只是换新 TGT，不是切换身份：不能推进账号代次，
                    // 否则完美校园、电费云账号等独立会话会被误判为换号而整体清除。
                    val changed = AuthIdentityPolicy.isAccountSwitch(tokenStore.casAccountHint, trimmedAccount)
                    tokenStore.casTgt = result.tgt
                    tokenStore.casTgtIssuedAt = System.currentTimeMillis()
                    // 显式登录成功是全新的会话起点，不能被此前的静默续签冷却窗口拦住。
                    lastCasSilentAttemptAt = 0L
                    tokenStore.casAccountHint = trimmedAccount
                    // 网络期间用户可能已关闭保活或修改了保存密码的选项：提交时一律以当前偏好为准，
                    // 不能把发起请求时捕获的旧 rememberCredentials 写回去。
                    applyCredentialPersistenceLocked(
                        rememberRequested = rememberCredentials,
                        saveOwnPassword = { tokenStore.casSavedPassword = password },
                        clearOwnPassword = { tokenStore.casSavedPassword = null },
                    )
                    portalCookieJar.clear()
                    libCookieJar.clear()
                    bpmCookieJar.clear()
                    // 版本在旧账号数据清理完之后才广播；先推进账号代次，防止旧发布穿过清理窗口。
                    if (changed) _casAccountEpoch.update { it + 1L }
                    changed
                }
            } ?: run {
                throw AppError.Business("登录会话已被新的操作取代，请重试")
            }
            if (accountChanged) {
                // 只有真正换号才清掉 CAS/ZF 归属的缓存并解绑旧教务会话；
                // 同一账号的重新连接保留已有教务会话、完美校园会话和缓存。
                runCatching { cacheStore.clearOwner(AuthKind.CAS) }
                // 先作废旧 ZF 身份（推进其账号代次），再清 ZF 缓存，避免旧 ZF 写入落在两次清理之间。
                runCatching { invalidateZfForAccountChange() }
                runCatching { cacheStore.clearOwner(AuthKind.ZF) }
                // 课表/提醒/快递快照不区分 CAS/ZF；真正换号时一并清掉，同账号重连则保留桌面数据。
                runCatching { widgetAccountGuard.clearForAccountChange() }
                synchronized(zfStateLock) { _zfSessionVersion.update { it + 1L } }
            }
            synchronized(casStateLock) {
                if (casEpoch == epoch) _casSessionVersion.update { it + 1L }
            }
        }
        publish()
    }

    /** 只作废旧教务身份并推进账号代次；会话版本由调用方在缓存清理完成后广播。 */
    private fun invalidateZfForAccountChange() {
        zfAuthClient.invalidateSession()
        synchronized(zfStateLock) {
            val had = tokenStore.zfLoggedIn || !tokenStore.zfAccountHint.isNullOrBlank() || tokenStore.zfCookiesJson != null
            tokenStore.clearZf()
            if (had) _zfAccountEpoch.update { it + 1L }
        }
    }

    /**
     * 一次输入学号密码，先完成统一身份认证（CAS），若开启联动则立即用 CAS 票据免密换取新教务会话；
     * 若开启本地硬件加密保活，则仅在本机 Keystore 内加密保存统一认证凭据供后台静默续签。
     */
    suspend fun loginUnified(
        account: String,
        password: String,
        captcha: CasCaptchaChallenge?,
        captchaCode: String?,
        otpCode: String? = null,
        alsoConnectZf: Boolean = true,
        rememberCredentials: Boolean = tokenStore.autoReloginEnabled,
        onStage: (String) -> Unit = {},
    ): UnifiedLoginReport {
        onStage(if (alsoConnectZf) "1/2 正在验证统一身份认证…" else "正在验证统一认证…")
        loginCas(
            account = account,
            password = password,
            captcha = captcha,
            captchaCode = captchaCode,
            otpCode = otpCode,
            rememberCredentials = rememberCredentials,
        )
        val zfOutcome = if (alsoConnectZf) {
            onStage("2/2 统一认证已连接，正在免密连接教务…")
            runCatching {
                loginZfWithCas(account)
            }.getOrElse { ZfLoginOutcome.Error("统一认证已连接，但教务免密连接未完成，可稍后单独重试教务连接") }
        } else {
            null
        }
        return UnifiedLoginReport(casOk = true, zfOutcome = zfOutcome)
    }

    /**
     * 后台静默续签 CAS TGT（仅在开启加密凭据保活且已保存凭据时尝试）。
     * 学校 CAS 现在每次登录都要图形验证码：这里会先取一张验证码、离线识别出算式答案再提交；
     * 识别失败/验证码过期时自动换图重试（最多 [CAPTCHA_MAX_ATTEMPTS] 次），全程无需用户参与。
     * 只有明确返回「账号或密码错误」才会清除本地保存的密码，验证码问题不会影响已保存凭据。
     * 只有操作代次、保存的账号和保活开关在全程未变化时才允许把新 TGT 写回。
     */
    suspend fun trySilentReloginCas(): Boolean = casReloginMutex.withLock {
        val epoch: Long
        val preferenceEpoch: Long
        val account: String
        val password: String
        synchronized(casStateLock) {
            if (!tokenStore.autoReloginEnabled) return@withLock false
            account = tokenStore.casAccountHint?.takeIf { it.isNotBlank() } ?: return@withLock false
            password = tokenStore.casSavedPassword?.takeIf { it.isNotBlank() } ?: return@withLock false
            epoch = casEpoch
            preferenceEpoch = casAutoReloginEpoch
        }
        val now = System.currentTimeMillis()
        if (now - lastCasSilentAttemptAt < SILENT_RETRY_COOLDOWN_MS) {
            return@withLock CasTokenPolicy.isUsable(tokenStore.casTgt)
        }
        lastCasSilentAttemptAt = now
        try {
            var attempt = 0
            while (attempt < CAPTCHA_MAX_ATTEMPTS) {
                if (!isCasSilentStillValid(epoch, account, preferenceEpoch)) return@withLock false
                attempt++
                val solved = fetchSolvedCasCaptcha() ?: continue
                if (!isCasSilentStillValid(epoch, account, preferenceEpoch)) return@withLock false
                val res = try {
                    casClient.login(
                        account = account,
                        password = password,
                        service = SchoolConfig.CAS_DEFAULT_SERVICE,
                        captcha = solved.first,
                        captchaCode = solved.second,
                        otpCode = null,
                    )
                } catch (_: AppError.CaptchaRequired) {
                    // 识别偏差或验证码已失效：换一张重试，绝不清除已保存的密码
                    continue
                } catch (_: AppError.BadCredentials) {
                    // 密码已修改，清除失效密码避免重复错误尝试锁号；旧操作不得清掉新账号刚保存的密码
                    synchronized(casStateLock) {
                        if (casEpoch == epoch && casAutoReloginEpoch == preferenceEpoch && tokenStore.casAccountHint == account) {
                            tokenStore.casSavedPassword = null
                        }
                    }
                    publish()
                    return@withLock false
                }
                val committed = synchronized(casStateLock) {
                    if (casEpoch != epoch || casAutoReloginEpoch != preferenceEpoch || !tokenStore.autoReloginEnabled || tokenStore.casAccountHint != account) {
                        false
                    } else {
                        tokenStore.casTgt = res.tgt
                        tokenStore.casTgtIssuedAt = System.currentTimeMillis()
                        portalCookieJar.clear()
                        libCookieJar.clear()
                        bpmCookieJar.clear()
                        _casSessionVersion.update { it + 1L }
                        true
                    }
                }
                if (committed) {
                    publish()
                    return@withLock true
                }
                return@withLock false
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun isCasSilentStillValid(epoch: Long, account: String, preferenceEpoch: Long): Boolean =
        synchronized(casStateLock) {
            casEpoch == epoch && casAutoReloginEpoch == preferenceEpoch &&
                tokenStore.autoReloginEnabled && tokenStore.casAccountHint == account
        }

    /**
     * 预取一张 CAS 图形验证码并在后台线程完成本地离线识别。
     * @return 「验证码 + 答案」；网络抖动、空白图或字形不在已知样式内时返回 null，由调用方换图重试。
     */
    private suspend fun fetchSolvedCasCaptcha(): Pair<CasClient.Captcha, String>? {
        repeat(CAPTCHA_FETCH_ATTEMPTS) {
            val captcha = runCatching { casClient.fetchKaptcha() }.getOrNull() ?: return@repeat
            val solution = withContext(Dispatchers.Default) {
                runCatching { CasCaptchaDecoder.solve(captcha.content) }.getOrNull()
            } ?: return@repeat
            return captcha to solution.answer
        }
        return null
    }

    /** 用当前 TGT 向 CAS 申请业务票据；只有 TGT 仍属于同一操作代次时才允许更新签发时间。 */
    private suspend fun mintServiceTicket(tgt: String, service: String, expectedEpoch: Long): String {
        val loginToken = if (service == SchoolConfig.ZF_SSO_URL) SchoolConfig.ZF_SSO_LOGIN_TOKEN else null
        val st = casClient.serviceTicket(tgt, service, loginToken)
        synchronized(casStateLock) {
            if (casEpoch != expectedEpoch || tokenStore.casTgt != tgt) {
                throw AppError.ReLoginRequired("统一认证会话已变更，请重试")
            }
            tokenStore.casTgtIssuedAt = System.currentTimeMillis()
        }
        publish()
        return st
    }

    suspend fun requireServiceTicket(service: String): String {
        var tgt = tokenStore.casTgt.takeIf { CasTokenPolicy.isUsable(it) }
        if (tgt == null && trySilentReloginCas()) {
            tgt = tokenStore.casTgt.takeIf { CasTokenPolicy.isUsable(it) }
        }
        if (tgt == null) {
            throw AppError.ReLoginRequired("还没有连接统一身份认证，请先登录")
        }
        val epoch = synchronized(casStateLock) { casEpoch }
        return try {
            mintServiceTicket(tgt, service, epoch)
        } catch (e: AppError.ReLoginRequired) {
            // 旧票据失败时，如果当前已经换成另一个账号/代次，只报告冲突，绝不清理新会话。
            if (!isSameCasToken(tgt, epoch)) {
                throw AppError.ReLoginRequired("统一认证会话已变更，请重试")
            }
            // TGT 过期时先尝试后台无感续签，成功则立刻重新签发 ST 对上层完全透明
            if (trySilentReloginCas()) {
                val freshTgt = tokenStore.casTgt.takeIf { CasTokenPolicy.isUsable(it) }
                if (freshTgt != null && isSameCasToken(freshTgt, epoch)) {
                    return try {
                        mintServiceTicket(freshTgt, service, epoch)
                    } catch (e2: AppError.ReLoginRequired) {
                        invalidateCasTokenIf(freshTgt, epoch)
                        throw e2
                    }
                }
            }
            invalidateCasTokenIf(tgt, epoch)
            throw e
        }
    }

    private fun isSameCasToken(tgt: String, epoch: Long): Boolean = synchronized(casStateLock) {
        casEpoch == epoch && tokenStore.casTgt == tgt
    }

    private fun invalidateCasTokenIf(tgt: String, expectedEpoch: Long) {
        val changed = synchronized(casStateLock) {
            if (casEpoch != expectedEpoch || tokenStore.casTgt != tgt) {
                false
            } else {
                clearCasSessionLocked()
                true
            }
        }
        if (changed) publish()
    }

    /** 只由仍持有当前代次的失效检测调用；内部假定已持有 casStateLock。 */
    private fun clearCasSessionLocked() {
        casEpoch += 1L
        tokenStore.casTgt = null
        tokenStore.casTgtIssuedAt = 0L
        portalCookieJar.clear()
        libCookieJar.clear()
        bpmCookieJar.clear()
        _casSessionVersion.update { it + 1L }
    }

    fun invalidateCasToken() {
        synchronized(casStateLock) {
            clearCasSessionLocked()
        }
        publish()
    }

    // ── 正方教务（100% 纯原生 + 无感续签） ────────────────────────────────────

    suspend fun fetchZfCaptcha(): ByteArray? = zfAuthClient.fetchCaptchaImage()

    /**
     * 统一认证票据免密连接新教务（主路径）：
     * CAS TGT → 教务专用 ST（service=ZF_SSO_URL）→ jwxt /sso/lyiotlogin?ticket=ST-... → 教务会话 Cookie。
     */
    suspend fun loginZfWithCas(account: String? = null): ZfLoginOutcome {
        val opGen = synchronized(zfStateLock) {
            zfEpoch += 1L
            lastZfSilentAttemptAt = 0L
            zfEpoch
        }
        zfAuthClient.invalidateSession()
        return zfReloginMutex.withLock {
            loginZfWithCasLocked(account, opGen, explicit = true)
        }
    }

    private fun isSameZfEpoch(epoch: Long): Boolean = synchronized(zfStateLock) { zfEpoch == epoch }

    /** 静默 ZF 续签观察到的保活偏好代次是否仍有效；关闭/修改偏好都会推进代次。 */
    private fun isZfSilentPreferenceCurrent(preferenceEpoch: Long): Boolean =
        synchronized(zfStateLock) { zfAutoReloginEpoch == preferenceEpoch }

    /** 回退到本地密码直登或提交其结果前，除代次外还要求全局保活此刻仍为开启。 */
    private fun isZfSilentStillValid(epoch: Long, preferenceEpoch: Long): Boolean =
        synchronized(zfStateLock) {
            zfEpoch == epoch &&
                zfAutoReloginEpoch == preferenceEpoch &&
                tokenStore.autoReloginEnabled
        }

    private suspend fun loginZfWithCasLocked(
        account: String?,
        expectedZfEpoch: Long,
        explicit: Boolean = false,
        expectedAutoReloginEpoch: Long? = null,
    ): ZfLoginOutcome {
        if (!isSameZfEpoch(expectedZfEpoch)) return ZfLoginOutcome.Error("登录会话已被新的操作取代，请重试。")
        if (expectedAutoReloginEpoch != null && !isZfSilentPreferenceCurrent(expectedAutoReloginEpoch)) {
            return ZfLoginOutcome.Error("自动续签设置已变化，请重试。")
        }
        val ticket = try {
            requireServiceTicket(SchoolConfig.ZF_SSO_URL)
        } catch (e: AppError) {
            clearZfSessionIfEpoch(expectedZfEpoch, expectedAutoReloginEpoch)
            return ZfLoginOutcome.Error(e.toUserMessage())
        }
        if (!isSameZfEpoch(expectedZfEpoch)) return ZfLoginOutcome.Error("登录会话已被新的操作取代，请重试。")
        if (expectedAutoReloginEpoch != null && !isZfSilentPreferenceCurrent(expectedAutoReloginEpoch)) {
            return ZfLoginOutcome.Error("自动续签设置已变化，请重试。")
        }
        val outcome = zfAuthClient.loginWithServiceTicket(ticket)
        if (outcome is ZfLoginOutcome.Success) {
            sessionCommitMutex.withLock {
                var zfAccountChanged = false
                val committed = synchronized(zfStateLock) {
                    if (zfEpoch != expectedZfEpoch ||
                        (expectedAutoReloginEpoch != null && zfAutoReloginEpoch != expectedAutoReloginEpoch)
                    ) {
                        false
                    } else {
                        val hint = account?.trim()?.takeIf { it.isNotBlank() }
                            ?: tokenStore.casAccountHint?.takeIf { it.isNotBlank() }
                            ?: tokenStore.zfAccountHint
                        zfAccountChanged = explicit && AuthIdentityPolicy.isAccountSwitch(tokenStore.zfAccountHint, hint)
                        tokenStore.zfLoggedIn = true
                        tokenStore.zfLoginAt = System.currentTimeMillis()
                        tokenStore.zfAccountHint = hint
                        // 票据模式不依赖教务本地密码；无感续签由 CAS 会话完成
                        tokenStore.zfSavedPassword = null
                    // 账号代次先推进，供缓存归属 fence 立即挡住旧账号的在途写入；
                    // 会话版本必须等旧账号数据清理完再推进，否则课表页会先看到“已连接且版本变化”，
                    // 在 Room 尚未回流空列表时误判为无需同步并永久记下该版本。
                    if (zfAccountChanged) _zfAccountEpoch.update { it + 1L }
                    true
                    }
                }
                if (!committed) {
                    // 迟到的成功结果属于旧代次：其 Cookie 只会留在临时 Jar 或已被新操作清掉。
                    if (explicit) zfAuthClient.cancelPending()
                    return ZfLoginOutcome.Error("登录会话已被新的操作取代，请重试。")
                }
                if (zfAccountChanged) {
                    // 只有切换了教务账号才清旧身份的成绩/教务缓存；同一账号重连保留缓存。
                    runCatching { cacheStore.clearOwner(AuthKind.ZF) }
                    runCatching { widgetAccountGuard.clearForAccountChange() }
                }
                synchronized(zfStateLock) {
                    // 清理期间若已有新的登录/退出取得新操作代次，由新操作负责版本推进。
                    if (zfEpoch == expectedZfEpoch) _zfSessionVersion.update { it + 1L }
                }
                publish()
            }
            return outcome
        }
        clearZfSessionIfEpoch(expectedZfEpoch, expectedAutoReloginEpoch)
        return outcome
    }

    suspend fun loginZfNative(
        account: String,
        password: String,
        captchaCode: String? = null,
        rememberCredentials: Boolean = tokenStore.autoReloginEnabled,
    ): ZfLoginOutcome {
        val trimmedAccount = account.trim()
        val opGen = synchronized(zfStateLock) {
            zfEpoch += 1L
            lastZfSilentAttemptAt = 0L
            if (tokenStore.zfLoggedIn) {
                tokenStore.zfLoggedIn = false
                tokenStore.zfLoginAt = 0L
                _zfSessionVersion.update { it + 1L }
            }
            tokenStore.zfSavedPassword = null
            zfEpoch
        }
        zfAuthClient.invalidateSession()
        val outcome = zfAuthClient.loginNative(trimmedAccount, password, captchaCode)
        if (outcome is ZfLoginOutcome.Success) {
            sessionCommitMutex.withLock {
                var zfAccountChanged = false
                val committed = synchronized(zfStateLock) {
                    if (zfEpoch != opGen) {
                        false
                    } else {
                        zfAccountChanged = AuthIdentityPolicy.isAccountSwitch(tokenStore.zfAccountHint, trimmedAccount)
                        tokenStore.zfLoggedIn = true
                        tokenStore.zfLoginAt = System.currentTimeMillis()
                        tokenStore.zfAccountHint = trimmedAccount
                        // 网络期间用户可能已关闭保活：提交时以此刻全局偏好为准，旧请求不得重新开启或落盘密码。
                        applyCredentialPersistenceLocked(
                            rememberRequested = rememberCredentials,
                            saveOwnPassword = { tokenStore.zfSavedPassword = password },
                            clearOwnPassword = { tokenStore.zfSavedPassword = null },
                        )
                        // 先推进账号代次并清旧缓存，完成后再广播新的会话版本。
                        if (zfAccountChanged) _zfAccountEpoch.update { it + 1L }
                        true
                    }
                }
                if (!committed) return ZfLoginOutcome.Error("登录会话已被新的操作取代，请重试。")
                if (zfAccountChanged) {
                    // 直接登录其他教务账号：旧账号的 ZF 缓存不再属于当前会话。
                    runCatching { cacheStore.clearOwner(AuthKind.ZF) }
                    runCatching { widgetAccountGuard.clearForAccountChange() }
                }
                val versionCommitted = synchronized(zfStateLock) {
                    if (zfEpoch != opGen) {
                        false
                    } else {
                        _zfSessionVersion.update { it + 1L }
                        true
                    }
                }
                if (!versionCommitted) {
                    publish()
                    return ZfLoginOutcome.Error("登录会话已被新的操作取代，请重试。")
                }
                publish()
            }
        } else {
            synchronized(zfStateLock) {
                if (zfEpoch == opGen && trimmedAccount.isNotBlank()) {
                    tokenStore.zfAccountHint = trimmedAccount
                }
            }
        }
        publish()
        return outcome
    }

    /**
     * 新教务会话超时（通常 20~30 分钟）时后台无感续签：
     * 1. 优先用统一认证 TGT 重新换教务票据（TGT 失效且已保存统一认证凭据时先自动续签 TGT，含验证码离线识别）；
     * 2. 仅当统一认证不可用时，才回退到已保存的正方本地密码 RSA 直登。
     * 续签期间若用户显式登录/退出（zfEpoch 变化），或关闭/修改保活偏好（zfAutoReloginEpoch 变化），
     * 旧续签结果一律丢弃。
     */
    suspend fun trySilentReloginZf(): Boolean {
        return zfReloginMutex.withLock {
            val (opGen, preferenceEpoch) = synchronized(zfStateLock) {
                val casAccount = tokenStore.casAccountHint?.takeIf { it.isNotBlank() }
                val zfAccount = tokenStore.zfAccountHint?.takeIf { it.isNotBlank() }
                val accountConflict = casAccount != null && zfAccount != null &&
                    !AuthIdentityPolicy.isSameAccount(casAccount, zfAccount)
                // 有可用的 CAS TGT 却缺少 CAS 账号提示时无法证明与独立教务账号一致，同样拒绝自动换号。
                val unverifiableSsoIdentity = casAccount == null && zfAccount != null &&
                    CasTokenPolicy.isUsable(tokenStore.casTgt)
                if (accountConflict || unverifiableSsoIdentity) {
                    // 交还登录页处理；不发起 CAS/教务请求，也不改写任一会话或已保存凭据。
                    return@withLock false
                }
                zfEpoch to zfAutoReloginEpoch
            }
            val now = System.currentTimeMillis()
            if (now - lastZfSilentAttemptAt < SILENT_RETRY_COOLDOWN_MS) {
                return@withLock tokenStore.zfLoggedIn
            }

            val canTrySso = CasTokenPolicy.isUsable(tokenStore.casTgt) ||
                (
                    tokenStore.autoReloginEnabled &&
                        !tokenStore.casSavedPassword.isNullOrBlank() &&
                        !tokenStore.casAccountHint.isNullOrBlank()
                    )
            val canTryNative = tokenStore.autoReloginEnabled &&
                !tokenStore.zfSavedPassword.isNullOrBlank() &&
                !tokenStore.zfAccountHint.isNullOrBlank()
            if (!canTrySso && !canTryNative) return@withLock false
            lastZfSilentAttemptAt = now

            // 主路径：CAS 票据免密续签教务会话
            if (canTrySso) {
                val ssoOutcome = runCatching {
                    loginZfWithCasLocked(
                        tokenStore.zfAccountHint?.takeIf { it.isNotBlank() }
                            ?: tokenStore.casAccountHint?.takeIf { it.isNotBlank() },
                        expectedZfEpoch = opGen,
                        explicit = false,
                        expectedAutoReloginEpoch = preferenceEpoch,
                    )
                }.getOrNull()
                if (ssoOutcome is ZfLoginOutcome.Success) return@withLock true
                if (!isSameZfEpoch(opGen) || !isZfSilentPreferenceCurrent(preferenceEpoch)) return@withLock false
            }

            // 兜底：仅统一认证不可用时，尝试正方本地密码直登。必须重新读取凭据，避免使用已被清除的旧密码。
            if (!isZfSilentStillValid(opGen, preferenceEpoch)) return@withLock false
            val account = tokenStore.zfAccountHint?.takeIf { it.isNotBlank() } ?: return@withLock false
            val password = tokenStore.zfSavedPassword?.takeIf { it.isNotBlank() } ?: return@withLock false
            if (!isZfSilentStillValid(opGen, preferenceEpoch)) return@withLock false
            val outcome = runCatching { zfAuthClient.loginNative(account, password, captchaCode = null) }
                .getOrNull()
            val result = synchronized(zfStateLock) {
                if (zfEpoch != opGen ||
                    zfAutoReloginEpoch != preferenceEpoch ||
                    !tokenStore.autoReloginEnabled
                ) {
                    return@synchronized false
                }
                when (outcome) {
                    ZfLoginOutcome.Success -> {
                        tokenStore.zfLoggedIn = true
                        tokenStore.zfLoginAt = System.currentTimeMillis()
                        tokenStore.zfAccountHint = account
                        tokenStore.zfSavedPassword = password
                        _zfSessionVersion.update { it + 1L }
                        true
                    }
                    is ZfLoginOutcome.BadCredentials -> {
                        tokenStore.zfSavedPassword = null
                        zfAuthClient.cancelPending()
                        if (tokenStore.zfLoggedIn) {
                            tokenStore.zfLoggedIn = false
                            _zfSessionVersion.update { it + 1L }
                        }
                        false
                    }
                    else -> {
                        zfAuthClient.cancelPending()
                        if (tokenStore.zfLoggedIn) {
                            tokenStore.zfLoggedIn = false
                            _zfSessionVersion.update { it + 1L }
                        }
                        false
                    }
                }
            }
            publish()
            result
        }
    }

    /** 只有发起请求时观察到的会话版本仍是当前版本，才允许把连接标记为恢复。 */
    fun markZfSessionAlive(expectedVersion: Long): Boolean {
        val changed = synchronized(zfStateLock) {
            if (_zfSessionVersion.value != expectedVersion) return@synchronized false
            if (!tokenStore.zfLoggedIn) {
                tokenStore.zfLoggedIn = true
                if (tokenStore.zfLoginAt <= 0L) tokenStore.zfLoginAt = System.currentTimeMillis()
                _zfSessionVersion.update { it + 1L }
                true
            } else {
                false
            }
        }
        if (changed) publish()
        return changed
    }

    /** 只有失效观测对应的仍是当前会话版本时才清理，旧请求迟到的 401/302 不得打断新登录。 */
    fun markZfSessionLost(expectedVersion: Long) {
        val changed = synchronized(zfStateLock) {
            if (_zfSessionVersion.value != expectedVersion) return@synchronized false
            zfAuthClient.cancelPending()
            zfCookieJar.clear()
            if (tokenStore.zfLoggedIn) {
                tokenStore.zfLoggedIn = false
                tokenStore.lastSessionAlert = "教务系统会话已失效（可能在其他设备登录或超时）"
                tokenStore.lastSessionAlertAt = System.currentTimeMillis()
                _zfSessionVersion.update { it + 1L }
                true
            } else {
                false
            }
        }
        if (changed) publish()
    }

    /** 内部：续签某代次失败时清理教务会话；会话或静默续签观察到的偏好代次已变化则什么都不做。 */
    private fun clearZfSessionIfEpoch(expectedEpoch: Long, expectedAutoReloginEpoch: Long? = null) {
        val changed = synchronized(zfStateLock) {
            if (zfEpoch != expectedEpoch) return@synchronized false
            if (expectedAutoReloginEpoch != null && zfAutoReloginEpoch != expectedAutoReloginEpoch) {
                return@synchronized false
            }
            zfAuthClient.cancelPending()
            zfCookieJar.clear()
            if (tokenStore.zfLoggedIn) {
                tokenStore.zfLoggedIn = false
                _zfSessionVersion.update { it + 1L }
                true
            } else {
                false
            }
        }
        if (changed) publish()
    }

    // ── 独立退出与加密缓存清理 ───────────────────────────────────────────────

    suspend fun signOut(kind: AuthKind) = withContext(NonCancellable) {
        sessionCommitMutex.withLock {
            when (kind) {
                AuthKind.CAS -> {
                    val opGen = synchronized(casStateLock) {
                        casEpoch += 1L
                        lastCasSilentAttemptAt = 0L
                        tokenStore.clearCas()
                        tokenStore.putSecret("bx_logistics_session_v1", null)
                        portalCookieJar.clear()
                        libCookieJar.clear()
                        bpmCookieJar.clear()
                        _casAccountEpoch.update { it + 1L }
                        casEpoch
                    }
                    runCatching { cacheStore.clearOwner(AuthKind.CAS) }
                    runCatching { widgetAccountGuard.clearForAccountChange() }
                    synchronized(casStateLock) {
                        if (casEpoch == opGen) _casSessionVersion.update { it + 1L }
                    }
                    publish()
                }
                AuthKind.ZF -> {
                    val opGen = synchronized(zfStateLock) {
                        zfEpoch += 1L
                        lastZfSilentAttemptAt = 0L
                        tokenStore.clearZf()
                        _zfAccountEpoch.update { it + 1L }
                        zfEpoch
                    }
                    zfAuthClient.invalidateSession()
                    runCatching { cacheStore.clearOwner(AuthKind.ZF) }
                    runCatching { widgetAccountGuard.clearForAccountChange() }
                    synchronized(zfStateLock) {
                        if (zfEpoch == opGen) _zfSessionVersion.update { it + 1L }
                    }
                    publish()
                }
            }
        }
    }

    fun clearSavedCredentialsOnly() {
        synchronized(casStateLock) {
            synchronized(zfStateLock) {
                casAutoReloginEpoch += 1L
                zfAutoReloginEpoch += 1L
                tokenStore.clearSavedCredentials()
            }
        }
        publish()
    }

    fun recordSessionAlert(message: String) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        synchronized(casStateLock) {
            tokenStore.lastSessionAlert = clean
            tokenStore.lastSessionAlertAt = System.currentTimeMillis()
        }
        publish()
    }

    fun clearSessionAlert() {
        synchronized(casStateLock) {
            tokenStore.lastSessionAlert = null
            tokenStore.lastSessionAlertAt = 0L
        }
        publish()
    }

    suspend fun clearAllEncryptedCache() = withContext(NonCancellable) {
        // 与 CAS 缓存发布共用会话提交锁：手动清缓存要么先于发布完成（随后被本次发布补回），
        // 要么等发布完成后再清，不会在“清空完成”与“旧请求落盘”之间留下竞态。
        sessionCommitMutex.withLock {
            cacheStore.clearAll()
        }
    }

    private fun snapshot(): AuthAccountInfo = AuthAccountInfo(
        initialized = true,
        casConnected = CasTokenPolicy.isUsable(tokenStore.casTgt),
        casAccountHint = tokenStore.casAccountHint,
        casIssuedAt = tokenStore.casTgtIssuedAt,
        zfConnected = tokenStore.zfLoggedIn,
        zfAccountHint = tokenStore.zfAccountHint,
        zfLoginAt = tokenStore.zfLoginAt,
        autoReloginEnabled = tokenStore.autoReloginEnabled,
        hasSavedCredentials = tokenStore.hasSavedCredentials(),
        lastSessionAlert = tokenStore.lastSessionAlert,
        lastSessionAlertAt = tokenStore.lastSessionAlertAt,
    )

    private fun publish() {
        val snap = snapshot()
        _accountInfo.value = snap
        _connectedKinds.value = snap.connectedKinds
    }

    private companion object {
        const val SILENT_RETRY_COOLDOWN_MS = 8_000L

        /** 一次静默续签里最多向服务端提交几次验证码答案（含首次）。 */
        const val CAPTCHA_MAX_ATTEMPTS = 3

        /** 单次答案获取中最多拉取/识别几张验证码（服务端偶尔返回空白图或无法识别的图）。 */
        const val CAPTCHA_FETCH_ATTEMPTS = 2
    }
}
