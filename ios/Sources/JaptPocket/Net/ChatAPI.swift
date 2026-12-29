import Foundation
import CryptoKit
import Security

// MARK: - 错误

enum ChatError: Error, LocalizedError, Equatable {
    case authExpired(String)
    case server(String)
    case network(String)

    var message: String {
        switch self {
        case .authExpired(let m), .server(let m), .network(let m): return m
        }
    }
    var errorDescription: String? { message }
    var isAuthExpired: Bool {
        if case .authExpired = self { return true }
        return false
    }
}

// MARK: - 聊天服务入口（与 Android ChatEndpoint.kt 相同的运行时解码）

enum ChatConfig {
    /// 运行时解码出的聊天服务主机（不在源码/日志中直接写出地址）。
    static let host: String = decodeEndpoint()
    static let baseURL: URL = URL(string: "https://\(host)")!
    /// 自签叶子证书 DER 的 SHA-256（Base64），只信任这一张证书。
    static let pinnedCertSHA256Base64 = "0PW15NF+IRMRKu/52CRAFaBxFeYIxcb2PhU20+RPG4I="

    private static let seedA: UInt32 = 0x6D2B79F5
    private static let seedB: UInt32 = 0x9E3779B9          // -1640531527
    private static let seedC: UInt32 = 0x85EBCA6B          // -2048144789
    private static let encoded: [UInt32] = [172, 110, 16, 118, 138, 119, 25, 134, 17, 36, 103, 242, 175, 160]

    static func decodeEndpoint() -> String {
        var bytes: [UInt8] = []
        var rolling: UInt32 = 0
        for (index, item) in encoded.enumerated() {
            let i = UInt32(index)
            var word = seedB ^ ((i + 1) &* seedC)
            word = word ^ (word << 13)
            word = word ^ (word >> 17)
            word = word ^ (word << 5)
            let mask = (word ^ seedA) & 0xFF
            rolling = (rolling &* 31 &+ 17) & 0xFF
            let value = item ^ ((i &* 73 &+ 0x5A) & 0xFF)
            let byte = ((value &- rolling) & 0xFF) ^ mask
            bytes.append(UInt8(byte & 0xFF))
        }
        return String(bytes: bytes, encoding: .utf8) ?? ""
    }
}

// MARK: - 固定证书指纹的 URLSession

final class ChatHTTP: NSObject, URLSessionDelegate {
    static let shared = ChatHTTP()

    private var session: URLSession!
    private let pinnedDigest: Data = Data(base64Encoded: ChatConfig.pinnedCertSHA256Base64) ?? Data()

    private override init() {
        super.init()
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 15
        config.timeoutIntervalForResource = 40
        config.httpShouldSetCookies = false
        config.httpCookieAcceptPolicy = .never
        config.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        config.urlCache = nil
        config.waitsForConnectivity = false
        session = URLSession(configuration: config, delegate: self, delegateQueue: nil)
    }

    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        do {
            let (data, response) = try await session.data(for: request)
            guard let http = response as? HTTPURLResponse else {
                throw ChatError.network("聊天服务器返回异常，请稍后重试")
            }
            return (data, http)
        } catch let e as ChatError {
            throw e
        } catch let e as URLError {
            if e.code == .timedOut { throw ChatError.network("连接聊天服务器超时，请稍后重试") }
            if e.code == .serverCertificateUntrusted || e.code == .serverCertificateHasBadDate || e.code == .serverCertificateNotYetValid || e.code == .secureConnectionFailed {
                throw ChatError.network("聊天服务器安全校验未通过，请稍后重试")
            }
            throw ChatError.network("连接聊天服务器失败，请检查网络后重试")
        } catch {
            throw ChatError.network("连接聊天服务器失败，请检查网络后重试")
        }
    }

    // MARK: 证书固定：只信任指纹匹配的自签叶子证书

    func urlSession(
        _ session: URLSession,
        didReceive challenge: URLAuthenticationChallenge,
        completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
              let trust = challenge.protectionSpace.serverTrust else {
            completionHandler(.performDefaultHandling, nil)
            return
        }
        guard let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate],
              let leaf = chain.first else {
            completionHandler(.cancelAuthenticationChallenge, nil)
            return
        }
        let der = SecCertificateCopyData(leaf) as Data
        let digest = Data(SHA256.hash(data: der))
        guard !pinnedDigest.isEmpty, digest == pinnedDigest else {
            completionHandler(.cancelAuthenticationChallenge, nil)
            return
        }
        completionHandler(.useCredential, URLCredential(trust: trust))
    }
}

// MARK: - 响应信封协议

protocol ChatEnvelopeResponse: Decodable {
    var ok: Bool { get }
    var error: String? { get }
}

