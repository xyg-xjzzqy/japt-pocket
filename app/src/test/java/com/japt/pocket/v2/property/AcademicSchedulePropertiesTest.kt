package com.japt.pocket.v2.property

import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.auth.AuthAccountInfo
import com.japt.pocket.v2.data.widget.ClassReminderPlanner
import com.japt.pocket.v2.data.widget.ClassWidgetSession
import com.japt.pocket.v2.data.zf.GradeCacheCommitter
import com.japt.pocket.v2.data.zf.GradeScale
import com.japt.pocket.v2.data.zf.GradeSnapshot
import com.japt.pocket.v2.data.zf.KbEntry
import com.japt.pocket.v2.data.zf.ZfCalendarInfo
import com.japt.pocket.v2.data.zf.ZfClassroomBookingContext
import com.japt.pocket.v2.data.zf.ZfClassroomBookingParser
import com.japt.pocket.v2.data.zf.ZfClassroomBookingRequest
import com.japt.pocket.v2.data.zf.ZfExamParser
import com.japt.pocket.v2.data.zf.ZfGrade
import com.japt.pocket.v2.data.zf.ZfGradeParser
import com.japt.pocket.v2.data.zf.ZfGradeSyncPolicy
import com.japt.pocket.v2.data.zf.ZfRoomParser
import com.japt.pocket.v2.data.zf.ZfRowsResult
import com.japt.pocket.v2.data.zf.ZfScheduleParser
import com.japt.pocket.v2.data.zf.ZfSemesterOption
import com.japt.pocket.v2.data.zf.ZfSyncPolicy
import com.japt.pocket.v2.data.zf.ZfSyncTarget
import com.japt.pocket.v2.data.zf.ownerScopedKey
import com.japt.pocket.v2.data.zf.zfAccountOwner
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.ScheduleDefaults
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.domain.schedule.SessionExpander
import com.japt.pocket.v2.domain.schedule.TimeSlot
import com.japt.pocket.v2.domain.schedule.TimeTable
import com.japt.pocket.v2.domain.schedule.WeekCalculator
import com.japt.pocket.v2.domain.schedule.WeeksSpec
import com.japt.pocket.v2.feature.academic.formatCourseScheduleText
import com.japt.pocket.v2.feature.home.HomeBannerPeriod
import com.japt.pocket.v2.feature.home.HomeCourseEmptyCardPolicy
import com.japt.pocket.v2.feature.home.HomeCourseFocus
import com.japt.pocket.v2.feature.home.HomeTimeTheme
import io.kotest.property.Arb
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalTime

/**
 * 教务/课表/提醒已修 bug 的回归属性：每条都调用真实生产纯逻辑，随机输入覆盖修复点周围的整个域，
 * 而不是只复现修复测试里的样例。
 */
class AcademicSchedulePropertiesTest {

    // ---------- 严格解析：空列表与登录失效/结构异常必须区分，旧数据不可被误覆盖 ----------

    @Test
    fun `strict parsers never turn missing container malformed rows or business failure into empty data`() =
        forAll(Arb.int(0 until 10)) { variant ->
            val payloads = listOf(
                "",
                "   ",
                "<html><body>login</body></html>",
                "null",
                "{}",
                """{"success":true}""",
                """{"code":"0","data":{}}""",
                """{"success":true,"rows":[{"foo":"bar"}]}""",
                """{"success":false,"rows":[{"foo":"bar"}]}""",
                """{"success":false,"msg":"会话失效","rows":[]}""",
            )
            val payload = payloads[variant % payloads.size]
            val results: List<ZfRowsResult<*>> = listOf(
                ZfScheduleParser.parseChecked(payload),
                ZfGradeParser.parseChecked(payload),
                ZfExamParser.parseChecked(payload),
                ZfRoomParser.parseChecked(payload),
            )
            results.forEach { result ->
                assertTrue(
                    "payload=$payload must not become empty success, was $result",
                    result is ZfRowsResult.Failure,
                )
            }
        }

    @Test
    fun `strict parsers keep explicit empty arrays and zero totals as genuine empty data`() =
        forAll(Arb.int(0 until 3)) { variant ->
            val payloads = listOf(
                """{"success":true,"rows":[]}""",
                """{"code":"0","data":{"items":[]}}""",
                """{"success":true,"totalResult":0}""",
            )
            val payload = payloads[variant % payloads.size]

            val schedule = ZfScheduleParser.parseChecked(payload)
            when (schedule) {
                is ZfRowsResult.Failure -> throw AssertionError("schedule failed: ${schedule.message}")
                is ZfRowsResult.Data -> {
                    assertTrue(schedule.explicitRows)
                    assertTrue(schedule.value.isEmpty())
                }
            }

            val grades = ZfGradeParser.parseChecked(payload)
            when (grades) {
                is ZfRowsResult.Failure -> throw AssertionError("grades failed: ${grades.message}")
                is ZfRowsResult.Data -> {
                    assertTrue(grades.explicitRows)
                    assertTrue(grades.value.isEmpty())
                }
            }

            val exams = ZfExamParser.parseChecked(payload)
            when (exams) {
                is ZfRowsResult.Failure -> throw AssertionError("exams failed: ${exams.message}")
                is ZfRowsResult.Data -> {
                    assertTrue(exams.explicitRows)
                    assertTrue(exams.value.isEmpty())
                }
            }

            val rooms = ZfRoomParser.parseChecked(payload)
            when (rooms) {
                is ZfRowsResult.Failure -> throw AssertionError("rooms failed: ${rooms.message}")
                is ZfRowsResult.Data -> {
                    assertTrue(rooms.explicitRows)
                    assertTrue(rooms.value.isEmpty())
                }
            }
        }

