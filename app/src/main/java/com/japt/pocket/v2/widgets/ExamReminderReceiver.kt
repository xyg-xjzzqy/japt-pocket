package com.japt.pocket.v2.widgets

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.japt.pocket.v2.R
import com.japt.pocket.v2.core.navigation.NotificationRoute
import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.notification.CampusNotificationDispatcher
import com.japt.pocket.v2.data.prefs.NotificationCategory
import com.japt.pocket.v2.data.prefs.NotificationPolicyMirror

/** 接收考试精确闹钟广播，按免打扰规则投递通知并支持点击直达「考试与倒计时」页面。 */
class ExamReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_EXAM_REMINDER) return
        val title = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: return
        val body = intent.getStringExtra(EXTRA_BODY)?.takeIf { it.isNotBlank() } ?: return
        val bypassQuiet = intent.getBooleanExtra(EXTRA_BYPASS_QUIET, false)
        val requestCode = intent.getIntExtra(EXTRA_REQUEST_CODE, 90_000)

        if (!NotificationPolicyMirror.shouldDeliverExamReminder(
                context = context,
                now = CampusTime.now().toLocalTime(),
                bypassQuietHours = bypassQuiet,
            )
        ) {
            return
        }

        CampusNotificationDispatcher(context).sendDirectNotification(
            category = NotificationCategory.EXAM,
            title = title,
            body = body,
            targetRoute = NotificationRoute.COUNTDOWN,
            smallIconRes = R.drawable.ic_stat_class,
            notificationId = requestCode,
        )
    }

    companion object {
        const val ACTION_EXAM_REMINDER = "com.japt.pocket.v2.action.EXAM_REMINDER"
        const val EXTRA_REQUEST_CODE = "exam_request_code"
        const val EXTRA_TITLE = "exam_title"
        const val EXTRA_BODY = "exam_body"
        const val EXTRA_BYPASS_QUIET = "exam_bypass_quiet"
    }
}
