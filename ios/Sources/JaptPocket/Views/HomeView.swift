import SwiftUI
import Combine

struct HomeView: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.colorScheme) private var scheme
    @State private var now = Date()
    @State private var selectedAnnouncement: ServerAnnouncement?
    private let timer = Timer.publish(every: 30, on: .main, in: .common).autoconnect()

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    header
                    if let pinned = app.pinnedAnnouncement {
                        pinnedAnnouncementBanner(pinned)
                    }
                    heroCard
                    if app.isLoggedIn {
                        quickActions
                        if let err = app.lastSyncError, !app.isSyncing {
                            syncErrorBanner(err)
                        }
                        todaySection
                        overviewSection
                    } else {
                        featurePreview
                    }
                    footerNote
                }
                .padding(.horizontal, 18)
                .padding(.top, 6)
                .padding(.bottom, 30)
            }
            .background(AppBackdrop().ignoresSafeArea())
            .refreshable {
                await app.refreshAll()
                await app.refreshAnnouncements(force: true)
            }
            .toolbar(.hidden, for: .navigationBar)
            .appRoutes()
            .onReceive(timer) { now = $0 }
            .sheet(item: $selectedAnnouncement) { item in
                ServerAnnouncementModalSheet(announcement: item) {
                    app.acknowledgeAnnouncement(item)
                    selectedAnnouncement = nil
                }
                .environmentObject(app)
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
                .presentationCornerRadius(32)
            }
        }
    }

    private func pinnedAnnouncementBanner(_ item: ServerAnnouncement) -> some View {
        Button {
            selectedAnnouncement = item
        } label: {
            GlassCard(padding: 12, cornerRadius: 20) {
                HStack(spacing: 10) {
                    IconBadge(
                        icon: item.isImportant ? "exclamationmark.bubble.fill" : "megaphone.fill",
                        color: item.isImportant ? Color(hex: 0xE8710A) : app.accentColor,
                        size: 34
                    )
                    VStack(alignment: .leading, spacing: 2) {
                        Text(item.title)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                        Text(item.content)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    Spacer(minLength: 4)
                    Image(systemName: "chevron.right").font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
                }
            }
        }
        .buttonStyle(.plain)
    }

    // MARK: - 时间 / 问候

    private var nowMin: Int { CampusTime.minutesSinceMidnight(now) }

    private var greeting: String {
        let h = CampusTime.components(now).hour ?? 12
        switch h {
        case 5..<9: return "早上好"
        case 9..<12: return "上午好"
        case 12..<14: return "中午好"
        case 14..<18: return "下午好"
        case 18..<23: return "晚上好"
        default: return "夜深了"
        }
    }

    private var weekdayName: String {
        let idx = CampusTime.weekdayIndex(now)
        return ["周一", "周二", "周三", "周四", "周五", "周六", "周日"][max(0, min(6, idx - 1))]
    }

    private var dateText: String {
        let c = CampusTime.components(now)
        return "\(c.month ?? 0)月\(c.day ?? 0)日 \(weekdayName)"
    }

    // MARK: - Header

    private var header: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(dateText).font(.footnote.weight(.medium)).foregroundStyle(.secondary)
            Text("\(greeting)，\(app.displayName)")
                .font(.system(size: 28, weight: .heavy, design: .rounded))
                .lineLimit(1)
                .minimumScaleFactor(0.7)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    // MARK: - Hero

    @ViewBuilder private var heroCard: some View {
        if !app.session.casConnected {
            loginHero
        } else {
            statusHero
        }
    }

    private var loginHero: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 8) {
                Image(systemName: "graduationcap.fill")
                Text("吉通 · iOS").font(.caption.weight(.bold)).tracking(0.6)
            }
            .foregroundStyle(.white.opacity(0.95))
            .padding(.horizontal, 11).padding(.vertical, 5)
            .background(Capsule().fill(.white.opacity(0.18)))

            Text("连接你的校园账号")
                .font(.system(size: 24, weight: .heavy, design: .rounded))
                .foregroundStyle(.white)
            Text("一次登录，同步课表、成绩与学业档案\n直连学校官方接口，数据只保存在本机")
                .font(.subheadline)
                .foregroundStyle(.white.opacity(0.9))
                .lineSpacing(3)

            Button {
                app.showLogin = true
            } label: {
                HStack(spacing: 6) {
                    Text("立即登录")
                    Image(systemName: "arrow.right")
                }
                .font(.system(size: 15, weight: .bold))
                .foregroundStyle(app.accentColor)
                .padding(.horizontal, 18)
                .padding(.vertical, 11)
                .background(Capsule().fill(.white))
            }
            .buttonStyle(.plain)
            .padding(.top, 2)
        }
        .padding(22)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: 28, style: .continuous)
                .fill(
                    LinearGradient(
                        colors: [app.accentColor, app.accentColor.opacity(0.72), Color(hex: 0x7C67D9).opacity(0.88)],
                        startPoint: .topLeading, endPoint: .bottomTrailing
                    )
                )
        )
        .overlay(RoundedRectangle(cornerRadius: 28, style: .continuous).strokeBorder(.white.opacity(0.18), lineWidth: 1))
        .shadow(color: app.accentColor.opacity(0.30), radius: 22, x: 0, y: 12)
    }

    private var statusHero: some View {
        GlassCard(padding: 18, cornerRadius: 28) {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 8) {
                    Pill(text: "统一认证", icon: "checkmark.seal.fill", color: Color(hex: 0x16A34A))
                    if app.session.zfConnected {
                        Pill(text: "教务已连接", icon: "checkmark.circle.fill", color: app.accentColor)
                    } else {
                        Pill(text: "教务未连接", icon: "exclamationmark.circle.fill", color: Color(hex: 0xE8710A))
                    }
                    Spacer()
                    if app.isSyncing {
                        HStack(spacing: 6) {
                            ProgressView().controlSize(.small)
                            Text(app.syncingStage.isEmpty ? "同步中…" : app.syncingStage).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                        }
                    }
                }

                if !app.session.zfConnected {
                    HStack(spacing: 10) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("统一认证已连接，教务尚未连通").font(.subheadline.weight(.semibold))
                            Text("点击右侧重试，用当前票据免密建立教务会话").font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer(minLength: 8)
                        Button {
                            Task { await app.retryZfConnection() }
                        } label: {
                            Text("重试连接").font(.footnote.weight(.bold)).foregroundStyle(.white)
                                .padding(.horizontal, 14).padding(.vertical, 8)
                                .background(Capsule().fill(app.accentColor))
                        }
                        .buttonStyle(.plain)
                    }
                } else {
                    agendaBlock
                }
                weekProgress
            }
        }
    }

    private var todayAgenda: NextCourseResolver.Agenda {
        NextCourseResolver.agendaOfDay(sessions: app.todaySessions(date: now), nowMinutes: nowMin)
    }

    @ViewBuilder private var agendaBlock: some View {
        let agenda = todayAgenda
        if let ongoing = agenda.ongoing {
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 6) {
                    Circle().fill(Color(hex: 0x16A34A)).frame(width: 8, height: 8)
                    Text("正在上课").font(.caption.weight(.bold)).foregroundStyle(Color(hex: 0x16A34A))
                    if let end = ongoing.endMin {
                        Text("· 还剩 \(max(0, end - nowMin)) 分钟").font(.caption).foregroundStyle(.secondary)
                    }
                }
                Text(ongoing.course.name).font(.system(size: 22, weight: .heavy, design: .rounded)).lineLimit(2)
                Text([ongoing.course.room, ongoing.timeRangeText, ongoing.sectionText].filter { !$0.isEmpty }.joined(separator: " · "))
                    .font(.subheadline).foregroundStyle(.secondary).lineLimit(2)
            }
        } else if let next = agenda.next {
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 6) {
                    Image(systemName: "clock.fill").font(.caption).foregroundStyle(app.accentColor)
                    Text("下一节课").font(.caption.weight(.bold)).foregroundStyle(app.accentColor)
                    if let start = next.startMin {
                        Text("· \(max(0, start - nowMin)) 分钟后").font(.caption).foregroundStyle(.secondary)
                    }
                }
                Text(next.course.name).font(.system(size: 22, weight: .heavy, design: .rounded)).lineLimit(2)
                Text([next.course.room, next.timeRangeText, next.sectionText].filter { !$0.isEmpty }.joined(separator: " · "))
                    .font(.subheadline).foregroundStyle(.secondary).lineLimit(2)
            }
        } else {
            VStack(alignment: .leading, spacing: 5) {
                Text(agenda.finished.isEmpty ? "今天没有课程安排" : "今天的课程已全部结束")
                    .font(.system(size: 20, weight: .heavy, design: .rounded))
                Text(app.courses.isEmpty ? "下拉刷新，从教务同步本学期课表" : "好好休息，充充电")
                    .font(.subheadline).foregroundStyle(.secondary)
            }
        }
    }

    private var weekProgress: some View {
        let sem = app.activeSemester
        let week = app.currentWeek
        let total = max(sem.totalWeeks, 1)
        return VStack(alignment: .leading, spacing: 7) {
            HStack(alignment: .firstTextBaseline) {
                Text("第 \(week) 周").font(.subheadline.weight(.bold))
                Text("/ 共 \(total) 周").font(.caption).foregroundStyle(.secondary)
                Spacer()
                Text(sem.label).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
            GeometryReader { geo in
                ZStack(alignment: .leading) {
                    Capsule().fill(Color.primary.opacity(scheme == .dark ? 0.14 : 0.08))
                    Capsule()
                        .fill(LinearGradient(colors: [app.accentColor, app.accentColor.opacity(0.6)], startPoint: .leading, endPoint: .trailing))
                        .frame(width: max(8, geo.size.width * CGFloat(min(max(week, 0), total)) / CGFloat(total)))
                }
            }
            .frame(height: 7)
        }
    }

    // MARK: - 快捷入口

    private var quickActions: some View {
        GlassCard(padding: 12, cornerRadius: 24) {
            HStack(spacing: 0) {
                NavigationLink(value: AppRoute.grades) {
                    QuickActionLabel(icon: "chart.bar.fill", title: "成绩查询", color: Color(hex: 0xEA580C))
                }
                .buttonStyle(.plain)
                Button {
                    app.selectedTab = 1
                } label: {
                    QuickActionLabel(icon: "calendar", title: "课程表", color: app.accentColor)
                }
                .buttonStyle(.plain)
                NavigationLink(value: AppRoute.countdown) {
                    QuickActionLabel(icon: "timer", title: "倒计时", color: Color(hex: 0xE11D48))
                }
                .buttonStyle(.plain)
                Button {
                    app.selectedTab = 2
                } label: {
                    QuickActionLabel(icon: "square.grid.2x2.fill", title: "全部工具", color: Color(hex: 0x7C3AED))
                }
                .buttonStyle(.plain)
            }
        }
    }

    // MARK: - 同步错误提示

    private func syncErrorBanner(_ message: String) -> some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(Color(hex: 0xE8710A)).font(.subheadline)
            VStack(alignment: .leading, spacing: 2) {
                Text("部分数据未更新").font(.footnote.weight(.bold))
                Text(message).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 4)
            Button("重试") { Task { await app.refreshAll() } }
                .font(.footnote.weight(.bold)).foregroundStyle(app.accentColor)
                .buttonStyle(.plain)
        }
        .padding(12)
        .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(Color(hex: 0xE8710A).opacity(0.10)))
    }

    // MARK: - 今日课程

    private var todaySessions: [CourseSession] { app.todaySessions(date: now) }

    private var todaySection: some View {
        let sessions = todaySessions
        return VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "今日课程", trailing: "第 \(app.currentWeek) 周 · \(weekdayName)")
            if sessions.isEmpty {
                GlassCard(padding: 16) {
                    HStack(spacing: 12) {
                        IconBadge(icon: "cup.and.saucer.fill", color: app.accentColor, size: 42)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(app.courses.isEmpty ? "课表尚未同步" : "今天没有课程安排")
                                .font(.subheadline.weight(.semibold))
                            Text(app.courses.isEmpty ? "下拉刷新，从教务同步本学期课表" : "好好休息，充充电")
                                .font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                    }
                }
            } else {
                GlassCard(padding: 4, cornerRadius: 24) {
                    VStack(spacing: 0) {
                        ForEach(Array(sessions.enumerated()), id: \.element.id) { index, session in
                            TodaySessionRow(session: session, nowMinutes: nowMin, isLast: index == sessions.count - 1)
                        }
                    }
                }
            }
        }
    }

    // MARK: - 校园概览

    private var overviewSection: some View {
        let stats = app.gradeStats
        return VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "校园概览", trailing: app.grades.isEmpty ? nil : "已同步 \(app.grades.count) 条成绩")
            GlassCard(padding: 16) {
                HStack(spacing: 0) {
                    NavigationLink(value: AppRoute.campusCard) {
                        OverviewMetric(
                            label: "校园卡余额",
                            value: app.campusCardBalanceYuan.map { String(format: "¥%.2f", $0) } ?? "未绑定",
                            tint: Color(hex: 0x059669)
                        )
                    }
                    .buttonStyle(.plain)
                    Divider().frame(height: 34)
                    OverviewMetric(label: "本学期课程", value: app.courses.isEmpty ? "—" : "\(app.courses.count) 门", tint: app.accentColor)
                    Divider().frame(height: 34)
                    NavigationLink(value: AppRoute.grades) {
                        OverviewMetric(label: "平均绩点", value: stats.gpa.map { String(format: "%.2f", $0) } ?? "—", tint: Color(hex: 0xEA580C))
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    // MARK: - 未登录特性预告

    private var featurePreview: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "登录后可以使用")
            GlassCard(padding: 16) {
                VStack(alignment: .leading, spacing: 13) {
                    PreviewRow(icon: "calendar.badge.clock", title: "今日课表与课程进度", subtitle: "周网格课表、下一节课提醒、官方校历校准")
                    PreviewRow(icon: "chart.bar.xaxis", title: "成绩查询与绩点统计", subtitle: "全部学期成绩、加权均分、平均绩点与补考重修标记")
                    PreviewRow(icon: "person.text.rectangle", title: "学业档案", subtitle: "学院、专业、班级等公开学籍信息")
                    PreviewRow(icon: "timer", title: "考试倒计时", subtitle: "期末考试与 DDL 倒计时，一眼看清剩余天数")
                }
            }
            Text("支持课表、成绩、考试安排、图书馆、通知公告、校园卡与吉职码、后勤服务、办事大厅、宿舍水电、趣智热水、胖乖生活、火车票与公共聊天室。")
                .font(.caption)
                .foregroundStyle(.secondary)
                .padding(.horizontal, 4)
                .padding(.top, 2)
        }
    }

    private var footerNote: some View {
        HStack(spacing: 6) {
            Image(systemName: "lock.shield")
            Text("数据直连学校官方接口 · 仅保存在本机")
        }
        .font(.caption2)
        .foregroundStyle(.tertiary)
        .frame(maxWidth: .infinity)
        .padding(.top, 6)
    }
}

