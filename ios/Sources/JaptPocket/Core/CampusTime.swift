import Foundation

/// 校园时间工具：统一 Asia/Shanghai 时区，周一为一周起点。
enum CampusTime {
    static let zone = TimeZone(identifier: "Asia/Shanghai") ?? TimeZone(secondsFromGMT: 8 * 3600)!

    static var calendar: Calendar {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = zone
        c.locale = Locale(identifier: "zh_CN")
        c.firstWeekday = 2
        c.minimumDaysInFirstWeek = 1
        return c
    }

    static var now: Date { Date() }

    static func components(_ date: Date) -> DateComponents {
        calendar.dateComponents([.year, .month, .day, .hour, .minute, .second, .weekday], from: date)
    }

    static func startOfDay(_ date: Date) -> Date {
        calendar.startOfDay(for: date)
    }

    /// 解析 "yyyy-MM-dd"（严格）。
    static func parseDay(_ raw: String) -> Date? {
        let parts = raw.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: "-")
        guard parts.count == 3, let y = Int(parts[0]), let m = Int(parts[1]), let d = Int(parts[2]),
              (1900...2200).contains(y), (1...12).contains(m), (1...31).contains(d) else { return nil }
        var comps = DateComponents()
        comps.year = y; comps.month = m; comps.day = d
        guard let date = calendar.date(from: comps) else { return nil }
        let back = calendar.dateComponents([.year, .month, .day], from: date)
        guard back.year == y, back.month == m, back.day == d else { return nil }
        return date
    }

    static func parseDayComponents(_ raw: String) -> (y: Int, m: Int, d: Int)? {
        guard let date = parseDay(raw) else { return nil }
        let c = calendar.dateComponents([.year, .month, .day], from: date)
        return (c.year ?? 0, c.month ?? 0, c.day ?? 0)
    }

    static func dayString(_ date: Date) -> String {
        let c = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", c.year ?? 0, c.month ?? 0, c.day ?? 0)
    }

    /// 星期几：1 = 周一 ... 7 = 周日。
    static func weekdayIndex(_ date: Date) -> Int {
        let wd = calendar.component(.weekday, from: date) // 1 = Sunday ... 7 = Saturday
        return wd == 1 ? 7 : wd - 1
    }

    /// 当天：周一所在的 00:00。
    static func monday(of date: Date) -> Date {
        let day = startOfDay(date)
        let idx = weekdayIndex(day)
        return calendar.date(byAdding: .day, value: -(idx - 1), to: day) ?? day
    }

    static func addDays(_ n: Int, to date: Date) -> Date {
        calendar.date(byAdding: .day, value: n, to: date) ?? date
    }

    static func addWeeks(_ n: Int, to date: Date) -> Date {
        calendar.date(byAdding: .weekOfYear, value: n, to: date) ?? date
    }

    /// 两个日期相差的整天数（a - b），按自然日。
    static func daysBetween(_ a: Date, _ b: Date) -> Int {
        let ca = startOfDay(a), cb = startOfDay(b)
        return calendar.dateComponents([.day], from: cb, to: ca).day ?? 0
    }

    static func minutesSinceMidnight(_ date: Date) -> Int {
        let c = calendar.dateComponents([.hour, .minute], from: date)
        return (c.hour ?? 0) * 60 + (c.minute ?? 0)
    }

    /// 解析 "08:15" / "8:15" 为分钟数。
    static func parseHM(_ raw: String) -> Int? {
        let t = raw.trimmingCharacters(in: .whitespaces)
        let parts = t.split(separator: ":")
        guard parts.count == 2, let h = Int(parts[0]), let m = Int(parts[1]), (0...23).contains(h), (0...59).contains(m) else { return nil }
        return h * 60 + m
    }

    static func hmString(_ minutes: Int) -> String {
        String(format: "%02d:%02d", minutes / 60, minutes % 60)
    }
}
