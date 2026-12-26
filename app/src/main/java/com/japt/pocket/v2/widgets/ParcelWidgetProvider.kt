package com.japt.pocket.v2.widgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.japt.pocket.v2.R
import com.japt.pocket.v2.core.navigation.NotificationRoute
import com.japt.pocket.v2.data.widget.WidgetSnapshotStore

/**
 * iOS 风格桌面取件小组件：
 * - 2×2（小号）：待取总数 + 苹果蓝取件码高亮胶囊
 * - 4×2（中号）：待取总数 + 最多 2 条包裹站点与取件码速览
 * 严格沿用 6 小时隐私过期隐藏策略，点击直达取快递页，支持原地刷新。
 */
class ParcelWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == IosWidgetSupport.ACTION_WIDGET_REFRESH) {
            updateAll(context)
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val views = buildViews(context)
        appWidgetIds.forEach { id -> appWidgetManager.updateAppWidget(id, views) }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle,
    ) {
        appWidgetManager.updateAppWidget(appWidgetId, buildViews(context))
    }

    companion object {
        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, ParcelWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val views = buildViews(context)
            ids.forEach { id -> manager.updateAppWidget(id, views) }
        }

        internal fun buildViews(context: Context): RemoteViews {
            val snapshot = WidgetSnapshotStore.from(context).readParcels()
            val rich = WidgetContentFactory.parcelRich(snapshot)
            val openPi = IosWidgetSupport.openRouteIntent(
                context = context,
                requestCode = IosWidgetSupport.REQ_LAUNCH_PARCEL,
                targetRoute = NotificationRoute.PARCEL,
            )
            val refreshPi = IosWidgetSupport.refreshBroadcastIntent(
                context,
                ParcelWidgetProvider::class.java,
                IosWidgetSupport.REQ_REFRESH_PARCEL,
            )

            // 2×2 Small
            val small = RemoteViews(context.packageName, R.layout.widget_parcel_small).apply {
                setTextViewText(R.id.widget_parcel_title, rich.base.title)
                setTextViewText(R.id.widget_parcel_code, rich.primaryCode)
                setTextViewText(R.id.widget_parcel_meta, rich.primaryStation)
                setContentDescription(R.id.widget_parcel_root, "${rich.base.title}，${rich.base.meta}")
                setOnClickPendingIntent(R.id.widget_parcel_root, openPi)
                setOnClickPendingIntent(R.id.widget_refresh_btn, refreshPi)
            }

            // 4×2 Medium
            val medium = RemoteViews(context.packageName, R.layout.widget_parcel).apply {
                setTextViewText(R.id.widget_parcel_title, rich.base.title)
                setTextViewText(R.id.widget_parcel_footer, rich.base.footer)
                val first = rich.rows.getOrNull(0)
                val second = rich.rows.getOrNull(1)
                if (first != null) {
                    setTextViewText(R.id.widget_parcel_meta, first.stationLine)
                    setTextViewText(R.id.widget_parcel_code_1, first.badge)
                    setViewVisibility(R.id.widget_parcel_code_1, View.VISIBLE)
                } else {
                    setTextViewText(R.id.widget_parcel_meta, rich.base.meta)
                    setViewVisibility(R.id.widget_parcel_code_1, View.GONE)
                }
                if (second != null) {
                    setViewVisibility(R.id.widget_parcel_row_2, View.VISIBLE)
                    setTextViewText(R.id.widget_parcel_meta_2, second.stationLine)
                    setTextViewText(R.id.widget_parcel_code_2, second.badge)
                } else {
                    setViewVisibility(R.id.widget_parcel_row_2, View.GONE)
                }
                setContentDescription(R.id.widget_parcel_root, "${rich.base.title}，${rich.base.meta}")
                setOnClickPendingIntent(R.id.widget_parcel_root, openPi)
                setOnClickPendingIntent(R.id.widget_refresh_btn, refreshPi)
            }

            return IosWidgetSupport.responsiveSmallMedium(small, medium)
        }
    }
}
