import Foundation

// 纯逻辑自测（Linux 宿主机 Swift 即可运行，不依赖 iOS SDK）：
// 由 DevTests/run_core_tests.sh 将 Core/Models/Parsers 中纯 Foundation 文件与本文一起编译执行。

var failures = 0
var passed = 0
func check(_ cond: Bool, _ msg: String) {
    if cond { passed += 1 } else { failures += 1; print("FAIL: \(msg)") }
}
func checkEq<T: Equatable>(_ a: T, _ b: T, _ msg: String) {
    if a == b { passed += 1 } else { failures += 1; print("FAIL: \(msg) -> got \(a), expected \(b)") }
}

// MARK: WeeksSpec / 周次
checkEq(WeeksSpec.parse("1-16周(单)"), [1, 3, 5, 7, 9, 11, 13, 15], "单周 1-16")
checkEq(WeeksSpec.parse("1-16周（双）"), [2, 4, 6, 8, 10, 12, 14, 16], "双周 1-16")
checkEq(WeeksSpec.parse("１－４，６"), [1, 2, 3, 4, 6], "全角周次")
checkEq(WeeksSpec.parse("1-4,7,9-10"), [1, 2, 3, 4, 7, 9, 10], "逗号+范围")
checkEq(WeeksSpec.filterParity([1, 2, 3, 4, 5], .odd), [1, 3, 5], "filterParity odd")
checkEq(WeeksSpec.parseInts("3-4,6"), [3, 4, 6], "节次范围")
checkEq(WeeksSpec.parseInts("0102"), [1, 2], "紧凑节次 0102")
checkEq(ZfScheduleParser.expandWeeks("110000000000000000"), [1, 2], "位串周次")
checkEq(ZfScheduleParser.weekNumbersIn("共18周，第9周开始"), Array(9...26), "共N周第M周开始")
checkEq(ZfScheduleParser.weekNumbersIn("1-16周(单)"), [1, 3, 5, 7, 9, 11, 13, 15], "周次文本")
checkEq(ZfScheduleParser.weekdayFromName("星期五"), 5, "weekdayFromName")
checkEq(ZfScheduleParser.weekdayFromName("周日"), 7, "weekdayFromName 日")

// MARK: 课表解析
let kbJSON = """
{
  "kbList": [
    {"kcmc":"高等数学","xqj":"1","jc":"1-2","zcd":"1-16周","xm":"张三","cdmc":"教1-101"},
    {"kcmc":"大学英语","xqj":"3","jcs":"3,4","zcd":"111111111111111111","jsxm":"李四","cdmc":"教2-202"},
    {"kcmc":"体育","xqj":"5","jc":"5-6","zcd":"1-16周(双)","cdmc":"操场"},
    {"kcmc":"形势与政策","xqjmc":"星期二","jc":"7-8","qsjsz":"共4周，第9周开始","cdmc":"报告厅"}
  ],
  "xsxx": {"XM":"王小明","XH":"2024001","JGMC":"机电学院","ZYMC":"机电一体化技术","BJMC":"24机电1班","NJDM_ID":"2024"}
}
"""
if case .data(let entries) = ZfScheduleParser.parseChecked(kbJSON) {
    checkEq(entries.count, 4, "课表门数")
    checkEq(entries[0].name, "高等数学", "课程名")
    checkEq(entries[0].sections, [1, 2], "节次")
    checkEq(entries[0].weeks.count, 16, "周数")
    checkEq(entries[0].day, 1, "星期")
    checkEq(entries[1].weeks.count, 18, "位串周数")
    checkEq(entries[1].teacher, "李四", "教师")
    checkEq(entries[2].weeks, [2, 4, 6, 8, 10, 12, 14, 16], "双周课程")
    checkEq(entries[3].day, 2, "xqjmc 星期二")
    checkEq(entries[3].weeks, Array(9...12), "共4周第9周开始")
} else {
    failures += 1; print("FAIL: 课表解析失败")
}
if case .failure = ZfScheduleParser.parseChecked("<html>请重新登录</html>") {
    passed += 1
} else { failures += 1; print("FAIL: 非 JSON 应失败") }
if case .failure = ZfScheduleParser.parseChecked("{\"kbList\":[{\"foo\":1}]}") {
    passed += 1
} else { failures += 1; print("FAIL: 未识别字段应失败") }

let profile = ZfAcademicParser.parseStudentProfileFromKbJson(kbJSON)
checkEq(profile?.name ?? "", "王小明", "学籍姓名")
checkEq(profile?.college ?? "", "机电学院", "学籍学院")
checkEq(profile?.className ?? "", "24机电1班", "学籍班级")

// MARK: 成绩解析 + 统计
let gradeJSON = """
{"currentPage":1,"totalResult":3,"items":[
 {"kcmc":"高等数学","kch":"A001","jsxm":"张三","bfzcj":92,"jd":4.2,"xf":4,"ksxzmc":"正常考试","xnm":"2025","xqm":"12","kcxzmc":"必修"},
 {"kcmc":"大学英语","kch":"A002","jsxm":"李四","bfzcj":55,"jd":0,"xf":3,"ksxzmc":"正常考试","xnm":"2025","xqm":"12"},
 {"kcmc":"体育","kch":"A003","jsxm":"王五","cj":"优秀","jd":4.5,"xf":1,"ksxzmc":"正常考试","xnm":"2025","xqm":"3"}
]}
"""
if case .data(let grades) = ZfGradeParser.parseChecked(gradeJSON) {
    checkEq(grades.count, 3, "成绩门数")
    checkEq(grades[0].score ?? 0, 92.0, "分数解析")
    checkEq(grades[2].passed, true, "等级制通过")
    let st = GradeStatistics.stats(grades)
    checkEq(st.count, 3, "统计门数")
    checkEq(st.creditTotal, 8.0, "总学分")
    checkEq(st.creditEarned, 5.0, "已获学分")
    checkEq(st.failedCount, 1, "挂科数")
    checkEq(st.weightedAvg ?? 0, 78.5, "加权均分")
    checkEq(st.gpa ?? 0, 2.66, "平均绩点")
} else { failures += 1; print("FAIL: 成绩解析失败") }
if case .data(let empty) = ZfGradeParser.parseChecked("{\"items\":[],\"totalResult\":0}") {
    checkEq(empty.count, 0, "显式空成绩")
} else { failures += 1; print("FAIL: 显式空成绩应成功") }
if case .failure = ZfGradeParser.parseChecked("{\"msg\":\"会话已失效\"}") {
    passed += 1
} else { failures += 1; print("FAIL: 业务失败应报错") }

// 同课重修去重：通过优先
let retake = [
    Grade(name: "数据结构", code: "B001", scoreText: "55", score: 55, gradePoint: 0, credit: 3, xnm: "2025", xqm: "12", rowKey: "a"),
    Grade(name: "数据结构", code: "B001", scoreText: "68", score: 68, gradePoint: 1.8, credit: 3, examType: "补考", xnm: "2025", xqm: "12", rowKey: "b"),
]
let rst = GradeStatistics.stats(retake)
checkEq(rst.count, 1, "重修去重门数")
checkEq(rst.creditEarned, 3.0, "重修有效学分")
checkEq(rst.failedCount, 0, "重修通过不计挂科")
checkEq(retake[1].attemptLabel, "补考", "补考标签")

