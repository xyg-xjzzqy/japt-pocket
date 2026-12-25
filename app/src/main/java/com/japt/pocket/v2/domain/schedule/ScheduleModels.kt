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
    private val cachedStartTime: LocalTime? by lazy(LazyThreadSafetyMode.PUBLICATION) { parseHm(start) }

    private val cachedEndTime: LocalTime? by lazy(LazyThreadSafetyMode.PUBLICATION) { parseHm(end) }

    val startTime: LocalTime? get() = cachedStartTime
    val endTime: LocalTime? get() = cachedEndTime

    val rangeText: String
        get() = when {
            start.isNotBlank() && end.isNotBlank() -> "$start-$end"
            start.isNotBlank() -> start
            else -> label
        }

    companion object {
        fun parseHm(raw: String): LocalTime? {
            var startIdx = 0
            var endIdx = raw.length
            while (startIdx < endIdx && raw[startIdx] <= ' ') startIdx++
            while (endIdx > startIdx && raw[endIdx - 1] <= ' ') endIdx--
            val len = endIdx - startIdx
            if (len < 4) return null
            val colon = when {
                raw[startIdx + 1] == ':' -> startIdx + 1
                raw[startIdx + 2] == ':' -> startIdx + 2
                else -> return null
            }
            if (colon + 2 >= endIdx) return null
            var h = 0
            for (i in startIdx until colon) {
                val d = raw[i] - '0'
                if (d !in 0..9) return null
                h = h * 10 + d
            }
            val m1 = raw[colon + 1] - '0'
            val m2 = raw[colon + 2] - '0'
            if (m1 !in 0..9 || m2 !in 0..9) return null
            val mi = m1 * 10 + m2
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
    private val slotByIndex: Map<Int, TimeSlot> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (slots.isEmpty()) emptyMap()
        else HashMap<Int, TimeSlot>(slots.size * 2).apply {
            for (slot in slots) {
                putIfAbsent(slot.index, slot)
            }
        }
    }

    private val cachedMaxIndex: Int by lazy(LazyThreadSafetyMode.PUBLICATION) {
        var max = 0
        for (slot in slots) {
            if (slot.index > max) max = slot.index
        }
        max
    }

    fun slot(index: Int): TimeSlot? = slotByIndex[index]
    val maxIndex: Int get() = cachedMaxIndex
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
