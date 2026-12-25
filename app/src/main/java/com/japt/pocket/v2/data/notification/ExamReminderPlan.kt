package com.japt.pocket.v2.data.notification

import com.japt.pocket.v2.core.time.CampusTime
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

enum class ExamReminderStage {
    /** 考前一天晚上 20:00：遵守免打扰时段。 */
    EVE,
    /** 开考前 60 分钟：防误考，无视免打扰时段。 */
    PRE_EXAM,
}

@Serializable
data class ExamReminderTarget(
    val id: String,
    val title: String,
    /** ISO 日期 yyyy-MM-dd */
    val date: String,
    /** 如 "09:00-11:00" 或 "08:30"，留空默认 08:30 */
    val time: String = "",
    val location: String = "",
)

@Serializable
data class PlannedExamReminder(
    val requestCode: Int,
    val examId: String,
    val stage: ExamReminderStage,
    val title: String,
    val body: String,
    val triggerAtMs: Long,
    val bypassQuietHours: Boolean,
)

/**
 * 考试精确提醒规划器（纯 JVM，零 Android 依赖）。
 * 请求码分配在 [90_000, 99_999] 区间，与课前提醒 [20_000, 79_999] 严格隔离。
 */
object ExamReminderPlanner {
    private const val REQUEST_CODE_BASE = 90_000
    private const val REQUEST_CODE_RANGE = 9_000
    private const val PRE_EXAM_LEAD_MINUTES = 60L
    private val EVE_REMINDER_TIME: LocalTime = LocalTime.of(20, 0)
    private val DEFAULT_EXAM_START: LocalTime = LocalTime.of(8, 30)
    private val TIME_REGEX = Regex("""(\d{1,2})\s*[:：]\s*(\d{2})""")

    fun parseStartTime(rawTime: String): LocalTime {
        val m = TIME_REGEX.find(rawTime) ?: return DEFAULT_EXAM_START
        val h = m.groupValues[1].toIntOrNull() ?: return DEFAULT_EXAM_START
        val min = m.groupValues[2].toIntOrNull() ?: return DEFAULT_EXAM_START
        if (h !in 0..23 || min !in 0..59) return DEFAULT_EXAM_START
        return LocalTime.of(h, min)
    }

    fun plan(
        targets: List<ExamReminderTarget>,
        nowMs: Long,
        zone: ZoneId = CampusTime.ZONE,
        horizonDays: Long = 30L,
    ): List<PlannedExamReminder> {
        val maxTriggerMs = nowMs + horizonDays * 24L * 60L * 60L * 1000L
        val raw = ArrayList<PlannedExamReminder>()

        for (target in targets) {
            val examDate = runCatching { LocalDate.parse(target.date.trim()) }.getOrNull() ?: continue
            val cleanTitle = target.title.trim().ifBlank { "考试" }
            val startTime = parseStartTime(target.time)
            val timeLabel = target.time.trim().ifBlank { "%02d:%02d".format(startTime.hour, startTime.minute) }
            val locationLabel = target.location.trim().ifBlank { "考场待定" }

            // 1. 考前一天晚上 20:00
            val eveTriggerMs = examDate.minusDays(1)
                .atTime(EVE_REMINDER_TIME)
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
            if (eveTriggerMs in (nowMs + 1L)..maxTriggerMs) {
                raw += PlannedExamReminder(
                    requestCode = 0,
                    examId = target.id,
                    stage = ExamReminderStage.EVE,
                    title = "明日考试 · $cleanTitle",
                    body = "明天 $timeLabel · $locationLabel，记得提前备好学生证/准考证与文具",
                    triggerAtMs = eveTriggerMs,
                    bypassQuietHours = false,
                )
            }

            // 2. 考试当天开考前 60 分钟（无视免打扰，防止早八考试漏提醒）
            val preExamTriggerMs = examDate
                .atTime(startTime)
                .atZone(zone)
                .minusMinutes(PRE_EXAM_LEAD_MINUTES)
                .toInstant()
                .toEpochMilli()
            if (preExamTriggerMs in (nowMs + 1L)..maxTriggerMs) {
                raw += PlannedExamReminder(
                    requestCode = 0,
                    examId = target.id,
                    stage = ExamReminderStage.PRE_EXAM,
                    title = "1 小时后开考 · $cleanTitle",
                    body = "$timeLabel · $locationLabel，请提前出发入场",
                    triggerAtMs = preExamTriggerMs,
                    bypassQuietHours = true,
                )
            }
        }

        return raw
            .sortedWith(
                compareBy<PlannedExamReminder> { it.triggerAtMs }
                    .thenBy { it.examId }
                    .thenBy { it.stage.ordinal },
            )
            .take(REQUEST_CODE_RANGE)
            .mapIndexed { idx, item -> item.copy(requestCode = REQUEST_CODE_BASE + idx) }
    }
}

/**
 * 倒计时仓库到 AlarmManager 考试闹钟的解耦端口，由 widgets 层实现并在 di 层装配。
 */
interface ExamReminderSyncPort {
    fun reschedule(targets: List<ExamReminderTarget>)

    companion object {
        val NoOp: ExamReminderSyncPort = object : ExamReminderSyncPort {
            override fun reschedule(targets: List<ExamReminderTarget>) = Unit
        }
    }
}
