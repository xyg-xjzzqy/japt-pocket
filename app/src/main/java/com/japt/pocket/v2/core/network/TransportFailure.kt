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
}

fun networkErrorOf(target: String, cause: IOException, extra: String? = null): AppError.Network {
    val why = TransportFailure.explain(cause)
    return AppError.Network(
        buildString {
            append("连接失败：").append(target.take(180))
            if (!extra.isNullOrBlank()) append('\n').append(extra)
            append("\n原因：").append(cause.message ?: cause.javaClass.simpleName)
            if (why != null) append('\n').append(why)
        },
        cause,
    )
}
