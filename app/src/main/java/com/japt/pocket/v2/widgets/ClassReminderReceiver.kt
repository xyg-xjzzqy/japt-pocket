package com.japt.pocket.v2.widgets

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.prefs.NotificationPolicyMirror

class ClassReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CLASS_REMINDER) return
        val courseName = intent.getStringExtra("course_name")?.takeIf { it.isNotBlank() } ?: return
        val startMs = intent.getLongExtra("start_ms", 0L)
        val endMs = intent.getLongExtra("end_ms", 0L)
        if (startMs <= 0L || endMs <= startMs) return
        val requestCode = intent.getIntExtra("request_code", Int.MIN_VALUE)
            .takeIf { it != Int.MIN_VALUE } ?: return
        val generation = intent.getLongExtra("account_generation", Long.MIN_VALUE)
        val courseId = intent.getLongExtra("course_id", 0L)
        // 必须先消费有效票据再通知：换号清除后遗留的广播或重复投递不能弹出旧账号课程。
        if (!ClassReminderScheduler(context).consumeIfActive(requestCode, generation, courseId, startMs)) {
            return
        }
        // 尊重用户在「通知与提醒」里关闭上课提醒或开启免打扰时段的选择。
        if (!NotificationPolicyMirror.shouldDeliverClassReminder(context, CampusTime.now().toLocalTime())) {
            return
        }
        ClassReminderNotifier.show(
            context = context,
            courseId = courseId,
            courseName = courseName,
            room = intent.getStringExtra("room").orEmpty(),
            sectionLabel = intent.getStringExtra("section_label").orEmpty(),
            startMs = startMs,
            endMs = endMs,
            // 标题与请求码由排程时写死，系统延迟触发后不因时区/文案变化而发成过期提醒。
            title = intent.getStringExtra("notification_title")
                ?.takeIf { it.isNotBlank() }
                ?: ClassReminderNotifier.titleFor(courseName),
            notificationId = requestCode,
        )
    }

    companion object {
        const val ACTION_CLASS_REMINDER = "com.japt.pocket.v2.action.CLASS_REMINDER"
    }
}
