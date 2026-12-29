import Foundation
import SwiftUI
import Combine

/// 全局应用状态：会话、偏好、课表/成绩/档案缓存、倒计时与同步编排。
@MainActor
final class AppModel: ObservableObject {

    // MARK: - Published state

    @Published var selectedTab: Int = 0
    @Published var prefs: AppPrefs = AppPrefs()
    @Published var session: SessionBlob = SessionBlob()
    @Published var scheduleStore: ScheduleStore?
    @Published var grades: [Grade] = []
    @Published var gradesUpdatedAt: Double = 0
    @Published var profile: ZfStudentProfile = ZfStudentProfile()
    @Published var countdowns: [CountdownItem] = []
    /// 聊天室本机会话（Keychain 保存）；nil 表示未进入聊天室。
    @Published var chatSession: ChatStoredSession?
    /// 聊天设备标识（首次生成后持久化，用于学号-设备绑定）。
    @Published var chatDeviceId: String = ""

    @Published var isSyncing: Bool = false
    @Published var syncingStage: String = ""
    @Published var loginStage: String = ""
    @Published var showLogin: Bool = false
    @Published var toastMessage: String?
    @Published var lastSyncError: String?
    @Published var didBootstrap: Bool = false
    @Published var activeAnnouncements: [ServerAnnouncement] = []
    @Published var pendingAnnouncementPopup: ServerAnnouncement?
    @Published var campusCardBalanceYuan: Double?
    @Published var controlPlaneManifest: ControlPlaneManifest = ControlPlaneRuntime.shared.manifest

    // MARK: - Private

    private let cas = CasClient()
    private let zf = ZfClient()
    private var toastTask: Task<Void, Never>?
    private var lastAnnouncementFetchAt: Double = 0
    private let prefsKey = "japt.prefs.v1"

    private enum FileName {
        static let schedule = "schedule.json"
        static let grades = "grades.json"
        static let profile = "profile.json"
        static let countdowns = "countdowns.json"
    }

    // MARK: - Init / persistence

    init() {
        if let data = UserDefaults.standard.data(forKey: prefsKey),
           let p = try? JSONDecoder().decode(AppPrefs.self, from: data) {
            prefs = p
        }
        if let data = SecureSessionStore.load(),
           let s = try? JSONDecoder().decode(SessionBlob.self, from: data) {
            session = s
        }
        scheduleStore = DiskStore.load(ScheduleStore.self, name: FileName.schedule)
        if let g = DiskStore.load(GradesStore.self, name: FileName.grades) {
            grades = g.grades
            gradesUpdatedAt = g.updatedAt
        }
        if let p = DiskStore.load(ProfileStore.self, name: FileName.profile) {
            profile = p.profile
        }
        countdowns = DiskStore.load([CountdownItem].self, name: FileName.countdowns) ?? []

        chatSession = ChatSessionStore.load()
        if let savedDevice = UserDefaults.standard.string(forKey: "japt.chat.deviceId"), !savedDevice.isEmpty {
            chatDeviceId = savedDevice
        } else {
            let fresh = UUID().uuidString
            chatDeviceId = fresh
            UserDefaults.standard.set(fresh, forKey: "japt.chat.deviceId")
        }
        configurePortal()
    }

    /// 接入智慧门户客户端：会话代次跟随 CAS TGT 签发时间；门户/校园子应用的 ST 由当前 CAS TGT 现签。
    private func configurePortal() {
        PortalClient.shared.casVersion = { [weak self] in
            guard let self else { return 0 }
            return Int((self.session.casTgtIssuedAt * 1000).rounded())
        }
        PortalClient.shared.accountEpoch = { [weak self] in
            guard let self else { return 0 }
            return Int((self.session.casTgtIssuedAt * 1000).rounded())
        }
        PortalClient.shared.serviceTicket = { [weak self] service in
            guard let self else { throw AppError.reLogin("应用状态已释放，请重试") }
            return try await self.portalServiceTicket(service)
        }
        // 校园业务子应用（swzx）共用同一 CAS 会话：代次与门户一致，ST 同样由当前 TGT 现签。
        SwzxAppClient.shared.casVersion = { [weak self] in
            guard let self else { return 0 }
            return Int((self.session.casTgtIssuedAt * 1000).rounded())
        }
        SwzxAppClient.shared.serviceTicket = { [weak self] service in
            guard let self else { throw AppError.reLogin("应用状态已释放，请重试") }
            return try await self.portalServiceTicket(service)
        }
        SwzxAppClient.shared.prefilledAccount = { [weak self] in self?.session.casAccount ?? "" }
    }

