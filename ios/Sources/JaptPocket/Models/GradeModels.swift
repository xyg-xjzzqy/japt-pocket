import Foundation

struct GradeField: Codable, Hashable, Identifiable {
    var label: String
    var value: String
    var id: String { label + "\u{1F}" + value }
}

struct Grade: Codable, Hashable, Identifiable {
    var name: String
    var code: String = ""
    var teacher: String = ""
    var scoreText: String = ""
    var score: Double? = nil
    var gradePoint: Double? = nil
    var credit: Double? = nil
    var examType: String = ""
    var courseType: String = ""
    var college: String = ""
    var note: String = ""
    var xnm: String = ""
    var xqm: String = ""
    var extra: [GradeField] = []
    var rowKey: String = UUID().uuidString

    var id: String { rowKey }

    var passed: Bool? { GradeScale.passed(score: score, text: scoreText) }

    private var attemptText: String {
        var t = examType + " " + note
        for f in extra { t += " \(f.label):\(f.value)" }
        return t
    }

    var isMakeup: Bool { attemptText.contains("补考") }
    var isRetakeCourse: Bool { attemptText.contains("重修") }
    var isRetake: Bool { isMakeup || isRetakeCourse }

    var attemptLabel: String {
        if isRetakeCourse && isMakeup { return "重修/补考" }
        if isRetakeCourse { return "重修" }
        if isMakeup { return "补考" }
        return ""
    }

    var scoreLabel: String { scoreText.isEmpty ? "—" : scoreText }

    var termLabel: String { SemesterOption.label(xnm: xnm, xqm: xqm) }

    var shortTermLabel: String { SemesterOption.shortLabel(xnm: xnm, xqm: xqm) }
}

enum GradeScale {
    private static let negative = ["不及格", "不合格", "不通过", "未通过", "没通过", "没有通过", "未能通过", "未获通过", "不予通过", "未及格", "未合格", "没过", "未过", "差"]
    private static let positive = ["优秀", "良好", "中等", "及格", "合格", "通过", "优", "良", "中"]
    private static let neutral = ["缺考", "缺勤", "缓考", "免修", "未修", "作弊", "违纪", "取消考试", "待定"]

    static func passed(score: Double?, text: String) -> Bool? {
        let t = text.trimmed
        if !t.isEmpty {
            if neutral.contains(where: { t.contains($0) }) { return nil }
            if negative.contains(where: { t.contains($0) }) { return false }
            if positive.contains(where: { t.contains($0) }) { return true }
        }
        return score.map { $0 >= 60.0 }
    }

    static func estimatedScore(_ text: String) -> Double? {
        let t = text.trimmed
        if t.isEmpty { return nil }
        if neutral.contains(where: { t.contains($0) }) || negative.contains(where: { t.contains($0) }) { return nil }
        if t.contains("优秀") || t == "优" { return 95.0 }
        if t.contains("良好") || t == "良" { return 85.0 }
        if t.contains("中等") || t == "中" { return 75.0 }
        if t.contains("及格") || t.contains("合格") || t.contains("通过") { return 65.0 }
        return nil
    }
}

struct GradeStats {
    var count: Int = 0
    var creditTotal: Double = 0.0
    var creditEarned: Double = 0.0
    var weightedAvg: Double? = nil
    var gpa: Double? = nil
    var failedCount: Int = 0
    var unknownCount: Int = 0
}

/// 学期选项（xnm 学年 + xqm 学期码：3=第1学期，12=第2学期，16=第3学期）。
struct SemesterOption: Codable, Hashable, Identifiable {
    var xnm: String
    var xqm: String
    var id: String { "\(xnm)/\(xqm)" }
    var isAll: Bool { xnm.isEmpty && xqm.isEmpty }
    var label: String { SemesterOption.label(xnm: xnm, xqm: xqm) }
    var shortLabel: String { SemesterOption.shortLabel(xnm: xnm, xqm: xqm) }

    static let all = SemesterOption(xnm: "", xqm: "")

    static func normalizeXqm(_ raw: String) -> String? {
        switch raw.trimmed {
        case "3", "1", "第一学期", "第1学期": return "3"
        case "12", "2", "第二学期", "第2学期": return "12"
        case "16", "3学期", "第三学期", "第3学期": return "16"
        default: return nil
        }
    }

    static func termName(_ xqm: String) -> String {
        switch normalizeXqm(xqm) ?? "" {
        case "3": return "第1学期"
        case "12": return "第2学期"
        case "16": return "第3学期"
        default: return xqm.trimmed.isEmpty ? "" : "学期\(xqm)"
        }
    }

