package com.japt.pocket.v2.domain.schedule

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalTime

@Serializable
data class TimeSlot(
    val index: Int,
    val start: String = "",
    val end: String = "",
    val label: String = "",
) {
    val startTime: LocalTime? get() = parseHm(start)
    val endTime: LocalTime? get() = parseHm(end)

    val rangeText: String
        get() = when {
            start.isNotBlank() && end.isNotBlank() -> "$start-$end"
            start.isNotBlank() -> start
            else -> label
        }

    companion object {
        fun parseHm(raw: String): LocalTime? {
            val t = raw.trim()
            if (t.isEmpty()) return null
            val m = Regex("^(\\d{1,2}):(\\d{2})").find(t) ?: return null
            val h = m.groupValues[1].toIntOrNull() ?: return null
            val mi = m.groupValues[2].toIntOrNull() ?: return null
            if (h !in 0..23 || mi !in 0..59) return null
            return LocalTime.of(h, mi)
        }
    }
}

@Serializable
data class TimeTable(
    val id: Long = 0L,
    val name: String = "",
    val effectiveFrom: String = "",
    val effectiveTo: String = "",
    val slots: List<TimeSlot> = emptyList(),
) {
    fun slot(index: Int): TimeSlot? = slots.firstOrNull { it.index == index }
    val maxIndex: Int get() = slots.maxOfOrNull { it.index } ?: 0
    val hasTimes: Boolean get() = slots.any { it.startTime != null }

    fun covers(date: LocalDate): Boolean {
        val from = parseDate(effectiveFrom)
        val to = parseDate(effectiveTo)
        if (from != null && date.isBefore(from)) return false
        if (to != null && date.isAfter(to)) return false
        return true
    }

    fun labelOf(index: Int): String {
        val s = slot(index) ?: return "第${index}节"
        return s.rangeText.ifBlank { s.label.ifBlank { "第${index}节" } }
    }

    companion object {
        fun parseDate(raw: String): LocalDate? =
            if (raw.isBlank()) null else runCatching { LocalDate.parse(raw) }.getOrNull()
    }
}

@Serializable
data class Semester(
    val id: Long = 0L,
    val name: String = "",
    val term: Int = 1,
    val startDate: String = "",
    val totalWeeks: Int = 18,
    val isActive: Boolean = false,
) {
    val start: LocalDate? get() = TimeTable.parseDate(startDate)
    val labelOfTerm: String get() = if (term in 1..3) "第${term}学期" else ""
    val label: String get() = listOf(name, labelOfTerm).filter { it.isNotBlank() }.joinToString(" ")

    companion object {
        fun termFromXqmBit(bit: Int): Int = when (bit) {
            3 -> 1
            12 -> 2
            16 -> 3
            else -> 1
        }

        fun xqmBitFromTerm(term: Int): Int = when (term) {
            1 -> 3
            2 -> 12
            3 -> 16
            else -> 3
        }
    }
}

@Serializable
data class Course(
    val id: Long = 0L,
    val name: String = "",
    val teacher: String = "",
    val room: String = "",
    val campus: String = "",
    val colorArgb: Int = 0,
    val note: String = "",
    val credit: Float = 0f,
    val day: Int = 0,
    val sections: List<Int> = emptyList(),
    val weeks: Set<Int> = emptySet(),
    val semesterId: Long = 0L,
    val timeTableId: Long = 0L,
    val source: String = SOURCE_MANUAL,
    val updatedAt: Long = 0L,
) {
    val isPlaced: Boolean get() = day in 1..7 && sections.isNotEmpty()

    companion object {
        const val SOURCE_MANUAL = "manual"
        const val SOURCE_WEB_IMPORT = "webimport"
        const val SOURCE_ZF = "zf"
    }
}

data class CourseSession(
    val course: Course,
    val date: LocalDate,
    val weekIndex: Int,
    val sections: List<Int> = emptyList(),
    val start: LocalTime? = null,
    val end: LocalTime? = null,
    val label: String = "",
) {
    val day: Int get() = date.dayOfWeek.value
    val hasTime: Boolean get() = start != null
}
