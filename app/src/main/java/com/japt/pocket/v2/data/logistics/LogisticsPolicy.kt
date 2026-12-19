package com.japt.pocket.v2.data.logistics

/** 物流后端全部走 POST，因此必须白名单列出可安全重放的只读查询；未知路径一律按写操作处理。 */
object LogisticsRequestPolicy {
    private val RETRYABLE_READ_PATHS = setOf(
        "/api/member/get",
        "/api/attr/get",
        "/api/order/get",
        "/api/guestbook/get",
        "/api/lost/get",
        "/api/oldtrading/get",
        "/api/oldtrading/leavemsg/get",
    )

    const val PENDING_WRITE_MESSAGE =
        "请求已发出但结果尚未确认，可能已经提交成功；请稍后刷新列表核对，勿立即重复操作"

    private val SAFE_QUERY_PAIR = Regex("[A-Za-z][A-Za-z0-9_-]{0,31}=[A-Za-z0-9_-]{0,128}")
    private val NAVIGATION_QUERY_KEYS = setOf(
        "next", "url", "uri", "redirect", "redirect_uri", "redirecturl", "return", "returnto",
        "returnurl", "callback", "continue", "target", "dest", "destination", "action", "do",
        "method", "route", "forward", "goto", "cmd", "execute", "op", "to",
    )

    /**
     * 只有“精确白名单路径 + 可选的安全标量查询串”才允许自动重试。
     * query 里不接受斜杠、反斜杠、编码字符、点/路径片段或跳转类参数名，
     * 防止 `/read?next=/write`、`/read/../write`、`/read%2f..` 等混淆把写请求带入重试路径。
     */
    fun isRetryableRead(path: String): Boolean {
        val raw = path.trim()
        if (raw.isEmpty() || raw.any { it.isWhitespace() || it.isISOControl() || it == '\\' || it == '#' }) {
            return false
        }
        val queryAt = raw.indexOf('?')
        val rawPath = if (queryAt < 0) raw else raw.substring(0, queryAt)
        if (rawPath !in RETRYABLE_READ_PATHS) return false
        if (queryAt < 0) return true
        val query = raw.substring(queryAt + 1)
        if (query.isEmpty()) return false
        return query.split('&').all { pair ->
            pair.matches(SAFE_QUERY_PAIR) &&
                pair.substringBefore('=').lowercase() !in NAVIGATION_QUERY_KEYS
        }
    }

    fun pendingWriteMessage(action: String): String =
        if (action.isBlank()) PENDING_WRITE_MESSAGE else "「${action.trim()}」$PENDING_WRITE_MESSAGE"

    fun writeActionLabel(path: String): String = when (path.trim().substringBefore('?')) {
        "/api/order/create" -> "提交报修"
        "/api/order/put" -> "处理报修单"
        "/api/leavemsg/create" -> "补充报修留言"
        "/api/unitify/uploadfile" -> "上传图片"
        "/api/guestbook/create" -> "提交留言/回复"
        "/api/lost/create" -> "发布失物招领"
        "/api/oldtrading/put" -> "更新二手交易"
        "/api/oldtrading/leavemsg/create" -> "提交二手评论"
        "/api/oldtrading/create" -> "发布二手物品"
        else -> "操作"
    }
}
