import SwiftUI

struct ScheduleView: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.colorScheme) private var scheme

    @State private var selectedWeek: Int? = nil
    @State private var viewMode: String = "grid"
    @State private var selectedSession: CourseSession?

    private var totalWeeks: Int { max(app.activeSemester.totalWeeks, 1) }

    private var displayWeek: Int {
        min(max(selectedWeek ?? app.currentWeek, 1), totalWeeks)
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    topBar
                    if !app.session.zfConnected && !app.session.casConnected {
                        loginPrompt
                    } else if app.courses.isEmpty {
                        if app.isSyncing { syncingCard } else { emptyState }
                    } else {
                        weekNavigator
                        if viewMode == "grid" {
                            gridView
                        } else {
                            listView
                        }
                        unplacedSection
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 4)
                .padding(.bottom, 28)
            }
            .background(AppBackdrop().ignoresSafeArea())
            .refreshable { await app.refreshAll() }
            .navigationTitle("课表")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    NavigationLink(value: AppRoute.settings) {
                        Image(systemName: "gearshape.fill").foregroundStyle(app.accentColor)
                    }
                }
            }
            .appRoutes()
            .sheet(item: $selectedSession) { s in
                CourseDetailSheet(session: s)
                    .presentationDetents([.medium, .large])
                    .presentationDragIndicator(.visible)
            }
        }
    }

    // MARK: - 顶部

    private var topBar: some View {
        HStack(alignment: .center, spacing: 10) {
            VStack(alignment: .leading, spacing: 2) {
                Text("第 \(displayWeek) 周")
                    .font(.system(size: 26, weight: .heavy, design: .rounded))
                Text(app.activeSemester.label.isEmpty ? "当前学期" : app.activeSemester.label)
                    .font(.caption).foregroundStyle(.secondary)
            }
            Spacer()
            LiquidSegmentedControl(
                options: [(value: "grid", label: "周视图"), (value: "list", label: "列表")],
                selection: $viewMode
            )
            .frame(width: 148)
        }
    }

    private var weekNavigator: some View {
        HStack(spacing: 8) {
            Button {
                selectedWeek = max(1, displayWeek - 1)
            } label: {
                Image(systemName: "chevron.left")
                    .font(.footnote.weight(.bold))
                    .frame(width: 34, height: 34)
                    .background(Circle().fill(.ultraThinMaterial))
            }
            .buttonStyle(.plain)
            .disabled(displayWeek <= 1)
            .opacity(displayWeek <= 1 ? 0.35 : 1)

            ScrollViewReader { proxy in
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(1...totalWeeks, id: \.self) { w in
                            Button {
                                selectedWeek = w
                            } label: {
                                VStack(spacing: 0) {
                                    Text("\(w)")
                                        .font(.system(size: 15, weight: w == displayWeek ? .bold : .medium, design: .rounded))
                                    Text(w == app.currentWeek ? "本周" : " ")
                                        .font(.system(size: 8, weight: .semibold))
                                }
                                .foregroundStyle(w == displayWeek ? .white : .primary)
                                .frame(width: 36, height: 40)
                                .background(
                                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                                        .fill(w == displayWeek ? app.accentColor : Color.primary.opacity(0.06))
                                )
                            }
                            .buttonStyle(.plain)
                            .id(w)
                        }
                    }
                    .padding(.vertical, 2)
                }
                .onAppear { proxy.scrollTo(displayWeek, anchor: .center) }
                .onChange(of: displayWeek) { _, w in
                    withAnimation(.easeOut(duration: 0.2)) { proxy.scrollTo(w, anchor: .center) }
                }
            }

            Button {
                if displayWeek == app.currentWeek { selectedWeek = nil } else { selectedWeek = app.currentWeek }
            } label: {
                Text("本周")
                    .font(.caption.weight(.bold))
                    .foregroundStyle(app.accentColor)
                    .padding(.horizontal, 10).padding(.vertical, 8)
                    .background(Capsule().fill(app.accentColor.opacity(0.12)))
            }
            .buttonStyle(.plain)

            Button {
                selectedWeek = min(totalWeeks, displayWeek + 1)
            } label: {
                Image(systemName: "chevron.right")
                    .font(.footnote.weight(.bold))
                    .frame(width: 34, height: 34)
                    .background(Circle().fill(.ultraThinMaterial))
            }
            .buttonStyle(.plain)
            .disabled(displayWeek >= totalWeeks)
            .opacity(displayWeek >= totalWeeks ? 0.35 : 1)
        }
    }

    // MARK: - 周网格

    private var gridView: some View {
        let sessions = app.sessions(inWeek: displayWeek)
        let days: [Int] = app.prefs.showWeekend ? Array(1...7) : Array(1...5)
        let slotList = app.slots
        let maxSlot = max(slotList.map { $0.index }.max() ?? 10, sessions.compactMap { $0.sections.max() }.max() ?? 0, 10)
        let todayIdx = CampusTime.weekdayIndex(Date())
        return GlassCard(padding: 10, cornerRadius: 24) {
            VStack(spacing: 6) {
                HStack(spacing: 0) {
                    Color.clear.frame(width: 30, height: 1)
                    ForEach(days, id: \.self) { d in
                        let isToday = displayWeek == app.currentWeek && d == todayIdx
                        VStack(spacing: 1) {
                            Text(Self.weekdayShort(d))
                                .font(.caption.weight(isToday ? .heavy : .semibold))
                            Text(Self.dayNumber(d, week: displayWeek, semester: app.activeSemester))
                                .font(.system(size: 10, design: .rounded))
                                .foregroundStyle(isToday ? app.accentColor : .secondary)
                        }
                        .frame(maxWidth: .infinity)
                    }
                }

                GeometryReader { geo in
                    let timeCol: CGFloat = 30
                    let spacing: CGFloat = 4
                    let cellW = max(10, (geo.size.width - timeCol - spacing * CGFloat(days.count - 1)) / CGFloat(days.count))
                    let rowH: CGFloat = 58
                    ZStack(alignment: .topLeading) {
                        ForEach(slotList, id: \.index) { slot in
                            VStack(alignment: .trailing, spacing: 0) {
                                Text("\(slot.index)")
                                    .font(.system(size: 11, weight: .bold, design: .rounded))
                                    .foregroundStyle(.secondary)
                                if let s = slot.startMinutes {
                                    Text(CampusTime.hmString(s))
                                        .font(.system(size: 8, design: .monospaced))
                                        .foregroundStyle(.tertiary)
                                }
                            }
                            .frame(width: timeCol - 4, height: rowH, alignment: .topTrailing)
                            .offset(y: CGFloat(slot.index - 1) * rowH + 4)
                        }

                        ForEach(days, id: \.self) { d in
                            if let col = days.firstIndex(of: d) {
                                ForEach(1...maxSlot, id: \.self) { row in
                                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                                        .fill(Color.primary.opacity(row % 2 == 0 ? 0.03 : 0.055))
                                        .frame(width: cellW, height: rowH - 4)
                                        .offset(x: timeCol + CGFloat(col) * (cellW + spacing), y: CGFloat(row - 1) * rowH)
                                }
                            }
                        }

                        ForEach(sessions.filter { days.contains($0.day) }) { s in
                            if let col = days.firstIndex(of: s.day) {
                                let start = min(s.sections.first ?? 1, maxSlot)
                                let end = min(s.sections.last ?? start, maxSlot)
                                let span = max(1, end - start + 1)
                                let blockH = CGFloat(span) * rowH - 6
                                Button {
                                    selectedSession = s
                                } label: {
                                    CourseBlockView(session: s, width: cellW, height: blockH)
                                }
                                .buttonStyle(.plain)
                                .offset(x: timeCol + CGFloat(col) * (cellW + spacing), y: CGFloat(start - 1) * rowH + 2)
                            }
                        }
                    }
                }
                .frame(height: CGFloat(maxSlot) * 58 + 4)

                if sessions.isEmpty {
                    Text(app.courses.isEmpty ? "本学期暂无课程" : "第 \(displayWeek) 周没有课程安排")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .padding(.top, 2)
                }
            }
        }
    }

    private static func weekdayShort(_ d: Int) -> String {
        ["一", "二", "三", "四", "五", "六", "日"][max(0, min(6, d - 1))]
    }

    private static func dayNumber(_ d: Int, week: Int, semester: Semester) -> String {
        guard let date = WeekCalculator.dateOf(semester: semester, week: week, day: d) else { return " " }
        return "\(CampusTime.components(date).day ?? 0)"
    }

    // MARK: - 列表视图

    private var listView: some View {
        let sessions = app.sessions(inWeek: displayWeek)
        return VStack(alignment: .leading, spacing: 10) {
            if sessions.isEmpty {
                GlassCard(padding: 16) {
                    HStack(spacing: 12) {
                        IconBadge(icon: "calendar.badge.exclamationmark", color: app.accentColor, size: 42)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("第 \(displayWeek) 周没有课程安排").font(.subheadline.weight(.semibold))
                            Text("切换其他周次看看，或在设置中调整开学日期").font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                    }
                }
            } else {
                ForEach(groupedByDay(sessions), id: \.day) { group in
                    VStack(alignment: .leading, spacing: 6) {
                        Text("\(Self.weekdayFull(group.day)) · \(Self.shortDate(group.date))")
                            .font(.footnote.weight(.bold))
                            .foregroundStyle(.secondary)
                        GlassCard(padding: 4, cornerRadius: 22) {
                            VStack(spacing: 0) {
                                ForEach(Array(group.sessions.enumerated()), id: \.element.id) { idx, s in
                                    Button {
                                        selectedSession = s
                                    } label: {
                                        HStack(spacing: 12) {
                                            RoundedRectangle(cornerRadius: 2).fill(Appearance.courseColor(s.course)).frame(width: 4, height: 40)
                                            VStack(alignment: .leading, spacing: 3) {
                                                Text(s.course.name).font(.subheadline.weight(.semibold)).foregroundStyle(.primary).lineLimit(1)
                                                Text([s.course.room, s.course.teacher].filter { !$0.isEmpty }.joined(separator: " · "))
                                                    .font(.caption).foregroundStyle(.secondary).lineLimit(1)
                                            }
                                            Spacer(minLength: 4)
                                            VStack(alignment: .trailing, spacing: 2) {
                                                Text(s.timeRangeText).font(.system(size: 12, weight: .semibold, design: .monospaced)).foregroundStyle(.primary)
                                                Text(s.sectionText).font(.caption2).foregroundStyle(.secondary)
                                            }
                                        }
                                        .padding(.horizontal, 12).padding(.vertical, 10)
                                        .contentShape(Rectangle())
                                    }
                                    .buttonStyle(.plain)
                                    .overlay(alignment: .bottom) {
                                        if idx != group.sessions.count - 1 { Divider().padding(.leading, 18) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private struct DayGroup {
        let day: Int
        let date: Date
        let sessions: [CourseSession]
    }

    private func groupedByDay(_ sessions: [CourseSession]) -> [DayGroup] {
        var out: [DayGroup] = []
        for s in sessions {
            if let idx = out.firstIndex(where: { $0.day == s.day }) {
                let old = out[idx]
                out[idx] = DayGroup(day: old.day, date: old.date, sessions: old.sessions + [s])
            } else {
                out.append(DayGroup(day: s.day, date: s.date, sessions: [s]))
            }
        }
        return out.sorted { $0.day < $1.day }
    }

    private static func weekdayFull(_ d: Int) -> String {
        ["周一", "周二", "周三", "周四", "周五", "周六", "周日"][max(0, min(6, d - 1))]
    }

    private static func shortDate(_ date: Date) -> String {
        let c = CampusTime.components(date)
        return "\(c.month ?? 0)月\(c.day ?? 0)日"
    }

    // MARK: - 未排课课程

    @ViewBuilder private var unplacedSection: some View {
        let unplaced = SessionExpander.unplaced(app.courses)
        if !unplaced.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                SectionHeader(title: "集中实训 / 时间待定", trailing: "\(unplaced.count) 门")
                GlassCard(padding: 4, cornerRadius: 22) {
                    VStack(spacing: 0) {
                        ForEach(Array(unplaced.enumerated()), id: \.element.id) { idx, c in
                            HStack(spacing: 10) {
                                RoundedRectangle(cornerRadius: 2).fill(Appearance.courseColor(c)).frame(width: 4, height: 30)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(c.name).font(.subheadline.weight(.semibold)).lineLimit(1)
                                    Text([c.teacher, WeeksSpec.describe(c.weeks)].filter { !$0.isEmpty }.joined(separator: " · "))
                                        .font(.caption).foregroundStyle(.secondary).lineLimit(1)
                                }
                                Spacer()
                            }
                            .padding(.horizontal, 12).padding(.vertical, 10)
                            .overlay(alignment: .bottom) {
                                if idx != unplaced.count - 1 { Divider().padding(.leading, 18) }
                            }
                        }
                    }
                }
            }
        }
    }

    // MARK: - 状态卡片

    private var loginPrompt: some View {
        GlassCard(padding: 18) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 12) {
                    IconBadge(icon: "calendar.badge.plus", color: app.accentColor, size: 46)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("登录后同步你的课表").font(.headline)
                        Text("从正方教务读取本学期课程、节次与周次，自动对齐校历").font(.caption).foregroundStyle(.secondary)
                    }
                }
                Button("去登录") { app.showLogin = true }
                    .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
            }
        }
    }

    private var syncingCard: some View {
        GlassCard(padding: 18) {
            HStack(spacing: 12) {
                ProgressView()
                VStack(alignment: .leading, spacing: 2) {
                    Text("正在同步课表…").font(.subheadline.weight(.semibold))
                    if !app.syncingStage.isEmpty { Text(app.syncingStage).font(.caption).foregroundStyle(.secondary) }
                }
                Spacer()
            }
        }
    }

    private var emptyState: some View {
        GlassCard(padding: 18) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 12) {
                    IconBadge(icon: "calendar", color: app.accentColor, size: 46)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("暂无课表数据").font(.headline)
                        Text(app.lastSyncError ?? "下拉刷新，或点击下方按钮立即从教务同步")
                            .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                    }
                }
                Button {
                    Task { await app.refreshAll() }
                } label: {
                    Text("立即同步")
                }
                .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                .disabled(app.isSyncing)
            }
        }
    }
}

