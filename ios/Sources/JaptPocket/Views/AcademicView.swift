import SwiftUI

/// 校历选课 / 学业档案：官方校历、本学期选课名单、学业预警与评教状态。
struct AcademicView: View {
    @EnvironmentObject private var app: AppModel

    private enum Tab: String, CaseIterable, Identifiable {
        case calendar = "校历"
        case enrolled = "选课名单"
        case status = "学情"
        var id: String { rawValue }
    }

    @State private var tab: Tab = .calendar

    @State private var calendar: ZfCalendarInfo?
    @State private var calLoaded = false
    @State private var calLoading = false
    @State private var calError: String?

    @State private var enrolled: [ZfEnrolledCourse] = []
    @State private var enrolledLoaded = false
    @State private var enrolledLoading = false
    @State private var enrolledError: String?

    @State private var warnings: [String] = []
    @State private var evalPending: Int?
    @State private var statusLoaded = false
    @State private var statusLoading = false
    @State private var warningsError: String?
    @State private var evalError: String?

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    LiquidSegmentedControl(
                        options: Tab.allCases.map { (value: $0, label: $0.rawValue) },
                        selection: $tab
                    )

                    if !app.session.zfConnected && !app.session.casConnected {
                        loginPrompt
                    } else {
                        switch tab {
                        case .calendar: calendarTab
                        case .enrolled: enrolledTab
                        case .status: statusTab
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 6)
                .padding(.bottom, 28)
            }
        }
        .navigationTitle("校历与选课")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .task(id: app.session.zfConnected) {
            guard app.session.zfConnected else { return }
            await loadCalendar()
        }
        .onChange(of: tab) { _, t in
            guard app.session.zfConnected else { return }
            Task {
                if t == .enrolled && !enrolledLoaded { await loadEnrolled() }
                if t == .status && !statusLoaded { await loadStatus() }
            }
        }
    }

    // MARK: - 校历

    @ViewBuilder private var calendarTab: some View {
        if calLoading && !calLoaded {
            loadingCard("正在读取官方校历…")
        } else if let err = calError, calendar == nil {
            errorCard(err) { Task { await loadCalendar() } }
        } else if let cal = calendar {
            officialCalendarCard(cal)
        } else {
            fallbackCalendarCard
        }
    }

    private func officialCalendarCard(_ cal: ZfCalendarInfo) -> some View {
        let today = Date()
        let label = SemesterOption.label(xnm: cal.xnm, xqm: cal.xqm)
        let start = cal.start
        let end = cal.end
        let currentWeek: Int = {
            guard let s = start else { return 1 }
            let days = CampusTime.daysBetween(CampusTime.monday(of: today), CampusTime.monday(of: s))
            let w = Int(floor(Double(days) / 7.0)) + 1
            return min(max(w, 1), max(cal.totalWeeks, 1))
        }()
        let total = max(cal.totalWeeks, 1)
        return VStack(alignment: .leading, spacing: 14) {
            GlassCard(padding: 18, cornerRadius: 24) {
                VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        Pill(text: "官方校历", icon: "checkmark.seal.fill", color: app.accentColor)
                        Spacer()
                        if calLoading { ProgressView().controlSize(.small) }
                    }
                    Text(label).font(.system(size: 22, weight: .heavy, design: .rounded))
                    HStack(alignment: .top, spacing: 0) {
                        calStat("开学日期", start.map { Self.monthDay($0) } ?? cal.startDate)
                        calStat("结课日期", end.map { Self.monthDay($0) } ?? (cal.endDate.isEmpty ? "—" : cal.endDate))
                        calStat("总周数", "\(cal.totalWeeks) 周")
                    }
                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text("当前进度").font(.footnote.weight(.semibold))
                            Spacer()
                            Text("第 \(currentWeek) / \(total) 周").font(.footnote).foregroundStyle(.secondary)
                        }
                        GeometryReader { geo in
                            ZStack(alignment: .leading) {
                                Capsule().fill(Color.primary.opacity(0.08))
                                Capsule()
                                    .fill(LinearGradient(colors: [app.accentColor, app.accentColor.opacity(0.6)], startPoint: .leading, endPoint: .trailing))
                                    .frame(width: max(8, geo.size.width * CGFloat(min(max(currentWeek, 0), total)) / CGFloat(total)))
                            }
                        }
                        .frame(height: 8)
                    }
                    if !cal.classDates.isEmpty {
                        Divider().opacity(0.5)
                        HStack(spacing: 8) {
                            Image(systemName: "calendar.badge.checkmark").foregroundStyle(app.accentColor)
                            Text("校历共标注 \(cal.classDates.count) 个上课日")
                                .font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                }
            }
            Text("校历来自教务系统「校历查询」（Y210501）。课表周次与「第几周」均按此校历计算；如需纠正，可在 设置 → 课表与作息 中手动指定开学日期或总周数。")
                .font(.caption2).foregroundStyle(.tertiary).padding(.horizontal, 4)
            Button {
                Task { await loadCalendar() }
            } label: {
                HStack { Image(systemName: "arrow.clockwise"); Text("刷新校历") }
                    .font(.footnote.weight(.semibold)).foregroundStyle(app.accentColor)
            }
            .buttonStyle(.plain)
            .padding(.leading, 4)
        }
    }

    private func calStat(_ title: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(value).font(.system(size: 16, weight: .heavy, design: .rounded)).lineLimit(1).minimumScaleFactor(0.75)
            Text(title).font(.caption2).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var fallbackCalendarCard: some View {
        let sem = app.activeSemester
        return GlassCard(padding: 18) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 12) {
                    IconBadge(icon: "calendar", color: app.accentColor, size: 44)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("暂未读取到官方校历").font(.headline)
                        Text("当前使用本地学期设置：\(sem.label)，\(sem.startDate) 开学，共 \(sem.totalWeeks) 周")
                            .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                    }
                }
                Button("重新读取校历") { Task { await loadCalendar() } }
                    .font(.footnote.weight(.bold)).foregroundStyle(app.accentColor).buttonStyle(.plain)
            }
        }
    }

    // MARK: - 选课名单

    @ViewBuilder private var enrolledTab: some View {
        if enrolledLoading && !enrolledLoaded {
            loadingCard("正在读取本学期选课名单…")
        } else if let err = enrolledError, enrolled.isEmpty {
            errorCard(err) { Task { await loadEnrolled() } }
        } else if enrolled.isEmpty {
            GlassCard(padding: 18) {
                HStack(spacing: 12) {
                    IconBadge(icon: "list.bullet.rectangle", color: app.accentColor, size: 44)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("本学期暂无选课记录").font(.headline)
                        Text("选课名单来自教务「我的选课」（N255010），以学校实时数据为准")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 0)
                }
            }
        } else {
            VStack(alignment: .leading, spacing: 10) {
                let totalCredits = enrolled.reduce(0.0) { $0 + $1.creditValue }
                HStack {
                    Text("共 \(enrolled.count) 门课程").font(.subheadline.weight(.bold))
                    Text("· 合计 \(GradeRow.num(totalCredits)) 学分").font(.footnote).foregroundStyle(.secondary)
                    Spacer()
                    if enrolledLoading { ProgressView().controlSize(.small) }
                }
                .padding(.horizontal, 4)
                GlassCard(padding: 4, cornerRadius: 22) {
                    VStack(spacing: 0) {
                        ForEach(Array(enrolled.enumerated()), id: \.element.id) { idx, c in
                            enrolledRow(c)
                            if idx != enrolled.count - 1 { Divider().padding(.leading, 16) }
                        }
                    }
                }
                Button {
                    Task { await loadEnrolled() }
                } label: {
                    HStack { Image(systemName: "arrow.clockwise"); Text("刷新选课名单") }
                        .font(.footnote.weight(.semibold)).foregroundStyle(app.accentColor)
                }
                .buttonStyle(.plain)
                .padding(.leading, 4)
            }
        }
    }

    private func enrolledRow(_ c: ZfEnrolledCourse) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text(c.courseName).font(.subheadline.weight(.semibold)).lineLimit(2)
                if c.isRetake { Pill(text: "重修", color: Color(hex: 0xE8710A)) }
                Spacer(minLength: 4)
                if !c.credit.isEmpty {
                    Text("\(c.credit) 学分").font(.caption.weight(.semibold)).foregroundStyle(app.accentColor)
                }
            }
            let sub = [c.teacher, c.category].filter { !$0.isEmpty }.joined(separator: " · ")
            if !sub.isEmpty {
                Text(sub).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
            if !c.scheduleText.isEmpty || !c.locationText.isEmpty {
                HStack(spacing: 4) {
                    Image(systemName: "clock").font(.system(size: 9)).foregroundStyle(.tertiary)
                    Text([c.scheduleText, c.locationText].filter { !$0.isEmpty }.joined(separator: " · "))
                        .font(.caption2).foregroundStyle(.secondary).lineLimit(2)
                }
            }
            if !c.className.isEmpty {
                Text("教学班：\(c.className)").font(.caption2).foregroundStyle(.tertiary).lineLimit(1)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 14)
        .padding(.vertical, 11)
    }

    // MARK: - 学情

    private var statusTab: some View {
        VStack(alignment: .leading, spacing: 14) {
            if statusLoading && !statusLoaded {
                loadingCard("正在查询学业预警与评教任务…")
            } else {
                warningCard
                evalCard
                profileCard
                if warningsError != nil || evalError != nil {
                    Button {
                        Task { await loadStatus() }
                    } label: {
                        HStack { Image(systemName: "arrow.clockwise"); Text("重新查询") }
                            .font(.footnote.weight(.semibold)).foregroundStyle(app.accentColor)
                    }
                    .buttonStyle(.plain)
                    .padding(.leading, 4)
                }
            }
        }
    }

    private var warningCard: some View {
        GlassCard(padding: 16) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 12) {
                    IconBadge(icon: warnings.isEmpty ? "checkmark.shield.fill" : "exclamationmark.triangle.fill",
                              color: warnings.isEmpty ? Color(hex: 0x16A34A) : Color(hex: 0xE8710A), size: 42)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("学业预警").font(.subheadline.weight(.bold))
                        if let e = warningsError {
                            Text(e).font(.caption).foregroundStyle(Color(hex: 0xD93025)).fixedSize(horizontal: false, vertical: true)
                        } else if warnings.isEmpty {
                            Text("状态正常，暂无学业预警").font(.caption).foregroundStyle(.secondary)
                        } else {
                            Text("发现 \(warnings.count) 条学业预警，请及时关注").font(.caption).foregroundStyle(Color(hex: 0xE8710A))
                        }
                    }
                    Spacer(minLength: 0)
                }
                if !warnings.isEmpty && warningsError == nil {
                    Divider().opacity(0.5)
                    ForEach(Array(warnings.enumerated()), id: \.offset) { _, w in
                        HStack(alignment: .top, spacing: 6) {
                            Circle().fill(Color(hex: 0xE8710A)).frame(width: 5, height: 5).padding(.top, 6)
                            Text(w).font(.caption).fixedSize(horizontal: false, vertical: true)
                        }
                    }
                }
            }
        }
    }

    private var evalCard: some View {
        GlassCard(padding: 16) {
            HStack(spacing: 12) {
                IconBadge(icon: "checkmark.seal.fill", color: app.accentColor, size: 42)
                VStack(alignment: .leading, spacing: 2) {
                    Text("学生评教").font(.subheadline.weight(.bold))
                    if let e = evalError, evalPending == nil {
                        Text(e).font(.caption).foregroundStyle(Color(hex: 0xD93025)).fixedSize(horizontal: false, vertical: true)
                    } else if let n = evalPending {
                        Text(n == 0 ? "当前无待评教任务" : "有 \(n) 门课程待评教").font(.caption).foregroundStyle(n == 0 ? .secondary : Color(hex: 0xE8710A))
                    } else {
                        Text("暂未查询").font(.caption).foregroundStyle(.secondary)
                    }
                }
                Spacer(minLength: 0)
                if let n = evalPending, n > 0 {
                    Pill(text: "待评 \(n)", color: Color(hex: 0xE8710A))
                }
            }
        }
    }

    private var profileCard: some View {
        let p = app.profile
        return GlassCard(padding: 16) {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text("学籍档案").font(.subheadline.weight(.bold))
                    Spacer()
                    Text("来自教务公开信息").font(.caption2).foregroundStyle(.tertiary)
                }
                if p.hasAcademicInfo {
                    VStack(spacing: 9) {
                        if !p.name.isEmpty { DetailRow(label: "姓名", value: p.name) }
                        if !p.studentId.isEmpty { DetailRow(label: "学号", value: MeView.maskAccount(p.studentId)) }
                        if !p.college.isEmpty { DetailRow(label: "学院", value: p.college) }
                        if !p.major.isEmpty { DetailRow(label: "专业", value: p.major) }
                        if !p.className.isEmpty { DetailRow(label: "班级", value: p.className) }
                        if !p.grade.isEmpty { DetailRow(label: "年级", value: p.grade) }
                        if !p.studyYears.isEmpty { DetailRow(label: "学制", value: p.studyYears) }
                        if !p.educationLevel.isEmpty { DetailRow(label: "学历层次", value: p.educationLevel) }
                        if !p.status.isEmpty { DetailRow(label: "学籍状态", value: p.status) }
                    }
                } else {
                    Text("暂无学籍档案，同步课表后会自动补全姓名、学院、专业与班级。")
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
        }
    }

    // MARK: - 通用卡片

    private func loadingCard(_ text: String) -> some View {
        GlassCard(padding: 18) {
            HStack(spacing: 12) {
                ProgressView()
                Text(text).font(.subheadline).foregroundStyle(.secondary)
                Spacer()
            }
        }
    }

    private func errorCard(_ message: String, retry: @escaping () -> Void) -> some View {
        GlassCard(padding: 16) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .top, spacing: 10) {
                    Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(Color(hex: 0xE8710A))
                    Text(message).font(.subheadline).fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 0)
                }
                Button("重试", action: retry)
                    .font(.footnote.weight(.bold)).foregroundStyle(app.accentColor).buttonStyle(.plain)
            }
        }
    }

    private var loginPrompt: some View {
        GlassCard(padding: 20) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 12) {
                    IconBadge(icon: "calendar.badge.clock", color: app.accentColor, size: 46)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("登录后查看校历与选课").font(.headline)
                        Text("官方校历、已选课程与学分、学业预警与评教状态").font(.caption).foregroundStyle(.secondary)
                    }
                }
                Button("去登录") { app.showLogin = true }
                    .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
            }
        }
    }

    // MARK: - Loaders

    private func loadCalendar() async {
        guard app.session.zfConnected, !calLoading else { return }
        calLoading = true
        calError = nil
        defer { calLoading = false; calLoaded = true }
        do {
            let term = app.currentTerm
            calendar = try await app.zfCall { try await $0.fetchCalendar(xnm: term.xnm, xqm: term.xqm) }
            if calendar == nil { calError = "未能读取官方校历页面" }
        } catch {
            calError = AppError.userMessage(error)
        }
    }

    private func loadEnrolled() async {
        guard app.session.zfConnected, !enrolledLoading else { return }
        enrolledLoading = true
        enrolledError = nil
        defer { enrolledLoading = false; enrolledLoaded = true }
        do {
            let term = app.currentTerm
            enrolled = try await app.zfCall { try await $0.fetchEnrolledCourses(xnm: term.xnm, xqm: term.xqm) }
        } catch {
            enrolledError = AppError.userMessage(error)
        }
    }

    private func loadStatus() async {
        guard app.session.zfConnected, !statusLoading else { return }
        statusLoading = true
        warningsError = nil
        evalError = nil
        defer { statusLoading = false; statusLoaded = true }
        do {
            warnings = try await app.zfCall { try await $0.fetchAcademicWarnings() }
        } catch {
            warningsError = AppError.userMessage(error)
        }
        do {
            evalPending = try await app.zfCall { try await $0.fetchEvalPendingCount() }
        } catch {
            evalError = AppError.userMessage(error)
        }
    }

    private static func monthDay(_ d: Date) -> String {
        let c = CampusTime.components(d)
        return "\(c.month ?? 0)月\(c.day ?? 0)日"
    }
}
