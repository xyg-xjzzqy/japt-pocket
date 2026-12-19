package com.japt.pocket.v2.domain.schedule

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit

object ScheduleDefaults {
    private const val LABEL_AFTERNOON_4TH = "学校称「第7+节」"
    private const val LABEL_EVENING_1 = "学校称「第8节」"
    private const val LABEL_EVENING_2 = "学校称「第9节」"

    val DEFAULT_SLOTS: List<TimeSlot> = listOf(
        TimeSlot(1, "08:15", "09:00"),
        TimeSlot(2, "09:10", "09:55"),
        TimeSlot(3, "10:20", "11:05"),
        TimeSlot(4, "11:15", "12:00"),
        TimeSlot(5, "14:00", "14:45"),
        TimeSlot(6, "14:55", "15:40"),
        TimeSlot(7, "15:50", "16:35"),
        TimeSlot(8, "16:45", "17:30", LABEL_AFTERNOON_4TH),
        TimeSlot(9, "19:00", "19:45", LABEL_EVENING_1),
        TimeSlot(10, "19:55", "20:40", LABEL_EVENING_2),
    )

    val SUMMER_SLOTS: List<TimeSlot> = listOf(
        TimeSlot(1, "08:15", "09:00"),
        TimeSlot(2, "09:10", "09:55"),
        TimeSlot(3, "10:20", "11:05"),
        TimeSlot(4, "11:15", "12:00"),
        TimeSlot(5, "14:30", "15:15"),
        TimeSlot(6, "15:25", "16:10"),
        TimeSlot(7, "16:20", "17:05"),
        TimeSlot(8, "17:15", "18:00", LABEL_AFTERNOON_4TH),
        TimeSlot(9, "19:00", "19:45", LABEL_EVENING_1),
        TimeSlot(10, "19:55", "20:40", LABEL_EVENING_2),
    )

    fun defaultTimeTable(): TimeTable = TimeTable(name = "吉职作息（秋冬季）", slots = DEFAULT_SLOTS)

    fun summerTimeTable(): TimeTable = TimeTable(name = "吉职作息（夏季）", slots = SUMMER_SLOTS)

    fun defaultSemester(today: LocalDate = LocalDate.now()): Semester {
        val m = today.monthValue
        val startYear = if (m >= 9) today.year else today.year - 1
        val term = when {
            m >= 9 || m <= 2 -> 1
            m <= 6 -> 2
            else -> 3
        }
        return Semester(
            name = "$startYear-${startYear + 1}",
            term = term,
            startDate = if (term == 1) "$startYear-09-01" else "${startYear + 1}-03-02",
            totalWeeks = 18,
            isActive = true,
        )
    }
}

object WeekCalculator {

    fun mondayOf(date: LocalDate): LocalDate =
        date.minusDays((date.dayOfWeek.value - 1).toLong())

    fun mondayOf(semester: Semester, week: Int): LocalDate? {
        val start = semester.start ?: return null
        if (week < 1) return null
        return mondayOf(start).plusWeeks((week - 1).toLong())
    }

    fun dateOf(semester: Semester, week: Int, day: Int): LocalDate? {
        if (day !in 1..7) return null
        return mondayOf(semester, week)?.plusDays((day - 1).toLong())
    }

    fun datesOfWeek(semester: Semester, week: Int): List<LocalDate> {
        val monday = mondayOf(semester, week) ?: return emptyList()
        return (0..6).map { monday.plusDays(it.toLong()) }
    }

    fun weekOffset(semester: Semester, date: LocalDate): Int? {
        val start = semester.start ?: return null
        return (ChronoUnit.WEEKS.between(mondayOf(start), mondayOf(date)) + 1).toInt()
    }

    fun weekOf(semester: Semester, date: LocalDate): Int {
        val offset = weekOffset(semester, date) ?: return 0
        return if (offset in 1..semester.totalWeeks) offset else 0
    }

    fun currentWeek(semester: Semester, today: LocalDate = LocalDate.now()): Int {
        val w = weekOffset(semester, today) ?: return 1
        return w.coerceIn(1, semester.totalWeeks.coerceAtLeast(1))
    }

    fun weekRange(semester: Semester): IntRange = 1..semester.totalWeeks.coerceAtLeast(1)

    fun weekdayIndex(date: LocalDate): Int = date.dayOfWeek.value

    fun isTeachingWeek(semester: Semester, week: Int): Boolean = week in weekRange(semester)

    fun meetsInWeek(weeks: Set<Int>, week: Int): Boolean = weeks.isEmpty() || week in weeks
}

object TimeTableResolver {
    fun resolve(all: List<TimeTable>, date: LocalDate): TimeTable? {
        if (all.isEmpty()) return null
        val covering = all.filter { it.covers(date) }
        if (covering.isEmpty()) return all.first()
        return covering.minByOrNull { spec ->
            (if (spec.effectiveFrom.isBlank()) 2 else 0) + (if (spec.effectiveTo.isBlank()) 2 else 0)
        }
    }
}

