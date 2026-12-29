import Foundation
import CryptoKit

// MARK: - 异步互斥（串行执行门户请求）

/// 异步互斥锁：门户的 `customsid` 由服务端轮换，并发请求会用同一旧 Cookie 发出导致随机 401/500，
/// 因此同一门户会话的请求必须串行（对齐 Android 端 PortalClient 的 requestMutex）。
final class AsyncMutex {
    private let lock = NSLock()
    private var busy = false
    private var waiters: [CheckedContinuation<Void, Never>] = []

    func acquire() async {
        await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
            lock.lock()
            if !busy {
                busy = true
                lock.unlock()
                cont.resume()
            } else {
                waiters.append(cont)
                lock.unlock()
            }
        }
    }

    func release() {
        lock.lock()
        if waiters.isEmpty {
            busy = false
            lock.unlock()
        } else {
            let next = waiters.removeFirst()
            lock.unlock()
            next.resume()
        }
    }
}

// MARK: - 门户跳转判定（对齐 core/network/PortalWire.kt 与 CasLocation.kt）

enum PortalWire {
    static let illegalJumpPath = "/ng/illegal-jump"
    static let casLocationHints = ["lyuapServer/login", "/cas/login", "cas.japt.com.cn"]

    static func looksLikeIllegalJump(_ location: String?) -> Bool {
        guard let loc = location, !loc.trimmed.isEmpty else { return false }
        return loc.lowercased().contains(illegalJumpPath)
    }

    static func looksLikeCasLogin(_ location: String?) -> Bool {
        guard let loc = location, !loc.trimmed.isEmpty else { return false }
        let lower = loc.lowercased()
        return casLocationHints.contains { lower.contains($0.lowercased()) }
    }

