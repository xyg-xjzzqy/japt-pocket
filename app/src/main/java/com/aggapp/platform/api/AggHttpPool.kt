package com.aggapp.platform.api

import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 快递适配器共享 OkHttp 根池：各平台通过 `newBuilder()` 派生独立客户端，
 * 复用同一个 ConnectionPool 与 Dispatcher 线程池，同时保持各自拦截器、重定向和超时隔离。
 */
internal object AggHttpPool {
    private val root: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 6
        }
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .dispatcher(dispatcher)
            .build()
    }

    fun newBuilder(): OkHttpClient.Builder = root.newBuilder()
}
