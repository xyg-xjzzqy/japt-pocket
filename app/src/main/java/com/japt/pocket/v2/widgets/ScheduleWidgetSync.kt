package com.japt.pocket.v2.widgets

import android.content.Context
import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.schedule.ScheduleRepository
import com.japt.pocket.v2.data.widget.ScheduleSnapshotBuilder
import com.japt.pocket.v2.data.widget.ScheduleWidgetSnapshot
import com.japt.pocket.v2.data.widget.WidgetSnapshotStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.ZonedDateTime
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 把课表数据库的真实排课同步到桌面小组件与课前提醒调度。
 * 监听 active 学期、作息时间表和当前课程；DB 变化自动更新，App 重启也会重建 Alarm。
 *
 * 属于 widgets 平台适配层，而不是课表页面：它只消费 data 仓库，不反向依赖任何 feature。
 */
@Singleton
class ScheduleWidgetSync @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scheduleRepository: ScheduleRepository,
    private val snapshotStore: WidgetSnapshotStore,
    private val reminderScheduler: ClassReminderScheduler,
) {
    fun start(scope: CoroutineScope) {
        scope.launch {
            combine(
                scheduleRepository.activeSemester,
                scheduleRepository.activeCourses,
                scheduleRepository.timeTables,
            ) { semester, courses, tables -> Triple(semester, courses, tables) }
                .collect { (semester, courses, tables) ->
                    val generation = snapshotStore.currentGeneration()
                    val snapshot = withContext(Dispatchers.Default) {
                        if (semester == null) {
                            ScheduleWidgetSnapshot(updatedAtMs = System.currentTimeMillis())
                        } else {
                            ScheduleSnapshotBuilder.build(
                                semester = semester,
                                courses = courses,
                                timeTables = tables,
                                now = ZonedDateTime.now(CampusTime.ZONE),
                                horizonDays = HORIZON_DAYS,
                            )
                        }
                    }.copy(accountGeneration = generation)
                    // 构建期间可能已经换号：save 在同锁内再次核对代次，旧协程的结果直接丢弃。
                    if (snapshotStore.saveScheduleIfCurrent(snapshot, generation)) {
                        reminderScheduler.reschedule(snapshot)
                    }
                    ScheduleWidgetProvider.updateAll(context)
                    CampusOverviewWidgetProvider.updateAll(context)
                }
        }
    }

    companion object {
        const val HORIZON_DAYS = 90
    }
}
