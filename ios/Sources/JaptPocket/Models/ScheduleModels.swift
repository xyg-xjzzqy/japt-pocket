import Foundation

// MARK: - 作息时间

struct TimeSlot: Codable, Hashable, Identifiable {
    var index: Int
    var start: String = ""
    var end: String = ""
    var label: String = ""

    var id: Int { index }
    var startMinutes: Int? { CampusTime.parseHM(start) }
    var endMinutes: Int? { CampusTime.parseHM(end) }

    var rangeText: String {
        if !start.isEmpty && !end.isEmpty { return "\(start)-\(end)" }
        if !start.isEmpty { return start }
        return label
    }

    var displayRange: String {
        let r = rangeText
        return r.isEmpty ? "第\(index)节" : r
    }
}

enum ScheduleDefaults {
    static let winterSlots: [TimeSlot] = [
        TimeSlot(index: 1, start: "08:15", end: "09:00"),
        TimeSlot(index: 2, start: "09:10", end: "09:55"),
        TimeSlot(index: 3, start: "10:20", end: "11:05"),
        TimeSlot(index: 4, start: "11:15", end: "12:00"),
        TimeSlot(index: 5, start: "14:00", end: "14:45"),
        TimeSlot(index: 6, start: "14:55", end: "15:40"),
        TimeSlot(index: 7, start: "15:50", end: "16:35"),
        TimeSlot(index: 8, start: "16:45", end: "17:30", label: "学校称「第7+节」"),
        TimeSlot(index: 9, start: "19:00", end: "19:45", label: "学校称「第8节」"),
        TimeSlot(index: 10, start: "19:55", end: "20:40", label: "学校称「第9节」"),
    ]

    static let summerSlots: [TimeSlot] = [
        TimeSlot(index: 1, start: "08:15", end: "09:00"),
        TimeSlot(index: 2, start: "09:10", end: "09:55"),
        TimeSlot(index: 3, start: "10:20", end: "11:05"),
        TimeSlot(index: 4, start: "11:15", end: "12:00"),
        TimeSlot(index: 5, start: "14:30", end: "15:15"),
        TimeSlot(index: 6, start: "15:25", end: "16:10"),
        TimeSlot(index: 7, start: "16:20", end: "17:05"),
        TimeSlot(index: 8, start: "17:15", end: "18:00", label: "学校称「第7+节」"),
        TimeSlot(index: 9, start: "19:00", end: "19:45", label: "学校称「第8节」"),
        TimeSlot(index: 10, start: "19:55", end: "20:40", label: "学校称「第9节」"),
    ]

    static func slots(preset: String) -> [TimeSlot] {
        preset == "summer" ? summerSlots : winterSlots
    }

    /// 本地兜底学期（与 Android 端 ScheduleDefaults.defaultSemester 一致）。
    static func defaultSemester(today: Date = Date()) -> Semester {
        let c = CampusTime.components(today)
        let year = c.year ?? 2026
        let month = c.month ?? 9
        let startYear = month >= 9 ? year : year - 1
        let term: Int
        if month >= 9 || month <= 2 { term = 1 }
        else if month <= 6 { term = 2 }
        else { term = 3 }
        let startDate = term == 1 ? "\(startYear)-09-01" : "\(startYear + 1)-03-02"
        return Semester(name: "\(startYear)-\(startYear + 1)", term: term, startDate: startDate, totalWeeks: 18, isActive: true)
    }
}

struct Semester: Codable, Hashable {
    var name: String = ""
    var term: Int = 1
    var startDate: String = ""
    var totalWeeks: Int = 18
    var isActive: Bool = true

    var start: Date? { CampusTime.parseDay(startDate) }

    var termLabel: String { (1...3).contains(term) ? "第\(term)学期" : "" }

    var label: String {
        [name, termLabel].filter { !$0.isEmpty }.joined(separator: " ")
    }
}

// MARK: - 课程

struct Course: Codable, Hashable, Identifiable {
    var id: String = UUID().uuidString
    var name: String = ""
    var teacher: String = ""
    var room: String = ""
    var campus: String = ""
    var note: String = ""
    var day: Int = 0
    var sections: [Int] = []
    var weeks: [Int] = []
    var source: String = "zf"
    var semesterName: String = ""

    var isPlaced: Bool { (1...7).contains(day) && !sections.isEmpty }
}

struct CourseSession: Identifiable, Hashable {
    let id: String
    let course: Course
    let date: Date
    let week: Int
    let sections: [Int]
    let startMin: Int?
    let endMin: Int?

    var day: Int { CampusTime.weekdayIndex(date) }
    var hasTime: Bool { startMin != nil && endMin != nil }

