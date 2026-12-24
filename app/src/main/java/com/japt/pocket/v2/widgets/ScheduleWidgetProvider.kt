package com.japt.pocket.v2.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews
import com.japt.pocket.v2.R
import com.japt.pocket.v2.data.widget.WidgetSnapshotStore

/** 桌面课表小组件：展示最近一节真实课程、时间地点与校园蓝渐变。 */
class ScheduleWidgetProvider : AppWidgetProvider() {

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
            val ids = manager.getAppWidgetIds(ComponentName(context, ScheduleWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val views = buildViews(context)
            ids.forEach { id -> manager.updateAppWidget(id, views) }
        }

        internal fun buildViews(context: Context): RemoteViews {
            val snapshot = WidgetSnapshotStore.from(context).readSchedule()
            val content = WidgetContentFactory.schedule(snapshot)
            val views = RemoteViews(context.packageName, R.layout.widget_schedule)
            views.setTextViewText(R.id.widget_schedule_kicker, content.kicker)
            views.setTextViewText(R.id.widget_schedule_course, content.title)
            views.setTextViewText(R.id.widget_schedule_meta, content.meta)
            views.setTextViewText(R.id.widget_schedule_footer, content.footer)
            views.setContentDescription(R.id.widget_schedule_root, "${content.kicker}，${content.title}，${content.meta}")
            views.setOnClickPendingIntent(R.id.widget_schedule_root, openApp(context))
            return views
        }

        internal fun openApp(context: Context): PendingIntent {
            val intent = launchAppIntent(context)
            return PendingIntent.getActivity(
                context,
                WIDGET_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private const val WIDGET_REQUEST_CODE = 0x57C1
    }
}
