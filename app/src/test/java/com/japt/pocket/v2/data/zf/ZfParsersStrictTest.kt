package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.time.CampusTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone

class ZfParsersStrictTest {

    private fun <T> dataOf(result: ZfRowsResult<T>): ZfRowsResult.Data<T> =
        result as? ZfRowsResult.Data<T> ?: throw AssertionError("expected Data but was $result")

    private fun assertFailure(result: ZfRowsResult<*>) {
        assertTrue("expected Failure but was $result", result is ZfRowsResult.Failure)
    }

    private inline fun <reified T : Throwable> expectThrows(block: () -> Unit): T {
        var thrown: Throwable? = null
        try {
            block()
        } catch (t: Throwable) {
            thrown = t
        }
        val actual = thrown ?: throw AssertionError("expected ${T::class.java.simpleName} but nothing was thrown")
        if (actual is T) return actual
        throw AssertionError("expected ${T::class.java.simpleName} but got $actual", actual)
    }

    // ---------- 成绩 ----------

    @Test
    fun gradesBlankNonJsonAndHtmlAreFailuresNotEmptyResults() {
        assertFailure(ZfGradeParser.parseChecked(""))
        assertFailure(ZfGradeParser.parseChecked("   "))
        assertFailure(ZfGradeParser.parseChecked("<html><body>login</body></html>"))
        assertFailure(ZfGradeParser.parseChecked("null"))
        assertFailure(ZfGradeParser.parseChecked("{\"success\":true}"))
    }

    @Test
    fun gradesBusinessFailureWinsEvenWhenRowsArePresent() {
        val result = ZfGradeParser.parseChecked(
            """{"success":false,"message":"会话已失效，请重新登录","rows":[{"kcmc":"高等数学","bfzcj":"90"}]}""",
        )
        val failure = result as? ZfRowsResult.Failure ?: throw AssertionError("expected Failure but was $result")
        assertEquals("会话已失效，请重新登录", failure.message)
        val codeFailure = ZfGradeParser.parseChecked("""{"code":"500","msg":"系统繁忙","total":0}""")
        assertTrue((codeFailure as? ZfRowsResult.Failure)?.message?.contains("系统繁忙") == true)
    }

    @Test
    fun explicitEmptyGradesIsRealEmptyButUnknownRowsAreMalformed() {
        val empty = dataOf(ZfGradeParser.parseChecked("""{"code":"0","rows":[]}"""))
        assertTrue(empty.explicitRows)
        assertTrue(empty.value.isEmpty())
        val totalZero = dataOf(ZfGradeParser.parseChecked("""{"success":true,"totalResult":0}"""))
        assertTrue(totalZero.value.isEmpty())
        assertFailure(ZfGradeParser.parseChecked("""{"code":"0","rows":[{"foo":"bar"}]}"""))
        val nestedEmpty = dataOf(ZfGradeParser.parseChecked("""{"success":true,"data":{"items":[]}}"""))
        assertTrue(nestedEmpty.value.isEmpty())
    }

    @Test
    fun gradeRowsKeepRetakeMakeupAndNormalLabelsSeparately() {
        val json = """
            {"success":true,"rows":[
              {"kcmc":"高等数学","kch":"C001","jsxm":"李老师","bfzcj":"78","jd":"2.8","xf":"3","ksxzmc":"重修","bz":"","xnm":"2025","xqm":"3"},
              {"kcmc":"高等数学","kch":"C001","jsxm":"李老师","bfzcj":"82","jd":"3.2","xf":"3","ksxzmc":"补考","xnm":"2025","xqm":"3"},
              {"kcmc":"大学英语","kch":"C002","jsxm":"王老师","bfzcj":"90","jd":"4.0","xf":"2","ksxzmc":"正常考试","xnm":"2025","xqm":"3"}
            ]}
        """.trimIndent()
        val grades = dataOf(ZfGradeParser.parseChecked(json)).value
        assertEquals(3, grades.size)
        val retake = grades.first { it.examType == "重修" }
        val makeup = grades.first { it.examType == "补考" }
        val normal = grades.first { it.examType == "正常考试" }
        assertTrue(retake.isRetake)
        assertTrue(retake.isRetakeCourse)
        assertFalse(retake.isMakeup)
        assertEquals("重修", retake.attemptLabel)
        assertTrue(makeup.isMakeup)
        assertFalse(makeup.isRetakeCourse)
        assertEquals("补考", makeup.attemptLabel)
        assertFalse(normal.isRetake)
        assertTrue(normal.isNormalAttempt)
        assertEquals("正常考试", normal.attemptLabel)
        assertEquals(78.0, retake.score!!, 0.0001)
        assertEquals(3.0, retake.credit!!, 0.0001)
        assertEquals("C001", retake.code)
        assertEquals("李老师", retake.teacher)

        val stats = ZfGradeParser.stats(grades)
        assertEquals("高数两条、英语一条，只按课程计一次", 2, stats.count)
        assertEquals(3, grades.size)
    }

