import Foundation

// MARK: - 聊天模型（与 Android 端 domain/chat/ChatModels.kt、data/chat/ChatModels.kt 对齐）

struct ChatUser: Codable, Hashable, Identifiable {
    var id: String = ""
    var nickname: String = ""
    var avatar: String = ""
    var avatarVersion: Int = 0
    var mutedUntil: Int64 = 0

    init(id: String = "", nickname: String = "", avatar: String = "", avatarVersion: Int = 0, mutedUntil: Int64 = 0) {
        self.id = id
        self.nickname = nickname
        self.avatar = avatar
        self.avatarVersion = avatarVersion
        self.mutedUntil = mutedUntil
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        nickname = try c.decodeIfPresent(String.self, forKey: .nickname) ?? ""
        avatar = try c.decodeIfPresent(String.self, forKey: .avatar) ?? ""
        avatarVersion = try c.decodeIfPresent(Int.self, forKey: .avatarVersion) ?? 0
        mutedUntil = try c.decodeIfPresent(Int64.self, forKey: .mutedUntil) ?? 0
    }
}

struct ChatReplyPreview: Codable, Hashable {
    var id: Int64
    var senderName: String = ""
    var text: String = ""

    init(id: Int64, senderName: String = "", text: String = "") {
        self.id = id
        self.senderName = senderName
        self.text = text
    }
}

struct ChatReaction: Codable, Hashable {
    var emoji: String
    var count: Int = 1
    var me: Bool = false

    init(emoji: String, count: Int = 1, me: Bool = false) {
        self.emoji = emoji
        self.count = count
        self.me = me
    }
}

struct ChatPinnedMessage: Codable, Hashable {
    var id: Int64 = 0
    var senderName: String = ""
    var text: String = ""
}

struct ChatMessage: Codable, Hashable, Identifiable {
    var id: Int64 = 0
    var senderId: String = ""
    var senderName: String = ""
    var text: String = ""
    var sentAt: Int64 = 0
    var revision: Int64 = 0
    var recalled: Bool = false
    var recalledAt: Int64? = nil
    var recalledBy: String? = nil
    var senderAvatarVersion: Int = 0
    var replyTo: ChatReplyPreview? = nil
    var editedAt: Int64? = nil
    var reactions: [ChatReaction] = []
    var msgType: String = "text"
    var mediaId: String? = nil
    var mediaMime: String = ""
    var mediaWidth: Int = 0
    var mediaHeight: Int = 0

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(Int64.self, forKey: .id) ?? 0
        senderId = try c.decodeIfPresent(String.self, forKey: .senderId) ?? ""
        senderName = try c.decodeIfPresent(String.self, forKey: .senderName) ?? ""
        text = try c.decodeIfPresent(String.self, forKey: .text) ?? ""
        sentAt = try c.decodeIfPresent(Int64.self, forKey: .sentAt) ?? 0
        revision = try c.decodeIfPresent(Int64.self, forKey: .revision) ?? 0
        recalled = try c.decodeIfPresent(Bool.self, forKey: .recalled) ?? false
        recalledAt = try c.decodeIfPresent(Int64.self, forKey: .recalledAt)
        recalledBy = try c.decodeIfPresent(String.self, forKey: .recalledBy)
        senderAvatarVersion = try c.decodeIfPresent(Int.self, forKey: .senderAvatarVersion) ?? 0
        replyTo = try c.decodeIfPresent(ChatReplyPreview.self, forKey: .replyTo)
        editedAt = try c.decodeIfPresent(Int64.self, forKey: .editedAt)
        reactions = try c.decodeIfPresent([ChatReaction].self, forKey: .reactions) ?? []
        msgType = try c.decodeIfPresent(String.self, forKey: .msgType) ?? "text"
        mediaId = try c.decodeIfPresent(String.self, forKey: .mediaId)
        mediaMime = try c.decodeIfPresent(String.self, forKey: .mediaMime) ?? ""
        mediaWidth = try c.decodeIfPresent(Int.self, forKey: .mediaWidth) ?? 0
        mediaHeight = try c.decodeIfPresent(Int.self, forKey: .mediaHeight) ?? 0
    }

    init(id: Int64, senderId: String, senderName: String, text: String, sentAt: Int64, revision: Int64 = 0, recalled: Bool = false,
         replyTo: ChatReplyPreview? = nil, editedAt: Int64? = nil, reactions: [ChatReaction] = [], msgType: String = "text",
         mediaId: String? = nil, mediaMime: String = "", mediaWidth: Int = 0, mediaHeight: Int = 0) {
        self.id = id
        self.senderId = senderId
        self.senderName = senderName
        self.text = text
        self.sentAt = sentAt
        self.revision = revision
        self.recalled = recalled
        self.replyTo = replyTo
        self.editedAt = editedAt
        self.reactions = reactions
        self.msgType = msgType
        self.mediaId = mediaId
        self.mediaMime = mediaMime
        self.mediaWidth = mediaWidth
        self.mediaHeight = mediaHeight
    }

    var isImageLike: Bool { msgType == "image" || msgType == "sticker" }
    var isEmojiSticker: Bool { msgType == "emoji_sticker" }
    var isText: Bool { msgType == "text" }
}

