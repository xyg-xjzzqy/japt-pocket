package com.japt.pocket.v2.feature.parcel.data

import android.content.Context
import com.aggapp.core.model.Credential
import com.aggapp.core.model.Platform
import com.aggapp.core.model.PlatformError
import com.aggapp.core.model.PlatformLoginState
import com.aggapp.core.storage.CredentialStore
import com.aggapp.core.storage.SavedCredential
import com.aggapp.platform.api.PlatformAdapter
import com.aggapp.platform.jd.JdAdapter
import com.aggapp.platform.pdd.PddAdapter
import com.aggapp.platform.pdd.PddQrClient
import com.aggapp.platform.sf.SfAdapter
import com.aggapp.platform.taobao.TaobaoAdapter
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 快递账号注册表。刻意只接入拼多多、淘宝、京东、顺丰；
 * 参考项目的如意邻里既不复制、也不出现在枚举和任何界面里。
 */
@Singleton
class PlatformRegistry @Inject constructor(
    pdd: PddAdapter,
    taobao: TaobaoAdapter,
    jd: JdAdapter,
    sf: SfAdapter,
    val qrClient: PddQrClient,
    sessionRepository: SessionRepository,
) {
    init {
        sf.onCookieRefreshed = { originalToken, latestToken ->
            sessionRepository.persistRefreshedToken(Platform.SF, originalToken, latestToken)
        }
    }

    val adapters: Map<Platform, PlatformAdapter> = linkedMapOf(
        Platform.PDD to pdd,
        Platform.TAOBAO to taobao,
        Platform.JD to jd,
        Platform.SF to sf,
    )
}

/**
 * 快递平台凭据的独立加密存储。与校园统一认证及其他服务会话完全分离，
 * 换号、退出或重建均不会触碰校园侧数据。
 */
@Singleton
class SessionRepository @Inject constructor(@ApplicationContext context: Context) {
    private val store = CredentialStore(context)
    private val _credentials = MutableStateFlow<Map<Platform, Credential>>(emptyMap())
    val credentials: StateFlow<Map<Platform, Credential>> = _credentials.asStateFlow()
    private val _loginStates = MutableStateFlow<Map<Platform, PlatformLoginState>>(emptyMap())
    val loginStates: StateFlow<Map<Platform, PlatformLoginState>> = _loginStates.asStateFlow()
    private val verifyMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var lastVerifyAt = 0L

    /** 凭据表版本：续验期间若登录/退出/恢复改过凭据，旧的网络检查结果必须整体丢弃。 */
    @Volatile
    private var credentialRevision = 0L

    init {
        // 避免在 Hilt 构造 ParcelViewModel 的主线程上触发 EncryptedSharedPreferences / Keystore 同步解盘。
        val initialRev = credentialRevision
        scope.launch {
            val loaded = load()
            synchronized(this@SessionRepository) {
                if (credentialRevision == initialRev) {
                    _credentials.value = loaded
                }
            }
        }
    }

    private fun load(): Map<Platform, Credential> = buildMap {
        for (platform in Platform.entries) {
            val saved = runCatching { store.load(platform.name) }.getOrNull() ?: continue
            put(platform, Credential(platform, saved.token, saved.extra, saved.capturedAt))
        }
    }

    @Synchronized
    fun restore() {
        _credentials.value = load()
        credentialRevision++
    }

    fun verifyAll(adapters: Map<Platform, PlatformAdapter>? = null, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastVerifyAt < 10 * 60_000) return
        lastVerifyAt = now
        val revision = credentialRevision
        scope.launch {
            verifyMutex.withLock {
                if (revision != credentialRevision) return@withLock
                val creds = _credentials.value
                _loginStates.value = Platform.entries.associateWith { p ->
                    _loginStates.value[p] ?: PlatformLoginState(
                        p,
                        loggedIn = creds[p] != null,
                        needRelogin = false,
                        lastCheckAt = 0L,
                    )
                }
                // 四大快递平台属于彼此独立的第三方域名，并发探活（4 RTT + 600ms → 1 RTT）。
                val results = coroutineScope {
                    Platform.entries.mapNotNull { p ->
                        val cred = creds[p] ?: return@mapNotNull null
                        val adapter = adapters?.get(p) ?: return@mapNotNull null
                        async(Dispatchers.IO) {
                            // 仅明确返回 false 或抛出 NeedRelogin 视为失效；网络抖动/限频/解析异常绝不误判掉登录。
                            val alive: Boolean? = try {
                                adapter.checkAlive(cred)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: PlatformError.NeedRelogin) {
                                false
                            } catch (_: Throwable) {
                                null
                            }
                            p to alive
                        }
                    }.awaitAll()
                }
                if (revision != credentialRevision) return@withLock
                val checkedAt = System.currentTimeMillis()
                val updated = _loginStates.value.toMutableMap()
                results.forEach { (p, alive) ->
                    if (alive != null) {
                        updated[p] = PlatformLoginState(
                            p,
                            loggedIn = alive,
                            needRelogin = !alive,
                            lastCheckAt = checkedAt,
                        )
                    }
                }
                _loginStates.value = updated
            }
        }
    }

    fun invalidateLoginState(platform: Platform) {
        _loginStates.value = _loginStates.value - platform
    }

    @Synchronized
    fun upsert(cred: Credential) {
        _credentials.value = _credentials.value + (cred.platform to cred)
        store.save(SavedCredential(cred.platform.name, cred.token, cred.extra, cred.capturedAt))
        invalidateLoginState(cred.platform)
        credentialRevision++
        lastVerifyAt = 0L
    }

    @Synchronized
    fun persistRefreshedToken(platform: Platform, originalToken: String, latestToken: String) {
        if (latestToken.isBlank() || originalToken == latestToken) return
        val current = _credentials.value[platform] ?: return
        if (current.token != originalToken) return
        val updated = current.copy(token = latestToken)
        store.save(SavedCredential(updated.platform.name, updated.token, updated.extra, updated.capturedAt))
    }

    @Synchronized
    fun clear(platform: Platform) {
        _credentials.value = _credentials.value - platform
        store.clear(platform.name)
        invalidateLoginState(platform)
        credentialRevision++
        lastVerifyAt = 0L
    }
}
