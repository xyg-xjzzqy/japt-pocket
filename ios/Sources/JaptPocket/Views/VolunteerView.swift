import SwiftUI

/// 团委志愿服务（活动浏览与动态表单报名 / 服务时长总览 / 我的已通过活动）。
struct VolunteerView: View {
    @EnvironmentObject private var app: AppModel
    @State private var tab = 0 // 0 活动, 1 时长, 2 我的
    @State private var keyword = ""
    @State private var onlyAvailable = false
    @State private var activities: [VolunteerActivity] = []
    @State private var myActivities: [VolunteerActivity] = []
    @State private var reportCard = VolunteerReportCard()
    @State private var loading = false
    @State private var error: String?
    @State private var selectedActivity: VolunteerActivity?

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            if !app.session.casConnected {
                GlassCard(padding: 24, cornerRadius: 28) {
                    VStack(spacing: 12) {
                        IconBadge(icon: "heart.fill", color: .secondary, size: 54)
                        Text("请先登录校园账号").font(.headline)
                        Text("志愿活动报名与服务时长查询需要统一身份认证会话。").font(.caption).foregroundStyle(.secondary)
                        Button("去登录") { app.showLogin = true }
                            .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                            .frame(maxWidth: 160)
                    }
                    .frame(maxWidth: .infinity)
                }
                .padding(24)
            } else {
                VStack(spacing: 10) {
                    LiquidSegmentedControl(
                        options: [(value: 0, label: "志愿活动"), (value: 1, label: "服务时长"), (value: 2, label: "我的活动")],
                        selection: $tab
                    )
                    .padding(.horizontal, 16)
                    .padding(.top, 6)

                    ScrollView {
                        VStack(alignment: .leading, spacing: 12) {
                            if let err = error {
                                Text(err).font(.caption).foregroundStyle(Color(hex: 0xD93025)).padding(12)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(Color(hex: 0xD93025).opacity(0.09)))
                            }
                            switch tab {
                            case 0: activitiesTab
                            case 1: durationTab
                            default: myTab
                            }
                        }
                        .padding(.horizontal, 16)
                        .padding(.bottom, 28)
                    }
                    .refreshable { await loadCurrent() }
                }
            }
        }
        .navigationTitle("志愿服务")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .task(id: "\(app.session.casAccount)|\(app.session.casTgtIssuedAt)") {
            guard app.session.casConnected else { return }
            await loadCurrent()
        }
        .onChange(of: tab) { _, _ in Task { await loadCurrent() } }
        .onChange(of: onlyAvailable) { _, _ in Task { await loadActivities() } }
        .sheet(item: $selectedActivity) { act in
            VolunteerDetailSheet(activity: act)
                .environmentObject(app)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
    }

    private var activitiesTab: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass").foregroundStyle(app.accentColor)
                TextField("搜索志愿活动…", text: $keyword)
                    .submitLabel(.search)
                    .onSubmit { Task { await loadActivities() } }
                Button { onlyAvailable.toggle() } label: {
                    Text("仅看可报名")
                        .font(.caption2.weight(.bold))
                        .foregroundStyle(onlyAvailable ? Color.white : Color.secondary)
                        .padding(.horizontal, 9).padding(.vertical, 5)
                        .background(Capsule().fill(onlyAvailable ? Color(hex: 0x16A34A) : Color.primary.opacity(0.07)))
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 12).padding(.vertical, 9)
            .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 16, style: .continuous), clear: true) }

            if loading && activities.isEmpty {
                ProgressView("正在加载志愿活动…").frame(maxWidth: .infinity).padding(.vertical, 44)
            } else if activities.isEmpty {
                GlassCard(padding: 20, cornerRadius: 22) {
                    Text("暂无匹配的志愿活动").font(.subheadline).foregroundStyle(.secondary).frame(maxWidth: .infinity)
                }
            } else {
                ForEach(activities) { act in activityRow(act) }
            }
        }
    }

    private var durationTab: some View {
        VStack(alignment: .leading, spacing: 12) {
            if loading && reportCard.terms.isEmpty && reportCard.records.isEmpty {
                ProgressView("正在统计志愿时长…").frame(maxWidth: .infinity).padding(.vertical, 44)
            } else {
                GlassCard(padding: 18, cornerRadius: 24) {
                    VStack(alignment: .leading, spacing: 12) {
                        HStack {
                            Pill(text: reportCard.standardLevel.isEmpty ? "志愿服务总览" : reportCard.standardLevel, icon: "heart.fill", color: Color(hex: 0xE11D48))
                            Spacer()
                            if !reportCard.creditEarned.isEmpty {
                                Text("已获学分 \(reportCard.creditEarned)").font(.caption.weight(.bold)).foregroundStyle(app.accentColor)
                            }
                        }
                        HStack(spacing: 0) {
                            OverviewMetric(label: "服务总时长", value: "\(reportCard.serviceTotalHours) h", tint: app.accentColor)
                            Divider().frame(height: 32)
                            OverviewMetric(label: "奖励时长", value: "\(reportCard.awardTotalHours) h", tint: Color(hex: 0x059669))
                        }
                    }
                }
                if !reportCard.terms.isEmpty {
                    SectionHeader(title: "学期达标情况")
                    ForEach(reportCard.terms) { t in
                        GlassCard(padding: 14, cornerRadius: 20) {
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(t.termName).font(.subheadline.weight(.bold))
                                    Text("已获 \(t.earnedHours)h / 达标线 \(t.requiredHours)h").font(.caption).foregroundStyle(.secondary)
                                }
                                Spacer()
                                Pill(text: t.status, color: t.status.contains("达标") && !t.status.contains("未") ? Color(hex: 0x16A34A) : Color(hex: 0xE8710A))
                            }
                        }
                    }
                }
                if !reportCard.records.isEmpty {
                    SectionHeader(title: "认证时长记录", trailing: "\(reportCard.records.count) 条")
                    ForEach(reportCard.records) { rec in
                        GlassCard(padding: 14, cornerRadius: 20) {
                            HStack {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(rec.title).font(.subheadline.weight(.semibold)).lineLimit(2)
                                    Text([rec.serviceWindow, rec.source].filter { !$0.isEmpty }.joined(separator: " · "))
                                        .font(.caption2).foregroundStyle(.secondary)
                                }
                                Spacer(minLength: 6)
                                Pill(text: "+\(rec.hours)h", color: Color(hex: 0x16A34A))
                            }
                        }
                    }
                }
            }
        }
    }

    private var myTab: some View {
        VStack(alignment: .leading, spacing: 12) {
            if loading && myActivities.isEmpty {
                ProgressView("正在加载我的活动…").frame(maxWidth: .infinity).padding(.vertical, 44)
            } else if myActivities.isEmpty {
                GlassCard(padding: 20, cornerRadius: 22) {
                    Text("暂无已通过的志愿活动").font(.subheadline).foregroundStyle(.secondary).frame(maxWidth: .infinity)
                }
            } else {
                ForEach(myActivities) { act in activityRow(act) }
            }
        }
    }

    private func activityRow(_ act: VolunteerActivity) -> some View {
        Button { selectedActivity = act } label: {
            GlassCard(padding: 14, cornerRadius: 22) {
                VStack(alignment: .leading, spacing: 6) {
                    HStack(alignment: .top) {
                        Text(act.title).font(.subheadline.weight(.bold)).foregroundStyle(.primary).multilineTextAlignment(.leading).lineLimit(2)
                        Spacer(minLength: 6)
                        if !act.status.isEmpty {
                            Pill(text: act.status, color: act.status.contains("报名") ? Color(hex: 0x16A34A) : app.accentColor)
                        }
                    }
                    let meta = [act.level, act.project, act.audience].filter { !$0.isEmpty }.joined(separator: " · ")
                    if !meta.isEmpty { Text(meta).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
                    if !act.location.isEmpty { Label(act.location, systemImage: "mappin.and.ellipse").font(.caption2).foregroundStyle(.secondary) }
                    if !act.serviceWindow.isEmpty { Label(act.serviceWindow, systemImage: "clock").font(.caption2).foregroundStyle(.tertiary) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .buttonStyle(.plain)
    }

    private func loadCurrent() async {
        switch tab {
        case 0: await loadActivities()
        case 1: await loadDuration()
        default: await loadMine()
        }
    }

    private func loadActivities() async {
        loading = true; error = nil; defer { loading = false }
        do { activities = try await VolunteerService.fetchActivities(keyword: keyword, onlyAvailable: onlyAvailable) }
        catch { self.error = AppError.userMessage(error) }
    }

    private func loadDuration() async {
        loading = true; error = nil; defer { loading = false }
        do { reportCard = try await VolunteerService.fetchReportCard() }
        catch { self.error = AppError.userMessage(error) }
    }

    private func loadMine() async {
        loading = true; error = nil; defer { loading = false }
        do { myActivities = try await VolunteerService.fetchMyApproved() }
        catch { self.error = AppError.userMessage(error) }
    }
}

private struct VolunteerDetailSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let activity: VolunteerActivity

    @State private var canRegister = false
    @State private var hasRegistered = false
    @State private var fields: [VolunteerSignupField] = []
    @State private var steps: [VolunteerApplyStep] = []
    @State private var loading = true
    @State private var submitting = false

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        GlassCard(padding: 16, cornerRadius: 24) {
                            VStack(alignment: .leading, spacing: 8) {
                                Text(activity.title).font(.headline)
                                if !activity.registerWindow.isEmpty { Label("报名时段：\(activity.registerWindow)", systemImage: "calendar").font(.caption).foregroundStyle(.secondary) }
                                if !activity.serviceWindow.isEmpty { Label("服务时段：\(activity.serviceWindow)", systemImage: "clock").font(.caption).foregroundStyle(.secondary) }
                                if !activity.location.isEmpty { Label("活动地点：\(activity.location)", systemImage: "mappin.and.ellipse").font(.caption).foregroundStyle(.secondary) }
                                if !activity.content.isEmpty {
                                    Divider().opacity(0.45)
                                    Text(activity.content).font(.footnote).foregroundStyle(.secondary).lineSpacing(4)
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }

                        if loading {
                            ProgressView("正在检查报名状态…").frame(maxWidth: .infinity).padding(.vertical, 30)
                        } else if hasRegistered {
                            GlassCard(padding: 16, cornerRadius: 22) {
                                VStack(alignment: .leading, spacing: 8) {
                                    Pill(text: "已报名", icon: "checkmark.circle.fill", color: Color(hex: 0x16A34A))
                                    ForEach(steps) { s in
                                        HStack {
                                            Text(s.stepName).font(.caption.weight(.semibold))
                                            Spacer()
                                            Text(s.time).font(.caption2).foregroundStyle(.secondary)
                                        }
                                    }
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                        } else if canRegister {
                            SectionHeader(title: "活动报名信息")
                            GlassCard(padding: 16, cornerRadius: 22) {
                                VStack(alignment: .leading, spacing: 10) {
                                    ForEach($fields) { $f in
                                        VStack(alignment: .leading, spacing: 4) {
                                            Text("\(f.label)\(f.required ? " *" : "")").font(.caption.weight(.semibold)).foregroundStyle(.secondary)
                                            TextField("请填写\(f.label)", text: $f.value)
                                                .font(.subheadline)
                                                .padding(.horizontal, 12).padding(.vertical, 9)
                                                .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 12, style: .continuous), clear: true) }
                                        }
                                    }
                                    Button(submitting ? "提交报名中…" : "确认报名") {
                                        Task { await submit() }
                                    }
                                    .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                                    .disabled(submitting)
                                }
                            }
                        } else {
                            GlassCard(padding: 16, cornerRadius: 22) {
                                Text("当前不在报名时间或暂不可报名").font(.caption).foregroundStyle(.secondary).frame(maxWidth: .infinity)
                            }
                        }
                    }
                    .padding(16)
                }
            }
            .navigationTitle("活动详情")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("关闭") { dismiss() } } }
            .task {
                if let st = try? await VolunteerService.checkSignupStatus(hdid: activity.id) {
                    canRegister = st.canRegister
                    hasRegistered = st.hasRegistered
                }
                if hasRegistered {
                    if let rec = try? await VolunteerService.queryApplyRecord(hdid: activity.id) {
                        steps = rec.steps
                    }
                } else if canRegister {
                    fields = (try? await VolunteerService.loadSignupFields(hdid: activity.id)) ?? []
                }
                loading = false
            }
        }
    }

    private func submit() async {
        for f in fields where f.required && f.value.trimmed.isEmpty {
            app.toast("请填写必填项：\(f.label)")
            return
        }
        submitting = true; defer { submitting = false }
        do {
            try await VolunteerService.submitSignup(hdid: activity.id, fields: fields)
            hasRegistered = true
            canRegister = false
            app.toast("志愿活动报名成功")
        } catch { app.toast(AppError.userMessage(error)) }
    }
}
