import SwiftUI
import UIKit

/// 设置页：全面液态玻璃卡片式布局（替代系统 Form 灰底列表）。
struct SettingsView: View {
    @EnvironmentObject private var app: AppModel
    @State private var showClearConfirm = false

    // MARK: - Bindings

    private var manualStart: Bool { !app.prefs.semesterStartOverride.isEmpty }

    private var darkModeBinding: Binding<String> {
        Binding(get: { app.prefs.darkMode }, set: { v in app.updatePrefs { $0.darkMode = v } })
    }

    private var visualStyleBinding: Binding<String> {
        Binding(get: { app.prefs.visualStyle }, set: { v in app.updatePrefs { $0.visualStyle = v } })
    }

    private var presetBinding: Binding<String> {
        Binding(get: { app.prefs.timetablePreset }, set: { v in app.updatePrefs { $0.timetablePreset = v } })
    }

    private var showWeekendBinding: Binding<Bool> {
        Binding(get: { app.prefs.showWeekend }, set: { v in app.updatePrefs { $0.showWeekend = v } })
    }

    private var autoSyncBinding: Binding<Bool> {
        Binding(get: { app.prefs.autoSync }, set: { v in app.updatePrefs { $0.autoSync = v } })
    }

    private var reminderBinding: Binding<Bool> {
        Binding(get: { app.prefs.classReminderEnabled }, set: { on in
            Task { await app.setClassReminder(enabled: on) }
        })
    }

    private var manualStartBinding: Binding<Bool> {
        Binding(get: { manualStart }, set: { on in
            app.updatePrefs {
                $0.semesterStartOverride = on ? CampusTime.dayString(app.activeSemester.start ?? Date()) : ""
            }
        })
    }

    private var startDateBinding: Binding<Date> {
        Binding(
            get: {
                if let d = CampusTime.parseDay(app.prefs.semesterStartOverride) { return d }
                return app.activeSemester.start ?? Date()
            },
            set: { newDate in
                app.updatePrefs { $0.semesterStartOverride = CampusTime.dayString(newDate) }
            }
        )
    }