// MARK: - 接口响应

struct ChatAccessApplication: Codable, Hashable {
    var id: Int64 = 0
    var studentId: String = ""
    var status: String = "none"
    var createdAt: Int64 = 0
    var updatedAt: Int64 = 0
    var reviewedAt: Int64? = nil
    var reviewedBy: String? = nil
    var rejectReason: String? = nil
    var blacklisted: Bool = false

    enum CodingKeys: String, CodingKey {
        case id, status, blacklisted
        case studentId = "student_id"
        case createdAt = "created_at"
        case updatedAt = "updated_at"
        case reviewedAt = "reviewed_at"
        case reviewedBy = "reviewed_by"
        case rejectReason = "reject_reason"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(Int64.self, forKey: .id) ?? 0
        studentId = try c.decodeIfPresent(String.self, forKey: .studentId) ?? ""
        status = try c.decodeIfPresent(String.self, forKey: .status) ?? "none"
        createdAt = try c.decodeIfPresent(Int64.self, forKey: .createdAt) ?? 0
        updatedAt = try c.decodeIfPresent(Int64.self, forKey: .updatedAt) ?? 0
        reviewedAt = try c.decodeIfPresent(Int64.self, forKey: .reviewedAt)
        reviewedBy = try c.decodeIfPresent(String.self, forKey: .reviewedBy)
        rejectReason = try c.decodeIfPresent(String.self, forKey: .rejectReason)
        blacklisted = try c.decodeIfPresent(Bool.self, forKey: .blacklisted) ?? false
    }
}

enum ChatAccessStatus: String {
    case none, pending, approved, rejected, blacklisted

    var label: String {
        switch self {
        case .none: return "未申请"
        case .pending: return "待审核"
        case .approved: return "已通过"
        case .rejected: return "未通过"
        case .blacklisted: return "黑名单"
        }
    }
}

struct ChatAccessResponse: Decodable {
    var ok: Bool = false
    var status: String = "none"
    var canChat: Bool = false
    var message: String? = nil
    var application: ChatAccessApplication? = nil
    var error: String? = nil

    enum CodingKeys: String, CodingKey { case ok, status, canChat, message, application, error }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        ok = try c.decodeIfPresent(Bool.self, forKey: .ok) ?? false
        status = try c.decodeIfPresent(String.self, forKey: .status) ?? "none"
        canChat = try c.decodeIfPresent(Bool.self, forKey: .canChat) ?? false
        message = try c.decodeIfPresent(String.self, forKey: .message)
        application = try c.decodeIfPresent(ChatAccessApplication.self, forKey: .application)
        error = try c.decodeIfPresent(String.self, forKey: .error)
    }

    var accessStatus: ChatAccessStatus { ChatAccessStatus(rawValue: status.lowercased()) ?? .none }
    /// 只有服务端明确返回 approved + canChat 才是可进入状态。
    var approvedAndCanChat: Bool { accessStatus == .approved && canChat }
    var rejectReason: String? {
        if let r = application?.rejectReason?.trimmed, !r.isEmpty { return r }
        return nil
    }
}

struct ChatLoginResponse: Decodable {
    var ok: Bool = false
    var token: String? = nil
    var expiresAt: Int64 = 0
    var user: ChatUser? = nil
    var error: String? = nil

    enum CodingKeys: String, CodingKey { case ok, token, expiresAt, user, error }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        ok = try c.decodeIfPresent(Bool.self, forKey: .ok) ?? false
        token = try c.decodeIfPresent(String.self, forKey: .token)
        expiresAt = try c.decodeIfPresent(Int64.self, forKey: .expiresAt) ?? 0
        user = try c.decodeIfPresent(ChatUser.self, forKey: .user)
        error = try c.decodeIfPresent(String.self, forKey: .error)
    }
}

struct ChatMessagesResponse: Decodable {
    var ok: Bool = false
    var messages: [ChatMessage] = []
    var online: Int = 0
    var serverTime: Int64 = 0
    var me: ChatUser? = nil
    var resetEpoch: Int64 = 0
    var pinnedMessage: ChatPinnedMessage? = nil
    var error: String? = nil

    enum CodingKeys: String, CodingKey { case ok, messages, online, serverTime, me, resetEpoch, pinnedMessage, error }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        ok = try c.decodeIfPresent(Bool.self, forKey: .ok) ?? false
        messages = try c.decodeIfPresent([ChatMessage].self, forKey: .messages) ?? []
        online = try c.decodeIfPresent(Int.self, forKey: .online) ?? 0
        serverTime = try c.decodeIfPresent(Int64.self, forKey: .serverTime) ?? 0
        me = try c.decodeIfPresent(ChatUser.self, forKey: .me)
        resetEpoch = try c.decodeIfPresent(Int64.self, forKey: .resetEpoch) ?? 0
        pinnedMessage = try c.decodeIfPresent(ChatPinnedMessage.self, forKey: .pinnedMessage)
        error = try c.decodeIfPresent(String.self, forKey: .error)
    }
}

