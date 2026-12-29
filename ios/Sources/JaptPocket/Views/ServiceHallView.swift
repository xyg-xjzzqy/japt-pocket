import SwiftUI
import UIKit

/// 办事大厅（节假日离校登记批次与返校确认 + 一网通办服务目录）。
struct ServiceHallView: View {
    @EnvironmentObject private var app: AppModel
    @State private var tab = 0 // 0 节假日离校, 1 办事目录
    @State private var batches: [HolidayBatch] = []
    @State private var categories: [HallCategory] = []
    @State private var apps: [HallAppItem] = []
    @State private var selectedCat = ""
    @State private var searchText = ""
    @State private var holidayProcessId = ServiceHallService.holidayFallbackProcessId
    @State private var loading = false
    @State private var error: String?

    private var filteredApps: [HallAppItem] {
        apps.filter { item in
            let catOk = selectedCat.isEmpty || item.categoryId == selectedCat
            let q = searchText.trimmed
            let qOk = q.isEmpty || item.name.localizedCaseInsensitiveContains(q) || item.summary.localizedCaseInsensitiveContains(q)
            return catOk && qOk
        }
    }

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            if !app.session.casConnected {
                GlassCard(padding: 24, cornerRadius: 28) {
                    VStack(spacing: 12) {
                        IconBadge(icon: "building.columns.fill", color: .secondary, size: 54)
                        Text("请先登录校园账号").font(.headline)
                        Text("办事大厅与节假日离校登记需要使用统一身份认证会话。").font(.caption).foregroundStyle(.secondary)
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
                        options: [(value: 0, label: "节假日离校"), (value: 1, label: "服务目录")],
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
                            if tab == 0 { holidayTab } else { catalogTab }
                        }
                        .padding(.horizontal, 16)
                        .padding(.bottom, 28)
                    }
                    .refreshable { await loadCurrent() }
                }
            }
        }
        .navigationTitle("办事大厅")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .task(id: "\(app.session.casAccount)|\(app.session.casTgtIssuedAt)") {
            guard app.session.casConnected else { return }
            await loadCurrent()
        }
        .onChange(of: tab) { _, _ in Task { await loadCurrent() } }
    }

    private var holidayTab: some View {
        VStack(alignment: .leading, spacing: 12) {
            if loading && batches.isEmpty {
                ProgressView("正在同步离校登记批次…").frame(maxWidth: .infinity).padding(.vertical, 44)
            } else if batches.isEmpty {
                GlassCard(padding: 20, cornerRadius: 22) {
                    VStack(spacing: 6) {
                        Text("当前没有开放的节假日离校批次").font(.subheadline.weight(.bold))
                        Text("放假前学校发布批次后会显示在这里，也可在下方打开官方移动学工查看。").font(.caption).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    }
                    .frame(maxWidth: .infinity)
                }
            } else {
                SectionHeader(title: "节假日离校批次", trailing: "\(batches.count) 项")
                ForEach(batches) { b in
                    GlassCard(padding: 16, cornerRadius: 22) {
                        VStack(alignment: .leading, spacing: 8) {
                            HStack {
                                Text(b.title).font(.subheadline.weight(.bold))
                                Spacer()
                                Pill(text: b.status.isEmpty ? "待登记" : b.status, color: b.canConfirmBack ? Color(hex: 0xE8710A) : app.accentColor)
                            }
                            if !b.holidayRange.isEmpty {
                                Label("假期：\(b.holidayRange)", systemImage: "calendar").font(.caption).foregroundStyle(.secondary)
                            }
                            if !b.registerRange.isEmpty {
                                Label("登记：\(b.registerRange)", systemImage: "clock").font(.caption).foregroundStyle(.secondary)
                            }
                            HStack(spacing: 10) {
                                if b.canConfirmBack {
                                    Button("一键确认返校") {
                                        Task {
                                            do {
                                                try await ServiceHallService.confirmHolidayReturn(batch: b)
                                                app.toast("已确认返校")
                                                await loadHoliday()
                                            } catch { app.toast(AppError.userMessage(error)) }
                                        }
                                    }
                                    .buttonStyle(PrimaryButtonStyle(color: Color(hex: 0x16A34A)))
                                } else if b.canApply {
                                    Button("前往填写离校登记") {
                                        let urlStr = "\(SchoolConfig.portalBase)/restfulBpm/formRender/run?processId=\(holidayProcessId)"
                                        if let u = URL(string: urlStr) { UIApplication.shared.open(u) }
                                    }
                                    .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private var catalogTab: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass").foregroundStyle(app.accentColor)
                TextField("搜索校内一网通办服务…", text: $searchText).font(.subheadline)
            }
            .padding(.horizontal, 12).padding(.vertical, 10)
            .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 16, style: .continuous), clear: true) }

            if !categories.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        catPill("", "全部")
                        ForEach(categories) { c in catPill(c.id, c.name) }
                    }
                }
            }
            if loading && apps.isEmpty {
                ProgressView("正在加载办事目录…").frame(maxWidth: .infinity).padding(.vertical, 44)
            } else {
                ForEach(filteredApps) { item in
                    Button {
                        if let u = URL(string: item.url), !item.url.isEmpty {
                            UIApplication.shared.open(u)
                        } else if !item.processId.isEmpty, let u = URL(string: "\(SchoolConfig.portalBase)/restfulBpm/formRender/run?processId=\(item.processId)") {
                            UIApplication.shared.open(u)
                        } else {
                            app.toast("该服务暂未提供移动端入口")
                        }
                    } label: {
                        GlassCard(padding: 14, cornerRadius: 20) {
                            HStack(spacing: 12) {
                                IconBadge(icon: "doc.badge.gearshape.fill", color: app.accentColor, size: 38)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(item.name).font(.subheadline.weight(.semibold)).foregroundStyle(.primary).lineLimit(1)
                                    if !item.summary.isEmpty {
                                        Text(item.summary).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                                    }
                                }
                                Spacer()
                                Image(systemName: "arrow.up.right").font(.caption).foregroundStyle(.tertiary)
                            }
                        }
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private func catPill(_ id: String, _ name: String) -> some View {
        let on = selectedCat == id
        return Button { selectedCat = id } label: {
            Text(name)
                .font(.caption.weight(on ? .bold : .medium))
                .foregroundStyle(on ? Color.white : Color.secondary)
                .padding(.horizontal, 12).padding(.vertical, 6)
                .background(Capsule().fill(on ? app.accentColor : Color.primary.opacity(0.06)))
        }
        .buttonStyle(.plain)
    }

    private func loadCurrent() async {
        if tab == 0 { await loadHoliday() } else { await loadCatalog() }
    }

    private func loadHoliday() async {
        loading = true; error = nil; defer { loading = false }
        holidayProcessId = await ServiceHallService.fetchHolidayProcessId()
        do {
            batches = try await ServiceHallService.fetchHolidayBatches()
        } catch { self.error = AppError.userMessage(error) }
    }

    private func loadCatalog() async {
        loading = true; error = nil; defer { loading = false }
        do {
            async let cats = ServiceHallService.fetchCategories()
            async let list = ServiceHallService.fetchApps()
            categories = (try? await cats) ?? []
            apps = try await list
        } catch { self.error = AppError.userMessage(error) }
    }
}
