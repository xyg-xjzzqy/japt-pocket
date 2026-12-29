import Foundation

/// 联奕 `https://swzx.japt.com.cn` 子应用通用 CAS 网关客户端（复用于 `/ydxg` 节假日离校登记、`/zyfwgl` 团委志愿服务、
/// `/restfulBpm` 请假审批等），对齐 Android 端 data/swzx/SwzxAppClient.kt：
/// - 每个子应用上下文独立 Cookie 会话与 tokenId/userId/orgId，互不冲突
/// - 手动跟随 30x：逐跳检查同源，同域明文 http 自动升级 https；POST 只有登录握手的 301/302/303 可降级 GET，业务写绝不重放
/// - GET 遇重登码重建会话重发一次；POST 只在网关明确未登录时重登补发一次，网络中断结果未知不重放
final class SwzxAppClient {
    static let shared = SwzxAppClient()

    struct Envelope {
        var success: Bool
        var code: Int
        var message: String
        var data: Any?
        var httpCode: Int = 200

        var needsRelogin: Bool {
            if httpCode == 401 || code == 302 || code == 401 || code == 53000010 { return true }
            let hints = ["请先登录", "未登录", "会话已失效", "会话失效", "登录超时", "登录已过期", "重新登录"]
            return hints.contains { message.contains($0) }
        }
    }

    enum RedirectAction {
        case followGet, followSameMethod, sessionExpired, abortCrossOrigin, abortUnsafePostRedirect, invalid
    }

    static let swzxHost = "swzx.japt.com.cn"
    static let origin = "https://swzx.japt.com.cn"
    static let abortedRequestCode = -1
    private static let redirectCodes = [301, 302, 303, 307, 308]
    private static let successCodes: Set<Int> = [0, 200]
    private static let authCodes: Set<Int> = [302, 401, 53000010]
    private static let acceptXHR = "application/json, text/plain, */*"
    private static let acceptHTML = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
    private static let userAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"

    // 由 AppModel 注入
    var casVersion: @MainActor () -> Int = { 0 }
    var serviceTicket: @MainActor (String) async throws -> String = { _ in
        throw AppError.reLogin("还没有连接统一身份认证，请先登录")
    }
    var prefilledAccount: @MainActor () -> String = { "" }

