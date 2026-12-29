import SwiftUI

struct GradesView: View {
    @EnvironmentObject private var app: AppModel
    @State private var selected: SemesterOption = .all
    @State private var detail: Grade?

    private var options: [SemesterOption] { [.all] + app.gradeSemesters }

    private var effectiveSelected: SemesterOption {
        options.contains(selected) ? selected : .all
    }

    private var filtered: [Grade] {
        let opt = effectiveSelected
        if opt.isAll { return app.grades }
        return app.grades.filter { Self.termMatches($0, opt) }
    }

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    if app.grades.isEmpty {
                        emptyState
                    } else {
                        statsCard
                        filterChips
                        if effectiveSelected.isAll {
                            groupedList
                        } else {
                            singleTermList(filtered)
                        }
                        footer
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 6)
                .padding(.bottom, 28)
            }
            .refreshable { await app.refreshAll() }
        }
        .navigationTitle("成绩查询")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .sheet(item: $detail) { g in
            GradeDetailSheet(grade: g)
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
    }

    // MARK: - 统计

    private var statsCard: some View {
        let st = app.gradeStats
        return GlassCard(padding: 18, cornerRadius: 26) {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 8) {
                    Pill(text: "全部学期汇总", icon: "sum", color: app.accentColor)
                    Spacer()
                    if let d = app.gradesUpdatedAtDate {
                        Text("更新于 \(Self.timeText(d))").font(.caption2).foregroundStyle(.secondary)
                    }
                }
                HStack(alignment: .top, spacing: 0) {
                    statBlock(title: "平均绩点", value: st.gpa.map { String(format: "%.2f", $0) } ?? "—", tint: app.accentColor)
                    statBlock(title: "加权均分", value: st.weightedAvg.map { String(format: "%.1f", $0) } ?? "—", tint: Color(hex: 0xEA580C))
                    statBlock(title: "已获学分", value: String(format: "%.1f", st.creditEarned), tint: Color(hex: 0x059669))
                }
                HStack(spacing: 6) {
                    Text("有效课程 \(st.count) 门")
                    if st.creditTotal > 0 { Text("· 总学分 \(String(format: "%.1f", st.creditTotal))") }
                    if st.failedCount > 0 { Text("· 未通过 \(st.failedCount) 门").foregroundStyle(Color(hex: 0xD93025)) }
                    if st.unknownCount > 0 { Text("· 待定 \(st.unknownCount) 门") }
                }
                .font(.caption)
                .foregroundStyle(.secondary)
            }
        }
    }

    private func statBlock(title: String, value: String, tint: Color) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(value)
                .font(.system(size: 26, weight: .heavy, design: .rounded))
                .foregroundStyle(tint)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
            Text(title).font(.caption).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    // MARK: - 学期筛选

    private var filterChips: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(options) { opt in
                    let isOn = opt == effectiveSelected
                    Button {
                        withAnimation(.easeOut(duration: 0.18)) { selected = opt }
                    } label: {
                        Text(opt.isAll ? "全部" : opt.shortLabel)
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(isOn ? .white : .primary)
                            .padding(.horizontal, 14).padding(.vertical, 8)
                            .background(Capsule().fill(isOn ? app.accentColor : Color.primary.opacity(0.07)))
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.vertical, 2)
        }
    }

    // MARK: - 列表

    private var groupedList: some View {
        VStack(alignment: .leading, spacing: 14) {
            ForEach(app.gradeSemesters) { opt in
                let rows = app.grades.filter { Self.termMatches($0, opt) }
                if !rows.isEmpty {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack(alignment: .firstTextBaseline) {
                            Text(opt.label).font(.subheadline.weight(.bold))
                            Text("\(rows.count) 门").font(.caption).foregroundStyle(.secondary)
                            Spacer()
                        }
                        .padding(.horizontal, 4)
                        gradeCard(rows)
                    }
                }
            }
            let others = app.grades.filter { g in
                g.xnm.trimmed.isEmpty || SemesterOption.normalizeXqm(g.xqm) == nil
            }
            if !others.isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    Text("其他记录").font(.subheadline.weight(.bold)).padding(.horizontal, 4)
                    gradeCard(others)
                }
            }
        }
    }

    private func singleTermList(_ rows: [Grade]) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            if rows.isEmpty {
                GlassCard(padding: 16) {
                    Text("该学期暂无成绩记录").font(.subheadline).foregroundStyle(.secondary)
                }
            } else {
                gradeCard(rows)
            }
        }
    }

    private func gradeCard(_ rows: [Grade]) -> some View {
        GlassCard(padding: 4, cornerRadius: 22) {
            VStack(spacing: 0) {
                ForEach(Array(rows.enumerated()), id: \.element.id) { idx, g in
                    Button {
                        detail = g
                    } label: {
                        GradeRow(grade: g)
                    }
                    .buttonStyle(.plain)
                    .overlay(alignment: .bottom) {
                        if idx != rows.count - 1 { Divider().padding(.leading, 16) }
                    }
                }
            }
        }
    }

    private var footer: some View {
        HStack(spacing: 6) {
            Image(systemName: "info.circle")
            Text("统计按课程去重：同一课程多次修读只计一条有效成绩（通过优先，同级取较高分）")
        }
        .font(.caption2)
        .foregroundStyle(.tertiary)
        .padding(.horizontal, 4)
        .padding(.top, 4)
    }

    // MARK: - 空态

    private var emptyState: some View {
        GlassCard(padding: 20) {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 12) {
                    IconBadge(icon: "chart.bar.doc.horizontal", color: app.accentColor, size: 48)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("暂无成绩数据").font(.headline)
                        Text(app.isLoggedIn ? "下拉刷新，或点击下方按钮从教务同步全部学期成绩" : "登录校园账号后即可查看全部学期成绩与绩点统计")
                            .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                    }
                }
                if app.session.zfConnected {
                    Button {
                        Task { await app.refreshAll() }
                    } label: {
                        HStack(spacing: 8) {
                            if app.isSyncing { ProgressView().tint(.white) }
                            Text(app.isSyncing ? "正在同步…" : "立即同步成绩")
                        }
                    }
                    .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                    .disabled(app.isSyncing)
                } else {
                    Button("去登录") { app.showLogin = true }
                        .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                }
                if let e = app.lastSyncError, !e.isEmpty {
                    Text(e).font(.caption).foregroundStyle(Color(hex: 0xD93025)).fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }

    // MARK: - Helpers

    private static func termMatches(_ g: Grade, _ opt: SemesterOption) -> Bool {
        let y = g.xnm.trimmed
        let q = SemesterOption.normalizeXqm(g.xqm) ?? g.xqm.trimmed
        return y == opt.xnm && q == opt.xqm
    }

    private static func timeText(_ date: Date) -> String {
        let c = CampusTime.components(date)
        return String(format: "%02d-%02d %02d:%02d", c.month ?? 0, c.day ?? 0, c.hour ?? 0, c.minute ?? 0)
    }
}