// MARK: - 子组件

struct QuickActionLabel: View {
    let icon: String
    let title: String
    let color: Color

    var body: some View {
        VStack(spacing: 7) {
            IconBadge(icon: icon, color: color, size: 46)
            Text(title).font(.caption.weight(.medium)).foregroundStyle(.primary).lineLimit(1)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 4)
        .contentShape(Rectangle())
    }
}

struct TodaySessionRow: View {
    @EnvironmentObject private var app: AppModel
    let session: CourseSession
    let nowMinutes: Int
    let isLast: Bool

    private enum Status { case ongoing, upcoming, finished }
    private var status: Status {
        if let start = session.startMin, let end = session.endMin {
            if nowMinutes >= start && nowMinutes < end { return .ongoing }
            if nowMinutes >= end { return .finished }
        }
        return .upcoming
    }

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(session.startMin.map { CampusTime.hmString($0) } ?? "—")
                    .font(.system(size: 15, weight: .bold, design: .monospaced))
                Text(session.endMin.map { CampusTime.hmString($0) } ?? "—")
                    .font(.system(size: 11, design: .monospaced))
                    .foregroundStyle(.secondary)
            }
            .frame(width: 46, alignment: .leading)

            RoundedRectangle(cornerRadius: 2)
                .fill(Appearance.courseColor(session.course))
                .frame(width: 4, height: 44)

            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 6) {
                    Text(session.course.name)
                        .font(.subheadline.weight(.semibold))
                        .lineLimit(1)
                    if status == .ongoing {
                        Pill(text: "进行中", color: Color(hex: 0x16A34A))
                    } else if status == .finished {
                        Pill(text: "已结束", color: .secondary)
                    }
                }
                Text([session.course.room, session.course.teacher].filter { !$0.isEmpty }.joined(separator: " · "))
                    .font(.caption).foregroundStyle(.secondary).lineLimit(1)
                Text(session.sectionText)
                    .font(.caption2).foregroundStyle(.tertiary)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .opacity(status == .finished ? 0.55 : 1)
        .overlay(alignment: .bottom) {
            if !isLast { Divider().padding(.leading, 70) }
        }
    }
}

struct OverviewMetric: View {
    let label: String
    let value: String
    let tint: Color

    var body: some View {
        VStack(spacing: 4) {
            Text(value)
                .font(.system(size: 19, weight: .heavy, design: .rounded))
                .foregroundStyle(tint)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
            Text(label).font(.caption2).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
    }
}

struct PreviewRow: View {
    let icon: String
    let title: String
    let subtitle: String

    var body: some View {
        HStack(spacing: 12) {
            IconBadge(icon: icon, color: Color(hex: 0x7C67D9), size: 38)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.subheadline.weight(.semibold))
                Text(subtitle).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
        }
    }
}
