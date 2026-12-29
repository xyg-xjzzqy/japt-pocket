import SwiftUI
import UIKit

/// 学生请假与审批进度查询（我的申请 / 待我办理 / 已办结 + 审批时间线 + 一键跳转官方请假表单）。
struct LeaveView: View {
    @EnvironmentObject private var app: AppModel
    @State private var tab: PortalAffairService.Tab = .apply
    @State private var items: [AffairItem] = []
    @State private var loading = false
    @State private var error: String?
    @State private var selectedItem: AffairItem?

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            if !app.session.casConnected {
                GlassCard(padding: 24, cornerRadius: 28) {
                    VStack(spacing: 12) {
                        IconBadge(icon: "square.and.pencil", color: .secondary, size: 54)
                        Text("请先登录校园账号").font(.headline)
                        Text("请假记录与审批流程需使用统一身份认证访问智慧门户。").font(.caption).foregroundStyle(.secondary)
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
                        options: PortalAffairService.Tab.allCases.map { (value: $0, label: $0.rawValue) },
                        selection: $tab
                    )
                    .padding(.horizontal, 16)
                    .padding(.top, 6)

                    ScrollView {
                        VStack(alignment: .leading, spacing: 12) {
                            applyEntryCard
                            if let err = error {
                                Text(err).font(.caption).foregroundStyle(Color(hex: 0xD93025)).padding(12)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(Color(hex: 0xD93025).opacity(0.09)))
                            }
                            if loading && items.isEmpty {
                                ProgressView("正在加载审批进度…").frame(maxWidth: .infinity).padding(.vertical, 44)
                            } else if items.isEmpty {
                                GlassCard(padding: 20, cornerRadius: 22) {
                                    Text("暂无「\(tab.rawValue)」记录").font(.subheadline).foregroundStyle(.secondary).frame(maxWidth: .infinity)
                                }
                            } else {
                                SectionHeader(title: tab.rawValue, trailing: "\(items.count) 条")
                                ForEach(items) { item in
                                    Button { selectedItem = item } label: {
                                        GlassCard(padding: 14, cornerRadius: 22) {
                                            VStack(alignment: .leading, spacing: 6) {
                                                HStack {
                                                    Text(item.title).font(.subheadline.weight(.bold)).foregroundStyle(.primary).lineLimit(2)
                                                    Spacer()
                                                    Pill(text: item.status, color: statusColor(item.status))
                                                }
                                                let meta = [item.currentNode, item.time].filter { !$0.isEmpty }.joined(separator: " · ")
                                                if !meta.isEmpty {
                                                    Text(meta).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                                                }
                                            }
                                            .frame(maxWidth: .infinity, alignment: .leading)
                                        }
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }
                        .padding(.horizontal, 16)
                        .padding(.bottom, 28)
                    }
                    .refreshable { await loadItems() }
                }
            }
        }
        .navigationTitle("学生请假")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .task(id: "\(app.session.casAccount)|\(app.session.casTgtIssuedAt)|\(tab.rawValue)") {
            guard app.session.casConnected else { return }
            await loadItems()
        }
        .sheet(item: $selectedItem) { item in
            AffairFlowSheet(item: item)
                .environmentObject(app)
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
    }

    private var applyEntryCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            HStack(spacing: 12) {
                IconBadge(icon: "square.and.pencil", color: app.accentColor, size: 44)
                VStack(alignment: .leading, spacing: 2) {
                    Text("发起学生请假").font(.subheadline.weight(.bold))
                    Text("直达学校 BPM 请假流程表单，提交后可在下方实时追踪辅导员审批节点")
                        .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 4)
                Button("去申请") {
                    if let u = URL(string: "\(SchoolConfig.portalBase)/restfulBpm/formRender/run?processId=\(ServiceHallService.leaveDefaultProcessId)") {
                        UIApplication.shared.open(u)
                    }
                }
                .font(.caption.weight(.bold))
                .foregroundStyle(.white)
                .padding(.horizontal, 13).padding(.vertical, 8)
                .background(Capsule().fill(app.accentColor))
                .buttonStyle(.plain)
            }
        }
    }

    private func statusColor(_ status: String) -> Color {
        switch status {
        case "已办结": return Color(hex: 0x16A34A)
        case "已退回", "已撤回": return Color(hex: 0xD93025)
        case "待办理": return Color(hex: 0xE8710A)
        default: return app.accentColor
        }
    }

    private func loadItems() async {
        loading = true; error = nil; defer { loading = false }
        do {
            items = try await PortalAffairService.fetchItems(tab: tab)
        } catch { self.error = AppError.userMessage(error) }
    }
}

private struct AffairFlowSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let item: AffairItem
    @State private var steps: [AffairFlowStep] = []
    @State private var loading = true

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        GlassCard(padding: 16, cornerRadius: 22) {
                            VStack(alignment: .leading, spacing: 6) {
                                Text(item.title).font(.headline)
                                Text("状态：\(item.status)\(item.time.isEmpty ? "" : " · " + item.time)")
                                    .font(.caption).foregroundStyle(.secondary)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        SectionHeader(title: "审批流转记录")
                        if loading {
                            ProgressView().frame(maxWidth: .infinity).padding(.vertical, 30)
                        } else if steps.isEmpty {
                            GlassCard(padding: 16, cornerRadius: 20) {
                                Text("暂无审批节点记录").font(.caption).foregroundStyle(.secondary)
                            }
                        } else {
                            ForEach(steps) { s in
                                GlassCard(padding: 12, cornerRadius: 18) {
                                    VStack(alignment: .leading, spacing: 4) {
                                        HStack {
                                            Text(s.nodeName).font(.subheadline.weight(.bold))
                                            Spacer()
                                            if !s.result.isEmpty { Pill(text: s.result, color: app.accentColor) }
                                        }
                                        let who = [s.operatorName, s.time].filter { !$0.isEmpty }.joined(separator: " · ")
                                        if !who.isEmpty { Text(who).font(.caption).foregroundStyle(.secondary) }
                                        if !s.remark.isEmpty { Text("意见：\(s.remark)").font(.caption).foregroundStyle(.primary) }
                                    }
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                }
                            }
                        }
                    }
                    .padding(16)
                }
            }
            .navigationTitle("审批详情")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("关闭") { dismiss() } } }
            .task {
                steps = (try? await PortalAffairService.fetchFlowHistory(item: item)) ?? []
                loading = false
            }
        }
    }
}
