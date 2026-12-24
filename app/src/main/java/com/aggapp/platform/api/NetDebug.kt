package com.aggapp.platform.api

import okhttp3.Interceptor

/**
 * 上游调试拦截器原会记录请求表单、Set-Cookie 与响应体。快递请求包含登录材料，
 * 因此这里保留空实现只为了不侵入适配器构造，绝不读写任何请求或响应内容。
 */
object NetDebug {
    val interceptor: Interceptor = Interceptor { chain -> chain.proceed(chain.request()) }
}
