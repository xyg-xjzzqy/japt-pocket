package com.japt.pocket.v2.widgets

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.japt.pocket.v2.data.widget.WidgetSessionState
import com.japt.pocket.v2.data.widget.WidgetSnapshotStore

/** 重启/系统时间变化/应用升级后恢复闹钟与小组件；Android 清空 AlarmManager 后仍能继续提醒。 */
class JaptSystemEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // 只响应清单里声明的系统事件；不要因空 action 或伪造 action 做无意义的重调度。
        if (intent.action !in HANDLED_ACTIONS) return
        ClassReminderNotifier.ensureChannel(context)
        // 与换号清理共用同一把锁：不能先读到旧账号快照、再在清理完成后把旧闹钟装回去。
        WidgetSessionState.withLock {
            val snapshot = WidgetSnapshotStore.from(context).readSchedule()
            ClassReminderScheduler(context).reschedule(snapshot)
            ExamReminderScheduler(context).reschedulePersisted()
            ScheduleWidgetProvider.updateAll(context)
            ParcelWidgetProvider.updateAll(context)
        }
    }

    private companion object {
        val HANDLED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
    }
}
