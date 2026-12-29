import SwiftUI
import UIKit

/// 消息待办：智慧门户校内消息（列表 / 详情 / 全部已读）+ 统一待办（列表 / 详情 / 单条已读）+ 事务中心计数。
struct MessageCenterView: View {
    @EnvironmentObject private var app: AppModel
    @StateObject private var model = MessageCenterModel()

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            if !app.session.casConnected {
                notLoggedInCard
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        headerCard
                        countsCard
                        if let err = model.globalError { banner(err, isError: true, showRetry: true) }
                        if let info = model.infoMessage { banner(info, isError: false, showRetry: false) }
                        tabBar
                        if model.tab == 0 { messagesSection } else { todosSection }
                        refreshButton
                        footnote
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 6)
                    .padding(.bottom, 28)
                }
                .refreshable { await model.refresh() }
            }
        }
        .navigationTitle("消息待办")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .task(id: "\(app.session.casAccount)|\(app.session.casTgtIssuedAt)") {
            await model.loadIfNeeded(owner: app.session.casAccount)
        }
        .sheet(item: $model.selectedMessage, onDismiss: { model.closeMessage() }) { item in
            MessageDetailSheet(item: item, detailLoading: model.detailLoading, owner: app.session.casAccount)
                .environmentObject(app)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
        .sheet(item: $model.selectedTodo, onDismiss: { model.closeTodo() }) { todo in
            TodoDetailSheet(todo: todo)
                .environmentObject(app)
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
    }

    // MARK: - 未登录

    private var notLoggedInCard: some View {
        GlassCard(padding: 24, cornerRadius: 28) {
            VStack(spacing: 14) {
                IconBadge(icon: "envelope.badge.fill", color: .secondary, size: 56)
                Text("请先登录校园账号").font(.headline)
                Text("消息待办使用统一身份认证（CAS）会话访问智慧门户，请先登录校园账号。")
                    .font(.caption).foregroundStyle(.secondary).multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                Button("去登录") { app.showLogin = true }
                    .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                    .frame(maxWidth: 180)
            }
            .frame(maxWidth: .infinity)
        }
        .padding(.horizontal, 24)
    }

    // MARK: - 顶部

    private var headerCard: some View {
        GlassCard(padding: 18, cornerRadius: 24) {
            HStack(spacing: 14) {
                IconBadge(icon: "envelope.badge.fill", color: Color(hex: 0x0891B2), size: 52)
                VStack(alignment: .leading, spacing: 3) {
                    Text("消息待办").font(.system(size: 19, weight: .heavy, design: .rounded))
                    Text("智慧门户校内消息、统一待办与事务审批计数，使用当前统一身份认证会话。")
                        .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 0)
            }
        }
    }

    private var countsCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                countCell(value: model.snapshot.affairCounts.todo, label: "待我办理", tint: Color(hex: 0xE8710A))
                countCell(value: model.snapshot.affairCounts.apply, label: "我的申请", tint: app.accentColor)
                countCell(value: model.snapshot.affairCounts.done, label: "已办结", tint: Color(hex: 0x16A34A))
            }
            if let e = model.countsError {
                Text("事务计数：\(e)").font(.caption2).foregroundStyle(Color(hex: 0xE8710A)).fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private func countCell(value: Int?, label: String, tint: Color) -> some View {
        GlassCard(padding: 12, cornerRadius: 20) {
            VStack(alignment: .leading, spacing: 3) {
                Text(value.map { String($0) } ?? "—")
                    .font(.system(size: 24, weight: .heavy, design: .rounded))
                    .foregroundStyle(value == nil ? Color.secondary : tint)
                    .monospacedDigit()
                    .lineLimit(1).minimumScaleFactor(0.6)
                Text(label).font(.caption).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private var tabBar: some View {
        HStack(spacing: 8) {
            tabButton(index: 0, title: "校内消息", badge: model.unreadMessageCount, icon: "envelope.fill")
            tabButton(index: 1, title: "统一待办", badge: model.unreadTodoCount > 0 ? model.unreadTodoCount : nil, icon: "checklist")
        }
    }

    private func tabButton(index: Int, title: String, badge: Int?, icon: String) -> some View {
        let active = model.tab == index
        return Button {
            withAnimation(.easeInOut(duration: 0.18)) { model.tab = index }
        } label: {
            HStack(spacing: 6) {
                Image(systemName: icon).font(.footnote.weight(.semibold))
                Text(title).font(.subheadline.weight(.bold))
                if let b = badge, b > 0 {
                    Text(b > 99 ? "99+" : "\(b)")
                        .font(.caption2.weight(.bold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 6).padding(.vertical, 2)
                        .background(Capsule().fill(Color(hex: 0xD93025)))
                }
            }
            .foregroundStyle(active ? Color.white : Color.primary.opacity(0.75))
            .frame(maxWidth: .infinity)
            .padding(.vertical, 11)
            .background(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(active ? AnyShapeStyle(app.accentColor) : AnyShapeStyle(Color.primary.opacity(0.05)))
            )
        }
        .buttonStyle(.plain)
    }

    // MARK: - 消息列表

    private var messagesSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .center, spacing: 8) {
                SectionHeader(title: "校内消息", trailing: model.snapshot.messages.isEmpty ? nil : "共 \(model.snapshot.messages.count) 条 · 未读 \(model.unreadMessageCount)")
                Spacer(minLength: 0)
            }
            if let e = model.messagesError {
                inlineWarning("消息来源暂时不可用：\(e)（显示上一次成功获取的缓存）")
            }
            if model.snapshot.messages.isEmpty {
                emptyCard(icon: "envelope.open.fill", title: "暂无消息", subtitle: model.refreshing ? "正在从智慧门户获取消息…" : "下拉或点「刷新」重新获取；若消息服务暂时不可用，不影响待办与事务审批。")
            } else {
                ForEach(model.snapshot.messages) { item in
                    Button {
                        Task { await model.openMessage(item) }
                    } label: {
                        messageRow(item)
                    }
                    .buttonStyle(.plain)
                }
                Button {
                    Task { await model.markAllRead() }
                } label: {
                    HStack(spacing: 6) {
                        if model.busyAction == "readAll" { ProgressView().controlSize(.small) } else { Image(systemName: "checkmark.circle.fill") }
                        Text(model.busyAction == "readAll" ? "正在标记…" : (model.unreadMessageCount > 0 ? "全部标记为已读" : "全部已读"))
                    }
                    .font(.footnote.weight(.bold))
                    .foregroundStyle(model.unreadMessageCount > 0 ? app.accentColor : Color.secondary)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 11)
                    .background(Capsule().fill((model.unreadMessageCount > 0 ? app.accentColor : Color.secondary).opacity(0.10)))
                }
                .buttonStyle(.plain)
                .disabled(model.unreadMessageCount == 0 || model.busyAction != nil)
            }
        }
    }

    private func messageRow(_ item: PortalMessageItem) -> some View {
        GlassCard(padding: 14, cornerRadius: 22) {
            VStack(alignment: .leading, spacing: 6) {
                HStack(alignment: .top, spacing: 8) {
                    Circle()
                        .fill(item.isRead ? Color.clear : Color(hex: 0xD93025))
                        .frame(width: 8, height: 8)
                        .padding(.top, 5)
                    Text(item.title)
                        .font(.subheadline.weight(item.isRead ? .semibold : .heavy))
                        .foregroundStyle(.primary)
                        .multilineTextAlignment(.leading)
                        .lineLimit(2)
                    Spacer(minLength: 4)
                    if !item.typeName.isEmpty {
                        Pill(text: item.typeName, color: app.accentColor)
                    }
                }
                if !item.content.isEmpty {
                    Text(item.content)
                        .font(.caption).foregroundStyle(.secondary)
                        .lineLimit(2).multilineTextAlignment(.leading)
                }
                HStack(spacing: 8) {
                    if !item.sender.isEmpty {
                        Label(item.sender, systemImage: "person.fill").font(.caption2).foregroundStyle(.tertiary).lineLimit(1)
                    }
                    Spacer(minLength: 4)
                    if !item.timeText.isEmpty {
                        Text(item.timeText).font(.caption2).foregroundStyle(.tertiary).lineLimit(1)
                    }
                    Image(systemName: "chevron.right").font(.system(size: 10, weight: .semibold)).foregroundStyle(.tertiary)
                }
            }
        }
    }

    // MARK: - 待办列表

    private var todosSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "统一待办", trailing: model.snapshot.todos.isEmpty ? nil : "共 \(model.snapshot.todos.count) 条 · 未读 \(model.unreadTodoCount)")
            if let e = model.todosError {
                inlineWarning("待办来源暂时不可用：\(e)（显示上一次成功获取的缓存）")
            }
            if model.snapshot.todos.isEmpty {
                emptyCard(icon: "checklist", title: "暂无待办", subtitle: model.refreshing ? "正在从智慧门户获取待办…" : "没有待你办理的事项。")
            } else {
                ForEach(model.snapshot.todos) { todo in
                    Button {
                        Task { await model.openTodo(todo) }
                    } label: {
                        todoRow(todo)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private func todoRow(_ todo: UnifiedTodoItem) -> some View {
        GlassCard(padding: 14, cornerRadius: 22) {
            VStack(alignment: .leading, spacing: 6) {
                HStack(alignment: .top, spacing: 8) {
                    Circle()
                        .fill(todo.isRead ? Color.clear : Color(hex: 0xD93025))
                        .frame(width: 8, height: 8)
                        .padding(.top, 5)
                    Text(todo.title)
                        .font(.subheadline.weight(todo.isRead ? .semibold : .heavy))
                        .foregroundStyle(.primary)
                        .multilineTextAlignment(.leading)
                        .lineLimit(2)
                    Spacer(minLength: 4)
                    Pill(text: todo.status.isEmpty ? "待办理" : todo.status, color: Color(hex: 0xE8710A))
                }
                HStack(spacing: 6) {
                    if !todo.sourceApp.isEmpty { Pill(text: todo.sourceApp, color: Color(hex: 0x7C3AED)) }
                    if !todo.sender.isEmpty {
                        Label(todo.sender, systemImage: "person.fill").font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                    }
                }
                HStack(spacing: 8) {
                    Spacer(minLength: 0)
                    if !todo.timeText.isEmpty {
                        Text(todo.timeText).font(.caption2).foregroundStyle(.tertiary).lineLimit(1)
                    }
                    Image(systemName: "chevron.right").font(.system(size: 10, weight: .semibold)).foregroundStyle(.tertiary)
                }
            }
        }
    }

    // MARK: - 其它

    private var refreshButton: some View {
        Button {
            Task { await model.refresh() }
        } label: {
            HStack(spacing: 6) {
                if model.refreshing { ProgressView().controlSize(.small) } else { Image(systemName: "arrow.clockwise") }
                Text(model.refreshing ? "正在刷新…" : "刷新消息、待办与计数")
            }
            .font(.footnote.weight(.bold))
            .foregroundStyle(app.accentColor)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 12)
            .background(Capsule().fill(app.accentColor.opacity(0.10)))
        }
        .buttonStyle(.plain)
        .disabled(model.refreshing || model.busyAction != nil)
    }

    private var footnote: some View {
        Text("消息 / 待办 / 事务计数三个来源独立刷新：某个来源失败时沿用上一次成功的缓存并单独提示；会话失效时需重新登录统一身份认证。「全部已读」「待办已读」只有服务端明确受理后才更新本地状态。")
            .font(.caption2).foregroundStyle(.tertiary).fixedSize(horizontal: false, vertical: true)
            .padding(.horizontal, 4)
    }

    private func emptyCard(icon: String, title: String, subtitle: String) -> some View {
        GlassCard(padding: 16, cornerRadius: 22) {
            HStack(spacing: 12) {
                IconBadge(icon: icon, color: .secondary, size: 40)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.subheadline.weight(.semibold))
                    Text(subtitle).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 0)
            }
        }
    }

    private func inlineWarning(_ text: String) -> some View {
        HStack(alignment: .top, spacing: 6) {
            Image(systemName: "exclamationmark.triangle.fill").font(.caption)
            Text(text).font(.caption).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .foregroundStyle(Color(hex: 0xE8710A))
        .padding(.horizontal, 12).padding(.vertical, 8)
        .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color(hex: 0xE8710A).opacity(0.08)))
    }

    private func banner(_ text: String, isError: Bool, showRetry: Bool) -> some View {
        HStack(alignment: .top, spacing: 8) {
            Image(systemName: isError ? "exclamationmark.triangle.fill" : "checkmark.circle.fill")
            Text(text).font(.footnote.weight(.medium)).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 4)
            if showRetry {
                Button("重试") { Task { await model.refresh() } }
                    .font(.footnote.weight(.bold)).buttonStyle(.plain)
            } else {
                Button { model.clearMessages() } label: { Image(systemName: "xmark") }.buttonStyle(.plain)
            }
        }
        .foregroundStyle(isError ? Color(hex: 0xD93025) : Color(hex: 0x16A34A))
        .padding(.horizontal, 14).padding(.vertical, 10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill((isError ? Color(hex: 0xD93025) : Color(hex: 0x16A34A)).opacity(0.09)))
    }
}

