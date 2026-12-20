package com.japt.pocket.v2.core.network

import android.os.Build
import com.japt.pocket.v2.BuildConfig
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 纯原生客户端 User-Agent 提供器（零 WebView / Chromium 初始化开销）。
 */
@Singleton
class AppUserAgent @Inject constructor() {

    private val cached: String by lazy {
        val androidVer = runCatching { Build.VERSION.RELEASE }.getOrNull()?.takeIf { it.isNotBlank() } ?: "14"
        "Mozilla/5.0 (Linux; Android $androidVer; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
    }

    fun resolveOrFallback(): String = cached
}

/** 稳定排序：同为 IPv4/IPv6 的地址保留系统解析顺序，仅把 IPv4 提到前面。 */
internal fun preferIpv4(addresses: List<InetAddress>): List<InetAddress> =
    addresses.sortedBy { it is Inet6Address }

internal object NetworkClientFactory {

    private const val UA_DEFAULT = "okhttp/3.12.1"

    /**
     * 部分校园网/手机会同时解析出 A/AAAA，但 IPv6 实际没有可用出口；
     * OkHttp 默认按解析顺序逐个尝试，排在前面黑洞地址会白白耗完整个 connectTimeout。
     * 这里仅调整地址尝试顺序（IPv4 优先），不丢弃任何地址；IPv4 不通时仍会尝试 IPv6。
     */
    internal val Ipv4PreferredDns: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            preferIpv4(Dns.SYSTEM.lookup(hostname))
    }

    private class HeaderInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val builder = request.newBuilder()
            if (request.header("User-Agent") == null) builder.header("User-Agent", UA_DEFAULT)
            if (request.header("Accept") == null) builder.header("Accept", "application/json, text/plain, */*")
            return chain.proceed(builder.build())
        }
    }

    private class RateLimitInterceptor(private val minIntervalMs: Long) : Interceptor {
        private val hostLocks = ConcurrentHashMap<String, Any>()
        private val lastCallAt = ConcurrentHashMap<String, Long>()
        override fun intercept(chain: Interceptor.Chain): Response {
            val host = chain.request().url.host
            val lock = hostLocks.computeIfAbsent(host) { Any() }
            synchronized(lock) {
                val now = System.currentTimeMillis()
                val last = lastCallAt[host] ?: 0L
                val wait = minIntervalMs - (now - last)
                if (wait > 0) {
                    try {
                        Thread.sleep(wait)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }
                lastCallAt[host] = System.currentTimeMillis()
            }
            return chain.proceed(chain.request())
        }
    }

    /** 在请求进入 OkHttp 链时记录 CookieJar 会话代次；清理后迟到的响应不得写回 Cookie。 */
    private class SessionCookieGenerationInterceptor(
        private val jar: MemoryCookieJar,
    ) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response =
            jar.bindRequestGeneration { chain.proceed(chain.request()) }
    }

    /** 仅记录方法与路径（绝不记录 query 参数、Cookie、Authorization 或响应体）。 */
    private class SafeLogInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            return try {
                val response = chain.proceed(request)
                android.util.Log.d(
                    "japtv2",
                    "${request.method} ${request.url.encodedPath} -> ${response.code}",
                )
                response
            } catch (e: Exception) {
                android.util.Log.w(
                    "japtv2",
                    "${request.method} ${request.url.encodedPath} failed: ${e.javaClass.simpleName}",
                )
                throw e
            }
        }
    }

    /**
     * 仅对幂等的 GET/HEAD 做瞬断重试。
     * POST/表单提交（登录、缴费、预约、借阅、蓝牙账单等）绝不在这里自动重放，
     * 是否可重试必须由业务层基于服务端幂等/受理结果判断。
     */
    private class TransportRetryInterceptor(
        private val attempts: Int,
    ) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val original = chain.request()
            var lastFailure: IOException? = null
            for (attempt in 1..attempts) {
                val req = if (attempt == 1) original else original.newBuilder().header("Connection", "close").build()
                try {
                    return chain.proceed(req)
                } catch (e: IOException) {
                    lastFailure = e
                    val replayable = TransportFailure.isTransient(e) &&
                        (original.method == "GET" || original.method == "HEAD")
                    if (attempt == attempts || !replayable) throw e
                    try {
                        Thread.sleep(160L * attempt)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw e
                    }
                }
            }
            throw lastFailure ?: IOException("请求重试失败")
        }
    }

    private fun baseBuilder(
        minIntervalMs: Long = 250,
        transportRetries: Int = 0,
    ): OkHttpClient.Builder = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        // OkHttp 内置重试可能自动重放非幂等 POST；统一交给上面的幂等拦截器处理。
        .retryOnConnectionFailure(false)
        .apply {
            if (transportRetries > 0) addInterceptor(TransportRetryInterceptor(transportRetries))
        }
        .addInterceptor(HeaderInterceptor())
        .addInterceptor(RateLimitInterceptor(minIntervalMs))
        .apply { if (BuildConfig.DEBUG) addInterceptor(SafeLogInterceptor()) }

    fun casClient(): OkHttpClient =
        baseBuilder(minIntervalMs = 100).followRedirects(false).build()

    fun webClient(): OkHttpClient =
        baseBuilder(minIntervalMs = 60, transportRetries = 2)
            .dns(Ipv4PreferredDns)
            .followRedirects(true)
            .build()

    fun zfClient(jar: MemoryCookieJar): OkHttpClient =
        baseBuilder(minIntervalMs = 60, transportRetries = 2)
            .followRedirects(true)
            .addInterceptor(SessionCookieGenerationInterceptor(jar))
            .cookieJar(jar)
            .build()

    fun zfProbeClient(jar: MemoryCookieJar): OkHttpClient =
        baseBuilder(minIntervalMs = 60, transportRetries = 1)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(SessionCookieGenerationInterceptor(jar))
            .cookieJar(jar)
            .build()

    fun portalClient(jar: MemoryCookieJar): OkHttpClient =
        baseBuilder(minIntervalMs = 60, transportRetries = 3)
            .followRedirects(true)
            .protocols(listOf(Protocol.HTTP_1_1))
            .addInterceptor(SessionCookieGenerationInterceptor(jar))
            .cookieJar(jar)
            .build()

    fun libraryClient(jar: MemoryCookieJar): OkHttpClient {
        val trust = SchoolPinnedTls.libraryTrustManager
        return baseBuilder(minIntervalMs = 80, transportRetries = 3)
            .followRedirects(true)
            .addInterceptor(SessionCookieGenerationInterceptor(jar))
            .cookieJar(jar)
            .sslSocketFactory(SchoolPinnedTls.librarySocketFactory, trust)
            .build()
    }

    fun bpmClient(jar: MemoryCookieJar): OkHttpClient =
        baseBuilder(minIntervalMs = 60, transportRetries = 2)
            .followRedirects(true)
            .addInterceptor(SessionCookieGenerationInterceptor(jar))
            .cookieJar(jar)
            .build()
}
