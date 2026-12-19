package com.japt.pocket.v2.data.portal

/** 门户请求的幂等语义分类：决定传输失败或登录态失效后是否允许自动重放。 */
internal enum class PortalRequestKind {
    /** GET 查询，天然幂等。 */
    Read,

    /** 以 POST 发出的只读查询（如 query/get 语义），服务端不产生写副作用。 */
    IdempotentQueryPost,

    /** 会产生副作用的 JSON POST（如标记已读等），绝不自动重放。 */
    WritePost,
}

internal object PortalReplayPolicy {
    fun postKind(idempotentQuery: Boolean): PortalRequestKind =
        if (idempotentQuery) PortalRequestKind.IdempotentQueryPost else PortalRequestKind.WritePost

    /** 传输层瞬时失败（DROPPED/RESET/超时）后能否重建会话并重发。 */
    fun canReplayAfterTransportFailure(kind: PortalRequestKind): Boolean =
        kind == PortalRequestKind.Read || kind == PortalRequestKind.IdempotentQueryPost

    /** 收到 302 重登码后能否重建门户会话并重发同一请求体。 */
    fun canReplayAfterRelogin(kind: PortalRequestKind): Boolean =
        kind == PortalRequestKind.Read || kind == PortalRequestKind.IdempotentQueryPost
}
