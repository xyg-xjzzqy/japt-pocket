package com.japt.pocket.v2.data.charging

import com.japt.pocket.v2.domain.charging.GeoPoint

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * WGS-84 ↔ GCJ-02 坐标转换。
 *
 * 闪开接口按高德 GCJ-02 坐标返回/查询电站；定位和系统地图导航使用 WGS-84。
 * 这里采用公开的通用近似算法，仅用于把站点摆到正确的大致位置与导航，不用于测绘。
 */
object ChinaCoordinates {

    private const val PI = Math.PI
    private const val AXIS = 6_378_245.0
    private const val EE = 0.00669342162296594323

    fun wgs84ToGcj02(point: GeoPoint): GeoPoint {
        if (isOutsideChina(point)) return point
        val delta = delta(point.latitude, point.longitude)
        return GeoPoint(
            latitude = point.latitude + delta.latitude,
            longitude = point.longitude + delta.longitude,
        )
    }

    fun gcj02ToWgs84(point: GeoPoint): GeoPoint {
        if (isOutsideChina(point)) return point
        val delta = delta(point.latitude, point.longitude)
        return GeoPoint(
            latitude = point.latitude - delta.latitude,
            longitude = point.longitude - delta.longitude,
        )
    }

    private fun isOutsideChina(point: GeoPoint): Boolean =
        point.longitude < 72.004 || point.longitude > 137.8347 ||
            point.latitude < 0.8293 || point.latitude > 55.8271

    private fun delta(latitude: Double, longitude: Double): GeoPoint {
        val dLat = transformLatitude(longitude - 105.0, latitude - 35.0)
        val dLng = transformLongitude(longitude - 105.0, latitude - 35.0)
        val radLat = latitude / 180.0 * PI
        var magic = sin(radLat)
        magic = 1 - EE * magic * magic
        val sqrtMagic = sqrt(magic)
        val mgLat = dLat * 180.0 / (AXIS * (1 - EE) / (magic * sqrtMagic) * PI)
        val mgLng = dLng * 180.0 / (AXIS / sqrtMagic * cos(radLat) * PI)
        return GeoPoint(mgLat, mgLng)
    }

    private fun transformLatitude(x: Double, y: Double): Double {
        var result = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y +
            0.2 * sqrt(abs(x))
        result += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        result += (20.0 * sin(y * PI) + 40.0 * sin(y / 3.0 * PI)) * 2.0 / 3.0
        result += (160.0 * sin(y / 12.0 * PI) + 320.0 * sin(y * PI / 30.0)) * 2.0 / 3.0
        return result
    }

    private fun transformLongitude(x: Double, y: Double): Double {
        var result = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y +
            0.1 * sqrt(abs(x))
        result += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        result += (20.0 * sin(x * PI) + 40.0 * sin(x / 3.0 * PI)) * 2.0 / 3.0
        result += (150.0 * sin(x / 12.0 * PI) + 300.0 * sin(x / 30.0 * PI)) * 2.0 / 3.0
        return result
    }
}