    /// 从 CAS 登录地址的 `service=` 参数还原业务 service（先保护 `+`，再整体解码）。
    static func casServiceFrom(_ location: String?) -> String? {
        guard let rawLoc = location?.trimmed, !rawLoc.isEmpty, looksLikeCasLogin(rawLoc) else { return nil }
        let lower = rawLoc.lowercased()
        guard let range = lower.range(of: "service=") else { return nil }
        let rest = String(rawLoc[range.upperBound...])
        let cut = rest.split(separator: "&", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? rest
        let beforeHash = cut.split(separator: "#", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? cut
        if beforeHash.trimmed.isEmpty { return nil }
        let protected = beforeHash.replacingOccurrences(of: "+", with: "%2B")
        return protected.removingPercentEncoding ?? beforeHash
    }

    static func isGatewayRejection(_ location: String?) -> Bool { looksLikeIllegalJump(location) }

    static func appendCasTicket(_ url: String, _ ticket: String) -> String {
        let sep = url.contains("?") ? "&" : "?"
        return url + sep + "ticket=" + ticket
    }

    static func describeLocation(_ location: String?) -> String {
        guard let loc = location, !loc.trimmed.isEmpty else { return "302（未给出 Location）" }
        if looksLikeIllegalJump(loc) { return "被门户网关判为「非法跳转」" }
        if looksLikeCasLogin(loc) { return "被送回统一认证登录页（未登录/会话失效）" }
        if loc.lowercased().contains("/shiro-cas") { return "回到门户 SSO 入口" }
        return String(loc.prefix(140))
    }
}

// MARK: - 门户客户端

/// 智慧门户（联奕 UPP，`http://zhjz.japt.com.cn:14106`）HTTP 客户端，对齐 Android 端 data/portal/PortalClient.kt：
/// - CAS SSO 探测 → `requireServiceTicket(service)` → 带 ticket 导航建立门户会话
/// - `tryLoginUserInfo` 表单取 `tokenId/userId/orgId`（必要时先经 `/en-processing/login` 网关换 token）
/// - 非导航请求统一带 `csrfTimestamp` + `csrfToken = md5("timestamp=…,key=lianyi2019")`、`X-Requested-With`、`Authorization`
/// - 每个响应下发新 `customsid` 使旧值失效：请求串行执行；GET / 幂等查询 POST 遇重登码或瞬时传输失败可重建会话重放一次；
///   写 POST 绝不自动重放
final class PortalClient {
    static let shared = PortalClient()
    static let reloginCode = 302
    static let gatewayAppId = "ly-upp"
    private static let gatewayKey = "lianyi2019"
    private static let acceptXHR = "application/json, text/plain, */*"
    private static let acceptHTML = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
    private static let userAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"

    struct Envelope {
        var success: Bool
        var message: String
        var statusCode: Int?
        var data: Any?
        var httpCode: Int = 200
    }

    enum Kind { case read, idempotentQueryPost, writePost }

    private final class RedirectBlocker: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }

    private struct RawResponse {
        let status: Int
        let location: String?
        let body: Data
        let url: URL?
    }

    private let requestLock = AsyncMutex()
    private let bootstrapLock = AsyncMutex()
    private let stateLock = NSLock()
    private let redirectBlocker = RedirectBlocker()
    private var session: URLSession

    private var bootstrapped = false
    private var syncedCasVersion = -1
    private var tokenId: String?
    private var userId: String?
    private var orgId: String?

    // 由 AppModel 注入（@MainActor 闭包，内部会 await 主线程）
    var casVersion: @MainActor () -> Int = { 0 }
    var accountEpoch: @MainActor () -> Int = { 0 }
    var serviceTicket: @MainActor (String) async throws -> String = { _ in
        throw AppError.reLogin("还没有连接统一身份认证，请先登录")
    }

    private init() {
        let blocker = RedirectBlocker()
        redirectBlockerHolder = blocker
        session = PortalClient.makeSession(delegate: blocker)
    }
    private var redirectBlockerHolder: RedirectBlocker?

    private static func makeSession(delegate: RedirectBlocker) -> URLSession {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 20
        cfg.timeoutIntervalForResource = 45
        cfg.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        cfg.urlCache = nil
        cfg.httpShouldSetCookies = true
        cfg.httpCookieAcceptPolicy = .always
        cfg.waitsForConnectivity = false
        return URLSession(configuration: cfg, delegate: delegate, delegateQueue: nil)
    }

    /// 清空门户 Cookie 会话与 tokenId（换号/退出/重登后调用）。
    func resetSession() {
        stateLock.lock()
        let old = session
        if let blocker = redirectBlockerHolder {
            session = PortalClient.makeSession(delegate: blocker)
        }
        bootstrapped = false
        syncedCasVersion = -1
        tokenId = nil
        userId = nil
        orgId = nil
        stateLock.unlock()
        old.invalidateAndCancel()
    }

    /// 当前已建立门户会话的用户 ID（供校园卡等业务查询使用）。
    func currentUserId() async throws -> String {
        await requestLock.acquire()
        defer { requestLock.release() }
        try await ensureBootstrap(force: false)
        stateLock.lock()
        let uid = userId ?? ""
        stateLock.unlock()
        return uid
    }

    // MARK: - 公共 API

    /// GET 查询（天然幂等）。
    func get(_ path: String, params: [(String, String)] = []) async throws -> Envelope {
        await requestLock.acquire()
        defer { requestLock.release() }
        return try await guarded(.read) {
            try await self.ensureBootstrap(force: false)
            let first = try await self.getOnce(path, params)
            if first.statusCode != PortalClient.reloginCode { return first }
            try await self.ensureBootstrap(force: true)
            return try await self.getOnce(path, params)
        }
    }

    /// JSON POST（可能产生副作用的写）：传输异常不重发，收到重登码也不自动重建会话重放请求体。
    func post(_ path: String, bodyJson: String = "{}") async throws -> Envelope {
        await requestLock.acquire()
        defer { requestLock.release() }
        return try await guarded(.writePost) {
            try await self.ensureBootstrap(force: false)
            return try await self.postJsonOnce(path, bodyJson)
        }
    }

    /// 以 POST 发送但服务端语义为幂等只读查询：允许在传输失败或重登后自动重放。
    func postQuery(_ path: String, bodyJson: String = "{}") async throws -> Envelope {
        await requestLock.acquire()
        defer { requestLock.release() }
        return try await guarded(.idempotentQueryPost) {
            try await self.ensureBootstrap(force: false)
            let first = try await self.postJsonOnce(path, bodyJson)
            if first.statusCode != PortalClient.reloginCode { return first }
            try await self.ensureBootstrap(force: true)
            return try await self.postJsonOnce(path, bodyJson)
        }
    }

    static func csrfToken(nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) -> String {
        let raw = "timestamp=\(nowMs),key=\(gatewayKey)"
        return Insecure.MD5.hash(data: Data(raw.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    // MARK: - 重试 / 账号代次守卫

    private func guarded<T>(_ kind: Kind, _ block: @escaping () async throws -> T) async throws -> T {
        let startEpoch = await accountEpoch()
        func ensureSameEpoch() async throws {
            if await accountEpoch() != startEpoch {
                throw AppError.reLogin("账号已切换，已忽略上一账号的门户请求结果")
            }
        }
        do {
            let result = try await block()
            try await ensureSameEpoch()
            return result
        } catch let e as AppError {
            try await ensureSameEpoch()
            throw e
        } catch {
            if error is CancellationError { throw error }
            let replayable = kind != .writePost
            let transient = PortalClient.isTransient(error)
            if await accountEpoch() != startEpoch { throw AppError.reLogin("账号已切换，已忽略上一账号的门户请求结果") }
            guard replayable, transient else {
                throw AppError.network("无法连接智慧门户：\(PortalClient.describe(error))")
            }
            resetSession()
            if await accountEpoch() != startEpoch { throw AppError.reLogin("账号已切换，已忽略上一账号的门户请求结果") }
            do {
                let retried = try await block()
                try await ensureSameEpoch()
                return retried
            } catch let e2 as AppError {
                try await ensureSameEpoch()
                throw e2
            } catch {
                if await accountEpoch() != startEpoch { throw AppError.reLogin("账号已切换，已忽略上一账号的门户请求结果") }
                throw AppError.network("无法连接智慧门户：自动重建门户会话重试仍失败（\(PortalClient.describe(error))）")
            }
        }
    }

    private static func isTransient(_ error: Error) -> Bool {
        guard let e = error as? URLError else { return false }
        switch e.code {
        case .timedOut, .networkConnectionLost, .cannotConnectToHost, .dnsLookupFailed,
             .notConnectedToInternet, .secureConnectionFailed, .cannotFindHost, .badServerResponse,
             .resourceUnavailable, .cannotLoadFromNetwork, .internationalRoamingOff, .dataNotAllowed:
            return true
        default:
            return false
        }
    }

    private static func describe(_ error: Error) -> String {
        if let e = error as? URLError {
            switch e.code {
            case .timedOut: return "连接超时，请稍后重试"
            case .notConnectedToInternet, .dataNotAllowed: return "当前无网络，请检查网络连接"
            case .cannotConnectToHost, .cannotFindHost, .dnsLookupFailed: return "无法连接服务器，请检查网络"
            case .networkConnectionLost: return "网络连接中断，请重试"
            default: return "网络异常（\(e.code.rawValue)）"
            }
        }
        return "网络异常，请重试"
    }

    // MARK: - 会话建立

    private func ensureBootstrap(force: Bool) async throws {
        let current = await casVersion()
        if bootstrapped && !force && syncedCasVersion == current { return }
        await bootstrapLock.acquire()
        defer { bootstrapLock.release() }
        let latest = await casVersion()
        if bootstrapped && !force && syncedCasVersion == latest { return }

        if force || syncedCasVersion != latest { resetSession() }

        let probe = try await probeOnce(url: SchoolConfig.portalSSOURL)
        if PortalWire.looksLikeCasLogin(probe.location) {
            let service = PortalWire.casServiceFrom(probe.location) ?? SchoolConfig.portalSSOURL
            let st = try await serviceTicket(service)
            let landed = try await navigate(url: PortalWire.appendCasTicket(service, st))
            if PortalWire.looksLikeCasLogin(landed.finalUrl) {
                throw AppError.reLogin("门户未接受统一认证票据，请重新登录统一身份认证")
            }
        }

        if let userInfo = try await fetchUserInfo(authorization: nil),
           applyUserInfo(userInfo, fallbackToken: nil, version: latest) {
            return
        }

        if let gatewayToken = await tryGatewayToken() {
            if let retry = try await fetchUserInfo(authorization: gatewayToken),
               applyUserInfo(retry, fallbackToken: gatewayToken, version: latest) {
                return
            }
        }
        throw AppError.reLogin("门户会话已失效，请重新登录统一身份认证")
    }

    private func fetchUserInfo(authorization: String?) async throws -> Any? {
        var headers = ["gatewayAppId": PortalClient.gatewayAppId]
        if let a = authorization, !a.trimmed.isEmpty { headers["Authorization"] = a }
        let env = try await postFormOnce("tryLoginUserInfo", headers: headers)
        return env.statusCode == PortalClient.reloginCode ? nil : env.data
    }

    @discardableResult
    private func applyUserInfo(_ login: Any, fallbackToken: String?, version: Int) -> Bool {
        guard let token = childString(login, "tokenId") ?? fallbackToken, !token.isEmpty else { return false }
        stateLock.lock()
        tokenId = token
        userId = childString(login, "userId") ?? ""
        orgId = childString(login, "orgId") ?? ""
        syncedCasVersion = version
        bootstrapped = true
        stateLock.unlock()
        return true
    }

    private func tryGatewayToken() async -> String? {
        let url = "\(SchoolConfig.portalOrigin)/en-processing/login?gatewayAppId=\(PortalClient.gatewayAppId)"
        guard let probe = try? await probeOnce(url: url, navigation: false, accept: PortalClient.acceptXHR,
                                               extraHeaders: ["gatewayAppId": PortalClient.gatewayAppId]) else { return nil }
        if PortalWire.isGatewayRejection(probe.location) { return nil }
        guard let env = try? parseEnvelope(probe.body) else { return nil }
        guard let token = childString(env.data, "data"), !token.isEmpty else { return nil }
        return token
    }

    /// 对齐 Kotlin `JsonElement.childString(key)`：标量直接取文本；对象取 `this[key]` 标量，否则递归同名 key；数组逐个尝试。
    private func childString(_ value: Any?, _ key: String) -> String? {
        if let s = JSONUtil.stringValue(value) { return s }
        if let d = value as? [String: Any] {
            if let v = d[key], let s = JSONUtil.stringValue(v) { return s }
            if let nested = d[key] { return childString(nested, key) }
            return nil
        }
        if let a = value as? [Any] {
            for el in a { if let r = childString(el, key) { return r } }
        }
        return nil
    }

    // MARK: - 底层 HTTP

    private func browserHeaders(navigation: Bool, accept: String, extra: [String: String] = [:]) -> [String: String] {
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        var h: [String: String] = [
            "User-Agent": PortalClient.userAgent,
            "Accept": accept,
            "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.8",
            "Referer": SchoolConfig.portalHome,
            "Upgrade-Insecure-Requests": "1",
            "Sec-Fetch-Dest": navigation ? "document" : "empty",
            "Sec-Fetch-Mode": navigation ? "navigate" : "cors",
            "Sec-Fetch-Site": navigation ? "none" : "same-origin",
        ]
        if !navigation {
            h["X-Requested-With"] = "XMLHttpRequest"
            h["csrfTimestamp"] = String(nowMs)
            h["csrfToken"] = PortalClient.csrfToken(nowMs: nowMs)
        }
        if let tid = tokenId {
            h["Authorization"] = tid
            h["loginUserId"] = userId ?? ""
            h["loginUserName"] = userId ?? ""
            h["loginUserOrgId"] = orgId ?? ""
        }
        for (k, v) in extra { h[k] = v }
        return h
    }

    private func buildUrl(_ path: String, _ params: [(String, String)] = []) -> URL {
        var comps = URLComponents()
        comps.scheme = "http"
        comps.host = "zhjz.japt.com.cn"
        comps.port = 14106
        var p = path
        while p.hasPrefix("/") { p.removeFirst() }
        comps.path = "/" + p
        var items = params.map { URLQueryItem(name: $0.0, value: $0.1) }
        items.append(URLQueryItem(name: "_t", value: String(Int64(Date().timeIntervalSince1970))))
        comps.queryItems = items
        return comps.url ?? URL(string: "http://zhjz.japt.com.cn:14106/")!
    }

    /// 单跳请求：不自动跟随 3xx（返回原始状态码与 Location），Cookie 由 URLSession 的临时存储自动收发。
    private func send(_ req: URLRequest) async throws -> RawResponse {
        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else { throw AppError.parse("智慧门户返回了非 HTTP 响应") }
        return RawResponse(status: http.statusCode, location: http.value(forHTTPHeaderField: "Location"), body: data, url: resp.url)
    }

    private func probeOnce(url: String, navigation: Bool = true, accept: String = acceptHTML,
                           extraHeaders: [String: String] = [:]) async throws -> RawResponse {
        guard let u = URL(string: url) else { throw AppError.parse("智慧门户地址无效") }
        var req = URLRequest(url: u)
        req.httpMethod = "GET"
        for (k, v) in browserHeaders(navigation: navigation, accept: accept, extra: extraHeaders) {
            req.setValue(v, forHTTPHeaderField: k)
        }
        return try await send(req)
    }

    /// 手动跟随重定向（GET 导航），返回最终 URL。
    private func navigate(url: String) async throws -> (code: Int, finalUrl: String) {
        guard var current = URL(string: url) else { throw AppError.parse("智慧门户地址无效") }
        var hops = 0
        while hops < 12 {
            hops += 1
            var req = URLRequest(url: current)
            req.httpMethod = "GET"
            for (k, v) in browserHeaders(navigation: true, accept: PortalClient.acceptHTML) {
                req.setValue(v, forHTTPHeaderField: k)
            }
            let r = try await send(req)
            if [301, 302, 303, 307, 308].contains(r.status), let loc = r.location, !loc.isEmpty {
                guard let next = URL(string: loc, relativeTo: current)?.absoluteURL else { break }
                current = next
                continue
            }
            return (r.status, current.absoluteString)
        }
        return (0, current.absoluteString)
    }

    private func getOnce(_ path: String, _ params: [(String, String)]) async throws -> Envelope {
        var req = URLRequest(url: buildUrl(path, params))
        req.httpMethod = "GET"
        for (k, v) in browserHeaders(navigation: false, accept: PortalClient.acceptXHR) {
            req.setValue(v, forHTTPHeaderField: k)
        }
        let r = try await send(req)
        var env = try parseEnvelope(r.body)
        env.httpCode = r.status
        return env
    }

    private func postJsonOnce(_ path: String, _ bodyJson: String) async throws -> Envelope {
        var req = URLRequest(url: buildUrl(path))
        req.httpMethod = "POST"
        for (k, v) in browserHeaders(navigation: false, accept: PortalClient.acceptXHR) {
            req.setValue(v, forHTTPHeaderField: k)
        }
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = Data(bodyJson.utf8)
        let r = try await send(req)
        var env = try parseEnvelope(r.body)
        env.httpCode = r.status
        return env
    }

    private func postFormOnce(_ path: String, headers: [String: String]) async throws -> Envelope {
        var req = URLRequest(url: buildUrl(path))
        req.httpMethod = "POST"
        for (k, v) in browserHeaders(navigation: false, accept: PortalClient.acceptXHR, extra: headers) {
            req.setValue(v, forHTTPHeaderField: k)
        }
        req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        req.httpBody = Data()
        let r = try await send(req)
        var env = try parseEnvelope(r.body)
        env.httpCode = r.status
        return env
    }

    private func parseEnvelope(_ data: Data) throws -> Envelope {
        let body = String(data: data, encoding: .utf8) ?? ""
        let trimmed = body.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.hasPrefix("<") {
            throw AppError.server(200, "门户返回了网页而不是数据（会话可能未建立）")
        }
        guard let root = JSONUtil.parse(data) as? [String: Any] else {
            return Envelope(success: false, message: String(trimmed.prefix(120)), statusCode: nil, data: nil)
        }
        let meta = root["meta"] as? [String: Any]
        let dataEl = root["data"]
        let message = JSONUtil.stringValue(meta?["message"]) ?? ""
        let statusCode = JSONUtil.stringValue(meta?["statusCode"]).flatMap { Int($0) }
        var success: Bool
        if let flag = meta?["success"].flatMap({ JSONUtil.stringValue($0) }), let b = Bool(flag.lowercased()) {
            success = b
        } else {
            let dataIsPrimitive: Bool = {
                guard let d = dataEl else { return true }
                if d is String || d is NSNumber { return true }
                if d is NSNull { return true }
                return false
            }()
            success = !dataIsPrimitive
        }
        return Envelope(success: success, message: message, statusCode: statusCode, data: dataEl)
    }
}