// MARK: HTML 解析
let scheduleHtml = "<html><select id=\"xnm\"><option value=\"2025\">2025</option><option value=\"2026-2027\" selected>2026</option></select><select name=\"xqm\"><option value=\"3\">一</option><option value=\"12\" selected>二</option></select></html>"
let term = ZfAcademicParser.parseSelectedTermFromHtml(scheduleHtml)
checkEq(term?.xnm ?? "", "2026", "当前学年")
checkEq(term?.xqm ?? "", "12", "当前学期")
let calHtml = "<input type=\"hidden\" id=\"ksrq\" value=\"2026-09-07\"><input type=\"hidden\" name=\"jsrq\" value=\"2027-01-10\"><script>var arr=[];skrq.push('2026-09-07');skrq.push('2026-09-08');</script>"
let cal = ZfAcademicParser.parseCalendarHtml(calHtml, xnm: "2026", xqm: "3")
checkEq(cal?.startDate ?? "", "2026-09-07", "校历开始")
checkEq(cal?.totalWeeks ?? 0, 18, "校历周数")
checkEq(cal?.classDates.count ?? 0, 2, "上课日")

// MARK: 周次计算 / 课程展开
let sem = Semester(name: "2026-2027", term: 1, startDate: "2026-09-07", totalWeeks: 18, isActive: true)
let d1 = CampusTime.parseDay("2026-09-07")!
let d2 = CampusTime.parseDay("2026-09-14")!
let d3 = CampusTime.parseDay("2026-12-28")!
checkEq(CampusTime.weekdayIndex(d1), 1, "2026-09-07 是周一")
checkEq(WeekCalculator.weekOffset(semester: sem, date: d1) ?? 0, 1, "第1周")
checkEq(WeekCalculator.weekOffset(semester: sem, date: d2) ?? 0, 2, "第2周")
checkEq(WeekCalculator.currentWeek(semester: sem, today: d3), 17, "2026-12-28 是第17周")
let course = Course(id: "c1", name: "高等数学", teacher: "张三", room: "教1-101", day: 1, sections: [1, 2], weeks: Array(1...16), source: "zf")
let s1 = SessionExpander.sessionOf(course: course, semester: sem, week: 1, slots: ScheduleDefaults.winterSlots)
checkEq(s1?.timeRangeText ?? "", "08:15-09:55", "课程时间")
checkEq(s1?.date, d1, "课程日期")
check(s1 != nil && SessionExpander.sessionOf(course: course, semester: sem, week: 17, slots: ScheduleDefaults.winterSlots) == nil, "非上课周不展开")
let sessions = SessionExpander.sessionsOn(courses: [course], semester: sem, date: d2, slots: ScheduleDefaults.winterSlots)
checkEq(sessions.count, 1, "sessionsOn 命中")
let agenda = NextCourseResolver.agendaOfDay(sessions: sessions, nowMinutes: 8 * 60 + 30)
check(agenda.ongoing != nil, "正在上课判定")
let agenda2 = NextCourseResolver.agendaOfDay(sessions: sessions, nowMinutes: 7 * 60)
check(agenda2.ongoing == nil && agenda2.next != nil, "下一节课判定")
let agenda3 = NextCourseResolver.agendaOfDay(sessions: sessions, nowMinutes: 12 * 60)
check(agenda3.finished.count == 1 && agenda3.upcoming.isEmpty, "已结束判定")

// MARK: RSA（与 Python pow 对比结果在脚本中校验）
for plain in ["test123", "Japt@2026!", ""] {
    let rsa = RSA.encryptRawHex(plain: plain, modulusHex: SchoolConfig.casRSAModulusHex, exponentHex: SchoolConfig.casRSAExponentHex)
    print("RSAOUT:\(plain):\(rsa)")
    if !plain.isEmpty { checkEq(rsa.count, 256, "RSA 密文长度 \(plain)") }
}

// MARK: JSON 工具
let obj = JSONUtil.parse("{\"a\":\"  hi \",\"b\":2026,\"c\":true,\"d\":null}") as? [String: Any]
checkEq(JSONUtil.text(obj ?? [:], ["a"]) ?? "", "hi", "JSON 文本 trim")
checkEq(JSONUtil.text(obj ?? [:], ["b"]) ?? "", "2026", "JSON 数字转文本")
checkEq(JSONUtil.stringValue(obj?["c"]), "true", "JSON bool")
check(JSONUtil.stringValue(obj?["d"]) == nil, "JSON null")
checkEq(JSONUtil.parse("{\"x\":null}") is [String: Any], true, "JSON 解析")

// MARK: 选课名单 / 评教 / 学业预警 / 空教室
let enrolledJSON = """
{"currentPage":1,"totalResult":2,"items":[
 {"kcmc":"高等数学","kch":"A001","xf":"4","kcxzmc":"必修","jsxx":"A001/张三/教授","jxbmc":"24机电1班","sksj":"星期一第1-2节;星期三第3-4节","jxdd":"教1-101;教2-202"},
 {"kcmc":"体育","kch":"A003","xf":"1.5","kcxm":"无","jsxm":"王五","cxbj":"是"}
]}
"""
if case .data(let courses) = ZfAcademicExtraParser.parseEnrolledCoursesChecked(enrolledJSON) {
    checkEq(courses.count, 2, "选课门数")
    checkEq(courses[0].teacher, "张三", "选课教师 jsxx 解析")
    checkEq(courses[0].scheduleText, "星期一第1-2节 · 星期三第3-4节", "选课时间")
    checkEq(courses[0].locationText, "教1-101 / 教2-202", "选课地点")
    checkEq(courses[0].credit, "4", "选课学分")
    check(courses[1].isRetake, "重修标记")
} else { failures += 1; print("FAIL: 选课名单解析失败") }

let evalJSON = """
{"rows":[{"kcmc":"高等数学","jxb_id":"J1","pjzt":"未评"},{"kcmc":"大学英语","jxb_id":"J2","pjzt":"已评"},{"kcmc":"体育","jxb_id":"J3","tjzt":"已提交"}]}
"""
if case .data(let pending) = ZfAcademicExtraParser.parseEvalPendingChecked(evalJSON) {
    checkEq(pending, 1, "待评教数量")
} else { failures += 1; print("FAIL: 评教解析失败") }

let warningJSON = """
{"rows":[{"yjlxmc":"学业预警","yjyy":"累计挂科超过2门","xnmc":"2025-2026学年"}]}
"""
if case .data(let warnings) = ZfAcademicExtraParser.parseAcademicWarnings(warningJSON) {
    checkEq(warnings.count, 1, "学业预警条数")
    check(warnings.first?.contains("累计挂科") ?? false, "预警内容")
} else { failures += 1; print("FAIL: 预警解析失败") }
if case .data(let none) = ZfAcademicExtraParser.parseAcademicWarnings("null") {
    checkEq(none.count, 0, "无预警 null")
} else { failures += 1; print("FAIL: 无预警应视为空") }

let roomsJSON = """
{"currentPage":1,"totalResult":2,"rows":[
 {"CDMC":"教1-101","XQMC":"本部校区","JXLMC":"第一教学楼","ZWS":"60","CDLBMC":"普通教室","CD_ID":"R1"},
 {"cdmc":"教2-202","jxlmc":"第二教学楼","zws":"0"}
]}
"""
if case .data(let rooms) = ZfRoomParser.parseChecked(roomsJSON) {
    checkEq(rooms.count, 2, "空教室数量")
    checkEq(rooms[0].name, "教1-101", "教室名")
    checkEq(rooms[0].building, "本部校区 · 第一教学楼", "教室楼宇")
    check(rooms[0].statusText.contains("60座"), "座位数文案")
    checkEq(ZfRoomParser.isFree(statusText: "非空闲"), false, "非空闲识别")
    checkEq(ZfRoomParser.isFree(statusText: "空闲 · 60座"), true, "空闲识别")
    checkEq(ZfRoomParser.isFree(statusText: "已占用"), false, "占用识别")
} else { failures += 1; print("FAIL: 空教室解析失败") }
if case .data(let emptyRooms) = ZfRoomParser.parseChecked("{\"rows\":[],\"totalResult\":0}") {
    checkEq(emptyRooms.count, 0, "显式空空教室")
} else { failures += 1; print("FAIL: 显式空空教室应成功") }

