package com.japt.pocket.v2.widgets

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.japt.pocket.v2.data.widget.ClassReminderPlanner
import com.japt.pocket.v2.data.widget.ClassWidgetSession
import com.japt.pocket.v2.data.widget.ScheduleWidgetSnapshot
import com.japt.pocket.v2.data.widget.WidgetReminderTicket
import com.japt.pocket.v2.data.widget.WidgetSessionState
import com.japt.pocket.v2.data.widget.WidgetSnapshotStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** 为未来课程安排“开始前 10 分钟”的系统闹钟；重同步时先撤销旧提醒，换账号/改课不会残留。 */
@Singleton
class ClassReminderScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun reschedule(snapshot: ScheduleWidgetSnapshot) {
        WidgetSessionState.withLock {
            if (snapshot.accountGeneration != WidgetSnapshotStore.from(context).currentGeneration()) {
                return@withLock
            }
            val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return@withLock
            val oldCodes = prefs.getStringSet(KEY_REQUEST_CODES, emptySet()).orEmpty()
            oldCodes.forEach { code ->
                cancelIntent(code.toIntOrNull() ?: return@forEach)?.let(alarmManager::cancel)
            }
            val activeCodes = LinkedHashSet<String>()
            val activeTickets = LinkedHashSet<String>()
            val planned = ClassReminderPlanner.plan(snapshot.sessions, System.currentTimeMillis())
            try {
                for (reminder in planned) {
                    val pendingIntent = reminderPendingIntent(
                        reminder.session,
                        reminder.requestCode,
                        snapshot.accountGeneration,
                    )
                    val scheduled = try {
                        if (canUseExactAlarm(alarmManager)) {
                            alarmManager.setExactAndAllowWhileIdle(
                                AlarmManager.RTC_WAKEUP,
                                reminder.triggerAtMs,
                                pendingIntent,
                            )
                        } else {
                            // 用户在系统里收回精确闹钟权限时仍尽量提醒，绝不为此崩溃或静默丢失。
                            alarmManager.setAndAllowWhileIdle(
                                AlarmManager.RTC_WAKEUP,
                                reminder.triggerAtMs,
                                pendingIntent,
                            )
                        }
                        true
                    } catch (_: SecurityException) {
                        // 权限可能在检查和设置之间被收回；降级为非精确提醒。
                        runCatching {
                            alarmManager.setAndAllowWhileIdle(
                                AlarmManager.RTC_WAKEUP,
                                reminder.triggerAtMs,
                                pendingIntent,
                            )
                            true
                        }.getOrDefault(false)
                    } catch (_: IllegalStateException) {
                        // 系统单 UID 闹钟配额已满，立即中止剩余排程并保留已排入的记录以供下次撤销。
                        break
                    }
                    if (!scheduled) continue
                    activeCodes += reminder.requestCode.toString()
                    activeTickets += WidgetReminderTicket.encode(
                        requestCode = reminder.requestCode,
                        generation = snapshot.accountGeneration,
                        courseId = reminder.session.courseId,
                        startMs = reminder.session.startEpochMs,
                    )
                }
            } finally {
                // 无论中途是否遇到系统闹钟配额限制，都必须落盘已排入的请求码，绝不遗留孤儿闹钟。
                prefs.edit()
                    .putStringSet(KEY_REQUEST_CODES, activeCodes)
                    .putStringSet(KEY_ACTIVE_TICKETS, activeTickets)
                    .commit()
            }
        }
    }

    /**
     * 在通知前原子消费一张当前账号的有效票据：重复广播、已被重排/换号作废的旧广播都返回 false。
     * 不能先通知再清理，否则旧账号在途广播会在换号后仍然弹出。
     */
    internal fun consumeIfActive(requestCode: Int, generation: Long, courseId: Long, startMs: Long): Boolean =
        WidgetSessionState.withLock {
            if (generation != WidgetSnapshotStore.from(context).currentGeneration()) {
                return@withLock false
            }
            val activeTickets = prefs.getStringSet(KEY_ACTIVE_TICKETS, emptySet()).orEmpty()
            val matched = activeTickets.firstOrNull {
                WidgetReminderTicket.matches(it, requestCode, generation, courseId, startMs)
            } ?: return@withLock false
            val remainingTickets = activeTickets.toMutableSet().apply { remove(matched) }
            val remainingCodes = prefs.getStringSet(KEY_REQUEST_CODES, emptySet()).orEmpty().toMutableSet()
                .apply { remove(requestCode.toString()) }
            prefs.edit()
                .putStringSet(KEY_REQUEST_CODES, remainingCodes)
                .putStringSet(KEY_ACTIVE_TICKETS, remainingTickets)
                .commit()
        }

    /** 换号/退出 CAS 时撤销全部旧闹钟与票据；调用方与快照清理共享同一个进程锁。 */
    internal fun clearForAccountChange() {
        WidgetSessionState.withLock {
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            prefs.getStringSet(KEY_REQUEST_CODES, emptySet()).orEmpty().forEach { code ->
                code.toIntOrNull()?.let { requestCode ->
                    cancelIntent(requestCode)?.let { alarmManager?.cancel(it) }
                }
            }
            prefs.edit().clear().commit()
        }
    }

    private fun canUseExactAlarm(alarmManager: AlarmManager): Boolean =
        alarmManager.canScheduleExactAlarms()

    private fun reminderPendingIntent(
        session: ClassWidgetSession,
        requestCode: Int,
        accountGeneration: Long,
    ): PendingIntent {
        val intent = Intent(context, ClassReminderReceiver::class.java).apply {
            action = ClassReminderReceiver.ACTION_CLASS_REMINDER
            putExtra(EXTRA_REQUEST_CODE, requestCode)
            putExtra(EXTRA_COURSE_ID, session.courseId)
            putExtra(EXTRA_COURSE_NAME, session.courseName)
            putExtra(EXTRA_ROOM, session.room)
            putExtra(EXTRA_SECTION_LABEL, session.sectionLabel)
            putExtra(EXTRA_START_MS, session.startEpochMs)
            putExtra(EXTRA_END_MS, session.endEpochMs)
            putExtra(EXTRA_TITLE, ClassReminderNotifier.titleFor(session.courseName))
            putExtra(EXTRA_ACCOUNT_GENERATION, accountGeneration)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun cancelIntent(requestCode: Int): PendingIntent? {
        val intent = Intent(context, ClassReminderReceiver::class.java).apply {
            action = ClassReminderReceiver.ACTION_CLASS_REMINDER
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val LEAD_TIME_MS = ClassReminderPlanner.LEAD_TIME_MS
        private const val PREFS_NAME = "japt_class_reminders"
        private const val KEY_REQUEST_CODES = "scheduled_request_codes"
        private const val KEY_ACTIVE_TICKETS = "active_reminder_tickets_v1"

        private const val EXTRA_REQUEST_CODE = "request_code"
        private const val EXTRA_COURSE_ID = "course_id"
        private const val EXTRA_COURSE_NAME = "course_name"
        private const val EXTRA_ROOM = "room"
        private const val EXTRA_SECTION_LABEL = "section_label"
        private const val EXTRA_START_MS = "start_ms"
        private const val EXTRA_END_MS = "end_ms"
        private const val EXTRA_TITLE = "notification_title"
        private const val EXTRA_ACCOUNT_GENERATION = "account_generation"
    }
}