    /// 为智慧门户 / 校园业务子应用签发 CAS 服务票据（service 由调用方给出）。
    func portalServiceTicket(_ service: String) async throws -> String {
        guard session.casConnected, !session.casTgt.isEmpty else {
            throw AppError.reLogin("还没有连接统一身份认证，请先登录")
        }
        do {
            return try await cas.serviceTicket(tgt: session.casTgt, service: service, loginToken: nil)
        } catch let e as AppError where e.isReLogin {
            throw AppError.reLogin("统一认证会话已过期，请重新登录")
        }
    }

    // MARK: - Chat (聊天室)

    /// 为聊天服务签发 CAS 票据（service = 智慧门户默认 service，与 Android 端一致）。
    func chatTicket() async throws -> String {
        guard session.casConnected, !session.casTgt.isEmpty else {
            throw AppError.reLogin("请先登录校园账号后再使用聊天室")
        }
        do {
            return try await cas.serviceTicket(tgt: session.casTgt, service: SchoolConfig.casDefaultService, loginToken: nil)
        } catch let e as AppError where e.isReLogin {
            throw AppError.reLogin("统一认证会话已过期，请重新登录后再使用聊天室")
        }
    }

    /// 聊天申请的学号 = 统一身份认证登录账号。
    var chatStudentId: String { session.casAccount.trimmed }

    func adoptChatSession(_ stored: ChatStoredSession) {
        chatSession = stored
        ChatSessionStore.save(stored)
    }

    func clearChatSession() {
        chatSession = nil
        ChatSessionStore.clear()
    }

    private func savePrefs() {
        if let data = try? JSONEncoder().encode(prefs) {
            UserDefaults.standard.set(data, forKey: prefsKey)
        }
    }

    private func saveSession() {
        if let data = try? JSONEncoder().encode(session) {
            SecureSessionStore.save(data)
        }
    }

    // MARK: - Derived helpers

    var isLoggedIn: Bool { session.casConnected && session.zfConnected }
    var accentColor: Color { Color(hex: AppPrefs.accentHex(prefs.accent)) }

    var visualStyleIsGlass: Bool { prefs.visualStyle != "miuix" }

    var slots: [TimeSlot] { ScheduleDefaults.slots(preset: prefs.timetablePreset) }

    /// 生效学期：官方校历/默认值 + 用户手动覆盖的开学日期、总周数。
    var activeSemester: Semester {
        var s = scheduleStore?.semester ?? ScheduleDefaults.defaultSemester()
        s.totalWeeks = max(1, min(prefs.totalWeeks, 30))
        if !prefs.semesterStartOverride.isEmpty, CampusTime.parseDay(prefs.semesterStartOverride) != nil {
            s.startDate = prefs.semesterStartOverride
        }
        return s
    }

    var courses: [Course] { scheduleStore?.courses ?? [] }
    var currentWeek: Int { WeekCalculator.currentWeek(semester: activeSemester) }

    func sessions(inWeek week: Int) -> [CourseSession] {
        SessionExpander.sessionsInWeek(courses: courses, semester: activeSemester, week: week, slots: slots)
    }

    func todaySessions(date: Date = Date()) -> [CourseSession] {
        SessionExpander.sessionsOn(courses: courses, semester: activeSemester, date: date, slots: slots)
    }

    var gradeStats: GradeStats { GradeStatistics.stats(grades) }
    var gradeSemesters: [SemesterOption] { ZfGradeParser.extractSemestersFromGrades(grades) }

    var displayName: String {
        if !profile.name.isEmpty { return profile.name }
        if !session.zfAccount.isEmpty { return session.zfAccount }
        if !session.casAccount.isEmpty { return session.casAccount }
        return "同学"
    }

