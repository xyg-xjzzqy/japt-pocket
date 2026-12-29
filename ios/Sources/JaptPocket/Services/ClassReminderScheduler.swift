import Foundation
import UserNotifications

/// 上课提醒：基于 UNUserNotificationCenter 的本地日历通知（课前 15 分钟）。
/// 每次重排都会先清掉本应用之前排定的课程提醒，再为未来 7 天的课程重新排定。
final class ClassReminderScheduler {
    static let shared = ClassReminderScheduler()

    private let center = UNUserNotificationCenter.current()
    private let prefix = "japt.class.reminder."
    /// 提前提醒的分钟数。
    let leadMinutes = 15
    /// 系统对每个 App 最多保留 64 条待发本地通知，这里留出余量。
    private let maxPending = 56

    private init() {}

    func authorizationStatus() async -> UNAuthorizationStatus {
        let settings = await center.notificationSettings()
        return settings.authorizationStatus
    }

    func requestAuthorization() async -> Bool {
        do {
            return try await center.requestAuthorization(options: [.alert, .sound, .badge])
        } catch {
            return false
        }
    }

    /// 清除本应用排定的全部课程提醒。
    func cancelAll() async {
        let ids = await pendingReminderIdentifiers()
        center.removePendingNotificationRequests(withIdentifiers: ids)
    }

    /// 按当前课表重新排定未来 7 天的上课提醒。
    func reschedule(courses: [Course], semester: Semester, slots: [TimeSlot], now: Date = Date()) async {
        await cancelAll()
        guard !courses.isEmpty else { return }

        var upcoming: [(fire: Date, session: CourseSession)] = []
        for offset in 0..<7 {
            let day = CampusTime.addDays(offset, to: now)
            let sessions = SessionExpander.sessionsOn(courses: courses, semester: semester, date: day, slots: slots)
            for s in sessions {
                guard let startMin = s.startMin, let startDate = dateAt(day: s.date, minutes: startMin) else { continue }
                let fire = startDate.addingTimeInterval(TimeInterval(-leadMinutes * 60))
                if fire > now { upcoming.append((fire, s)) }
            }
        }
        upcoming.sort { $0.fire < $1.fire }

        for item in upcoming.prefix(maxPending) {
            let s = item.session
            var comps = CampusTime.calendar.dateComponents([.year, .month, .day, .hour, .minute], from: item.fire)
            comps.timeZone = CampusTime.zone
            let content = UNMutableNotificationContent()
            content.title = "即将上课 · \(s.course.name)"
            let place = s.course.room.isEmpty ? "地点待定" : s.course.room
            let teacher = s.course.teacher.isEmpty ? "" : " · \(s.course.teacher)"
            content.body = "\(s.timeRangeText) · \(place)\(teacher) · \(leadMinutes) 分钟后开始"
            content.sound = .default
            let trigger = UNCalendarNotificationTrigger(dateMatching: comps, repeats: false)
            let id = "\(prefix)\(s.id)-\(Int(item.fire.timeIntervalSince1970))"
            let request = UNNotificationRequest(identifier: id, content: content, trigger: trigger)
            try? await center.add(request)
        }
    }

    private func pendingReminderIdentifiers() async -> [String] {
        let pending = await center.pendingNotificationRequests()
        return pending.map { $0.identifier }.filter { $0.hasPrefix(prefix) }
    }

    private func dateAt(day: Date, minutes: Int) -> Date? {
        let base = CampusTime.calendar.dateComponents([.year, .month, .day], from: day)
        var c = DateComponents()
        c.year = base.year
        c.month = base.month
        c.day = base.day
        c.hour = minutes / 60
        c.minute = minutes % 60
        return CampusTime.calendar.date(from: c)
    }
}
