import SwiftUI
import PhotosUI
import UIKit

/// 公共聊天室（学号申请 + 管理员审批开通，进入后 2 秒轮询增量消息）。
/// 支持：文字、无边框图片/GIF 动图、点击全屏缩放灯箱、大表情贴纸 + 我的表情包（导入/存为表情包）、回复引用、编辑、撤回、表情回应、置顶横幅、真实用户头像。
struct ChatRoomView: View {
    @EnvironmentObject private var app: AppModel
    @ObservedObject var model: ChatRoomModel
    let stored: ChatStoredSession

    @State private var showProfile = false
    @State private var showEmojiPicker = false
    @State private var stickerTab = 0 // 0: 大表情, 1: 我的表情包
    @State private var photoItem: PhotosPickerItem?
    @State private var stickerImportItem: PhotosPickerItem?
    @State private var preparingImage = false
    @State private var lightboxMessage: ChatMessage?
    @State private var deleteStickerTarget: ChatFavoriteSticker?
    @FocusState private var inputFocused: Bool

    var body: some View {
        ZStack {
            AppBackdrop().ignoresSafeArea()
            VStack(spacing: 0) {
                if let pinned = model.pinned, !(pinned.text.isEmpty && pinned.senderName.isEmpty) {
                    pinnedBanner(pinned)
                }
                content
                composer
            }
        }
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.visible, for: .navigationBar)
        .toolbar {
            ToolbarItem(placement: .principal) {
                VStack(spacing: 1) {
                    Text("吉通聊天室").font(.system(size: 16, weight: .bold))
                    Text(model.online > 0 ? "\(model.online) 人在线" : "暂无人在线")
                        .font(.system(size: 10, weight: .medium))
                        .foregroundStyle(.secondary)
                }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    showProfile = true
                } label: {
                    ChatAvatarView(
                        image: model.avatarImage(for: model.me?.id ?? stored.userId),
                        name: model.me?.nickname ?? stored.nickname,
                        size: 30
                    )
                }
                .accessibilityLabel("聊天资料设置")
            }
        }
        .task(id: stored.token) {
            model.onAuthExpired = { _ in
                app.clearChatSession()
                app.toast("聊天登录状态已失效，请重新开启聊天室")
            }
            model.onMeUpdated = { user in
                if var s = app.chatSession, s.token == stored.token, s.nickname != user.nickname {
                    s.nickname = user.nickname
                    app.adoptChatSession(s)
                }
            }
            model.start(token: stored.token)
        }
        .onDisappear {
            model.stop()
        }
        .onChange(of: photoItem) { _, item in
            guard let item else { return }
            photoItem = nil
            Task { await handlePickedPhoto(item) }
        }
        .onChange(of: stickerImportItem) { _, item in
            guard let item else { return }
            stickerImportItem = nil
            Task { await handleImportSticker(item) }
        }
        .onChange(of: inputFocused) { _, focused in
            if focused && showEmojiPicker {
                withAnimation(.easeOut(duration: 0.2)) { showEmojiPicker = false }
            }
        }
        .onChange(of: model.input) { _, newValue in
            if newValue.count > ChatRoomModel.maxMessageLength {
                model.input = String(newValue.prefix(ChatRoomModel.maxMessageLength))
            }
        }
        .sheet(isPresented: $showProfile) {
            ChatProfileView(model: model, session: stored)
                .environmentObject(app)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
        .fullScreenCover(item: $lightboxMessage) { msg in
            ChatImageLightboxView(
                message: msg,
                token: model.token,
                onSaveSticker: {
                    Task {
                        let ok = await model.saveMessageAsSticker(msg)
                        app.toast(ok ? "已存为表情包" : "保存失败，请稍后重试")
                    }
                }
            )
        }
        .alert("移除这个表情包？", isPresented: Binding(
            get: { deleteStickerTarget != nil },
            set: { if !$0 { deleteStickerTarget = nil } }
        )) {
            Button("取消", role: .cancel) { deleteStickerTarget = nil }
            Button("移除", role: .destructive) {
                if let t = deleteStickerTarget {
                    model.removeFavoriteSticker(t)
                    app.toast("已移除表情包")
                }
                deleteStickerTarget = nil
            }
        } message: {
            Text("仅从你的「我的表情包」移除，不影响已发出的聊天记录。")
        }
    }

    // MARK: - 消息列表

    @ViewBuilder private var content: some View {
        if model.loading && model.messages.isEmpty {
            Spacer()
            VStack(spacing: 8) {
                ProgressView()
                Text("正在加载消息…").font(.footnote).foregroundStyle(.secondary)
            }
            Spacer()
        } else if let err = model.loadError, model.messages.isEmpty {
            Spacer()
            VStack(spacing: 10) {
                IconBadge(icon: "wifi.exclamationmark", color: Color(hex: 0xE8710A), size: 54)
                Text("消息加载失败").font(.headline)
                Text(err).font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center).padding(.horizontal, 32)
                Button("重试") { model.refreshNow() }
                    .buttonStyle(PrimaryButtonStyle(color: app.accentColor))
                    .frame(width: 150)
            }
            Spacer()
        } else if model.messages.isEmpty {
            Spacer()
            VStack(spacing: 10) {
                IconBadge(icon: "bubble.left.and.bubble.right.fill", color: app.accentColor, size: 60)
                Text("还没有消息").font(.headline)
                Text("来发第一条消息，和大家打个招呼吧").font(.footnote).foregroundStyle(.secondary)
            }
            Spacer()
        } else {
            messagesList
        }
    }

    private var messagesList: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: 10) {
                    ForEach(model.messages) { m in
                        ChatMessageRow(
                            model: model,
                            message: m,
                            onPreviewMedia: { msg in
                                inputFocused = false
                                showEmojiPicker = false
                                lightboxMessage = msg
                            },
                            onSaveAsSticker: { msg in
                                Task {
                                    let ok = await model.saveMessageAsSticker(msg)
                                    app.toast(ok ? "已存为表情包" : "保存失败，请稍后重试")
                                }
                            }
                        )
                        .id(m.id)
                    }
                    Color.clear.frame(height: 1).id("chat-bottom-anchor")
                }
                .padding(.horizontal, 12)
                .padding(.top, 10)
                .padding(.bottom, 6)
            }
            .scrollDismissesKeyboard(.interactively)
            .onAppear {
                DispatchQueue.main.async { proxy.scrollTo("chat-bottom-anchor", anchor: .bottom) }
            }
            .onChange(of: model.messages.count) { _, _ in
                withAnimation(.easeOut(duration: 0.2)) {
                    proxy.scrollTo("chat-bottom-anchor", anchor: .bottom)
                }
            }
            .onChange(of: model.messages.last?.id) { _, _ in
                withAnimation(.easeOut(duration: 0.2)) {
                    proxy.scrollTo("chat-bottom-anchor", anchor: .bottom)
                }
            }
            .onChange(of: inputFocused) { _, focused in
                if focused {
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) {
                        withAnimation(.easeOut(duration: 0.2)) {
                            proxy.scrollTo("chat-bottom-anchor", anchor: .bottom)
                        }
                    }
                }
            }
            .onChange(of: showEmojiPicker) { _, open in
                if open {
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.08) {
                        withAnimation(.easeOut(duration: 0.2)) {
                            proxy.scrollTo("chat-bottom-anchor", anchor: .bottom)
                        }
                    }
                }
            }
        }
    }

    private func pinnedBanner(_ pinned: ChatPinnedMessage) -> some View {
        HStack(spacing: 7) {
            Image(systemName: "pin.fill").font(.caption2).foregroundStyle(app.accentColor)
            Text("置顶").font(.caption2.weight(.bold)).foregroundStyle(app.accentColor)
            Text("\(pinned.senderName.isEmpty ? "" : pinned.senderName + "：")\(pinned.text)")
                .font(.caption)
                .foregroundStyle(.primary)
                .lineLimit(1)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 14, style: .continuous), clear: true) }
        .padding(.horizontal, 12)
        .padding(.top, 6)
    }

    // MARK: - 输入区

    private var composer: some View {
        VStack(spacing: 0) {
            Divider().opacity(0.3)
            if let r = model.replyTarget {
                replyEditBar(icon: "arrowshape.turn.up.left.fill", title: "回复 \(r.senderName)", text: Self.previewText(for: r), onCancel: { model.cancelReply() })
            }
            if let e = model.editingTarget {
                replyEditBar(icon: "pencil", title: "正在编辑消息", text: e.text, onCancel: { model.cancelEdit() })
            }
            if let err = model.actionError, !err.isEmpty {
                HStack(spacing: 6) {
                    Image(systemName: "exclamationmark.triangle.fill")
                    Text(err).lineLimit(2)
                    Spacer(minLength: 4)
                    Button { model.actionError = nil } label: { Image(systemName: "xmark") }
                        .buttonStyle(.plain)
                }
                .font(.caption)
                .foregroundStyle(Color(hex: 0xD93025))
                .padding(.horizontal, 14)
                .padding(.vertical, 6)
            }
            if model.isMuted {
                HStack(spacing: 8) {
                    Image(systemName: "speaker.slash.fill")
                    Text("你已被禁言，暂时无法发送消息")
                }
                .font(.footnote.weight(.medium))
                .foregroundStyle(Color(hex: 0xE8710A))
                .frame(maxWidth: .infinity)
                .padding(.vertical, 14)
            } else {
                inputRow
                if showEmojiPicker { stickerPanel }
            }
        }
        .background(.ultraThinMaterial)
    }

    private var inputRow: some View {
        HStack(alignment: .bottom, spacing: 7) {
            Button {
                inputFocused = false
                withAnimation(.spring(response: 0.32, dampingFraction: 0.82)) { showEmojiPicker.toggle() }
            } label: {
                Image(systemName: showEmojiPicker ? "keyboard" : "face.smiling")
                    .font(.system(size: 21, weight: .semibold))
                    .foregroundStyle(app.accentColor)
                    .frame(width: 34, height: 38)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(showEmojiPicker ? "切换到键盘输入" : "打开表情与表情包")

            PhotosPicker(selection: $photoItem, matching: .images, photoLibrary: .shared()) {
                ZStack {
                    Image(systemName: "photo.on.rectangle")
                        .font(.system(size: 20, weight: .semibold))
                        .foregroundStyle(app.accentColor)
                    if preparingImage { ProgressView().controlSize(.small) }
                }
                .frame(width: 32, height: 38)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(model.sending || preparingImage)
            .accessibilityLabel("发送图片或动图")

            HStack(alignment: .bottom, spacing: 4) {
                TextField(model.editingTarget == nil ? "说点什么…" : "编辑消息…", text: $model.input, axis: .vertical)
                    .lineLimit(1...4)
                    .font(.system(size: 15))
                    .focused($inputFocused)
                    .submitLabel(.send)
                    .onSubmit { Task { await model.sendInput() } }
                    .padding(.vertical, 9)
                    .padding(.leading, 12)
                if model.input.count > ChatRoomModel.maxMessageLength - 120 {
                    Text("\(model.input.count)/\(ChatRoomModel.maxMessageLength)")
                        .font(.caption2)
                        .monospacedDigit()
                        .foregroundStyle(model.input.count >= ChatRoomModel.maxMessageLength ? Color(hex: 0xD93025) : Color.secondary)
                        .padding(.trailing, 10)
                        .padding(.bottom, 9)
                }
            }
            .background { GlassSurface(shape: RoundedRectangle(cornerRadius: 20, style: .continuous), clear: true) }

            Button {
                Task { await model.sendInput() }
            } label: {
                ZStack {
                    Circle()
                        .fill(
                            model.canSend
                                ? AnyShapeStyle(LinearGradient(colors: [app.accentColor, app.accentColor.opacity(0.78)], startPoint: .top, endPoint: .bottom))
                                : AnyShapeStyle(Color.primary.opacity(0.12))
                        )
                        .frame(width: 36, height: 36)
                        .overlay(Circle().strokeBorder(Color.white.opacity(model.canSend ? 0.32 : 0.04), lineWidth: 0.8))
                    if model.sending {
                        ProgressView().tint(.white).scaleEffect(0.7)
                    } else {
                        Image(systemName: model.editingTarget != nil ? "checkmark" : "arrow.up")
                            .font(.system(size: 15, weight: .heavy))
                            .foregroundStyle(model.canSend ? Color.white : Color.secondary)
                    }
                }
            }
            .buttonStyle(.plain)
            .disabled(!model.canSend || model.sending)
            .accessibilityLabel(model.editingTarget != nil ? "保存编辑" : "发送消息")
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
    }

    // MARK: - 双标签表情面板（大表情 + 我的表情包）

    private var stickerPanel: some View {
        VStack(alignment: .leading, spacing: 8) {
            Divider().opacity(0.35)
            HStack(spacing: 8) {
                stickerTabButton("大表情", tag: 0)
                stickerTabButton(
                    model.favoriteStickers.isEmpty ? "我的表情包" : "我的表情包 (\(model.favoriteStickers.count))",
                    tag: 1
                )
                Spacer()
                if stickerTab == 1 {
                    Text("长按可移除").font(.caption2).foregroundStyle(.tertiary)
                }
            }
            .padding(.horizontal, 12)

            if stickerTab == 0 {
                ScrollView {
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 4), count: 6), spacing: 6) {
                        ForEach(ChatRoomModel.quickEmojis, id: \.self) { emoji in
                            Button {
                                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                                Task { await model.sendEmojiSticker(emoji) }
                            } label: {
                                Text(emoji)
                                    .font(.system(size: 30))
                                    .frame(maxWidth: .infinity)
                                    .frame(height: 44)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("发送表情 \(emoji)")
                        }
                    }
                    .padding(.horizontal, 10)
                    .padding(.bottom, 10)
                }
                .frame(height: 210)
            } else {
                ScrollView {
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 4), spacing: 8) {
                        PhotosPicker(selection: $stickerImportItem, matching: .images, photoLibrary: .shared()) {
                            VStack(spacing: 4) {
                                Image(systemName: "plus").font(.title3.weight(.semibold))
                                Text("添加").font(.caption2.weight(.semibold))
                            }
                            .foregroundStyle(app.accentColor)
                            .frame(maxWidth: .infinity)
                            .aspectRatio(1, contentMode: .fit)
                            .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(app.accentColor.opacity(0.10)))
                        }
                        .buttonStyle(.plain)

                        ForEach(model.favoriteStickers) { sticker in
                            ChatFavoriteStickerCell(sticker: sticker)
                                .aspectRatio(1, contentMode: .fit)
                                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                .contentShape(Rectangle())
                                .onTapGesture {
                                    UIImpactFeedbackGenerator(style: .light).impactOccurred()
                                    Task { await model.sendFavoriteSticker(sticker) }
                                }
                                .onLongPressGesture {
                                    UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                                    deleteStickerTarget = sticker
                                }
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.bottom, 12)
                }
                .frame(height: 210)
            }
        }
        .padding(.top, 4)
    }

    private func stickerTabButton(_ title: String, tag: Int) -> some View {
        let on = stickerTab == tag
        return Button {
            withAnimation(.snappy(duration: 0.2)) { stickerTab = tag }
        } label: {
            Text(title)
                .font(.caption.weight(on ? .bold : .medium))
                .foregroundStyle(on ? Color.white : Color.secondary)
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(Capsule().fill(on ? app.accentColor : Color.primary.opacity(0.07)))
        }
        .buttonStyle(.plain)
    }

    private func replyEditBar(icon: String, title: String, text: String, onCancel: @escaping () -> Void) -> some View {
        HStack(spacing: 8) {
            Image(systemName: icon).font(.caption).foregroundStyle(app.accentColor)
            VStack(alignment: .leading, spacing: 1) {
                Text(title).font(.caption.weight(.bold)).foregroundStyle(app.accentColor).lineLimit(1)
                Text(text).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
            Spacer(minLength: 4)
            Button(action: onCancel) {
                Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("取消")
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 7)
        .background(Color.primary.opacity(0.04))
    }

    // MARK: - Actions

    private func handlePickedPhoto(_ item: PhotosPickerItem) async {
        preparingImage = true
        defer { preparingImage = false }
        guard let raw = try? await item.loadTransferable(type: Data.self) else {
            app.toast("无法读取所选图片，请换一张重试")
            return
        }
        guard let prepared = ChatImageCodec.prepareMedia(raw, forSticker: false) else {
            app.toast(ChatImageCodec.isGif(raw) ? "GIF 动图超过 1.5MB，请换一张更小的动图" : "图片处理失败，请换一张重试")
            return
        }
        _ = await model.sendMedia(
            data: prepared.data,
            mime: prepared.mime,
            width: prepared.width,
            height: prepared.height,
            kind: "image"
        )
    }

    private func handleImportSticker(_ item: PhotosPickerItem) async {
        guard let raw = try? await item.loadTransferable(type: Data.self) else {
            app.toast("无法读取所选图片")
            return
        }
        if model.importFavoriteSticker(raw: raw) {
            app.toast("已添加到我的表情包")
        } else {
            app.toast(ChatImageCodec.isGif(raw) ? "GIF 动图超过 1.5MB，无法添加" : "表情包处理失败，请换一张图片")
        }
    }

    static func previewText(for m: ChatMessage) -> String {
        if m.recalled { return "已撤回的消息" }
        let t = m.text.trimmed
        if !t.isEmpty { return t }
        switch m.msgType {
        case "image": return "[图片]"
        case "sticker": return "[表情包]"
        case "emoji_sticker": return m.text
        default: return "消息"
        }
    }
}

// MARK: - 精确媒体尺寸计算（避免约束冲突）

func computeChatMediaSize(
    mediaWidth: Int,
    mediaHeight: Int,
    maxWidth: CGFloat,
    maxHeight: CGFloat,
    minSide: CGFloat = 88,
    defaultRatio: CGFloat = 4.0 / 3.0
) -> CGSize {
    let rawRatio: CGFloat = (mediaWidth > 0 && mediaHeight > 0)
        ? CGFloat(mediaWidth) / CGFloat(mediaHeight)
        : defaultRatio
    let minRatio = max(minSide / maxHeight, 0.5)
    let maxRatio = min(maxWidth / minSide, 2.2)
    let ratio = min(max(rawRatio, minRatio), maxRatio)
    let wFromH = maxHeight * ratio
    if wFromH <= maxWidth {
        return CGSize(width: min(max(wFromH, minSide), maxWidth), height: maxHeight)
    } else {
        return CGSize(width: maxWidth, height: min(max(maxWidth / ratio, minSide), maxHeight))
    }
}

// MARK: - 静图 / GIF 动图原生渲染视图

struct ChatAnimatedImageView: UIViewRepresentable {
    let image: UIImage
    var contentMode: UIView.ContentMode = .scaleAspectFill

    func makeUIView(context: Context) -> UIImageView {
        let iv = UIImageView()
        iv.clipsToBounds = true
        iv.contentMode = contentMode
        iv.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        iv.setContentCompressionResistancePriority(.defaultLow, for: .vertical)
        return iv
    }

    func updateUIView(_ uiView: UIImageView, context: Context) {
        uiView.contentMode = contentMode
        if uiView.image !== image {
            uiView.image = image
        }
    }
}

private struct ChatFavoriteStickerCell: View {
    let sticker: ChatFavoriteSticker
    @State private var image: UIImage?

    var body: some View {
        ZStack {
            if let img = image {
                ChatAnimatedImageView(image: img, contentMode: .scaleAspectFit)
            } else {
                Color.primary.opacity(0.05)
                ProgressView().controlSize(.small)
            }
        }
        .task(id: sticker.id) {
            if let data = ChatFavoriteStickerStore.readData(sticker) {
                image = ChatImageCodec.decodeDisplayImage(data)
            }
        }
    }
}

// MARK: - 全屏图片 / 动图缩放灯箱

struct ChatImageLightboxView: View {
    @Environment(\.dismiss) private var dismiss
    let message: ChatMessage
    let token: String
    let onSaveSticker: () -> Void

    @State private var image: UIImage?
    @State private var failed = false
    @State private var scale: CGFloat = 1
    @State private var lastScale: CGFloat = 1

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let img = image {
                ChatAnimatedImageView(image: img, contentMode: .scaleAspectFit)
                    .scaleEffect(scale)
                    .gesture(
                        MagnificationGesture()
                            .onChanged { value in scale = min(max(lastScale * value, 1), 4) }
                            .onEnded { _ in lastScale = scale }
                    )
                    .onTapGesture(count: 2) {
                        withAnimation(.spring(response: 0.28, dampingFraction: 0.85)) {
                            scale = scale > 1.2 ? 1 : 2.2
                            lastScale = scale
                        }
                    }
                    .onTapGesture { dismiss() }
            } else if failed {
                VStack(spacing: 8) {
                    Image(systemName: "photo").font(.largeTitle).foregroundStyle(.white.opacity(0.7))
                    Text("图片不存在或已过期").font(.footnote).foregroundStyle(.white.opacity(0.75))
                }
            } else {
                ProgressView().tint(.white)
            }

            VStack {
                HStack {
                    Button { dismiss() } label: {
                        Image(systemName: "xmark")
                            .font(.system(size: 16, weight: .bold))
                            .foregroundStyle(.white)
                            .frame(width: 36, height: 36)
                            .background(Circle().fill(Color.white.opacity(0.18)))
                    }
                    .buttonStyle(.plain)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(message.senderName)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.white)
                            .lineLimit(1)
                        if !message.text.trimmed.isEmpty {
                            Text(message.text)
                                .font(.caption)
                                .foregroundStyle(.white.opacity(0.78))
                                .lineLimit(1)
                        }
                    }
                    Spacer()
                    Button {
                        onSaveSticker()
                    } label: {
                        Label("存为表情包", systemImage: "star.fill")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 8)
                            .background(Capsule().fill(Color.white.opacity(0.18)))
                    }
                    .buttonStyle(.plain)
                }
                .padding(.horizontal, 16)
                .padding(.top, 10)
                Spacer()
            }
        }
        .task(id: message.mediaId ?? "") {
            guard let mid = message.mediaId, !mid.isEmpty else { failed = true; return }
            if let data = await ChatMediaCache.shared.data(mediaId: mid, token: token),
               let img = ChatImageCodec.decodeDisplayImage(data) {
                image = img
            } else {
                failed = true
            }
        }
    }
}