    @Test
    fun `schedule parser round trips a generated course row and collapses duplicate import rows`() =
        forAll(
            Arb.int(1..9999).map { "课程$it" },
            Arb.int(1..7),
            Arb.int(1 until (1 shl 8)).map { mask -> (1..8).filter { mask and (1 shl (it - 1)) != 0 } },
            Arb.int(1..((1 shl 30) - 1)).map { mask -> (1..30).filter { mask and (1 shl (it - 1)) != 0 }.toSet() },
        ) { name, day, sections, weeks ->
            val row = """{"kcmc":"$name","xm":"李老师","cdmc":"A101","xqj":"$day","jcs":"${sections.joinToString(",")}","zcd":"${weeks.joinToString(",")}"}"""
            val raw = """{"kbList":[$row,$row]}"""
            val checked = ZfScheduleParser.parseChecked(raw)
            val parsed = when (checked) {
                is ZfRowsResult.Failure -> throw AssertionError(checked.message)
                is ZfRowsResult.Data -> {
                    assertTrue(checked.explicitRows)
                    checked.value
                }
            }
            assertEquals(
                listOf(KbEntry(name = name, teacher = "李老师", room = "A101", day = day, sections = sections, weeks = weeks)),
                parsed,
            )
        }

    // ---------- 周次/单双周/非连续周 ----------

    @Test
    fun `week spec range and parity agree with arithmetic for both bounds orders`() =
        forAll(
            Arb.int(1..30),
            Arb.int(1..30),
            Arb.int(0..2),
        ) { from, to, parityIndex ->
            val parity = listOf(WeeksSpec.Parity.ALL, WeeksSpec.Parity.ODD, WeeksSpec.Parity.EVEN)[parityIndex]
            val lo = minOf(from, to)
            val hi = maxOf(from, to)
            val expected = (lo..hi).filter { week ->
                when (parity) {
                    WeeksSpec.Parity.ALL -> true
                    WeeksSpec.Parity.ODD -> week % 2 == 1
                    WeeksSpec.Parity.EVEN -> week % 2 == 0
                }
            }.toSortedSet()
            val spec = WeeksSpec.Spec(from, to, parity)
            assertEquals(expected, spec.weeks())
            assertEquals(expected, WeeksSpec.Spec(to, from, parity).weeks())
            assertEquals(expected, WeeksSpec.range(from, to, parity))
            assertEquals(expected, WeeksSpec.filterParity((lo..hi), parity))
        }

    @Test
    fun `editor spec round trip preserves every non empty week subset including sparse holes`() =
        forAll(
            Arb.int(1..((1 shl 30) - 1)),
            Arb.int(1..40),
        ) { mask, totalWeeks ->
            val weeks = (1..30).filter { mask and (1 shl (it - 1)) != 0 }.toSortedSet()
            val spec = WeeksSpec.from(weeks, totalWeeks)
            assertEquals(weeks, spec.weeks())
            assertEquals(weeks, WeeksSpec.from(spec.weeks(), totalWeeks).weeks())
            // 总周数只用于空周次默认范围，不能截断已存在的周次；非法周边界也不得泄漏。
            assertEquals(weeks, WeeksSpec.normalize(weeks + setOf(-1, 0, 31)))
            assertEquals(weeks, ZfScheduleParser.expandWeeks(weeks.joinToString(",")))
        }

    @Test
    fun `zf compact week encoding treats long bitstrings as bits and short digits as week pairs`() =
        forAll(Arb.int(0..((1 shl 30) - 1))) { mask ->
            val expected = (1..30).filter { mask and (1 shl (it - 1)) != 0 }.toSortedSet()
            val binary = (0 until 30).joinToString("") { index ->
                if (mask and (1 shl index) != 0) "1" else "0"
            }
            assertEquals(expected, ZfScheduleParser.expandWeeks(binary))
            assertEquals(setOf(10, 11), ZfScheduleParser.expandWeeks("1011"))
            assertEquals(listOf(1, 2, 3, 4, 5, 6), ZfScheduleParser.expandInts("0102,03-06"))
        }

    @Test
    fun `session expansion follows normalized weeks and real dates at teaching week boundaries`() =
        forAll(
            Arb.int(0..20),
            Arb.int(1..7),
            Arb.int(0 until (1 shl 12)).map { mask -> (1..12).filter { mask and (1 shl (it - 1)) != 0 }.toSet() },
            Arb.int(1 until (1 shl 4)).map { mask -> (1..4).filter { mask and (1 shl (it - 1)) != 0 } },
        ) { week, day, weeks, sections ->
            val semester = Semester(
                id = 1L,
                name = "2026-2027",
                term = 1,
                startDate = "2026-09-07",
                totalWeeks = 18,
                isActive = true,
            )
            val course = Course(id = 1L, name = "属性课", day = day, sections = sections, weeks = weeks)
            val timeTable = ScheduleDefaults.defaultTimeTable()
            val expectedPresent = week in 1..18 && (weeks.isEmpty() || week in weeks)
            val session = SessionExpander.sessionOf(course, semester, week, timeTable)
            if (!expectedPresent) {
                assertNull("week=$week weeks=$weeks day=$day", session)
            } else {
                assertNotNull(session)
                val expectedDate = WeekCalculator.dateOf(semester, week, day)
                assertEquals(expectedDate, session!!.date)
                assertEquals(week, session.weekIndex)
                assertEquals(sections.sorted(), session.sections)
                assertEquals(week, WeekCalculator.weekOf(semester, session.date))
            }
            if (week in 1..18) {
                val date = WeekCalculator.dateOf(semester, week, day)!!
                val onDate = SessionExpander.sessionsOn(listOf(course), semester, date, timeTable)
                val inWeek = SessionExpander.sessionsInWeek(listOf(course), semester, week, timeTable)
                assertEquals(inWeek.filter { it.day == day }, onDate)
                assertEquals(if (expectedPresent) 1 else 0, onDate.size)
            } else if (week in 19..20) {
                assertNull(WeekCalculator.dateOf(semester, week, day)?.let {
                    SessionExpander.sessionsOn(listOf(course), semester, it, timeTable).firstOrNull()
                })
            }
        }

