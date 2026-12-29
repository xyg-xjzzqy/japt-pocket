package com.japt.pocket.v2.plugins

import com.japt.pocket.v2.core.kernel.CapabilityKey
import com.japt.pocket.v2.domain.charging.ChargingGateway
import com.japt.pocket.v2.domain.chat.ChatGateway
import com.japt.pocket.v2.domain.controlplane.ControlPlaneGateway
import com.japt.pocket.v2.domain.controlplane.ModuleManifestRegistry
import com.japt.pocket.v2.domain.traffic.BusQueryGateway
import com.japt.pocket.v2.domain.traffic.TrainQueryGateway

/** 插件之间的稳定契约；键名带版本，实现类可替换而无需修改消费者。 */
object FeatureCapabilities {
    val CONTROL_PLANE_GATEWAY = CapabilityKey<ControlPlaneGateway>("core.controlplane.gateway.v1")
    val MODULE_REGISTRY = CapabilityKey<ModuleManifestRegistry>("core.controlplane.registry.v1")
    val CHARGING_GATEWAY = CapabilityKey<ChargingGateway>("feature.charging.gateway.v1")
    val CHAT_GATEWAY = CapabilityKey<ChatGateway>("feature.chat.gateway.v1")
    val BUS_QUERY_GATEWAY = CapabilityKey<BusQueryGateway>("feature.bus.gateway.v1")
    val TRAIN_QUERY_GATEWAY = CapabilityKey<TrainQueryGateway>("feature.train.gateway.v1")
}
