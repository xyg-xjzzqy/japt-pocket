import SwiftUI
import PhotosUI
import UIKit

/// 聊天资料设置：昵称（≤16 字）、头像（压缩到 32KB 内上传，可恢复默认）、退出聊天室。
struct ChatProfileView: View {
    @EnvironmentObject private var app: AppModel
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var model: ChatRoomModel
    let session: ChatStoredSession

    @State private var nickname: String = ""
    @State private var avatarItem: PhotosPickerItem?
    @State private var savingNickname = false
    @State private var savingAvatar = false
    @State private var message: String?
    @State private var errorMessage: String?
    @State private var showLeaveConfirm = false
    @State private var didInit = false

    private var currentNickname: String { model.me?.nickname ?? session.nickname }
    private var canSaveNickname: Bool {
        let t = nickname.trimmed
        return !t.isEmpty && t.count <= ChatRoomModel.maxNicknameLength && t != currentNickname && !savingNickname
    }

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackdrop().ignoresSafeArea()
                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        avatarCard
                        nicknameCard
                        infoCard
                        leaveCard
                        Text("提示：在聊天室中长按消息可以回复、复制、编辑、撤回或进行表情回应。")
                            .font(.caption2).foregroundStyle(.tertiary).padding(.horizontal, 4)
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 8)
                    .padding(.bottom, 28)
                }
            }
            .navigationTitle("聊天资料")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar(.visible, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("关闭") { dismiss() }
                }
            }
            .task {
                if !didInit {
                    didInit = true
                    nickname = currentNickname
                }
            }
            .onChange(of: avatarItem) { _, item in
                guard let item else { return }
                avatarItem = nil
                Task { await handleAvatar(item) }
            }
            .confirmationDialog("退出聊天室？", isPresented: $showLeaveConfirm, titleVisibility: .visible) {
                Button("退出并清除本机聊天登录", role: .destructive) {
                    Task {
                        await model.leaveChat()
                        app.clearChatSession()
                        dismiss()
                        app.toast("已退出聊天室")
                    }
                }
                Button("取消", role: .cancel) {}
            } message: {
                Text("退出后本机不再保存聊天登录状态，需要重新进入聊天室（审批状态不受影响）。")
            }
        }
    }

    // MARK: - 头像

    private var avatarCard: some View {
        GlassCard(padding: 18, cornerRadius: 24) {
            VStack(spacing: 12) {
                ChatAvatarView(
                    image: ChatImageCodec.decodeDataURL(model.me?.avatar ?? ""),
                    name: currentNickname,
                    size: 88
                )
                Text(currentNickname).font(.headline)
                HStack(spacing: 10) {
                    PhotosPicker(selection: $avatarItem, matching: .images, photoLibrary: .shared()) {
                        HStack(spacing: 5) {
                            if savingAvatar {
                                ProgressView().controlSize(.small)
                            } else {
                                Image(systemName: "photo")
                            }
                            Text("更换头像")
                        }
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(app.accentColor)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .background(Capsule().fill(app.accentColor.opacity(0.12)))
                    }
                    .buttonStyle(.plain)
                    .disabled(savingAvatar)

                    if !(model.me?.avatar.isEmpty ?? true) {
                        Button {
                            Task { await resetAvatar() }
                        } label: {
                            Text("恢复默认")
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(.secondary)
                                .padding(.horizontal, 14)
                                .padding(.vertical, 8)
                                .background(Capsule().fill(Color.primary.opacity(0.06)))
                        }
                        .buttonStyle(.plain)
                        .disabled(savingAvatar)
                    }
                }
                Text("头像会自动压缩到 32KB 以内再上传，仅保存在聊天服务器")
                    .font(.caption2).foregroundStyle(.tertiary).multilineTextAlignment(.center)
            }
            .frame(maxWidth: .infinity)
        }
    }

    // MARK: - 昵称

    private var nicknameCard: some View {
        GlassCard(padding: 4, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 10) {
                    IconBadge(icon: "person.text.rectangle", color: app.accentColor, size: 34)
                    TextField("聊天昵称（最多 16 个字）", text: $nickname)
                        .font(.subheadline.weight(.semibold))
                        .onChange(of: nickname) { _, v in
                            if v.count > ChatRoomModel.maxNicknameLength {
                                nickname = String(v.prefix(ChatRoomModel.maxNicknameLength))
                            }
                        }
                }
                .padding(.horizontal, 14)
                .padding(.top, 12)

                HStack {
                    Text("\(nickname.count)/\(ChatRoomModel.maxNicknameLength)")
                        .font(.caption2).foregroundStyle(.tertiary).monospacedDigit()
                    Spacer()
                    Button {
                        Task { await saveNickname() }
                    } label: {
                        HStack(spacing: 5) {
                            if savingNickname { ProgressView().tint(.white).scaleEffect(0.7) }
                            Text("保存昵称")
                        }
                        .font(.footnote.weight(.bold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 8)
                        .background(Capsule().fill(canSaveNickname ? app.accentColor : Color.secondary.opacity(0.4)))
                    }
                    .buttonStyle(.plain)
                    .disabled(!canSaveNickname)
                }
                .padding(.horizontal, 14)
                .padding(.bottom, 12)

                if let message = message {
                    Label(message, systemImage: "checkmark.circle.fill")
                        .font(.caption).foregroundStyle(Color(hex: 0x16A34A))
                        .padding(.horizontal, 14).padding(.bottom, 10)
                }
                if let errorMessage = errorMessage {
                    Label(errorMessage, systemImage: "exclamationmark.triangle.fill")
                        .font(.caption).foregroundStyle(Color(hex: 0xD93025))
                        .padding(.horizontal, 14).padding(.bottom, 10)
                }
            }
        }
    }

    // MARK: - 绑定信息

    private var infoCard: some View {
        GlassCard(padding: 16, cornerRadius: 24) {
            VStack(alignment: .leading, spacing: 10) {
                Text("绑定信息").font(.subheadline.weight(.bold))
                DetailRow(label: "学号", value: MeView.maskAccount(session.studentId))
                Divider().opacity(0.5)
                DetailRow(label: "用户标识", value: session.userId)
                Divider().opacity(0.5)
                DetailRow(label: "设备绑定", value: "同一学号绑定一台设备")
                Text("聊天登录会话默认 30 天有效；退出登录校园账号会同时清除本机聊天登录。")
                    .font(.caption2).foregroundStyle(.tertiary).fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    // MARK: - 退出

    private var leaveCard: some View {
        GlassCard(padding: 4, cornerRadius: 24) {
            Button {
                showLeaveConfirm = true
            } label: {
                HStack(spacing: 12) {
                    IconBadge(icon: "rectangle.portrait.and.arrow.right", color: Color(hex: 0xD93025), size: 34)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("退出聊天室").font(.subheadline.weight(.semibold)).foregroundStyle(Color(hex: 0xD93025))
                        Text("清除本机聊天登录状态，不影响审批结果").font(.caption2).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 0)
                    Image(systemName: "chevron.right").font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 11)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
    }

    // MARK: - Actions

    private func saveNickname() async {
        guard canSaveNickname else { return }
        savingNickname = true
        message = nil
        errorMessage = nil
        defer { savingNickname = false }
        if let err = await model.updateNickname(nickname) {
            errorMessage = err
        } else {
            nickname = model.me?.nickname ?? nickname
            message = "昵称已保存"
        }
    }

    private func handleAvatar(_ item: PhotosPickerItem) async {
        savingAvatar = true
        message = nil
        errorMessage = nil
        defer { savingAvatar = false }
        let raw: Data?
        do {
            raw = try await item.loadTransferable(type: Data.self)
        } catch {
            raw = nil
        }
        guard let raw = raw else {
            errorMessage = "无法读取所选图片，请换一张重试"
            return
        }
        guard let dataURL = ChatImageCodec.prepareAvatarDataURL(raw) else {
            errorMessage = "头像图片处理失败或超过大小限制，请换一张更小的图片"
            return
        }
        if let err = await model.updateAvatar(dataURL) {
            errorMessage = err
        } else {
            message = "头像已更新"
        }
    }

    private func resetAvatar() async {
        savingAvatar = true
        message = nil
        errorMessage = nil
        defer { savingAvatar = false }
        if let err = await model.updateAvatar("") {
            errorMessage = err
        } else {
            message = "已恢复默认头像"
        }
    }
}