    private final class RedirectBlocker: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }

    private final class Context {
        let contextPath: String
        var session: URLSession
        let mutex = AsyncMutex()
        var ready = false
        var casVersion = -1
        var tokenId: String?
        var userId = ""
        var orgId = ""
        var sawCookie = false

        init(contextPath: String, session: URLSession) {
            self.contextPath = contextPath
            self.session = session
        }

        func reset(nextSession: URLSession) {
            session.invalidateAndCancel()
            session = nextSession
            ready = false
            casVersion = -1
            tokenId = nil
            userId = ""
            orgId = ""
            sawCookie = false
        }
    }

    private struct Raw {
        let status: Int
        let location: String?
        let body: Data
        let url: URL?
        let gotSetCookie: Bool
    }

    private let blocker = RedirectBlocker()
    private let contextsLock = NSLock()
    private var contexts: [String: Context] = [:]

    private init() {}

    private func makeSession() -> URLSession {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 20
        cfg.timeoutIntervalForResource = 45
        cfg.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        cfg.urlCache = nil
        cfg.httpShouldSetCookies = true
        cfg.httpCookieAcceptPolicy = .always
        cfg.waitsForConnectivity = false
        return URLSession(configuration: cfg, delegate: blocker, delegateQueue: nil)
    }

    func resetAll() {
        contextsLock.lock()
        let snapshot = Array(contexts.values)
        contextsLock.unlock()
        for ctx in snapshot {
            Task {
                await ctx.mutex.acquire()
                ctx.reset(nextSession: self.makeSession())
                ctx.mutex.release()
            }
        }
    }

    func resetContext(_ contextPath: String) {
        let key = Self.normalizeContext(contextPath)
        contextsLock.lock()
        let ctx = contexts[key]
        contextsLock.unlock()
        guard let ctx else { return }
        Task {
            await ctx.mutex.acquire()
            ctx.reset(nextSession: self.makeSession())
            ctx.mutex.release()
        }
    }

    private func sessionFor(_ contextPath: String) -> Context {
        let key = Self.normalizeContext(contextPath)
        contextsLock.lock()
        defer { contextsLock.unlock() }
        if let existing = contexts[key] { return existing }
        let ctx = Context(contextPath: key, session: makeSession())
        contexts[key] = ctx
        return ctx
    }

    static func normalizeContext(_ raw: String) -> String {
        var s = raw.trimmed
        while s.hasPrefix("/") { s.removeFirst() }
        while s.hasSuffix("/") { s.removeLast() }
        return s
    }

    // MARK: - 公共 API

    func currentUserId(_ contextPath: String) async throws -> String {
        let ctx = sessionFor(contextPath)
        try await ensureSession(ctx, force: false)
        if !ctx.userId.isEmpty { return ctx.userId }
        return await prefilledAccount()
    }

    func get(contextPath: String, relPath: String, params: [(String, String)] = []) async throws -> Envelope {
        try await guardedRead(contextPath, relPath) {
            let ctx = self.sessionFor(contextPath)
            try await self.ensureSession(ctx, force: false)
            let first = try await self.getOnce(ctx, relPath, params)
            if !first.needsRelogin { return first }
            try await self.ensureSession(ctx, force: true)
            let second = try await self.getOnce(ctx, relPath, params)
            if second.needsRelogin { throw AppError.reLogin("校园业务会话已失效，请重新连接统一身份认证") }
            return second
        }
    }

    func postJson(contextPath: String, relPath: String, bodyJson: String = "{}") async throws -> Envelope {
        let ctx = sessionFor(contextPath)
        try await ensureSessionForWrite(ctx, contextPath, relPath, force: false)
        let first = try await executeWrite(contextPath, relPath) {
            try await self.postJsonOnce(ctx, relPath, bodyJson)
        }
        if !first.needsRelogin { return first }
        // 仅当网关明确以未登录拒绝（请求未进入业务处理）时才重登并补发一次；网络瞬断/超时一律不重放非幂等 POST。
        try await ensureSessionForWrite(ctx, contextPath, relPath, force: true)
        let second = try await executeWrite(contextPath, relPath) {
            try await self.postJsonOnce(ctx, relPath, bodyJson)
        }
        if second.needsRelogin { throw AppError.reLogin("校园业务会话已失效，请重新连接统一身份认证") }
        return second
    }

    // MARK: - 守卫

    private func ensureSessionForWrite(_ ctx: Context, _ contextPath: String, _ relPath: String, force: Bool) async throws {
        try await ensureSession(ctx, force: force)
    }

    /// 写请求在网络层中断时结果未知：绝不自动重放，提示用户先核对办理记录。
    private func executeWrite<T>(_ contextPath: String, _ relPath: String, _ block: @escaping () async throws -> T) async throws -> T {
        do {
            return try await block()
        } catch let e as AppError {
            throw e
        } catch {
            if error is CancellationError { throw error }
            throw AppError.outcomeUnknown("提交结果未知：网络在获取响应时中断，服务端可能已受理本次操作。请先核对办理记录/申请状态是否已成功，确认未成功后再重试，避免重复提交。\n原因：\(Self.describe(error))")
        }
    }

    /// 仅幂等 GET 使用：瞬断时重建会话并最多重发一次。
    private func guardedRead<T>(_ contextPath: String, _ relPath: String, _ block: @escaping () async throws -> T) async throws -> T {
        do {
            return try await block()
        } catch let e as AppError {
            throw e
        } catch {
            if error is CancellationError { throw error }
            guard Self.isTransient(error) else { throw AppError.network("校园业务请求失败：\(Self.describe(error))") }
            resetContext(contextPath)
            do {
                return try await block()
            } catch let e2 as AppError {
                throw e2
            } catch {
                if error is CancellationError { throw error }
                throw AppError.network("校园业务请求失败：自动重建会话重试仍失败（\(Self.describe(error))）")
            }
        }
    }

    // MARK: - 会话建立

    private func ensureSession(_ ctx: Context, force: Bool) async throws {
        let ver = await casVersion()
        if ctx.ready && !force && ctx.casVersion == ver { return }
        await ctx.mutex.acquire()
        defer { ctx.mutex.release() }
        let latestVer = await casVersion()
        if ctx.ready && !force && ctx.casVersion == latestVer { return }

        if force || ctx.casVersion != latestVer { ctx.reset(nextSession: makeSession()) }

        let ssoUrl = "\(Self.origin)/\(ctx.contextPath)/shiro-cas"
        var probeReq = URLRequest(url: URL(string: ssoUrl) ?? URL(string: Self.origin + "/")!)
        probeReq.httpMethod = "GET"
        for (k, v) in baseHeaders(ctx, navigation: true, targetUrl: ssoUrl) { probeReq.setValue(v, forHTTPHeaderField: k) }
        let probe = try await send(probeReq, using: ctx.session)
        if probe.gotSetCookie { ctx.sawCookie = true }

        if PortalWire.looksLikeCasLogin(probe.location) || !ctx.sawCookie {
            let service = PortalWire.casServiceFrom(probe.location) ?? ssoUrl
            let st = try await serviceTicket(service)
            let firstHopUrl = Self.upgradeSwzxHttps(PortalWire.appendCasTicket(service, st))
            let finalUrl = try await navigateFollowingSwzxHttps(ctx, startUrl: firstHopUrl)
            if PortalWire.looksLikeCasLogin(finalUrl) {
                throw AppError.reLogin("校园业务平台未接受统一认证票据，请重新登录")
            }
        }

        // 调用子应用的 tryLoginUserInfo 拿 tokenId 与 userId
        let infoUrls = [
            "\(Self.origin)/\(ctx.contextPath)/tryLoginUserInfo",
            "\(Self.origin)/\(ctx.contextPath)/tryLoginUserInfo?priority=token",
        ]
        for u in infoUrls {
            guard let info = try? await executeFollowingSwzxHttps(ctx, initialUrl: u, method: "POST", body: Data(), navigation: false, allowPostRedirectAsGet: true) else { continue }
            if !info.needsRelogin, let data = info.data {
                let tok = Self.deepString(data, "tokenId") ?? Self.deepString(data, "accessToken")
                let uid = Self.deepString(data, "userId") ?? Self.deepString(data, "yhbh")
                let oid = Self.deepString(data, "orgId") ?? Self.deepString(data, "bmid")
                if let t = tok, !t.isEmpty { ctx.tokenId = t }
                if let u = uid, !u.isEmpty { ctx.userId = u }
                if let o = oid, !o.isEmpty { ctx.orgId = o }
                break
            }
        }

        if ctx.tokenId != nil || ctx.sawCookie {
            ctx.casVersion = latestVer
            ctx.ready = true
        } else {
            throw AppError.reLogin("未能建立校园子系统会话，请重新连接统一身份认证")
        }
    }

    private func getOnce(_ ctx: Context, _ relPath: String, _ params: [(String, String)]) async throws -> Envelope {
        let url = Self.buildUrl(contextPath: ctx.contextPath, relPath: relPath, params: params)
        return try await executeFollowingSwzxHttps(ctx, initialUrl: url, method: "GET", body: nil, navigation: false)
    }

    private func postJsonOnce(_ ctx: Context, _ relPath: String, _ bodyJson: String) async throws -> Envelope {
        let url = Self.buildUrl(contextPath: ctx.contextPath, relPath: relPath, params: [])
        return try await executeFollowingSwzxHttps(ctx, initialUrl: url, method: "POST", body: Data(bodyJson.utf8), navigation: false)
    }

    // MARK: - 手动重定向

    /// 跟随 swzx 的 30x 跳转并做 https 升级，返回最终 URL。
    private func navigateFollowingSwzxHttps(_ ctx: Context, startUrl: String) async throws -> String {
        var current = Self.upgradeSwzxHttps(startUrl)
        for _ in 0..<8 {
            guard let u = URL(string: current) else { return current }
            var req = URLRequest(url: u)
            req.httpMethod = "GET"
            for (k, v) in baseHeaders(ctx, navigation: true, targetUrl: current) { req.setValue(v, forHTTPHeaderField: k) }
            let r = try await send(req, using: ctx.session)
            if r.gotSetCookie { ctx.sawCookie = true }
            if !Self.redirectCodes.contains(r.status) || (r.location ?? "").isEmpty {
                return r.url?.absoluteString ?? current
            }
            guard let resolvedURL = URL(string: r.location!, relativeTo: r.url ?? u)?.absoluteURL else { return current }
            let resolved = resolvedURL.absoluteString
            if PortalWire.looksLikeCasLogin(resolved) { return resolved }
            current = Self.upgradeSwzxHttps(resolved)
        }
        return current
    }

    private func executeFollowingSwzxHttps(_ ctx: Context, initialUrl: String, method: String, body: Data?,
                                          navigation: Bool, allowPostRedirectAsGet: Bool = false) async throws -> Envelope {
        var currentUrl = Self.upgradeSwzxHttps(initialUrl)
        if !Self.isSameOrigin(currentUrl, Self.origin) {
            return Envelope(success: false, code: Self.abortedRequestCode, message: "请求目标不是受信的校园服务域名，已中止", data: nil, httpCode: 0)
        }
        var currentMethod = method
        var currentBody = body
        for _ in 0..<6 {
            guard let u = URL(string: currentUrl) else {
                return Envelope(success: false, code: Self.abortedRequestCode, message: "无效跳转地址", data: nil, httpCode: 0)
            }
            var req = URLRequest(url: u)
            for (k, v) in baseHeaders(ctx, navigation: navigation, targetUrl: currentUrl) { req.setValue(v, forHTTPHeaderField: k) }
            if currentMethod == "POST", let b = currentBody {
                req.httpMethod = "POST"
                req.httpBody = b
                if let json = String(data: b, encoding: .utf8), !json.isEmpty, json.trimmed.hasPrefix("{") {
                    req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
                } else {
                    req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
                }
            } else {
                req.httpMethod = "GET"
            }
            let r = try await send(req, using: ctx.session)
            if r.gotSetCookie { ctx.sawCookie = true }
            if Self.redirectCodes.contains(r.status), let loc = r.location, !loc.isEmpty {
                let base = r.url ?? u
                let resolved = URL(string: loc, relativeTo: base)?.absoluteString ?? ""
                switch Self.decideRedirect(code: r.status, currentMethod: currentMethod, resolvedUrl: resolved, allowPostRedirectAsGet: allowPostRedirectAsGet) {
                case .sessionExpired:
                    return Envelope(success: false, code: 302, message: "会话已失效，需重新登录", data: nil, httpCode: r.status)
                case .abortCrossOrigin:
                    return Envelope(success: false, code: Self.abortedRequestCode, message: "服务发生跨域跳转，已中止请求以保护登录凭据", data: nil, httpCode: r.status)
                case .abortUnsafePostRedirect:
                    return Envelope(success: false, code: Self.abortedRequestCode, message: "请求被重定向，已中止自动重发；请先核对办理结果，避免重复提交", data: nil, httpCode: r.status)
                case .invalid:
                    return Envelope(success: false, code: Self.abortedRequestCode, message: "无效跳转地址", data: nil, httpCode: r.status)
                case .followGet:
                    currentMethod = "GET"
                    currentBody = nil
                case .followSameMethod:
                    break
                }
                currentUrl = Self.upgradeSwzxHttps(resolved)
                continue
            }
            return Self.parseEnvelope(String(data: r.body, encoding: .utf8) ?? "", httpCode: r.status)
        }
        return Envelope(success: false, code: 302, message: "跳转次数过多，请重新连接统一身份认证", data: nil, httpCode: 302)
    }

    private func send(_ req: URLRequest, using session: URLSession) async throws -> Raw {
        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else { throw AppError.parse("校园业务平台返回了非 HTTP 响应") }
        let gotCookie = http.value(forHTTPHeaderField: "Set-Cookie") != nil
            || http.allHeaderFields.keys.contains { ($0 as? String)?.lowercased() == "set-cookie" }
        return Raw(status: http.statusCode, location: http.value(forHTTPHeaderField: "Location"), body: data, url: resp.url, gotSetCookie: gotCookie)
    }

    // MARK: - URL / 请求头

    static func buildUrl(contextPath: String, relPath: String, params: [(String, String)]) -> String {
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        var rel = relPath.trimmed
        while rel.hasPrefix("/") { rel.removeFirst() }
        let full = "\(origin)/\(contextPath)/\(rel)"
        guard var comps = URLComponents(string: full) else { return full }
        var items = comps.queryItems ?? []
        for (k, v) in params { items.append(URLQueryItem(name: k, value: v)) }
        items.append(URLQueryItem(name: "csrfTimestamp", value: String(now)))
        items.append(URLQueryItem(name: "csrfToken", value: PortalClient.csrfToken(nowMs: now)))
        comps.queryItems = items
        return comps.url?.absoluteString ?? full
    }

    private func baseHeaders(_ ctx: Context, navigation: Bool, targetUrl: String) -> [String: String] {
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        let base = Self.origin
        var h: [String: String] = [
            "User-Agent": Self.userAgent,
            "Accept": navigation ? Self.acceptHTML : Self.acceptXHR,
            "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.8",
        ]
        if Self.isSameOrigin(targetUrl, Self.origin) {
            h["Referer"] = "\(base)/\(ctx.contextPath)/"
            h["Origin"] = base
            if !navigation {
                h["X-Requested-With"] = "XMLHttpRequest"
                h["csrfTimestamp"] = String(nowMs)
                h["csrfToken"] = PortalClient.csrfToken(nowMs: nowMs)
            }
            if let t = ctx.tokenId, !t.isEmpty { h["Authorization"] = t }
            if !ctx.userId.isEmpty { h["loginUserId"] = ctx.userId }
            if !ctx.orgId.isEmpty { h["loginUserOrgId"] = ctx.orgId }
        }
        return h
    }

    // MARK: - 纯函数：重定向决策 / 同源 / https 升级 / 包络解析

    static func upgradeSwzxHttps(_ url: String) -> String {
        let t = url.trimmed
        let lower = t.lowercased()
        if lower.hasPrefix("http://swzx.japt.com.cn/") || lower == "http://swzx.japt.com.cn" {
            return "https://" + t.dropFirst("http://".count)
        }
        return t
    }

    static func isSameOrigin(_ targetUrl: String, _ originUrl: String) -> Bool {
        guard let a = URLComponents(string: targetUrl.trimmed), let b = URLComponents(string: originUrl.trimmed),
              let ascheme = a.scheme?.lowercased(), let bscheme = b.scheme?.lowercased(),
              let ahost = a.host?.lowercased(), let bhost = b.host?.lowercased() else { return false }
        func effectivePort(_ c: URLComponents, _ scheme: String) -> Int? {
            if let p = c.port { return p }
            switch scheme {
            case "https": return 443
            case "http": return 80
            default: return nil
            }
        }
        guard let ap = effectivePort(a, ascheme), let bp = effectivePort(b, bscheme) else { return false }
        return ascheme == bscheme && ahost == bhost && ap == bp
    }

    static func decideRedirect(code: Int, currentMethod: String, resolvedUrl: String, allowPostRedirectAsGet: Bool = false) -> RedirectAction {
        let raw = resolvedUrl.trimmed
        if raw.isEmpty { return .invalid }
        let normalized = upgradeSwzxHttps(raw)
        let absolute: String
        if let c = URLComponents(string: normalized), let s = c.scheme?.lowercased(), (s == "http" || s == "https"), c.host != nil {
            absolute = normalized
        } else if let base = URL(string: origin + "/"), let rel = URL(string: normalized, relativeTo: base)?.absoluteString {
            absolute = rel
        } else {
            return .invalid
        }
        if PortalWire.looksLikeCasLogin(absolute) || absolute.lowercased().contains("shiro-cas") { return .sessionExpired }
        if !isSameOrigin(absolute, origin) { return .abortCrossOrigin }
        if currentMethod.uppercased() == "POST" {
            let canFollowAsGet = allowPostRedirectAsGet && [301, 302, 303].contains(code)
            return canFollowAsGet ? .followGet : .abortUnsafePostRedirect
        }
        return .followSameMethod
    }

    private static func parseFlexibleFlag(_ el: Any?) -> Bool? {
        guard let el = el, !(el is NSNull) else { return nil }
        if let n = el as? NSNumber {
            if CFGetTypeID(n) == CFBooleanGetTypeID() { return n.boolValue }
            let i = n.intValue
            if i == 1 { return true }
            if i == 0 { return false }
            return nil
        }
        if let s = el as? String {
            switch s.trimmed.lowercased() {
            case "true", "1": return true
            case "false", "0": return false
            default: return nil
            }
        }
        return nil
    }

    /// 返回 (值, 是否格式错误)。
    private static func parseIntElement(_ el: Any?) -> (value: Int?, malformed: Bool) {
        guard let el = el else { return (nil, false) }
        if el is NSNull { return (nil, false) }
        if let n = el as? NSNumber {
            if CFGetTypeID(n) == CFBooleanGetTypeID() { return (nil, true) }
            let d = n.doubleValue
            if d == d.rounded() && abs(d) < 1e15 { return (Int(d), false) }
            return (nil, true)
        }
        if let s = el as? String {
            let t = s.trimmed
            if let v = Int(t) { return (v, false) }
            return (nil, true)
        }
        return (nil, true)
    }

    static func parseEnvelope(_ body: String, httpCode: Int = 200) -> Envelope {
        let trimmed = body.trimmingCharacters(in: CharacterSet(charactersIn: " \t\r\n"))
        if trimmed.hasPrefix("<") {
            return Envelope(
                success: false,
                code: trimmed.lowercased().contains("cas") ? 401 : httpCode,
                message: "服务返回了网页而非数据（HTTP \(httpCode)）",
                data: nil, httpCode: httpCode
            )
        }
        if trimmed.isEmpty {
            return Envelope(success: false, code: httpCode, message: "服务返回了空响应（HTTP \(httpCode)）", data: nil, httpCode: httpCode)
        }
        guard let obj = JSONUtil.parse(body) as? [String: Any] else {
            return Envelope(success: false, code: httpCode, message: String(trimmed.prefix(120)), data: nil, httpCode: httpCode)
        }
        let meta = obj["meta"] as? [String: Any]
        let topCodeEl = obj["code"]
        let metaCodeEl = meta?["statusCode"] ?? meta?["code"]
        let topParsed = parseIntElement(topCodeEl)
        let metaParsed = parseIntElement(metaCodeEl)
        let topCode = topParsed.value
        let metaCode = metaParsed.value
        let topCodeMalformed = topCodeEl != nil && !(topCodeEl is NSNull) && topParsed.malformed
        let metaCodeMalformed = metaCodeEl != nil && !(metaCodeEl is NSNull) && metaParsed.malformed
        let topSuccess = parseFlexibleFlag(obj["success"])
        let metaSuccess = parseFlexibleFlag(meta?["success"])
        let msg = JSONUtil.stringValue(obj["message"]) ?? JSONUtil.stringValue(obj["msg"])
            ?? JSONUtil.stringValue(meta?["message"]) ?? JSONUtil.stringValue(meta?["msg"]) ?? ""
        let code: Int
        if let tc = topCode, authCodes.contains(tc) { code = tc }
        else if let mc = metaCode, authCodes.contains(mc) { code = mc }
        else if httpCode == 401 { code = 401 }
        else { code = topCode ?? metaCode ?? httpCode }
        let httpOk = (200..<300).contains(httpCode)
        let positiveCode = (topCode != nil && successCodes.contains(topCode!)) || (metaCode != nil && successCodes.contains(metaCode!))
        let positiveFlag = topSuccess == true || metaSuccess == true
        let negativeFlag = topSuccess == false || metaSuccess == false
        let negativeCode = topCodeMalformed || metaCodeMalformed
            || (topCode != nil && !successCodes.contains(topCode!))
            || (metaCode != nil && !successCodes.contains(metaCode!))
        let success = httpOk && !negativeFlag && !negativeCode && (positiveFlag || positiveCode)
        var data: Any? = nil
        if success {
            if obj.keys.contains("data") {
                if let d = obj["data"], !(d is NSNull) { data = d }
            } else {
                data = obj
            }
        }
        return Envelope(success: success, code: code, message: msg, data: data, httpCode: httpCode)
    }

    private static func deepString(_ value: Any?, _ key: String) -> String? {
        if let s = JSONUtil.stringValue(value) { return s }
        if let d = value as? [String: Any] {
            if let v = d[key], let s = JSONUtil.stringValue(v) { return s }
            if let nested = d[key], let r = deepString(nested, key) { return r }
            if let inner = d["data"], let r = deepString(inner, key) { return r }
            if let user = d["user"], let r = deepString(user, key) { return r }
            return nil
        }
        if let a = value as? [Any] {
            for el in a { if let r = deepString(el, key) { return r } }
        }
        return nil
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
            case .timedOut: return "连接超时"
            case .notConnectedToInternet, .dataNotAllowed: return "当前无网络"
            case .cannotConnectToHost, .cannotFindHost, .dnsLookupFailed: return "无法连接服务器"
            case .networkConnectionLost: return "网络连接中断"
            default: return "网络异常（\(e.code.rawValue)）"
            }
        }
        return "网络异常"
    }
}