    // ---------- 时间/日期格式与固定校园时区 ----------

    @Test
    fun `time and date parsers round trip valid values and reject impossible ones`() =
        forAll(
            Arb.int(0..25),
            Arb.int(0..70),
            Arb.int(0 until 365 * 100),
        ) { hour, minute, dayIndex ->
            val formatted = "%02d:%02d".format(hour, minute)
            if (hour in 0..23 && minute in 0..59) {
                assertEquals(LocalTime.of(hour, minute), TimeSlot.parseHm(formatted))
                assertEquals(LocalTime.of(hour, minute), TimeSlot.parseHm(" $hour:${"%02d".format(minute)} "))
            } else {
                assertNull("impossible time $formatted", TimeSlot.parseHm(formatted))
            }
            val date = LocalDate.of(2000, 1, 1).plusDays(dayIndex.toLong())
            assertEquals(date, TimeTable.parseDate(date.toString()))
            assertEquals(
                date.toString(),
                ZfExamParser.extractDateIso("${date.year}年${date.monthValue}月${date.dayOfMonth}日 09:00-11:00"),
            )
            assertEquals(
                date.toString(),
                ZfExamParser.extractDateIso("${date.year}/${date.monthValue}/${date.dayOfMonth} 09:00"),
            )
            assertNull(TimeTable.parseDate("${date.year}-02-30"))
            assertNull(TimeSlot.parseHm("24:00"))
            assertNull(TimeSlot.parseHm("12:60"))
        }

    @Test
    fun `campus clock keeps a fixed Shanghai offset across the whole year`() =
        forAll(Arb.int(0..364)) { dayOffset ->
            val date = LocalDate.of(2026, 1, 1).plusDays(dayOffset.toLong())
            val noon = date.atTime(12, 0).atZone(CampusTime.ZONE)
            assertEquals("Asia/Shanghai", CampusTime.ZONE.id)
            assertEquals(8 * 3600, noon.offset.totalSeconds)
            assertEquals(noon.toLocalDateTime(), noon.toInstant().atZone(CampusTime.ZONE).toLocalDateTime())
        }

    // ---------- 成绩去重、统计、缓存写入 ----------

    @Test
    fun `grade effective selection keeps one highest passing attempt per course without touching raw rows`() =
        forAll(
            Arb.int(1..4),
            Arb.int(0..60),
            Arb.boolean(),
        ) { count, base, useCode ->
            val attempts = (0 until count).map { index ->
                val score = 40 + index * 10 + (base % 7)
                ZfGrade(
                    name = "高等数学",
                    code = if (useCode) "C001" else "",
                    teacher = "老师$index",
                    scoreText = score.toString(),
                    score = score.toDouble(),
                    credit = 2.0,
                    examType = listOf("正常考试", "补考", "重修")[index % 3],
                )
            }
            val snapshot = attempts.toList()
            val effective = ZfGradeSyncPolicy.effectiveGrades(attempts)
            val best = attempts.maxByOrNull { it.score!! }!!
            assertEquals(listOf(best), effective)
            assertEquals(snapshot, attempts)

            val stats = ZfGradeSyncPolicy.stats(attempts)
            val passed = best.score!! >= 60.0
            assertEquals(1, stats.count)
            assertEquals(2.0, stats.creditTotal, 1e-9)
            assertEquals(if (passed) 2.0 else 0.0, stats.creditEarned, 1e-9)
            assertEquals(if (passed) 0 else 1, stats.failedCount)
            assertEquals(0, stats.unknownCount)
            assertEquals(round2(best.score!!), stats.weightedAvg!!, 1e-9)
        }

