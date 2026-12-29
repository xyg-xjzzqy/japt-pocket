package com.japt.pocket.v2.plugins

import com.japt.pocket.v2.core.kernel.KernelPlugin
import com.japt.pocket.v2.core.kernel.KernelPluginDescriptor
import com.japt.pocket.v2.core.kernel.PluginContext
import com.japt.pocket.v2.data.charging.ChargingRepository
import javax.inject.Inject

class ChargingPlugin @Inject constructor(
    private val implementation: ChargingRepository,
) : KernelPlugin {
    override val descriptor = KernelPluginDescriptor(
        id = "feature.charging",
        dependencies = setOf("core.controlplane"),
    )

    override fun install(context: PluginContext) {
        implementation.attachControlPlane(context.require(FeatureCapabilities.CONTROL_PLANE_GATEWAY))
        context.provide(FeatureCapabilities.CHARGING_GATEWAY, implementation)
    }
}
