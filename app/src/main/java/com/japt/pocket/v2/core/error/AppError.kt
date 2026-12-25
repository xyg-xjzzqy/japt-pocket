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

/** 同步与网络请求的失败原因分类，用于首页、教务降级与消息中心的统一诊断提示。 */
enum class SyncFailureCategory(val labelZh: String, val actionHint: String) {
    UNAUTHENTICATED("未登录", "前往登录对应校园账号"),
    SESSION_EXPIRED("会话失效/异地登录", "点击重新验证登录状态"),
    NETWORK("网络异常", "当前可能离线或校园网不稳定，请检查网络后下拉重试"),
    API_CHANGED("接口变更或服务异常", "学校页面/接口返回异常，已自动保留离线缓存"),
    UNKNOWN("同步暂未完成", "请稍后手动下拉刷新"),
}

data class SyncFailureInfo(
    val category: SyncFailureCategory,
    val detail: String,
) {
    val labelZh: String get() = category.labelZh
    val actionHint: String get() = category.actionHint
}

fun Throwable.classifySyncFailure(): SyncFailureInfo {
    val msg = toUserMessage()
    val category = when (this) {
        is AppError.ReLoginRequired,
        is AppError.BadCredentials,
        is AppError.CaptchaRequired,
        is AppError.OtpRequired,
        -> SyncFailureCategory.SESSION_EXPIRED
        is AppError.NotConfigured -> SyncFailureCategory.UNAUTHENTICATED
        is AppError.Network,
        is java.io.IOException,
        -> SyncFailureCategory.NETWORK
        is AppError.Parse -> SyncFailureCategory.API_CHANGED
        is AppError.Server -> if (code in listOf(401, 403)) {
            SyncFailureCategory.SESSION_EXPIRED
        } else {
            SyncFailureCategory.API_CHANGED
        }
        else -> {
            val lower = (message ?: "").lowercase()
            when {
                "登录" in msg || "过期" in msg || "失效" in msg || "被踢" in msg -> SyncFailureCategory.SESSION_EXPIRED
                "timeout" in lower || "connect" in lower || "unknownhost" in lower || "网络" in msg -> SyncFailureCategory.NETWORK
                "解析" in msg || "格式" in msg || "html" in lower -> SyncFailureCategory.API_CHANGED
                else -> SyncFailureCategory.UNKNOWN
            }
        }
    }
    return SyncFailureInfo(category = category, detail = msg)
}