extension ChatAccessResponse: ChatEnvelopeResponse {}
extension ChatLoginResponse: ChatEnvelopeResponse {}
extension ChatMessagesResponse: ChatEnvelopeResponse {}
extension ChatSendResponse: ChatEnvelopeResponse {}
extension ChatUserResponse: ChatEnvelopeResponse {}
extension ChatUsersResponse: ChatEnvelopeResponse {}
extension ChatMediaUploadResponse: ChatEnvelopeResponse {}
extension ChatOKResponse: ChatEnvelopeResponse {}
extension ServerAnnouncementsResponse: ChatEnvelopeResponse {}
extension ServerExamClassesResponse: ChatEnvelopeResponse {}
extension ServerExamQueryResponse: ChatEnvelopeResponse {}

// MARK: - 聊天 API

struct ChatAPI {
    static let shared = ChatAPI()

    private let http = ChatHTTP.shared

    // MARK: 通道申请 / 进入

    func applyAccess(studentId: String, deviceId: String, casTicket: String) async throws -> ChatAccessResponse {
        let req = try makeJSONRequest("POST", "/api/v1/chat/access/apply", json: [
            "studentId": studentId, "deviceId": deviceId, "casTicket": casTicket,
        ])
        return try await send(ChatAccessResponse.self, req)
    }

    func accessStatus(studentId: String, deviceId: String, casTicket: String) async throws -> ChatAccessResponse {
        let req = try makeJSONRequest("POST", "/api/v1/chat/access/status", json: [
            "studentId": studentId, "deviceId": deviceId, "casTicket": casTicket,
        ])
        return try await send(ChatAccessResponse.self, req)
    }

    func enterAccess(studentId: String, deviceId: String, casTicket: String) async throws -> ChatLoginResponse {
        let req = try makeJSONRequest("POST", "/api/v1/chat/access/enter", json: [
            "studentId": studentId, "deviceId": deviceId, "casTicket": casTicket,
        ])
        return try await send(ChatLoginResponse.self, req)
    }

    // MARK: 消息

    func listMessages(token: String, afterRevision: Int64?, limit: Int) async throws -> ChatMessagesResponse {
        var items: [URLQueryItem] = []
        if let afterRevision { items.append(URLQueryItem(name: "after", value: String(afterRevision))) }
        items.append(URLQueryItem(name: "limit", value: String(min(max(limit, 1), 100))))
        let req = try makeRequest("GET", "/api/v1/chat/messages", query: items, token: token)
        return try await send(ChatMessagesResponse.self, req)
    }

    func sendMessage(token: String, text: String, clientId: String, replyToId: Int64? = nil, msgType: String = "text", mediaId: String? = nil) async throws -> ChatMessage {
        var json: [String: Any] = ["text": text, "clientId": clientId, "msgType": msgType]
        if let replyToId { json["replyToId"] = replyToId }
        if let mediaId, !mediaId.isEmpty { json["mediaId"] = mediaId }
        let req = try makeJSONRequest("POST", "/api/v1/chat/messages", token: token, json: json)
        let resp = try await send(ChatSendResponse.self, req)
        guard let message = resp.message else { throw ChatError.server("消息发送失败，请重试") }
        return message
    }

    func recallMessage(token: String, messageId: Int64) async throws -> ChatMessage {
        let req = try makeRequest("POST", "/api/v1/chat/messages/\(messageId)/recall", token: token, emptyBody: true)
        let resp = try await send(ChatSendResponse.self, req)
        guard let message = resp.message else { throw ChatError.server("消息撤回失败，请重试") }
        return message
    }

    func editMessage(token: String, messageId: Int64, text: String) async throws -> ChatMessage {
        let req = try makeJSONRequest("POST", "/api/v1/chat/messages/\(messageId)/edit", token: token, json: ["text": text])
        let resp = try await send(ChatSendResponse.self, req)
        guard let message = resp.message else { throw ChatError.server("消息编辑失败，请重试") }
        return message
    }

    func toggleReaction(token: String, messageId: Int64, emoji: String) async throws -> ChatMessage {
        let req = try makeJSONRequest("POST", "/api/v1/chat/messages/\(messageId)/reactions", token: token, json: ["emoji": emoji])
        let resp = try await send(ChatSendResponse.self, req)
        guard let message = resp.message else { throw ChatError.server("表情回应失败，请重试") }
        return message
    }

    // MARK: 媒体

    func uploadMedia(token: String, data: Data, mime: String, width: Int, height: Int, kind: String) async throws -> ChatMediaInfo {
        let url = makeURL("/api/v1/chat/media")
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = 36
        req.httpBody = data
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        req.setValue(mime, forHTTPHeaderField: "Content-Type")
        req.setValue(kind, forHTTPHeaderField: "X-Media-Kind")
        req.setValue(String(max(width, 0)), forHTTPHeaderField: "X-Media-Width")
        req.setValue(String(max(height, 0)), forHTTPHeaderField: "X-Media-Height")
        let resp = try await send(ChatMediaUploadResponse.self, req)
        guard let media = resp.media, !media.id.isEmpty else { throw ChatError.server("图片上传失败，请重试") }
        return media
    }

