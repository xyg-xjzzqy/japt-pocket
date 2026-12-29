import SwiftUI

struct CountdownView: View {
    @EnvironmentObject private var app: AppModel
    @State private var showAdd = false

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    summaryCard
                    if app.countdowns.isEmpty {
                        emptyCard
                    } else {
                        ForEach(app.countdowns) { item in
                            CountdownRow(item: item)
                        }
                        Text("长按倒计时卡片可删除")
                            .font(.caption2).foregroundStyle(.tertiary)
                            .frame(maxWidth: .infinity)
                            .padding(.top, 2)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 6)
                .padding(.bottom, 28)
            }
        }
        .navigationTitle("倒计时")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    showAdd = true
                } label: {
                    Image(systemName: "plus.circle.fill").font(.title3).foregroundStyle(app.accentColor)
                }
            }
        }
        .sheet(isPresented: $showAdd) {
            AddCountdownSheet()
                .environmentObject(app)
                .presentationDetents([.medium])
                .presentationDragIndicator(.visible)
        }
    }

    private var summaryCard: some View {
        let upcoming = app.countdowns.filter { ($0.daysLeft() ?? -1) >= 0 }
        return GlassCard(padding: 16, cornerRadius: 24) {
            HStack(spacing: 12) {
                IconBadge(icon: "timer", color: Color(hex: 0xE11D48), size: 44)
                VStack(alignment: .leading, spacing: 3) {
                    Text("考试与 DDL 倒计时").font(.headline)
                    Text(upcoming.isEmpty ? "添加重要的考试、答辩或作业截止日，一眼看清剩余天数" : "还有 \(upcoming.count) 项尚未到来，最近一项 \(upcoming.first?.title ?? "")")
                        .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 0)
            }
        }
    }

    private var emptyCard: some View {
        GlassCard(padding: 22) {
            VStack(spacing: 12) {
                IconBadge(icon: "calendar.badge.plus", color: app.accentColor, size: 62)
                Text("还没有倒计时").font(.headline)
                Text("把期末考试、四六级、证书报名或作业 DDL 加进来\n数据仅保存在本机，卸载应用会一并清除")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .lineSpacing(3)
                Button {
                    showAdd = true
                } label: {
                    Label("添加第一条倒计时", systemImage: "plus")
                }
                .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                .padding(.top, 2)
            }
            .frame(maxWidth: .infinity)
        }
    }
}

struct CountdownRow: View {
    @EnvironmentObject private var app: AppModel
    let item: CountdownItem

    private var days: Int? { item.daysLeft() }

    private var tint: Color {
        guard let d = days else { return .secondary }
        if d < 0 { return .secondary }
        if d == 0 { return Color(hex: 0xE11D48) }
        if d <= 3 { return Color(hex: 0xE11D48) }
        if d <= 7 { return Color(hex: 0xE8710A) }
        return app.accentColor
    }

    var body: some View {
        GlassCard(padding: 14, cornerRadius: 22) {
            HStack(alignment: .center, spacing: 12) {
                RoundedRectangle(cornerRadius: 3).fill(tint.opacity(days ?? -1 < 0 ? 0.35 : 0.9)).frame(width: 5, height: 46)
                VStack(alignment: .leading, spacing: 3) {
                    Text(item.title).font(.system(size: 16, weight: .semibold)).lineLimit(2)
                    Text(Self.dateText(item.date) + (item.note.isEmpty ? "" : " · \(item.note)"))
                        .font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer(minLength: 4)
                trailing
            }
        }
        .contextMenu {
            Button(role: .destructive) {
                app.deleteCountdown(item.id)
            } label: {
                Label("删除倒计时", systemImage: "trash")
            }
        }
    }

    @ViewBuilder private var trailing: some View {
        if let d = days {
            if d < 0 {
                VStack(spacing: 1) {
                    Text("已过").font(.caption2).foregroundStyle(.secondary)
                    Text("\(-d) 天").font(.system(size: 18, weight: .heavy, design: .rounded)).foregroundStyle(.secondary)
                }
            } else if d == 0 {
                VStack(spacing: 1) {
                    Text("就是").font(.caption2).foregroundStyle(tint)
                    Text("今天").font(.system(size: 20, weight: .heavy, design: .rounded)).foregroundStyle(tint)
                }
            } else {
                VStack(alignment: .trailing, spacing: 0) {
                    Text("\(d)").font(.system(size: 28, weight: .heavy, design: .rounded)).foregroundStyle(tint)
                    Text("天后").font(.caption2).foregroundStyle(.secondary)
                }
            }
        }
    }

    static func dateText(_ raw: String) -> String {
        guard let d = CampusTime.parseDay(raw) else { return raw }
        let c = CampusTime.components(d)
        return "\(c.year ?? 0)年\(c.month ?? 0)月\(c.day ?? 0)日"
    }
}

/// 添加倒计时：液态玻璃卡片式表单。
struct AddCountdownSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss

