package com.japt.pocket.v2.data.controlplane

import android.content.Context
import com.japt.pocket.v2.BuildConfig
import com.japt.pocket.v2.core.network.NetworkClientFactory
import com.japt.pocket.v2.data.chat.ChatClient
import com.japt.pocket.v2.data.chat.ControlPlaneRawResponse
import com.japt.pocket.v2.domain.controlplane.ControlPlaneEvaluator
import com.japt.pocket.v2.domain.controlplane.ControlPlaneFallbackAction
import com.japt.pocket.v2.domain.controlplane.ControlPlaneGateway
import com.japt.pocket.v2.domain.controlplane.ControlPlaneManifest
import com.japt.pocket.v2.domain.controlplane.ControlPlaneModuleStatus
import com.japt.pocket.v2.domain.controlplane.ControlPlaneModuleTier
import com.japt.pocket.v2.domain.controlplane.EffectiveModulePolicy
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

internal interface ControlPlaneCacheStore {
    fun readManifestJson(): String?
    fun readEtag(): String?
    fun write(manifestJson: String, etag: String?)
}

internal fun interface ControlPlanePrimaryFetcher {
    suspend fun fetch(ifNoneMatch: String?): ControlPlaneRawResponse
}

internal fun interface ControlPlaneMirrorFetcher {
    suspend fun fetch(url: String, ifNoneMatch: String?): ControlPlaneRawResponse
}

/**
 * 双通道容灾远程控制面仓库：
 * - 启动期按需惰性读取本地持久化快照与随包 `assets/control-plane.v1.json`，零阻塞首帧；
 * - 刷新时优先访问主控服务端（Channel 1，复用 [ChatClient] 固定证书 HTTPS 通道 + `If-None-Match` / 304）；
 * - 主控不可达、超时或证书失效时，自动按序降级拉取静态镜像源（Channel 2，`channels.mirrorUrls`，标准 CA HTTPS）；
 * - 所有通道不可用时安全保留上次成功快照或随包基线（Channel 3），绝不误锁死 App。
 */
