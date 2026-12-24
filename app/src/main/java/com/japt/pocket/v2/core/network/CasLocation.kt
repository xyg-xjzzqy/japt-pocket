package com.japt.pocket.v2.core.network

import java.net.URLDecoder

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
