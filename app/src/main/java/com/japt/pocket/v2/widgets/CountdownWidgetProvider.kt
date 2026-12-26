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
 * iOS 风格考试与重要 DDL 倒计时桌面小组件：
 * - 2×2（小号）：醒目剩余天数 + 科目名称与日期
 * - 4×2（中号）：左侧主倒计时卡 + 右侧 2 项后续考试/DDL
 */
class CountdownWidgetProvider : AppWidgetProvider() {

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
            val ids = manager.getAppWidgetIds(ComponentName(context, CountdownWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val views = buildViews(context)
            ids.forEach { id -> manager.updateAppWidget(id, views) }
        }

        internal fun buildViews(context: Context): RemoteViews {
            val snapshot = WidgetSnapshotStore.from(context).readCountdowns()
            val content = WidgetContentFactory.countdown(snapshot)
            val daysColor = context.getColor(
                if (content.urgent) R.color.widget_ios_danger else R.color.widget_ios_accent,
            )
            val openPi = IosWidgetSupport.openRouteIntent(
                context = context,
                requestCode = IosWidgetSupport.REQ_LAUNCH_COUNTDOWN,
                targetRoute = NotificationRoute.COUNTDOWN,
            )
            val refreshPi = IosWidgetSupport.refreshBroadcastIntent(
                context,
                CountdownWidgetProvider::class.java,
                IosWidgetSupport.REQ_REFRESH_COUNTDOWN,
            )

            // 2×2 Small
            val small = RemoteViews(context.packageName, R.layout.widget_countdown_small).apply {
                setTextViewText(R.id.widget_countdown_kicker, content.kicker)
                setTextViewText(R.id.widget_countdown_days, content.primaryDays)
                setTextColor(R.id.widget_countdown_days, daysColor)
                setTextViewText(R.id.widget_countdown_title, content.primaryTitle)
                setTextViewText(R.id.widget_countdown_meta, content.primaryMeta)
                setContentDescription(R.id.widget_countdown_root, "${content.kicker}，${content.primaryTitle}，${content.primaryDays}")
                setOnClickPendingIntent(R.id.widget_countdown_root, openPi)
                setOnClickPendingIntent(R.id.widget_refresh_btn, refreshPi)
            }

            // 4×2 Medium
            val medium = RemoteViews(context.packageName, R.layout.widget_countdown_medium).apply {
                setTextViewText(R.id.widget_countdown_kicker, content.kicker)
                setTextViewText(R.id.widget_countdown_total, content.totalBadge)
                setTextViewText(R.id.widget_countdown_days, content.primaryDays)
                setTextColor(R.id.widget_countdown_days, daysColor)
                setTextViewText(R.id.widget_countdown_title, content.primaryTitle)
                setTextViewText(R.id.widget_countdown_meta, content.primaryMeta)

                val r1 = content.upcomingRows.getOrNull(0)
                val r2 = content.upcomingRows.getOrNull(1)
                if (r1 != null) {
                    setViewVisibility(R.id.widget_countdown_sub_1, View.VISIBLE)
                    setTextViewText(R.id.widget_countdown_sub_title_1, r1.title)
                    setTextViewText(R.id.widget_countdown_sub_days_1, r1.daysBadge)
                } else {
                    setViewVisibility(R.id.widget_countdown_sub_1, View.VISIBLE)
                    setTextViewText(R.id.widget_countdown_sub_title_1, "暂无更多近期日程")
                    setTextViewText(R.id.widget_countdown_sub_days_1, "")
                }
                if (r2 != null) {
                    setViewVisibility(R.id.widget_countdown_sub_2, View.VISIBLE)
                    setTextViewText(R.id.widget_countdown_sub_title_2, r2.title)
                    setTextViewText(R.id.widget_countdown_sub_days_2, r2.daysBadge)
                } else {
                    setViewVisibility(R.id.widget_countdown_sub_2, View.GONE)
                }
                setContentDescription(R.id.widget_countdown_root, "${content.kicker}，${content.primaryTitle}，${content.primaryDays}")
                setOnClickPendingIntent(R.id.widget_countdown_root, openPi)
                setOnClickPendingIntent(R.id.widget_refresh_btn, refreshPi)
            }

            return IosWidgetSupport.responsiveSmallMedium(small, medium)
        }
    }
}
