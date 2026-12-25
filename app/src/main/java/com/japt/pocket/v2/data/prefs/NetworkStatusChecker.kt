package com.japt.pocket.v2.data.prefs

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** 轻量网络连通与连接类型探测，供首页自动刷新策略（智能 / 仅 Wi-Fi / 仅手动）与离线态判断使用。 */
@Singleton
class NetworkStatusChecker @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun isOnline(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun isWifiConnected(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    fun shouldAllowAutoRefresh(strategy: SyncRefreshStrategy, backgroundSyncEnabled: Boolean): Boolean {
        if (!backgroundSyncEnabled) return false
        return when (strategy) {
            SyncRefreshStrategy.AUTO_SMART -> isOnline()
            SyncRefreshStrategy.WIFI_ONLY_AUTO -> isWifiConnected()
            SyncRefreshStrategy.MANUAL_ONLY -> false
        }
    }
}
