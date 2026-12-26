package com.japt.pocket.v2.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.util.SizeF
import android.widget.RemoteViews

/**
 * 桌面小组件底层统一协调器（iOS WidgetKit 响应尺寸 + 独立 PendingIntent 分区 + 一键原地刷新）：
 * - 小组件请求码独占 [10_000, 10_999]，与课前提醒 [20_000, 29_999]、通知 [70_000+] 彻底零碰撞；
 * - 使用 Android 12+ 原生 `RemoteViews(Map<SizeF, RemoteViews>)`，桌面拖拽缩放即时无闪烁切换布局。
 */
internal object IosWidgetSupport {
    const val ACTION_WIDGET_REFRESH = "com.japt.pocket.v2.action.WIDGET_REFRESH"

    const val REQ_LAUNCH_SCHEDULE = 10_001
    const val REQ_LAUNCH_PARCEL = 10_002
    const val REQ_LAUNCH_CAMPUS = 10_003
    const val REQ_LAUNCH_CARD = 10_004
    const val REQ_LAUNCH_ELECTRICITY = 10_005
    const val REQ_LAUNCH_COUNTDOWN = 10_006

    const val REQ_REFRESH_SCHEDULE = 10_101
    const val REQ_REFRESH_PARCEL = 10_102
    const val REQ_REFRESH_CAMPUS = 10_103
    const val REQ_REFRESH_COUNTDOWN = 10_104

    fun openRouteIntent(
        context: Context,
        requestCode: Int,
        targetRoute: String? = null,
    ): PendingIntent {
        val intent = launchAppIntent(context, targetRoute = targetRoute)
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun refreshBroadcastIntent(
        context: Context,
        providerClass: Class<out AppWidgetProvider>,
        requestCode: Int,
    ): PendingIntent {
        val intent = Intent(context, providerClass).apply {
            action = ACTION_WIDGET_REFRESH
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** 2×2 / 4×2 / 4×4 三档精确尺寸映射。 */
    fun responsive3Sizes(
        small: RemoteViews,
        medium: RemoteViews,
        large: RemoteViews,
    ): RemoteViews = RemoteViews(
        mapOf(
            SizeF(110f, 110f) to small,
            SizeF(230f, 110f) to medium,
            SizeF(230f, 230f) to large,
        ),
    )

    /** 2×2 / 4×2 两档精确尺寸映射。 */
    fun responsiveSmallMedium(
        small: RemoteViews,
        medium: RemoteViews,
    ): RemoteViews = RemoteViews(
        mapOf(
            SizeF(110f, 110f) to small,
            SizeF(230f, 110f) to medium,
        ),
    )

    /** 4×2 / 4×4 两档精确尺寸映射。 */
    fun responsiveMediumLarge(
        medium: RemoteViews,
        large: RemoteViews,
    ): RemoteViews = RemoteViews(
        mapOf(
            SizeF(230f, 110f) to medium,
            SizeF(230f, 230f) to large,
        ),
    )

    fun updateAllWidgets(context: Context) {
        ScheduleWidgetProvider.updateAll(context)
        ParcelWidgetProvider.updateAll(context)
        CampusOverviewWidgetProvider.updateAll(context)
        CountdownWidgetProvider.updateAll(context)
    }
}