// MARK: - 成绩行

struct GradeRow: View {
    @EnvironmentObject private var app: AppModel
    let grade: Grade

    private var scoreColor: Color {
        switch grade.passed {
        case .some(true): return Color(hex: 0x16A34A)
        case .some(false): return Color(hex: 0xD93025)
        case .none: return .secondary
        }
    }

    var body: some View {
        HStack(alignment: .center, spacing: 12) {
            RoundedRectangle(cornerRadius: 2.5)
                .fill(scoreColor.opacity(0.85))
                .frame(width: 5, height: 40)

            VStack(alignment: .leading, spacing: 3) {
                Text(grade.name)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.primary)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                HStack(spacing: 6) {
                    if !grade.teacher.isEmpty {
                        Text(grade.teacher).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    }
                    if let credit = grade.credit {
                        Text("\(Self.num(credit)) 学分").font(.caption).foregroundStyle(.secondary)
                    }
                    if !grade.attemptLabel.isEmpty {
                        Pill(text: grade.attemptLabel, color: Color(hex: 0xE8710A))
                    }
                    if !grade.courseType.isEmpty {
                        Text(grade.courseType).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                    }
                }
            }
            Spacer(minLength: 6)

            VStack(alignment: .trailing, spacing: 2) {
                Text(grade.scoreLabel)
                    .font(.system(size: grade.score != nil ? 22 : 16, weight: .heavy, design: .rounded))
                    .foregroundStyle(scoreColor)
                    .lineLimit(1)
                    .minimumScaleFactor(0.6)
                if let gp = grade.gradePoint {
                    Text("绩点 \(String(format: "%.1f", gp))").font(.caption2).foregroundStyle(.secondary)
                }
            }
            .frame(minWidth: 52, alignment: .trailing)

            Image(systemName: "chevron.right").font(.caption2.weight(.semibold)).foregroundStyle(.tertiary)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 11)
        .contentShape(Rectangle())
    }

    static func num(_ v: Double) -> String {
        v == v.rounded() ? String(Int(v)) : String(format: "%.1f", v)
    }
}

// MARK: - 成绩详情

struct GradeDetailSheet: View {
    @Environment(\.dismiss) private var dismiss
    let grade: Grade

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    HStack(alignment: .top) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(grade.name).font(.system(size: 22, weight: .heavy, design: .rounded)).fixedSize(horizontal: false, vertical: true)
                            Text(grade.termLabel).font(.footnote).foregroundStyle(.secondary)
                        }
                        Spacer()
                        Button { dismiss() } label: {
                            Image(systemName: "xmark.circle.fill").font(.title3).foregroundStyle(.secondary)
                        }
                        .buttonStyle(.plain)
                    }

                    GlassCard(padding: 16) {
                        VStack(spacing: 12) {
                            DetailRow(label: "成绩", value: grade.scoreLabel)
                            if let gp = grade.gradePoint {
                                Divider().opacity(0.5)
                                DetailRow(label: "绩点", value: String(format: "%.2f", gp))
                            }
                            if let c = grade.credit {
                                Divider().opacity(0.5)
                                DetailRow(label: "学分", value: GradeRow.num(c))
                            }
                            if !grade.code.isEmpty {
                                Divider().opacity(0.5)
                                DetailRow(label: "课程号", value: grade.code)
                            }
                            if !grade.teacher.isEmpty {
                                Divider().opacity(0.5)
                                DetailRow(label: "任课教师", value: grade.teacher)
                            }
                            if !grade.examType.isEmpty {
                                Divider().opacity(0.5)
                                DetailRow(label: "考试性质", value: grade.examType + (grade.attemptLabel.isEmpty ? "" : "（\(grade.attemptLabel)）"))
                            }
                            if !grade.courseType.isEmpty {
                                Divider().opacity(0.5)
                                DetailRow(label: "课程性质", value: grade.courseType)
                            }
                            if !grade.college.isEmpty {
                                Divider().opacity(0.5)
                                DetailRow(label: "开课学院", value: grade.college)
                            }
                            if !grade.note.isEmpty {
                                Divider().opacity(0.5)
                                DetailRow(label: "备注", value: grade.note)
                            }
                            ForEach(grade.extra) { f in
                                Divider().opacity(0.5)
                                DetailRow(label: f.label, value: f.value)
                            }
                        }
                    }
                }
                .padding(18)
            }
        }
    }
}