    func downloadMedia(token: String, mediaId: String) async throws -> (data: Data, mime: String) {
        let req = try makeRequest("GET", "/api/v1/chat/media/\(mediaId)", token: token)
        let (data, http) = try await http.data(for: req)
        guard (200..<300).contains(http.statusCode), !data.isEmpty else {
            let err = (try? JSONDecoder().decode(ChatOKResponse.self, from: data))?.error?.trimmed
            if http.statusCode == 401 {
                throw ChatError.authExpired(err?.isEmpty == false ? err! : "聊天登录状态已失效，请重新开启聊天室")
            }
            throw ChatError.server(err?.isEmpty == false ? err! : (http.statusCode == 404 ? "图片不存在或已过期" : "图片加载失败"))
        }
        let rawMime = (http.value(forHTTPHeaderField: "Content-Type") ?? "").components(separatedBy: ";").first?.trimmed.lowercased() ?? ""
        let mime = rawMime.hasPrefix("image/") ? rawMime : "image/jpeg"
        return (data, mime)
    }

    // MARK: 个人资料

    func updateNickname(token: String, nickname: String) async throws -> ChatUser {
        let req = try makeJSONRequest("PATCH", "/api/v1/chat/me", token: token, json: ["nickname": nickname])
        let resp = try await send(ChatUserResponse.self, req)
        guard let user = resp.user else { throw ChatError.server("昵称修改失败，请重试") }
        return user
    }

    func updateAvatar(token: String, avatarDataURL: String) async throws -> ChatUser {
        let req = try makeJSONRequest("PATCH", "/api/v1/chat/me", token: token, json: ["avatar": avatarDataURL])
        let resp = try await send(ChatUserResponse.self, req)
        guard let user = resp.user else { throw ChatError.server("头像修改失败，请重试") }
        return user
    }

    func listUsers(token: String, userIds: Set<String>) async throws -> [ChatUser] {
        let ids = userIds.map { $0.trimmed }.filter { !$0.isEmpty }.sorted()
        guard !ids.isEmpty else { return [] }
        let req = try makeRequest("GET", "/api/v1/chat/users", query: [URLQueryItem(name: "ids", value: ids.joined(separator: ","))], token: token)
        let resp = try await send(ChatUsersResponse.self, req)
        return resp.users
    }

    // MARK: 服务端公告与考试安排（无需聊天登录）

    func fetchActiveAnnouncements() async throws -> [ServerAnnouncement] {
        let req = try makeRequest("GET", "/api/v1/announcements/active")
        let resp = try await send(ServerAnnouncementsResponse.self, req)
        return resp.announcements.filter { $0.id > 0 && $0.active && !$0.title.trimmed.isEmpty && !$0.content.trimmed.isEmpty }
    }

    func fetchControlPlaneRaw(ifNoneMatch: String? = nil) async throws -> ControlPlaneRawHTTPResponse {
        var req = try makeRequest("GET", "/api/v1/config/control-plane")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        if let etag = ifNoneMatch, !etag.isEmpty {
            req.setValue(etag, forHTTPHeaderField: "If-None-Match")
        }
        let (data, http) = try await http.data(for: req)
        let etag = http.value(forHTTPHeaderField: "ETag")
        if http.statusCode == 304 {
            return ControlPlaneRawHTTPResponse(statusCode: 304, data: nil, etag: etag)
        }
        return ControlPlaneRawHTTPResponse(
            statusCode: http.statusCode,
            data: http.statusCode == 200 ? data : nil,
            etag: etag
        )
    }

    func listServerExamClasses(query: String = "") async throws -> ServerExamClassesResponse {
        var items: [URLQueryItem] = []
        let q = query.trimmed
        if !q.isEmpty { items.append(URLQueryItem(name: "q", value: q)) }
        let req = try makeRequest("GET", "/api/v1/exams/classes", query: items)
        return try await send(ServerExamClassesResponse.self, req)
    }

    func queryServerExams(className: String, studentId: String = "") async throws -> ServerExamQueryResponse {
        var items: [URLQueryItem] = [URLQueryItem(name: "className", value: className.trimmed)]
        let sid = studentId.trimmed
        if !sid.isEmpty { items.append(URLQueryItem(name: "studentId", value: sid)) }
        let req = try makeRequest("GET", "/api/v1/exams/query", query: items)
        return try await send(ServerExamQueryResponse.self, req)
    }