    @Test
    fun normalizeXqmMapsOnlyKnownTermCodes() {
        assertEquals("3", ZfGradeParser.normalizeXqm("3"))
        assertEquals("3", ZfGradeParser.normalizeXqm("1"))
        assertEquals("3", ZfGradeParser.normalizeXqm("第一学期"))
        assertEquals("12", ZfGradeParser.normalizeXqm("12"))
        assertEquals("12", ZfGradeParser.normalizeXqm("2"))
        assertEquals("12", ZfGradeParser.normalizeXqm("第二学期"))
        assertEquals("16", ZfGradeParser.normalizeXqm("16"))
        assertEquals("16", ZfGradeParser.normalizeXqm("3学期"))
        assertNull(ZfGradeParser.normalizeXqm("9"))
        assertNull(ZfGradeParser.normalizeXqm("abc"))
    }

    // ---------- 考试 ----------

    @Test
    fun examsDistinguishRealEmptyFromBrokenOrFailedResponses() {
        val empty = dataOf(ZfExamParser.parseChecked("""{"success":true,"rows":[]}"""))
        assertTrue(empty.value.isEmpty())
        assertTrue(empty.explicitRows)
        assertFailure(ZfExamParser.parseChecked(""))
        assertFailure(ZfExamParser.parseChecked("<html></html>"))
        assertFailure(ZfExamParser.parseChecked("""{"success":true}"""))
        val failed = ZfExamParser.parseChecked("""{"success":false,"msg":"未登录","rows":[]}""")
        assertEquals("未登录", (failed as? ZfRowsResult.Failure)?.message)
        assertFailure(ZfExamParser.parseChecked("""{"success":true,"rows":[{"foo":"bar"}]}"""))
    }

    @Test
    fun examRowsAreMappedAndInvalidCalendarDateIsDropped() {
        val json = """
            {"success":true,"rows":[
              {"kcmc":"高等数学","ksmc":"期末考试","kssj":"2026年1月8日 09:00-11:00","cdmc":"A101","zwh":"12","xqmc":"本部校区","kkxy":"数学学院","xf":"3","xnm":"2025","xqm":"第一学期"},
              {"kcmc":"大学英语","kssj":"2026-02-30 09:00"}
            ]}
        """.trimIndent()
        val exams = dataOf(ZfExamParser.parseChecked(json)).value
        assertEquals(2, exams.size)
        val math = exams.first { it.courseName == "高等数学" }
        assertEquals("期末考试", math.examName)
        assertEquals("A101", math.room)
        assertEquals("12", math.seatNo)
        assertEquals("本部校区", math.campus)
        assertEquals("2026-01-08", math.dateIso)
        assertEquals("2025", math.xnm)
        assertEquals("3", math.xqm)
        val bad = exams.first { it.courseName == "大学英语" }
        assertEquals("", bad.dateIso)
        assertNull(bad.daysUntil(java.time.LocalDate.of(2026, 1, 1)))
    }

    // ---------- 空闲教室 ----------

    @Test
    fun roomsDistinguishRealEmptyFromBrokenOrFailedResponses() {
        val empty = dataOf(ZfRoomParser.parseChecked("""{"success":true,"data":{"list":[]}}"""))
        assertTrue(empty.value.isEmpty())
        assertFailure(ZfRoomParser.parseChecked(""))
        assertFailure(ZfRoomParser.parseChecked("not-json"))
        assertFailure(ZfRoomParser.parseChecked("""{"success":true}"""))
        val failed = ZfRoomParser.parseChecked("""{"success":false,"msg":"会话失效","rows":[]}""")
        assertEquals("会话失效", (failed as? ZfRowsResult.Failure)?.message)
        assertFailure(ZfRoomParser.parseChecked("""{"rows":[{"foo":"bar"}]}"""))
    }

    @Test
    fun roomRowsMapBuildingStatusAndFreeState() {
        val json = """
            {"rows":[
              {"cdmc":"A101","xqmc":"本部校区","jxlmc":"一号教学楼","syzt":"空闲"},
              {"CDMC":"B202","XQMC":"本部校区","JXLMC":"二号教学楼","SYZT":"占用","ZWS":"0"}
            ]}
        """.trimIndent()
        val entries = dataOf(ZfRoomParser.parseChecked(json)).value
        assertEquals(2, entries.size)
        val a = entries.first { it.name == "A101" }
        assertEquals("本部校区 · 一号教学楼", a.building)
        assertEquals("空闲", a.statusText)
        assertTrue(ZfRoomParser.isFree(a.statusText) == true)
        val b = entries.first { it.name == "B202" }
        assertEquals("占用", b.statusText)
        assertFalse(ZfRoomParser.isFree(b.statusText) == true)
        assertNull(ZfRoomParser.isFree(""))
    }

    // ---------- 选课名单 / 评教 / 预警 ----------

