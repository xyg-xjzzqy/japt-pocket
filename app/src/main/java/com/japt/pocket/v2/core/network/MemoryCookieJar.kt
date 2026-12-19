package com.japt.pocket.v2.core.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

/**
 * 纯原生 OkHttp 会话 CookieJar（零 WebView/CookieManager 依赖）。
 * 支持通过可选加密持久化回调将正方教务会话 Cookie（JSESSIONID / route）安全落盘，实现冷启动免重登。
 * 所有内存变更与持久化都在同一把锁内完成，避免 clear 与迟到响应交叉写回。
 */
class MemoryCookieJar(
    private val loadPersisted: (() -> String?)? = null,
    private val savePersisted: ((String?) -> Unit)? = null,
) : CookieJar {

    @Serializable
    private data class StoredCookie(
        val host: String,
        val name: String,
        val value: String,
        val domain: String,
        val path: String,
        val expiresAt: Long,
        val secure: Boolean,
        val httpOnly: Boolean,
        val hostOnly: Boolean,
    )

    private val store = ConcurrentHashMap<String, Map<String, Cookie>>()
    private val persistLock = Any()
    private val requestGeneration = ThreadLocal<Long?>()

    @Volatile
    private var hydrated = false
    @Volatile
    private var generation = 0L

    /**
     * 将一次 OkHttp 调用的整个拦截器链绑定到当前会话代次。
     * OkHttp 的 CookieJar 回调不带 Request，因此用调用线程上的代次快照识别“清理前发出的旧请求”。
     */
    fun <T> bindRequestGeneration(block: () -> T): T {
        val previous = requestGeneration.get()
        requestGeneration.set(generation)
        return try {
            block()
        } finally {
            if (previous == null) requestGeneration.remove() else requestGeneration.set(previous)
        }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val capturedGeneration = requestGeneration.get()
        synchronized(persistLock) {
            // clear()/replaceAllFrom() 之前发出的请求可能迟到；其 Set-Cookie 绝不能复活旧会话。
            if (capturedGeneration != null && capturedGeneration != generation) return
            ensureHydratedLocked()
            val now = System.currentTimeMillis()
            store.compute(url.host) { _, old ->
                val merged = old?.toMutableMap() ?: mutableMapOf()
                cookies.forEach { cookie ->
                    if (cookie.expiresAt <= now) {
                        merged.remove(cookie.name)
                    } else {
                        merged[cookie.name] = cookie
                    }
                }
                merged
            }
            persistNowLocked()
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(persistLock) {
        // 绑定在旧代次上的请求在排队/重试期间若会话已清理或换号，不得取到新会话的 Cookie。
        val capturedGeneration = requestGeneration.get()
        if (capturedGeneration != null && capturedGeneration != generation) return emptyList()
        ensureHydratedLocked()
        val now = System.currentTimeMillis()
        store[url.host].orEmpty().values.filter { it.expiresAt > now && it.matches(url) }
    }

    fun cookiesFor(host: String): List<Cookie> = synchronized(persistLock) {
        ensureHydratedLocked()
        val now = System.currentTimeMillis()
        store[host].orEmpty().values.filter { it.expiresAt > now }
    }

    fun hasCookiesFor(host: String): Boolean = cookiesFor(host).isNotEmpty()

    fun clear() {
        synchronized(persistLock) {
            generation++
            hydrated = true
            store.clear()
            runCatching { savePersisted?.invoke(null) }
        }
    }

    /**
     * 用另一只临时 Jar 的内容整体替换当前会话 Cookie。
     * 登录在隔离 Jar 中完成后才一次性提交，迟到的旧响应无法污染新会话。
     */
    fun replaceAllFrom(source: MemoryCookieJar) {
        val snapshot = synchronized(source.persistLock) {
            source.ensureHydratedLocked()
            source.store.entries.associate { (host, map) -> host to LinkedHashMap(map) }
        }
        synchronized(persistLock) {
            generation++
            hydrated = true
            store.clear()
            snapshot.forEach { (host, map) -> store[host] = map }
            persistNowLocked()
        }
    }

    private fun ensureHydratedLocked() {
        if (hydrated) return
        val loader = loadPersisted
        if (loader == null) {
            hydrated = true
            return
        }
        hydrated = true
        val raw = runCatching { loader() }.getOrNull().orEmpty()
        if (raw.isBlank()) return
        val list = runCatching {
            persistJson.decodeFromString(ListSerializer(StoredCookie.serializer()), raw)
        }.getOrDefault(emptyList())
        val now = System.currentTimeMillis()
        list.filter { it.expiresAt > now }.forEach { sc ->
            val built = runCatching {
                Cookie.Builder()
                    .name(sc.name)
                    .value(sc.value)
                    .path(sc.path.ifBlank { "/" })
                    .expiresAt(sc.expiresAt)
                    .apply {
                        if (sc.hostOnly) hostOnlyDomain(sc.domain) else domain(sc.domain)
                        if (sc.secure) secure()
                        if (sc.httpOnly) httpOnly()
                    }
                    .build()
            }.getOrNull() ?: return@forEach
            store.compute(sc.host) { _, old ->
                val merged = old?.toMutableMap() ?: mutableMapOf()
                merged[built.name] = built
                merged
            }
        }
    }

    private fun persistNowLocked() {
        val saver = savePersisted ?: return
        val now = System.currentTimeMillis()
        val serialized = buildList {
            store.forEach { (host, map) ->
                map.values.filter { it.expiresAt > now }.forEach { c ->
                    add(
                        StoredCookie(
                            host = host,
                            name = c.name,
                            value = c.value,
                            domain = c.domain,
                            path = c.path,
                            expiresAt = c.expiresAt,
                            secure = c.secure,
                            httpOnly = c.httpOnly,
                            hostOnly = c.hostOnly,
                        ),
                    )
                }
            }
        }
        val encoded = if (serialized.isEmpty()) {
            null
        } else {
            runCatching {
                persistJson.encodeToString(ListSerializer(StoredCookie.serializer()), serialized)
            }.getOrNull()
        }
        runCatching { saver(encoded) }
    }

    private companion object {
        val persistJson = Json { ignoreUnknownKeys = true; isLenient = true }
    }
}
