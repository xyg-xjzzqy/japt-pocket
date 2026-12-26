package com.japt.pocket.v2.widgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.japt.pocket.v2.R
import com.japt.pocket.v2.core.navigation.NotificationRoute
import com.japt.pocket.v2.data.widget.WidgetSnapshotStore

/**
 * iOS 风格校园概览桌面小组件：
 * - 4×2（中号）：三栏 Bento 卡片（校园卡余额 + 宿舍电量 + 下一节课），每格独立直达对应页面
 * - 4×4（大号）：余额 + 电量 + 下一节课 + 近期考试倒计时全览
 */
class CampusOverviewWidgetProvider : AppWidgetProvider() {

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
            val ids = manager.getAppWidgetIds(ComponentName(context, CampusOverviewWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val views = buildViews(context)
            ids.forEach { id -> manager.updateAppWidget(id, views) }
        }

        internal fun buildViews(context: Context): RemoteViews {
            val store = WidgetSnapshotStore.from(context)
            val content = WidgetContentFactory.campusOverview(
                overview = store.readCampusOverview(),
                schedule = store.readSchedule(),
                countdowns = store.readCountdowns(),
            )
            val elecColor = context.getColor(
                if (content.electricityLow) R.color.widget_ios_danger else R.color.widget_ios_accent,
            )
            val homePi = IosWidgetSupport.openRouteIntent(context, IosWidgetSupport.REQ_LAUNCH_CAMPUS, NotificationRoute.HOME)
            val cardPi = IosWidgetSupport.openRouteIntent(context, IosWidgetSupport.REQ_LAUNCH_CARD, NotificationRoute.CAMPUS_CARD)
            val elecPi = IosWidgetSupport.openRouteIntent(context, IosWidgetSupport.REQ_LAUNCH_ELECTRICITY, NotificationRoute.ELECTRICITY)
            val schedPi = IosWidgetSupport.openRouteIntent(context, IosWidgetSupport.REQ_LAUNCH_SCHEDULE, NotificationRoute.SCHEDULE)
            val examPi = IosWidgetSupport.openRouteIntent(context, IosWidgetSupport.REQ_LAUNCH_COUNTDOWN, NotificationRoute.COUNTDOWN)
            val refreshPi = IosWidgetSupport.refreshBroadcastIntent(
                context,
                CampusOverviewWidgetProvider::class.java,
                IosWidgetSupport.REQ_REFRESH_CAMPUS,
            )

            // 4×2 Medium
            val medium = RemoteViews(context.packageName, R.layout.widget_campus_medium).apply {
                setTextViewText(R.id.widget_campus_updated, content.updatedText)
                setTextViewText(R.id.widget_campus_balance, content.balanceText)
                setTextViewText(R.id.widget_campus_elec, content.electricityText)
                setTextColor(R.id.widget_campus_elec, elecColor)
                setTextViewText(R.id.widget_campus_next_label, content.nextLabel)
                setTextViewText(R.id.widget_campus_next_value, content.nextTitle)
                setTextViewText(R.id.widget_campus_next_sub, content.nextSub)
                setOnClickPendingIntent(R.id.widget_campus_root, homePi)
                setOnClickPendingIntent(R.id.widget_campus_card_tile, cardPi)
                setOnClickPendingIntent(R.id.widget_campus_elec_tile, elecPi)
                setOnClickPendingIntent(R.id.widget_campus_next_tile, schedPi)
                setOnClickPendingIntent(R.id.widget_refresh_btn, refreshPi)
            }

            // 4×4 Large
            val large = RemoteViews(context.packageName, R.layout.widget_campus_large).apply {
                setTextViewText(R.id.widget_campus_updated, content.updatedText)
                setTextViewText(R.id.widget_campus_balance, content.balanceText)
                setTextViewText(R.id.widget_campus_elec, content.electricityText)
                setTextColor(R.id.widget_campus_elec, elecColor)
                setTextViewText(R.id.widget_campus_room, content.roomText)
                setTextViewText(R.id.widget_campus_next_label, content.nextLabel)
                setTextViewText(R.id.widget_campus_next_value, content.nextTitle)
                setTextViewText(R.id.widget_campus_next_sub, content.nextSub)
                setTextViewText(R.id.widget_campus_exam_title, content.examTitle)
                setTextViewText(R.id.widget_campus_exam_badge, content.examBadge)
                setOnClickPendingIntent(R.id.widget_campus_root, homePi)
                setOnClickPendingIntent(R.id.widget_campus_card_tile, cardPi)
                setOnClickPendingIntent(R.id.widget_campus_elec_tile, elecPi)
                setOnClickPendingIntent(R.id.widget_campus_next_tile, schedPi)
                setOnClickPendingIntent(R.id.widget_campus_exam_tile, examPi)
                setOnClickPendingIntent(R.id.widget_refresh_btn, refreshPi)
            }

            return IosWidgetSupport.responsiveMediumLarge(medium, large)
        }
    }
}
