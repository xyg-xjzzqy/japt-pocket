package com.japt.pocket.v2.plugins

import com.japt.pocket.v2.core.kernel.KernelPlugin
import com.japt.pocket.v2.core.kernel.KernelPluginDescriptor
import com.japt.pocket.v2.core.kernel.PluginContext
import com.japt.pocket.v2.data.bus.BusRepository
import com.japt.pocket.v2.data.train.TrainTicketRepository
import javax.inject.Inject

class BusQueryPlugin @Inject constructor(
    private val implementation: BusRepository,
) : KernelPlugin {
    override val descriptor = KernelPluginDescriptor(id = "feature.bus.query")

    override fun install(context: PluginContext) {
        context.provide(FeatureCapabilities.BUS_QUERY_GATEWAY, implementation)
    }
}

class TrainQueryPlugin @Inject constructor(
    private val implementation: TrainTicketRepository,
) : KernelPlugin {
    override val descriptor = KernelPluginDescriptor(id = "feature.train.query")

    override fun install(context: PluginContext) {
        context.provide(FeatureCapabilities.TRAIN_QUERY_GATEWAY, implementation)
    }
}
