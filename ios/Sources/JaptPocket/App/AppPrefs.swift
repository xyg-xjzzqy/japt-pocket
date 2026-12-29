import Foundation

/// 本地偏好（UserDefaults 持久化）。
struct AppPrefs: Codable, Equatable {
    var darkMode: String = "system"      // system / light / dark
    var visualStyle: String = "glass"    // glass / miuix
    var accent: String = "blue"
    var showWeekend: Bool = true
    var totalWeeks: Int = 18
    /// 手动指定开学日期（yyyy-MM-dd）；为空表示优先跟随教务官方校历。
    var semesterStartOverride: String = ""
    var timetablePreset: String = "winter" // winter / summer
    var autoSync: Bool = true
    /// 上课提醒（本地通知，课前 15 分钟）。
    var classReminderEnabled: Bool = false
    /// 是否已阅读并同意首次使用免责声明。
    var disclaimerAccepted: Bool = false
    /// 已读确认的服务端公告 versionKey（最多保留 80 条）。
    var ackedAnnouncementKeys: [String] = []

    init() {}

    enum CodingKeys: String, CodingKey {
        case darkMode, visualStyle, accent, showWeekend, totalWeeks
        case semesterStartOverride, timetablePreset, autoSync, classReminderEnabled
        case disclaimerAccepted, ackedAnnouncementKeys
    }

    /// 容错解码：后续版本新增偏好字段时，旧的本地 prefs 数据不会解码失败。
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        darkMode = try c.decodeIfPresent(String.self, forKey: .darkMode) ?? "system"
        visualStyle = try c.decodeIfPresent(String.self, forKey: .visualStyle) ?? "glass"
        accent = try c.decodeIfPresent(String.self, forKey: .accent) ?? "blue"
        showWeekend = try c.decodeIfPresent(Bool.self, forKey: .showWeekend) ?? true
        totalWeeks = try c.decodeIfPresent(Int.self, forKey: .totalWeeks) ?? 18
        semesterStartOverride = try c.decodeIfPresent(String.self, forKey: .semesterStartOverride) ?? ""
        timetablePreset = try c.decodeIfPresent(String.self, forKey: .timetablePreset) ?? "winter"
        autoSync = try c.decodeIfPresent(Bool.self, forKey: .autoSync) ?? true
        classReminderEnabled = try c.decodeIfPresent(Bool.self, forKey: .classReminderEnabled) ?? false
        disclaimerAccepted = try c.decodeIfPresent(Bool.self, forKey: .disclaimerAccepted) ?? false
        ackedAnnouncementKeys = try c.decodeIfPresent([String].self, forKey: .ackedAnnouncementKeys) ?? []
    }

    struct AccentChoice {
        let key: String
        let name: String
        let hex: UInt32
    }

    static let accentChoices: [AccentChoice] = [
        AccentChoice(key: "blue", name: "晴空蓝", hex: 0x1A73E8),
        AccentChoice(key: "teal", name: "青瓷", hex: 0x00838F),
        AccentChoice(key: "green", name: "森绿", hex: 0x2E7D32),
        AccentChoice(key: "purple", name: "鸢尾紫", hex: 0x6750A4),
        AccentChoice(key: "amber", name: "暖杏橙", hex: 0xE8710A),
        AccentChoice(key: "pink", name: "山茶粉", hex: 0xD81B60),
        AccentChoice(key: "mint", name: "薄荷海盐", hex: 0x00A896),
        AccentChoice(key: "coral", name: "珊瑚晚霞", hex: 0xEC6A5E),
    ]

    static func accentHex(_ key: String) -> UInt32 {
        accentChoices.first(where: { $0.key == key })?.hex ?? 0x1A73E8
    }
}

/// 会话（敏感，存 Keychain；顺序：CAS TGT → 教务 Cookie）。
struct SessionBlob: Codable {
    var casTgt: String = ""
    var casAccount: String = ""
    var casTgtIssuedAt: Double = 0
    var zfConnected: Bool = false
    var zfAccount: String = ""
    var zfLoginAt: Double = 0

    var casConnected: Bool { !casTgt.isEmpty }
}

/// 课表与学期缓存。
struct ScheduleStore: Codable {
    var xnm: String = ""
    var xqm: String = ""
    var semester: Semester = Semester()
    var courses: [Course] = []
    var updatedAt: Double = 0
}

struct GradesStore: Codable {
    var grades: [Grade] = []
    var updatedAt: Double = 0
}

struct ProfileStore: Codable {
    var profile: ZfStudentProfile = ZfStudentProfile()
    var updatedAt: Double = 0
}

/// 本地倒计时（考试 / DDL）。
struct CountdownItem: Codable, Identifiable, Hashable {
    var id: String = UUID().uuidString
    var title: String
    var date: String = ""   // yyyy-MM-dd
    var note: String = ""
    var createdAt: Double = Date().timeIntervalSince1970

    var dateValue: Date? { CampusTime.parseDay(date) }

    /// 距今天数：正数=还剩，0=就是今天，负数=已过去。
    func daysLeft(from now: Date = Date()) -> Int? {
        guard let d = dateValue else { return nil }
        return CampusTime.daysBetween(d, now)
    }
}