    /// 注销聊天会话（尽力而为）。
    func logout(token: String) async {
        guard let req = try? makeRequest("POST", "/api/v1/chat/logout", token: token, emptyBody: true) else { return }
        _ = try? await http.data(for: req)
    }

    // MARK: - 请求构造与解析

    private func makeURL(_ path: String, query: [URLQueryItem] = []) -> URL {
        var comps = URLComponents(url: ChatConfig.baseURL, resolvingAgainstBaseURL: false)!
        comps.path = path
        if !query.isEmpty { comps.queryItems = query }
        return comps.url!
    }

    private func makeRequest(_ method: String, _ path: String, query: [URLQueryItem] = [], token: String? = nil,
                             json: [String: Any]? = nil, emptyBody: Bool = false) throws -> URLRequest {
        let url = makeURL(path, query: query)
        var req = URLRequest(url: url)
        req.httpMethod = method
        req.timeoutInterval = 15
        req.setValue("application/json, text/plain, */*", forHTTPHeaderField: "Accept")
        if let token { req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        if let json {
            req.httpBody = try JSONSerialization.data(withJSONObject: json, options: [])
            req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        } else if emptyBody {
            req.httpBody = Data()
        }
        return req
    }

    private func makeJSONRequest(_ method: String, _ path: String, token: String? = nil, json: [String: Any]) throws -> URLRequest {
        try makeRequest(method, path, token: token, json: json)
    }

    private func send<T: ChatEnvelopeResponse>(_ type: T.Type, _ request: URLRequest) async throws -> T {
        let (data, http) = try await http.data(for: request)
        let decoder = JSONDecoder()
        if let payload = try? decoder.decode(T.self, from: data) {
            if !(200..<300).contains(http.statusCode) || !payload.ok {
                let msg = (payload.error ?? "").trimmed
                if http.statusCode == 401 {
                    throw ChatError.authExpired(msg.isEmpty ? "聊天登录状态已失效，请重新开启聊天室" : msg)
                }
                throw ChatError.server(msg.isEmpty ? fallbackMessage(http.statusCode) : msg)
            }
            return payload
        }
        let errText = ((try? decoder.decode(ChatOKResponse.self, from: data))?.error ?? "").trimmed
        if http.statusCode == 401 {
            throw ChatError.authExpired(errText.isEmpty ? "聊天登录状态已失效，请重新开启聊天室" : errText)
        }
        if !(200..<300).contains(http.statusCode) {
            throw ChatError.server(errText.isEmpty ? fallbackMessage(http.statusCode) : errText)
        }
        throw ChatError.server(errText.isEmpty ? "聊天服务器返回的数据无法识别" : errText)
    }

    private func fallbackMessage(_ code: Int) -> String {
        switch code {
        case 401: return "聊天登录状态已失效，请重新开启聊天室"
        case 413: return "消息内容过长"
        case 429: return "请求过于频繁，请稍后再试"
        default: return "聊天服务器暂时不可用，请稍后重试"
        }
    }
}

// MARK: - 媒体二级缓存（内存 NSCache + Caches/chat_media 磁盘）

final class ChatMediaCache {
    static let shared = ChatMediaCache()
    private let cache = NSCache<NSString, NSData>()
    private let diskDir: URL = {
        let base = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        let dir = base.appendingPathComponent("chat_media", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }()

    private init() {
        cache.countLimit = 100
        cache.totalCostLimit = 28 * 1024 * 1024
    }

    func cachedData(mediaId: String) -> Data? {
        if let mem = cache.object(forKey: mediaId as NSString) as Data? { return mem }
        let file = diskDir.appendingPathComponent(safeFileName(mediaId))
        guard let disk = try? Data(contentsOf: file), !disk.isEmpty else { return nil }
        cache.setObject(disk as NSData, forKey: mediaId as NSString, cost: disk.count)
        return disk
    }

    /// 上传成功后直接写入内存与磁盘缓存，避免立即再下载一遍。
    func store(_ data: Data, mediaId: String) {
        guard !mediaId.isEmpty, !data.isEmpty else { return }
        cache.setObject(data as NSData, forKey: mediaId as NSString, cost: data.count)
        let file = diskDir.appendingPathComponent(safeFileName(mediaId))
        try? data.write(to: file, options: .atomic)
    }

    func data(mediaId: String, token: String) async -> Data? {
        if let cached = cachedData(mediaId: mediaId) { return cached }
        guard let result = try? await ChatAPI.shared.downloadMedia(token: token, mediaId: mediaId) else { return nil }
        store(result.data, mediaId: mediaId)
        return result.data
    }

    private func safeFileName(_ mediaId: String) -> String {
        let clean = mediaId.filter { $0.isLetter || $0.isNumber || $0 == "_" || $0 == "-" }
        return clean.isEmpty ? "media.bin" : "\(clean).bin"
    }
}
