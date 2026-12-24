package com.japt.pocket.v2.data.library

import com.japt.pocket.v2.core.security.RequestOriginPolicy

data class LibRenewPlan(
    val method: String,
    val url: String,
    val fields: Map<String, String>,
)

object LibRequestPolicy {
    const val RENEW_PENDING_MESSAGE =
        "续借请求可能已送达，但结果尚未确认；请稍后刷新在借列表核对应还日期，勿立即重复续借"
    const val RENEW_EXPIRED_PENDING_MESSAGE =
        "图书馆登录态已失效，本次续借结果未确认；请重新登录后刷新在借列表核对，勿立即重复续借"

    /** 只有非续借的只读请求允许因会话过期重放；续借属于非幂等写操作，绝不自动重放。 */
    fun canAutoRetry(method: String, isRenew: Boolean): Boolean =
        !isRenew && method.trim().equals("GET", ignoreCase = true)

    private val SAFE_DISCOVERED_READ_SEGMENTS = setOf(
        "currentloanlist",
        "currentspecloanlist",
        "renewlist",
        "borrowlist",
        "loanlist",
        "borrowhistory",
        "loanhistory",
        "borrowrecord",
        "loanrecord",
    )
    private val DISCOVERED_ACTION_PREFIXES = listOf(
        "do", "act", "exec", "renew", "return", "reserve", "cancel", "delete", "remove",
        "save", "submit", "add", "create", "update", "edit", "modify", "apply", "pay",
        "order", "booking", "collect", "export", "print",
    )
    private val DISCOVERED_ACTION_WORDS = listOf(
        "renew", "return", "reserve", "cancel", "delete", "remove", "submit", "dorequest",
        "pay", "order", "booking", "action",
    )
    private val DISCOVERED_READ_HINTS = listOf(
        "current", "list", "history", "record", "query", "search", "my", "info", "detail", "view",
    )

    /**
     * 从读者空间 HTML 自动发现的“在借列表”候选必须像只读端点。
     * 页面里的续借/归还/预约/注销链接同样是 /opac/loan/...，刷新列表时绝不能误当成查询 GET 自动访问。
     * 无法确认只读的路径一律拒绝；调用方仍保留代码内置的已知只读候选。
     */
    fun isSafeDiscoveredLoanRead(path: String): Boolean {
        val pathOnly = path.trim().substringBefore('?').substringBefore('#').lowercase()
        if (!pathOnly.startsWith("/opac/") || pathOnly.contains("login") || pathOnly.contains("logout")) {
            return false
        }
        if (listOf("/opac/reservation/", "/opac/recommend/", "/opac/media/", "/opac/special/")
                .any { pathOnly.startsWith(it) }
        ) {
            return false
        }
        if (pathOnly == "/opac/reader/space") return true
        val segment = pathOnly.trimEnd('/').substringAfterLast('/')
        if (segment.isBlank()) return false
        if (segment in SAFE_DISCOVERED_READ_SEGMENTS) return true
        if (DISCOVERED_ACTION_WORDS.any { segment.contains(it) } ||
            DISCOVERED_ACTION_PREFIXES.any { segment.startsWith(it) }
        ) {
            return false
        }
        return DISCOVERED_READ_HINTS.any { marker ->
            if (marker == "my") segment.startsWith("my") else segment.contains(marker)
        }
    }

    /**
     * 一次续借只选择一个确定的动作，不再按多个方法/端点轮询尝试。
     * 页面提供真实续借链接时按链接 GET；否则保留原有首选兜底动作（POST /opac/loan/renew）。
     * 链接必须是图书馆同源地址；返回 null 表示缺少可用动作或地址不可信。
     */
    fun renewPlan(loan: LibLoan, libraryBase: String): LibRenewPlan? {
        val rawUrl = loan.renewUrl?.trim().orEmpty()
        if (rawUrl.isNotEmpty()) {
            val resolved = RequestOriginPolicy.resolveRedirect(libraryBase.trimEnd('/') + "/", rawUrl)
            if (!resolved.canFollowSameOrigin) return null
            return LibRenewPlan("GET", resolved.nextUrl!!, emptyMap())
        }
        val id = loan.renewArg?.takeIf { it.isNotBlank() }
            ?: loan.barcode.takeIf { it.isNotBlank() }
            ?: return null
        return LibRenewPlan(
            method = "POST",
            url = libraryBase.trimEnd('/') + "/opac/loan/renew",
            fields = mapOf("barcode" to id),
        )
    }
}
