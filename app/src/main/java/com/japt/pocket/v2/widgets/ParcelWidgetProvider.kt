package com.japt.pocket.v2.widgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews
import com.japt.pocket.v2.R
import com.japt.pocket.v2.data.widget.WidgetSnapshotStore

/** 桌面取件小组件：只展示脱敏的待取/运输中数量、驿站和取件码，不展示账号信息。 */
class ParcelWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { id -> appWidgetManager.updateAppWidget(id, buildViews(context)) }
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
            val content = WidgetContentFactory.parcel(snapshot)
            val views = RemoteViews(context.packageName, R.layout.widget_parcel)
            views.setTextViewText(R.id.widget_parcel_title, content.title)
            views.setTextViewText(R.id.widget_parcel_meta, content.meta)
            views.setTextViewText(R.id.widget_parcel_footer, content.footer)
            views.setContentDescription(R.id.widget_parcel_root, "${content.title}，${content.meta}")
            views.setOnClickPendingIntent(R.id.widget_parcel_root, ScheduleWidgetProvider.openApp(context))
            return views
        }
    }
}
