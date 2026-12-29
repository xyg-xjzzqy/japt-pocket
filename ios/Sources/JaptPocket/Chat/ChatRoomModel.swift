import Foundation
import SwiftUI
import Combine

/// 公共聊天室状态机：初始拉取 + 2 秒轮询（after=revision 增量）、发送/编辑/撤回/表情回应、图片与表情贴纸、资料修改。
@MainActor
final class ChatRoomModel: ObservableObject {

    @Published var messages: [ChatMessage] = []
    @Published var online: Int = 0
    @Published var pinned: ChatPinnedMessage?
    @Published var me: ChatUser?
    @Published var profiles: [String: ChatUser] = [:]
    @Published var avatarCache: [String: UIImage] = [:]
    @Published var favoriteStickers: [ChatFavoriteSticker] = ChatFavoriteStickerStore.loadAll()
    @Published var input: String = ""
    @Published var replyTarget: ChatMessage?
    @Published var editingTarget: ChatMessage?
    @Published var loading: Bool = false
    @Published var loadError: String?
    @Published var actionError: String?
    @Published var sending: Bool = false
    @Published var authExpiredMessage: String?

    private(set) var token: String = ""
    private var booted = false
    private var pollTask: Task<Void, Never>?
    private var lastRevision: Int64?
    private var resetEpoch: Int64?
    private var refreshing = false

    /// 会话失效（401/黑名单/设备变更）回调，由界面层清除本机聊天会话。
    var onAuthExpired: ((String) -> Void)?
    /// 个人资料（昵称/头像）变化回调。
    var onMeUpdated: ((ChatUser) -> Void)?

    static let maxMessageLength = 500
    static let maxNicknameLength = 16
    static let pollIntervalNanos: UInt64 = 2_000_000_000

    static let reactionEmojis: [String] = ["👍", "❤️", "😂", "😮", "😢", "🔥", "🎉", "👏"]

    /// 表情贴纸快捷面板（24 个大表情，点击即以 emoji_sticker 发送）。
    static let quickEmojis: [String] = [
        "😀", "😂", "🤣", "🥹", "😍", "🥳",
        "😎", "🤔", "🫡", "😭", "😱", "🤯",
        "😡", "🥺", "🙏", "👍", "👎", "❤️",
        "🔥", "🎉", "✨", "💯", "☕", "🚀",
    ]

    func avatarImage(for userId: String) -> UIImage? {
        if let img = avatarCache[userId] { return img }
        if userId == me?.id, let raw = me?.avatar, !raw.isEmpty {
            return ChatImageCodec.decodeDataURL(raw)
        }
        return nil
    }

    private func cacheAvatar(for user: ChatUser) {
        if user.avatar.trimmed.isEmpty {
            avatarCache.removeValue(forKey: user.id)
        } else if let img = ChatImageCodec.decodeDataURL(user.avatar) {
            avatarCache[user.id] = img
        }
    }

    // MARK: - 派生状态

    var isMuted: Bool { (me?.mutedUntil ?? 0) > Int64(Date().timeIntervalSince1970 * 1000) }
    var inputCount: Int { input.count }

    var canSend: Bool {
        if sending || isMuted { return false }
        let t = input.trimmed
        return !t.isEmpty && t.count <= Self.maxMessageLength
    }

    func isMine(_ m: ChatMessage) -> Bool {
        guard let myId = me?.id, !myId.isEmpty else { return false }
        return m.senderId == myId
    }

    func canEdit(_ m: ChatMessage) -> Bool { isMine(m) && !m.recalled && m.isText }
    func canRecall(_ m: ChatMessage) -> Bool { isMine(m) && !m.recalled }

    // MARK: - 生命周期

