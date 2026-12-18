package com.japt.pocket.v2.data

import com.japt.pocket.v2.core.network.MemoryCookieJar
import com.japt.pocket.v2.data.bpm.BpmFieldKind
import com.japt.pocket.v2.data.bpm.BpmFormParser
import com.japt.pocket.v2.data.countdown.CampusCountdown
import com.japt.pocket.v2.data.countdown.CountdownCategory
import com.japt.pocket.v2.data.countdown.CountdownRepository
import com.japt.pocket.v2.data.library.LibParser
import com.japt.pocket.v2.data.notice.NoticeRepository
import com.japt.pocket.v2.data.portal.AffairTab
import com.japt.pocket.v2.data.portal.PortalAffairParser
import com.japt.pocket.v2.data.portal.PortalOverviewParser
import com.japt.pocket.v2.data.zf.ZfAcademicParser
import com.japt.pocket.v2.data.zf.ZfExamParser
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class LiveApisParserTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Test
    fun parsesOfficialSiteSearchResponseAndStripsHighlights() {
        val raw = """
            {
              "code": "0000",
              "data": {
                "page": {
                  "total": 42,
                  "records": [
                    {
                      "id": "1001",
                      "title": "关于2026年国家<span style='color:red'>奖学金</span>评审公示",
                      "intro": "根据文件精神，现将<span style='color:red'>奖学金</span>名单&nbsp;公示如下。",
                      "url": "//www.japt.com.cn/info/1021/8888.htm",
                      "createDate": "2026-09-25 10:30:00",
                      "columnName": "通知公告",
                      "source": "学生工作处",
                      "top": 1
                    },
                    {
                      "id": "1002",
                      "title": "2026年励志奖学金评选细则",
                      "intro": "评选条件说明",
                      "url": "/info/1021/8889.htm",
                      "createDate": "2026-09-20",
                      "columnName": "校内通知",
                      "source": "学工部",
                      "top": 0
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val page = NoticeRepository.parseOfficialSearchResponse(raw, "奖学金", pageIndex = 0, pageSize = 15)
        assertEquals(42, page.total)
        assertTrue(page.hasMore)
        assertEquals(2, page.items.size)

        val first = page.items[0]
        assertEquals("关于2026年国家奖学金评审公示", first.title)
        assertEquals("根据文件精神，现将奖学金名单 公示如下。", first.summary)
        assertEquals("https://www.japt.com.cn/info/1021/8888.htm", first.url)
        assertEquals("2026-09-25", first.date)
        assertEquals("通知公告", first.channelName)
        assertEquals("学生工作处", first.source)
        assertTrue(first.pinned)

        val second = page.items[1]
        assertEquals("https://www.japt.com.cn/info/1021/8889.htm", second.url)
        assertFalse(second.pinned)
    }

    @Test
    fun parsesPortalAffairItemsAndFlowRecord() {
        val listRaw = """
            {
              "rows": [
                {
                  "orunId": "RUN-001",
                  "processId": "PROC-LEAVE",
                  "title": "学生事假申请（2天）",
                  "affairTypeName": "学生事务",
                  "status": "1",
                  "currentNodeName": "辅导员审批",
                  "currentUserName": "张老师",
                  "applyTime": "2026-10-12 09:15:20"
                },
                {
                  "orunId": "RUN-002",
                  "title": "缓考申请",
                  "status": "2",
                  "applyTime": "2026-09-01 11:00:00"
                }
              ]
            }
        """.trimIndent()

        val items = PortalAffairParser.parseItems(json.parseToJsonElement(listRaw), AffairTab.APPLY)
        assertEquals(2, items.size)
        assertEquals("RUN-001", items[0].orunId)
        assertEquals("PROC-LEAVE", items[0].processId)
        assertEquals("审批中", items[0].status)
        assertEquals("辅导员审批", items[0].currentNode)
        assertEquals("张老师", items[0].handler)
        assertEquals("已办结", items[1].status)

        val flowRaw = """
            {
              "list": [
                {
                  "nodeName": "学生提交",
                  "operatorName": "李同学",
                  "actionName": "提交",
                  "dealTime": "2026-10-12 09:15:20",
                  "remark": "家中有事请假两天"
                },
                {
                  "nodeName": "辅导员审批",
                  "operatorName": "张老师",
                  "actionName": "同意",
                  "dealTime": "2026-10-12 10:02:11",
                  "opinion": "准假，注意安全"
                }
              ]
            }
        """.trimIndent()

        val steps = PortalAffairParser.parseFlowRecord(json.parseToJsonElement(flowRaw))
        assertEquals(2, steps.size)
        assertEquals("学生提交", steps[0].nodeName)
        assertEquals("家中有事请假两天", steps[0].comment)
        assertEquals("辅导员审批", steps[1].nodeName)
        assertEquals("同意", steps[1].action)
        assertEquals("准假，注意安全", steps[1].comment)
    }

    @Test
    fun parsesZfExamListAndSortsUpcomingFirst() {
        val raw = """
            {
              "items": [
                {
                  "kcmc": "大学英语",
                  "ksmc": "期末考试",
                  "kssj": "2026-06-10(09:00-11:00)",
                  "cdmc": "教学楼B201",
                  "zwh": "08",
                  "cdxqmc": "主校区",
                  "kkxy": "外语学院",
                  "xf": "3.0",
                  "xnm": "2025",
                  "xqm": "12"
                },
                {
                  "kcmc": "高等数学",
                  "ksmc": "期末考试",
                  "kssj": "2026-06-20(08:30-10:30)",
                  "cdmc": "教学楼A302",
                  "zwh": "18",
                  "cdxqmc": "主校区",
                  "kkxy": "基础部",
                  "xf": "4.0",
                  "xnm": "2025",
                  "xqm": "12"
                },
                {
                  "kcmc": "数据结构",
                  "ksmc": "期末考试",
                  "kssj": "2026-06-16(14:00-16:00)",
                  "cdmc": "实训楼305",
                  "zwh": "22",
                  "xnm": "2025",
                  "xqm": "12"
                }
              ]
            }
        """.trimIndent()

        val exams = ZfExamParser.parse(raw)
        assertEquals(3, exams.size)
        assertEquals("2026-06-20", ZfExamParser.extractDateIso("2026-06-20(08:30-10:30)"))
        assertEquals("2026-07-05", ZfExamParser.extractDateIso("2026年7月5日 14:00"))

        val today = LocalDate.of(2026, 6, 15)
        val sorted = exams.sortedBy { it.sortKey(today) }
        assertEquals("数据结构", sorted[0].courseName)
        assertEquals(1L, sorted[0].daysUntil(today))
        assertEquals("高等数学", sorted[1].courseName)
        assertEquals(5L, sorted[1].daysUntil(today))
        assertEquals("大学英语", sorted[2].courseName)
        assertEquals(-5L, sorted[2].daysUntil(today))
    }

    @Test
    fun parsesLibraryHotSearchKeywordsAndFiltersNoise() {
        val html = """
            <div class="hotsearch">
              <a href="/opac/search?q=%E6%AF%9B">毛泽东选集(118)</a>
              <a href="/opac/search?q=www">www.baidu.com(108)</a>
              <a href="/opac/search?q=zsb">专升本(105)</a>
              <a href="/opac/search?q=sts">史铁生(112)</a>
              <a href="/opac/search?q=a">A(99)</a>
              <a href="/opac/search?q=http">https://example.cn(50)</a>
              <a href="/opac/search?q=dup">专升本(90)</a>
            </div>
        """.trimIndent()

        val keywords = LibParser.parseHotSearchKeywords(html, limit = 10)
        assertEquals(listOf("毛泽东选集", "专升本", "史铁生"), keywords)
    }

    @Test
    fun parsesOfficialJwxtCalendarProfileAndRoomOptions() {
        val kbIndexHtml = """
            <select id="xnm"><option value="2025">2025-2026</option><option value="2026" selected="selected">2026-2027</option></select>
            <select id="xqm"><option value="3" selected="selected">1</option><option value="12">2</option></select>
        """.trimIndent()
        assertEquals("2026" to "3", ZfAcademicParser.parseSelectedTermFromHtml(kbIndexHtml))

        val calHtml = """
            <input type="hidden" name="ksrq" id="ksrq" value="2026-08-31">
            <input type="hidden" name="jsrq" id="jsrq" value="2027-01-09">
            <script>
              skrq.push('2026-09-29');
              skrq.push('2026-12-18');
            </script>
        """.trimIndent()
        val cal = ZfAcademicParser.parseCalendarHtml(calHtml, "2026", "3")!!
        assertEquals("2026-2027 第1学期", cal.termLabel)
        assertEquals("2026-08-31", cal.startDate)
        assertEquals("2027-01-09", cal.endDate)
        assertEquals(19, cal.totalWeeks)
        assertEquals(16, cal.currentWeek(LocalDate.of(2026, 12, 18)))
        assertEquals(22L, cal.daysUntilEnd(LocalDate.of(2026, 12, 18)))
        assertEquals(listOf("2026-09-29", "2026-12-18"), cal.classDates)

        val profileHtml = """
            <label class="control-label">学院名称：</label><div><p class="form-control-static">人工智能学院</p></div>
            <label class="control-label">专业名称：</label><div><p class="form-control-static">计算机应用技术</p></div>
            <label class="control-label">班级名称：</label><div><p class="form-control-static">26示例1班</p></div>
            <label class="control-label">学籍状态：</label><div><p class="form-control-static">在读</p></div>
            <label class="control-label">学制：</label><div><p class="form-control-static">3</p></div>
        """.trimIndent()
        val profile = ZfAcademicParser.parseStudentProfileHtml(profileHtml)!!
        assertEquals("人工智能学院", profile.college)
        assertEquals("计算机应用技术", profile.major)
        assertEquals("26示例1班", profile.className)
        assertEquals("在读", profile.status)

        val roomHtml = """
            <select id="xqh_id">
              <option value="01" selected="selected">本部校区</option>
              <option value="02">井冈山校区</option>
            </select>
            <select id="lh">
              <option value="">全部</option>
              <option value="08">二号教学楼</option>
              <option value="07">一号教学楼</option>
              <option value="wlh">无楼号</option>
            </select>
        """.trimIndent()
        val roomOpts = ZfAcademicParser.parseRoomOptionsHtml(roomHtml)
        assertEquals(listOf("", "01", "02"), roomOpts.campuses.map { it.code })
        assertEquals(listOf("", "07", "08"), roomOpts.buildings.map { it.code })
    }

    @Test
    fun parsesEnrolledCoursesEvalAndWarningsJson() {
        val enrolledRaw = """
            {
              "totalCount": 2,
              "items": [
                {
                  "kcmc": "HTML5应用",
                  "kch": "JD1704003",
                  "xf": "4.0",
                  "kcxzmc": "专业核心课",
                  "jsxx": "17230008/曾雄/无",
                  "jgmc": "人工智能学院",
                  "jxbmc": "HTML5应用-0001",
                  "sksj": "星期二第1-2节{7-18周};星期五第5-6节{12-18周}",
                  "jxdd": "公共实训基地1#408;公共实训基地1#408",
                  "cxbj": "否"
                },
                {
                  "kcmc": "高等数学",
                  "kch": "666100101",
                  "xf": "3.0",
                  "kcxzmc": "通识基础课",
                  "jsxx": "01001/王老师/副教授",
                  "cxbj": "是"
                }
              ]
            }
        """.trimIndent()
        val enrolled = ZfAcademicParser.parseEnrolledCoursesJson(enrolledRaw)
        assertEquals(2, enrolled.size)
        assertEquals("HTML5应用", enrolled[0].courseName)
        assertEquals("曾雄", enrolled[0].teacher)
        assertEquals("公共实训基地1#408", enrolled[0].locationText)
        assertFalse(enrolled[0].isRetake)
        assertTrue(enrolled[1].isRetake)
        assertEquals(7.0, enrolled.sumOf { it.creditValue }, 0.01)

        val evalRaw = """{"items":[{"kcmc":"A","tjzt":"未评"},{"kcmc":"B","tjzt":"已评"}]}"""
        assertEquals(1, ZfAcademicParser.parseEvalPendingCount(evalRaw))

        assertTrue(ZfAcademicParser.parseAcademicWarnings("null").isEmpty())
        val warnRaw = """{"items":[{"yjlxmc":"学分预警","yjyy":"不及格学分达6分","xnmc":"2026-2027"}]}"""
        val warnings = ZfAcademicParser.parseAcademicWarnings(warnRaw)
        assertEquals(1, warnings.size)
        assertTrue(warnings[0].contains("学分预警"))
    }

    @Test
    fun persistentCookieJarHydratesAndClearsWithoutWebView() {
        var persisted: String? = null
        val url = "https://jwxt.japt.com.cn/jwglxt/xtgl/login_slogin.html".toHttpUrl()
        val futureExp = System.currentTimeMillis() + 3_600_000L
        val jar1 = MemoryCookieJar(loadPersisted = { persisted }, savePersisted = { persisted = it })
        jar1.saveFromResponse(
            url,
            listOf(
                Cookie.Builder().name("JSESSIONID").value("SESSION_OK").hostOnlyDomain("jwxt.japt.com.cn").path("/jwglxt").expiresAt(futureExp).httpOnly().build(),
                Cookie.Builder().name("route").value("ROUTE_1").hostOnlyDomain("jwxt.japt.com.cn").path("/").expiresAt(futureExp).build(),
            ),
        )
        assertTrue(!persisted.isNullOrBlank())

        // Simulate cold start with a fresh MemoryCookieJar instance
        val jar2 = MemoryCookieJar(loadPersisted = { persisted }, savePersisted = { persisted = it })
        val loaded = jar2.loadForRequest("https://jwxt.japt.com.cn/jwglxt/kbcx/xskbcx_cxXsKb.html".toHttpUrl())
        assertEquals(setOf("JSESSIONID", "route"), loaded.map { it.name }.toSet())

        jar2.clear()
        assertTrue(persisted == null)
        assertTrue(jar2.cookiesFor("jwxt.japt.com.cn").isEmpty())
    }

    @Test
    fun cardParserDropsServiceDataTechNoiseAndKeepsHumanReadableInfo() {
        val raw = """
            {
              "serviceData": {
                "cardName": "一卡通卡片",
                "cardType": "CMS_WIDGET",
                "iconUrl": "https://zhjz.japt.com.cn/icon.png",
                "componentList": [
                  { "widgetId": "w1", "linkUrl": "#/yktxq", "showFlag": "true" }
                ],
                "data": {
                  "cardno": "66001234",
                  "kzt": "正常",
                  "tenantCode": "japt_001",
                  "uuid": "4affff7aa062400eb89d232778c7d131"
                }
              }
            }
        """.trimIndent()
        val sections = PortalOverviewParser.genericCardSections(json.parseToJsonElement(raw))
        val titles = sections.map { it.title }
        assertFalse(titles.any { it.contains("serviceData", ignoreCase = true) || it.equals("data", ignoreCase = true) })
        val labels = sections.flatMap { it.fields }.map { it.label }
        assertTrue("卡号" in labels)
        assertTrue("卡状态" in labels)
        assertFalse("cardName" in labels)
        assertFalse("cardType" in labels)
        assertFalse("tenantCode" in labels)
        assertTrue(sections.flatMap { it.rows }.isEmpty())
    }

    @Test
    fun bpmSemanticRefinerUpgradesGenericTextInputsToNativeControls() {
        val (roKind, _) = BpmFormParser.refineFieldSemantics("xm", "姓名", "李明", BpmFieldKind.TEXT, emptyList(), false)
        assertEquals(BpmFieldKind.READONLY, roKind)

        val (typeKind, typeOpts) = BpmFormParser.refineFieldSemantics("qjlx", "请假类型", "", BpmFieldKind.TEXT, emptyList(), false)
        assertEquals(BpmFieldKind.SELECT, typeKind)
        assertTrue(typeOpts.any { it.label == "事假" })

        val (swKind, _) = BpmFormParser.refineFieldSemantics("sflx", "是否离校", "否", BpmFieldKind.TEXT, emptyList(), false)
        assertEquals(BpmFieldKind.SWITCH, swKind)

        val (dtKind, _) = BpmFormParser.refineFieldSemantics("kssj", "请假开始时间", "", BpmFieldKind.TEXT, emptyList(), false)
        assertEquals(BpmFieldKind.DATETIME, dtKind)

        val (mlKind, _) = BpmFormParser.refineFieldSemantics("qjsy", "请假事由", "", BpmFieldKind.TEXT, emptyList(), false)
        assertEquals(BpmFieldKind.MULTILINE, mlKind)
    }

    @Test
    fun countdownSortingPlacesUpcomingPinnedAndSoonestFirst() {
        val today = LocalDate.of(2026, 12, 18)
        val items = listOf(
            CampusCountdown(id = "past", title = "已考完", category = CountdownCategory.EXAM, date = "2026-12-10"),
            CampusCountdown(id = "later", title = "期末考", category = CountdownCategory.EXAM, date = "2027-01-05"),
            CampusCountdown(id = "soon", title = "实验DDL", category = CountdownCategory.DDL, date = "2026-12-20"),
            CampusCountdown(id = "pin", title = "四六级", category = CountdownCategory.CERT, date = "2027-01-15", pinned = true),
        )
        val sorted = CountdownRepository.sortItems(items, today)
        assertEquals(listOf("pin", "soon", "later", "past"), sorted.map { it.id })
    }
}
