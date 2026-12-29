package com.japt.pocket.v2.plugins

import com.japt.pocket.v2.core.kernel.KernelPlugin
import com.japt.pocket.v2.core.kernel.KernelPluginDescriptor
import com.japt.pocket.v2.core.kernel.PluginContext
import com.japt.pocket.v2.data.controlplane.ControlPlaneRepository
import com.japt.pocket.v2.domain.controlplane.ModuleManifestRegistry
import javax.inject.Inject

/**
 * 远程总控与模块清单插件：
 * 在 MicroKernel 中发布 [FeatureCapabilities.CONTROL_PLANE_GATEWAY] 与
 * [FeatureCapabilities.MODULE_REGISTRY]，让全量 18 个模块共享统一的熔断与契约元数据宿主。
 */
class ControlPlanePlugin @Inject constructor(
    private val implementation: ControlPlaneRepository,
) : KernelPlugin {
    override val descriptor = KernelPluginDescriptor(id = "core.controlplane")

    override fun install(context: PluginContext) {
        context.provide(FeatureCapabilities.CONTROL_PLANE_GATEWAY, implementation)
        context.provide(FeatureCapabilities.MODULE_REGISTRY, ModuleManifestRegistry())
    }
}