// MARK: - 课程块

struct CourseBlockView: View {
    let session: CourseSession
    let width: CGFloat
    let height: CGFloat

    var body: some View {
        let color = Appearance.courseColor(session.course)
        VStack(alignment: .leading, spacing: 2) {
            Text(session.course.name)
                .font(.system(size: height >= 100 ? 12 : 11, weight: .bold))
                .foregroundStyle(.white)
                .lineLimit(height >= 100 ? 3 : 2)
                .minimumScaleFactor(0.75)
                .multilineTextAlignment(.leading)
            Spacer(minLength: 0)
            if height >= 54 {
                Text(session.course.room)
                    .font(.system(size: 9, weight: .medium))
                    .foregroundStyle(.white.opacity(0.9))
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
            }
        }
        .padding(6)
        .frame(width: width, height: height, alignment: .topLeading)
        .background(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(LinearGradient(colors: [color, color.opacity(0.80)], startPoint: .topLeading, endPoint: .bottomTrailing))
        )
        .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).strokeBorder(.white.opacity(0.18), lineWidth: 0.6))
        .shadow(color: color.opacity(0.25), radius: 4, x: 0, y: 2)
        .contentShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
    }
}

// MARK: - 课程详情

struct CourseDetailSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let session: CourseSession

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    HStack(alignment: .top, spacing: 12) {
                        RoundedRectangle(cornerRadius: 3)
                            .fill(Appearance.courseColor(session.course))
                            .frame(width: 6, height: 52)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(session.course.name)
                                .font(.system(size: 22, weight: .heavy, design: .rounded))
                                .fixedSize(horizontal: false, vertical: true)
                            Text([session.course.teacher, session.sectionText].filter { !$0.isEmpty }.joined(separator: " · "))
                                .font(.subheadline).foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 0)
                        Button { dismiss() } label: {
                            Image(systemName: "xmark.circle.fill").font(.title3).foregroundStyle(.secondary)
                        }
                        .buttonStyle(.plain)
                    }
                    GlassCard(padding: 16) {
                        VStack(spacing: 12) {
                            DetailRow(label: "上课时间", value: session.timeRangeText.isEmpty ? session.sectionText : "\(session.timeRangeText) · \(session.sectionText)")
                            Divider().opacity(0.5)
                            DetailRow(label: "上课地点", value: session.course.room.isEmpty ? "待定" : session.course.room)
                            Divider().opacity(0.5)
                            DetailRow(label: "授课教师", value: session.course.teacher.isEmpty ? "未填写" : session.course.teacher)
                            Divider().opacity(0.5)
                            DetailRow(label: "上课周次", value: session.course.weeks.isEmpty ? "每周" : WeeksSpec.describe(session.course.weeks))
                            Divider().opacity(0.5)
                            DetailRow(label: "所属学期", value: app.activeSemester.label.isEmpty ? "当前学期" : app.activeSemester.label)
                        }
                    }
                }
                .padding(18)
            }
        }
    }
}

struct DetailRow: View {
    let label: String
    let value: String
    var body: some View {
        HStack(alignment: .top) {
            Text(label).font(.subheadline).foregroundStyle(.secondary).frame(width: 76, alignment: .leading)
            Text(value).font(.subheadline.weight(.medium)).frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}
