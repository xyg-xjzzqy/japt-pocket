package com.japt.pocket.v2.domain.schedule

import com.japt.pocket.v2.data.zf.ZfScheduleParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ScheduleWeeksSpecTest {

    private fun odds(vararg values: Int): Set<Int> = values.toSortedSet()

    @Test
    fun normalizeTextUnifiesFullWidthPunctuationAndRangeModifiers() {
        assertEquals("1-16单", WeeksSpec.normalizeText("１－１６周（单）"))
        assertEquals("1-16单", WeeksSpec.normalizeText("1-16周(单)"))
        assertEquals("1-16单", WeeksSpec.normalizeText("1-16周 单周"))
        assertEquals("1-6双", WeeksSpec.normalizeText("1-6周（双周）"))
        assertEquals("1-6", WeeksSpec.normalizeText("1 ～ 6 周"))
        assertEquals("1-6", WeeksSpec.normalizeText("第1至6周"))
        assertEquals("1-4,6,8-10", WeeksSpec.normalizeText("第1-4、6、8到10周"))
        assertEquals("1,4", WeeksSpec.normalizeText("1'4周"))
        assertEquals("1,3,5", WeeksSpec.normalizeText("１，３、５周"))
        assertEquals("1-6单双", WeeksSpec.normalizeText("1-6周（单双）"))
    }

    @Test
    fun parseHandlesParityRangesCommasApostrophesAndFullWidthDigits() {
        val odd = odds(1, 3, 5, 7, 9, 11, 13, 15)
        assertEquals(odd, WeeksSpec.parse("1-16周(单)"))
        assertEquals(odd, WeeksSpec.parse("1-16周（单）"))
        assertEquals(odd, WeeksSpec.parse("１－１６周（单）"))
        assertEquals(odd, WeeksSpec.parse("1-16周 单周"))
        assertEquals(odds(1, 3, 5), WeeksSpec.parse("单周 1-6周"))

        val even = odds(2, 4, 6, 8, 10, 12, 14, 16)
        assertEquals(even, WeeksSpec.parse("1-16周(双)"))
        assertEquals(even, WeeksSpec.parse("1-16周（双周）"))
        assertEquals(odds(2, 4, 6), WeeksSpec.parse("2-6周（双）"))
        assertEquals((1..16).toSet(), WeeksSpec.parse("1-16周（单双）"))

        assertEquals(odds(1, 2, 3, 4, 6, 8, 9, 10), WeeksSpec.parse("第1-4,6,8-10周"))
        assertEquals(odds(1, 4), WeeksSpec.parse("1'4周"))
        assertEquals(odds(1, 3, 5), WeeksSpec.parse("１，３、５周"))
        assertEquals((1..16).toSet(), WeeksSpec.parse("1～16周").intersect((1..30).toSet()))
        assertEquals(odds(1, 2, 3, 4, 5, 6), WeeksSpec.parse("1到6周"))
        assertEquals(odds(1, 2, 3, 4, 5, 6), WeeksSpec.parse("1 - 6 周"))
        assertEquals((1..6).toSet(), WeeksSpec.parse("０１－０６周"))
    }

    @Test
    fun continuousRangeHandlesReversedBoundsAndRejectsOutOfRangeWeeks() {
        assertEquals((1..16).toSet(), WeeksSpec.parse("16-1周"))
        assertEquals((1..30).toSet(), WeeksSpec.parse("1-30周"))
        assertTrue(WeeksSpec.parse("30-31周").isEmpty())
        assertTrue(WeeksSpec.parse("31周").isEmpty())
        assertTrue(WeeksSpec.parse("0周").isEmpty())
        assertTrue(WeeksSpec.parse("").isEmpty())
        assertTrue(WeeksSpec.parse("   ").isEmpty())
        assertTrue(WeeksSpec.parse("abc").isEmpty())
        assertEquals(odds(1, 2), WeeksSpec.parse("0-2周"))
    }

    @Test
    fun specRoundTripMatchesEditorFieldsAndEngineValues() {
        val full = WeeksSpec.Spec(1, 16, WeeksSpec.Parity.ALL)
        assertEquals((1..16).toSet(), full.weeks())
        assertEquals(full, WeeksSpec.from(full.weeks(), 18))

        val odd = WeeksSpec.Spec(1, 16, WeeksSpec.Parity.ODD)
        assertEquals(odds(1, 3, 5, 7, 9, 11, 13, 15), odd.weeks())
        assertEquals(odd, WeeksSpec.from(odd.weeks(), 18))

        val even = WeeksSpec.Spec(1, 16, WeeksSpec.Parity.EVEN)
        val evenFromTwo = WeeksSpec.Spec(2, 16, WeeksSpec.Parity.EVEN)
        assertEquals(odds(2, 4, 6, 8, 10, 12, 14, 16), even.weeks())
        assertEquals(even.weeks(), evenFromTwo.weeks())
        // 编辑页往返：范围边界还原为包含双周的完整区间 1-16，而不是显示成 2-16。
        assertEquals(even, WeeksSpec.from(even.weeks(), 18))

        // 单周集合的末周是奇数 15，但它来自合法的 1-16 周（单）范围；往返后应保持 1-16 的显示边界。
        val oddEndingAtFifteen = WeeksSpec.Spec(1, 15, WeeksSpec.Parity.ODD)
        assertEquals(odd.weeks(), oddEndingAtFifteen.weeks())
        assertEquals(odd, WeeksSpec.from(oddEndingAtFifteen.weeks(), 18))

        assertEquals(WeeksSpec.range(1, 16, WeeksSpec.Parity.ODD), odd.weeks())
        assertEquals(WeeksSpec.range(2, 16, WeeksSpec.Parity.EVEN), even.weeks())
        // 编辑页保存时用的正是 Spec(...).weeks()；与引擎 range 的结果必须一致。
        val edited = WeeksSpec.Spec(from = 3, to = 12, parity = WeeksSpec.Parity.ODD)
        assertEquals(odds(3, 5, 7, 9, 11), edited.weeks())
        assertEquals(WeeksSpec.filterParity(3..12, WeeksSpec.Parity.ODD), edited.weeks())
    }

    @Test
    fun sparseWeeksSurviveOpenAndSaveWithoutBeingExpandedIntoARange() {
        val sparse = odds(1, 2, 5, 6, 9)
        val spec = WeeksSpec.from(sparse, 18)
        assertEquals(1, spec.from)
        assertEquals(9, spec.to)
        assertEquals(setOf(1, 2, 5, 6, 9), spec.exact)
        // 打开编辑未改动周次：原样保存，不把 3、4、7、8 周错误展开进来。
        assertEquals(sparse, spec.weeks())
        assertEquals(sparse, WeeksSpec.from(sparse, 18).weeks())

        // 用户一旦手动改成单周，按编辑页的新 Spec 语义得到连续范围内的单周。
        val changedByUser = WeeksSpec.Spec(1, 9, WeeksSpec.Parity.ODD).weeks()
        assertEquals(odds(1, 3, 5, 7, 9), changedByUser)
        assertFalse(changedByUser.contains(2))
    }

    @Test
    fun editorBoundsAreClampedToSemesterAndNormalizationIsPure() {
        val emptyCourse = WeeksSpec.from(emptySet(), 18)
        assertEquals(WeeksSpec.Spec(1, 18, WeeksSpec.Parity.ALL), emptyCourse)
        assertEquals((1..18).toSet(), emptyCourse.weeks())

        val clampedTotal = WeeksSpec.from(odds(1, 16), 99)
        assertTrue(clampedTotal.to <= WeeksSpec.MAX_WEEK)
        // totalWeeks 只用于空课表的默认范围，不截断已有周次。
        val shortSemester = WeeksSpec.from(odds(1, 2, 5, 16), 12)
        assertEquals(odds(1, 2, 5, 16), shortSemester.weeks())

        val input = "１－１６周（单）"
        val first = WeeksSpec.parse(input)
        val second = WeeksSpec.parse(input)
        assertEquals(first, second)
        assertEquals("输入原文不被改写", "１－１６周（单）", input)
    }

    @Test
    fun zfParserAndEditorShareTheSameWeekSemantics() {
        val specs = listOf(
            "1-16周(单)",
            "1-16周(双)",
            "１－１６周（单）",
            "第1-4,6,8-10周",
            "1'4周",
            "１，３、５周",
            "1到6周",
        )
        specs.forEach { spec ->
            assertEquals("parser/editor mismatch for $spec", WeeksSpec.parse(spec), ZfScheduleParser.expandWeeks(spec))
            assertEquals("weekNumbersIn mismatch for $spec", WeeksSpec.parse(spec), ZfScheduleParser.weekNumbersIn(spec))
        }
    }

    @Test
    fun zfCompactWeekEncodingsStillWorkAndStayBackwardCompatible() {
        // 18 位 0/1 位串：第 1 周为 0，第 2..18 周为 1。
        assertEquals((2..18).toSet(), ZfScheduleParser.expandWeeks("011111111111111111"))
        // 少于 8 位的紧凑写法是周次编号对：1011 → 第 10、11 周，而不是位串。
        assertEquals(setOf(10, 11), ZfScheduleParser.expandWeeks("1011"))
        // 节次解析接口返回 List（保序），这里按内容与顺序比较，不改动既有调用方依赖的返回类型。
        assertEquals(listOf(1, 2, 3, 4, 5, 6), ZfScheduleParser.expandInts("0102,03-06"))
    }

    @Test
    fun importedZfRowsUseTheSameWeeksAsTheEditor() {
        val raw = """
            {
              "kbList": [
                {"kcmc":"单周课","xm":"李老师","cdmc":"A101","xqj":"1","jcs":"1-2","zcd":"１－６周（单）"},
                {"kcmc":"双周课","xm":"王老师","cdmc":"A102","xqj":"1","jcs":"3-4","zcd":"2-6周(双)"},
                {"kcmc":"撇号课","xm":"赵老师","cdmc":"A103","xqj":"2","jcs":"5-6","zcd":"1'4周"}
              ]
            }
        """.trimIndent()
        val parsed = ZfScheduleParser.parse(raw)
        assertEquals(3, parsed.size)
        val single = parsed.first { it.name == "单周课" }
        assertEquals(odds(1, 3, 5), single.weeks)
        assertEquals(WeeksSpec.Spec(1, 6, WeeksSpec.Parity.ODD).weeks(), single.weeks)
        val dual = parsed.first { it.name == "双周课" }
        assertEquals(odds(2, 4, 6), dual.weeks)
        assertEquals(WeeksSpec.Spec(2, 6, WeeksSpec.Parity.EVEN).weeks(), dual.weeks)
        val apostrophe = parsed.first { it.name == "撇号课" }
        assertEquals(odds(1, 4), apostrophe.weeks)
        assertEquals(WeeksSpec.parse("1'4周"), apostrophe.weeks)
    }

    @Test
    fun engineUsesNormalizedOddEvenAndSparseWeeksOnRealDates() {
        val semester = Semester(
            id = 1L, name = "2026-2027", term = 1,
            startDate = "2026-09-07", totalWeeks = 18, isActive = true,
        )
        val tt = ScheduleDefaults.defaultTimeTable()
        val odd = Course(
            id = 1L, name = "单周课", room = "A101", day = 1,
            sections = listOf(1, 2), weeks = WeeksSpec.Spec(1, 16, WeeksSpec.Parity.ODD).weeks(),
        )
        val even = Course(
            id = 2L, name = "双周课", room = "A102", day = 1,
            sections = listOf(3, 4), weeks = WeeksSpec.Spec(2, 16, WeeksSpec.Parity.EVEN).weeks(),
        )
        val sparse = Course(
            id = 3L, name = "非连续课", room = "A103", day = 1,
            sections = listOf(5, 6), weeks = WeeksSpec.from(odds(1, 2, 5, 6, 9), 18).weeks(),
        )
        val courses = listOf(odd, even, sparse)
        val start = LocalDate.of(2026, 9, 7)
        assertEquals(1, WeekCalculator.weekOf(semester, start))
        assertEquals(2, WeekCalculator.weekOf(semester, start.plusWeeks(1)))

        val expectedByWeek = mapOf(
            1 to setOf("单周课", "非连续课"),
            2 to setOf("双周课", "非连续课"),
            3 to setOf("单周课"),
            4 to setOf("双周课"),
            5 to setOf("单周课", "非连续课"),
            6 to setOf("双周课", "非连续课"),
            7 to setOf("单周课"),
            8 to setOf("双周课"),
            9 to setOf("单周课", "非连续课"),
            10 to setOf("双周课"),
        )
        expectedByWeek.forEach { (week, expected) ->
            val date = start.plusWeeks((week - 1).toLong())
            val sessions = SessionExpander.sessionsOn(courses, semester, date, tt)
            assertEquals("week $week", expected, sessions.map { it.course.name }.toSet())
        }

        // 节次来自课程本身；双周课只在双周出现，且保持 3-4 节。
        val week2Sessions = SessionExpander.sessionsOn(courses, semester, start.plusWeeks(1), tt)
        val evenSession = week2Sessions.first { it.course.name == "双周课" }
        assertEquals(listOf(3, 4), evenSession.sections)
        assertTrue(SessionExpander.sessionsOn(listOf(even), semester, start, tt).isEmpty())
    }
}
