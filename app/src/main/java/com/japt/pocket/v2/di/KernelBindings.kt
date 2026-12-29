package com.japt.pocket.v2.di

import com.japt.pocket.v2.core.kernel.KernelPlugin
import com.japt.pocket.v2.core.kernel.MicroKernel
import com.japt.pocket.v2.domain.charging.ChargingGateway
import com.japt.pocket.v2.domain.chat.ChatGateway
import com.japt.pocket.v2.domain.controlplane.ControlPlaneGateway
import com.japt.pocket.v2.domain.controlplane.ModuleManifestRegistry
import com.japt.pocket.v2.domain.traffic.BusQueryGateway
import com.japt.pocket.v2.domain.traffic.TrainQueryGateway
import com.japt.pocket.v2.plugins.BusQueryPlugin
import com.japt.pocket.v2.plugins.ChargingPlugin
import com.japt.pocket.v2.plugins.ChatPlugin
import com.japt.pocket.v2.plugins.ControlPlanePlugin
import com.japt.pocket.v2.plugins.FeatureCapabilities
import com.japt.pocket.v2.plugins.TrainQueryPlugin
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton

/**
 * 装配根是唯一认识插件实现类的宿主侧。
 * 能力消费者只得到领域接口，不知道提供者是哪个仓库。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class KernelPluginModule {
    @Binds
    @IntoSet
    abstract fun bindControlPlanePlugin(implementation: ControlPlanePlugin): KernelPlugin

    @Binds
    @IntoSet
    abstract fun bindChargingPlugin(implementation: ChargingPlugin): KernelPlugin

    @Binds
    @IntoSet
    abstract fun bindChatPlugin(implementation: ChatPlugin): KernelPlugin

    @Binds
    @IntoSet
    abstract fun bindBusQueryPlugin(implementation: BusQueryPlugin): KernelPlugin

    @Binds
    @IntoSet
    abstract fun bindTrainQueryPlugin(implementation: TrainQueryPlugin): KernelPlugin
}

@Module
@InstallIn(SingletonComponent::class)
object KernelProvidesModule {
    @Provides
    @Singleton
    fun provideMicroKernel(plugins: Set<@JvmSuppressWildcards KernelPlugin>): MicroKernel =
        MicroKernel(plugins).also { it.boot() }

    @Provides
    @Singleton
    fun provideControlPlaneGateway(kernel: MicroKernel): ControlPlaneGateway =
        kernel.capability(FeatureCapabilities.CONTROL_PLANE_GATEWAY)

    @Provides
    @Singleton
    fun provideModuleManifestRegistry(kernel: MicroKernel): ModuleManifestRegistry =
        kernel.capability(FeatureCapabilities.MODULE_REGISTRY)

    @Provides
    @Singleton
    fun provideChargingGateway(kernel: MicroKernel): ChargingGateway =
        kernel.capability(FeatureCapabilities.CHARGING_GATEWAY)

    @Provides
    @Singleton
    fun provideChatGateway(kernel: MicroKernel): ChatGateway =
        kernel.capability(FeatureCapabilities.CHAT_GATEWAY)

    @Provides
    @Singleton
    fun provideBusQueryGateway(kernel: MicroKernel): BusQueryGateway =
        kernel.capability(FeatureCapabilities.BUS_QUERY_GATEWAY)

    @Provides
    @Singleton
    fun provideTrainQueryGateway(kernel: MicroKernel): TrainQueryGateway =
        kernel.capability(FeatureCapabilities.TRAIN_QUERY_GATEWAY)
}