// MARK: 偏好容错解码 / 倒计时天数
let oldPrefsData = Data("{\"darkMode\":\"dark\",\"accent\":\"teal\",\"totalWeeks\":20}".utf8)
let oldPrefs = try? JSONDecoder().decode(AppPrefs.self, from: oldPrefsData)
checkEq(oldPrefs?.darkMode ?? "", "dark", "prefs.darkMode 保留")
checkEq(oldPrefs?.accent ?? "", "teal", "prefs.accent 保留")
checkEq(oldPrefs?.totalWeeks ?? 0, 20, "prefs.totalWeeks 保留")
checkEq(oldPrefs?.showWeekend ?? false, true, "prefs 缺失字段回退默认值")
checkEq(oldPrefs?.classReminderEnabled ?? true, false, "prefs 新字段缺省关闭")
var pRound = AppPrefs()
pRound.accent = "coral"
pRound.classReminderEnabled = true
pRound.semesterStartOverride = "2026-09-07"
if let enc = try? JSONEncoder().encode(pRound), let back = try? JSONDecoder().decode(AppPrefs.self, from: enc) {
    checkEq(back, pRound, "prefs 编解码往返一致")
} else { failures += 1; print("FAIL: prefs 编解码失败") }
checkEq(AppPrefs.accentChoices.count, 8, "强调色数量")
checkEq(AppPrefs.accentHex("coral"), 0xEC6A5E, "强调色取色")
let cdItem = CountdownItem(title: "期末考试", date: "2027-01-10")
let cdToday = CampusTime.parseDay("2026-12-28")!
checkEq(cdItem.daysLeft(from: cdToday) ?? 0, 13, "倒计时天数")
checkEq(cdItem.daysLeft(from: CampusTime.parseDay("2027-01-10")!) ?? -1, 0, "倒计时就是今天")
checkEq(cdItem.daysLeft(from: CampusTime.parseDay("2027-01-12")!) ?? 0, -2, "倒计时已过去")

// MARK: 火车票（12306）解析与站名索引
let trainStations = TrainTicketParser.parseStationIndex(TrainStationData.tsv)
checkEq(trainStations.count, 3423, "内置车站数量")
checkEq(trainStations.first?.name ?? "", "北京北", "首个车站")
check(TrainTicketParser.filterStations(trainStations, query: "jax").first?.name == "吉安西", "简拼 jax → 吉安西")
check(TrainTicketParser.filterStations(trainStations, query: "吉安西").first?.telecode == "JIG", "站名 → 电报码")
check(TrainTicketParser.filterStations(trainStations, query: "吉安").first?.name == "吉安", "站名前缀优先完全匹配")
checkEq(TrainTicketParser.parseInitQueryPath("<script>var CLeftTicketUrl = 'leftTicket/queryG';</script>") ?? "", "leftTicket/queryG", "发现查询路径")
check(TrainTicketParser.parseInitQueryPath("var CLeftTicketUrl='https://evil.example/x';") == nil, "拒绝非白名单查询路径")
checkEq(TrainTicketFormatting.formatTrainDuration("04:30"), "4小时30分", "历时格式化 时+分")
checkEq(TrainTicketFormatting.formatTrainDuration("02:00"), "2小时", "历时格式化 整小时")
checkEq(TrainTicketFormatting.formatTrainDuration("00:45"), "45分", "历时格式化 仅分钟")
checkEq(TrainTicketFormatting.trainTypeLabel("G1001"), "高铁", "G → 高铁")
checkEq(TrainTicketFormatting.trainTypeLabel("K123"), "快速", "K → 快速")
checkEq(TrainTicketFormatting.trainTypeLabel("1462"), "普速", "数字车次 → 普速")

func makeTicketRow(_ overrides: [Int: String]) -> String {
    var f = [String](repeating: "", count: 40)
    f[1] = "预订"; f[2] = "5l000G1001"; f[3] = "G1001"
    f[4] = "VAG"; f[5] = "AOH"; f[6] = "VAG"; f[7] = "AOH"
    f[8] = "08:00"; f[9] = "12:30"; f[10] = "04:30"; f[11] = "Y"
    f[29] = "有"; f[30] = "有"; f[31] = "12"; f[32] = "无"
    for (k, v) in overrides { f[k] = v }
    return f.joined(separator: "|")
}
let trainJson = "{\"status\":true,\"data\":{\"result\":[\"\(makeTicketRow([:]))\"],\"map\":{\"VAG\":\"吉安\",\"AOH\":\"上海虹桥\"}}}"
do {
    let t = try TrainTicketParser.parseTickets(trainJson, stationNames: ["VAG": "吉安", "AOH": "上海虹桥"])
    checkEq(t.count, 1, "车次数量")
    let tk = t[0]
    checkEq(tk.trainCode, "G1001", "车次")
    checkEq(tk.departTime, "08:00", "发车时间")
    checkEq(tk.arriveTime, "12:30", "到达时间")
    checkEq(tk.arriveDayOffset, 0, "当日到达")
    check(tk.bookable, "可预订")
    checkEq(tk.fromStation, "吉安", "出发站名（map 补齐）")
    checkEq(tk.toStation, "上海虹桥", "到达站名")
    checkEq(tk.startStation, "吉安", "始发站")
    checkEq(tk.endStation, "上海虹桥", "终到站")
    check(tk.seats.contains(TrainSeat(label: "二等座", availability: "有")), "二等座余票")
    check(tk.seats.contains(TrainSeat(label: "一等座", availability: "12")), "一等座余票")
    check(tk.seats.contains(TrainSeat(label: "商务座", availability: "无")), "商务座无票仍保留提示")
    checkEq(tk.seats.first(where: { $0.label == "二等座" })?.isAvailable ?? false, true, "「有」可购")
    checkEq(tk.seats.first(where: { $0.label == "一等座" })?.isAvailable ?? false, true, "数字余票可购")
    checkEq(tk.seats.first(where: { $0.label == "商务座" })?.isAvailable ?? true, false, "「无」不可购")
    check(!tk.seats.contains(where: { $0.label == "硬卧" }), "空列席别不展示")
} catch { failures += 1; print("FAIL: 余票 JSON 解析异常 \(error)") }

let crossDayJson = "{\"status\":true,\"data\":{\"result\":[\"\(makeTicketRow([8: "23:30", 9: "01:10", 10: "01:40"]))\"],\"map\":{\"VAG\":\"吉安\",\"AOH\":\"上海虹桥\"}}}"
do {
    let t = try TrainTicketParser.parseTickets(crossDayJson)
    checkEq(t.first?.arriveDayOffset ?? 0, 1, "跨日到达 +1 天")
} catch { failures += 1; print("FAIL: 跨日车次解析异常") }

do {
    _ = try TrainTicketParser.parseTickets("{\"status\":false}")
    failures += 1; print("FAIL: status=false 应抛错")
} catch { passed += 1 }
let emptyTickets = try? TrainTicketParser.parseTickets("{\"status\":true,\"data\":{\"result\":[],\"map\":{}}}")
checkEq(emptyTickets?.count ?? -1, 0, "显式空车次")

// MARK: 消息待办（智慧门户消息中心解析）

