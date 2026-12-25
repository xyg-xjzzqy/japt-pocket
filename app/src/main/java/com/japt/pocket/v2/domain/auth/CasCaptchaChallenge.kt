package com.japt.pocket.v2.domain.auth

/** 统一认证登录时服务端下发的图形校验载荷（纯领域模型，与底层 HTTP 客户端解耦）。 */
data class CasCaptchaChallenge(
    val uid: String,
    val content: String,
)
