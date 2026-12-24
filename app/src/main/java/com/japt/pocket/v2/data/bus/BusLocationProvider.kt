package com.japt.pocket.v2.data.bus

import com.japt.pocket.v2.domain.charging.ChargingLocationSource
import com.japt.pocket.v2.domain.traffic.BusCoordinates
import com.japt.pocket.v2.domain.traffic.BusLocationSource
import javax.inject.Inject
import javax.inject.Singleton

/** 复用充电功能已经验证过的单次定位能力，领域端口保持独立。 */
@Singleton
class BusLocationProvider @Inject constructor(
    private val locationSource: ChargingLocationSource,
) : BusLocationSource {
    override fun hasPermission(): Boolean = locationSource.hasPermission()

    override suspend fun currentLocation(): BusCoordinates? = locationSource.currentLocation()?.let {
        BusCoordinates(it.latitude, it.longitude)
    }
}