@Singleton
class ControlPlaneRepository internal constructor(
    private val primaryFetcher: ControlPlanePrimaryFetcher,
    private val mirrorFetcher: ControlPlaneMirrorFetcher,
    private val bundledJsonProvider: () -> String?,
    private val cacheStore: ControlPlaneCacheStore,
    private val clientVersionCode: Int,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) : ControlPlaneGateway {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        chatClient: Lazy<ChatClient>,
    ) : this(
        primaryFetcher = ControlPlanePrimaryFetcher { etag ->
            chatClient.get().fetchControlPlaneRaw(etag)
        },
        mirrorFetcher = defaultMirrorFetcher(),
        bundledJsonProvider = {
            runCatching {
                context.applicationContext.assets.open(BUNDLED_ASSET_NAME).bufferedReader().use { it.readText() }
            }.getOrNull()
        },
        cacheStore = SharedPrefsControlPlaneCacheStore(context.applicationContext),
        clientVersionCode = BuildConfig.VERSION_CODE,
    )

    private val refreshMutex = Mutex()
    private val initLock = Any()

    @Volatile
    private var initialized = false

    @Volatile
    private var baselineManifest: ControlPlaneManifest = ControlPlaneManifest()

    @Volatile
    private var lastEtag: String? = null

    @Volatile
    private var lastFetchedAtMs: Long = 0L

    private val _manifest = MutableStateFlow(ControlPlaneManifest())
    override val manifest: StateFlow<ControlPlaneManifest>
        get() {
            ensureInitialized()
            return _manifest.asStateFlow()
        }

    private fun ensureInitialized() {
        if (initialized) return
        synchronized(initLock) {
            if (initialized) return
            val bundled = bundledJsonProvider()?.let { raw ->
                ControlPlaneJsonCodec.decodeOrNull(raw, baseline = null)
            } ?: ControlPlaneManifest()
            baselineManifest = bundled

            val cached = cacheStore.readManifestJson()?.let { raw ->
                ControlPlaneJsonCodec.decodeOrNull(raw, baseline = bundled)
            }
            lastEtag = cacheStore.readEtag()
            _manifest.value = cached ?: bundled
            initialized = true
        }
    }

    override fun policyFor(moduleId: String): EffectiveModulePolicy {
        ensureInitialized()
        val current = _manifest.value
        val config = current.modules[moduleId] ?: baselineManifest.modules[moduleId]
        if (config != null) {
            return ControlPlaneEvaluator.evaluateModule(config, clientVersionCode)
        }
        return EffectiveModulePolicy(
            moduleId = moduleId,
            moduleName = moduleId,
            tier = ControlPlaneModuleTier.COMMUNITY,
            effectiveStatus = ControlPlaneModuleStatus.ENABLED,
            allowNativeWrite = true,
            notice = "",
            minAndroidVersionCode = 1,
            fallbackAction = ControlPlaneFallbackAction(),
            allowedHosts = emptyList(),
            endpoints = emptyMap(),
        )
    }

    override suspend fun refresh(force: Boolean): ControlPlaneManifest = withContext(Dispatchers.IO) {
        ensureInitialized()
        val now = nowMs()
        if (!force && !isRefreshDue(now)) return@withContext _manifest.value

        refreshMutex.withLock {
            val innerNow = nowMs()
            if (!force && !isRefreshDue(innerNow)) return@withLock _manifest.value

            val etagToSend = lastEtag?.takeIf { it.isNotBlank() }
                ?: _manifest.value.revision.takeIf { it.isNotBlank() }?.let { "\"$it\"" }

            // Channel 1: 自建主控服务（固定证书 HTTPS + ETag/304）
            val primaryOutcome = tryFetchChannel {
                primaryFetcher.fetch(etagToSend)
            }
            if (primaryOutcome) {
                lastFetchedAtMs = nowMs()
                return@withLock _manifest.value
            }

            // Channel 2: 静态兜底镜像（GitHub Raw / CDN 标准 HTTPS）
            val mirrors = buildMirrorCandidates()
            for (mirrorUrl in mirrors) {
                if (!ControlPlaneEvaluator.isValidHttpsUrl(mirrorUrl)) continue
                val mirrorOutcome = tryFetchChannel {
                    mirrorFetcher.fetch(mirrorUrl, etagToSend)
                }
                if (mirrorOutcome) {
                    lastFetchedAtMs = nowMs()
                    return@withLock _manifest.value
                }
            }

            // Channel 3: 全通道不可达，保留本地上次成功快照 / 内置基线
            _manifest.value
        }
    }

    private fun isRefreshDue(now: Long): Boolean {
        if (lastFetchedAtMs <= 0L) return true
        val ttlMs = (_manifest.value.ttlSeconds.coerceIn(MIN_TTL_SECONDS, MAX_TTL_SECONDS)) * 1000L
        return now - lastFetchedAtMs >= ttlMs
    }

    private fun buildMirrorCandidates(): List<String> {
        val currentMirrors = _manifest.value.channels.mirrorUrls
        val baselineMirrors = baselineManifest.channels.mirrorUrls
        return (currentMirrors + baselineMirrors).distinct()
    }

    private suspend fun tryFetchChannel(
        call: suspend () -> ControlPlaneRawResponse,
    ): Boolean {
        val response = try {
            call()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return false
        }

        if (response.statusCode == 304) {
            response.etag?.takeIf { it.isNotBlank() }?.let { lastEtag = it }
            return true
        }
        if (response.statusCode != 200) return false
        val body = response.body?.takeIf { it.isNotBlank() && it.length <= MAX_MANIFEST_CHARS } ?: return false
        val parsed = ControlPlaneJsonCodec.decodeOrNull(body, baseline = baselineManifest) ?: return false

        val normalizedEtag = response.etag?.takeIf { it.isNotBlank() }
            ?: parsed.revision.takeIf { it.isNotBlank() }?.let { "\"$it\"" }
        lastEtag = normalizedEtag
        _manifest.value = parsed
        runCatching { cacheStore.write(body, normalizedEtag) }
        return true
    }

    companion object {
        private const val BUNDLED_ASSET_NAME = "control-plane.v1.json"
        private const val PREFS_NAME = "japt_control_plane_v1"
        private const val KEY_MANIFEST_JSON = "manifest_json"
        private const val KEY_ETAG = "etag"
        private const val MIN_TTL_SECONDS = 30
        private const val MAX_TTL_SECONDS = 86_400
        private const val MAX_MANIFEST_CHARS = 262_144

        private val mirrorClient: OkHttpClient by lazy {
            NetworkClientFactory.sharedNewBuilder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
        }

        private fun defaultMirrorFetcher(): ControlPlaneMirrorFetcher =
            ControlPlaneMirrorFetcher { url, ifNoneMatch ->
                val reqBuilder = Request.Builder()
                    .url(url)
                    .get()
                    .header("Accept", "application/json")
                if (!ifNoneMatch.isNullOrBlank()) {
                    reqBuilder.header("If-None-Match", ifNoneMatch)
                }
                mirrorClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val code = resp.code
                    val etag = resp.header("ETag")
                    val body = if (code == 200) {
                        val contentLength = resp.body?.contentLength() ?: -1L
                        if (contentLength > MAX_MANIFEST_CHARS) {
                            null
                        } else {
                            resp.body?.string()?.takeIf { it.length <= MAX_MANIFEST_CHARS }
                        }
                    } else {
                        null
                    }
                    ControlPlaneRawResponse(statusCode = code, body = body, etag = etag)
                }
            }
    }

    private class SharedPrefsControlPlaneCacheStore(
        context: Context,
    ) : ControlPlaneCacheStore {
        private val prefs by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }

        override fun readManifestJson(): String? = prefs.getString(KEY_MANIFEST_JSON, null)

        override fun readEtag(): String? = prefs.getString(KEY_ETAG, null)

        override fun write(manifestJson: String, etag: String?) {
            prefs.edit()
                .putString(KEY_MANIFEST_JSON, manifestJson)
                .apply {
                    if (etag != null) putString(KEY_ETAG, etag) else remove(KEY_ETAG)
                }
                .apply()
        }
    }
}