    @Test
    fun `grade stats stay credit weighted and ignore missing credits scores and points per row`() =
        forAll(
            Arb.int(0..63),
            Arb.int(0..511),
            Arb.int(0..63),
            Arb.int(0..100),
        ) { stateMask, creditMask, gpMask, seed ->
            val credits = listOf<Double?>(null, -1.0, 0.0, 1.0, 2.0, 3.5, 4.0, 0.0)
            val gradePoints = listOf<Double?>(null, 0.0, 3.2, 4.0)
            val grades = (0 until 3).map { index ->
                val state = (stateMask shr (2 * index)) and 3
                val numeric = (seed * 7 + index * 23) % 101
                val (text, score) = when (state) {
                    0 -> numeric.toString() to numeric.toDouble()
                    1 -> "优秀" to null
                    2 -> "缺考" to null
                    else -> "不及格" to null
                }
                ZfGrade(
                    name = "课程$index",
                    code = "C$index",
                    scoreText = text,
                    score = score,
                    gradePoint = gradePoints[(gpMask shr (2 * index)) and 3],
                    credit = credits[(creditMask shr (3 * index)) and 7],
                )
            }
            assertEquals(grades, ZfGradeSyncPolicy.effectiveGrades(grades))
            val stats = ZfGradeSyncPolicy.stats(grades)
            var creditTotal = 0.0
            var creditEarned = 0.0
            var failed = 0
            var unknown = 0
            var weightedSum = 0.0
            var weightedCredit = 0.0
            var gpSum = 0.0
            var gpCredit = 0.0
            grades.forEach { grade ->
                val credit = (grade.credit ?: 0.0).coerceAtLeast(0.0)
                creditTotal += credit
                when (grade.passed) {
                    true -> creditEarned += credit
                    false -> failed += 1
                    null -> unknown += 1
                }
                val score = grade.score ?: GradeScale.estimatedScore(grade.scoreText)
                if (score != null && credit > 0) {
                    weightedSum += score * credit
                    weightedCredit += credit
                }
                val gp = grade.gradePoint
                if (gp != null && credit > 0) {
                    gpSum += gp * credit
                    gpCredit += credit
                }
            }
            assertEquals(3, stats.count)
            assertEquals(round1(creditTotal), stats.creditTotal, 1e-9)
            assertEquals(round1(creditEarned), stats.creditEarned, 1e-9)
            assertEquals(failed, stats.failedCount)
            assertEquals(unknown, stats.unknownCount)
            assertTrue(stats.creditEarned <= stats.creditTotal)
            assertTrue(stats.creditEarned >= 0.0)
            if (weightedCredit > 0) {
                assertEquals(round2(weightedSum / weightedCredit), stats.weightedAvg!!, 1e-9)
                assertTrue(stats.weightedAvg!! in 0.0..100.0)
            } else {
                assertNull(stats.weightedAvg)
            }
            if (gpCredit > 0) {
                assertEquals(round2(gpSum / gpCredit), stats.gpa!!, 1e-9)
            } else {
                assertNull(stats.gpa)
            }
        }

    @Test
    fun `grade cache plan canonicalizes legacy term aliases and never drops or duplicates raw rows`() =
        forAll(
            Arb.int(2024..2025),
            Arb.int(0..9),
            Arb.int(2024..2025),
            Arb.int(0..9),
        ) { xnmA, aliasA, xnmB, aliasB ->
            val aliases = listOf("3", "1", "第一学期", "第1学期", "12", "2", "第二学期", "16", "3学期", "第三学期")
            val grades = listOf(
                ZfGrade(name = "课程A", code = "A", scoreText = "80", score = 80.0, xnm = xnmA.toString(), xqm = aliases[aliasA]),
                ZfGrade(name = "课程B", code = "B", scoreText = "90", score = 90.0, xnm = xnmB.toString(), xqm = aliases[aliasB]),
            )
            val plan = ZfGradeSyncPolicy.planAllCaches(grades, 123L)
            assertEquals("grades__", plan.first().first)
            assertEquals("grades_latest", plan.last().first)
            assertEquals(grades, plan.first().second.grades)
            assertEquals(grades, plan.last().second.grades)
            val termEntries = plan.subList(1, plan.size - 1)
            val expectedKeys = grades.map { grade ->
                "grades_${grade.xnm}_${ZfGradeParser.normalizeXqm(grade.xqm)}"
            }.distinct()
            assertEquals(expectedKeys, termEntries.map { it.first })
            assertEquals(expectedKeys.size, termEntries.map { it.first }.toSet().size)
            termEntries.forEach { (key, snapshot) ->
                assertTrue(snapshot.xqm in setOf("3", "12", "16"))
                assertEquals("grades_${snapshot.xnm}_${snapshot.xqm}", key)
                assertEquals(
                    grades.filter {
                        it.xnm == snapshot.xnm && ZfGradeParser.normalizeXqm(it.xqm) == snapshot.xqm
                    },
                    snapshot.grades,
                )
            }

            val target = ZfSemesterOption("2025", aliases[aliasA])
            val canonical = ZfGradeParser.normalizeXqm(aliases[aliasA])!!
            assertEquals("grades_2025_$canonical", ZfGradeSyncPolicy.cacheKey(target))
            val selected = ZfGradeSyncPolicy.planSelectedCaches(target, grades)
            assertEquals(listOf("grades_2025_$canonical", "grades_latest"), selected.map { it.first })
            assertEquals("2025", selected.first().second.xnm)
            assertEquals(canonical, selected.first().second.xqm)
            assertEquals(grades, selected.last().second.grades)
            assertEquals(selected, ZfGradeSyncPolicy.planFallbackCache(target, grades))
            assertEquals(ZfSemesterOption.ALL, ZfGradeSyncPolicy.canonicalSemester(ZfSemesterOption("", "")))
        }

    @Test
    fun `grade cache committer rolls back every written key and timestamp when any later write fails`() =
        forAll(Arb.int(0..3), Arb.int(0..15)) { failAt, existingMask ->
            val keys = (0..3).map { "k$it" }
            val before = linkedMapOf<String, Pair<GradeSnapshot, Long>>()
            keys.forEachIndexed { index, key ->
                if (existingMask and (1 shl index) != 0) {
                    before[key] = GradeSnapshot(
                        "2025",
                        "3",
                        listOf(ZfGrade(name = "旧课$index", code = "C$index", scoreText = "${50 + index}", score = (50 + index).toDouble())),
                    ) to (100L + index)
                }
            }
            val store = before.toMutableMap()
            val plan = keys.mapIndexed { index, key ->
                key to GradeSnapshot(
                    "2025",
                    "3",
                    listOf(ZfGrade(name = "新课$index", code = "C$index", scoreText = "${90 + index}", score = (90 + index).toDouble())),
                )
            }
            val committer = GradeCacheCommitter(
                read = { key -> store[key]?.let { GradeCacheCommitter.CachedGradeSnapshot(it.first, it.second) } },
                write = { key, snapshot, now ->
                    if (key == keys[failAt]) throw IOException("write failed at $key")
                    store[key] = snapshot to now
                },
                remove = { key ->
                    store.remove(key)
                    Unit
                },
            )
            val result = committer.commit(plan, 999L)
            assertTrue("commit must fail at ${keys[failAt]}", result.isFailure)
            assertEquals("all previously existing keys must be restored with their old timestamps", before, store)
            assertTrue(store.values.none { it.second == 999L })
        }