    // MARK: - Body

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    appearanceSection
                    timetableSection
                    syncSection
                    aboutSection
                }
                .padding(.horizontal, 16)
                .padding(.top, 6)
                .padding(.bottom, 28)
            }
        }
        .navigationTitle("设置")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .confirmationDialog("清除离线缓存？", isPresented: $showClearConfirm, titleVisibility: .visible) {
            Button("清除课表、成绩与档案缓存", role: .destructive) { app.clearOfflineCache() }
            Button("取消", role: .cancel) {}
        } message: {
            Text("不会退出登录，也不会删除倒计时；下次刷新会重新从教务同步。")
        }
    }

    // MARK: - 外观

    private var appearanceSection: some View {
        sectionCard("外观") {
            segmentRow(icon: "circle.lefthalf.filled", tint: Color(hex: 0x546E7A), title: "深色模式",
                       options: [(value: "system", label: "跟随系统"), (value: "light", label: "浅色"), (value: "dark", label: "深色")],
                       selection: darkModeBinding)
            rowDivider()
            segmentRow(icon: "drop.fill", tint: app.accentColor, title: "界面风格",
                       options: [(value: "glass", label: "液态玻璃"), (value: "miuix", label: "简约 Miuix")],
                       selection: visualStyleBinding)
            rowDivider()
            accentPicker
        }
    }

    private var accentPicker: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 12) {
                IconBadge(icon: "paintpalette.fill", color: Color(hex: 0xE8710A), size: 34)
                Text("强调色").font(.subheadline.weight(.semibold))
                Spacer()
                Text("点击立即全局生效").font(.caption2).foregroundStyle(.tertiary)
            }
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 4), spacing: 12) {
                ForEach(AppPrefs.accentChoices, id: \.key) { c in
                    let selected = app.prefs.accent == c.key
                    Button {
                        UIImpactFeedbackGenerator(style: .light).impactOccurred()
                        withAnimation(.snappy(duration: 0.25)) {
                            app.updatePrefs { $0.accent = c.key }
                        }
                    } label: {
                        VStack(spacing: 5) {
                            ZStack {
                                Circle()
                                    .fill(
                                        LinearGradient(
                                            colors: [Color(hex: c.hex), Color(hex: c.hex).opacity(0.72)],
                                            startPoint: .topLeading, endPoint: .bottomTrailing
                                        )
                                    )
                                    .frame(width: 34, height: 34)
                                    .overlay(Circle().strokeBorder(Color.white.opacity(0.40), lineWidth: 0.8))
                                    .shadow(color: Color(hex: c.hex).opacity(0.35), radius: 5, x: 0, y: 2)
                                if selected {
                                    Image(systemName: "checkmark").font(.system(size: 13, weight: .heavy)).foregroundStyle(.white)
                                }
                            }
                            .overlay(
                                Circle()
                                    .strokeBorder(selected ? Color.primary.opacity(0.65) : Color.clear, lineWidth: 2)
                                    .padding(-3)
                            )
                            Text(c.name)
                                .font(.caption2)
                                .foregroundStyle(selected ? .primary : .secondary)
                                .lineLimit(1)
                                .minimumScaleFactor(0.8)
                        }
                        .frame(maxWidth: .infinity)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(c.name)
                    .accessibilityAddTraits(selected ? [.isSelected, .isButton] : .isButton)
                }
            }
            .padding(.top, 2)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
    }

    // MARK: - 课表与作息

    private var timetableSection: some View {
        sectionCard("课表与作息") {
            toggleRow(icon: "calendar.circle.fill", tint: Color(hex: 0x2563EB), title: "手动指定开学日期",
                      subtitle: "关闭时优先跟随教务官方校历", isOn: manualStartBinding)
            if manualStart {
                rowDivider()
                HStack(spacing: 12) {
                    IconBadge(icon: "calendar", color: Color(hex: 0x2563EB), size: 34)
                    Text("开学日期").font(.subheadline.weight(.semibold))
                    Spacer(minLength: 6)
                    DatePicker("", selection: startDateBinding, displayedComponents: .date)
                        .labelsHidden()
                        .environment(\.timeZone, CampusTime.zone)
                        .environment(\.locale, Locale(identifier: "zh_CN"))
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
            }
            rowDivider()
            stepperRow
            rowDivider()
            segmentRow(icon: "clock.badge.fill", tint: Color(hex: 0x7C3AED), title: "作息时间模板",
                       options: [(value: "winter", label: "秋冬季"), (value: "summer", label: "夏季")],
                       selection: presetBinding)
            rowDivider()
            toggleRow(icon: "calendar.badge.exclamationmark", tint: Color(hex: 0x0891B2), title: "课表显示周末",
                      subtitle: "关闭后周视图只显示周一至周五", isOn: showWeekendBinding)
            footnote("未手动指定时，优先采用教务官方校历（Y210501）返回的开学日期与总周数。")
        }
    }

    private var stepperRow: some View {
        HStack(spacing: 12) {
            IconBadge(icon: "calendar.badge.clock", color: Color(hex: 0x7C3AED), size: 34)
            Text("学期总周数").font(.subheadline.weight(.semibold))
            Spacer(minLength: 6)
            GlassStepButton(systemName: "minus", enabled: app.prefs.totalWeeks > 1) {
                app.updatePrefs { $0.totalWeeks -= 1 }
                UISelectionFeedbackGenerator().selectionChanged()
            }
            Text("\(app.prefs.totalWeeks) 周")
                .font(.system(size: 15, weight: .bold, design: .rounded))
                .monospacedDigit()
                .frame(minWidth: 48)
                .multilineTextAlignment(.center)
            GlassStepButton(systemName: "plus", enabled: app.prefs.totalWeeks < 30) {
                app.updatePrefs { $0.totalWeeks += 1 }
                UISelectionFeedbackGenerator().selectionChanged()
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
    }

    // MARK: - 同步与数据

    private var syncSection: some View {
        sectionCard("同步与数据") {
            toggleRow(icon: "arrow.triangle.2.circlepath", tint: app.accentColor, title: "启动后自动同步",
                      subtitle: "打开 App 时自动刷新课表与成绩", isOn: autoSyncBinding)
            rowDivider()
            toggleRow(icon: "bell.badge.fill", tint: Color(hex: 0xE11D48), title: "上课提醒",
                      subtitle: "课前 15 分钟 · 系统本地通知 · 随课表自动重排", isOn: reminderBinding)
            footnote("上课提醒会为未来 7 天的课程排定系统通知，需允许通知并已同步课表；每次同步课表后自动重排。")
            rowDivider()
            Button {
                Task { await app.refreshAll() }
            } label: {
                HStack(spacing: 8) {
                    if app.isSyncing {
                        ProgressView().tint(.white)
                    } else {
                        Image(systemName: "arrow.clockwise")
                    }
                    Text(app.isSyncing ? (app.syncingStage.isEmpty ? "正在同步…" : app.syncingStage) : "立即同步课表与成绩")
                        .lineLimit(1)
                }
            }
            .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
            .disabled(app.isSyncing || !app.session.zfConnected)
            .opacity(app.session.zfConnected ? 1 : 0.55)
            .padding(.horizontal, 12)
            .padding(.top, 4)
            .padding(.bottom, 6)
            Button {
                showClearConfirm = true
            } label: {
                HStack(spacing: 12) {
                    IconBadge(icon: "trash.fill", color: Color(hex: 0xD93025), size: 34)
                    Text("清除离线缓存").font(.subheadline.weight(.semibold)).foregroundStyle(Color(hex: 0xD93025))
                    Spacer()
                    Image(systemName: "chevron.right").font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 11)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            if let text = cacheStatusText {
                footnote(text)
            }
        }
    }

    private var cacheStatusText: String? {
        if let d = app.scheduleUpdatedAt, let g = app.gradesUpdatedAtDate {
            return "课表更新于 \(Self.timeText(d)) · 成绩更新于 \(Self.timeText(g))"
        }
        if app.scheduleStore != nil { return "本地已有课表缓存 · 尚未同步成绩" }
        return "本地暂无离线缓存"
    }

    // MARK: - 关于

    private var aboutSection: some View {
        sectionCard("关于") {
            HStack(spacing: 12) {
                IconBadge(icon: "info.circle.fill", color: app.accentColor, size: 34)
                Text("版本").font(.subheadline.weight(.semibold))
                Spacer()
                Text("v\(SchoolConfig.appVersionName) (\(SchoolConfig.appVersionCode))").font(.subheadline).foregroundStyle(.secondary)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 11)
            rowDivider()
            NavigationLink(value: AppRoute.about) {
                HStack(spacing: 12) {
                    IconBadge(icon: "graduationcap.fill", color: Color(hex: 0x7C3AED), size: 34)
                    Text("关于吉通").font(.subheadline.weight(.semibold)).foregroundStyle(.primary)
                    Spacer()
                    Image(systemName: "chevron.right").font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 11)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            rowDivider()
            HStack(spacing: 12) {
                IconBadge(icon: "lock.shield.fill", color: Color(hex: 0x16A34A), size: 34)
                Text("登录状态").font(.subheadline.weight(.semibold))
                Spacer()
                Text(loginStatusText).font(.footnote).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.8)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 11)
        }
    }

    private var loginStatusText: String {
        if app.isLoggedIn { return "已连接统一认证与教务" }
        if app.session.casConnected { return "仅统一认证已连接" }
        return "未登录"
    }

    // MARK: - 通用行组件

    private func sectionCard<Content: View>(_ title: String, @ViewBuilder content: @escaping () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: title).padding(.horizontal, 4)
            GlassCard(padding: 4, cornerRadius: 24) {
                VStack(spacing: 0) { content() }
            }
        }
    }

    private func rowDivider() -> some View {
        Divider().opacity(0.5).padding(.leading, 16)
    }

    private func footnote(_ text: String) -> some View {
        Text(text)
            .font(.caption2)
            .foregroundStyle(.secondary)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.horizontal, 14)
            .padding(.top, 2)
            .padding(.bottom, 12)
    }

    private func toggleRow(icon: String, tint: Color, title: String, subtitle: String? = nil, isOn: Binding<Bool>) -> some View {
        HStack(spacing: 12) {
            IconBadge(icon: icon, color: tint, size: 34)
            VStack(alignment: .leading, spacing: 1) {
                Text(title).font(.subheadline.weight(.semibold))
                if let subtitle {
                    Text(subtitle).font(.caption2).foregroundStyle(.secondary).lineLimit(2)
                }
            }
            Spacer(minLength: 6)
            Toggle("", isOn: isOn).labelsHidden().tint(app.accentColor)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 11)
    }

    private func segmentRow(icon: String, tint: Color, title: String, options: [(value: String, label: String)], selection: Binding<String>) -> some View {
        VStack(alignment: .leading, spacing: 9) {
            HStack(spacing: 12) {
                IconBadge(icon: icon, color: tint, size: 34)
                Text(title).font(.subheadline.weight(.semibold))
                Spacer()
            }
            LiquidSegmentedControl(options: options, selection: selection)
                .padding(.horizontal, 2)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
    }

    private static func timeText(_ date: Date) -> String {
        let c = CampusTime.components(date)
        return String(format: "%02d-%02d %02d:%02d", c.month ?? 0, c.day ?? 0, c.hour ?? 0, c.minute ?? 0)
    }
}
