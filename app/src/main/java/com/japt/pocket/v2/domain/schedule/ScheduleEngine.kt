package com.japt.pocket.v2.domain.schedule

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap

/** 校历默认值属于纯 JVM 领域层，不依赖 Android/core.time；时区与校园口径保持一致。 */
private val CAMPUS_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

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

    fun defaultSemester(today: LocalDate = LocalDate.now(CAMPUS_ZONE)): Semester {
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
        val weeks = ChronoUnit.WEEKS.between(mondayOf(start), mondayOf(date)) + 1L
        if (weeks !in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) return null
        return weeks.toInt()
    }

    fun weekOf(semester: Semester, date: LocalDate): Int {
        if (semester.totalWeeks <= 0) return 0
        val offset = weekOffset(semester, date) ?: return 0
        return if (offset in 1..semester.totalWeeks) offset else 0
    }

    fun currentWeek(semester: Semester, today: LocalDate = LocalDate.now(CAMPUS_ZONE)): Int {
        val w = weekOffset(semester, today) ?: return 1
        return w.coerceIn(1, semester.totalWeeks.coerceAtLeast(1))
    }

    fun weekRange(semester: Semester): IntRange = 1..semester.totalWeeks.coerceAtLeast(1)

    fun weekdayIndex(date: LocalDate): Int = date.dayOfWeek.value

    fun isTeachingWeek(semester: Semester, week: Int): Boolean =
        semester.totalWeeks > 0 && week in 1..semester.totalWeeks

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
        val sortedSections = sortedSectionsOf(course.sections)
        val firstSection = sortedSections.first()
        val lastSection = sortedSections.last()
        val startSlot = timeTable?.slot(firstSection)
        val endSlot = if (lastSection == firstSection) startSlot else timeTable?.slot(lastSection)
        return CourseSession(
            course = course,
            date = date,
            weekIndex = week,
            sections = sortedSections,
            start = startSlot?.startTime,
            end = endSlot?.endTime,
            label = startSlot?.label.orEmpty(),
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
        var minSec = sections[0]
        var maxSec = minSec
        for (i in 1 until sections.size) {
            val s = sections[i]
            if (s < minSec) minSec = s
            if (s > maxSec) maxSec = s
        }
        return timeTable.slot(minSec)?.startTime to timeTable.slot(maxSec)?.endTime
    }

    private fun sortedSectionsOf(sections: List<Int>): List<Int> {
        if (sections.size <= 1) return sections
        for (i in 1 until sections.size) {
            if (sections[i] < sections[i - 1]) return sections.sorted()
        }
        return sections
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

    const val MAX_WEEK = 30
    private const val PARSE_CACHE_LIMIT = 512

    private val HYPHEN_SPACE_REGEX = Regex("\\s*-\\s*")
    private val RANGE_CN_REGEX = Regex("[至到]")
    private val PAREN_PARITY_REGEX = Regex("\\s*[（(]\\s*([单双])(?:周)?\\s*[)）]")
    private val ADJACENT_PARITY_REGEX = Regex("(?<=[\\d周)）])\\s*(?=[单双])")
    private val WHITESPACE_REGEX = Regex("[\\s\\u00A0\\u3000]+")
    private val MULTI_COMMA_REGEX = Regex(",+")
    private val RANGE_INT_REGEX = Regex("^(\\d+)-(\\d+)$")
    private val DIGITS_REGEX = Regex("\\d+")
    private val parseCache = ConcurrentHashMap<String, Set<Int>>()

    enum class Parity { ALL, ODD, EVEN }

    /**
     * @param exact 非连续周次（如 {1,2,5,6}）的原始集合。UI 只提供“起止周 + 单双周”时
     * 无法表达空洞，保留 exact 可确保“打开编辑但不改周次”时不会把原周次展开成连续区间。
     * 用户一旦修改起止周或单双周，应传入不带 exact 的新 Spec。
     */
    data class Spec(
        val from: Int,
        val to: Int,
        val parity: Parity = Parity.ALL,
        val exact: Set<Int>? = null,
    ) {
        fun weeks(): Set<Int> {
            exact?.let { return normalize(it) }
            return range(from, to, parity)
        }
    }

    /** 统一数字规范化：全角数字 → ASCII。 */
    fun normalizeDigits(raw: String): String = buildString(raw.length) {
        raw.forEach { c ->
            if (c in '０'..'９') append(('0' + (c - '０'))) else append(c)
        }
    }

    /**
     * 统一周次文本清洗：全角数字/标点、波浪线/全角破折号、顿号/分号/撇号/空白分隔、
     * “第/周/节/小节”等修饰词。清洗后逗号分隔的每个片段形如 `1-16单`、`3`、`单`。
     */
    fun normalizeText(spec: String): String {
        if (spec.isEmpty()) return ""
        var s = buildString(spec.length) {
            for (i in 0 until spec.length) {
                val c = spec[i]
                when {
                    c in '０'..'９' -> append(('0'.code + (c.code - '０'.code)).toChar())
                    c == '，' || c == '、' || c == '；' || c == ';' || c == '|' || c == '/' ||
                        c == '′' || c == '’' || c == '‘' || c == '`' || c == '\'' -> append(',')
                    c == '～' || c == '∼' || c == '~' || c == '–' || c == '—' || c == '−' || c == '－' -> append('-')
                    else -> append(c)
                }
            }
        }
        // 先吃掉连字符两侧的空白，避免把 "1 - 16" 拆成两段；剩余空白一律当作分隔符。
        s = HYPHEN_SPACE_REGEX.replace(s, "-")
        s = RANGE_CN_REGEX.replace(s, "-")
        // “1-16周 单周”“1-16周（单）”里的单双是前面范围的修饰语，不能拆成独立片段。
        s = PAREN_PARITY_REGEX.replace(s, "$1")
        s = ADJACENT_PARITY_REGEX.replace(s, "")
        s = WHITESPACE_REGEX.replace(s, ",")
        s = s.replace("小节", "").replace("第", "").replace("节", "").replace("周", "")
        s = s.replace("（", "").replace("）", "").replace("(", "").replace(")", "")
        s = s.replace("[", "").replace("]", "").replace("【", "").replace("】", "")
        s = s.replace("—", "-").replace("—单", "单")
        return MULTI_COMMA_REGEX.replace(s.trim().trim(','), ",")
    }

    /** 仅保留 1..[MAX_WEEK] 内且去重排序后的周次。 */
    fun normalize(weeks: Iterable<Int>): Set<Int> =
        weeks.filter { it in 1..MAX_WEEK }.toSortedSet()

    /** 周次文本 → 规范周次集合。这是课表导入、引擎与课程编辑共用的唯一入口。 */
    fun normalize(spec: String): Set<Int> = parse(spec)

    fun filterParity(values: Iterable<Int>, parity: Parity): Set<Int> = when (parity) {
        Parity.ALL -> values.filter { it in 1..MAX_WEEK }.toSortedSet()
        Parity.ODD -> values.filter { it in 1..MAX_WEEK && it % 2 == 1 }.toSortedSet()
        Parity.EVEN -> values.filter { it in 1..MAX_WEEK && it % 2 == 0 }.toSortedSet()
    }

    fun range(from: Int, to: Int, parity: Parity = Parity.ALL): Set<Int> {
        val lo = minOf(from, to).coerceIn(1, MAX_WEEK)
        val hi = maxOf(from, to).coerceIn(lo, MAX_WEEK)
        return filterParity(lo..hi, parity)
    }

    fun parse(spec: String): Set<Int> {
        if (spec.isBlank()) return emptySet()
        parseCache[spec]?.let { return it }
        val text = normalizeText(spec)
        if (text.isBlank()) return emptySet()
        val result = sortedSetOf<Int>()
        var pendingParity: Parity? = null
        text.split(',').forEach { rawToken ->
            val token = rawToken.trim()
            if (token.isEmpty()) return@forEach
            val hasOdd = token.contains('单')
            val hasEven = token.contains('双')
            val tokenParity = when {
                hasOdd && !hasEven -> Parity.ODD
                hasEven && !hasOdd -> Parity.EVEN
                hasOdd && hasEven -> Parity.ALL
                else -> null
            }
            val numeric = token.replace("单", "").replace("双", "").trim()
            if (numeric.isEmpty() || numeric.all { !it.isDigit() }) {
                // 独立的“单周/双周”片段：作用于其后的周次片段，直到出现新的单双标记。
                if (tokenParity != null && tokenParity != Parity.ALL) pendingParity = tokenParity
                if (tokenParity == Parity.ALL) pendingParity = null
                return@forEach
            }
            val effective = when (tokenParity) {
                null -> pendingParity ?: Parity.ALL
                else -> tokenParity
            }
            if (tokenParity != null) pendingParity = null
            val values = parseIntsNormalized(numeric)
            result += filterParity(values, effective)
        }
        val immutable: Set<Int> = if (result.isEmpty()) emptySet() else java.util.Collections.unmodifiableSet(result)
        if (spec.length <= 96) {
            if (parseCache.size >= PARSE_CACHE_LIMIT) parseCache.clear()
            parseCache[spec] = immutable
        }
        return immutable
    }

    /**
     * 解析编号列表（节次、周次）：支持 `3-4`、`1,2,3`、全角数字与标点，
     * 以及正方紧凑写法 `0102` → [1, 2]；非法/越界值忽略。
     */
    fun parseInts(spec: String): List<Int> = parseIntsNormalized(normalizeText(spec))

    private fun parseIntsNormalized(normalized: String): List<Int> {
        if (normalized.isEmpty()) return emptyList()
        val out = mutableListOf<Int>()
        normalized.split(',').forEach { part ->
            val t = part.replace("单", "").replace("双", "").trim()
            if (t.isEmpty()) return@forEach
            val m = RANGE_INT_REGEX.find(t)
            if (m != null) {
                val a = m.groupValues[1].toIntOrNull() ?: return@forEach
                val b = m.groupValues[2].toIntOrNull() ?: return@forEach
                val lo = minOf(a, b)
                val hi = maxOf(a, b)
                if (hi in 1..MAX_WEEK) out += (lo.coerceAtLeast(1)..hi)
                return@forEach
            }
            if (t.length >= 4 && t.length % 2 == 0 && t.all { it.isDigit() }) {
                var idx = 0
                while (idx < t.length) {
                    val v = (t[idx] - '0') * 10 + (t[idx + 1] - '0')
                    if (v in 1..MAX_WEEK) out += v
                    idx += 2
                }
                return@forEach
            }
            DIGITS_REGEX.findAll(t).forEach { num ->
                num.value.toIntOrNull()?.takeIf { it in 1..MAX_WEEK }?.let { out += it }
            }
        }
        return out.distinct()
    }

    fun from(weeks: Set<Int>, totalWeeks: Int): Spec {
        val maxWeek = totalWeeks.coerceIn(1, MAX_WEEK)
        if (weeks.isEmpty()) return Spec(1, maxWeek, Parity.ALL)
        val sorted = normalize(weeks).toList()
        if (sorted.isEmpty()) return Spec(1, maxWeek, Parity.ALL)
        val from = sorted.first()
        val to = sorted.last()
        val full = (from..to).toList()
        val odds = full.filter { it % 2 == 1 }
        val evens = full.filter { it % 2 == 0 }
        return when {
            sorted == full -> Spec(from, to, Parity.ALL)
            // 单双周范围按“包含该奇偶周的完整起止边界”还原：如 {1,3,…,15} 还原为 1-16 周（单周），
            // 避免打开编辑页后把原来的 1-16 周（单）显示成 1-15 周（单）。扩展出来的边界是偶数周，
            // 不改变 Spec.weeks() 的实际周次；偶数上界 / 奇数下界已在原范围内，无需扩展。
            sorted == odds -> Spec(from, to + 1, Parity.ODD)
            sorted == evens -> Spec(from - 1, to, Parity.EVEN)
            else -> Spec(from, to, Parity.ALL, exact = sorted.toSet())
        }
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
    // 12 种低饱和高辨识度矿石与自然色系，在微暖灰与深炭夜模式下均清晰耐看
    val PRESETS: List<Int> = listOf(
        0xFF0F766E.toInt(), // 松石青
        0xFFC25E32.toInt(), // 陶土橙
        0xFF2B5F8C.toInt(), // 霁蓝
        0xFF3F7A52.toInt(), // 苍松绿
        0xFF6B539A.toInt(), // 黛紫
        0xFFB5485D.toInt(), // 胭脂红
        0xFF1D7A8A.toInt(), // 湖青
        0xFFAE7B24.toInt(), // 琥珀ochre
        0xFF475896.toInt(), // 靛青
        0xFF964B78.toInt(), // 梅紫
        0xFF5A7D36.toInt(), // 苔绿
        0xFF8C5A3C.toInt(), // 赭棕
    )

    fun colorArgbFor(course: Course): Int {
        if (course.colorArgb != 0) return course.colorArgb
        val idx = (course.name.hashCode() and 0x7FFFFFFF) % PRESETS.size
        return PRESETS[idx]
    }
}
