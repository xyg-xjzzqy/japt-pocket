import Foundation

/// 官方校历（正方 Y210501）。
struct ZfCalendarInfo: Codable, Hashable {
    var xnm: String = ""
    var xqm: String = ""
    var startDate: String = ""
    var endDate: String = ""
    var totalWeeks: Int = 18
    var classDates: [String] = []

    var start: Date? { CampusTime.parseDay(startDate) }
    var end: Date? { CampusTime.parseDay(endDate) }
}

/// 公开学籍档案（仅学院/专业/班级/年级/学籍状态等公开元数据）。
struct ZfStudentProfile: Codable, Hashable {
    var name: String = ""
    var studentId: String = ""
    var college: String = ""
    var major: String = ""
    var className: String = ""
    var grade: String = ""
    var enrollmentDate: String = ""
    var studyYears: String = ""
    var educationLevel: String = ""
    var status: String = ""

    var hasAcademicInfo: Bool {
        !name.isEmpty || !college.isEmpty || !major.isEmpty || !className.isEmpty
    }

    func merged(with other: ZfStudentProfile) -> ZfStudentProfile {
        ZfStudentProfile(
            name: name.isEmpty ? other.name : name,
            studentId: studentId.isEmpty ? other.studentId : studentId,
            college: college.isEmpty ? other.college : college,
            major: major.isEmpty ? other.major : major,
            className: className.isEmpty ? other.className : className,
            grade: grade.isEmpty ? other.grade : grade,
            enrollmentDate: enrollmentDate.isEmpty ? other.enrollmentDate : enrollmentDate,
            studyYears: studyYears.isEmpty ? other.studyYears : studyYears,
            educationLevel: educationLevel.isEmpty ? other.educationLevel : educationLevel,
            status: status.isEmpty ? other.status : status
        )
    }
}

/// 正方教务 HTML/JSON 学业信息解析（对齐 Android 端 ZfAcademicParser）。
enum ZfAcademicParser {

    // MARK: 当前学期（从课表页 select 选中项读取）

    static func parseSelectedTermFromHtml(_ html: String) -> (xnm: String, xqm: String)? {
        guard let rawXnm = extractSelectedOption(html, selectId: "xnm")?.trimmed,
              let rawXqm = extractSelectedOption(html, selectId: "xqm"),
              let xqm = SemesterOption.normalizeXqm(rawXqm) else { return nil }
        let year = rawXnm.split(separator: "-").first.map(String.init) ?? rawXnm
        guard year.count == 4, year.allSatisfy({ $0.isNumber }) else { return nil }
        return (year, xqm)
    }

    // MARK: 官方校历

    static func parseCalendarHtml(_ html: String, xnm: String = "", xqm: String = "") -> ZfCalendarInfo? {
        guard let start = extractHiddenInput(html, idOrName: "ksrq") else { return nil }
        let end = extractHiddenInput(html, idOrName: "jsrq") ?? ""
        guard let startDate = CampusTime.parseDay(start) else { return nil }
        let endDate = CampusTime.parseDay(end)
        var weeks = 18
        if let e = endDate, CampusTime.startOfDay(e) >= CampusTime.startOfDay(startDate) {
            let days = CampusTime.daysBetween(CampusTime.monday(of: e), CampusTime.monday(of: startDate))
            weeks = min(max(Int(floor(Double(days) / 7.0)) + 1, 1), 30)
        }
        let classDates = regexAll("skrq\\.push\\(\\s*['\"](\\d{4}-\\d{2}-\\d{2})['\"]\\s*\\)", html).sorted()
        let sc = CampusTime.components(startDate)
        let month = sc.month ?? 9
        let inferredXnm: String
        if !xnm.isEmpty { inferredXnm = xnm }
        else { inferredXnm = month >= 8 ? String(sc.year ?? 2026) : String((sc.year ?? 2026) - 1) }
        let inferredXqm: String
        if let n = SemesterOption.normalizeXqm(xqm) { inferredXqm = n }
        else if xqm.isEmpty { inferredXqm = (2...7).contains(month) ? "12" : "3" }
        else { inferredXqm = xqm.trimmed }
        return ZfCalendarInfo(xnm: inferredXnm, xqm: inferredXqm, startDate: start, endDate: end, totalWeeks: weeks, classDates: Array(Set(classDates)).sorted())
    }