// MARK: - 消息详情（本地读取缓存并展示；打开时已触发服务端详情查询）

struct MessageDetailSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let item: PortalMessageItem
    let detailLoading: Bool
    let owner: String

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        GlassCard(padding: 16, cornerRadius: 24) {
                            VStack(alignment: .leading, spacing: 8) {
                                Text(item.title).font(.system(size: 18, weight: .heavy, design: .rounded)).fixedSize(horizontal: false, vertical: true)
                                HStack(spacing: 8) {
                                    if !item.typeName.isEmpty { Pill(text: item.typeName, color: app.accentColor) }
                                    Pill(text: item.isRead ? "已读" : "未读", color: item.isRead ? Color(hex: 0x16A34A) : Color(hex: 0xE8710A))
                                }
                                if !item.sender.isEmpty {
                                    Label(item.sender, systemImage: "person.fill").font(.caption).foregroundStyle(.secondary)
                                }
                                if !item.timeText.isEmpty {
                                    Label(item.timeText, systemImage: "clock").font(.caption).foregroundStyle(.secondary)
                                }
                                if detailLoading {
                                    HStack(spacing: 6) { ProgressView().controlSize(.small); Text("正在获取最新详情…").font(.caption).foregroundStyle(.secondary) }
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        GlassCard(padding: 16, cornerRadius: 24) {
                            VStack(alignment: .leading, spacing: 8) {
                                Text("正文").font(.subheadline.weight(.bold))
                                if item.content.isEmpty {
                                    Text("该消息没有可展示的正文内容，可能需要在门户网页端查看。").font(.caption).foregroundStyle(.secondary)
                                } else {
                                    Text(item.content).font(.subheadline).lineSpacing(5).textSelection(.enabled).fixedSize(horizontal: false, vertical: true)
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        if let url = absoluteURL(item.url) {
                            Link(destination: url) {
                                HStack(spacing: 6) {
                                    Image(systemName: "safari.fill")
                                    Text("在门户网页中查看")
                                }
                                .font(.footnote.weight(.bold)).foregroundStyle(.white).frame(maxWidth: .infinity).padding(.vertical, 12)
                                .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(app.accentColor))
                            }
                        }
                        Text("消息详情以智慧门户返回为准；如果列表缓存与网页不一致，请以网页端为准。")
                            .font(.caption2).foregroundStyle(.tertiary).fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(18)
                }
            }
            .navigationTitle("消息详情")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar(.visible, for: .navigationBar)
            .toolbar { ToolbarItem(placement: .topBarLeading) { Button("关闭") { dismiss() } } }
        }
    }

    private func absoluteURL(_ raw: String) -> URL? {
        let t = raw.trimmed
        guard !t.isEmpty else { return nil }
        if t.lowercased().hasPrefix("http://") || t.lowercased().hasPrefix("https://") { return URL(string: t) }
        if t.hasPrefix("/") { return URL(string: SchoolConfig.portalOrigin + t) }
        return nil
    }
}