    var scheduleUpdatedAt: Date? {
        guard let t = scheduleStore?.updatedAt, t > 0 else { return nil }
        return Date(timeIntervalSince1970: t)
    }

    var gradesUpdatedAtDate: Date? {
        gradesUpdatedAt > 0 ? Date(timeIntervalSince1970: gradesUpdatedAt) : nil
    }

    // MARK: - Toast

    func toast(_ text: String) {
        toastTask?.cancel()
        toastMessage = text
        toastTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 2_600_000_000)
            if !Task.isCancelled {
                await MainActor.run { self?.toastMessage = nil }
            }
        }
    }

    var pinnedAnnouncement: ServerAnnouncement? {
        activeAnnouncements.first(where: { $0.pinned })
    }

    func acceptDisclaimer() {
        updatePrefs { $0.disclaimerAccepted = true }
        evaluatePendingAnnouncement()
    }

    func acknowledgeAnnouncement(_ item: ServerAnnouncement) {
        let key = item.versionKey
        updatePrefs { p in
            if !p.ackedAnnouncementKeys.contains(key) {
                p.ackedAnnouncementKeys.append(key)
                if p.ackedAnnouncementKeys.count > 80 {
                    p.ackedAnnouncementKeys = Array(p.ackedAnnouncementKeys.suffix(80))
                }
            }
        }
        if pendingAnnouncementPopup?.id == item.id {
            pendingAnnouncementPopup = nil
            evaluatePendingAnnouncement()
        }
    }

    func refreshAnnouncements(force: Bool = false) async {
        let now = Date().timeIntervalSince1970
        if !force && now - lastAnnouncementFetchAt < 60 { return }
        lastAnnouncementFetchAt = now
        guard let list = try? await ChatAPI.shared.fetchActiveAnnouncements() else { return }
        activeAnnouncements = list
        evaluatePendingAnnouncement()
    }

    func controlPlanePolicy(for moduleId: String) -> EffectiveModulePolicy {
        _ = controlPlaneManifest
        return ControlPlaneRuntime.shared.policy(for: moduleId)
    }

    func refreshControlPlane(force: Bool = false) async {
        let updated = await ControlPlaneService.shared.refresh(force: force)
        controlPlaneManifest = updated
    }

    private func evaluatePendingAnnouncement() {
        guard prefs.disclaimerAccepted else { return }
        let acked = Set(prefs.ackedAnnouncementKeys)
        pendingAnnouncementPopup = activeAnnouncements.first(where: { !acked.contains($0.versionKey) })
    }

    // MARK: - Bootstrap

    func onAppear() async {
        guard !didBootstrap else { return }
        didBootstrap = true
        controlPlaneManifest = await ControlPlaneService.shared.restoreCachedManifest()
        Task { await refreshControlPlane(force: false) }
        Task { await refreshAnnouncements(force: true) }
        if session.zfConnected && session.casConnected && prefs.autoSync {
            await refreshAll()
        }
    }

    // MARK: - Login flow

    func login(account: String, password: String, captcha: CasCaptcha?, captchaCode: String, otpCode: String) async throws {
        let acc = account.trimmed
        loginStage = "正在验证统一身份认证…"
        do {
            let res = try await cas.login(account: acc, password: password, captcha: captcha, captchaCode: captchaCode, otpCode: otpCode)
            session.casTgt = res.tgt
            session.casAccount = acc
            session.casTgtIssuedAt = Date().timeIntervalSince1970
            session.zfConnected = false
            saveSession()
        } catch {
            loginStage = ""
            throw error
        }
        loginStage = "统一认证已连接，正在免密连接教务…"
        do {
            try await connectZf(account: acc)
        } catch {
            loginStage = ""
            throw AppError.business("统一认证已成功，但教务免密连接未完成：\(AppError.userMessage(error))。请重新登录重试。")
        }
        loginStage = ""
        await refreshAll()
    }

    private func connectZf(account: String) async throws {
        guard session.casConnected else { throw AppError.reLogin("请先登录统一身份认证") }
        let ticket = try await cas.serviceTicket(
            tgt: session.casTgt,
            service: SchoolConfig.zfSSOURL,
            loginToken: SchoolConfig.zfSSOLoginToken
        )
        try await zf.loginWithServiceTicket(ticket)
        session.zfConnected = true
        session.zfAccount = account
        session.zfLoginAt = Date().timeIntervalSince1970
        saveSession()
    }

    /// CAS 已连接但教务未连接时的手动重试。
    func retryZfConnection() async {
        guard session.casConnected, !session.zfConnected else { return }
        do {
            try await connectZf(account: session.casAccount)
            await refreshAll()
        } catch let e as AppError where e.isReLogin {
            lastSyncError = e.message
            toast("统一认证已过期，请重新登录")
            showLogin = true
        } catch {
            lastSyncError = AppError.userMessage(error)
            toast("教务连接失败：\(AppError.userMessage(error))")
        }
    }

    /// 用当前 CAS TGT 重新换票据登录教务（掉登自愈）。
    private func reauthZf() async throws {
        guard session.casConnected else { throw AppError.reLogin("统一认证会话已过期，请重新登录") }
        let ticket = try await cas.serviceTicket(
            tgt: session.casTgt,
            service: SchoolConfig.zfSSOURL,
            loginToken: SchoolConfig.zfSSOLoginToken
        )
        try await zf.loginWithServiceTicket(ticket)
        session.zfConnected = true
        session.zfLoginAt = Date().timeIntervalSince1970
        saveSession()
    }

    private func withZfRetry<T>(_ op: () async throws -> T) async throws -> T {
        do {
            return try await op()
        } catch let e as AppError where e.isReLogin {
            try await reauthZf()
            return try await op()
        }
    }

    /// 供各功能页在已授权会话上发起教务请求（自动处理掉登续签）。
    func zfCall<T>(_ op: @escaping (ZfClient) async throws -> T) async throws -> T {
        try await withZfRetry { try await op(self.zf) }
    }

    /// 当前请求使用的学年/学期（优先已同步的教务目标学期，未同步时按当前日期推算）。
    var currentTerm: (xnm: String, xqm: String) {
        if let s = scheduleStore, !s.xnm.isEmpty, !s.xqm.isEmpty { return (s.xnm, s.xqm) }
        let opt = ZfGradeParser.currentSemester()
        return (opt.xnm, opt.xqm)
    }

    // MARK: - Sync

    func refreshAll() async {
        guard session.zfConnected, session.casConnected else { return }
        guard !isSyncing else { return }
        isSyncing = true
        lastSyncError = nil
        defer {
            isSyncing = false
            syncingStage = ""
        }
        do {
            try await syncAll()
        } catch let e as AppError {
            if e.isReLogin {
                session.zfConnected = false
                saveSession()
                lastSyncError = e.message
                toast("登录已过期，请重新登录")
                showLogin = true
            } else {
                lastSyncError = e.message
            }
        } catch {
            lastSyncError = AppError.userMessage(error)
        }
    }

    private func syncAll() async throws {
        // 1. 目标学期 = 教务真实当前学期
        syncingStage = "正在识别当前学期…"
        let live: (xnm: String, xqm: String)
        if let t = try await withZfRetry({ try await self.zf.fetchActiveTerm() }) {
            live = t
        } else {
            let s = ZfGradeParser.currentSemester()
            live = (s.xnm, s.xqm)
        }

        // 2. 官方校历（失败不致命）
        syncingStage = "正在同步官方校历…"
        let calendar = try? await withZfRetry({ try await self.zf.fetchCalendar(xnm: live.xnm, xqm: live.xqm) })

        // 3. 课表
        syncingStage = "正在同步本学期课表…"
        let kb = try await withZfRetry({ try await self.zf.fetchKb(xnm: live.xnm, xqm: live.xqm) })

        let xnmInt = Int(live.xnm) ?? ZfGradeParser.currentAcademicYear()
        let term: Int
        switch SemesterOption.normalizeXqm(live.xqm) ?? "" {
        case "12": term = 2
        case "16": term = 3
        default: term = 1
        }
        var sem = Semester(name: "\(xnmInt)-\(xnmInt + 1)", term: term, startDate: "", totalWeeks: max(1, min(prefs.totalWeeks, 30)), isActive: true)
        if let cal = calendar, !cal.startDate.isEmpty {
            sem.startDate = cal.startDate
            sem.totalWeeks = max(1, min(cal.totalWeeks, 30))
            prefs.totalWeeks = sem.totalWeeks
            savePrefs()
        } else if let old = scheduleStore?.semester, old.name == sem.name, old.term == sem.term, !old.startDate.isEmpty {
            sem.startDate = old.startDate
        } else {
            sem.startDate = defaultStartDate(xnm: xnmInt, term: term)
        }
        if !prefs.semesterStartOverride.isEmpty, CampusTime.parseDay(prefs.semesterStartOverride) != nil {
            sem.startDate = prefs.semesterStartOverride
        }

        let existing = scheduleStore
        var newCourses: [Course]
        if kb.entries.isEmpty {
            // 真实空课表不清空同目标学期已有课程缓存
            if let e = existing, e.xnm == live.xnm, e.xqm == live.xqm, !e.courses.isEmpty {
                newCourses = e.courses
            } else {
                newCourses = []
            }
        } else {
            newCourses = kb.entries.map { $0.toCourse(semesterName: "\(live.xnm)-\(live.xqm)") }
        }
        let store = ScheduleStore(xnm: live.xnm, xqm: live.xqm, semester: sem, courses: newCourses, updatedAt: Date().timeIntervalSince1970)
        scheduleStore = store
        DiskStore.save(store, name: FileName.schedule)
        await rescheduleClassRemindersIfNeeded()

        if let kbProfile = kb.profile {
            profile = profile.hasAcademicInfo ? kbProfile.merged(with: profile) : kbProfile
            DiskStore.save(ProfileStore(profile: profile, updatedAt: Date().timeIntervalSince1970), name: FileName.profile)
        }

        // 4. 成绩（全部学期）
        var issues: [String] = []
        syncingStage = "正在同步成绩…"
        do {
            let g = try await withZfRetry({ try await self.zf.fetchGrades(xnm: "", xqm: "") })
            grades = g
            gradesUpdatedAt = Date().timeIntervalSince1970
            DiskStore.save(GradesStore(grades: grades, updatedAt: gradesUpdatedAt), name: FileName.grades)
        } catch let e as AppError {
            if e.isReLogin { throw e }
            issues.append("成绩同步失败：\(e.message)")
        } catch {
            issues.append("成绩同步失败：\(AppError.userMessage(error))")
        }

        if issues.isEmpty {
            lastSyncError = nil
            toast("同步完成")
        } else {
            lastSyncError = issues.joined(separator: "\n")
            toast("部分数据同步失败，已保留上次内容")
        }
    }

    private func defaultStartDate(xnm: Int, term: Int) -> String {
        switch term {
        case 2: return "\(xnm + 1)-03-02"
        case 3: return "\(xnm + 1)-07-01"
        default: return "\(xnm)-09-01"
        }
    }

    // MARK: - Logout / cache

    func logout() {
        if let chatToken = chatSession?.token, !chatToken.isEmpty {
            Task { await ChatAPI.shared.logout(token: chatToken) }
        }
        chatSession = nil
        ChatSessionStore.clear()
        session = SessionBlob()
        SecureSessionStore.clear()
        PortalClient.shared.resetSession()
        SwzxAppClient.shared.resetAll()
        LibraryClient.shared.resetSession()
        LogisticsClient.shared.resetSession()
        campusCardBalanceYuan = nil
        HTTP.clearCookies(domain: "jwxt.japt.com.cn")
        HTTP.clearCookies(domain: "cas.japt.com.cn")
        scheduleStore = nil
        grades = []
        gradesUpdatedAt = 0
        profile = ZfStudentProfile()
        lastSyncError = nil
        DiskStore.delete(name: FileName.schedule)
        DiskStore.delete(name: FileName.grades)
        DiskStore.delete(name: FileName.profile)
        Task { await ClassReminderScheduler.shared.cancelAll() }
        toast("已退出登录")
    }

    /// 仅清除课表/成绩/档案离线缓存，保留登录状态。
    func clearOfflineCache() {
        scheduleStore = nil
        grades = []
        gradesUpdatedAt = 0
        profile = ZfStudentProfile()
        DiskStore.delete(name: FileName.schedule)
        DiskStore.delete(name: FileName.grades)
        DiskStore.delete(name: FileName.profile)
        Task { await ClassReminderScheduler.shared.cancelAll() }
        toast("已清除离线缓存，可下拉刷新重新同步")
    }

    // MARK: - 上课提醒（本地通知）

    /// 设置页开关：开启前请求通知权限并排定提醒；关闭则清除全部已排提醒。
    @discardableResult
    func setClassReminder(enabled: Bool) async -> Bool {
        if !enabled {
            updatePrefs { $0.classReminderEnabled = false }
            await ClassReminderScheduler.shared.cancelAll()
            return true
        }
        let granted = await ClassReminderScheduler.shared.requestAuthorization()
        guard granted else {
            updatePrefs { $0.classReminderEnabled = false }
            toast("未获得通知权限，请到系统设置中允许「吉通」发送通知")
            return false
        }
        updatePrefs { $0.classReminderEnabled = true }
        await rescheduleClassRemindersIfNeeded()
        toast(session.zfConnected && !courses.isEmpty ? "已开启上课提醒（课前 15 分钟）" : "已开启上课提醒，同步课表后生效")
        return true
    }

    /// 仅在开关开启、已授权且已连接教务时排定提醒（每次同步课表后自动调用）。
    func rescheduleClassRemindersIfNeeded() async {
        guard prefs.classReminderEnabled, session.zfConnected else { return }
        let status = await ClassReminderScheduler.shared.authorizationStatus()
        guard status == .authorized || status == .provisional || status == .ephemeral else { return }
        await ClassReminderScheduler.shared.reschedule(courses: courses, semester: activeSemester, slots: slots)
    }

    // MARK: - Prefs

    func updatePrefs(_ mutate: (inout AppPrefs) -> Void) {
        let oldPreset = prefs.timetablePreset
        let oldStart = prefs.semesterStartOverride
        let oldWeeks = prefs.totalWeeks
        var p = prefs
        mutate(&p)
        p.totalWeeks = max(1, min(p.totalWeeks, 30))
        prefs = p
        savePrefs()
        if prefs.classReminderEnabled && (p.timetablePreset != oldPreset || p.semesterStartOverride != oldStart || p.totalWeeks != oldWeeks) {
            Task { await self.rescheduleClassRemindersIfNeeded() }
        }
    }

    // MARK: - Countdowns

    func addCountdown(title: String, date: String, note: String) {
        let t = title.trimmed
        guard !t.isEmpty, CampusTime.parseDay(date) != nil else { return }
        countdowns.append(CountdownItem(id: UUID().uuidString, title: t, date: date, note: note.trimmed))
        countdowns.sort { ($0.dateValue ?? .distantFuture) < ($1.dateValue ?? .distantFuture) }
        DiskStore.save(countdowns, name: FileName.countdowns)
    }

    func deleteCountdown(_ id: String) {
        countdowns.removeAll { $0.id == id }
        DiskStore.save(countdowns, name: FileName.countdowns)
    }

    func addCountdownFromExam(_ exam: ServerExamEntry) {
        guard !exam.examDate.trimmed.isEmpty, CampusTime.parseDay(exam.examDate.trimmed) != nil else { return }
        let title = exam.courseName.trimmed.isEmpty ? "期末考试" : exam.courseName.trimmed
        let noteParts = [
            exam.displayTime.isEmpty ? nil : exam.displayTime,
            exam.displayLocation.isEmpty ? nil : exam.displayLocation,
            exam.teacher.trimmed.isEmpty ? nil : "任课：\(exam.teacher.trimmed)",
            exam.note.trimmed.isEmpty ? nil : exam.note.trimmed,
        ].compactMap { $0 }
        let note = noteParts.joined(separator: " · ")
        if let idx = countdowns.firstIndex(where: { $0.title == title && $0.date == exam.examDate.trimmed }) {
            countdowns[idx].note = note
        } else {
            countdowns.append(CountdownItem(id: UUID().uuidString, title: title, date: exam.examDate.trimmed, note: note))
        }
        countdowns.sort { ($0.dateValue ?? .distantFuture) < ($1.dateValue ?? .distantFuture) }
        DiskStore.save(countdowns, name: FileName.countdowns)
    }
}
