package com.japt.pocket.v2.widgets

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.prefs.NotificationPolicyMirror
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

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
        val room = intent.getStringExtra("room").orEmpty()
        val sectionLabel = intent.getStringExtra("section_label").orEmpty()
        val explicitTitle = intent.getStringExtra("notification_title")
            ?.takeIf { it.isNotBlank() }
            ?: ClassReminderNotifier.titleFor(courseName)

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        RECEIVER_SCOPE.launch {
            try {
                // 必须先消费有效票据再通知：换号清除后遗留的广播或重复投递不能弹出旧账号课程。
                if (!ClassReminderScheduler(appContext).consumeIfActive(requestCode, generation, courseId, startMs)) {
                    return@launch
                }
                // 尊重用户在「通知与提醒」里关闭上课提醒或开启免打扰时段的选择。
                if (!NotificationPolicyMirror.shouldDeliverClassReminder(appContext, CampusTime.now().toLocalTime())) {
                    return@launch
                }
                ClassReminderNotifier.show(
                    context = appContext,
                    courseId = courseId,
                    courseName = courseName,
                    room = room,
                    sectionLabel = sectionLabel,
                    startMs = startMs,
                    endMs = endMs,
                    title = explicitTitle,
                    notificationId = requestCode,
                )
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_CLASS_REMINDER = "com.japt.pocket.v2.action.CLASS_REMINDER"
        private val RECEIVER_SCOPE = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