// MARK: - 待办详情

struct TodoDetailSheet: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    let todo: UnifiedTodoItem

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        GlassCard(padding: 16, cornerRadius: 24) {
                            VStack(alignment: .leading, spacing: 8) {
                                Text(todo.title).font(.system(size: 18, weight: .heavy, design: .rounded)).fixedSize(horizontal: false, vertical: true)
                                HStack(spacing: 8) {
                                    Pill(text: todo.status.isEmpty ? "待办理" : todo.status, color: Color(hex: 0xE8710A))
                                    Pill(text: todo.isRead ? "已读" : "未读", color: todo.isRead ? Color(hex: 0x16A34A) : Color(hex: 0xD93025))
                                    if !todo.sourceApp.isEmpty { Pill(text: todo.sourceApp, color: Color(hex: 0x7C3AED)) }
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        GlassCard(padding: 16, cornerRadius: 24) {
                            VStack(alignment: .leading, spacing: 10) {
                                infoRow("来源应用", todo.sourceApp)
                                infoRow("发起人", todo.sender)
                                infoRow("状态", todo.status.isEmpty ? "待办理" : todo.status)
                                infoRow("时间", todo.timeText)
                                if !todo.processId.isEmpty { infoRow("流程编号", todo.processId) }
                            }
                        }
                        if let url = todoURL() {
                            Link(destination: url) {
                                HStack(spacing: 6) {
                                    Image(systemName: "safari.fill")
                                    Text("打开待办链接")
                                }
                                .font(.footnote.weight(.bold)).foregroundStyle(.white).frame(maxWidth: .infinity).padding(.vertical, 12)
                                .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(app.accentColor))
                            }
                        } else if !todo.url.isEmpty {
                            GlassCard(padding: 14, cornerRadius: 18) {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text("待办链接（请复制到浏览器打开）").font(.caption).foregroundStyle(.secondary)
                                    Text(todo.url).font(.caption).textSelection(.enabled).fixedSize(horizontal: false, vertical: true)
                                }
                            }
                        }
                        Text("打开未读待办时会调用门户接口将其标记为已读；标记失败不会修改本地未读状态。具体办理请前往对应业务系统。")
                            .font(.caption2).foregroundStyle(.tertiary).fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(18)
                }
            }
            .navigationTitle("待办详情")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar(.visible, for: .navigationBar)
            .toolbar { ToolbarItem(placement: .topBarLeading) { Button("关闭") { dismiss() } } }
        }
    }

    private func infoRow(_ label: String, _ value: String) -> some View {
        HStack(alignment: .top) {
            Text(label).font(.caption).foregroundStyle(.secondary).frame(width: 64, alignment: .leading)
            Text(value.isEmpty ? "—" : value).font(.caption.weight(.medium)).frame(maxWidth: .infinity, alignment: .leading).fixedSize(horizontal: false, vertical: true)
        }
    }

    private func todoURL() -> URL? {
        let t = todo.url.trimmed
        guard !t.isEmpty else { return nil }
        if t.lowercased().hasPrefix("http://") || t.lowercased().hasPrefix("https://") { return URL(string: t) }
        if t.hasPrefix("/") { return URL(string: SchoolConfig.portalOrigin + t) }
        return nil
    }
}