    static func label(xnm: String, xqm: String) -> String {
        if xnm.trimmed.isEmpty && xqm.trimmed.isEmpty { return "全部学期" }
        let y = Int(xnm.trimmed)
        let year = y.map { "\($0)-\($0 + 1)" } ?? ""
        let term = termName(xqm)
        let s = [year, term].filter { !$0.isEmpty }.joined(separator: " ")
        return s.isEmpty ? "全部学期" : s
    }

    static func shortLabel(xnm: String, xqm: String) -> String {
        if xnm.trimmed.isEmpty && xqm.trimmed.isEmpty { return "全部" }
        let y = Int(xnm.trimmed)
        let span = y.map { String(format: "%02d-%02d", $0 % 100, ($0 + 1) % 100) } ?? ""
        let raw = xqm.trimmed
        let term: String
        switch normalizeXqm(raw) ?? "" {
        case "3": term = "上"
        case "12": term = "下"
        case "16": term = "小"
        default: term = raw
        }
        let s = [span, term].filter { !$0.isEmpty }.joined(separator: " ")
        return s.isEmpty ? "全部" : s
    }
}

/// 成绩统计与去重（与 Android 端 ZfGradeSyncPolicy 同规则）：
/// 同一课程多次修读只取一条有效成绩参与统计：通过 > 未知 > 不及格；同级取分数/绩点更高者，再相同取较新记录。
enum GradeStatistics {

    static func effectiveGrades(_ grades: [Grade]) -> [Grade] {
        if grades.count <= 1 { return grades }
        var order: [String] = []
        var groups: [String: [Grade]] = [:]
        for g in grades {
            let key = courseIdentity(g)
            if groups[key] == nil { order.append(key) }
            groups[key, default: []].append(g)
        }
        return order.compactMap { key in
            guard let attempts = groups[key] else { return nil }
            if attempts.count == 1 { return attempts.first }
            var best = attempts[0]
            var bestScore = scoreRank(best)
            for g in attempts.dropFirst() {
                let rankA = attemptRank(g), rankB = attemptRank(best)
                if rankA > rankB { best = g; bestScore = scoreRank(g); continue }
                if rankA < rankB { continue }
                let s = scoreRank(g)
                if s > bestScore { best = g; bestScore = s; continue }
                if s == bestScore, (g.gradePoint ?? -1) > (best.gradePoint ?? -1) { best = g; bestScore = s }
            }
            return best
        }
    }

    private static func courseIdentity(_ g: Grade) -> String {
        let code = g.code.trimmed.uppercased()
        if !code.isEmpty { return "code:\(code)" }
        let name = g.name.lowercased().filter { $0.isLetter || $0.isNumber }
        if !name.isEmpty { return "name:\(name)" }
        let teacher = g.teacher.lowercased().filter { $0.isLetter || $0.isNumber }
        return "teacher:\(teacher)"
    }

    private static func attemptRank(_ g: Grade) -> Int {
        switch g.passed {
        case .some(true): return 3
        case .none: return 2
        case .some(false): return 1
        }
    }

    private static func scoreRank(_ g: Grade) -> Double {
        g.score ?? GradeScale.estimatedScore(g.scoreText) ?? -1.0
    }

    static func stats(_ grades: [Grade]) -> GradeStats {
        let effective = effectiveGrades(grades)
        var creditTotal = 0.0, creditEarned = 0.0
        var failed = 0, unknown = 0
        var weightedSum = 0.0, weightedCredit = 0.0
        var gpSum = 0.0, gpCredit = 0.0
        for g in effective {
            let credit = max(g.credit ?? 0.0, 0.0)
            creditTotal += credit
            switch g.passed {
            case .some(true): creditEarned += credit
            case .some(false): failed += 1
            case .none: unknown += 1
            }
            if let score = g.score ?? GradeScale.estimatedScore(g.scoreText), credit > 0 {
                weightedSum += score * credit
                weightedCredit += credit
            }
            if let gp = g.gradePoint, credit > 0 {
                gpSum += gp * credit
                gpCredit += credit
            }
        }
        return GradeStats(
            count: effective.count,
            creditTotal: round1(creditTotal),
            creditEarned: round1(creditEarned),
            weightedAvg: weightedCredit > 0 ? round2(weightedSum / weightedCredit) : nil,
            gpa: gpCredit > 0 ? round2(gpSum / gpCredit) : nil,
            failedCount: failed,
            unknownCount: unknown
        )
    }

    private static func round1(_ v: Double) -> Double { (v * 10.0).rounded() / 10.0 }
    private static func round2(_ v: Double) -> Double { (v * 100.0).rounded() / 100.0 }
}
