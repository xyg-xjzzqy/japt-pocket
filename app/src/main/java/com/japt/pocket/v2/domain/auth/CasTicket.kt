package com.japt.pocket.v2.domain.auth

import java.net.URLDecoder
import java.util.concurrent.TimeUnit

fun appendCasTicket(url: String, ticket: String): String {
    val sep = if (url.contains('?')) "&" else "?"
    return url + sep + "ticket=" + ticket
}

fun looksLikeTgtGone(body: String, httpCode: Int): Boolean {
    val text = body.trim()
    if (httpCode == 404) return true
    if (text.isEmpty()) return false
    if (text.contains("失效") || text.contains("已过期") || text.contains("不存在")) return true
    if (Regex("expired|invalid\\s*tgt|ticket.*not\\s*found", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
        return true
    }
    if (httpCode == 500 && text.startsWith("TGT", ignoreCase = true)) return true
    return false
}

const val TGT_GONE_MESSAGE = "登录凭证已过期（学校统一认证不再认这张票据），请重新登录"

val CAS_LOCATION_HINTS = listOf("lyuapServer/login", "/cas/login", "cas.japt.com.cn")

fun looksLikeCasLoginUrl(url: String?): Boolean =
    !url.isNullOrBlank() && CAS_LOCATION_HINTS.any { url.contains(it, ignoreCase = true) }

fun casServiceFromCasLocation(location: String?): String? {
    val loc = location?.trim().orEmpty()
    if (loc.isEmpty()) return null
    if (CAS_LOCATION_HINTS.none { loc.contains(it, ignoreCase = true) }) return null
    val marker = "service="
    val at = loc.indexOf(marker, ignoreCase = true)
    if (at < 0) return null
    val raw = loc.substring(at + marker.length)
        .substringBefore('&')
        .substringBefore('#')
    if (raw.isBlank()) return null
    return runCatching {
        URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
    }.getOrDefault(raw)
}

object CasTokenPolicy {
    val ESTIMATED_TTL_MS: Long = TimeUnit.HOURS.toMillis(2)

    fun isUsable(tgt: String?): Boolean = !tgt.isNullOrBlank()

    fun estimatedExpiryAt(tgt: String?, issuedAt: Long): Long? =
        if (!isUsable(tgt) || issuedAt <= 0L) null else issuedAt + ESTIMATED_TTL_MS

    fun describe(tgt: String?, issuedAt: Long, now: Long = System.currentTimeMillis()): String {
        val t = tgt?.takeIf { it.isNotBlank() }
            ?: return "本地没有票据（未登录或已失效）"
        val head = "本地持有票据 ${t.take(14)}…"
        if (issuedAt <= 0L) return "$head（可用性以服务端判定为准）"
        val ageMin = (now - issuedAt).coerceAtLeast(0L) / 60_000L
        return "$head，末次换票于 $ageMin 分钟前"
    }
}
