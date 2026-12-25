package com.japt.pocket.v2.widgets

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.japt.pocket.v2.core.json.AppJson
import com.japt.pocket.v2.data.notification.ExamReminderPlanner
import com.japt.pocket.v2.data.notification.ExamReminderSyncPort
import com.japt.pocket.v2.data.notification.ExamReminderTarget
import com.japt.pocket.v2.data.notification.PlannedExamReminder
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.builtins.ListSerializer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 考试精确提醒调度器（考前一天 20:00 + 开考前 60 分钟）。
 * 每次重排都会先撤销上一次分配的请求码，避免修改/删除考试后留下过期闹钟。
 */
class ExamReminderScheduler(private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = AppJson.LenientWithDefaults

    fun reschedule(targets: List<ExamReminderTarget>, nowMs: Long = System.currentTimeMillis()) {
        synchronized(SCHEDULER_LOCK) {
            saveTargetsLocked(targets)
            rescheduleLocked(targets, nowMs)
        }
    }

    fun reschedulePersisted(nowMs: Long = System.currentTimeMillis()) {
        synchronized(SCHEDULER_LOCK) {
            val targets = readTargetsLocked()
            rescheduleLocked(targets, nowMs)
        }
    }

    fun cancelAll() {
        synchronized(SCHEDULER_LOCK) {
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            cancelExistingLocked(alarmManager)
            prefs.edit()
                .remove(KEY_REQUEST_CODES)
                .remove(KEY_TARGETS)
                .apply()
        }
    }

    private fun rescheduleLocked(targets: List<ExamReminderTarget>, nowMs: Long) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        cancelExistingLocked(alarmManager)
        val planned = ExamReminderPlanner.plan(targets = targets, nowMs = nowMs)
        if (planned.isEmpty()) {
            prefs.edit().remove(KEY_REQUEST_CODES).apply()
            return
        }
        val canExact = canUseExactAlarm(alarmManager)
        val scheduledCodes = HashSet<String>(planned.size)
        for (item in planned) {
            val pi = pendingIntentFor(item)
            val scheduled = runCatching {
                if (canExact) {
                    alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.triggerAtMs, pi)
                } else {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.triggerAtMs, pi)
                }
                true
            }.getOrElse {
                runCatching {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.triggerAtMs, pi)
                    true
                }.getOrDefault(false)
            }
            if (scheduled) scheduledCodes += item.requestCode.toString()
        }
        prefs.edit().putStringSet(KEY_REQUEST_CODES, scheduledCodes).apply()
    }

    private fun cancelExistingLocked(alarmManager: AlarmManager?) {
        val oldCodes = prefs.getStringSet(KEY_REQUEST_CODES, emptySet()).orEmpty()
        for (raw in oldCodes) {
            val code = raw.toIntOrNull() ?: continue
            val intent = Intent(context, ExamReminderReceiver::class.java).apply {
                action = ExamReminderReceiver.ACTION_EXAM_REMINDER
            }
            val pi = PendingIntent.getBroadcast(
                context,
                code,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            )
            if (pi != null) {
                alarmManager?.cancel(pi)
                pi.cancel()
            }
        }
    }

    private fun pendingIntentFor(item: PlannedExamReminder): PendingIntent {
        val intent = Intent(context, ExamReminderReceiver::class.java).apply {
            action = ExamReminderReceiver.ACTION_EXAM_REMINDER
            putExtra(ExamReminderReceiver.EXTRA_REQUEST_CODE, item.requestCode)
            putExtra(ExamReminderReceiver.EXTRA_TITLE, item.title)
            putExtra(ExamReminderReceiver.EXTRA_BODY, item.body)
            putExtra(ExamReminderReceiver.EXTRA_BYPASS_QUIET, item.bypassQuietHours)
        }
        return PendingIntent.getBroadcast(
            context,
            item.requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun saveTargetsLocked(targets: List<ExamReminderTarget>) {
        val encoded = runCatching {
            json.encodeToString(ListSerializer(ExamReminderTarget.serializer()), targets)
        }.getOrNull() ?: return
        prefs.edit().putString(KEY_TARGETS, encoded).apply()
    }

    private fun readTargetsLocked(): List<ExamReminderTarget> {
        val raw = prefs.getString(KEY_TARGETS, null) ?: return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(ExamReminderTarget.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    private fun canUseExactAlarm(alarmManager: AlarmManager): Boolean =
        Build.VERSION.SDK_INT < 31 || runCatching { alarmManager.canScheduleExactAlarms() }.getOrDefault(false)

    companion object {
        private val SCHEDULER_LOCK = Any()
        private const val PREFS_NAME = "japt_exam_reminders"
        private const val KEY_REQUEST_CODES = "active_request_codes_v1"
        private const val KEY_TARGETS = "exam_targets_v1"
    }
}

@Singleton
class AndroidExamReminderSync @Inject constructor(
    @ApplicationContext private val context: Context,
) : ExamReminderSyncPort {
    override fun reschedule(targets: List<ExamReminderTarget>) {
        ExamReminderScheduler(context).reschedule(targets)
    }
}