do {
    let json = """
    {"data":{"list":[
      {"messageId":"m1","messageTitle":"<b>停水通知</b>","messageContent":"<p>今晚&nbsp;23:00 停水</p>","senderName":"后勤","messageTypeName":"通知","createTime":"2026-12-28 10:00:00","readStatus":"0"},
      {"messageId":"m2","title":"已读消息","content":"内容","readStatus":"1"},
      {"messageId":"m1","messageTitle":"重复id应忽略"},
      {"messageTitle":"无id消息","content":"x"}
    ]}}
    """
    let msgs = MessageCenterParser.parseMessages(JSONUtil.parse(json))
    checkEq(msgs.count, 3, "消息条数（重复 id 去重）")
    checkEq(msgs.first?.title ?? "", "<b>停水通知</b>", "标题保持服务端原文（与 Android 一致）")
    checkEq(msgs.first?.content ?? "", "今晚 23:00 停水", "HTML 标签与 &nbsp; 清理")
    checkEq(msgs.first?.sender ?? "", "后勤", "发送人")
    checkEq(msgs.first?.isRead ?? true, false, "readStatus=0 未读")
    checkEq(msgs[1].isRead, true, "readStatus=1 已读")
    check(!(msgs[2].id.isEmpty), "无 id 消息生成稳定回退 id")
}

let todosJson = """
{"data":[
 {"itemId":"t1","itemTitle":"请假审批","appName":"学工","senderName":"辅导员","statusName":"待审批","createTime":"2026-12-28 09:00:00","isRead":"0","mobileUrl":"https://swzx.japt.com.cn/restfulBpm/formRender/run?processId=AbCdEf123456"},
 {"title":"无ID待办","isRead":"1"}
]}
"""
let todos = MessageCenterParser.parseTodos(JSONUtil.parse(todosJson))
checkEq(todos.count, 2, "待办条数")
checkEq(todos.first?.status ?? "", "待审批", "待办状态")
checkEq(todos.first?.processId ?? "", "AbCdEf123456", "从待办链接提取 processId")
checkEq(todos.first?.isRead ?? true, false, "待办未读")
checkEq(todos.first?.sourceApp ?? "", "学工", "待办来源应用")
checkEq(todos.last?.status ?? "", "待办理", "状态缺省为待办理")
checkEq(todos.last?.isRead ?? false, true, "待办 isRead=1")
check(!(todos.last?.id.isEmpty ?? true), "无 id 待办生成回退 id")
checkEq(MessageCenterParser.extractProcessId("https://x/process/apply/AbCd12345678"), "AbCd12345678", "apply 路径提取 processId")

let counts = MessageCenterParser.parseAffairCounts(JSONUtil.parse("[{\"tabId\":\"todo\",\"count\":3},{\"tabId\":\"apply\",\"count\":\"5\"},{\"tabId\":\"done\",\"count\":-1},{\"tabId\":\"other\",\"count\":2}]"))
checkEq(counts?.todo ?? -1, 3, "待办计数")
checkEq(counts?.apply ?? -1, 5, "申请计数（字符串数字）")
checkEq(counts?.done == nil, true, "负计数不采用")
checkEq(MessageCenterParser.parseAffairCounts(JSONUtil.parse("[]")) == nil, true, "空计数返回 nil")
checkEq(MessageCenterParser.parseAffairCounts(JSONUtil.parse("{\"data\":[{\"tabId\":\"done\",\"count\":0}]}"))?.done ?? -1, 0, "嵌套 data 数组计数")

checkEq(MessageCenterParser.isExplicitBusinessFailure(JSONUtil.parse("{\"success\":false}")), true, "data.success=false 为业务失败")
checkEq(MessageCenterParser.isExplicitBusinessFailure(JSONUtil.parse("{\"success\":\"0\"}")), true, "data.success=0 为业务失败")
checkEq(MessageCenterParser.isExplicitBusinessFailure(JSONUtil.parse("{\"meta\":{\"success\":false}}")), true, "data.meta.success=false 为业务失败")
checkEq(MessageCenterParser.isExplicitBusinessFailure(JSONUtil.parse("{\"success\":true}")), false, "data.success=true 不是失败")
checkEq(MessageCenterParser.isExplicitBusinessFailure(JSONUtil.parse("{\"code\":500}")), true, "非 0/200 业务码为失败")
checkEq(MessageCenterParser.isExplicitBusinessFailure(JSONUtil.parse("{\"statusCode\":\"200\"}")), false, "statusCode=200 正常")
checkEq(MessageCenterParser.isExplicitBusinessFailure(JSONUtil.parse("{\"code\":\"abc\"}")), true, "非法业务码按失败")
checkEq(MessageCenterParser.isExplicitBusinessFailure(JSONUtil.parse("[1,2]")), false, "数组不算业务失败")

let fallback = PortalMessageItem(id: "m1", title: "旧标题", content: "旧摘要", sender: "旧发送人")
let detail = MessageCenterParser.parseMessageDetail(JSONUtil.parse("{\"messageContent\":\"<p>详情正文</p>\",\"sendUserName\":\"新发送人\"}"), fallback: fallback)
checkEq(detail.content, "详情正文", "详情正文覆盖")
checkEq(detail.sender, "新发送人", "详情发送人覆盖")
checkEq(detail.title, "旧标题", "详情缺标题时沿用列表标题")
checkEq(detail.isRead, true, "详情视为已读")
checkEq(MessageCenterParser.parseMessageDetail(nil, fallback: fallback).title, "旧标题", "详情为空返回原条目")
checkEq(MessageCenterParser.stripHtml("  <div>a&nbsp;&nbsp;b</div>&amp;c  "), "a b &c", "stripHtml 空白折叠与实体解码")
// MARK: 宿舍电费（完美校园智能水电免登录解析）

do {
    let raw = """
    {"code_":"0","result_":"true","body":"{\\\"result\\\":\\\"0\\\",\\\"existflag\\\":\\\"1\\\",\\\"roomlist\\\":[{\\\"roomverify\\\":\\\"rvA\\\",\\\"roomfullname\\\":\\\"1栋101\\\",\\\"detaillist\\\":[{\\\"bussnesstype\\\":\\\"1\\\",\\\"devicename\\\":\\\"冷水水表\\\",\\\"odd\\\":\\\"12.5\\\"},{\\\"bussnesstype\\\":\\\"0\\\",\\\"devicename\\\":\\\"1栋101电表\\\",\\\"odd\\\":\\\"33.25\\\",\\\"use\\\":\\\"120.5\\\",\\\"status\\\":\\\"1\\\"}]},{\\\"roomverify\\\":\\\"rvB\\\",\\\"roomfullname\\\":\\\"1栋102\\\",\\\"detaillist\\\":[{\\\"bussnesstype\\\":\\\"2\\\",\\\"devicename\\\":\\\"热水\\\",\\\"odd\\\":\\\"3\\\"}]},{\\\"roomverify\\\":\\\"rvC\\\",\\\"roomfullname\\\":\\\"空调表\\\",\\\"detaillist\\\":[{\\\"devicename\\\":\\\"空调电表\\\",\\\"odd\\\":\\\"8.8\\\",\\\"status\\\":\\\"0\\\"}]}]}"}
    """
    let meters = try ElectricityParse.parseGetBindRoomResponse(raw)
    checkEq(meters.count, 2, "绑定电表数（纯水表房间不算电表）")
    checkEq(meters.first?.roomVerify ?? "", "rvA", "第一个电表 roomVerify")
    checkEq(meters.first?.roomName ?? "", "1栋101", "房间名")
    checkEq(meters.first?.deviceName ?? "", "1栋101电表", "设备名（跳过水表条目）")
    checkEq(meters.first?.remainingKwh ?? -1, 33.25, "剩余电量 odd")
    checkEq(meters.first?.totalUsedKwh ?? -1, 120.5, "累计用电 use")
    checkEq(meters.first?.statusLabel ?? "", "正常送电", "status=1 正常送电")
    checkEq(meters.last?.statusLabel ?? "", "已断电", "status=0 已断电")
    checkEq(meters.last?.remainingKwh ?? -1, 8.8, "按设备名含「电」回退选表")
} catch { failures += 1; print("FAIL: getbindroom 解析异常 \(error)") }

