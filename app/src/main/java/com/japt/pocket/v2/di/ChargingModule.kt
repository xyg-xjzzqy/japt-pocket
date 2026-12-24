package com.japt.pocket.v2.di

import com.japt.pocket.v2.data.charging.ChargingLocationProvider
import com.japt.pocket.v2.domain.charging.ChargingLocationSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * 闪开充电：定位属于平台能力，由装配根适配。
 * 充电网关由 ChargingPlugin 发布，装配根只从内核取出领域契约。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class ChargingModule {
    @Binds
    @Singleton
    abstract fun bindChargingLocationSource(
        implementation: ChargingLocationProvider,
    ): ChargingLocationSource
}
