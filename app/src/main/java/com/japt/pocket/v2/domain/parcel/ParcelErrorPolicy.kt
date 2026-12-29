package com.japt.pocket.v2.domain.parcel

import com.aggapp.core.model.Platform
import com.aggapp.core.model.PlatformError
import kotlinx.coroutines.TimeoutCancellationException
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * 取快递模块的纯逻辑错误模型：只描述“哪类错误”，绝不携带平台原始响应、Cookie、token、手机号。
 * UI 只消费 [ParcelFailure.message]（白名单文案）。
 */
enum class ParcelErrorKind {
    NEED_RELOGIN,
    RATE_LIMITED,
    NEED_ACTIVATE,
    NETWORK,
    PARSE_FAILED,
    UNSUPPORTED,
    TIMEOUT,
    SIGN_FAILED,
    UNKNOWN,
}

/** 可单测的错误分类结果（不含任何敏感原文）。 */
data class ParcelFailure(
    val platform: Platform,
    val kind: ParcelErrorKind,
    val retryAfterMillis: Long? = null,
    val overrideMessage: String? = null,
) {
    val message: String get() = overrideMessage?.takeIf { it.isNotBlank() } ?: ParcelErrorPolicy.message(kind, platform)
}

/**
 * 列表抓取的完整性元数据。仅在分页达到安全上限时 [truncated] 为 true，
 * 避免调用方把“已抓到上限”误当成平台只有这些包裹；旧的非列表调用不携带该元数据。
 */
data class ParcelListMetadata(
    val pagesFetched: Int,
    val truncated: Boolean = false,
)

/** 仓储层统一返回类型：平台调用不抛业务异常，只返回成功值或分类后的失败。 */
sealed interface ParcelResult<out T> {
    data class Success<T>(
        val value: T,
        val listMetadata: ParcelListMetadata? = null,
    ) : ParcelResult<T>
    data class Failure(val error: ParcelFailure) : ParcelResult<Nothing>
}

/** 单平台调用超时预算：PDD 内部多页/多源且自带 2s 翻页间隔，预算覆盖到分页安全上限。 */
object ParcelTimeouts {
    const val PDD_LIST_MS = 120_000L
    const val OTHER_LIST_MS = 30_000L
    const val DETAIL_PDD_MS = 35_000L
    const val DETAIL_OTHER_MS = 25_000L
    const val IDENTITY_MS = 25_000L
    const val PICKUP_CODE_PDD_MS = 120_000L
    const val PICKUP_CODE_OTHER_MS = 30_000L
    const val ALIVE_MS = 20_000L
    const val RATE_LIMIT_COOLDOWN_MS = 60_000L

    fun list(platform: Platform): Long =
        if (platform == Platform.PDD) PDD_LIST_MS else OTHER_LIST_MS

    fun detail(platform: Platform): Long =
        if (platform == Platform.PDD) DETAIL_PDD_MS else DETAIL_OTHER_MS

    fun pickupCode(platform: Platform): Long =
        if (platform == Platform.PDD) PICKUP_CODE_PDD_MS else PICKUP_CODE_OTHER_MS
}

object ParcelErrorPolicy {

    private val RATE_WORDS = listOf(
        "54001", "频繁", "频率", "太快", "限频", "冷却",
        "rate limit", "ratelimit", "too many requests", "too frequent", "limit",
    )

    private val LOGIN_WORDS = listOf(
        "100111", "用户信息失效", "请退出重新进入", "身份失效", "登录信息失效",
        "未登录", "请登录", "请先登录", "重新登录", "登录失效", "登录已失效", "登录已过期", "登录过期",
        "会话失效", "会话已失效", "notlogin", "needlogin", "nologin",
        "session_expired", "session expired", "sessionexpired",
        "token_empty", "token_expired", "token_exoired", "40001",
    )

    private val ACTIVATE_WORDS = listOf(
        "未激活", "去激活", "需激活", "需要激活", "激活物流", "物流未激活", "未开通", "未建立档案",
        "waybill-5026", "手淘用户不存在", "needactivate", "need_activate", "not activated",
    )

    /**
     * 把适配器/协程/IO 异常归类为稳定的错误种类。
     * 注意：本方法不处理取消；调用方需先分流 [TimeoutCancellationException] 与普通 CancellationException。
     */
    fun classify(platform: Platform, error: Throwable): ParcelFailure {
        val kind = when (error) {
            is PlatformError.NeedRelogin -> ParcelErrorKind.NEED_RELOGIN
            is PlatformError.RateLimited -> ParcelErrorKind.RATE_LIMITED
            is PlatformError.NeedActivate -> ParcelErrorKind.NEED_ACTIVATE
            is PlatformError.NetworkError -> ParcelErrorKind.NETWORK
            is PlatformError.SignFailed -> ParcelErrorKind.SIGN_FAILED
            is PlatformError.ParseFailed -> classifyParseFailure(error)
            is TimeoutCancellationException -> ParcelErrorKind.TIMEOUT
            is UnsupportedOperationException -> ParcelErrorKind.UNSUPPORTED
            is SocketTimeoutException -> ParcelErrorKind.TIMEOUT
            is IOException -> classifyNetwork(error)
            else -> classifyByMessage(error.message)
        }
        return ParcelFailure(
            platform = platform,
            kind = kind,
            retryAfterMillis = if (kind == ParcelErrorKind.RATE_LIMITED) {
                ParcelTimeouts.RATE_LIMIT_COOLDOWN_MS
            } else {
                null
            },
        )
    }

