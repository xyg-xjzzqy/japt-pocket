import SwiftUI

/// 聊天室入口：未开通时展示「学号申请 + 管理员审批」状态机；已取得聊天 token 时直接进入聊天室。
struct ChatGateView: View {
    @EnvironmentObject private var app: AppModel
    @StateObject private var room = ChatRoomModel()

    @State private var access: ChatAccessResponse?
    @State private var loading = false
    @State private var busy: String? = nil   // "apply" / "enter"
    @State private var errorMessage: String?

    var body: some View {
        if let stored = app.chatSession, !stored.token.isEmpty {
            ChatRoomView(model: room, stored: stored)
        } else {
            gateView
        }
    }

    // MARK: - 入口页

    private var gateView: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    hero
                    if !app.session.casConnected {
                        loginPromptCard
                    } else if loading && access == nil {
                        loadingCard
                    } else if let access = access {
                        statusCard(access)
                    } else if let errorMessage = errorMessage {
                        errorCard(errorMessage)
                    } else {
                        loadingCard
                    }
                    rulesCard
                }
                .padding(.horizontal, 16)
                .padding(.top, 6)
                .padding(.bottom, 28)
            }
            .refreshable {
                if app.session.casConnected { await loadStatus() }
            }
        }
        .navigationTitle("聊天室")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .task(id: app.session.casAccount) {
            if app.session.casConnected && app.chatSession == nil {
                await loadStatus()
            }
        }
    }

    private var hero: some View {
        GlassCard(padding: 18, cornerRadius: 24) {
            HStack(spacing: 14) {
                IconBadge(icon: "bubble.left.and.bubble.right.fill", color: app.accentColor, size: 52)
                VStack(alignment: .leading, spacing: 3) {
                    Text("吉职公共聊天室").font(.system(size: 19, weight: .heavy, design: .rounded))
                    Text("轻松交流，友善发言 · 请勿发送账号密码等敏感信息")
                        .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 0)
            }
        }
    }

    private var loginPromptCard: some View {
        GlassCard(padding: 18, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 12) {
                    IconBadge(icon: "person.badge.key.fill", color: Color(hex: 0xE8710A), size: 44)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("请先登录校园账号").font(.headline)
                        Text("聊天室使用统一身份认证确认学号身份，登录后才能申请开通或进入聊天室。")
                            .font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                    }
                }
                Button {
                    app.showLogin = true
                } label: {
                    Text("去登录")
                }
                .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
            }
        }
    }

    private var loadingCard: some View {
        GlassCard(padding: 18, cornerRadius: 24) {
            HStack(spacing: 12) {
                ProgressView()
                Text("正在查询聊天室开通状态…").font(.subheadline).foregroundStyle(.secondary)
                Spacer()
            }
        }
    }

    private func errorCard(_ message: String) -> some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .top, spacing: 10) {
                    Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(Color(hex: 0xE8710A))
                    Text(message).font(.subheadline).fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 0)
                }
                Button("重新查询") { Task { await loadStatus() } }
                    .font(.footnote.weight(.bold)).foregroundStyle(app.accentColor).buttonStyle(.plain)
            }
        }
    }

    // MARK: - 状态卡片

    private func statusCard(_ access: ChatAccessResponse) -> some View {
        let status = access.accessStatus
        return GlassCard(padding: 18, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    Pill(text: status.label, icon: statusIcon(status), color: statusColor(status), filled: status == .rejected || status == .blacklisted)
                    if status == .approved && access.canChat {
                        Pill(text: "可进入", icon: "checkmark.circle.fill", color: Color(hex: 0x16A34A))
                    }
                    Spacer()
                    Text("学号 \(MeView.maskAccount(app.chatStudentId))")
                        .font(.caption2).foregroundStyle(.secondary)
                }

                Text(statusTitle(access, status))
                    .font(.system(size: 19, weight: .heavy, design: .rounded))
                Text(statusMessage(access, status))
                    .font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)

                if status == .rejected, let reason = access.rejectReason {
                    HStack(alignment: .top, spacing: 6) {
                        Image(systemName: "text.bubble.fill").font(.caption)
                        Text("审核意见：\(reason)").font(.caption).fixedSize(horizontal: false, vertical: true)
                    }
                    .foregroundStyle(Color(hex: 0xD93025))
                    .padding(.horizontal, 10).padding(.vertical, 8)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color(hex: 0xD93025).opacity(0.08)))
                }

                if let message = access.message?.trimmed, !message.isEmpty, status == .pending || status == .blacklisted {
                    Text(message).font(.caption).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }

                if let tail = applicationTail(access) {
                    Text(tail).font(.caption2).foregroundStyle(.tertiary).fixedSize(horizontal: false, vertical: true)
                }

                if let errorMessage = errorMessage, !errorMessage.isEmpty {
                    Label(errorMessage, systemImage: "exclamationmark.triangle.fill")
                        .font(.caption).foregroundStyle(Color(hex: 0xD93025)).fixedSize(horizontal: false, vertical: true)
                }

                actionArea(access, status)
            }
        }
    }

    @ViewBuilder private func actionArea(_ access: ChatAccessResponse, _ status: ChatAccessStatus) -> some View {
        VStack(spacing: 10) {
            switch status {
            case .none, .rejected:
                Button {
                    Task { await applyAccess() }
                } label: {
                    HStack(spacing: 8) {
                        if busy == "apply" { ProgressView().tint(.white) }
                        Image(systemName: "paperplane.fill")
                        Text(busy == "apply" ? "正在提交申请…" : (status == .rejected ? "重新申请" : "申请开通"))
                    }
                }
                .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                .disabled(busy != nil)
            case .pending:
                HStack(spacing: 8) {
                    Image(systemName: "hourglass").foregroundStyle(Color(hex: 0xE8710A))
                    Text("申请正在审核中，请耐心等待").font(.footnote.weight(.medium)).foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 12)
                .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(Color(hex: 0xE8710A).opacity(0.10)))
            case .approved:
                if access.canChat {
                    Button {
                        Task { await enterAccess() }
                    } label: {
                        HStack(spacing: 8) {
                            if busy == "enter" { ProgressView().tint(.white) }
                            Image(systemName: "bubble.left.and.bubble.right.fill")
                            Text(busy == "enter" ? "正在进入聊天室…" : "进入聊天室")
                        }
                    }
                    .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                    .disabled(busy != nil)
                } else {
                    HStack(alignment: .top, spacing: 8) {
                        Image(systemName: "iphone.slash").foregroundStyle(Color(hex: 0xE8710A))
                        Text("当前设备与申请开通时的设备不一致，无法进入。请使用原设备，或联系管理员处理。")
                            .font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(12)
                    .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Color(hex: 0xE8710A).opacity(0.10)))
                }
            case .blacklisted:
                HStack(alignment: .top, spacing: 8) {
                    Image(systemName: "hand.raised.fill").foregroundStyle(Color(hex: 0xD93025))
                    Text("当前学号已被限制使用聊天室，如有疑问请联系管理员。")
                        .font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(12)
                .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Color(hex: 0xD93025).opacity(0.08)))
            }

            if status != .pending {
                Button {
                    Task { await loadStatus() }
                } label: {
                    HStack(spacing: 6) {
                        if loading { ProgressView().controlSize(.small) } else { Image(systemName: "arrow.clockwise") }
                        Text("刷新状态")
                    }
                    .font(.footnote.weight(.bold))
                    .foregroundStyle(app.accentColor)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 11)
                    .background(Capsule().fill(app.accentColor.opacity(0.10)))
                }
                .buttonStyle(.plain)
                .disabled(busy != nil || loading)
            }
        }
        .padding(.top, 2)
    }

    private func statusIcon(_ status: ChatAccessStatus) -> String {
        switch status {
        case .none: return "circle.dashed"
        case .pending: return "hourglass"
        case .approved: return "checkmark.seal.fill"
        case .rejected: return "xmark.circle.fill"
        case .blacklisted: return "hand.raised.fill"
        }
    }

    private func statusColor(_ status: ChatAccessStatus) -> Color {
        switch status {
        case .none: return app.accentColor
        case .pending: return Color(hex: 0xE8710A)
        case .approved: return Color(hex: 0x16A34A)
        case .rejected, .blacklisted: return Color(hex: 0xD93025)
        }
    }

    private func statusTitle(_ access: ChatAccessResponse, _ status: ChatAccessStatus) -> String {
        switch status {
        case .none: return "还未开通聊天室"
        case .pending: return "申请已提交，等待管理员审核"
        case .approved: return access.canChat ? "申请已通过，可以进入聊天室" : "申请已通过，但当前设备不匹配"
        case .rejected: return "申请未通过"
        case .blacklisted: return "聊天室暂不可用"
        }
    }

    private func statusMessage(_ access: ChatAccessResponse, _ status: ChatAccessStatus) -> String {
        switch status {
        case .none:
            return "聊天室采用「学号申请 + 管理员审批」开通。提交申请后请等待管理员审核，通过后回到这里即可进入。"
        case .pending:
            return "管理员审核通过后即可进入聊天室。可随时点击刷新状态或下拉刷新查看进度。"
        case .approved:
            return access.canChat ? "已绑定当前设备，点击下方「进入聊天室」开始聊天。" : "该学号已在其它设备申请开通，同一学号只能绑定一台设备。"
        case .rejected:
            return access.rejectReason == nil ? "本次申请未通过，可以重新提交申请。" : "本次申请未通过，原因见下方审核意见，可重新提交申请。"
        case .blacklisted:
            return "当前学号无法使用聊天室。"
        }
    }

    private func applicationTail(_ access: ChatAccessResponse) -> String? {
        guard let app = access.application else { return nil }
        var parts: [String] = []
        if app.createdAt > 0 { parts.append("申请时间 \(Self.timeText(app.createdAt))") }
        if let reviewedAt = app.reviewedAt, reviewedAt > 0 { parts.append("审核时间 \(Self.timeText(reviewedAt))") }
        if let by = app.reviewedBy?.trimmed, !by.isEmpty { parts.append("审核人 \(by)") }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private var rulesCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 11) {
                Text("聊天室须知").font(.subheadline.weight(.bold))
                ruleRow("person.badge.key.fill", "使用统一身份认证登录的学号申请，管理员审批通过后开通")
                ruleRow("iphone.gen3", "同一学号绑定一台设备，更换设备需重新申请或联系管理员")
                ruleRow("hand.thumbsup.fill", "轻松交流，友善发言；禁止广告、人身攻击与违法违规内容")
                ruleRow("shield.lefthalf.filled", "管理员可撤回/删除违规消息、对账号禁言；请勿发送账号密码等敏感信息")
            }
        }
    }

    private func ruleRow(_ icon: String, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: icon).font(.footnote).foregroundStyle(app.accentColor).frame(width: 20)
            Text(text).font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
    }

    // MARK: - 网络动作

    private func loadStatus() async {
        guard app.session.casConnected, app.chatSession == nil, !loading else { return }
        let sid = app.chatStudentId
        guard !sid.isEmpty else {
            errorMessage = "请先登录校园账号"
            return
        }
        loading = true
        errorMessage = nil
        defer { loading = false }
        do {
            let ticket = try await app.chatTicket()
            let resp = try await ChatAPI.shared.accessStatus(studentId: sid, deviceId: app.chatDeviceId, casTicket: ticket)
            access = resp
        } catch let e as AppError {
            errorMessage = e.message
        } catch let e as ChatError {
            errorMessage = e.message
        } catch {
            errorMessage = "查询聊天室状态失败，请稍后重试"
        }
    }

    private func applyAccess() async {
        guard busy == nil else { return }
        busy = "apply"
        errorMessage = nil
        defer { busy = nil }
        do {
            let ticket = try await app.chatTicket()
            let resp = try await ChatAPI.shared.applyAccess(studentId: app.chatStudentId, deviceId: app.chatDeviceId, casTicket: ticket)
            access = resp
            if let msg = resp.message?.trimmed, !msg.isEmpty { app.toast(msg) }
        } catch let e as AppError {
            errorMessage = e.message
        } catch let e as ChatError {
            errorMessage = e.message
        } catch {
            errorMessage = "提交聊天申请失败，请稍后重试"
        }
    }

    private func enterAccess() async {
        guard busy == nil else { return }
        busy = "enter"
        errorMessage = nil
        defer { busy = nil }
        do {
            let ticket = try await app.chatTicket()
            let resp = try await ChatAPI.shared.enterAccess(studentId: app.chatStudentId, deviceId: app.chatDeviceId, casTicket: ticket)
            guard resp.ok, let token = resp.token?.trimmed, !token.isEmpty, let user = resp.user else {
                errorMessage = "聊天服务器未返回有效会话，请稍后重试"
                return
            }
            let stored = ChatStoredSession(
                token: token,
                userId: user.id,
                studentId: app.chatStudentId,
                nickname: user.nickname,
                deviceId: app.chatDeviceId
            )
            app.adoptChatSession(stored)
        } catch let e as AppError {
            errorMessage = e.message
        } catch let e as ChatError {
            errorMessage = e.message
        } catch {
            errorMessage = "进入聊天室失败，请稍后重试"
        }
    }

    private static func timeText(_ ms: Int64) -> String {
        let date = Date(timeIntervalSince1970: TimeInterval(ms) / 1000.0)
        let c = CampusTime.calendar.dateComponents([.month, .day, .hour, .minute], from: date)
        return String(format: "%02d-%02d %02d:%02d", c.month ?? 0, c.day ?? 0, c.hour ?? 0, c.minute ?? 0)
    }
}