    // ---------- 同步目标/学期归属/账号隔离 ----------

    @Test
    fun `new semester reconcile never activates target or mutates existing semesters and only trusts matching calendar`() =
        forAll(
            Arb.int(2024..2025),
            Arb.int(0..1),
            Arb.int(0..2),
            Arb.int(0..4),
        ) { oldYear, oldTermIndex, codeIndex, calendarKind ->
            val oldTerm = oldTermIndex + 1
            val oldActive = Semester(
                id = 1L,
                name = "$oldYear-${oldYear + 1}",
                term = oldTerm,
                startDate = "$oldYear-09-01",
                totalWeeks = 18,
                isActive = true,
            )
            val newYear = oldYear + 1
            val codes = listOf("3", "12", "16")
            val code = codes[codeIndex]
            val target = ZfSyncPolicy.resolveTarget("$newYear-${newYear + 1}" to code, oldActive, newYear)
            val calendar = when (calendarKind) {
                0 -> null
                1 -> ZfCalendarInfo("$newYear", code, "$newYear-09-07", "", 19)
                2 -> ZfCalendarInfo("$oldYear", Semester.xqmBitFromTerm(oldTerm).toString(), "2020-01-01", "", 10)
                3 -> ZfCalendarInfo("$newYear", code, "2026-02-30", "", 99)
                else -> ZfCalendarInfo("", "", "2020-01-01", "", 10)
            }
            val other = Semester(id = 2L, name = "2023-2024", term = 1, startDate = "2023-09-01", totalWeeks = 18, isActive = false)
            val existing = listOf(oldActive, other)
            val plan = ZfSyncPolicy.reconcile(existing, oldActive, target, calendar, LocalDate.of(2026, 8, 20))

            assertTrue(plan.isNew)
            assertTrue(plan.changed)
            assertEquals(0L, plan.semester.id)
            assertEquals(target.name, plan.semester.name)
            assertEquals(target.term, plan.semester.term)
            assertEquals("$newYear-${newYear + 1}", plan.semester.name)
            assertFalse("new semester sync must not steal active flag", plan.semester.isActive)
            assertEquals(listOf(oldActive, other), existing)

            val usable = calendarKind == 1
            val defaultStart = if (target.term == 1) "$newYear-09-01" else "${newYear + 1}-03-02"
            assertEquals(if (usable) "$newYear-09-07" else defaultStart, plan.semester.startDate)
            assertEquals(if (usable) 19 else 18, plan.semester.totalWeeks)
        }

    @Test
    fun `existing target reconcile preserves active ownership and ignores foreign or invalid calendars`() =
        forAll(
            Arb.int(0..2),
            Arb.int(0..3),
            Arb.int(0..30),
            Arb.int(1..30),
        ) { scenario, calKind, startOffset, calendarWeeks ->
            val oldActive = Semester(
                id = 1L,
                name = "2024-2025",
                term = 2,
                startDate = "2025-02-24",
                totalWeeks = 18,
                isActive = scenario != 2,
            )
            val target = if (scenario == 0) {
                ZfSyncTarget(xnm = "2024", xqm = "12", name = "2024-2025", term = 2)
            } else {
                ZfSyncTarget(xnm = "2025", xqm = "3", name = "2025-2026", term = 1)
            }
            val targetSemester = if (scenario == 0) {
                oldActive
            } else {
                Semester(
                    id = 2L,
                    name = target.name,
                    term = target.term,
                    startDate = "2025-09-01",
                    totalWeeks = 18,
                    isActive = scenario == 2,
                )
            }
            val existing = if (scenario == 0) listOf(oldActive) else listOf(oldActive, targetSemester)
            val active = if (scenario == 2) targetSemester else oldActive
            val validStart = LocalDate.of(2025, 9, 1).plusDays(startOffset.toLong()).toString()
            val calendar = when (calKind) {
                0 -> null
                1 -> ZfCalendarInfo(target.xnm, target.xqm, validStart, "", calendarWeeks)
                2 -> ZfCalendarInfo("2099", "3", "2099-09-07", "", 20)
                else -> ZfCalendarInfo(target.xnm, target.xqm, "not-a-date", "", 99)
            }
            val plan = ZfSyncPolicy.reconcile(existing, active, target, calendar, LocalDate.of(2026, 8, 20))

            assertFalse(plan.isNew)
            assertEquals(targetSemester.id, plan.semester.id)
            assertEquals(targetSemester.name, plan.semester.name)
            assertEquals(targetSemester.term, plan.semester.term)
            val usable = calKind == 1
            assertEquals(if (usable) validStart else targetSemester.startDate, plan.semester.startDate)
            assertEquals(if (usable) calendarWeeks else targetSemester.totalWeeks, plan.semester.totalWeeks)
            val expectedActive = scenario == 0 || scenario == 2
            assertEquals(expectedActive, plan.semester.isActive)
            assertEquals(plan.semester != targetSemester, plan.changed)
            if (scenario == 1) {
                assertFalse(plan.semester.isActive)
            }
        }