    /** ParseFailed 的 detail 可能带业务码/响应摘录：只在内部匹配关键词，绝不外传。 */
    private fun classifyParseFailure(error: PlatformError.ParseFailed): ParcelErrorKind {
        val text = ((error.message ?: "") + " " + (error.cause?.message ?: "")).lowercase()
        return when {
            containsAny(text, RATE_WORDS) -> ParcelErrorKind.RATE_LIMITED
            containsAny(text, ACTIVATE_WORDS) -> ParcelErrorKind.NEED_ACTIVATE
            containsAny(text, LOGIN_WORDS) -> ParcelErrorKind.NEED_RELOGIN
            else -> ParcelErrorKind.PARSE_FAILED
        }
    }

    private fun classifyNetwork(error: IOException): ParcelErrorKind {
        val text = (error.message ?: "").lowercase()
        return when {
            "54001" in text -> ParcelErrorKind.RATE_LIMITED
            else -> ParcelErrorKind.NETWORK
        }
    }

    private fun classifyByMessage(message: String?): ParcelErrorKind {
        val text = message.orEmpty().lowercase()
        if (text.isBlank()) return ParcelErrorKind.UNKNOWN
        return when {
            containsAny(text, RATE_WORDS) -> ParcelErrorKind.RATE_LIMITED
            containsAny(text, ACTIVATE_WORDS) -> ParcelErrorKind.NEED_ACTIVATE
            containsAny(text, LOGIN_WORDS) -> ParcelErrorKind.NEED_RELOGIN
            else -> ParcelErrorKind.UNKNOWN
        }
    }

    private fun containsAny(text: String, words: List<String>): Boolean =
        words.any { it.isNotBlank() && text.contains(it) }

    /** 中文友好文案白名单；不拼接异常原文。 */
    fun message(kind: ParcelErrorKind, platform: Platform? = null): String = when (kind) {
        ParcelErrorKind.NEED_RELOGIN -> "登录已失效，请重新登录"
        ParcelErrorKind.RATE_LIMITED -> "查询过于频繁，请稍后再试"
        ParcelErrorKind.NEED_ACTIVATE -> "物流服务未激活，请先完成授权"
        ParcelErrorKind.NETWORK -> "网络异常，请检查网络后重试"
        ParcelErrorKind.PARSE_FAILED -> "接口可能已更新，请稍后重试"
        ParcelErrorKind.UNSUPPORTED -> listUnsupportedMessage(platform)
        ParcelErrorKind.TIMEOUT -> "请求超时，请稍后重试"
        ParcelErrorKind.SIGN_FAILED -> "请求校验失败，请检查系统时间后重试"
        ParcelErrorKind.UNKNOWN -> "加载失败，请稍后重试"
    }

    /** 列表能力边界文案（京东没有列表，绝不以“暂无包裹”伪装成功）。 */
    fun listUnsupportedMessage(platform: Platform?): String = when (platform) {
        Platform.JD -> "京东暂不支持同步包裹列表，仅支持身份码取件与手工 Cookie 登录"
        Platform.SF -> "顺丰仅支持校园待取件，暂不支持该操作"
        Platform.PDD, Platform.TAOBAO -> "该平台暂不支持同步包裹列表"
        null -> "该平台暂不支持同步包裹列表"
    }

    /** 取件码能力边界文案。 */
    fun pickupUnsupportedMessage(platform: Platform): String = when (platform) {
        Platform.JD -> "京东暂不支持取件码查询，请使用身份码取件"
        Platform.SF -> "顺丰仅支持校园待取件列表直出的取件码，暂不支持单独查询"
        Platform.PDD, Platform.TAOBAO -> "该平台暂不支持取件码查询"
    }

    /**
     * 详情不可用时的回退说明（UI 用卡片既有字段渲染摘要）。
     * @param reason null 表示平台支持详情但本次没有返回数据；否则为失败/不支持分类。
     */
    fun detailFallbackMessage(platform: Platform, reason: ParcelErrorKind?): String = when {
        reason == null -> when (platform) {
            Platform.SF -> "该包裹暂无物流轨迹，已展示包裹摘要"
            else -> "暂无更多物流详情，已展示包裹摘要"
        }
        reason == ParcelErrorKind.UNSUPPORTED -> when (platform) {
            Platform.JD -> "京东暂不支持物流详情，已展示包裹摘要"
            Platform.SF -> "顺丰仅支持校园待取件，暂无物流轨迹，已展示包裹摘要"
            else -> "该平台暂不支持物流详情，已展示包裹摘要"
        }
        else -> "${message(reason, platform)}；已展示包裹摘要"
    }
}