    var timeRangeText: String {
        guard let s = startMin, let e = endMin else { return "" }
        return "\(CampusTime.hmString(s))-\(CampusTime.hmString(e))"
    }

    var sectionText: String {
        guard let first = sections.first, let last = sections.last else { return "" }
        return first == last ? "第\(first)节" : "第\(first)-\(last)节"
    }
}

// MARK: - 周次文本解析（与 Android WeeksSpec 同语义）

enum WeeksSpec {
    static let maxWeek = 30

    enum Parity { case all, odd, even }

    static func normalizeDigits(_ raw: String) -> String {
        var out = ""
        for scalar in raw.unicodeScalars {
            let v = scalar.value
            if (0xFF10...0xFF19).contains(v), let u = Unicode.Scalar(v - 0xFF10 + 0x30) {
                out.unicodeScalars.append(u)
            } else {
                out.unicodeScalars.append(scalar)
            }
        }
        return out
    }

    private static func replaceRegex(_ pattern: String, _ template: String, _ input: String) -> String {
        guard let re = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) else { return input }
        let range = NSRange(input.startIndex..., in: input)
        return re.stringByReplacingMatches(in: input, options: [], range: range, withTemplate: template)
    }

    private static func matches(_ pattern: String, _ input: String) -> [NSTextCheckingResult] {
        guard let re = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) else { return [] }
        return re.matches(in: input, options: [], range: NSRange(input.startIndex..., in: input))
    }

    private static func group(_ m: NSTextCheckingResult, _ i: Int, _ input: String) -> String? {
        guard i < m.numberOfRanges, let r = Range(m.range(at: i), in: input) else { return nil }
        return String(input[r])
    }

    static func normalizeText(_ spec: String) -> String {
        if spec.isEmpty { return "" }
        var s = ""
        for scalar in spec.unicodeScalars {
            let v = scalar.value
            if (0xFF10...0xFF19).contains(v), let u = Unicode.Scalar(v - 0xFF10 + 0x30) {
                s.unicodeScalars.append(u)
            } else if ["，", "、", "；", ";", "|", "/", "′", "’", "‘", "`", "'"].contains(Character(scalar)) {
                s.append(",")
            } else if ["～", "∼", "~", "–", "—", "−", "－"].contains(Character(scalar)) {
                s.append("-")
            } else {
                s.unicodeScalars.append(scalar)
            }
        }
        s = replaceRegex("\\s*-\\s*", "-", s)
        s = replaceRegex("[至到]", "-", s)
        s = replaceRegex("\\s*[（(]\\s*([单双])(?:周)?\\s*[)）]", "$1", s)
        s = replaceRegex("(?<=[\\d周)）])\\s*(?=[单双])", "", s)
        s = replaceRegex("[\\s\\u00A0\\u3000]+", ",", s)
        s = s.replacingOccurrences(of: "小节", with: "")
        s = s.replacingOccurrences(of: "第", with: "")
        s = s.replacingOccurrences(of: "节", with: "")
        s = s.replacingOccurrences(of: "周", with: "")
        for ch in ["（", "）", "(", ")", "[", "]", "【", "】"] {
            s = s.replacingOccurrences(of: ch, with: "")
        }
        s = s.replacingOccurrences(of: "—", with: "-")
        s = replaceRegex(",+", ",", s)
        s = s.trimmingCharacters(in: .whitespacesAndNewlines)
        while s.hasPrefix(",") { s.removeFirst() }
        while s.hasSuffix(",") { s.removeLast() }
        return s
    }

    static func filterParity(_ values: [Int], _ parity: Parity) -> [Int] {
        let filtered = values.filter { v in
            guard (1...maxWeek).contains(v) else { return false }
            switch parity {
            case .all: return true
            case .odd: return v % 2 == 1
            case .even: return v % 2 == 0
            }
        }
        return Array(Set(filtered)).sorted()
    }

    static func range(_ from: Int, _ to: Int, _ parity: Parity = .all) -> [Int] {
        let lo = min(from, to)
        let hi = max(from, to)
        let lower = min(max(lo, 1), maxWeek)
        let upper = min(max(hi, lower), maxWeek)
        guard lower <= upper else { return [] }
        return filterParity(Array(lower...upper), parity)
    }

    static func parse(_ spec: String) -> [Int] {
        let text = normalizeText(spec)
        if text.isEmpty { return [] }
        var result = Set<Int>()
        var pendingParity: Parity? = nil
        for rawToken in text.split(separator: ",", omittingEmptySubsequences: false) {
            let token = rawToken.trimmingCharacters(in: .whitespaces)
            if token.isEmpty { continue }
            let hasOdd = token.contains("单")
            let hasEven = token.contains("双")
            let tokenParity: Parity?
            if hasOdd && !hasEven { tokenParity = .odd }
            else if hasEven && !hasOdd { tokenParity = .even }
            else if hasOdd && hasEven { tokenParity = .all }
            else { tokenParity = nil }
            var numeric = token.replacingOccurrences(of: "单", with: "").replacingOccurrences(of: "双", with: "").trimmingCharacters(in: .whitespaces)
            numeric = numeric.replacingOccurrences(of: " ", with: "")
            if numeric.isEmpty || numeric.allSatisfy({ !$0.isNumber }) {
                if let tp = tokenParity {
                    pendingParity = (tp == .all) ? nil : tp
                }
                continue
            }
            let effective: Parity
            if let tp = tokenParity {
                effective = tp
                pendingParity = nil
            } else {
                effective = pendingParity ?? .all
            }
            let values = parseIntsNormalized(numeric)
            for v in filterParity(values, effective) { result.insert(v) }
        }
        return result.sorted()
    }

    static func parseInts(_ spec: String) -> [Int] {
        parseIntsNormalized(normalizeText(spec))
    }

    private static func parseIntsNormalized(_ normalized: String) -> [Int] {
        if normalized.isEmpty { return [] }
        var out: [Int] = []
        for part in normalized.split(separator: ",", omittingEmptySubsequences: false) {
            let t = part.replacingOccurrences(of: "单", with: "").replacingOccurrences(of: "双", with: "")
                .trimmingCharacters(in: .whitespaces).replacingOccurrences(of: " ", with: "")
            if t.isEmpty { continue }
            if let m = matches("^(\\d+)-(\\d+)$", t).first,
               let a = Int(group(m, 1, t) ?? ""), let b = Int(group(m, 2, t) ?? "") {
                let lo = max(min(a, b), 1)
                let hi = min(max(a, b), maxWeek)
                if lo <= hi { out.append(contentsOf: lo...hi) }
                continue
            }
            if t.count >= 4 && t.count % 2 == 0 && t.allSatisfy({ $0.isNumber }) {
                let chars = Array(t)
                var idx = 0
                while idx + 1 < chars.count {
                    let v = (Int(String(chars[idx])) ?? 0) * 10 + (Int(String(chars[idx + 1])) ?? 0)
                    if (1...maxWeek).contains(v) { out.append(v) }
                    idx += 2
                }
                continue
            }
            for m in matches("\\d+", t) {
                if let v = Int(group(m, 0, t) ?? ""), (1...maxWeek).contains(v) { out.append(v) }
            }
        }
        // distinct preserving order
        var seen = Set<Int>()
        return out.filter { seen.insert($0).inserted }
    }

    /// 把 {1,3,5…} 还原成可读描述（1-16周（单周））。
    static func describe(_ weeks: [Int]) -> String {
        let sorted = Array(Set(weeks.filter { (1...maxWeek).contains($0) })).sorted()
        guard let first = sorted.first, let last = sorted.last else { return "未设置周次" }
        if sorted.count == 1 { return "第\(first)周" }
        let full = Array(first...last)
        if sorted == full { return "\(first)-\(last)周" }
        let odds = full.filter { $0 % 2 == 1 }
        let evens = full.filter { $0 % 2 == 0 }
        if sorted == odds { return "\(first)-\(last)周（单周）" }
        if sorted == evens { return "\(first)-\(last)周（双周）" }
        return sorted.map { String($0) }.joined(separator: "、") + "周"
    }
}