    @Test
    fun `resolve target always prefers recognizable live term and falls back to active semester without mutating it`() =
        forAll(
            Arb.int(2024..2028),
            Arb.int(0..9),
            Arb.int(2023..2025),
        ) { liveYear, aliasIndex, activeYear ->
            val aliases = listOf("3", "1", "第一学期", "第1学期", "12", "2", "第二学期", "16", "3学期", "第三学期")
            val canonical = listOf("3", "3", "3", "3", "12", "12", "12", "16", "16", "16")
            val active = Semester(
                id = 1L,
                name = "$activeYear-${activeYear + 1}",
                term = (aliasIndex % 2) + 1,
                startDate = "$activeYear-09-01",
                totalWeeks = 18,
                isActive = true,
            )
            val before = active.copy()
            val target = ZfSyncPolicy.resolveTarget("$liveYear-${liveYear + 1}" to aliases[aliasIndex], active, 1999)
            assertEquals(liveYear.toString(), target.xnm)
            assertEquals(canonical[aliasIndex], target.xqm)
            assertEquals("$liveYear-${liveYear + 1}", target.name)
            assertEquals(Semester.termFromXqmBit(canonical[aliasIndex].toInt()), target.term)
            assertEquals(before, active)

            val fallback = ZfSyncPolicy.resolveTarget(null, active, 1999)
            assertEquals(active.name, fallback.name)
            assertEquals(active.name.substringBefore('-'), fallback.xnm)
            assertEquals(Semester.xqmBitFromTerm(active.term).toString(), fallback.xqm)
            assertEquals(active.term, fallback.term)
            val invalid = ZfSyncPolicy.resolveTarget("abcd" to "9", active, 1999)
            assertEquals(fallback, invalid)
            assertEquals(before, active)
        }

    @Test
    fun `account owner is a deterministic lowercase sha256 of trimmed account and scopes every cache key`() =
        forAll(Arb.int(1..9999)) { accountNumber ->
            val account = "Student%04d".format(accountNumber)
            val info = AuthAccountInfo(
                initialized = true,
                casConnected = true,
                casAccountHint = account,
                zfConnected = true,
                zfAccountHint = account,
            )
            val owner = zfAccountOwner(info)!!
            val expected = MessageDigest.getInstance("SHA-256")
                .digest(account.lowercase().toByteArray(Charsets.UTF_8))
                .joinToString("") { byte ->
                    (byte.toInt() and 0xff).toString(16).padStart(2, '0')
                }
            assertEquals(expected, owner)
            assertTrue(Regex("^[0-9a-f]{64}$").matches(owner))
            assertEquals(owner, zfAccountOwner(info.copy(zfAccountHint = "  ${account.uppercase()}  ")))
            val other = zfAccountOwner(info.copy(zfAccountHint = "Other%04d".format(accountNumber)))!!
            assertNotEquals(owner, other)
            assertNull(zfAccountOwner(info.copy(zfConnected = false)))
            assertNull(zfAccountOwner(info.copy(zfAccountHint = "  ", casAccountHint = "")))
            val baseKey = "zf_official_calendar_v2"
            assertEquals("$baseKey#$owner", ownerScopedKey(baseKey, owner))
            assertNotEquals(ownerScopedKey(baseKey, owner), ownerScopedKey(baseKey, other))
        }

    // ---------- 教室预约 ----------

    @Test
    fun `classroom booking masks and both field families agree with request and reject unsafe input`() =
        forAll(
            Arb.int(1..10_000),
            Arb.int(1..30),
            Arb.int(1..7),
            Arb.int(1..((1 shl 20) - 1)),
        ) { seed, week, day, sectionMask ->
            val context = ZfClassroomBookingContext(
                xnm = "2026",
                xqm = "3",
                campusCode = "01",
                applicantId = "20260001",
                applicantDisplayName = "测试同学",
                contactPhone = "13800138000",
                collegeId = "0187",
                borrowType = "活动类",
            )
            val sections = (1..20).filter { sectionMask and (1 shl (it - 1)) != 0 }
            val reason = " 主题${seed % 90 + 1} "
            val audience = " 对象${seed % 50 + 1} "
            val requestCampus = if (seed % 2 == 0) "" else "09"
            val roomId = "room-${seed % 1000}"
            val request = ZfClassroomBookingRequest(
                roomId = roomId,
                xnm = context.xnm,
                xqm = context.xqm,
                campusCode = requestCampus,
                week = week,
                dayOfWeek = day,
                sections = sections + sections.first(),
                reason = reason,
                audience = audience,
            )
            val fields = ZfClassroomBookingParser.buildSubmitFields(context, request)
            val weekMask = (1L shl (week - 1)).toString()
            val sectionBits = sections.sumOf { 1L shl (it - 1) }.toString()
            val expectedCampus = if (requestCampus.isBlank()) context.campusCode else requestCampus
            assertEquals(weekMask, fields["cdyyModel.zcd"])
            assertEquals(weekMask, fields["zcd_fc"])
            assertEquals(sectionBits, fields["cdyyModel.jcd"])
            assertEquals(sectionBits, fields["jcd_fc"])
            assertEquals(sectionBits, fields["jcd_fc_jyrq"])
            assertEquals(day.toString(), fields["cdyyModel.xqj"])
            assertEquals(day.toString(), fields["xqj_fc"])
            assertEquals(expectedCampus, fields["cdyyModel.xqh_id"])
            assertEquals(expectedCampus, fields["xqh_id_fc"])
            assertEquals(reason.trim(), fields["cdyyModel.jyly"])
            assertEquals(reason.trim(), fields["jyly"])
            assertEquals(audience.trim(), fields["cdyyModel.sydx"])
            assertEquals(audience.trim(), fields["sydx"])
            assertEquals("1", fields["cdyyModel.sqzt"])
            assertEquals("0", fields["cdyyModel.jyfs"])
            assertEquals("1", fields["xzfs"])
            assertEquals(context.xnm, fields["xnm_fc"])
            assertEquals(context.xqm, fields["xqm_fc"])
            assertEquals(context.applicantId, fields["syrxh_id"])
            assertEquals(context.applicantDisplayName, fields["xsxm"])
            assertEquals(context.contactPhone, fields["cdyyModel.lxdh"])
            assertEquals(context.contactPhone, fields["lxdh"])
            assertEquals(context.collegeId, fields["jg_id"])
            assertEquals(context.borrowType, fields["cdyyModel.cdjylx"])
            assertEquals(roomId, fields["cdyyModel.cdList[0]"])

            val invalid = when (seed % 5) {
                0 -> request.copy(week = if (week == 30) 0 else 31)
                1 -> request.copy(dayOfWeek = 0)
                2 -> request.copy(sections = listOf(0, 21))
                3 -> request.copy(roomId = "bad room;drop")
                else -> request.copy(xnm = "1999")
            }
            val error = runCatching { ZfClassroomBookingParser.buildSubmitFields(context, invalid) }.exceptionOrNull()
            assertTrue("invalid request must be rejected: $invalid", error is IllegalArgumentException)
        }

