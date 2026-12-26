package com.japt.pocket.v2.data.widget

import kotlinx.serialization.Serializable

/** 一条已计算好触发时间的课前提醒；requestCode 在本次计划内全局唯一。 */
@Serializable
data class PlannedClassReminder(
    val requestCode: Int,
    val session: ClassWidgetSession,
    val triggerAtMs: Long,
)

/**
 * 纯业务规划：不接触 AlarmManager，便于验证时间过滤与请求码唯一性。
 *
 * 曾经用“开始分钟 * 31 + courseId”生成 PendingIntent 请求码，不同课程/时间可能碰撞，
 * 后设置的闹钟会覆盖前一条。这里改为按确定的课程顺序分配保留区段内的唯一序号；
 * 重排前总会先撤销上一批请求码，因此同一条提醒在多次同步中不会留下重复闹钟。
 */
object ClassReminderPlanner {
    const val LEAD_TIME_MS = 10 * 60 * 1000L
    /** 课前提醒专用请求码区间 [20_000, 29_999]；并限制单次最多排 120 条滚动闹钟，远离 Android 500 闹钟配额上限。 */
    private const val REQUEST_CODE_BASE = 20_000
    const val MAX_CONCURRENT_ALARMS = 120

    fun plan(
        sessions: List<ClassWidgetSession>,
        nowMs: Long,
        leadTimeMs: Long = LEAD_TIME_MS,
    ): List<PlannedClassReminder> {
        val sorted = sessions
            .asSequence()
            .filter { it.startEpochMs > nowMs && it.endEpochMs > it.startEpochMs }
            .map { it to (it.startEpochMs - leadTimeMs) }
            .filter { (_, triggerAtMs) -> triggerAtMs > nowMs }
            .sortedWith(
                compareBy<Pair<ClassWidgetSession, Long>> { it.first.startEpochMs }
                    .thenBy { it.first.courseId }
                    .thenBy { it.first.endEpochMs }
                    .thenBy { it.first.courseName }
                    .thenBy { it.first.room }
                    .thenBy { it.first.sectionLabel },
            )
            .take(MAX_CONCURRENT_ALARMS)
            .toList()
        return sorted.mapIndexed { index, (session, triggerAtMs) ->
            PlannedClassReminder(
                requestCode = REQUEST_CODE_BASE + index,
                session = session,
                triggerAtMs = triggerAtMs,
            )
        }
    }
}