// MARK: - 头像

struct ChatAvatarView: View {
    let image: UIImage?
    let name: String
    var size: CGFloat = 32

    private var tint: Color {
        var hash: UInt64 = 5381
        for scalar in name.unicodeScalars { hash = (hash &* 33) &+ UInt64(scalar.value) }
        return Color(hex: Appearance.coursePalette[Int(hash % UInt64(Appearance.coursePalette.count))])
    }

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFill()
                    .frame(width: size, height: size)
                    .clipShape(Circle())
            } else {
                let initial = String(name.trimmed.prefix(1))
                Text(initial.isEmpty ? "?" : initial)
                    .font(.system(size: size * 0.44, weight: .heavy, design: .rounded))
                    .foregroundStyle(.white)
                    .frame(width: size, height: size)
                    .background {
                        Circle().fill(
                            LinearGradient(colors: [tint, tint.opacity(0.68)], startPoint: .topLeading, endPoint: .bottomTrailing)
                        )
                    }
            }
        }
        .overlay(Circle().strokeBorder(Color.white.opacity(0.30), lineWidth: 0.8))
    }
}

// MARK: - 单条消息

struct ChatMessageRow: View {
    @EnvironmentObject private var app: AppModel
    @ObservedObject var model: ChatRoomModel
    let message: ChatMessage
    let onPreviewMedia: (ChatMessage) -> Void
    let onSaveAsSticker: (ChatMessage) -> Void