    func start(token: String) {
        if self.token != token {
            // 新的聊天会话：清空上一个会话的消息与输入草稿，避免旧内容闪现。
            self.token = token
            booted = false
            pollTask?.cancel()
            pollTask = nil
            messages = []
            online = 0
            pinned = nil
            me = nil
            profiles = [:]
            avatarCache = [:]
            input = ""
            replyTarget = nil
            editingTarget = nil
            loading = false
            loadError = nil
            actionError = nil
            sending = false
            authExpiredMessage = nil
            lastRevision = nil
            resetEpoch = nil
        }
        guard !booted else { return }
        booted = true
        pollTask?.cancel()
        pollTask = Task { [weak self] in
            guard let self else { return }
            await self.refresh(initial: true)
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: Self.pollIntervalNanos)
                if Task.isCancelled { break }
                await self.refresh(initial: false)
            }
        }
    }

    func stop() {
        pollTask?.cancel()
        pollTask = nil
        booted = false
    }

    func refreshNow() {
        Task { [weak self] in
            guard let self else { return }
            await self.refresh(initial: self.messages.isEmpty)
        }
    }

    private func refresh(initial: Bool) async {
        if refreshing || token.isEmpty { return }
        refreshing = true
        if initial && messages.isEmpty { loading = true }
        defer {
            refreshing = false
            loading = false
        }
        do {
            let after: Int64? = initial ? nil : lastRevision
            let page = try await ChatAPI.shared.listMessages(token: token, afterRevision: after, limit: initial ? 80 : 100)
            apply(page, initial: initial)
            loadError = nil
        } catch let e as ChatError {
            if e.isAuthExpired {
                expire(e.message)
            } else if messages.isEmpty {
                loadError = e.message
            }
        } catch {
            if messages.isEmpty { loadError = "加载消息失败，请稍后重试" }
        }
    }

    private func apply(_ page: ChatMessagesResponse, initial: Bool) {
        if let me = page.me {
            let avatarChanged = self.me?.avatar != me.avatar
            self.me = me
            profiles[me.id] = me
            if avatarChanged || avatarCache[me.id] == nil {
                cacheAvatar(for: me)
            }
            onMeUpdated?(me)
        }
        online = max(page.online, 0)
        pinned = page.pinnedMessage
        let epochChanged = resetEpoch != nil && resetEpoch != page.resetEpoch
        resetEpoch = page.resetEpoch
        if initial || epochChanged || messages.isEmpty {
            messages = page.messages.sorted { $0.id < $1.id }
            lastRevision = max(page.messages.map { $0.revision }.max() ?? 0, epochChanged ? 0 : (lastRevision ?? 0))
        } else if !page.messages.isEmpty {
            merge(page.messages)
        }
        // 拉取有更新版本号的他人头像
        let myId = me?.id ?? ""
        var needIds = Set<String>()
        for m in page.messages where m.senderId != myId && m.senderAvatarVersion > 0 {
            let knownVer = profiles[m.senderId]?.avatarVersion ?? -1
            if m.senderAvatarVersion > knownVer { needIds.insert(m.senderId) }
        }
        if !needIds.isEmpty {
            let activeToken = token
            Task { [weak self] in
                guard let self, let users = try? await ChatAPI.shared.listUsers(token: activeToken, userIds: needIds) else { return }
                guard self.token == activeToken else { return }
                for u in users {
                    self.profiles[u.id] = u
                    self.cacheAvatar(for: u)
                }
            }
        }
    }

    private func merge(_ incoming: [ChatMessage]) {
        var byId: [Int64: ChatMessage] = [:]
        for m in messages { byId[m.id] = m }
        for m in incoming {
            if let old = byId[m.id] {
                if m.revision >= old.revision { byId[m.id] = m }
            } else {
                byId[m.id] = m
            }
        }
        messages = byId.values.sorted { $0.id < $1.id }
        if let maxRev = incoming.map({ $0.revision }).max() {
            lastRevision = max(lastRevision ?? 0, maxRev)
        }
    }

    private func expire(_ message: String) {
        stop()
        authExpiredMessage = message
        onAuthExpired?(message)
    }

    @discardableResult
    private func handle(_ error: Error) -> String {
        if let e = error as? ChatError {
            if e.isAuthExpired { expire(e.message) }
            return e.message
        }
        return "操作失败，请稍后重试"
    }

    // MARK: - 发送 / 编辑

    func sendInput() async {
        guard !sending else { return }
        let text = input.trimmed
        guard !text.isEmpty else { return }
        guard text.count <= Self.maxMessageLength else {
            actionError = "消息需为 1 至 500 个字符"
            return
        }
        if let editing = editingTarget {
            await performEdit(editing, text: text)
            return
        }
        if isMuted {
            actionError = "你已被禁言，暂时无法发送消息"
            return
        }
        let replyId = replyTarget?.id
        let ok = await performSend(text: text, msgType: "text", mediaId: nil, replyToId: replyId)
        if ok {
            input = ""
            replyTarget = nil
        }
    }

    func sendEmojiSticker(_ emoji: String) async {
        let clean = emoji.trimmed
        guard !clean.isEmpty, clean.count <= 16 else { return }
        if isMuted {
            actionError = "你已被禁言，暂时无法发送消息"
            return
        }
        let ok = await performSend(text: clean, msgType: "emoji_sticker", mediaId: nil, replyToId: replyTarget?.id)
        if ok { replyTarget = nil }
    }

    func sendMedia(data: Data, mime: String, width: Int, height: Int, kind: String = "image") async -> String? {
        guard !sending else { return nil }
        if isMuted {
            actionError = "你已被禁言，暂时无法发送消息"
            return nil
        }
        sending = true
        actionError = nil
        defer { sending = false }
        do {
            let cleanKind = kind == "sticker" ? "sticker" : "image"
            let media = try await ChatAPI.shared.uploadMedia(
                token: token, data: data, mime: mime, width: width, height: height, kind: cleanKind
            )
            ChatMediaCache.shared.store(data, mediaId: media.id)
            let msg = try await ChatAPI.shared.sendMessage(
                token: token, text: "", clientId: UUID().uuidString, replyToId: replyTarget?.id, msgType: cleanKind, mediaId: media.id
            )
            merge([msg])
            replyTarget = nil
            return media.id
        } catch {
            actionError = handle(error)
            return nil
        }
    }

    func sendImage(data: Data, width: Int, height: Int) async {
        _ = await sendMedia(data: data, mime: "image/jpeg", width: width, height: height, kind: "image")
    }

    func sendFavoriteSticker(_ sticker: ChatFavoriteSticker) async {
        guard !sending else { return }
        if isMuted {
            actionError = "你已被禁言，暂时无法发送表情包"
            return
        }
        if let mid = sticker.mediaId, !mid.isEmpty {
            sending = true
            actionError = nil
            do {
                let msg = try await ChatAPI.shared.sendMessage(
                    token: token, text: "", clientId: UUID().uuidString, replyToId: replyTarget?.id, msgType: "sticker", mediaId: mid
                )
                merge([msg])
                replyTarget = nil
                sending = false
                return
            } catch let e as ChatError where !e.isAuthExpired && (e.message.contains("不存在") || e.message.contains("过期")) {
                sending = false
                // 服务端已超过 30 天清理周期，用本地文件自动重传一次
            } catch {
                actionError = handle(error)
                sending = false
                return
            }
        }
        guard let raw = ChatFavoriteStickerStore.readData(sticker) else {
            actionError = "本地表情包文件缺失，请重新添加"
            return
        }
        if let newId = await sendMedia(data: raw, mime: sticker.mime, width: sticker.width, height: sticker.height, kind: "sticker") {
            favoriteStickers = ChatFavoriteStickerStore.updateMediaId(stickerId: sticker.id, mediaId: newId)
        }
    }

    func importFavoriteSticker(raw: Data) -> Bool {
        guard let prepared = ChatImageCodec.prepareMedia(raw, forSticker: true) else { return false }
        favoriteStickers = ChatFavoriteStickerStore.addFromData(
            prepared.data, mime: prepared.mime, width: prepared.width, height: prepared.height
        )
        return true
    }

    func saveMessageAsSticker(_ message: ChatMessage) async -> Bool {
        guard let mid = message.mediaId, !mid.isEmpty else { return false }
        guard let data = await ChatMediaCache.shared.data(mediaId: mid, token: token), !data.isEmpty else { return false }
        let mime = message.mediaMime.isEmpty ? ChatImageCodec.detectMime(data) : message.mediaMime
        let (w, h) = (message.mediaWidth > 0 && message.mediaHeight > 0)
            ? (message.mediaWidth, message.mediaHeight)
            : ChatImageCodec.imagePixelSize(data)
        favoriteStickers = ChatFavoriteStickerStore.addFromData(data, mime: mime, width: w, height: h, mediaId: mid)
        return true
    }

    func removeFavoriteSticker(_ sticker: ChatFavoriteSticker) {
        favoriteStickers = ChatFavoriteStickerStore.remove(stickerId: sticker.id)
    }

    @discardableResult
    private func performSend(text: String, msgType: String, mediaId: String?, replyToId: Int64?) async -> Bool {
        guard !sending else { return false }
        sending = true
        actionError = nil
        defer { sending = false }
        do {
            let msg = try await ChatAPI.shared.sendMessage(
                token: token, text: text, clientId: UUID().uuidString, replyToId: replyToId, msgType: msgType, mediaId: mediaId
            )
            merge([msg])
            return true
        } catch {
            actionError = handle(error)
            return false
        }
    }

    private func performEdit(_ target: ChatMessage, text: String) async {
        guard !sending else { return }
        sending = true
        actionError = nil
        defer { sending = false }
        do {
            let msg = try await ChatAPI.shared.editMessage(token: token, messageId: target.id, text: text)
            merge([msg])
            editingTarget = nil
            input = ""
        } catch {
            actionError = handle(error)
        }
    }

    // MARK: - 回复 / 编辑 / 撤回 / 表情回应

    func beginReply(_ m: ChatMessage) {
        guard !m.recalled else { return }
        editingTarget = nil
        replyTarget = m
        actionError = nil
    }

    func cancelReply() { replyTarget = nil }

    func beginEdit(_ m: ChatMessage) {
        guard canEdit(m) else { return }
        replyTarget = nil
        editingTarget = m
        input = String(m.text.prefix(Self.maxMessageLength))
        actionError = nil
    }

    func cancelEdit() {
        editingTarget = nil
        input = ""
    }

    func recall(_ m: ChatMessage) async {
        guard canRecall(m) else {
            actionError = "只能撤回自己的消息"
            return
        }
        actionError = nil
        do {
            let updated = try await ChatAPI.shared.recallMessage(token: token, messageId: m.id)
            merge([updated])
            if editingTarget?.id == m.id { cancelEdit() }
            if replyTarget?.id == m.id { replyTarget = nil }
        } catch {
            actionError = handle(error)
        }
    }

    func toggleReaction(_ m: ChatMessage, emoji: String) async {
        guard !m.recalled else { return }
        actionError = nil
        do {
            let updated = try await ChatAPI.shared.toggleReaction(token: token, messageId: m.id, emoji: emoji)
            merge([updated])
        } catch {
            actionError = handle(error)
        }
    }

    // MARK: - 个人资料 / 退出

    /// 返回 nil 表示成功，否则为错误文案。
    func updateNickname(_ raw: String) async -> String? {
        let nickname = raw.trimmed
        guard !nickname.isEmpty, nickname.count <= Self.maxNicknameLength else {
            return "昵称需为 1 至 16 个字"
        }
        guard !Self.containsControl(nickname) else { return "昵称包含不可用字符" }
        do {
            let user = try await ChatAPI.shared.updateNickname(token: token, nickname: nickname)
            me = user
            onMeUpdated?(user)
            return nil
        } catch {
            return handle(error)
        }
    }

    func updateAvatar(_ dataURL: String) async -> String? {
        do {
            let user = try await ChatAPI.shared.updateAvatar(token: token, avatarDataURL: dataURL)
            me = user
            profiles[user.id] = user
            cacheAvatar(for: user)
            onMeUpdated?(user)
            return nil
        } catch {
            return handle(error)
        }
    }

    func leaveChat() async {
        if !token.isEmpty { await ChatAPI.shared.logout(token: token) }
        stop()
    }

    static func containsControl(_ text: String) -> Bool {
        text.unicodeScalars.contains { scalar in
            let v = scalar.value
            return (v < 0x20 && v != 0x0A && v != 0x09) || v == 0x7F
        }
    }
}