object SessionExpander {

    fun sessionOf(course: Course, semester: Semester, week: Int, timeTable: TimeTable?): CourseSession? {
        if (!course.isPlaced) return null
        if (!WeekCalculator.isTeachingWeek(semester, week)) return null
        if (!WeekCalculator.meetsInWeek(course.weeks, week)) return null
        val date = WeekCalculator.dateOf(semester, week, course.day) ?: return null
        val (start, end) = timeRange(course.sections, timeTable)
        return CourseSession(
            course = course,
            date = date,
            weekIndex = week,
            sections = course.sections.sorted(),
            start = start,
            end = end,
            label = timeTable?.slot(course.sections.min())?.label.orEmpty(),
        )
    }

    fun sessionsInWeek(
        courses: List<Course>,
        semester: Semester,
        week: Int,
        timeTable: TimeTable?,
    ): List<CourseSession> = courses
        .mapNotNull { sessionOf(it, semester, week, timeTable) }
        .sortedWith(compareBy({ it.day }, { it.sections.firstOrNull() ?: 0 }))

    fun sessionsOn(
        courses: List<Course>,
        semester: Semester,
        date: LocalDate,
        timeTable: TimeTable?,
    ): List<CourseSession> {
        val week = WeekCalculator.weekOf(semester, date)
        if (week <= 0) return emptyList()
        val day = WeekCalculator.weekdayIndex(date)
        return courses
            .filter { it.day == day && it.isPlaced }
            .mapNotNull { sessionOf(it, semester, week, timeTable) }
            .sortedWith(compareBy({ it.start ?: LocalTime.MAX }, { it.sections.firstOrNull() ?: 0 }))
    }

    fun timeRange(sections: List<Int>, timeTable: TimeTable?): Pair<LocalTime?, LocalTime?> {
        if (timeTable == null || sections.isEmpty()) return null to null
        val sorted = sections.sorted()
        return timeTable.slot(sorted.first())?.startTime to timeTable.slot(sorted.last())?.endTime
    }

    fun unplaced(courses: List<Course>): List<Course> = courses.filter { !it.isPlaced }
}

object NextCourseResolver {

    data class Agenda(
        val ongoing: CourseSession?,
        val next: CourseSession?,
        val upcoming: List<CourseSession>,
        val finished: List<CourseSession>,
    ) {
        val hasRemaining: Boolean get() = ongoing != null || upcoming.isNotEmpty()
        val total: Int get() = upcoming.size + finished.size + (if (ongoing != null) 1 else 0)
    }

    fun agendaOfDay(sessions: List<CourseSession>, now: LocalTime): Agenda {
        val ordered = sessions.sortedWith(
            compareBy({ it.start ?: LocalTime.MAX }, { it.sections.firstOrNull() ?: 0 }),
        )
        val ongoing = ordered.firstOrNull { it.hasTime && isOngoing(it, now) }
        val finished = ordered.filter { it !== ongoing && it.hasTime && it.end != null && !it.end.isAfter(now) }
        val upcoming = ordered.filter { it !== ongoing && it !in finished }
        return Agenda(
            ongoing = ongoing,
            next = upcoming.firstOrNull(),
            upcoming = upcoming,
            finished = finished,
        )
    }

    fun isOngoing(session: CourseSession, now: LocalTime): Boolean {
        val s = session.start ?: return false
        val e = session.end ?: return false
        return !now.isBefore(s) && now.isBefore(e)
    }

    fun minutesUntilStart(session: CourseSession, now: LocalTime): Long? {
        val s = session.start ?: return null
        return ChronoUnit.MINUTES.between(now, s)
    }

    fun minutesUntilEnd(session: CourseSession, now: LocalTime): Long? {
        val e = session.end ?: return null
        return ChronoUnit.MINUTES.between(now, e)
    }

    fun nextSession(sessions: List<CourseSession>, at: LocalDateTime): CourseSession? =
        sessions.filter {
            it.date.isAfter(at.toLocalDate()) ||
                (it.date == at.toLocalDate() && it.start?.isAfter(at.toLocalTime()) == true)
        }.minWithOrNull(
            compareBy({ it.date }, { it.start ?: LocalTime.MAX }, { it.sections.firstOrNull() ?: 0 }),
        )
}

object GridLayout {

    data class GridBlock(
        val session: CourseSession,
        val day: Int,
        val rowStart: Int,
        val rowSpan: Int,
        val column: Int,
        val columnCount: Int,
    ) {
        val rowEnd: Int get() = rowStart + rowSpan - 1
    }

