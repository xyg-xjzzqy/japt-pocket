package com.japt.pocket.v2.di

import com.japt.pocket.v2.data.bus.BusLocationProvider
import com.japt.pocket.v2.domain.traffic.BusLocationSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class BusModule {
    @Binds
    @Singleton
    abstract fun bindBusLocationSource(implementation: BusLocationProvider): BusLocationSource
}
