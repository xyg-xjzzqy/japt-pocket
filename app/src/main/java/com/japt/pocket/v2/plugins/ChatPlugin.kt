package com.japt.pocket.v2.plugins

import com.japt.pocket.v2.core.kernel.KernelPlugin
import com.japt.pocket.v2.core.kernel.KernelPluginDescriptor
import com.japt.pocket.v2.core.kernel.PluginContext
import com.japt.pocket.v2.data.chat.ChatRepository
import javax.inject.Inject

class ChatPlugin @Inject constructor(
    private val implementation: ChatRepository,
) : KernelPlugin {
    override val descriptor = KernelPluginDescriptor(id = "feature.chat")

    override fun install(context: PluginContext) {
        context.provide(FeatureCapabilities.CHAT_GATEWAY, implementation)
    }
}
