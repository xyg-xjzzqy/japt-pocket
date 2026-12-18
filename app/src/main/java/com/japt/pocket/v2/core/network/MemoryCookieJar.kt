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

    @Volatile
    private var hydrated = false

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        ensureHydrated()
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
        persistNow()
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        ensureHydrated()
        val now = System.currentTimeMillis()
        return store[url.host].orEmpty().values.filter { it.expiresAt > now && it.matches(url) }
    }

    fun cookiesFor(host: String): List<Cookie> {
        ensureHydrated()
        val now = System.currentTimeMillis()
        return store[host].orEmpty().values.filter { it.expiresAt > now }
    }

    fun hasCookiesFor(host: String): Boolean = cookiesFor(host).isNotEmpty()

    fun clear() {
        hydrated = true
        store.clear()
        runCatching { savePersisted?.invoke(null) }
    }

    private fun ensureHydrated() {
        if (hydrated) return
        val loader = loadPersisted
        if (loader == null) {
            hydrated = true
            return
        }
        synchronized(persistLock) {
            if (hydrated) return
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
    }

    private fun persistNow() {
        val saver = savePersisted ?: return
        synchronized(persistLock) {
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
    }

    private companion object {
        val persistJson = Json { ignoreUnknownKeys = true; isLenient = true }
    }
}