// MARK: - 周次计算

enum WeekCalculator {
    static func mondayOf(_ date: Date) -> Date { CampusTime.monday(of: date) }

    static func mondayOf(semester: Semester, week: Int) -> Date? {
        guard let start = semester.start, week >= 1 else { return nil }
        return CampusTime.addWeeks(week - 1, to: CampusTime.monday(of: start))
    }

    static func dateOf(semester: Semester, week: Int, day: Int) -> Date? {
        guard (1...7).contains(day), let monday = mondayOf(semester: semester, week: week) else { return nil }
        return CampusTime.addDays(day - 1, to: monday)
    }

    static func datesOfWeek(semester: Semester, week: Int) -> [Date] {
        guard let monday = mondayOf(semester: semester, week: week) else { return [] }
        return (0..<7).map { CampusTime.addDays($0, to: monday) }
    }

    static func weekOffset(semester: Semester, date: Date) -> Int? {
        guard let start = semester.start else { return nil }
        let a = CampusTime.monday(of: start)
        let b = CampusTime.monday(of: date)
        let days = CampusTime.daysBetween(b, a)
        return Int(floor(Double(days) / 7.0)) + 1
    }

    static func weekOf(semester: Semester, date: Date) -> Int {
        guard semester.totalWeeks > 0, let offset = weekOffset(semester: semester, date: date) else { return 0 }
        return (1...semester.totalWeeks).contains(offset) ? offset : 0
    }

