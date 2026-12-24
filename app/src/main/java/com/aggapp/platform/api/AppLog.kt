package com.aggapp.platform.api

/**
 * 快递平台移植层日志门面。
 *
 * 上游实现会把 URL、表单、Cookie、验证码、二维码和响应体写入内存/文件；这些数据
 * 属于登录凭据，不能进入本应用的日志或导出文件。这里保留原 API 供适配器调用，
 * 但全部降级为无操作；需要诊断时只允许在本地调试器使用脱敏后的错误分类。
 */
object AppLog {
    const val CAP = 0
    var logcatSink: ((level: String, tag: String, msg: String) -> Unit)? = null
    var fileSink: ((line: String) -> Unit)? = null
    var onLog: ((String) -> Unit)? = null

    fun d(tag: String, msg: String) = Unit
    fun w(tag: String, msg: String, err: Throwable? = null) = Unit
    fun i(tag: String, msg: String) = Unit
    fun e(tag: String, msg: String, err: Throwable? = null) = Unit
    fun dump(): String = ""
    fun clear() = Unit
}
