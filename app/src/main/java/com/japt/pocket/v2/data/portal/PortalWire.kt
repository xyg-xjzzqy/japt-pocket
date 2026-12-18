package com.japt.pocket.v2.data.portal

import com.japt.pocket.v2.domain.auth.casServiceFromCasLocation
import com.japt.pocket.v2.domain.auth.looksLikeCasLoginUrl

object PortalWire {
    const val ILLEGAL_JUMP_PATH = "/ng/illegal-jump"

    fun looksLikeIllegalJump(location: String?): Boolean =
        !location.isNullOrBlank() && location.contains(ILLEGAL_JUMP_PATH, ignoreCase = true)

    fun looksLikeCasLogin(location: String?): Boolean = looksLikeCasLoginUrl(location)

    fun casServiceFrom(location: String?): String? = casServiceFromCasLocation(location)

    fun isGatewayRejection(location: String?): Boolean = looksLikeIllegalJump(location)

    fun describeLocation(location: String?): String = when {
        location.isNullOrBlank() -> "302（未给出 Location）"
        looksLikeIllegalJump(location) -> "被门户网关判为「非法跳转」"
        looksLikeCasLogin(location) -> "被送回统一认证登录页（未登录/会话失效）"
        location.contains("/shiro-cas", ignoreCase = true) -> "回到门户 SSO 入口"
        else -> location.take(140)
    }
}
