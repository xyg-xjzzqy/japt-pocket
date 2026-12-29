import Foundation

// MARK: - 淘宝 / 菜鸟驿站客户端（对齐 Android TaobaoLoginClient + TaobaoMtopClient + TaobaoAdapter）

final class TaobaoParcelClient {
    static let shared = TaobaoParcelClient()

    enum SmsLoginResult {
        case done(ParcelCredential)
        case needSelect(accounts: [TbAccountOption], returnUrl: URL)
        case riskCheck(url: URL, presetCookies: String)
    }

    private final class NoRedirectDelegate: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }

    private let appKey = "12574478"
    private let mtopUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36"
    private let loginUA = "Mozilla/5.0 (Linux; Android 6.0; Nexus 5 Build/MRA58N) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
    private let loginPageUrl = "https://login.m.taobao.com/havanaone/login/login.htm?bizEntrance=taobao_h5&bizName=taobao&loginFrom=wap_tb"
    static let fallbackWebLoginUrl = URL(string: "https://login.m.taobao.com/login.htm")!

    private let session: URLSession
    private let noRedirectDelegate = NoRedirectDelegate()

    private let lock = NSLock()
    /// 内存 MTOP `_m_h5_tk` 缓存（按原始 cred.token 索引）。
    private var tkCache: [String: (tk: String, enc: String?)] = [:]
    /// 当前短信登录过程中的临时会话状态。
    private var loginCookies: String = ""
    private var loginCsrf: String = ""
    private var loginSmsToken: String = ""
    private var loginPhone: String = ""

    private init() {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.httpShouldSetCookies = false
        cfg.httpCookieAcceptPolicy = .never
        cfg.timeoutIntervalForRequest = 20
        cfg.timeoutIntervalForResource = 25
        self.session = URLSession(configuration: cfg, delegate: noRedirectDelegate, delegateQueue: nil)
    }

    // MARK: - H5 SMS Login Flow

    private func formEncode(_ pairs: [(String, String)]) -> Data {
        var cs = CharacterSet.alphanumerics
        cs.insert(charactersIn: "-._~")
        let str = pairs.map { k, v in
            let ek = k.addingPercentEncoding(withAllowedCharacters: cs) ?? k
            let ev = v.addingPercentEncoding(withAllowedCharacters: cs) ?? v
            return "\(ek)=\(ev)"
        }.joined(separator: "&")
        return Data(str.utf8)
    }

    private func commonFields(csrf: String, cna: String) -> [(String, String)] {
        let ts = Int64(Date().timeIntervalSince1970 * 1000)
        return [
            ("isIframe", "false"),
            ("banThirdPartyCookie", "false"),
            ("documentReferer", ""),
            ("defaultView", "sms"),
            ("ua", ""),
            ("umidGetStatusVal", ""),
            ("screenPixel", "399x683"),
            ("navlanguage", "zh-CN"),
            ("navUserAgent", loginUA),
            ("navPlatform", "Linux armv8l"),
            ("hitRSA2048Gray", "true"),
            ("bizEntrance", "taobao_h5"),
            ("bizName", "taobao"),
            ("_csrf", csrf),
            ("lang", "zh_CN"),
            ("umidToken", ""),
            ("umidTag", "NOT_INIT"),
            ("weiBoMpBridge", ""),
            ("jsVersion", "0.10.37"),
            ("deviceId", cna),
            ("pageTraceId", "215046e1\(ts)a324ad"),
        ]
    }

    private func loginGetNoRedirect(_ url: URL) async throws -> (status: Int, location: String?, body: String) {
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        req.setValue(loginUA, forHTTPHeaderField: "User-Agent")
        req.setValue(loginPageUrl, forHTTPHeaderField: "Referer")
        let cookie = lock.withLock { loginCookies }
        if !cookie.isEmpty { req.setValue(cookie, forHTTPHeaderField: "Cookie") }
        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else { throw ParcelError(.other, "淘宝登录响应异常") }
        lock.withLock {
            loginCookies = ParcelCookieUtil.mergeSetCookies(existing: loginCookies, response: http)
        }
        let loc = http.value(forHTTPHeaderField: "Location")
        return (http.statusCode, loc, HTTP.text(data))
    }

    func sendSms(phone: String) async throws {
        let p = phone.trimmed
        guard p.count == 11, p.allSatisfy(\.isNumber) else {
            throw ParcelError(.other, "请输入正确的 11 位手机号")
        }
        lock.withLock {
            loginCookies = ""
            loginCsrf = ""
            loginSmsToken = ""
            loginPhone = p
        }
        guard let pageUrl = URL(string: loginPageUrl) else { throw ParcelError(.other, "登录地址无效") }
        let page = try await loginGetNoRedirect(pageUrl)
        let csrf = LibParser.firstMatch(page.body, "\"csrfId\"\\s*:\\s*\"([0-9a-f]+)\"")
            ?? LibParser.firstMatch(page.body, "_csrf[\"'=:\\s]+([0-9a-f]{32})")
            ?? ""
        guard !csrf.isEmpty else {
            throw ParcelError(.other, "未能获取淘宝登录 CSRF 令牌，可改用网页安全验证登录")
        }
        let cna = lock.withLock { () -> String in
            loginCsrf = csrf
            return ParcelCookieUtil.dictionary(from: loginCookies)["cna"] ?? ""
        }

        var req = URLRequest(url: URL(string: "https://login.m.taobao.com/havanaone/loginLegacy/sms/sendSms.do?bizEntrance=taobao_h5&bizName=taobao")!)
        req.httpMethod = "POST"
        req.setValue("https://login.m.taobao.com", forHTTPHeaderField: "Origin")
        req.setValue(loginPageUrl, forHTTPHeaderField: "Referer")
        req.setValue(loginUA, forHTTPHeaderField: "User-Agent")
        req.setValue("application/x-www-form-urlencoded; charset=UTF-8", forHTTPHeaderField: "Content-Type")
        let cookie = lock.withLock { loginCookies }
        if !cookie.isEmpty { req.setValue(cookie, forHTTPHeaderField: "Cookie") }
        req.httpBody = formEncode(commonFields(csrf: csrf, cna: cna) + [
            ("phoneCode", "86"),
            ("loginId", p),
            ("loginId2", ""),
            ("countryCode", "CN"),
            ("codeLength", "4"),
        ])
        let (data, resp) = try await session.data(for: req)
        if let http = resp as? HTTPURLResponse {
            lock.withLock { loginCookies = ParcelCookieUtil.mergeSetCookies(existing: loginCookies, response: http) }
        }
        let text = HTTP.text(data)
        if let titleMsg = LibParser.firstMatch(text, "\"titleMsg\"\\s*:\\s*\"([^\"]+)\""), !titleMsg.trimmed.isEmpty {
            throw ParcelError(.other, titleMsg.trimmed)
        }
        guard let smsToken = LibParser.firstMatch(text, "\"smsToken\"\\s*:\\s*\"([^\"]+)\""), !smsToken.isEmpty else {
            throw ParcelError(.other, "发送淘宝短信失败，请重试或改用网页登录")
        }
        lock.withLock { loginSmsToken = smsToken }
    }

    func smsLogin(smsCode: String) async throws -> SmsLoginResult {
        let code = smsCode.trimmed
        guard code.count >= 4 && code.count <= 8 && code.allSatisfy(\.isNumber) else {
            throw ParcelError(.other, "请输入 4~8 位数字验证码")
        }
        let (csrf, smsToken, phone, cookie) = lock.withLock { (loginCsrf, loginSmsToken, loginPhone, loginCookies) }
        guard !smsToken.isEmpty, !phone.isEmpty else {
            throw ParcelError(.other, "请先获取短信验证码")
        }
        let cna = ParcelCookieUtil.dictionary(from: cookie)["cna"] ?? ""
        var req = URLRequest(url: URL(string: "https://login.m.taobao.com/havanaone/loginLegacy/sms/login.do?bizEntrance=taobao_h5&bizName=taobao")!)
        req.httpMethod = "POST"
        req.setValue("https://login.m.taobao.com", forHTTPHeaderField: "Origin")
        req.setValue(loginPageUrl, forHTTPHeaderField: "Referer")
        req.setValue(loginUA, forHTTPHeaderField: "User-Agent")
        req.setValue("application/x-www-form-urlencoded; charset=UTF-8", forHTTPHeaderField: "Content-Type")
        if !cookie.isEmpty { req.setValue(cookie, forHTTPHeaderField: "Cookie") }
        req.httpBody = formEncode(commonFields(csrf: csrf, cna: cna) + [
            ("loginId", phone),
            ("loginId2", ""),
            ("phoneCode", "86"),
            ("countryCode", "CN"),
            ("smsCode", code),
            ("smsToken", smsToken),
            ("keepLogin", "true"),
            ("contextToken", ""),
        ])
        let (data, resp) = try await session.data(for: req)
        if let http = resp as? HTTPURLResponse {
            lock.withLock { loginCookies = ParcelCookieUtil.mergeSetCookies(existing: loginCookies, response: http) }
        }
        let text = HTTP.text(data)
        let redirectRaw = extractRedirectUrl(from: text)
        let loginOk = text.contains("\"loginResult\":\"success\"") || text.contains("\"hasError\":false") || text.contains("\"hasError\":\"false\"")
        if !loginOk {
            if let r = redirectRaw, TaobaoUrlPolicy.isRiskUrl(r), let u = TaobaoUrlPolicy.sanitizeTrustedHttpsUrl(r) {
                return .riskCheck(url: u, presetCookies: lock.withLock { loginCookies })
            }
            let titleMsg = LibParser.firstMatch(text, "\"titleMsg\"\\s*:\\s*\"([^\"]+)\"")
                ?? LibParser.firstMatch(text, "\"message\"\\s*:\\s*\"([^\"]+)\"")
                ?? "验证码错误或触发风控，请重试"
            throw ParcelError(.other, titleMsg)
        }

        if let r = redirectRaw {
            if r.contains("multiAccountSelect.htm"), let u = TaobaoUrlPolicy.sanitizeTrustedHttpsUrl(r) {
                return try await loadMultiAccountOptions(url: u)
            }
            if TaobaoUrlPolicy.isRiskUrl(r), let u = TaobaoUrlPolicy.sanitizeTrustedHttpsUrl(r) {
                return .riskCheck(url: u, presetCookies: lock.withLock { loginCookies })
            }
            if let u = TaobaoUrlPolicy.sanitizeTrustedHttpsUrl(r) {
                return try await followLoginChain(startUrl: u)
            } else {
                throw ParcelError(.other, "登录跳转地址不受信任，请重新登录")
            }
        }
        return try finalizeCookieLogin()
    }

    func selectAccount(returnUrl: URL, uniqId: String) async throws -> SmsLoginResult {
        var comps = URLComponents(url: returnUrl, resolvingAgainstBaseURL: false)
        var q = comps?.queryItems ?? []
        q.removeAll { $0.name == "uniqId" }
        q.append(URLQueryItem(name: "uniqId", value: uniqId))
        comps?.queryItems = q
        guard let target = comps?.url, let trusted = TaobaoUrlPolicy.sanitizeTrustedHttpsUrl(target.absoluteString) else {
            throw ParcelError(.other, "账号选择跳转地址不受信任")
        }
        return try await followLoginChain(startUrl: trusted)
    }

    func completeRiskCheck(capturedCookies: String) async throws -> ParcelCredential {
        let merged = lock.withLock { () -> String in
            let extraPairs = ParcelCookieUtil.parseHeader(capturedCookies).map { "\($0.0)=\($0.1)" }
            loginCookies = ParcelCookieUtil.mergeSetCookieStrings(existing: loginCookies, setCookies: extraPairs)
            return loginCookies
        }
        let map = ParcelCookieUtil.dictionary(from: merged)
        guard let c2 = map["cookie2"], !c2.isEmpty, let unb = map["unb"], !unb.isEmpty else {
            throw ParcelError(.other, "未检测到完整的淘宝登录 Cookie")
        }
        var extra: [String: String] = ["unb": unb]
        if let tk = map["_m_h5_tk"], !tk.isEmpty { extra["_m_h5_tk"] = tk }
        if let nick = map["tracknick"], !nick.isEmpty { extra["tracknick"] = nick }
        let phone = lock.withLock { loginPhone }
        if !phone.isEmpty { extra["mobile"] = phone }
        let cred = ParcelCredential(
            platform: .taobao,
            token: merged,
            capturedAtMs: Int64(Date().timeIntervalSince1970 * 1000),
            extra: extra
        )
        // 验证通过后必须探测 MTOP 会话真实存活
        let alive = try await checkAlive(cred: cred)
        guard alive else {
            throw ParcelError(.needRelogin, "淘宝会话验证未通过，请重新登录")
        }
        return cred
    }

    private func loadMultiAccountOptions(url: URL) async throws -> SmsLoginResult {
        let res = try await loginGetNoRedirect(url)
        var accounts: [TbAccountOption] = []
        var seen = Set<String>()
        if let re = try? NSRegularExpression(pattern: "\\{[^{}]*\"uniqId\"\\s*:\\s*\"([^\"]+)\"[^{}]*\\}") {
            let ns = res.body as NSString
            for m in re.matches(in: res.body, range: NSRange(location: 0, length: ns.length)) {
                let raw = ns.substring(with: m.range)
                guard let obj = JSONUtil.parse(raw) as? [String: Any],
                      let uid = JSONUtil.text(obj, ["uniqId"]), !uid.isEmpty,
                      seen.insert(uid).inserted else { continue }
                accounts.append(TbAccountOption(
                    uniqId: uid,
                    taobaoNick: JSONUtil.text(obj, ["taobaoNick", "nick", "displayName"]) ?? uid,
                    imageUrl: JSONUtil.text(obj, ["imageUrl", "avatar"]) ?? "",
                    isMostFrequently: (obj["isMostFrequently"] as? Bool) == true,
                    lastActiveTime: JSONUtil.text(obj, ["lastActiveTime"]) ?? ""
                ))
            }
        }
        let retRaw = unescapeJsonUrl(LibParser.firstMatch(res.body, "\"returnUrl\"\\s*:\\s*\"([^\"]+)\"") ?? "")
        guard !accounts.isEmpty, let retUrl = TaobaoUrlPolicy.sanitizeTrustedHttpsUrl(retRaw, relativeTo: url) else {
            return .riskCheck(url: url, presetCookies: lock.withLock { loginCookies })
        }
        return .needSelect(accounts: accounts, returnUrl: retUrl)
    }

    private func followLoginChain(startUrl: URL) async throws -> SmsLoginResult {
        var current = startUrl
        for _ in 0..<5 {
            if TaobaoUrlPolicy.isRiskUrl(current.absoluteString) {
                return .riskCheck(url: current, presetCookies: lock.withLock { loginCookies })
            }
            let res = try await loginGetNoRedirect(current)
            if (300...399).contains(res.status), let loc = res.location, !loc.isEmpty {
                if loc.contains("multiAccountSelect.htm"),
                   let mu = TaobaoUrlPolicy.sanitizeTrustedHttpsUrl(loc, relativeTo: current) {
                    return try await loadMultiAccountOptions(url: mu)
                }
                if TaobaoUrlPolicy.isRiskUrl(loc),
                   let ru = TaobaoUrlPolicy.sanitizeTrustedHttpsUrl(loc, relativeTo: current) {
                    return .riskCheck(url: ru, presetCookies: lock.withLock { loginCookies })
                }
                if hasFullLoginCookies() {
                    return try finalizeCookieLogin()
                }
                guard let next = TaobaoUrlPolicy.sanitizeTrustedHttpsUrl(loc, relativeTo: current) else {
                    throw ParcelError(.other, "登录跳转地址不受信任，请重新登录")
                }
                current = next
                continue
            }
            if TaobaoUrlPolicy.isRiskHtml(res.body) {
                return .riskCheck(url: current, presetCookies: lock.withLock { loginCookies })
            }
            if let ivUrlStr = LibParser.firstMatch(res.body, "(https://passport\\.taobao\\.com/iv/[^\"'\\s]+havana_iv_token=[A-Za-z0-9\\-_]+)"),
               let ivUrl = TaobaoUrlPolicy.sanitizeTrustedHttpsUrl(ivUrlStr) {
                current = ivUrl
                continue
            }
            break
        }
        if hasFullLoginCookies() {
            return try finalizeCookieLogin()
        }
        return .riskCheck(url: startUrl, presetCookies: lock.withLock { loginCookies })
    }

    private func hasFullLoginCookies() -> Bool {
        let map = lock.withLock { ParcelCookieUtil.dictionary(from: loginCookies) }
        return !(map["cookie2"] ?? "").isEmpty && !(map["unb"] ?? "").isEmpty
    }

    private func finalizeCookieLogin() throws -> SmsLoginResult {
        let (cookie, phone) = lock.withLock { (loginCookies, loginPhone) }
        let map = ParcelCookieUtil.dictionary(from: cookie)
        guard let c2 = map["cookie2"], !c2.isEmpty, let unb = map["unb"], !unb.isEmpty else {
            throw ParcelError(.other, "淘宝登录未获取到完整凭证，请尝试安全验证登录")
        }
        var extra: [String: String] = ["unb": unb]
        if let tk = map["_m_h5_tk"], !tk.isEmpty { extra["_m_h5_tk"] = tk }
        if let nick = map["tracknick"], !nick.isEmpty { extra["tracknick"] = nick }
        if !phone.isEmpty { extra["mobile"] = phone }
        return .done(ParcelCredential(
            platform: .taobao,
            token: cookie,
            capturedAtMs: Int64(Date().timeIntervalSince1970 * 1000),
            extra: extra
        ))
    }

    private func extractRedirectUrl(from text: String) -> String? {
        for key in ["redirectUrl", "iframeRedirectUrl", "h5Url"] {
            if let raw = LibParser.firstMatch(text, "\"\(key)\"\\s*:\\s*\"([^\"]+)\"") {
                let u = unescapeJsonUrl(raw)
                if !u.isEmpty { return u }
            }
        }
        return nil
    }

    private func unescapeJsonUrl(_ s: String) -> String {
        s.replacingOccurrences(of: "\\/", with: "/")
            .replacingOccurrences(of: "\\u0026", with: "&")
            .replacingOccurrences(of: "\\u003d", with: "=")
            .replacingOccurrences(of: "\\u003f", with: "?")
            .replacingOccurrences(of: "\\u002f", with: "/")
            .replacingOccurrences(of: "\\u003a", with: ":")
            .trimmed
    }

    // MARK: - MTOP H5 Signed Requests (Two-Stage _m_h5_tk Refresh)

    private func mtopRequest(cred: ParcelCredential, api: String, v: String = "1.0", dataJson: String) async throws -> [String: Any] {
        for attempt in 0..<2 {
            let (cookieHeader, currentTk) = buildMtopCookie(cred: cred)
            let tokenPrefix = currentTk.split(separator: "_").first.map(String.init) ?? ""
            let ts = Int64(Date().timeIntervalSince1970 * 1000)
            let sign = ParcelCrypto.md5Hex("\(tokenPrefix)&\(ts)&\(appKey)&\(dataJson)")

            var comps = URLComponents(string: "https://h5api.m.taobao.com/h5/\(api.lowercased())/\(v.lowercased())/")!
            comps.queryItems = [
                URLQueryItem(name: "jsv", value: "2.6.1"),
                URLQueryItem(name: "appKey", value: appKey),
                URLQueryItem(name: "t", value: "\(ts)"),
                URLQueryItem(name: "sign", value: sign),
                URLQueryItem(name: "api", value: api),
                URLQueryItem(name: "v", value: v),
                URLQueryItem(name: "needLogin", value: "true"),
                URLQueryItem(name: "type", value: "originaljson"),
                URLQueryItem(name: "dataType", value: "json"),
                URLQueryItem(name: "data", value: dataJson),
            ]
            var req = URLRequest(url: comps.url!)
            req.httpMethod = "GET"
            req.setValue(mtopUA, forHTTPHeaderField: "User-Agent")
            req.setValue("https://pages-fast.m.taobao.com/", forHTTPHeaderField: "Referer")
            req.setValue(cookieHeader, forHTTPHeaderField: "Cookie")

            let (data, resp) = try await session.data(for: req)
            var gotNewTk = false
            if let http = resp as? HTTPURLResponse {
                let sc = ParcelCookieUtil.extractSetCookieHeaders(from: http)
                let merged = ParcelCookieUtil.mergeSetCookieStrings(existing: "", setCookies: sc)
                let map = ParcelCookieUtil.dictionary(from: merged)
                if let newTk = map["_m_h5_tk"], !newTk.isEmpty {
                    gotNewTk = true
                    lock.withLock {
                        tkCache[cred.token] = (tk: newTk, enc: map["_m_h5_tk_enc"])
                    }
                }
            }

            guard let root = JSONUtil.parse(data) as? [String: Any] else {
                throw ParcelError(.other, "淘宝/菜鸟接口返回格式异常")
            }
            let ret0 = ((root["ret"] as? [Any])?.first as? String) ?? ""
            if ret0.hasPrefix("SUCCESS") {
                return root
            }
            let upper = ret0.uppercased()
            if upper.contains("TOKEN_EMPTY") || upper.contains("TOKEN_EXPIRED") || upper.contains("TOKEN_EXOIRED") {
                if attempt == 0 && gotNewTk { continue }
                lock.withLock { _ = tkCache.removeValue(forKey: cred.token) }
                throw ParcelError(.needRelogin, "淘宝登录状态已过期，请重新登录")
            }
            if upper.contains("SESSION_EXPIRED") {
                lock.withLock { _ = tkCache.removeValue(forKey: cred.token) }
                throw ParcelError(.needRelogin, "淘宝登录已失效，请重新登录")
            }
            if upper.contains("LIMIT") {
                throw ParcelError(.rateLimited, "淘宝接口请求过于频繁，请稍后再试")
            }
            if ret0.lowercased().contains("waybill-5026") || ret0.contains("手淘用户不存在") {
                throw ParcelError(.needActivate, "请先在淘宝 App 中打开一次「菜鸟驿站」激活物流档案")
            }
            throw ParcelError(.other, "淘宝/菜鸟返回异常：\(ret0)")
        }
        throw ParcelError(.needRelogin, "淘宝签名刷新失败，请重新登录")
    }

    private func buildMtopCookie(cred: ParcelCredential) -> (header: String, tk: String) {
        var map = ParcelCookieUtil.dictionary(from: cred.token)
        if let cached = lock.withLock({ tkCache[cred.token] }) {
            map["_m_h5_tk"] = cached.tk
            if let enc = cached.enc, !enc.isEmpty {
                map["_m_h5_tk_enc"] = enc
            } else {
                map.removeValue(forKey: "_m_h5_tk_enc")
            }
        }
        let header = map.map { "\($0.key)=\($0.value)" }.joined(separator: "; ")
        return (header, map["_m_h5_tk"] ?? "")
    }

    // MARK: - Business APIs

    func checkAlive(cred: ParcelCredential) async throws -> Bool {
        do {
            _ = try await mtopRequest(cred: cred, api: "mtop.cainiao.pickup.search.getTimeStamp", dataJson: "{}")
            return true
        } catch let e as ParcelError where e.kind == .needRelogin {
            return false
        }
    }

    func fetchIdentityCode(cred: ParcelCredential) async throws -> ParcelIdentityCode {
        let root = try await mtopRequest(cred: cred, api: "mtop.cainiao.pickup.identity.getIdentityMessage", dataJson: "{}")
        let d1 = root["data"] as? [String: Any]
        let d2 = (d1?["data"] as? [String: Any]) ?? d1
        guard let code = d2.flatMap({ JSONUtil.text($0, ["identityCode"]) }), !code.isEmpty else {
            throw ParcelError(.other, "未获取到菜鸟身份码")
        }
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        return ParcelIdentityCode(platform: .taobao, content: code, expireAtMs: nowMs + 180_000)
    }

    func fetchExpressListBatch(cred: ParcelCredential) async throws -> ParcelListBatch {
        var all: [ParcelItem] = []
        var seen = Set<String>()
        var truncated = false
        for page in 1...30 {
            let dataJson = "{\"stationType\":\"XY\",\"pageNo\":\(page),\"pageSize\":10}"
            let root = try await mtopRequest(cred: cred, api: "mtop.cainiao.pickup.search.queryMultiStationPackages", dataJson: dataJson)
            let d1 = root["data"] as? [String: Any]
            let d2 = (d1?["data"] as? [String: Any]) ?? d1 ?? [:]
            let stations = (d2["stationPackageAssembleList"] as? [[String: Any]]) ?? []
            var pageItems: [ParcelItem] = []
            for st in stations {
                let dto = st["stationMessageDTO"] as? [String: Any]
                let stName = dto.flatMap { JSONUtil.text($0, ["stationName", "name"]) }
                    ?? JSONUtil.text(st, ["stationName", "name"])
                    ?? "菜鸟驿站"
                let stAddr = dto.flatMap { JSONUtil.text($0, ["stationAddress", "address"]) }
                    ?? JSONUtil.text(st, ["stationAddress", "address"]) ?? ""
                let groups = (st["groupList"] as? [[String: Any]]) ?? [st]
                for g in groups {
                    let pkgKeys = ["certainPickupWaybillList", "packageList", "packages", "pkgList", "waybillList", "cabinetPackages", "packageDTOList", "mailNoList", "list"]
                    var pkgs: [[String: Any]] = []
                    for k in pkgKeys {
                        if let arr = g[k] as? [[String: Any]], !arr.isEmpty { pkgs = arr; break }
                    }
                    for pkg in pkgs {
                        guard let no = JSONUtil.text(pkg, ["waybillNo", "mailNo"]), !no.isEmpty else { continue }
                        let statusStr = JSONUtil.text(pkg, ["status"])
                        let signTime = JSONUtil.text(pkg, ["signTime"])
                        let pickedFlag = JSONUtil.text(pkg, ["pickedWaybill"]) == "true"
                        let picked = (statusStr != nil && statusStr != "3") || signTime != nil || pickedFlag
                        let cp = JSONUtil.text(pkg, ["upCpCode"])
                        let rawStr = (try? JSONSerialization.data(withJSONObject: pkg)).flatMap { String(data: $0, encoding: .utf8) } ?? ""
                        pageItems.append(ParcelItem(
                            id: no,
                            platform: .taobao,
                            trackingNo: no,
                            status: picked ? .picked : .waitPickup,
                            station: stName,
                            stationAddress: stAddr,
                            pickupCode: ParcelPickupPolicy.usableCode(JSONUtil.text(pkg, ["pickupCode"])),
                            summary: cp.map { "承运：\($0)" } ?? "",
                            imageUrl: JSONUtil.text(pkg, ["inStorePicUrl", "picUrl"]) ?? "",
                            arrivedAtMs: ParcelDateUtil.parseStrictDateTimeMs(JSONUtil.text(pkg, ["collectionTime"])),
                            raw: rawStr
                        ))
                    }
                }
            }
            if pageItems.isEmpty { break }
            var addedNew = false
            for it in pageItems {
                if let k = it.dedupeKey, seen.insert(k).inserted {
                    all.append(it)
                    addedNew = true
                }
            }
            if !addedNew || pageItems.count < 10 { break }
            if page == 30 { truncated = true }
        }
        return ParcelListBatch(items: all, truncated: truncated)
    }

    func fetchPickupCode(cred: ParcelCredential, trackingNo: String) async throws -> String? {
        for page in 1...3 {
            let dataJson = "{\"stationType\":\"XY\",\"pageNo\":\(page),\"pageSize\":10}"
            let root = try await mtopRequest(cred: cred, api: "mtop.cainiao.pickup.search.queryMultiStationPackages", dataJson: dataJson)
            let d1 = root["data"] as? [String: Any]
            let d2 = (d1?["data"] as? [String: Any]) ?? d1 ?? [:]
            for st in (d2["stationPackageAssembleList"] as? [[String: Any]] ?? []) {
                for g in (st["groupList"] as? [[String: Any]] ?? [st]) {
                    for pkg in (g["certainPickupWaybillList"] as? [[String: Any]] ?? []) {
                        if JSONUtil.text(pkg, ["waybillNo", "mailNo"]) == trackingNo,
                           let pc = ParcelPickupPolicy.usableCode(JSONUtil.text(pkg, ["pickupCode"])) {
                            return pc
                        }
                    }
                }
            }
        }
        return nil
    }

    func fetchDetail(cred: ParcelCredential, item: ParcelItem) async throws -> ParcelDetail? {
        guard let rawObj = JSONUtil.parse(item.raw) as? [String: Any],
              let stationId = JSONUtil.text(rawObj, ["stationId"]), !stationId.isEmpty,
              let cpCode = JSONUtil.text(rawObj, ["upCpCode"]), !cpCode.isEmpty else {
            return nil
        }
        let stType = JSONUtil.text(rawObj, ["stationType"]) ?? "YZ"
        let mailNo = (item.trackingNo ?? item.id).trimmed
        let body: [String: Any] = [
            "stationId": stationId,
            "stationType": stType,
            "mailNo": mailNo,
            "cpCode": cpCode,
            "bizVersion": "3.6",
        ]
        let dataJson = String(data: try JSONSerialization.data(withJSONObject: body), encoding: .utf8) ?? "{}"
        let root = try await mtopRequest(cred: cred, api: "mtop.cainiao.pickup.query.logicdetail", dataJson: dataJson)
        let d1 = root["data"] as? [String: Any]
        let d2 = (d1?["data"] as? [String: Any]) ?? d1 ?? [:]
        let basic = d2["pkgBasicInfo"] as? [String: Any]
        let tracks = (d2["pkgLogicDetailList"] as? [[String: Any]] ?? []).map { row in
            ParcelTrackPoint(
                opName: JSONUtil.text(row, ["currentStatus"]) ?? "",
                opTime: JSONUtil.text(row, ["timeNode"]) ?? "",
                description: JSONUtil.text(row, ["traceDesc"]) ?? ""
            )
        }
        return ParcelDetail(
            statusText: basic.flatMap { JSONUtil.text($0, ["pkgStatus"]) } ?? item.status.label,
            receiver: basic.flatMap { JSONUtil.text($0, ["name"]) } ?? "",
            signTimeDesc: basic.flatMap { JSONUtil.text($0, ["signTimeDesc"]) } ?? "",
            tracks: tracks
        )
    }
}