    fun layout(sessions: List<CourseSession>): List<GridBlock> {
        val out = mutableListOf<GridBlock>()
        sessions.filter { it.course.isPlaced }
            .groupBy { it.day }
            .forEach { (day, daySessions) ->
                val intervals = daySessions
                    .mapNotNull { s -> rowRange(s.sections)?.let { s to it } }
                    .sortedWith(compareBy({ it.second.first }, { it.second.last }))
                var i = 0
                while (i < intervals.size) {
                    var clusterEnd = intervals[i].second.last
                    var j = i + 1
                    while (j < intervals.size && intervals[j].second.first <= clusterEnd) {
                        clusterEnd = maxOf(clusterEnd, intervals[j].second.last)
                        j++
                    }
                    assignColumns(intervals.subList(i, j), day, out)
                    i = j
                }
            }
        return out.sortedWith(compareBy({ it.day }, { it.rowStart }, { it.column }))
    }

    fun rowRange(sections: List<Int>): IntRange? =
        if (sections.isEmpty()) null else sections.min()..sections.max()

    fun rowCount(sessions: List<CourseSession>, timeTableMaxIndex: Int): Int {
        val used = sessions.mapNotNull { rowRange(it.sections)?.last }.maxOrNull() ?: 0
        return maxOf(timeTableMaxIndex, used).coerceAtLeast(1)
    }

    private fun assignColumns(
        cluster: List<Pair<CourseSession, IntRange>>,
        day: Int,
        out: MutableList<GridBlock>,
    ) {
        val columns = mutableListOf<MutableList<IntRange>>()
        val placed = cluster.map { (session, range) ->
            var col = columns.indexOfFirst { used ->
                used.none { it.first <= range.last && range.first <= it.last }
            }
            if (col < 0) {
                columns.add(mutableListOf())
                col = columns.size - 1
            }
            columns[col].add(range)
            Triple(session, range, col)
        }
        val total = columns.size
        placed.forEach { (session, range, col) ->
            out += GridBlock(
                session = session,
                day = day,
                rowStart = range.first,
                rowSpan = range.last - range.first + 1,
                column = col,
                columnCount = total,
            )
        }
    }
}

object WeeksSpec {

    enum class Parity { ALL, ODD, EVEN }

    data class Spec(val from: Int, val to: Int, val parity: Parity = Parity.ALL) {
        fun weeks(): Set<Int> {
            val lo = minOf(from, to).coerceAtLeast(1)
            val hi = maxOf(from, to).coerceAtLeast(1)
            return (lo..hi).filter {
                when (parity) {
                    Parity.ALL -> true
                    Parity.ODD -> it % 2 == 1
                    Parity.EVEN -> it % 2 == 0
                }
            }.toSet()
        }
    }

    fun from(weeks: Set<Int>, totalWeeks: Int): Spec {
        if (weeks.isEmpty()) return Spec(1, totalWeeks.coerceAtLeast(1), Parity.ALL)
        val sorted = weeks.sorted()
        val from = sorted.first()
        val to = sorted.last()
        val odds = (from..to).filter { it % 2 == 1 }
        val evens = (from..to).filter { it % 2 == 0 }
        val parity = when {
            sorted.size > 1 && sorted == odds -> Parity.ODD
            sorted == evens -> Parity.EVEN
            else -> Parity.ALL
        }
        return Spec(from, to, parity)
    }

    fun describe(spec: Spec): String {
        val base = if (spec.from == spec.to) "第${spec.from}周" else "${minOf(spec.from, spec.to)}-${maxOf(spec.from, spec.to)}周"
        return when (spec.parity) {
            Parity.ALL -> base
            Parity.ODD -> "$base（单周）"
            Parity.EVEN -> "$base（双周）"
        }
    }
}

object CoursePalette {
    // 12 种色环均匀分布的高区分度明快色，避免相邻课程撞色发灰
    val PRESETS: List<Int> = listOf(
        0xFF2563EB.toInt(), // 钴蓝
        0xFFEA580C.toInt(), // 珊瑚橙
        0xFF059669.toInt(), // 翡翠绿
        0xFF7C3AED.toInt(), // 紫罗兰
        0xFFE11D48.toInt(), // 玫红
        0xFF0891B2.toInt(), // 湖青
        0xFFD97706.toInt(), // 琥珀金
        0xFF4F46E5.toInt(), // 靛蓝
        0xFFC026D3.toInt(), // 品红
        0xFF16A34A.toInt(), // 碧绿
        0xFF0284C7.toInt(), // 天蓝
        0xFFB45309.toInt(), // 陶土棕
    )

    fun colorArgbFor(course: Course): Int {
        if (course.colorArgb != 0) return course.colorArgb
        val idx = (course.name.hashCode() and 0x7FFFFFFF) % PRESETS.size
        return PRESETS[idx]
    }
}
