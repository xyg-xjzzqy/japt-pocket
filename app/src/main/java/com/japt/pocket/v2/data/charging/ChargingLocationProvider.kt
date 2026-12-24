package com.japt.pocket.v2.data.charging

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import com.japt.pocket.v2.domain.charging.ChargingLocationSource
import com.japt.pocket.v2.domain.charging.GeoPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * 闪开充电页的单次定位辅助。
 *
 * 仅在用户主动点击“定位我的位置”且系统已授予粗略/精确位置权限后调用；不申请后台定位，
 * 不把坐标写入磁盘，也不上传到除闪开公开附近电站查询外的任何服务。
 */
@Singleton
class ChargingLocationProvider @Inject constructor(
    @ApplicationContext private val context: Context,
) : ChargingLocationSource {

    override fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    override suspend fun currentLocation(): GeoPoint? {
        if (!hasPermission()) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        val lastKnown = runCatching {
            listOf(
                LocationManager.NETWORK_PROVIDER,
                LocationManager.GPS_PROVIDER,
                LocationManager.PASSIVE_PROVIDER,
            ).mapNotNull { provider ->
                try {
                    manager.getLastKnownLocation(provider)
                } catch (_: SecurityException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
            }.filter { System.currentTimeMillis() - it.time <= FRESH_LOCATION_MS }
                .maxByOrNull { it.time }
        }.getOrNull()
        if (lastKnown != null) return lastKnown.toGeoPoint()

        for (provider in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)) {
            val enabled = runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)
            if (!enabled) continue
            val fresh = withTimeoutOrNull(PROVIDER_TIMEOUT_MS) {
                suspendCancellableCoroutine<GeoPoint?> { continuation ->
                    val cancellationSignal = CancellationSignal()
                    continuation.invokeOnCancellation { cancellationSignal.cancel() }
                    try {
                        manager.getCurrentLocation(
                            provider,
                            cancellationSignal,
                            context.mainExecutor,
                        ) { location ->
                            if (continuation.isActive) {
                                continuation.resume(location?.toGeoPoint())
                            }
                        }
                    } catch (_: SecurityException) {
                        if (continuation.isActive) continuation.resume(null)
                    } catch (_: IllegalArgumentException) {
                        if (continuation.isActive) continuation.resume(null)
                    }
                }
            }
            if (fresh != null) return fresh
        }
        return runCatching {
            listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
                .mapNotNull { provider ->
                    try {
                        manager.getLastKnownLocation(provider)
                    } catch (_: SecurityException) {
                        null
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                }.maxByOrNull { it.time }
        }.getOrNull()?.toGeoPoint()
    }

    private fun Location.toGeoPoint(): GeoPoint = GeoPoint(latitude, longitude)

    private companion object {
        const val FRESH_LOCATION_MS = 2 * 60_000L
        const val PROVIDER_TIMEOUT_MS = 5_500L
    }
}