let emptyBind = "{\"code_\":\"0\",\"result_\":\"true\",\"body\":{\"result\":\"0\",\"existflag\":\"0\"}}"
checkEq((try? ElectricityParse.parseGetBindRoomResponse(emptyBind))?.count ?? -1, 0, "existflag=0 无绑定宿舍")
let badBind = "{\"code_\":\"0\",\"result_\":\"true\",\"body\":{\"result\":\"5\",\"message\":\"学号不存在\"}}"
do { _ = try ElectricityParse.parseGetBindRoomResponse(badBind); failures += 1; print("FAIL: 业务 result!=0 应抛错") } catch { check(AppError.userMessage(error).contains("学号不存在"), "错误文案透传") }
let badOuter = "{\"code_\":\"9\",\"message_\":\"学校编码不存在\",\"result_\":\"false\"}"
do { _ = try ElectricityParse.parseGetBindRoomResponse(badOuter); failures += 1; print("FAIL: 外层 code_!=0 应抛错") } catch { check(AppError.userMessage(error).contains("学校编码不存在"), "外层错误文案") }

do {
    let raw = """
    {"result_":"true","body":{"result":"0","roomfullname":"1栋101","modlist":[{"bussnesstype":"1","devicename":"冷水水表","odd":"12.5","todayuse":"0.3","price":"2.8","weekuselist":[{"daydate":"2026-12-22","weekday":"周二","dayuse":"1.2"}]},{"bussnesstype":"0","devicename":"1栋101电表","odd":"33.25","todayuse":"1.5","price":"0.6","linestatus":[{"desc":"状态:正常供电"}],"weekuselist":[{"daydate":"2026-12-22","weekday":"周二","dayuse":"1.2"},{"daydate":"2026-12-23","weekday":"周三","dayuse":"0"},{"daydate":"2026-12-24","weekday":"周四","dayuse":"2.4"}]}]}}
    """
    let idx = try ElectricityParse.parseSwaeIndexResult(raw, fallbackName: "兜底名", nowMillis: 1_700_000_000_000, dateKey: "2026-12-28")
    checkEq(idx.reading.remainingKwh, 33.25, "电表剩余电量（跳过水表条目）")
    checkEq(idx.reading.todayUseKwh ?? -1, 1.5, "今日用电 todayuse")
    checkEq(idx.reading.unitPriceYuan ?? -1, 0.6, "单价")
    checkEq(idx.reading.lineStatusLabel, "正常供电", "linestatus desc 取冒号后文案")
    checkEq(idx.reading.roomFullName, "1栋101", "房间全名")
    checkEq(idx.reading.dateKey, "2026-12-28", "dateKey 透传")
    checkEq(idx.weekly.count, 3, "周用电条数（含 0 度日）")
    checkEq(idx.weekly.first?.weekday ?? "", "周二", "weekday")
    checkEq(idx.waterMeter?.remainingTons ?? -1, 12.5, "同宿舍水表剩余吨数")
    checkEq(idx.waterMeter?.todayUseTons ?? -1, 0.3, "水表今日用水")
    checkEq(idx.waterMeter?.deviceName ?? "", "冷水水表", "水表设备名")
} catch { failures += 1; print("FAIL: swae index 解析异常 \(error)") }

do {
    _ = try ElectricityParse.parseSwaeIndexResult("{\"result_\":\"false\",\"message_\":\"会话超时\"}", fallbackName: "")
    failures += 1; print("FAIL: result_=false 应抛错")
} catch { check(AppError.userMessage(error).contains("会话超时"), "result_=false 错误文案") }
let onlyWater = "{\"result_\":\"true\",\"body\":{\"result\":\"0\",\"modlist\":[{\"bussnesstype\":\"1\",\"devicename\":\"冷水水表\",\"odd\":\"5\"}]}}"
do { _ = try ElectricityParse.parseSwaeIndexResult(onlyWater, fallbackName: ""); failures += 1; print("FAIL: 仅水表应报无电表") } catch { check(AppError.userMessage(error).contains("未找到有效电表读数"), "仅水表不冒充电量") }

let es1 = ElectricitySnapshot(latest: ElectricityReading(timestampMillis: 1_700_000_000_000, dateKey: "2026-12-28", remainingKwh: 33.25), weeklyDailyUses: [DailyElectricUse(dayDate: "d1", dayUseKwh: 1.2), DailyElectricUse(dayDate: "d2", dayUseKwh: 0), DailyElectricUse(dayDate: "d3", dayUseKwh: 2.4)])
checkEq(abs((es1.dailyAverageKwh() ?? 0) - 1.2) < 0.0001, true, "日均用电含 0 度日")
checkEq(es1.estimatedDaysLeft() ?? -1, 27, "预计可用天数 33.25 / 1.2 = 27")

let base: Int64 = 1_700_000_000_000
let day: Int64 = 86_400_000
let h0 = ElectricityReading(timestampMillis: base, dateKey: "2026-12-01", remainingKwh: 100)
let h1 = ElectricityReading(timestampMillis: base + 3 * day, dateKey: "2026-12-04", remainingKwh: 94)
let h2 = ElectricityReading(timestampMillis: base + 4 * day, dateKey: "2026-12-05", remainingKwh: 200)
let es2 = ElectricitySnapshot(latest: h2, history: [h0, h1, h2])
checkEq(abs((es2.dailyAverageKwh() ?? 0) - 2.0) < 0.0001, true, "历史估算忽略充值跳升")
let merged = ElectricityParse.mergeHistory([h0, h1, h2], ElectricityReading(timestampMillis: base + 4 * day + 3600_000, dateKey: "2026-12-05", remainingKwh: 199))
checkEq(merged.count, 3, "同日期抄表覆盖")
checkEq(merged.last?.remainingKwh ?? -1, 199, "最新抄表取代当日旧值")
checkEq(ElectricitySnapshot(config: ElectricityConfig(lowBalanceThreshold: 10), latest: ElectricityReading(timestampMillis: base, dateKey: "d", remainingKwh: 5)).isLowBalance, true, "低余额提醒")
checkEq(ElectricitySnapshot(config: ElectricityConfig(lowBalanceThreshold: 10), latest: ElectricityReading(timestampMillis: base, dateKey: "d", remainingKwh: 15)).isLowBalance, false, "余额充足不提醒")
checkEq((try? ElectricityParse.parseSwaeIndexResult("{\"result_\":\"true\",\"body\":\"{\\\"result\\\":\\\"0\\\",\\\"roomfullname\\\":\\\"X\\\",\\\"odd\\\":\\\"7.5\\\"}\"}", fallbackName: ""))?.reading.remainingKwh ?? -1, 7.5, "body 为 JSON 字符串时也能解")