    @Test
    fun enrolledCoursesRejectFailuresAndParseValidRows() {
        val valid = """
            {"rows":[
              {"kcmc":"高等数学","kch":"C001","xf":"3","kcxzmc":"必修","jsxx":"01/李老师","jxdd":"A101;A102","cxbj":"1"},
              {"kcmc":"大学英语","kch":"C002","xf":"2"}
            ]}
        """.trimIndent()
        val checked = dataOf(ZfAcademicParser.parseEnrolledCoursesChecked(valid))
        assertEquals(2, checked.value.size)
        val math = ZfAcademicParser.parseEnrolledCoursesJson(valid).first()
        assertEquals("高等数学", math.courseName)
        assertEquals("李老师", math.teacher)
        assertEquals("A101 / A102", math.locationText)
        assertEquals(3.0, math.creditValue, 0.0001)
        assertTrue(math.isRetake)
        assertEquals("2", ZfAcademicParser.parseEnrolledCoursesJson(valid)[1].credit)

        val empty = dataOf(ZfAcademicParser.parseEnrolledCoursesChecked("""{"success":true,"rows":[]}"""))
        assertTrue(empty.value.isEmpty())
        expectThrows<AppError.Parse> { ZfAcademicParser.parseEnrolledCoursesJson("") }
        expectThrows<AppError.Parse> { ZfAcademicParser.parseEnrolledCoursesJson("<html></html>") }
        expectThrows<AppError.Parse> {
            ZfAcademicParser.parseEnrolledCoursesJson("""{"success":false,"msg":"登录已失效","rows":[]}""")
        }
        expectThrows<AppError.Parse> {
            ZfAcademicParser.parseEnrolledCoursesJson("""{"success":true,"rows":[{"foo":"bar"}]}""")
        }
    }

    @Test
    fun evalPendingRejectsFailuresAndCountsOnlyRealPendingRows() {
        val json = """
            {"rows":[
              {"kcmc":"高数","pjzt":"未评"},
              {"kcmc":"英语","pjzt":"已评"},
              {"kcmc":"体育","zt":"1"},
              {"kcmc":"实验","tjzt":"已提交"}
            ]}
        """.trimIndent()
        assertEquals(1, dataOf(ZfAcademicParser.parseEvalPendingChecked(json)).value)
        assertEquals(1, ZfAcademicParser.parseEvalPendingCount(json))
        assertEquals(0, ZfAcademicParser.parseEvalPendingCount("""{"success":true,"rows":[]}"""))
        expectThrows<AppError.Parse> { ZfAcademicParser.parseEvalPendingCount("") }
        expectThrows<AppError.Parse> { ZfAcademicParser.parseEvalPendingCount("null") }
        expectThrows<AppError.Parse> {
            ZfAcademicParser.parseEvalPendingCount("""{"success":false,"msg":"登录已失效","rows":[]}""")
        }
        expectThrows<AppError.Parse> {
            ZfAcademicParser.parseEvalPendingCount("""{"success":true,"rows":[{"foo":"bar"}]}""")
        }
    }

    @Test
    fun academicWarningsAllowOnlyTrueEmptyButRejectFailuresAndMalformedRows() {
        assertTrue(ZfAcademicParser.parseAcademicWarnings("").isEmpty())
        assertTrue(ZfAcademicParser.parseAcademicWarnings("   ").isEmpty())
        assertTrue(ZfAcademicParser.parseAcademicWarnings("null").isEmpty())
        assertTrue(ZfAcademicParser.parseAcademicWarnings(" null ").isEmpty())
        assertTrue(ZfAcademicParser.parseAcademicWarnings("""{"success":true,"rows":[]}""").isEmpty())
        val valid = """{"rows":[{"yjlxmc":"学业预警","yjyy":"不及格课程过多","xnmc":"2025-2026"}]}"""
        assertEquals(listOf("学业预警 · 不及格课程过多 · 2025-2026"), ZfAcademicParser.parseAcademicWarnings(valid))
        expectThrows<AppError.Parse> { ZfAcademicParser.parseAcademicWarnings("<html>login</html>") }
        expectThrows<AppError.Parse> {
            ZfAcademicParser.parseAcademicWarnings("""{"success":false,"msg":"登录已失效","rows":[]}""")
        }
        expectThrows<AppError.Parse> {
            ZfAcademicParser.parseAcademicWarnings("""{"success":true,"rows":[{"foo":"bar"}]}""")
        }
    }

    @Test
    fun gradeSemesterDefaultsUseShanghaiCampusDateNotDeviceDefaultTimeZone() {
        val shanghai = CampusTime.today()
        // 选取一个此刻日期与上海不同的时区作为“设备时区”，验证无参默认值不随之漂移。
        val foreign = ZoneId.getAvailableZoneIds()
            .map(ZoneId::of)
            .firstOrNull { LocalDate.now(it) != shanghai }
            ?: error("需要找到与上海日期不同的时区")

        val original = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(foreign))
        try {
            assertEquals(ZfGradeParser.fallbackSemesters(shanghai), ZfGradeParser.fallbackSemesters())
            assertEquals(ZfGradeParser.currentSemester(shanghai), ZfGradeParser.currentSemester())
            assertEquals(ZfGradeParser.currentAcademicYear(shanghai), ZfGradeParser.currentAcademicYear())
        } finally {
            TimeZone.setDefault(original)
        }
    }
}
