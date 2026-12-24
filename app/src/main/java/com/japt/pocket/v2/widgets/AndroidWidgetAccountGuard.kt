package com.japt.pocket.v2.widgets

import android.content.Context
import com.japt.pocket.v2.data.widget.WidgetAccountGuard
import com.japt.pocket.v2.data.widget.WidgetSessionState
import com.japt.pocket.v2.data.widget.WidgetSnapshotStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** 账号边界在本机桌面侧的原子清理：推进代次、删快照、撤闹钟，再让已存在的小组件重绘为空态。 */
@Singleton
class AndroidWidgetAccountGuard @Inject constructor(
    @ApplicationContext private val context: Context,
    private val snapshotStore: WidgetSnapshotStore,
) : WidgetAccountGuard {
    override fun clearForAccountChange() {
        WidgetSessionState.withLock {
            snapshotStore.clearForAccountChangeLocked()
            ClassReminderScheduler(context).clearForAccountChange()
            ScheduleWidgetProvider.updateAll(context)
            ParcelWidgetProvider.updateAll(context)
        }
    }
}