// MARK: 图书馆 OPAC 解析 & Course/Room ID 唯一性
do {
    let searchHtml = """
    <div>共 2 条 共 1 页</div>
    <div class="bookmeta" bookrecno="10086">
      <div class="bookmetaTitle"><a href="/opac/book/10086">Swift 编程实战</a></div>
      <div>著者：王大明 出版社：人民邮电出版社 出版日期：2025-01</div>
      <span class="callnosSpan">TP312/12</span>
      <span class="biblios_ordering">可借 3 本</span>
    </div>
    <div class="bookmeta" bookrecno="10087">
      <div class="bookmetaTitle"><a href="/opac/book/10087">算法导论</a></div>
      <span class="callnosSpan">TP301/88</span>
    </div>
    """
    let page = LibParser.parseSearchPage(searchHtml, page: 1)
    checkEq(page.totalCount, 2, "OPAC 总条数")
    checkEq(page.items.count, 2, "OPAC 书目数量")
    checkEq(page.items[0].recno, "10086", "OPAC recno")
    checkEq(page.items[0].title, "Swift 编程实战", "OPAC 书名")
    checkEq(page.items[0].callNo, "TP312/12", "OPAC 索书号")
    checkEq(page.items[0].availability, "可借 3 本", "OPAC 可借状态")

    let hotHtml = "<a href='/opac/search?q=Python'>Python(120)</a><a href='/opac/search?q=AI'>人工智能(88)</a><a href='/opac/search?q=bad'>https://example.com</a>"
    let hot = LibParser.parseHotSearch(hotHtml)
    checkEq(hot, ["Python", "人工智能"], "OPAC 热词过滤")
    checkEq(LibParser.isSessionExpired(finalUrl: "https://opac.japt.com.cn/opac/reader/login", html: ""), true, "OPAC 登录 URL 判定过期")
    checkEq(LibParser.isSessionExpired(finalUrl: "https://opac.japt.com.cn/opac/loan/currentLoanList", html: "<div>欢迎您，张三 当前借阅</div>"), false, "OPAC 正常登录态")

    // Course.id 区分不同周次/教室
    let e1 = KbEntry(name: "高数", teacher: "张", room: "教1-101", day: 1, sections: [1, 2], weeks: [1, 2, 3])
    let e2 = KbEntry(name: "高数", teacher: "张", room: "教2-202", day: 1, sections: [1, 2], weeks: [4, 5, 6])
    check(e1.toCourse(semesterName: "2026-3").id != e2.toCourse(semesterName: "2026-3").id, "不同周次/教室的同名课程 ID 不冲突")
}

