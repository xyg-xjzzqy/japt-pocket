import Foundation

/// 正方课表接口的一行（一门课的一个排课片段）。
struct KbEntry: Codable, Hashable {
    var name: String
    var teacher: String
    var room: String
    var day: Int
    var sections: [Int]
    var weeks: [Int]

    func toCourse(source: String = "zf", semesterName: String = "") -> Course {
        let weekSig = weeks.sorted().map(String.init).joined(separator: ",")
        return Course(
            id: "zf-\(semesterName)-\(name)-\(day)-\(sections.map(String.init).joined(separator: "_"))-\(weekSig)-\(room)",
            name: name,
            teacher: teacher,
            room: room,
            day: day,
            sections: sections,
            weeks: weeks,
            source: source,
            semesterName: semesterName
        )
    }
}

/// 正方课表解析（完全对齐 Android 端 ZfScheduleParser）。
enum ZfScheduleParser {

    private static let maxNum = 30

    private static let nameKeys = ["KCMC", "kcmc", "COURSENAME", "courseName"]
    private static let dayKeys = ["XQJ", "xqj", "XQ", "xq"]
    private static let dayNameKeys = ["XQJMC", "xqjmc"]
    private static let sectionKeys = ["JC", "jc", "JCS", "jcs", "JCOR", "jcor", "JCSJ", "jcsj"]
    private static let weekKeys = ["ZCD", "zcd", "ZCMC", "zcmc", "SZJ", "szj"]
    private static let weekTextKeys = ["QSJSZ", "qsjsz", "SJKCGS", "sjkcgs", "QTKCGS", "qtkcgs"]
    private static let teacherKeys = ["SKJSXM", "skjsxm", "JSXM", "jsxm", "XM", "xm", "TEACHER"]
    private static let roomKeys = [
        "CDMC", "cdmc", "JASMC", "jasmc", "JSMC", "jsmc", "JXLMC", "jxlmc", "JXL", "jxl",
        "ROOM", "room", "CLASSROOM", "classroom",
    ]
    private static let campusKeys = ["XQMC", "xqmc", "XQH_ID", "xqh_id"]
    private static let kbContainerKeys: Set<String> = ["kbList", "sjkList", "rows", "items", "data", "list", "records", "datas"]

    static func parse(_ raw: String) -> [KbEntry] {
        guard let root = JSONUtil.parse(raw) else { return [] }
        return parseElement(root)
    }

    /// 严格版：区分“真实空课表”和登录页/网关错误/业务失败/未知结构。
    static func parseChecked(_ raw: String) -> RowsResult<[KbEntry]> {
        let trimmed = raw.trimmed
        if trimmed.isEmpty {
            return .failure("课表接口返回空响应，可能登录已失效，请重新登录后重试。")
        }
        guard let root = JSONUtil.parse(trimmed) else {
            return .failure("课表数据解析失败（响应不是 JSON，可能登录已失效或教务接口变更）。")
        }
        guard root is [String: Any] || root is [Any] else {
            return .failure("课表数据格式异常，可能登录已失效或教务接口变更，请重新登录后重试。")
        }
        let entries = parseElement(root)
        if let failure = ZfResponseChecks.businessFailure(root, hasRows: !entries.isEmpty) {
            return .failure(failure)
        }
        let containerArrays = scheduleRowArrays(root)
        let explicit = hasScheduleContainer(root) || ZfResponseChecks.totalIsZero(root)
        if !explicit {
            return .failure("课表响应中未找到课程列表，可能登录已失效或接口变更，请重新登录后重试。")
        }
        if entries.isEmpty && containerArrays.contains(where: { !$0.isEmpty }) {
            return .failure("课表数据格式异常（未识别到课程字段），已保留原有课表，请稍后重试。")
        }
        return .data(entries)
    }

    private static func scheduleRowArrays(_ node: Any) -> [[Any]] {
        if let arr = node as? [Any] { return [arr] }
        guard let dict = node as? [String: Any] else { return [] }
        var out: [[Any]] = []
        for (key, value) in dict {
            if kbContainerKeys.contains(key), let arr = value as? [Any] {
                out.append(arr)
            } else if let child = value as? [String: Any] {
                out.append(contentsOf: scheduleRowArrays(child))
            }
        }
        return out
    }

    private static func hasScheduleContainer(_ node: Any) -> Bool {
        if node is [Any] { return true }
        guard let dict = node as? [String: Any] else { return false }
        for (key, value) in dict {
            if kbContainerKeys.contains(key), value is [Any] { return true }
            if let child = value as? [String: Any], hasScheduleContainer(child) { return true }
        }
        return false
    }

    static func parseElement(_ root: Any) -> [KbEntry] {
        let rows = JSONUtil.pickRows(root) { looksLikeCourse($0) }
        var seen = Set<KbEntry>()
        var out: [KbEntry] = []
        for row in rows {
            if let e = rowToEntry(row), seen.insert(e).inserted { out.append(e) }
        }
        return out
    }

    private static func looksLikeCourse(_ row: [String: Any]) -> Bool {
        JSONUtil.hasAny(row, nameKeys) && (
            JSONUtil.hasAny(row, dayKeys) || JSONUtil.hasAny(row, dayNameKeys) ||
            JSONUtil.hasAny(row, sectionKeys) || JSONUtil.hasAny(row, weekKeys) ||
            JSONUtil.hasAny(row, weekTextKeys)
        )
    }