    // MARK: 学籍摘要（来自课表接口 xsxx）

    static func parseStudentProfileFromKbJson(_ raw: String) -> ZfStudentProfile? {
        guard let root = JSONUtil.parse(raw) as? [String: Any], let xsxx = root["xsxx"] as? [String: Any] else { return nil }
        func str(_ keys: [String]) -> String { JSONUtil.text(xsxx, keys) ?? "" }
        let p = ZfStudentProfile(
            name: str(["XM", "xm"]),
            studentId: str(["XH", "xh"]),
            college: str(["JGMC", "jgmc"]),
            major: str(["ZYMC", "zymc"]),
            className: str(["BJMC", "bjmc"]),
            grade: str(["NJDM_ID", "njdm_id"])
        )
        return p.hasAcademicInfo ? p : nil
    }

    // MARK: 正则工具

    private static func extractHiddenInput(_ html: String, idOrName: String) -> String? {
        let esc = NSRegularExpression.escapedPattern(for: idOrName)
        let patterns = [
            "(?i)<input[^>]*\\b(?:id|name)\\s*=\\s*[\"']\(esc)[\"'][^>]*\\bvalue\\s*=\\s*[\"']([^\"']+)[\"']",
            "(?i)<input[^>]*\\bvalue\\s*=\\s*[\"']([^\"']+)[\"'][^>]*\\b(?:id|name)\\s*=\\s*[\"']\(esc)[\"']",
        ]
        for p in patterns {
            if let v = regexFirstGroup(p, html)?.trimmed, !v.isEmpty { return v }
        }
        return nil
    }

    private static func extractSelectedOption(_ html: String, selectId: String) -> String? {
        let esc = NSRegularExpression.escapedPattern(for: selectId)
        let selectPattern = "(?is)<select[^>]*(?:id|name)\\s*=\\s*[\"']?\(esc)[\"']?[^>]*>(.*?)</select>"
        guard let body = regexFirstGroup(selectPattern, html) else { return nil }
        guard let tag = regexFirstMatch("(?is)<option[^>]*selected[^>]*>", body) else { return nil }
        return regexFirstGroup("(?i)value\\s*=\\s*[\"']?([^\"'>\\s]+)", tag)?.trimmed
    }

    private static func regexFirstMatch(_ pattern: String, _ input: String) -> String? {
        guard let re = try? NSRegularExpression(pattern: pattern, options: []) else { return nil }
        let range = NSRange(input.startIndex..., in: input)
        guard let m = re.firstMatch(in: input, options: [], range: range), let r = Range(m.range, in: input) else { return nil }
        return String(input[r])
    }

    private static func regexFirstGroup(_ pattern: String, _ input: String) -> String? {
        guard let re = try? NSRegularExpression(pattern: pattern, options: []) else { return nil }
        let range = NSRange(input.startIndex..., in: input)
        guard let m = re.firstMatch(in: input, options: [], range: range), m.numberOfRanges > 1,
              let r = Range(m.range(at: 1), in: input) else { return nil }
        return String(input[r])
    }

    private static func regexAll(_ pattern: String, _ input: String) -> [String] {
        guard let re = try? NSRegularExpression(pattern: pattern, options: []) else { return [] }
        let range = NSRange(input.startIndex..., in: input)
        return re.matches(in: input, options: [], range: range).compactMap { m in
            guard m.numberOfRanges > 1, let r = Range(m.range(at: 1), in: input) else { return nil }
            return String(input[r])
        }
    }
}