    // ---------- 提醒稳定性 ----------

    @Test
    fun `reminder planner emits only future valid triggers with unique stable codes in deterministic order`() =
        forAll(
            Arb.long(0L..1_000_000L),
            Arb.long(0L..2_000_000L),
            Arb.int(0..255),
        ) { nowMs, leadMs, shape ->
            val offsets = longArrayOf(-1L, 0L, 1_000L, 60_000L)
            val sessions = mutableListOf<ClassWidgetSession>()
            for (index in 3 downTo 0) {
                if (shape and (1 shl index) == 0) continue
                val start = nowMs + leadMs + offsets[index]
                val invalidEnd = shape and (1 shl (4 + index)) != 0
                val end = if (invalidEnd) start - 1 else start + 45 * 60_000L
                sessions += ClassWidgetSession(
                    courseId = (index + 1).toLong(),
                    courseName = "课程$index",
                    room = "教学楼 A10$index",
                    startEpochMs = start,
                    endEpochMs = end,
                    sectionLabel = "1-2",
                )
            }
            val planned = ClassReminderPlanner.plan(sessions, nowMs, leadMs)
            val expectedSessions = sessions
                .filter { it.startEpochMs > nowMs && it.endEpochMs > it.startEpochMs }
                .filter { it.startEpochMs - leadMs > nowMs }
                .sortedWith(
                    compareBy<ClassWidgetSession> { it.startEpochMs }
                        .thenBy { it.courseId }
                        .thenBy { it.endEpochMs }
                        .thenBy { it.courseName }
                        .thenBy { it.room }
                        .thenBy { it.sectionLabel },
                )
            assertEquals(expectedSessions, planned.map { it.session })
            planned.forEachIndexed { index, reminder ->
                assertEquals(20_000 + index, reminder.requestCode)
                assertEquals(reminder.session.startEpochMs - leadMs, reminder.triggerAtMs)
                assertTrue(reminder.triggerAtMs > nowMs)
                assertTrue(reminder.session.endEpochMs > reminder.session.startEpochMs)
            }
            assertEquals(planned.size, planned.map { it.requestCode }.toSet().size)
            assertEquals(planned, ClassReminderPlanner.plan(sessions.reversed(), nowMs, leadMs))
        }

    // ---------- 教室状态、首页策略、主题与文本排版 ----------

    @Test
    fun `room free-state handles negation and modern rows without explicit status remain free and deduped`() =
        forAll(Arb.int(1..9999), Arb.boolean()) { number, explicitStatus ->
            val roomName = "A${100 + number}"
            val row = if (explicitStatus) {
                """{"cdmc":"$roomName","xqmc":"本部","jxlmc":"一号楼","syzt":"不可用"}"""
            } else {
                """{"cdmc":"$roomName","lh":"实训楼","xqmc":"主校区","zws":"${number % 90 + 1}","cdlbmc":"多媒体教室"}"""
            }
            val raw = """{"rows":[$row,$row]}"""
            val rooms = ZfRoomParser.parseChecked(raw)
            val entries = when (rooms) {
                is ZfRowsResult.Failure -> throw AssertionError(rooms.message)
                is ZfRowsResult.Data -> rooms.value
            }
            assertEquals(1, entries.size)
            val room = entries.single()
            assertEquals(roomName, room.name)
            if (explicitStatus) {
                assertEquals("不可用", room.statusText)
                assertEquals(false, ZfRoomParser.isFree(room.statusText))
            } else {
                assertEquals(true, ZfRoomParser.isFree(room.statusText))
                assertTrue(room.statusText.contains("座"))
                assertEquals("主校区 · 实训楼", room.building)
            }
            listOf("空闲", "未占用", "无人", "空教室", "可用", "空闲（可用）").forEach {
                assertEquals("positive status=$it", true, ZfRoomParser.isFree(it))
            }
            listOf("不可用", "已占用", "占用", "上课", "有课", "已借", "维修中").forEach {
                assertEquals("negative status=$it", false, ZfRoomParser.isFree(it))
            }
            assertNull(ZfRoomParser.isFree("状态未知"))
            assertNull(ZfRoomParser.isFree("   "))
        }

