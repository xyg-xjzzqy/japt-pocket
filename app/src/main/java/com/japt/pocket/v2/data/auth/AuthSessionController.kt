package com.japt.pocket.v2.data.auth

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.BpmCookies
import com.japt.pocket.v2.core.network.LibCookies
import com.japt.pocket.v2.core.network.MemoryCookieJar
import com.japt.pocket.v2.core.network.PortalCookies
import com.japt.pocket.v2.core.network.ZfCookies
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.auth.CasTokenPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 * 2.1 纯原生双身份认证与无感保活中枢（零 WebView 依赖）：
 * - 异步加载 Keystore 加密状态，消除冷启动主线程卡顿；
 * - 支持硬件加密凭据保活（默认开启、可随时关闭擦除），在正方/CAS 会话超时时后台静默续签；
 * - 全 4 套业务系统 Cookie 加密持久化，冷启动免重登；
 * - 退登即时清空对应凭据、Cookie 与加密缓存。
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
) {
    private val initScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val casReloginMutex = Mutex()
    private val zfReloginMutex = Mutex()

    @Volatile private var lastCasSilentAttemptAt = 0L
    @Volatile private var lastZfSilentAttemptAt = 0L

    private val _accountInfo = MutableStateFlow(AuthAccountInfo())
    val accountInfo: StateFlow<AuthAccountInfo> = _accountInfo.asStateFlow()

    private val _connectedKinds = MutableStateFlow<Set<AuthKind>>(emptySet())
    val connectedKinds: StateFlow<Set<AuthKind>> = _connectedKinds.asStateFlow()

    private val _casSessionVersion = MutableStateFlow(0L)
    val casSessionVersion: StateFlow<Long> = _casSessionVersion.asStateFlow()

    private val _zfSessionVersion = MutableStateFlow(0L)
    val zfSessionVersion: StateFlow<Long> = _zfSessionVersion.asStateFlow()

    init {
        initScope.launch {
            publish()
        }
    }

    fun isConnected(kind: AuthKind): Boolean = kind in _connectedKinds.value

    fun setAutoReloginEnabled(enabled: Boolean) {
        tokenStore.autoReloginEnabled = enabled
        if (!enabled) {
            tokenStore.clearSavedCredentials()
        }
        publish()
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
            AuthKind.CAS -> tokenStore.casSavedPassword?.takeIf { it.isNotBlank() }
                ?: tokenStore.zfSavedPassword.orEmpty()
            AuthKind.ZF -> tokenStore.zfSavedPassword?.takeIf { it.isNotBlank() }
                ?: tokenStore.casSavedPassword.orEmpty()
        }
    }

    fun describeCasSessionForDiag(): String {
        val usable = CasTokenPolicy.isUsable(tokenStore.casTgt)
        val hint = tokenStore.casAccountHint?.takeIf { it.isNotBlank() }?.let { "（尾号 ${it.takeLast(4)}）" }.orEmpty()
        val keep = if (tokenStore.autoReloginEnabled && tokenStore.hasSavedCredentials()) " · 无感续签已就绪" else ""
        return if (usable) "已连接统一认证$hint$keep" else "未连接统一认证"
    }

    // ── CAS ──────────────────────────────────────────────────────────────────

    suspend fun fetchCasCaptcha(): CasClient.Captcha? = casClient.fetchKaptcha()

    suspend fun loginCas(
        account: String,
        password: String,
        captcha: CasClient.Captcha?,
        captchaCode: String?,
        otpCode: String? = null,
        rememberCredentials: Boolean = tokenStore.autoReloginEnabled,
    ) {
        val trimmedAccount = account.trim()
        val result = casClient.login(
            account = trimmedAccount,
            password = password,
            service = SchoolConfig.CAS_DEFAULT_SERVICE,
            captcha = captcha,
            captchaCode = captchaCode?.trim(),
            otpCode = otpCode?.trim(),
        )
        tokenStore.casTgt = result.tgt
        tokenStore.casTgtIssuedAt = System.currentTimeMillis()
        tokenStore.casAccountHint = trimmedAccount
        tokenStore.autoReloginEnabled = rememberCredentials
        if (rememberCredentials) {
            tokenStore.casSavedPassword = password
        } else {
            tokenStore.casSavedPassword = null
        }
        portalCookieJar.clear()
        libCookieJar.clear()
        bpmCookieJar.clear()
        _casSessionVersion.value += 1L
        publish()
    }

    /**
     * 一次输入学号密码，先完成统一身份认证（CAS），若开启联动则立即完成正方教务 RSA 原生直登；
     * 若开启本地硬件加密保活，则仅在本机 Keystore 内加密保存凭据供后台静默续签。
     */
    suspend fun loginUnified(
        account: String,
        password: String,
        captcha: CasClient.Captcha?,
        captchaCode: String?,
        otpCode: String? = null,
        alsoConnectZf: Boolean = true,
        rememberCredentials: Boolean = tokenStore.autoReloginEnabled,
        onStage: (String) -> Unit = {},
    ): UnifiedLoginReport {
        onStage(if (alsoConnectZf) "1/2 正在验证统一身份认证…" else "正在验证统一身份认证…")
        loginCas(
            account = account,
            password = password,
            captcha = captcha,
            captchaCode = captchaCode,
            otpCode = otpCode,
            rememberCredentials = rememberCredentials,
        )
        val zfOutcome = if (alsoConnectZf) {
            onStage("2/2 统一认证已连接，正在同步正方教务…")
            runCatching {
                loginZfNative(
                    account = account,
                    password = password,
                    rememberCredentials = rememberCredentials,
                )
            }.getOrElse { ZfLoginOutcome.Error("正方教务自动同步未完成，请单独重试教务登录") }
        } else {
            null
        }
        return UnifiedLoginReport(casOk = true, zfOutcome = zfOutcome)
    }

    /**
     * 后台静默续签 CAS TGT（仅在开启加密凭据保活且已保存凭据时尝试）。
     * 若学校网关要求图形验证码，则保留加密凭据以便登录页预填（用户只需补填 4 位验证码）。
     */
    suspend fun trySilentReloginCas(): Boolean {
        if (!tokenStore.autoReloginEnabled) return false
        val account = tokenStore.casAccountHint?.takeIf { it.isNotBlank() } ?: return false
        val password = tokenStore.casSavedPassword?.takeIf { it.isNotBlank() } ?: return false
        return casReloginMutex.withLock {
            val now = System.currentTimeMillis()
            if (now - lastCasSilentAttemptAt < SILENT_RETRY_COOLDOWN_MS) {
                return@withLock CasTokenPolicy.isUsable(tokenStore.casTgt)
            }
            lastCasSilentAttemptAt = now
            try {
                val res = casClient.login(
                    account = account,
                    password = password,
                    service = SchoolConfig.CAS_DEFAULT_SERVICE,
                    captcha = null,
                    captchaCode = null,
                    otpCode = null,
                )
                tokenStore.casTgt = res.tgt
                tokenStore.casTgtIssuedAt = System.currentTimeMillis()
                portalCookieJar.clear()
                libCookieJar.clear()
                bpmCookieJar.clear()
                _casSessionVersion.value += 1L
                publish()
                true
            } catch (_: AppError.BadCredentials) {
                // 密码已修改，清除失效密码避免重复错误尝试锁号
                tokenStore.casSavedPassword = null
                publish()
                false
            } catch (_: Throwable) {
                false
            }
        }
    }

    suspend fun requireServiceTicket(service: String): String {
        var tgt = tokenStore.casTgt.takeIf { CasTokenPolicy.isUsable(it) }
        if (tgt == null && trySilentReloginCas()) {
            tgt = tokenStore.casTgt.takeIf { CasTokenPolicy.isUsable(it) }
        }
        if (tgt == null) {
            throw AppError.ReLoginRequired("还没有连接统一身份认证，请先登录")
        }
        return try {
            val st = casClient.serviceTicket(tgt, service)
            tokenStore.casTgtIssuedAt = System.currentTimeMillis()
            publish()
            st
        } catch (e: AppError.ReLoginRequired) {
            // TGT 过期时先尝试后台无感续签，成功则立刻重新签发 ST 对上层完全透明
            if (trySilentReloginCas()) {
                val freshTgt = tokenStore.casTgt.takeIf { CasTokenPolicy.isUsable(it) }
                if (freshTgt != null) {
                    return try {
                        val st = casClient.serviceTicket(freshTgt, service)
                        tokenStore.casTgtIssuedAt = System.currentTimeMillis()
                        publish()
                        st
                    } catch (e2: AppError.ReLoginRequired) {
                        invalidateCasToken()
                        throw e2
                    }
                }
            }
            invalidateCasToken()
            throw e
        }
    }

    fun invalidateCasToken() {
        tokenStore.casTgt = null
        tokenStore.casTgtIssuedAt = 0L
        portalCookieJar.clear()
        libCookieJar.clear()
        bpmCookieJar.clear()
        _casSessionVersion.value += 1L
        publish()
    }

    // ── 正方教务（100% 纯原生 + 无感续签） ────────────────────────────────────

    suspend fun fetchZfCaptcha(): ByteArray? = zfAuthClient.fetchCaptchaImage()

    suspend fun loginZfNative(
        account: String,
        password: String,
        captchaCode: String? = null,
        rememberCredentials: Boolean = tokenStore.autoReloginEnabled,
    ): ZfLoginOutcome {
        val trimmedAccount = account.trim()
        val outcome = zfAuthClient.loginNative(trimmedAccount, password, captchaCode)
        if (outcome is ZfLoginOutcome.Success) {
            tokenStore.zfLoggedIn = true
            tokenStore.zfLoginAt = System.currentTimeMillis()
            tokenStore.zfAccountHint = trimmedAccount
            tokenStore.autoReloginEnabled = rememberCredentials
            if (rememberCredentials) {
                tokenStore.zfSavedPassword = password
            } else {
                tokenStore.zfSavedPassword = null
            }
            _zfSessionVersion.value += 1L
            publish()
        } else if (trimmedAccount.isNotBlank()) {
            tokenStore.zfAccountHint = trimmedAccount
        }
        return outcome
    }

    /**
     * 正方教务会话超时（通常 20~30 分钟）时在后台静默 RSA 重登，
     * 对课表、成绩、空教室、校历与选课完全无感。
     */
    suspend fun trySilentReloginZf(): Boolean {
        if (!tokenStore.autoReloginEnabled) return false
        val account = tokenStore.zfAccountHint?.takeIf { it.isNotBlank() }
            ?: tokenStore.casAccountHint?.takeIf { it.isNotBlank() }
            ?: return false
        val password = tokenStore.zfSavedPassword?.takeIf { it.isNotBlank() }
            ?: tokenStore.casSavedPassword?.takeIf { it.isNotBlank() }
            ?: return false

        return zfReloginMutex.withLock {
            val now = System.currentTimeMillis()
            if (now - lastZfSilentAttemptAt < SILENT_RETRY_COOLDOWN_MS && tokenStore.zfLoggedIn) {
                return@withLock true
            }
            lastZfSilentAttemptAt = now
            val outcome = runCatching { zfAuthClient.loginNative(account, password, captchaCode = null) }
                .getOrNull()
            when (outcome) {
                ZfLoginOutcome.Success -> {
                    tokenStore.zfLoggedIn = true
                    tokenStore.zfLoginAt = System.currentTimeMillis()
                    tokenStore.zfAccountHint = account
                    tokenStore.zfSavedPassword = password
                    _zfSessionVersion.value += 1L
                    publish()
                    true
                }
                is ZfLoginOutcome.BadCredentials -> {
                    tokenStore.zfSavedPassword = null
                    publish()
                    false
                }
                else -> false
            }
        }
    }

    fun markZfSessionAlive() {
        if (!tokenStore.zfLoggedIn) {
            tokenStore.zfLoggedIn = true
            if (tokenStore.zfLoginAt <= 0L) tokenStore.zfLoginAt = System.currentTimeMillis()
            _zfSessionVersion.value += 1L
            publish()
        }
    }

    fun markZfSessionLost() {
        zfCookieJar.clear()
        if (tokenStore.zfLoggedIn) {
            tokenStore.zfLoggedIn = false
            _zfSessionVersion.value += 1L
            publish()
        }
    }

    // ── 独立退出与加密缓存清理 ───────────────────────────────────────────────

    suspend fun signOut(kind: AuthKind) {
        when (kind) {
            AuthKind.CAS -> {
                tokenStore.clearCas()
                tokenStore.putSecret("bx_logistics_session_v1", null)
                portalCookieJar.clear()
                libCookieJar.clear()
                bpmCookieJar.clear()
                _casSessionVersion.value += 1L
                cacheStore.clearOwner(AuthKind.CAS)
            }
            AuthKind.ZF -> {
                tokenStore.clearZf()
                zfCookieJar.clear()
                _zfSessionVersion.value += 1L
                cacheStore.clearOwner(AuthKind.ZF)
            }
        }
        publish()
    }

    suspend fun clearAllEncryptedCache() {
        cacheStore.clearAll()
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
    )

    private fun publish() {
        val snap = snapshot()
        _accountInfo.value = snap
        _connectedKinds.value = snap.connectedKinds
    }

    private companion object {
        const val SILENT_RETRY_COOLDOWN_MS = 8_000L
    }
}
