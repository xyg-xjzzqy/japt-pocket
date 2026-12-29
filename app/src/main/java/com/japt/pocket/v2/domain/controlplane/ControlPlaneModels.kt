package com.japt.pocket.v2.domain.controlplane

/**
 * 模块远端状态（与 `contracts/remote-config/control-plane.schema.json` 一一对应）。
 */
enum class ControlPlaneModuleStatus(val wireValue: String) {
    ENABLED("enabled"),
    DEGRADED("degraded"),
    FALLBACK_ONLY("fallback_only"),
    DISABLED("disabled");

    companion object {
        fun fromWireOrNull(raw: String?): ControlPlaneModuleStatus? =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) }
    }
}

enum class ControlPlaneFallbackType(val wireValue: String) {
    NONE("none"),
    WECHAT_MINIPROGRAM("wechat_miniprogram"),
    ALIPAY_MINIPROGRAM("alipay_miniprogram"),
    URL("url");

    companion object {
        fun fromWire(raw: String?): ControlPlaneFallbackType =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: NONE
    }
}

enum class ControlPlaneModuleTier(val wireValue: String) {
    PAYMENT("payment"),
    EXPRESS("express"),
    CAMPUS("campus"),
    COMMUNITY("community");

    companion object {
        fun fromWire(raw: String?): ControlPlaneModuleTier =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: COMMUNITY
    }
}

data class ControlPlaneFallbackAction(
    val type: ControlPlaneFallbackType = ControlPlaneFallbackType.NONE,
    val label: String = "",
    val target: String = "",
) {
    val isAvailable: Boolean
        get() = type != ControlPlaneFallbackType.NONE && target.isNotBlank()
}

data class ControlPlaneChannels(
    val primaryUrl: String = "",
    val mirrorUrls: List<String> = emptyList(),
)

data class ControlPlaneModuleConfig(
    val id: String,
    val name: String,
    val tier: ControlPlaneModuleTier,
    val status: ControlPlaneModuleStatus = ControlPlaneModuleStatus.ENABLED,
    val rawStatus: String = status.wireValue,
    val notice: String = "",
    val minAndroidVersionCode: Int = 1,
    val minIosBuild: Int = 1,
    val fallbackAction: ControlPlaneFallbackAction = ControlPlaneFallbackAction(),
    val allowedHosts: List<String> = emptyList(),
    val endpoints: Map<String, String> = emptyMap(),
)

data class ControlPlaneManifest(
    val schemaVersion: Int = 1,
    val revision: String = "",
    val updatedAt: Long = 0L,
    val ttlSeconds: Int = 300,
    val globalNotice: String = "",
    val channels: ControlPlaneChannels = ControlPlaneChannels(),
    val modules: Map<String, ControlPlaneModuleConfig> = emptyMap(),
)

/**
 * 模块在当前客户端版本号下的最终生效策略。
 */
data class EffectiveModulePolicy(
    val moduleId: String,
    val moduleName: String,
    val tier: ControlPlaneModuleTier,
    val effectiveStatus: ControlPlaneModuleStatus,
    val allowNativeWrite: Boolean,
    val notice: String,
    val minAndroidVersionCode: Int,
    val fallbackAction: ControlPlaneFallbackAction,
    val allowedHosts: List<String>,
    val endpoints: Map<String, String>,
    val versionBlocked: Boolean = false,
) {
    val isRouteBlocked: Boolean
        get() = effectiveStatus == ControlPlaneModuleStatus.FALLBACK_ONLY ||
            effectiveStatus == ControlPlaneModuleStatus.DISABLED

    val isDegraded: Boolean
        get() = effectiveStatus == ControlPlaneModuleStatus.DEGRADED
}

/**
 * 写操作被云端总控硬闸拦截时抛出的领域异常。
 *
 * 支付、控阀、下单等敏感写入在 Repository 底层调用 [ControlPlaneGateway.requireNativeWriteAllowed]
 * 时，若模块处于 `fallback_only` / `disabled` 或低于最低支持版本，立即阻断网络/蓝牙请求。
 */
class ModuleWriteBlockedException(
    val policy: EffectiveModulePolicy,
    message: String = buildBlockedMessage(policy),
) : IllegalStateException(message) {
    companion object {
        fun buildBlockedMessage(policy: EffectiveModulePolicy): String {
            if (policy.notice.isNotBlank()) return policy.notice
            return when (policy.effectiveStatus) {
                ControlPlaneModuleStatus.FALLBACK_ONLY ->
                    "${policy.moduleName}当前已切换为官方入口兜底，暂不可执行原生操作"
                ControlPlaneModuleStatus.DISABLED ->
                    "${policy.moduleName}当前已暂停服务，请稍后再试"
                else ->
                    "${policy.moduleName}当前不可执行写操作"
            }
        }
    }
}
