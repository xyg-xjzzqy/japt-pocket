package com.japt.pocket.v2.domain.controlplane

import java.net.URI

/**
 * 纯函数控制面评估与安全校验引擎。
 *
 * 行为与 `contracts/fixtures/control-plane-golden.json` 和 `server/chat/control_plane.py`
 * 保持字节级语义一致：
 * 1. 未知 status 故障安全回退为 DEGRADED（允许原生运行并提示，不误锁死用户）；
 * 2. 客户端版本号低于 minVersion 时，有降级动作则切 FALLBACK_ONLY，否则切 DISABLED；
 * 3. 动态端点必须为严格 `https://`、禁止 userinfo（`@`）、且主机名精确命中或属于 `allowedHosts` 子域名。
 */
object ControlPlaneEvaluator {

    private const val MAX_URL_LENGTH = 512

    data class StatusEvaluation(
        val effectiveStatus: ControlPlaneModuleStatus,
        val allowNativeWrite: Boolean,
        val versionBlocked: Boolean,
    )

    fun evaluateEffectiveStatus(
        moduleStatus: String?,
        minVersion: Int,
        clientVersion: Int,
        hasFallback: Boolean,
    ): StatusEvaluation {
        val normalized = moduleStatus?.trim()?.lowercase().orEmpty()
        return when (normalized) {
            ControlPlaneModuleStatus.DISABLED.wireValue -> StatusEvaluation(
                effectiveStatus = ControlPlaneModuleStatus.DISABLED,
                allowNativeWrite = false,
                versionBlocked = false,
            )
            ControlPlaneModuleStatus.FALLBACK_ONLY.wireValue -> StatusEvaluation(
                effectiveStatus = ControlPlaneModuleStatus.FALLBACK_ONLY,
                allowNativeWrite = false,
                versionBlocked = false,
            )
            ControlPlaneModuleStatus.ENABLED.wireValue -> {
                if (clientVersion < minVersion) {
                    StatusEvaluation(
                        effectiveStatus = if (hasFallback) {
                            ControlPlaneModuleStatus.FALLBACK_ONLY
                        } else {
                            ControlPlaneModuleStatus.DISABLED
                        },
                        allowNativeWrite = false,
                        versionBlocked = true,
                    )
                } else {
                    StatusEvaluation(
                        effectiveStatus = ControlPlaneModuleStatus.ENABLED,
                        allowNativeWrite = true,
                        versionBlocked = false,
                    )
                }
            }
            ControlPlaneModuleStatus.DEGRADED.wireValue -> {
                if (clientVersion < minVersion) {
                    StatusEvaluation(
                        effectiveStatus = if (hasFallback) {
                            ControlPlaneModuleStatus.FALLBACK_ONLY
                        } else {
                            ControlPlaneModuleStatus.DISABLED
                        },
                        allowNativeWrite = false,
                        versionBlocked = true,
                    )
                } else {
                    StatusEvaluation(
                        effectiveStatus = ControlPlaneModuleStatus.DEGRADED,
                        allowNativeWrite = true,
                        versionBlocked = false,
                    )
                }
            }
            else -> StatusEvaluation(
                effectiveStatus = ControlPlaneModuleStatus.DEGRADED,
                allowNativeWrite = true,
                versionBlocked = false,
            )
        }
    }

    fun isValidHttpsUrl(url: String?): Boolean {
        if (url.isNullOrEmpty() || url.length > MAX_URL_LENGTH) return false
        if (url.trim() != url) return false
        if (url.any { it.isWhitespace() || Character.isISOControl(it) }) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val rawAuthority = uri.rawAuthority ?: return false
        if (rawAuthority.isEmpty() || '@' in rawAuthority || uri.rawUserInfo != null) return false
        val host = uri.host?.trim()?.lowercase()?.trimEnd('.').orEmpty()
        if (host.isEmpty() || '.' !in host) return false
        return true
    }

    fun isEndpointUrlAllowed(url: String?, allowedHosts: Collection<String>): Boolean {
        if (allowedHosts.isEmpty() || !isValidHttpsUrl(url)) return false
        val uri = runCatching { URI(url!!) }.getOrNull() ?: return false
        val host = uri.host?.trim()?.lowercase()?.trimEnd('.').orEmpty()
        if (host.isEmpty()) return false
        return allowedHosts.any { rawAllowed ->
            val allowed = rawAllowed.trim().lowercase().trimEnd('.')
            allowed.isNotEmpty() && (host == allowed || host.endsWith(".$allowed"))
        }
    }

    fun evaluateModule(
        config: ControlPlaneModuleConfig,
        clientAndroidVersionCode: Int,
    ): EffectiveModulePolicy {
        val eval = evaluateEffectiveStatus(
            moduleStatus = config.rawStatus,
            minVersion = config.minAndroidVersionCode,
            clientVersion = clientAndroidVersionCode,
            hasFallback = config.fallbackAction.isAvailable,
        )
        val effectiveNotice = when {
            config.notice.isNotBlank() -> config.notice
            eval.versionBlocked -> "当前版本过旧，请更新吉通 App 或暂用官方入口"
            else -> ""
        }
        val safeEndpoints = config.endpoints.filterValues { candidate ->
            isEndpointUrlAllowed(candidate, config.allowedHosts)
        }
        return EffectiveModulePolicy(
            moduleId = config.id,
            moduleName = config.name,
            tier = config.tier,
            effectiveStatus = eval.effectiveStatus,
            allowNativeWrite = eval.allowNativeWrite,
            notice = effectiveNotice,
            minAndroidVersionCode = config.minAndroidVersionCode,
            fallbackAction = config.fallbackAction,
            allowedHosts = config.allowedHosts,
            endpoints = safeEndpoints,
            versionBlocked = eval.versionBlocked,
        )
    }

    fun resolveEndpoint(
        policy: EffectiveModulePolicy?,
        key: String,
        defaultUrl: String,
    ): String {
        val candidate = policy?.endpoints?.get(key)?.trim().orEmpty()
        if (candidate.isEmpty()) return defaultUrl
        return if (isEndpointUrlAllowed(candidate, policy?.allowedHosts.orEmpty())) {
            candidate.trimEnd('/')
        } else {
            defaultUrl
        }
    }
}
