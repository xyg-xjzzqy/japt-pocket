package com.japt.pocket.v2.widgets

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.japt.pocket.v2.data.widget.WidgetSessionState
import com.japt.pocket.v2.data.widget.WidgetSnapshotStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 重启/系统时间变化/应用升级后异步恢复闹钟与全部桌面小组件，通过 goAsync() 避免阻塞主线程触发 ANR。 */
class JaptSystemEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED_ACTIONS) return
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        RECEIVER_SCOPE.launch {
            try {
                ClassReminderNotifier.ensureChannel(appContext)
                // 与换号清理共用同一把锁：不能先读到旧账号快照、再在清理完成后把旧闹钟装回去。
                WidgetSessionState.withLock {
                    val snapshot = WidgetSnapshotStore.from(appContext).readSchedule()
                    ClassReminderScheduler(appContext).reschedule(snapshot)
                    ExamReminderScheduler(appContext).reschedulePersisted()
                    IosWidgetSupport.updateAllWidgets(appContext)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        val RECEIVER_SCOPE = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val HANDLED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
    }
}