struct ChatSendResponse: Decodable {
    var ok: Bool = false
    var message: ChatMessage? = nil
    var error: String? = nil
}

struct ChatUserResponse: Decodable {
    var ok: Bool = false
    var user: ChatUser? = nil
    var error: String? = nil
}

struct ChatUsersResponse: Decodable {
    var ok: Bool = false
    var users: [ChatUser] = []
    var error: String? = nil
}

// MARK: - 服务端公告与考试安排模型（与 Android ChatClient / server/chat 对齐）

struct ServerAnnouncement: Codable, Hashable, Identifiable {
    var id: Int64 = 0
    var title: String = ""
    var content: String = ""
    var level: String = "info"
    var pinned: Bool = false
    var active: Bool = true
    var actionLabel: String = ""
    var actionUrl: String = ""
    var createdAt: Int64 = 0
    var updatedAt: Int64 = 0

    var versionKey: String { "\(id):\(updatedAt)" }
    var isImportant: Bool { level.lowercased() == "important" }
}

struct ServerAnnouncementsResponse: Decodable {
    var ok: Bool = false
    var serverTime: Int64 = 0
    var announcements: [ServerAnnouncement] = []
    var error: String? = nil
}

struct ServerExamBatch: Codable, Hashable {
    var id: Int64 = 0
    var term: String = ""
    var filename: String = ""
    var rowCount: Int = 0
    var classCount: Int = 0
    var uploadedBy: String = ""
    var uploadedAt: Int64 = 0
}

struct ServerExamClass: Codable, Hashable, Identifiable {
    var className: String = ""
    var classKey: String = ""
    var examCount: Int = 0
    var id: String { classKey.isEmpty ? className : classKey }
}

struct ServerExamEntry: Codable, Hashable, Identifiable {
    var sourceKey: String = ""
    var className: String = ""
    var classKey: String = ""
    var studentCount: String = ""
    var courseName: String = ""
    var teacher: String = ""
    var examDate: String = ""
    var weekNo: String = ""
    var weekday: String = ""
    var timeRange: String = ""
    var startTime: String = ""
    var roomPrimary: String = ""
    var roomSecondary: String = ""
    var location: String = ""
    var note: String = ""

    var id: String {
        if !sourceKey.isEmpty { return sourceKey }
        return "\(className)|\(courseName)|\(examDate)|\(timeRange)"
    }

    var displayLocation: String {
        if !location.trimmed.isEmpty { return location.trimmed }
        return [roomPrimary.trimmed, roomSecondary.trimmed].filter { !$0.isEmpty }.joined(separator: " / ")
    }

    var displayTime: String {
        let tr = timeRange.trimmed
        return tr.isEmpty ? startTime.trimmed : tr
    }
}

struct ServerExamClassesResponse: Decodable {
    var ok: Bool = false
    var batch: ServerExamBatch? = nil
    var classes: [ServerExamClass] = []
    var error: String? = nil
}

struct ServerExamQueryResponse: Decodable {
    var ok: Bool = false
    var batch: ServerExamBatch? = nil
    var requestedClassName: String = ""
    var matchedClassName: String = ""
    var matchedClassKey: String = ""
    var matchedByStudentId: Bool = false
    var exams: [ServerExamEntry] = []
    var error: String? = nil
}

struct ChatMediaInfo: Codable, Hashable {
    var id: String = ""
    var mime: String = ""
    var sizeBytes: Int = 0
    var width: Int = 0
    var height: Int = 0
    var kind: String = "image"
}

struct ChatMediaUploadResponse: Decodable {
    var ok: Bool = false
    var media: ChatMediaInfo? = nil
    var error: String? = nil
}

struct ChatOKResponse: Decodable {
    var ok: Bool = false
    var error: String? = nil
}

// MARK: - 本机会话（Keychain 保存）

struct ChatStoredSession: Codable, Equatable {
    var token: String
    var userId: String
    var studentId: String
    var nickname: String
    var deviceId: String
}

enum ChatSessionStore {
    static let service = "com.japt.pocket.ios.chat"
    static let account = "session.v1"
    static let fallbackName = "chat-session.secure.json"

    static func save(_ session: ChatStoredSession) {
        guard let data = try? JSONEncoder().encode(session) else { return }
        if KeychainStore.save(data, service: service, account: account) {
            DiskStore.delete(name: fallbackName)
        } else {
            DiskStore.writeRaw(data, name: fallbackName)
        }
    }

    static func load() -> ChatStoredSession? {
        let data: Data?
        if let d = KeychainStore.load(service: service, account: account) {
            data = d
        } else {
            data = DiskStore.readRaw(name: fallbackName)
        }
        guard let d = data else { return nil }
        return try? JSONDecoder().decode(ChatStoredSession.self, from: d)
    }

    static func clear() {
        KeychainStore.delete(service: service, account: account)
        DiskStore.delete(name: fallbackName)
    }
}
