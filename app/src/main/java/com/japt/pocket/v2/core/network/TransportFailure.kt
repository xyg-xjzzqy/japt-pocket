package com.japt.pocket.v2.core.network

import com.japt.pocket.v2.core.error.AppError
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

object TransportFailure {

    enum class Kind { DROPPED, RESET, TIMEOUT, OTHER }

    fun isTransient(e: Throwable): Boolean = when (kind(e)) {
        Kind.DROPPED, Kind.RESET -> true
        else -> false
    }

    fun kind(e: Throwable): Kind {
        var node: Throwable? = e
        var depth = 0
        while (node != null && depth < 8) {
            val name = node.javaClass.name
            val msg = node.message.orEmpty().lowercase()

            if (msg.contains("canceled") || msg.contains("cancelled") || msg.contains("socket closed")) {
                return Kind.OTHER
            }
            if (node is EOFException || msg.contains("unexpected end of stream")) return Kind.DROPPED
            if (name.contains("StreamResetException") || name.contains("ConnectionShutdownException")) {
                return Kind.DROPPED
            }
            if (msg.contains("connection reset") || msg.contains("broken pipe") ||
                msg.contains("software caused connection abort")
            ) {
                return Kind.RESET
            }
            if (node is SocketTimeoutException || node is InterruptedIOException) return Kind.TIMEOUT

            node = node.cause
            depth++
        }
        return Kind.OTHER
    }

    fun explain(e: Throwable): String? = when (kind(e)) {
        Kind.DROPPED -> "服务端在返回响应前关闭了连接（常见于会话失效或网关校验）。"
        Kind.RESET -> "连接被对端重置，可能因网络切换或网关风控。"
        Kind.TIMEOUT -> "请求超时，请检查校园网或当前网络。"
        Kind.OTHER -> null
    }

    /**
     * 面向用户的原因说明：不包含域名、IP、端口、代理地址或底层异常类名。
     * 原始异常只保留在 AppError.cause 中供诊断，不能直接拼到页面文案里。
     */
    fun userReason(e: Throwable): String {
        var node: Throwable? = e
        var depth = 0
        var unknownHost = false
        var connectFailure = false
        var securityFailure = false
        while (node != null && depth < 8) {
            val name = node.javaClass.name
            val msg = node.message.orEmpty().lowercase()
            if (name.contains("UnknownHost", ignoreCase = true)) unknownHost = true
            if (name.contains("ConnectException", ignoreCase = true) ||
                name.contains("NoRouteToHost", ignoreCase = true) ||
                name.contains("PortUnreachable", ignoreCase = true)
            ) connectFailure = true
            if (name.contains("SSL", ignoreCase = true) || name.contains("Cert", ignoreCase = true) ||
                msg.contains("certificate") || msg.contains("handshake")
            ) securityFailure = true
            node = node.cause
            depth++
        }
        return when {
            kind(e) == Kind.TIMEOUT -> "连接超时，请检查网络后重试"
            kind(e) == Kind.DROPPED -> "服务暂时无响应，请稍后重试"
            kind(e) == Kind.RESET -> "连接被中断，请检查网络后重试"
            unknownHost -> "无法解析服务器地址，请检查网络后重试"
            connectFailure -> "无法连接到服务器，请检查网络后重试"
            securityFailure -> "安全连接失败，请检查网络或系统时间后重试"
            else -> "网络异常，请稍后重试"
        }
    }
}

fun networkErrorOf(target: String, cause: IOException, extra: String? = null): AppError.Network {
    val service = if (target.startsWith("http://", ignoreCase = true) ||
        target.startsWith("https://", ignoreCase = true)
    ) {
        "服务"
    } else {
        target.substringBefore(' ').ifBlank { "服务" }
    }
    return AppError.Network(
        buildString {
            append("连接").append(service).append("失败：").append(TransportFailure.userReason(cause))
            if (!extra.isNullOrBlank()) append("（").append(extra).append("）")
        },
        cause,
    )
}