    @State private var title = ""
    @State private var date = Date().addingTimeInterval(7 * 24 * 3600)
    @State private var note = ""
    @FocusState private var titleFocused: Bool

    private var canSave: Bool { !title.trimmed.isEmpty }

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        GlassCard(padding: 4, cornerRadius: 24) {
                            VStack(spacing: 0) {
                                HStack(spacing: 12) {
                                    IconBadge(icon: "textformat", color: app.accentColor, size: 34)
                                    TextField("名称（如：期末考试 / 高数作业 DDL）", text: $title)
                                        .focused($titleFocused)
                                        .font(.subheadline.weight(.semibold))
                                        .submitLabel(.done)
                                }
                                .padding(.horizontal, 14)
                                .padding(.vertical, 12)
                                Divider().opacity(0.5).padding(.leading, 16)
                                HStack(spacing: 12) {
                                    IconBadge(icon: "calendar", color: Color(hex: 0xE11D48), size: 34)
                                    DatePicker("目标日期", selection: $date, displayedComponents: .date)
                                        .environment(\.timeZone, CampusTime.zone)
                                        .environment(\.locale, Locale(identifier: "zh_CN"))
                                        .font(.subheadline.weight(.semibold))
                                }
                                .padding(.horizontal, 14)
                                .padding(.vertical, 8)
                                Divider().opacity(0.5).padding(.leading, 16)
                                HStack(spacing: 12) {
                                    IconBadge(icon: "note.text", color: Color(hex: 0x7C3AED), size: 34)
                                    TextField("备注（选填）", text: $note)
                                        .font(.subheadline.weight(.semibold))
                                }
                                .padding(.horizontal, 14)
                                .padding(.vertical, 12)
                            }
                        }
                        previewCard
                        Text("倒计时仅保存在本机，卸载应用会一并清除。")
                            .font(.caption2).foregroundStyle(.tertiary).padding(.horizontal, 4)
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 8)
                    .padding(.bottom, 24)
                }
            }
            .navigationTitle("添加倒计时")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar(.visible, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("保存") {
                        app.addCountdown(title: title, date: CampusTime.dayString(date), note: note)
                        dismiss()
                    }
                    .fontWeight(.bold)
                    .disabled(!canSave)
                }
            }
        }
    }

    private var previewCard: some View {
        let day = CampusTime.parseDay(CampusTime.dayString(date))
        let left = day.map { CampusTime.daysBetween($0, Date()) } ?? 0
        return GlassCard(padding: 16, cornerRadius: 22) {
            HStack(spacing: 12) {
                IconBadge(icon: left >= 0 ? "hourglass" : "checkmark.circle.fill", color: left >= 0 ? app.accentColor : .secondary, size: 42)
                VStack(alignment: .leading, spacing: 2) {
                    Text(left > 0 ? "距离目标日还有 \(left) 天" : (left == 0 ? "目标日就是今天" : "目标日已经过去 \(-left) 天"))
                        .font(.subheadline.weight(.semibold))
                    Text(CampusTime.dayString(date)).font(.caption).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
            }
        }
    }
}