    @State private var decodedImage: UIImage?
    @State private var imageFailed = false

    private var isMine: Bool { model.isMine(message) }

    var body: some View {
        Group {
            if message.recalled {
                recalledRow
            } else if message.isEmojiSticker {
                emojiStickerRow
            } else {
                bubbleRow
            }
        }
        .task(id: message.mediaId ?? "") {
            await loadImageIfNeeded()
        }
    }

    private func loadImageIfNeeded() async {
        guard message.isImageLike, !message.recalled, let mediaId = message.mediaId, !mediaId.isEmpty else { return }
        if let cached = ChatMediaCache.shared.cachedData(mediaId: mediaId),
           let img = ChatImageCodec.decodeDisplayImage(cached) {
            decodedImage = img
            return
        }
        imageFailed = false
        let data = await ChatMediaCache.shared.data(mediaId: mediaId, token: model.token)
        if let data = data, let img = ChatImageCodec.decodeDisplayImage(data) {
            decodedImage = img
        } else if !Task.isCancelled {
            imageFailed = true
        }
    }

    private var recalledRow: some View {
        Text(isMine ? "你撤回了一条消息" : "「\(message.senderName)」撤回了一条消息")
            .font(.caption2)
            .foregroundStyle(.tertiary)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 4)
    }

    private var emojiStickerRow: some View {
        HStack(alignment: .bottom, spacing: 8) {
            if isMine { Spacer(minLength: 50) }
            if !isMine {
                ChatAvatarView(image: model.avatarImage(for: message.senderId), name: message.senderName, size: 30)
            }
            VStack(alignment: isMine ? .trailing : .leading, spacing: 3) {
                if !isMine {
                    Text(message.senderName)
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(app.accentColor.opacity(0.95))
                        .lineLimit(1)
                }
                Text(message.text)
                    .font(.system(size: 52))
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)
                    .padding(.horizontal, 4)
                metaRow
            }
            if isMine {
                ChatAvatarView(image: model.avatarImage(for: message.senderId), name: model.me?.nickname ?? "我", size: 30)
            }
            if !isMine { Spacer(minLength: 50) }
        }
        .contextMenu { menuContent }
    }

    private var bubbleRow: some View {
        HStack(alignment: .top, spacing: 8) {
            if isMine { Spacer(minLength: 46) }
            if !isMine {
                ChatAvatarView(image: model.avatarImage(for: message.senderId), name: message.senderName, size: 32)
            }
            VStack(alignment: isMine ? .trailing : .leading, spacing: 4) {
                if !isMine {
                    Text(message.senderName)
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(app.accentColor.opacity(0.95))
                        .lineLimit(1)
                }
                if let reply = message.replyTo {
                    replyQuote(reply)
                }
                bubble
                if !message.reactions.isEmpty {
                    reactionsRow
                }
                metaRow
            }
            if isMine {
                ChatAvatarView(image: model.avatarImage(for: message.senderId), name: model.me?.nickname ?? "我", size: 32)
            }
            if !isMine { Spacer(minLength: 46) }
        }
        .contextMenu { menuContent }
    }

    @ViewBuilder private var bubble: some View {
        if message.isImageLike, !(message.mediaId ?? "").isEmpty {
            mediaBubble
        } else {
            Text(message.text)
                .font(.system(size: 15))
                .foregroundStyle(isMine ? Color.white : Color.primary)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 13)
                .padding(.vertical, 9)
                .background {
                    if isMine {
                        RoundedRectangle(cornerRadius: 18, style: .continuous)
                            .fill(
                                LinearGradient(
                                    colors: [app.accentColor, app.accentColor.opacity(0.82)],
                                    startPoint: .topLeading, endPoint: .bottomTrailing
                                )
                            )
                            .overlay(RoundedRectangle(cornerRadius: 18, style: .continuous).strokeBorder(Color.white.opacity(0.20), lineWidth: 0.7))
                    } else {
                        GlassSurface(shape: RoundedRectangle(cornerRadius: 18, style: .continuous))
                    }
                }
        }
    }

    private var mediaBubble: some View {
        let isSticker = message.msgType == "sticker"
        let size = computeChatMediaSize(
            mediaWidth: message.mediaWidth,
            mediaHeight: message.mediaHeight,
            maxWidth: isSticker ? 156 : 230,
            maxHeight: isSticker ? 172 : 270,
            minSide: isSticker ? 88 : 120,
            defaultRatio: isSticker ? 1.0 : 4.0 / 3.0
        )
        let hasCaption = !message.text.trimmed.isEmpty
        return VStack(alignment: .leading, spacing: 0) {
            ZStack {
                if let img = decodedImage {
                    ChatAnimatedImageView(image: img, contentMode: isSticker ? .scaleAspectFit : .scaleAspectFill)
                } else if imageFailed {
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .fill(Color.primary.opacity(0.06))
                    VStack(spacing: 5) {
                        Image(systemName: "photo").font(.title3)
                        Text("图片已过期").font(.caption2)
                    }
                    .foregroundStyle(.secondary)
                } else {
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .fill(Color.primary.opacity(0.06))
                    ProgressView().controlSize(.small)
                }
            }
            .frame(width: size.width, height: size.height)
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .onTapGesture { onPreviewMedia(message) }

            if hasCaption {
                Text(message.text)
                    .font(.system(size: 14))
                    .foregroundStyle(isMine ? Color.white : Color.primary)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 7)
                    .frame(maxWidth: size.width, alignment: .leading)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .background {
            if hasCaption {
                if isMine {
                    RoundedRectangle(cornerRadius: 16, style: .continuous).fill(app.accentColor)
                } else {
                    GlassSurface(shape: RoundedRectangle(cornerRadius: 16, style: .continuous))
                }
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
    }

    private func replyQuote(_ reply: ChatReplyPreview) -> some View {
        HStack(spacing: 6) {
            RoundedRectangle(cornerRadius: 1.5).fill(app.accentColor.opacity(0.8)).frame(width: 3)
            VStack(alignment: .leading, spacing: 1) {
                Text(reply.senderName.isEmpty ? "引用" : reply.senderName)
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(app.accentColor)
                    .lineLimit(1)
                Text(reply.text.isEmpty ? "消息" : reply.text)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
        .padding(.vertical, 4)
        .padding(.leading, 5)
        .padding(.trailing, 8)
        .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(isMine ? Color.white.opacity(0.14) : Color.primary.opacity(0.05)))
    }

    private var reactionsRow: some View {
        HStack(spacing: 4) {
            ForEach(message.reactions, id: \.emoji) { reaction in
                Button {
                    Task { await model.toggleReaction(message, emoji: reaction.emoji) }
                } label: {
                    HStack(spacing: 3) {
                        Text(reaction.emoji).font(.system(size: 12))
                        if reaction.count > 1 {
                            Text("\(reaction.count)").font(.caption2.weight(.semibold))
                        }
                    }
                    .foregroundStyle(reaction.me ? app.accentColor : Color.secondary)
                    .padding(.horizontal, 7)
                    .padding(.vertical, 3)
                    .background(Capsule(style: .continuous).fill(reaction.me ? app.accentColor.opacity(0.16) : Color.primary.opacity(0.06)))
                    .overlay(Capsule(style: .continuous).strokeBorder(reaction.me ? app.accentColor.opacity(0.45) : Color.clear, lineWidth: 0.8))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("\(reaction.emoji) \(reaction.count)")
            }
        }
    }

    private var metaRow: some View {
        HStack(spacing: 4) {
            Text(Self.timeText(message.sentAt)).font(.system(size: 10)).foregroundStyle(.tertiary)
            if message.editedAt != nil {
                Text("· 已编辑").font(.system(size: 10)).foregroundStyle(.tertiary)
            }
        }
        .padding(.horizontal, 2)
    }

    @ViewBuilder private var menuContent: some View {
        if !message.recalled {
            Button {
                model.beginReply(message)
            } label: {
                Label("回复", systemImage: "arrowshape.turn.up.left")
            }
            if message.isImageLike {
                Button {
                    onSaveAsSticker(message)
                } label: {
                    Label("存为表情包", systemImage: "star")
                }
            }
            if !message.text.trimmed.isEmpty {
                Button {
                    UIPasteboard.general.string = message.text
                    app.toast("已复制")
                } label: {
                    Label("复制", systemImage: "doc.on.doc")
                }
            }
            if model.canEdit(message) {
                Button {
                    model.beginEdit(message)
                } label: {
                    Label("编辑", systemImage: "pencil")
                }
            }
            Menu {
                ForEach(ChatRoomModel.reactionEmojis, id: \.self) { emoji in
                    Button(emoji) {
                        Task { await model.toggleReaction(message, emoji: emoji) }
                    }
                }
            } label: {
                Label("表情回应", systemImage: "face.smiling")
            }
            if model.canRecall(message) {
                Button(role: .destructive) {
                    Task { await model.recall(message) }
                } label: {
                    Label("撤回", systemImage: "arrow.uturn.backward")
                }
            }
        }
    }

    static func timeText(_ ms: Int64) -> String {
        guard ms > 0 else { return "" }
        let date = Date(timeIntervalSince1970: TimeInterval(ms) / 1000.0)
        let cal = CampusTime.calendar
        let c = cal.dateComponents([.hour, .minute], from: date)
        let hm = String(format: "%02d:%02d", c.hour ?? 0, c.minute ?? 0)
        if cal.isDateInToday(date) { return hm }
        let d = cal.dateComponents([.month, .day], from: date)
        return "\(d.month ?? 0)/\(d.day ?? 0) \(hm)"
    }
}