    @Test
    fun `home empty card shows real course regardless of dismissal and hides empty state only for today after prefs load`() =
        forAll(Arb.boolean(), Arb.boolean(), Arb.boolean(), Arb.boolean()) { hasOngoing, hasNext, prefsLoaded, dismissedToday ->
            val session = com.japt.pocket.v2.domain.schedule.CourseSession(
                course = Course(name = "Android 开发", day = 1, sections = listOf(1, 2), weeks = setOf(1)),
                date = LocalDate.of(2026, 12, 20),
                weekIndex = 1,
                sections = listOf(1, 2),
            )
            val focus = HomeCourseFocus(
                ongoing = if (hasOngoing) session else null,
                next = if (hasNext) session else null,
                todaySessions = if (hasOngoing) listOf(session) else emptyList(),
                totalTodayCount = if (hasOngoing) 1 else 0,
                hasAnyCourseInSemester = hasOngoing || hasNext,
            )
            val today = "2026-12-20"
            val dismissedDate = if (dismissedToday) today else "2026-12-19"
            val featured = hasOngoing || hasNext
            assertEquals(featured, HomeCourseEmptyCardPolicy.hasFeaturedCourse(focus))
            assertEquals(!featured, HomeCourseEmptyCardPolicy.isDismissibleEmptyState(focus))
            assertEquals(
                featured || (prefsLoaded && !dismissedToday),
                HomeCourseEmptyCardPolicy.shouldShowCard(focus, prefsLoaded, dismissedDate, today),
            )
        }

    @Test
    fun `home banner weights stay normalized and move monotonically through dawn and nightfall`() =
        forAll(
            Arb.int(0..1350),
            Arb.int(0..60),
            Arb.int(0..59),
        ) { minute, deltaMinutes, second ->
            val first = HomeTimeTheme.resolve(LocalTime.of(minute / 60, minute % 60, second))
            val laterMinute = minute + deltaMinutes
            val secondVisual = HomeTimeTheme.resolve(LocalTime.of(laterMinute / 60, laterMinute % 60, second))
            assertEquals(1f, first.dayWeight + first.nightWeight, 1e-4f)
            assertTrue(first.dayWeight in 0f..1f && first.nightWeight in 0f..1f)
            assertEquals(first.nightWeight > first.dayWeight, first.period == HomeBannerPeriod.NIGHT)
            if (minute < 4 * 60 + 40 || minute >= 19 * 60 + 10) {
                assertEquals(HomeBannerPeriod.NIGHT, first.period)
                assertEquals(0f, first.dayWeight, 1e-6f)
            }
            if (minute in (6 * 60 + 20) until (18 * 60 + 20)) {
                assertEquals(HomeBannerPeriod.DAY, first.period)
                assertEquals(1f, first.dayWeight, 1e-6f)
            }
            if (minute >= 4 * 60 + 40 && laterMinute <= 6 * 60 + 20) {
                assertTrue("dawn must not go backwards at $minute+$deltaMinutes", first.dayWeight <= secondVisual.dayWeight + 1e-5f)
            }
            if (minute >= 18 * 60 + 20 && laterMinute <= 19 * 60 + 10) {
                assertTrue("nightfall must not brighten at $minute+$deltaMinutes", first.dayWeight >= secondVisual.dayWeight - 1e-5f)
            }
            val palette = first.palette
            assertEquals(1f, palette.content.alpha, 0f)
            assertTrue(palette.glass.alpha in 0.1f..0.9f)
            assertTrue(palette.glassStrong.alpha > palette.glass.alpha)
        }

    @Test
    fun `academic schedule text adds only joiners and protects every weekday occurrence in arbitrary text`() =
        forAll(Arb.int(0..13), Arb.int(0..13), Arb.int(0..4)) { firstIndex, secondIndex, separatorIndex ->
            val tokens = listOf(
                "星期一", "星期三", "星期五", "星期六", "星期日", "星期天",
                "期五", "星期", "第1-2节", "（单周）", "A101", "，", " ", "\n",
            )
            val separators = listOf("", "，", "；", " ", "\n")
            val raw = tokens[firstIndex] + separators[separatorIndex] + tokens[secondIndex]
            val formatted = formatCourseScheduleText(raw)
            assertEquals("only U+2060 may be added", raw, formatted.replace("\u2060", ""))
            // formatCourseScheduleText 的契约：整段文本没有“星”时原样返回（“期五”不是星期词）；
            // 只要出现“星”，才逐个保护其后的星期词与所有“期X”断点。
            val hasStar = raw.indexOf('星') >= 0
            if (!hasStar) assertEquals("text without 星 must stay unchanged", raw, formatted)
            var expectedJoiners = 0
            if (hasStar) {
                for (index in raw.indices) {
                    if (index == raw.lastIndex) continue
                    val current = raw[index]
                    val next = raw[index + 1]
                    if (current == '星' && next == '期' && index + 2 <= raw.lastIndex && raw[index + 2] in "一二三四五六日天") {
                        expectedJoiners += 1
                    } else if (current == '期' && next in "一二三四五六日天") {
                        expectedJoiners += 1
                    }
                }
            }
            assertEquals(expectedJoiners, formatted.count { it == '\u2060' })
            Regex("星期[一二三四五六日天]").findAll(raw).forEach { match ->
                assertTrue(
                    "weekday ${match.value} must be protected inside $raw",
                    formatted.contains("星\u2060期\u2060${match.value.last()}"),
                )
            }
        }

    private fun round1(value: Double): Double = Math.round(value * 10.0) / 10.0

    private fun round2(value: Double): Double = Math.round(value * 100.0) / 100.0
}
