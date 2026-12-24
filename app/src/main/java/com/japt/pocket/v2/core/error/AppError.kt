package com.japt.pocket.v2.core.error

sealed class AppError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class ReLoginRequired(message: String = "登录已失效，请重新登录") : AppError(message)
    class CaptchaRequired(message: String = "需要图形验证码") : AppError(message)
    class OtpRequired(message: String = "需要动态口令") : AppError(message)
    class Network(message: String, cause: Throwable? = null) : AppError(message, cause)
    /** 非幂等请求可能已到达学校服务且已生效，但未收到可确认的结果；不得提示用户直接重试。 */
    class OutcomeUnknown(message: String = "提交结果尚未确认，请先核实是否已受理，切勿重复提交", cause: Throwable? = null) : AppError(message, cause)
    class Business(message: String) : AppError(message)
    class Parse(message: String, cause: Throwable? = null) : AppError(message, cause)
    class Server(val code: Int, message: String) : AppError(message)
    class BadCredentials(message: String = "学号或密码错误") : AppError(message)
    class NotConfigured(message: String) : AppError(message)
}

fun Throwable.toUserMessage(): String = when (this) {
    is AppError.BadCredentials -> message ?: "学号或密码错误"
    is AppError.CaptchaRequired -> message ?: "需要图形验证码"
    is AppError.OtpRequired -> message ?: "需要动态口令"
    is AppError.NotConfigured -> message ?: "该模块尚未配置"
    is AppError.Network -> message?.takeIf { it.isNotBlank() } ?: "网络不可达，请检查网络后重试"
    is AppError.OutcomeUnknown -> message?.takeIf { it.isNotBlank() } ?: "提交结果尚未确认，请先核实是否已受理，切勿重复提交"
    is AppError.Business -> message?.takeIf { it.isNotBlank() } ?: "操作未能完成，请重试"
    is AppError.Parse -> message?.let { "数据解析异常：$it" } ?: "学校接口数据格式有变化"
    is AppError.Server -> "学校服务返回错误：$message"
    is AppError.ReLoginRequired -> message ?: "登录已失效，请重新登录"
    else -> message ?: javaClass.simpleName
}
