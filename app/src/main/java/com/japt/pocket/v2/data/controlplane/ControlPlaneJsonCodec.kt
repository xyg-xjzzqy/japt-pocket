package com.japt.pocket.v2.data.controlplane

import com.japt.pocket.v2.domain.controlplane.ControlPlaneChannels
import com.japt.pocket.v2.domain.controlplane.ControlPlaneEvaluator
import com.japt.pocket.v2.domain.controlplane.ControlPlaneFallbackAction
import com.japt.pocket.v2.domain.controlplane.ControlPlaneFallbackType
import com.japt.pocket.v2.domain.controlplane.ControlPlaneManifest
import com.japt.pocket.v2.domain.controlplane.ControlPlaneModuleConfig
import com.japt.pocket.v2.domain.controlplane.ControlPlaneModuleStatus
import com.japt.pocket.v2.domain.controlplane.ControlPlaneModuleTier
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class ControlPlaneManifestDto(
    val schemaVersion: Int = 1,
    val revision: String = "",
    val updatedAt: Long = 0L,
    val ttlSeconds: Int = 300,
    val globalNotice: String = "",
    val channels: ControlPlaneChannelsDto = ControlPlaneChannelsDto(),
    val modules: Map<String, ControlPlaneModuleDto> = emptyMap(),
)

@Serializable
internal data class ControlPlaneChannelsDto(
    val primaryUrl: String = "",
    val mirrorUrls: List<String> = emptyList(),
)

@Serializable
internal data class ControlPlaneFallbackDto(
    val type: String = "none",
    val label: String = "",
    val target: String = "",
)

@Serializable
internal data class ControlPlaneModuleDto(
    val id: String = "",
    val name: String = "",
    val tier: String = "community",
    val status: String = "enabled",
    val notice: String = "",
    val minAndroidVersionCode: Int = 1,
    val minIosBuild: Int = 1,
    val fallbackAction: ControlPlaneFallbackDto = ControlPlaneFallbackDto(),
    val allowedHosts: List<String> = emptyList(),
    val endpoints: Map<String, String> = emptyMap(),
)

internal object ControlPlaneJsonCodec {

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 解析原始 JSON 为 [ControlPlaneManifest]。
     *
     * 当传入 [baseline]（来自随包内置的 `assets/control-plane.v1.json`）时：
     * 1. 所有已知模块的 `allowedHosts` 强制锚定到 [baseline]，杜绝镜像站或中间配置放宽域名白名单；
     * 2. 动态 `endpoints` 仅保留通过 [ControlPlaneEvaluator.isEndpointUrlAllowed] 的严格 HTTPS 地址；
     * 3. [baseline] 中存在但远端缺失的模块自动回填默认配置；
     * 4. `channels.mirrorUrls` 过滤非法非 HTTPS URL，且当远端列表为空时保留内置镜像兜底地址。
     */
    fun decodeOrNull(
        rawJson: String,
        baseline: ControlPlaneManifest? = null,
    ): ControlPlaneManifest? {
        val dto = runCatching { json.decodeFromString<ControlPlaneManifestDto>(rawJson) }.getOrNull()
            ?: return null
        if (dto.schemaVersion != 1) return null

        val safeTtl = dto.ttlSeconds.coerceIn(30, 86_400)
        val safePrimary = dto.channels.primaryUrl.trim().takeIf {
            it.isNotEmpty() && ControlPlaneEvaluator.isValidHttpsUrl(it)
        }.orEmpty()
        val parsedMirrors = dto.channels.mirrorUrls
            .map { it.trim() }
            .filter { ControlPlaneEvaluator.isValidHttpsUrl(it) }
            .distinct()
            .take(8)
        val finalMirrors = parsedMirrors.ifEmpty { baseline?.channels?.mirrorUrls.orEmpty() }

        val mergedModules = linkedMapOf<String, ControlPlaneModuleConfig>()
        if (baseline != null) {
            for ((modId, baseMod) in baseline.modules) {
                val remote = dto.modules[modId]
                mergedModules[modId] = if (remote == null) {
                    baseMod
                } else {
                    mapModule(modId = modId, dto = remote, anchoredBase = baseMod)
                }
            }
            // 允许远端前向扩展新模块，但无内置白名单的扩展模块不允许覆盖任何动态端点。
            for ((modId, remote) in dto.modules) {
                if (modId !in mergedModules && modId.isNotBlank()) {
                    mergedModules[modId] = mapModule(
                        modId = modId,
                        dto = remote.copy(allowedHosts = emptyList(), endpoints = emptyMap()),
                        anchoredBase = null,
                    )
                }
            }
        } else {
            for ((modId, remote) in dto.modules) {
                if (modId.isNotBlank()) {
                    mergedModules[modId] = mapModule(modId = modId, dto = remote, anchoredBase = null)
                }
            }
        }

        return ControlPlaneManifest(
            schemaVersion = dto.schemaVersion,
            revision = dto.revision.trim(),
            updatedAt = dto.updatedAt.coerceAtLeast(0L),
            ttlSeconds = safeTtl,
            globalNotice = dto.globalNotice.trim().take(300),
            channels = ControlPlaneChannels(
                primaryUrl = safePrimary,
                mirrorUrls = finalMirrors,
            ),
            modules = mergedModules,
        )
    }

    private fun mapModule(
        modId: String,
        dto: ControlPlaneModuleDto,
        anchoredBase: ControlPlaneModuleConfig?,
    ): ControlPlaneModuleConfig {
        val allowedHosts = anchoredBase?.allowedHosts ?: dto.allowedHosts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val rawStatus = dto.status.trim().lowercase().ifEmpty { "enabled" }
        val parsedStatus = ControlPlaneModuleStatus.fromWireOrNull(rawStatus) ?: ControlPlaneModuleStatus.DEGRADED
        val fallbackType = ControlPlaneFallbackType.fromWire(dto.fallbackAction.type)
        val fallbackTarget = dto.fallbackAction.target.trim().take(512)
        val safeFallback = if (fallbackType == ControlPlaneFallbackType.URL &&
            fallbackTarget.isNotEmpty() &&
            !ControlPlaneEvaluator.isValidHttpsUrl(fallbackTarget)
        ) {
            anchoredBase?.fallbackAction ?: ControlPlaneFallbackAction()
        } else if (fallbackType == ControlPlaneFallbackType.NONE) {
            ControlPlaneFallbackAction()
        } else {
            ControlPlaneFallbackAction(
                type = fallbackType,
                label = dto.fallbackAction.label.trim().take(40),
                target = fallbackTarget,
            )
        }
        val safeEndpoints = dto.endpoints
            .mapKeys { it.key.trim() }
            .mapValues { it.value.trim() }
            .filter { (k, v) -> k.isNotEmpty() && ControlPlaneEvaluator.isEndpointUrlAllowed(v, allowedHosts) }

        return ControlPlaneModuleConfig(
            id = anchoredBase?.id ?: dto.id.trim().ifEmpty { modId },
            name = anchoredBase?.name ?: dto.name.trim().ifEmpty { modId },
            tier = anchoredBase?.tier ?: ControlPlaneModuleTier.fromWire(dto.tier),
            status = parsedStatus,
            rawStatus = rawStatus,
            notice = dto.notice.trim().take(240),
            minAndroidVersionCode = dto.minAndroidVersionCode.coerceIn(1, 1_000_000),
            minIosBuild = dto.minIosBuild.coerceIn(1, 1_000_000),
            fallbackAction = safeFallback,
            allowedHosts = allowedHosts,
            endpoints = safeEndpoints,
        )
    }
}