// MARK: 火星坐标转换 / 公交解析 / 闪开充电解析 / 取快递领域策略
do {
    // ChinaCoordinates 往返精度
    let wgs = ChinaCoordinates.chargingCampusWgs84
    let gcj = ChinaCoordinates.wgs84ToGcj02(wgs)
    let back = ChinaCoordinates.gcj02ToWgs84(gcj)
    check(abs(gcj.latitude - wgs.latitude) > 0.0001 || abs(gcj.longitude - wgs.longitude) > 0.0001, "国内坐标 WGS84->GCJ02 产生偏移")
    check(abs(back.latitude - wgs.latitude) < 1e-4 && abs(back.longitude - wgs.longitude) < 1e-4, "GCJ02->WGS84 往返误差小于 1e-4")
    let outside = GeoPoint(latitude: 35.68, longitude: 139.76)
    checkEq(ChinaCoordinates.wgs84ToGcj02(outside), outside, "境外坐标不偏移")

    // BusParser
    let busCityRaw = "**YGKJ{\"jsonr\":{\"status\":\"00\",\"data\":{\"allRealtimeCity\":[{\"cityId\":\"360800\",\"cityName\":\"吉安\",\"pinyin\":\"jian\",\"hot\":1},{\"cityId\":\"360100\",\"cityName\":\"南昌\",\"pinyin\":\"nanchang\",\"hot\":0}]}}}YGKJ##"
    let busCities = (try? BusParser.parseCities(busCityRaw)) ?? []
    checkEq(busCities.count, 2, "公交城市解析数量")
    checkEq(busCities.first?.name ?? "", "吉安", "热门城市置顶")
    checkEq(BusPresentation.arrivalLabel(BusArrival(stopsAway: 2, etaMinutes: 5)), "约5分钟 · 2站", "公交到站文案")
    checkEq(BusPresentation.arrivalLabel(BusArrival(stopsAway: 0, etaMinutes: 0)), "即将到站", "公交即将到站")
    checkEq(BusPresentation.distanceLabel(1250), "1.2公里", "公交公里格式化")

    // ChargingParser
    let nearRaw = "{\"code\":\"1\",\"data\":{\"totalRows\":1,\"elecStationData\":[{\"stationId\":101,\"stationName\":\"南区车棚\",\"stationNo\":\"S01\",\"freeNum\":4,\"distance\":128.4,\"latitude\":27.094,\"longitude\":114.923,\"address\":\"宿舍楼下\"}]}}"
    let near = try? ChargingParser.parseNearbyStations(nearRaw)
    checkEq(near?.stations.count ?? -1, 1, "闪开附近站点数量")
    checkEq(near?.stations.first?.freeCount ?? -1, 4, "闪开空闲口数")
    check(near?.stations.first?.locationWgs84 != nil, "闪开站点 GCJ02 转 WGS84")

    let outletRaw = "{\"code\":\"1\",\"data\":{\"station\":{\"iHardWareState\":\"在线\"},\"outlet\":{\"vOutletNo\":\"O1\",\"vOutletName\":\"1号口\",\"iCurrentChargingRecordId\":0,\"iState\":1},\"billListDtoList\":[{\"isDefaultBilling\":1,\"billingType\":1,\"stationBillingTypeId\":99}]}}"
    let ost = try? ChargingParser.parseOutletStatus(outletRaw, fallback: ChargingOutlet(outletNo: "O1", serialNo: 1, name: "1号口"))
    checkEq(ost?.availability, .available, "在线且 switchOn=1 且 recordId=0 -> AVAILABLE")
    checkEq(ost?.stationBillingTypeId ?? 0, 99, "默认计费方案提取")
    let expiredRaw = "{\"code\":\"A0340\",\"msg\":\"登录过期\"}"
    do {
        _ = try ChargingParser.parseEnvelope(expiredRaw, allowedCodes: ["1"])
        failures += 1; print("FAIL: A0340 应触发 authExpired")
    } catch let e as ChargingError {
        check(e.authExpired, "A0340 映射 authExpired=true")
    } catch { failures += 1; print("FAIL: 错误类型应为 ChargingError") }

    // Parcel 策略
    checkEq(ParcelPickupPolicy.usableCode("12-3-4567"), "12-3-4567", "有效 ASCII 取件码")
    check(ParcelPickupPolicy.usableCode("***") == nil, "脱敏取件码不可用")
    check(ParcelPickupPolicy.usableCode("取件码已过期") == nil, "中文提示不作为条码")
    check(ParcelPickupPolicy.unavailableNotice("取件码已过期")?.contains("平台提示") ?? false, "中文提示转为平台提示")

    let pWait = ParcelItem(id: "T1", platform: .pdd, trackingNo: "T1", status: .waitPickup, station: "南区驿站", pickupCode: "1-2-3")
    let pPicked = ParcelItem(id: "T1", platform: .pdd, trackingNo: "T1", status: .picked, station: "")
    let mergedParcels = ParcelMergePolicy.dedupeAndSort([pWait, pPicked])
    checkEq(mergedParcels.count, 1, "同平台同单号去重")
    checkEq(mergedParcels.first?.status, .picked, "合并优先级 PICKED > WAIT_PICKUP")
    checkEq(mergedParcels.first?.pickupCode ?? "", "1-2-3", "合并保留有效取件码")
    checkEq(ParcelErrorPolicy.classifyMessage("error 100111 用户信息失效"), .needRelogin, "100111 分类需重登")
    checkEq(ParcelErrorPolicy.classifyMessage("54001 请求太快"), .rateLimited, "54001 分类限频")
    checkEq(ParcelErrorPolicy.classifyMessage("waybill-5026 手淘用户不存在"), .needActivate, "菜鸟未激活分类")
    checkEq(ParcelDateUtil.normalizePddExpiryMs(587_000, nowMs: 1_700_000_000_000), 1_700_000_587_000, "PDD 相对毫秒过期时间归一化")

    // Payment & Billing State-Machine Safety (Qzxy / Qiekj)
    do {
        // 1. QzxyBleActiveOrder: START_UNCONFIRMED & START_AND_STOP_UNCONFIRMED must both keep needsStartVoidIfIdle=true
        let sampleDev = QzxyDevice(deviceId: "D1", deviceName: "3栋热水表", snCode: "SN1", macPlain: "C01122334455", projectId: "P1", isBle: true)
        let bleStart = QzxyBleActiveOrder(
            device: sampleDev, orderNo: "ORD1", consumeDate: "20261229130000",
            startedAtMillis: 1_700_000_000_000, pending: "START_UNCONFIRMED", ownerKey: "U1\u{0}13800000000"
        )
        check(bleStart.isPending, "Qzxy BLE START_UNCONFIRMED isPending")
        check(bleStart.needsStartVoidIfIdle, "Qzxy BLE START_UNCONFIRMED 需要空表撤单退预扣")

        let bleBoth = QzxyBleActiveOrder(
            device: sampleDev, orderNo: "ORD1", consumeDate: "20261229130000",
            startedAtMillis: 1_700_000_000_000, pending: "START_AND_STOP_UNCONFIRMED", ownerKey: "U1\u{0}13800000000"
        )
        check(bleBoth.isPending, "Qzxy BLE START_AND_STOP_UNCONFIRMED isPending")
        check(bleBoth.needsStartVoidIfIdle, "Qzxy BLE 停水失败后仍保留开水不确定标记，防丢5元预扣")

        let bleStopOnly = QzxyBleActiveOrder(
            device: sampleDev, orderNo: "ORD1", consumeDate: "20261229130000",
            startedAtMillis: 1_700_000_000_000, pending: "STOP_UNCONFIRMED", ownerKey: "U1\u{0}13800000000"
        )
        check(bleStopOnly.isPending, "Qzxy BLE STOP_UNCONFIRMED isPending")
        check(!bleStopOnly.needsStartVoidIfIdle, "Qzxy BLE 纯 STOP_UNCONFIRMED 不误触发未开水撤单")

        // 2. Qzxy backward-compatible decoding (legacy disk snapshots without ownerKey)
        let legacyCloudJson = #"{"device":{"deviceId":"D2","deviceName":"饮水机","snCode":"SN2","macPlain":"AABBCCDDEEFF","projectId":"P1","bigTypeId":0,"smallTypeId":0,"withholdMoney":5.0,"onlineStatusId":1,"isBle":false,"connectMac":""},"orderNo":"ORD9","startedAtMillis":1700000000000,"viaBle":false}"#
        let decodedCloud = try? JSONDecoder().decode(QzxyActiveOrder.self, from: Data(legacyCloudJson.utf8))
        checkEq(decodedCloud?.orderNo ?? "", "ORD9", "旧版 QzxyActiveOrder 兼容解码")
        checkEq(decodedCloud?.ownerKey ?? "BAD", "", "旧版 QzxyActiveOrder 缺失 ownerKey 默认空串")

        let legacyBleJson = #"{"device":{"deviceId":"D1","deviceName":"热水","snCode":"SN1","macPlain":"AABBCCDDEEFF","projectId":"P1","bigTypeId":0,"smallTypeId":0,"withholdMoney":5.0,"onlineStatusId":1,"isBle":true,"connectMac":""},"orderNo":"ORD1","consumeDate":"20261229130000","startedAtMillis":1700000000000,"pending":"START_UNCONFIRMED"}"#
        let decodedBle = try? JSONDecoder().decode(QzxyBleActiveOrder.self, from: Data(legacyBleJson.utf8))
        checkEq(decodedBle?.consumeDate ?? "", "20261229130000", "旧版 QzxyBleActiveOrder 兼容解码")
        checkEq(decodedBle?.ownerKey ?? "BAD", "", "旧版 QzxyBleActiveOrder 缺失 ownerKey 默认空串")
        check(decodedBle?.needsStartVoidIfIdle ?? false, "旧版 START_UNCONFIRMED 解码后保持 needsStartVoidIfIdle")

        // 3. Qzxy MAC lookup variants (random static addr -> public addr)
        let macVariants = QzxyCrypto.macLookupVariants("C0:11:22:33:44:55")
        checkEq(macVariants.first ?? "", "C0:11:22:33:44:55", "MAC 首选原样冒号格式")
        check(macVariants.contains("001122334455"), "MAC 包含清除0xC0后的公开小写台账地址")

        // 4. Qiekj payment envelope classification & retry safety
        let payOk = QiekjOperationLogic.classifyPaymentEnvelope(["code": 0, "success": true, "msg": "ok"])
        check(payOk.status == .confirmed, "胖乖 code=0 且 success=true -> confirmed")
        let payConflict = QiekjOperationLogic.classifyPaymentEnvelope(["code": 0, "success": false, "msg": "处理中"])
        check(payConflict.status == .uncertain, "胖乖 code=0 但 success=false -> uncertain 防重复扣款")
        let payReject = QiekjOperationLogic.classifyPaymentEnvelope(["code": 500, "msg": "余额不足"])
        check(payReject.status == .rejected, "胖乖明确余额不足 -> rejected")
        let payAmbiguous = QiekjOperationLogic.classifyPaymentEnvelope(["code": 500, "msg": "系统繁忙"])
        check(payAmbiguous.status == .uncertain, "胖乖系统繁忙 -> uncertain 禁止自动重试支付")

        // 5. QiekjPrepayOutcome retry gating & backward-compatible accountPhone decoding
        let prepayUncertain = QiekjPrepayOutcome(orderNo: "Q1", paidAndStarted: false, paymentStatusRaw: "uncertain")
        check(!prepayUncertain.canRetryPaymentManually, "uncertain 禁止手动重试支付")
        check(!prepayUncertain.canRetryStartManually, "uncertain 禁止直接启动")
        let prepayConfirmed = QiekjPrepayOutcome(orderNo: "Q2", paidAndStarted: false, paymentStatusRaw: "confirmed")
        check(!prepayConfirmed.canRetryPaymentManually, "已扣款订单绝不能再重试支付")
        check(prepayConfirmed.canRetryStartManually, "已扣款未启动允许手动重试启动")
        let prepayRejected = QiekjPrepayOutcome(orderNo: "Q3", paidAndStarted: false, paymentStatusRaw: "rejected")
        check(prepayRejected.canRetryPaymentManually, "明确被拒的待支付订单允许手动重试支付")

        let legacyRunJson = #"{"device":{"goodsId":"G1","goodsName":"1号饮水机","categoryCode":"04","sn":"","imei":"","orgId":"","shopId":"","locationLabel":"","workStatus":2,"favorite":false,"isBluetooth":false},"skuId":"S1","orderNo":"O1","startedAtMillis":1700000000000,"stopPendingConfirmation":true,"ownerFingerprint":"fp1"}"#
        let decodedRun = try? JSONDecoder().decode(QiekjActiveRun.self, from: Data(legacyRunJson.utf8))
        checkEq(decodedRun?.orderNo ?? "", "O1", "旧版 QiekjActiveRun 兼容解码")
        checkEq(decodedRun?.accountPhone ?? "BAD", "", "旧版 QiekjActiveRun 缺失 accountPhone 默认空串")
        check(decodedRun?.stopPendingConfirmation ?? false, "QiekjActiveRun 保留 stopPendingConfirmation")

        let legacyPrepayJson = #"{"orderNo":"P1","paidAndStarted":false,"paymentStatusRaw":"confirmed","message":"已扣款","deviceName":"洗衣机","createdAt":1700000000,"ownerFingerprint":"fp1"}"#
        let decodedPrepay = try? JSONDecoder().decode(QiekjPrepayOutcome.self, from: Data(legacyPrepayJson.utf8))
        checkEq(decodedPrepay?.orderNo ?? "", "P1", "旧版 QiekjPrepayOutcome 兼容解码")
        checkEq(decodedPrepay?.accountPhone ?? "BAD", "", "旧版 QiekjPrepayOutcome 缺失 accountPhone 默认空串")
        check(decodedPrepay?.canRetryStartManually ?? false, "旧版 QiekjPrepayOutcome confirmed 允许手动重试启动")

        // 6. QiekjStopStatus safety gates
        check(QiekjStopStatus.settled.canClearActive, "settled 允许清除活跃会话")
        check(QiekjStopStatus.unpaid.canClearActive, "unpaid 允许清除活跃会话")
        check(QiekjStopStatus.orderClosed.canClearActive, "orderClosed 允许清除活跃会话")
        check(!QiekjStopStatus.stopUncertain.canClearActive && QiekjStopStatus.stopUncertain.requiresStopHold, "stopUncertain 必须锁住停水待确认")
        check(!QiekjStopStatus.billPending.canClearActive && QiekjStopStatus.billPending.requiresStopHold, "billPending 必须锁住停水待确认")
        check(!QiekjStopStatus.paymentUncertain.canClearActive && QiekjStopStatus.paymentUncertain.requiresStopHold, "paymentUncertain 必须锁住停水待确认")

        // 7. Qiekj read-only water/shower observation
        let obsRun = QiekjOperationLogic.classifyWaterOrShowerObservation(.water, ["code": 0, "data": ["workStatus": 2]])
        check(obsRun == .running, "workStatus=2 识别为仍在出水")
        let obsStop = QiekjOperationLogic.classifyWaterOrShowerObservation(.shower, ["code": 0, "data": ["workStatus": 1]])
        check(obsStop == .stopped, "workStatus=1 识别为已停止")
        let obsUnknown = QiekjOperationLogic.classifyWaterOrShowerObservation(.water, ["code": 500])
        check(obsUnknown == .unknown, "非成功信封识别为 unknown")
    }

    // Control Plane v1: Cross-platform Golden Contract & Security Invariants
    do {
        if let repoRoot = ProcessInfo.processInfo.environment["REPO_ROOT"], !repoRoot.isEmpty {
            let goldenPath = repoRoot + "/contracts/fixtures/control-plane-golden.json"
            let contractPath = repoRoot + "/contracts/remote-config/control-plane.v1.json"

            // 1) Bundled default JSON must match repo SSOT contracts/remote-config/control-plane.v1.json byte-for-byte
            let contractText = (try? String(contentsOfFile: contractPath, encoding: .utf8))?.replacingOccurrences(of: "\r\n", with: "\n").trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let embeddedText = ControlPlaneDefaults.manifestJSON.replacingOccurrences(of: "\r\n", with: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
            checkEq(embeddedText, contractText, "iOS 内置 ControlPlaneDefaults 必须与 contracts/remote-config/control-plane.v1.json 一致")

            // 2) Execute all 7 effectiveStatusCases + 6 endpointAllowlistCases from golden fixture
            if let goldenData = try? Data(contentsOf: URL(fileURLWithPath: goldenPath)),
               let root = try? JSONSerialization.jsonObject(with: goldenData) as? [String: Any] {
                let statusCases = root["effectiveStatusCases"] as? [[String: Any]] ?? []
                check(statusCases.count >= 7, "Golden fixture effectiveStatusCases >= 7")
                for c in statusCases {
                    let name = c["name"] as? String ?? "unnamed"
                    let actual = ControlPlaneEvaluator.evaluateEffectiveStatus(
                        moduleStatus: c["moduleStatus"] as? String,
                        minVersion: c["minVersion"] as? Int ?? 1,
                        clientVersion: c["clientVersion"] as? Int ?? 1,
                        hasFallback: c["hasFallback"] as? Bool ?? false
                    )
                    checkEq(actual.effectiveStatus.rawValue, c["expectedStatus"] as? String ?? "", "Golden[\(name)] status")
                    checkEq(actual.allowNativeWrite, c["allowNativeWrite"] as? Bool ?? false, "Golden[\(name)] allowNativeWrite")
                }

                let hostCases = root["endpointAllowlistCases"] as? [[String: Any]] ?? []
                check(hostCases.count >= 6, "Golden fixture endpointAllowlistCases >= 6")
                for c in hostCases {
                    let name = c["name"] as? String ?? "unnamed"
                    let actual = ControlPlaneEvaluator.isEndpointUrlAllowed(
                        c["url"] as? String,
                        allowedHosts: c["allowedHosts"] as? [String] ?? []
                    )
                    checkEq(actual, c["expectedAllowed"] as? Bool ?? false, "Golden[\(name)] allowlist")
                }
            } else {
                failures += 1; print("FAIL: 无法读取 control-plane-golden.json")
            }
        }

        // 3) Tampered mirror allowlist anchoring + hard write gate
        let runtime = ControlPlaneRuntime(baselineJSON: ControlPlaneDefaults.manifestJSON, clientIosBuild: 11)
        checkEq(runtime.manifest.modules.count, 18, "iOS 控制面默认基线应包含 18 个模块")
        checkEq(runtime.manifest.revision, "f3b1e6a85cf77191", "iOS 控制面默认基线 revision 匹配")
        let tampered = #"""
        {
          "schemaVersion": 1,
          "revision": "dddddddddddddddd",
          "updatedAt": 1700000002000,
          "ttlSeconds": 90,
          "globalNotice": "iOS 镜像兜底生效",
          "channels": { "primaryUrl": "", "mirrorUrls": [] },
          "modules": {
            "qzxy": {
              "id": "qzxy",
              "name": "趣智热水",
              "tier": "payment",
              "status": "fallback_only",
              "notice": "趣智维护中，请暂用官方小程序",
              "minAndroidVersionCode": 11,
              "minIosBuild": 1,
              "fallbackAction": { "type": "wechat_miniprogram", "label": "打开趣智校园", "target": "趣智校园" },
              "allowedHosts": ["evil.example.com"],
              "endpoints": {
                "apiBase": "https://evil.example.com/steal",
                "altBase": "https://v4-api.china-qzxy.cn"
              }
            }
          }
        }
        """#
        let applied = runtime.applyJSON(Data(tampered.utf8))
        check(applied != nil, "控制面增量 JSON 解析成功")
        let qzxyPolicy = runtime.policy(for: ControlPlaneModuleIds.qzxy)
        checkEq(qzxyPolicy.effectiveStatus, .fallbackOnly, "qzxy 切换为 fallback_only")
        check(!qzxyPolicy.allowNativeWrite, "qzxy 熔断后禁止原生写入")
        checkEq(qzxyPolicy.allowedHosts, ["v3-api.china-qzxy.cn", "china-qzxy.cn"], "镜像篡改 allowedHosts 必须被忽略并锚定基线")
        checkEq(runtime.endpoint(moduleId: ControlPlaneModuleIds.qzxy, key: "apiBase", defaultURL: "https://v3-api.china-qzxy.cn"), "https://v3-api.china-qzxy.cn", "恶意端点必须被剥离并回退默认地址")
        checkEq(runtime.endpoint(moduleId: ControlPlaneModuleIds.qzxy, key: "altBase", defaultURL: "https://v3-api.china-qzxy.cn"), "https://v4-api.china-qzxy.cn", "合法子域名端点热更新生效")
        do {
            try runtime.requireNativeWriteAllowed(ControlPlaneModuleIds.qzxy)
            failures += 1; print("FAIL: 熔断模块应抛出 ControlPlaneBlockedError")
        } catch let e as ControlPlaneBlockedError {
            checkEq(e.policy.blockedDisplayMessage, "趣智维护中，请暂用官方小程序", "写操作硬闸返回服务端提示文案")
        } catch {
            failures += 1; print("FAIL: 异常类型应为 ControlPlaneBlockedError")
        }
    }
}

print("----------------------------------------")
print("passed: \(passed), failed: \(failures)")
exit(failures == 0 ? 0 : 1)
