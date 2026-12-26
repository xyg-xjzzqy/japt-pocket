package com.japt.pocket.v2.widgets

import android.app.PendingIntent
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
 * iOS 风格桌面课表小组件：
 * - 2×2（小号）：下一节课程 + 时间与教室胶囊
 * - 4×2（中号）：左侧当前/下一节主卡 + 右侧后续两节预告
 * - 4×4（大号）：今日/下个教学日完整 4 节日程卡片
 * 支持点击小组件内刷新按钮即时重算，点击主体直达课表页。
 */
class ScheduleWidgetProvider : AppWidgetProvider() {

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
            val ids = manager.getAppWidgetIds(ComponentName(context, ScheduleWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val views = buildViews(context)
            ids.forEach { id -> manager.updateAppWidget(id, views) }
        }

        internal fun buildViews(context: Context): RemoteViews {
            val snapshot = WidgetSnapshotStore.from(context).readSchedule()
            val rich = WidgetContentFactory.scheduleRich(snapshot)
            val openPi = openApp(context)
            val refreshPi = IosWidgetSupport.refreshBroadcastIntent(
                context,
                ScheduleWidgetProvider::class.java,
                IosWidgetSupport.REQ_REFRESH_SCHEDULE,
            )

            // 2×2 Small
            val small = RemoteViews(context.packageName, R.layout.widget_schedule_small).apply {
                setTextViewText(R.id.widget_schedule_kicker, rich.base.kicker)
                setTextViewText(R.id.widget_schedule_course, rich.base.title)
                setTextViewText(R.id.widget_schedule_meta, rich.shortTime)
                setTextViewText(R.id.widget_schedule_footer, rich.shortRoom)
                setContentDescription(R.id.widget_schedule_root, "${rich.base.kicker}，${rich.base.title}，${rich.base.meta}")
                setOnClickPendingIntent(R.id.widget_schedule_root, openPi)
                setOnClickPendingIntent(R.id.widget_refresh_btn, refreshPi)
            }

            // 4×2 Medium
            val medium = RemoteViews(context.packageName, R.layout.widget_schedule).apply {
                setTextViewText(R.id.widget_schedule_kicker, rich.base.kicker)
                setTextViewText(R.id.widget_schedule_course, rich.base.title)
                setTextViewText(R.id.widget_schedule_meta, rich.base.meta)
                setTextViewText(R.id.widget_schedule_footer, rich.base.footer)
                val next1 = rich.followingLines.getOrNull(0)
                val next2 = rich.followingLines.getOrNull(1)
                setTextViewText(R.id.widget_schedule_next_1, next1 ?: "今日后续无课")
                setTextViewText(R.id.widget_schedule_next_2, next2 ?: "轻点查看完整课表")
                setContentDescription(R.id.widget_schedule_root, "${rich.base.kicker}，${rich.base.title}，${rich.base.meta}")
                setOnClickPendingIntent(R.id.widget_schedule_root, openPi)
                setOnClickPendingIntent(R.id.widget_refresh_btn, refreshPi)
            }

            // 4×4 Large
            val large = RemoteViews(context.packageName, R.layout.widget_schedule_large).apply {
                setTextViewText(R.id.widget_schedule_kicker, rich.agendaKicker)
                setTextViewText(R.id.widget_schedule_course, rich.agendaHeading)
                setTextViewText(R.id.widget_schedule_footer, rich.base.footer)
                val rowIds = listOf(
                    Triple(R.id.widget_agenda_row_1, R.id.widget_agenda_title_1, R.id.widget_agenda_meta_1),
                    Triple(R.id.widget_agenda_row_2, R.id.widget_agenda_title_2, R.id.widget_agenda_meta_2),
                    Triple(R.id.widget_agenda_row_3, R.id.widget_agenda_title_3, R.id.widget_agenda_meta_3),
                    Triple(R.id.widget_agenda_row_4, R.id.widget_agenda_title_4, R.id.widget_agenda_meta_4),
                )
                rowIds.forEachIndexed { idx, (rowId, titleId, metaId) ->
                    val entry = rich.agendaEntries.getOrNull(idx)
                    if (entry != null) {
                        setViewVisibility(rowId, View.VISIBLE)
                        setTextViewText(titleId, entry.title)
                        setTextViewText(metaId, entry.meta)
                    } else if (idx == 0 && rich.agendaEntries.isEmpty()) {
                        setViewVisibility(rowId, View.VISIBLE)
                        setTextViewText(titleId, "近期暂无排课")
                        setTextViewText(metaId, "打开吉通同步最新教务课表")
                    } else {
                        setViewVisibility(rowId, View.GONE)
                    }
                }
                setContentDescription(R.id.widget_schedule_root, "${rich.agendaKicker}，${rich.agendaHeading}")
                setOnClickPendingIntent(R.id.widget_schedule_root, openPi)
                setOnClickPendingIntent(R.id.widget_refresh_btn, refreshPi)
            }

            return IosWidgetSupport.responsive3Sizes(small, medium, large)
        }

        internal fun openApp(context: Context): PendingIntent =
            IosWidgetSupport.openRouteIntent(
                context = context,
                requestCode = IosWidgetSupport.REQ_LAUNCH_SCHEDULE,
                targetRoute = NotificationRoute.SCHEDULE,
            )
    }
}