    static func currentWeek(semester: Semester, today: Date = Date()) -> Int {
        guard let w = weekOffset(semester: semester, date: today) else { return 1 }
        return min(max(w, 1), max(semester.totalWeeks, 1))
    }

    static func meetsInWeek(_ weeks: [Int], _ week: Int) -> Bool {
        weeks.isEmpty || weeks.contains(week)
    }
}

// MARK: - 展开为具体日期的课程

enum SessionExpander {
    static func sessionOf(course: Course, semester: Semester, week: Int, slots: [TimeSlot]) -> CourseSession? {
        guard course.isPlaced else { return nil }
        guard semester.totalWeeks > 0, (1...semester.totalWeeks).contains(week) else { return nil }
        guard WeekCalculator.meetsInWeek(course.weeks, week) else { return nil }
        guard let date = WeekCalculator.dateOf(semester: semester, week: week, day: course.day) else { return nil }
        let sorted = course.sections.sorted()
        guard let first = sorted.first, let last = sorted.last else { return nil }
        let byIndex = Dictionary(slots.map { ($0.index, $0) }, uniquingKeysWith: { a, _ in a })
        let startMin = byIndex[first]?.startMinutes
        let endMin = (last == first ? byIndex[first] : byIndex[last])?.endMinutes ?? startMin
        let sid = "\(course.id)-\(week)-\(course.day)-\(first)"
        return CourseSession(id: sid, course: course, date: date, week: week, sections: sorted, startMin: startMin, endMin: endMin)
    }

    static func sessionsInWeek(courses: [Course], semester: Semester, week: Int, slots: [TimeSlot]) -> [CourseSession] {
        courses.compactMap { sessionOf(course: $0, semester: semester, week: week, slots: slots) }
            .sorted { a, b in
                if a.day != b.day { return a.day < b.day }
                return (a.sections.first ?? 0) < (b.sections.first ?? 0)
            }
    }

    static func sessionsOn(courses: [Course], semester: Semester, date: Date, slots: [TimeSlot]) -> [CourseSession] {
        let week = WeekCalculator.weekOf(semester: semester, date: date)
        guard week > 0 else { return [] }
        let day = CampusTime.weekdayIndex(date)
        return courses.filter { $0.day == day && $0.isPlaced }
            .compactMap { sessionOf(course: $0, semester: semester, week: week, slots: slots) }
            .sorted { a, b in
                let sa = a.startMin ?? Int.max
                let sb = b.startMin ?? Int.max
                if sa != sb { return sa < sb }
                return (a.sections.first ?? 0) < (b.sections.first ?? 0)
            }
    }

    static func unplaced(_ courses: [Course]) -> [Course] { courses.filter { !$0.isPlaced } }
}

// MARK: - 今日议程

enum NextCourseResolver {
    struct Agenda {
        let ongoing: CourseSession?
        let upcoming: [CourseSession]
        let finished: [CourseSession]
        var next: CourseSession? { upcoming.first }
        var hasAny: Bool { ongoing != nil || !upcoming.isEmpty || !finished.isEmpty }
    }

    static func agendaOfDay(sessions: [CourseSession], nowMinutes: Int) -> Agenda {
        let ordered = sessions.sorted { a, b in
            let sa = a.startMin ?? Int.max
            let sb = b.startMin ?? Int.max
            if sa != sb { return sa < sb }
            return (a.sections.first ?? 0) < (b.sections.first ?? 0)
        }
        let ongoing = ordered.first { isOngoing($0, nowMinutes: nowMinutes) }
        let finished = ordered.filter { s in
            guard s.id != ongoing?.id, let end = s.endMin else { return false }
            return end <= nowMinutes
        }
        let finishedIds = Set(finished.map { $0.id })
        let upcoming = ordered.filter { $0.id != ongoing?.id && !finishedIds.contains($0.id) }
        return Agenda(ongoing: ongoing, upcoming: upcoming, finished: finished)
    }

    static func isOngoing(_ s: CourseSession, nowMinutes: Int) -> Bool {
        guard let start = s.startMin, let end = s.endMin else { return false }
        return nowMinutes >= start && nowMinutes < end
    }
}