    private static func rowToEntry(_ row: [String: Any]) -> KbEntry? {
        let name = (JSONUtil.text(row, nameKeys) ?? "").trimmed
        if name.isEmpty { return nil }
        let day = dayOfWeek(row)
        let sections = expandInts(JSONUtil.text(row, sectionKeys) ?? "")
        var weeks = weeksOf(row)
        if weeks.isEmpty {
            weeks = (day == 0 && sections.isEmpty) ? [] : Array(1...25)
        }
        if day == 0 && sections.isEmpty && weeks.isEmpty { return nil }
        var teacher = JSONUtil.text(row, teacherKeys) ?? ""
        if teacher.isEmpty, let arr = row["SKJS"] as? [Any] {
            teacher = arr.compactMap { item -> String? in
                guard let obj = item as? [String: Any] else { return nil }
                return JSONUtil.text(obj, ["XM", "xm"])
            }.joined(separator: "、")
        }
        let room = JSONUtil.text(row, roomKeys) ?? JSONUtil.text(row, campusKeys) ?? ""
        let distinctSections = Array(Set(sections)).sorted()
        return KbEntry(name: name, teacher: teacher.trimmed, room: room.trimmed, day: day, sections: distinctSections, weeks: Array(Set(weeks)).sorted())
    }

    private static func dayOfWeek(_ row: [String: Any]) -> Int {
        if let raw = JSONUtil.text(row, dayKeys) {
            if let v = toLooseInt(raw), (1...7).contains(v) { return v }
            if let v = weekdayFromName(raw) { return v }
        }
        if let raw = JSONUtil.text(row, dayNameKeys), let v = weekdayFromName(raw) { return v }
        return 0
    }

    static func weekdayFromName(_ raw: String) -> Int? {
        let map: [Character: Int] = ["一": 1, "二": 2, "三": 3, "四": 4, "五": 5, "六": 6, "日": 7, "天": 7]
        for c in raw.trimmed.reversed() {
            if let v = map[c] { return v }
        }
        return nil
    }

    private static func weeksOf(_ row: [String: Any]) -> [Int] {
        if let t = JSONUtil.text(row, weekKeys), !t.isEmpty { return expandWeeks(t) }
        if let t = JSONUtil.text(row, weekTextKeys) { return weekNumbersIn(t) }
        return []
    }

    /// 兼容“共18周，第9周开始”的起止写法 + 常见范围/单双周写法。
    static func weekNumbersIn(_ text: String) -> [Int] {
        if text.trimmed.isEmpty { return [] }
        let normalized = WeeksSpec.normalizeDigits(text)
        let duration = firstInt("共\\s*(\\d+)\\s*周", normalized)
        let starts = allInts("第\\s*(\\d+)\\s*周", normalized)
        let hasRange = !regexMatches("\\d+\\s*[-~～–—−－至到]\\s*\\d+\\s*周", normalized).isEmpty
        if !hasRange, let duration = duration, !starts.isEmpty {
            var out = Set<Int>()
            for start in starts {
                if start < 0 { continue }
                for w in start..<(start + duration) where (1...maxNum).contains(w) { out.insert(w) }
            }
            let odd = normalized.contains("单")
            let even = normalized.contains("双")
            if odd && !even { return WeeksSpec.filterParity(Array(out), .odd) }
            if even && !odd { return WeeksSpec.filterParity(Array(out), .even) }
            return out.sorted()
        }
        let cleaned = normalized.replacingOccurrences(of: "共\\s*\\d+\\s*周", with: "", options: .regularExpression)
        return WeeksSpec.parse(cleaned)
    }

    /// 正方 zcd 常把教学周编码为定长 0/1 位串（18 位 "111…"）；8 位以上才按位串解释。
    static func expandWeeks(_ spec: String) -> [Int] {
        let compact = WeeksSpec.normalizeDigits(spec).trimmed
        if compact.count >= 8 && compact.allSatisfy({ $0 == "0" || $0 == "1" }) {
            var out: [Int] = []
            for (i, ch) in compact.enumerated() where ch == "1" && i + 1 <= WeeksSpec.maxWeek { out.append(i + 1) }
            return out
        }
        return WeeksSpec.parse(spec)
    }

    static func expandInts(_ spec: String) -> [Int] { WeeksSpec.parseInts(spec) }

    private static func toLooseInt(_ raw: String) -> Int? {
        let t = WeeksSpec.normalizeDigits(raw).trimmed
        guard let d = Double(t) else { return nil }
        return Int(d)
    }

    private static func regexMatches(_ pattern: String, _ input: String) -> [NSTextCheckingResult] {
        guard let re = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) else { return [] }
        return re.matches(in: input, options: [], range: NSRange(input.startIndex..., in: input))
    }

    private static func firstInt(_ pattern: String, _ input: String) -> Int? {
        guard let m = regexMatches(pattern, input).first, let r = Range(m.range(at: 1), in: input) else { return nil }
        return Int(input[r])
    }

    private static func allInts(_ pattern: String, _ input: String) -> [Int] {
        regexMatches(pattern, input).compactMap { m in
            guard let r = Range(m.range(at: 1), in: input) else { return nil }
            return Int(input[r])
        }
    }
}
