import Foundation

// MARK: - 京东快递身份码客户端（对齐 Android JdAdapter）

final class JdParcelClient {
    static let shared = JdParcelClient()

    private let appidWx = "wx73247c7819d61796"
    private let pappid = "wxefe655223916819e"
    private let appidNum = "599"
    private let clientVer = "2.0.2"
    private let gsalt = "sb2cwlYyaCSN1KUv5RHG3tmqxfEb8NKN"
    private let miniProgramUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/144.0.0.0 Safari/537.36 MicroMessenger/7.0.20.1781(0x6700143B) MiniProgramEnv/Windows miniProgram/wx73247c7819d61796"

    struct SmsSession {
        var phone: String
        var sid: String
        var salt: String
        var wxToken: String
        var guid: String
        var st: String
        var fp: String
    }

    private let session: URLSession
    private let lock = NSLock()
    private var smsSession: SmsSession?

    private init() {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.httpShouldSetCookies = false
        cfg.httpCookieAcceptPolicy = .never
        cfg.timeoutIntervalForRequest = 20
        cfg.timeoutIntervalForResource = 25
        self.session = URLSession(configuration: cfg)
    }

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

    private func postForm(_ urlStr: String, fields: [(String, String)], guid: String) async throws -> ([String: Any], HTTPURLResponse) {
        var req = URLRequest(url: URL(string: urlStr)!)
        req.httpMethod = "POST"
        req.setValue("application/x-www-form-urlencoded; charset=UTF-8", forHTTPHeaderField: "Content-Type")
        req.setValue(miniProgramUA, forHTTPHeaderField: "User-Agent")
        req.setValue("guid=\(guid); pt_pin=; pt_key=; pt_token=", forHTTPHeaderField: "Cookie")
        req.httpBody = formEncode(fields)
        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else {
            throw ParcelError(.other, "京东响应异常")
        }
        let obj = (JSONUtil.parse(data) as? [String: Any]) ?? [:]
        return (obj, http)
    }

    func prepareSmsLogin(phone: String) async throws -> URL {
        let p = phone.trimmed
        guard p.count == 11, p.allSatisfy(\.isNumber) else {
            throw ParcelError(.other, "请输入正确的 11 位手机号")
        }
        let ts = "\(Int(Date().timeIntervalSince1970))"
        let sign = ParcelCrypto.md5Hex(appidNum + appidWx + clientVer + ts + "34" + "5" + gsalt)
        let (obj, http) = try await postForm("https://wxapplogin.m.jd.com/cgi-bin/v2/login", fields: [
            ("code", ""), ("user_data", ""), ("user_iv", ""), ("eid_token", ""),
            ("returnurl", "/pages/login/web-view/web-view"),
            ("cmd", "34"), ("sub_cmd", "5"), ("gsalt", gsalt),
            ("wxappid", appidWx), ("pappid", pappid), ("appid", appidNum),
            ("client_ver", clientVer), ("ts", ts), ("sign", sign),
        ], guid: "")
        let errCode = Int(JSONUtil.double(obj, ["err_code"]) ?? -1)
        guard errCode == 0 else {
            throw ParcelError(.other, JSONUtil.text(obj, ["err_msg", "msg"]) ?? "京东初始化登录失败（\(errCode)）")
        }
        guard let sid = JSONUtil.text(obj, ["phonelogin_jcap_sid", "login_jcap_sid"]), !sid.isEmpty,
              let salt = JSONUtil.text(obj, ["salt"]), !salt.isEmpty,
              let wxToken = JSONUtil.text(obj, ["wx_token"]), !wxToken.isEmpty else {
            throw ParcelError(.other, "京东登录初始化缺少必要参数")
        }
        let cookies = ParcelCookieUtil.dictionary(from: ParcelCookieUtil.mergeSetCookies(existing: "", response: http))
        let guid = JSONUtil.text(obj, ["guid"]) ?? cookies["guid"] ?? ""

        let devInfo = "{\"account\":\"\(p)\",\"ccode\":\"86\",\"pr\":3,\"scr\":\"393x873,393x836\",\"pt\":\"android\",\"lan\":\"zh_CN\",\"cpu\":\"\",\"dnm\":\"Xiaomi\",\"dbn\":\"Xiaomi\",\"dmd\":\"23127PN0CC\",\"anm\":\"\(appidWx)\",\"avs\":\"8.0.60\",\"os\":\"Android\",\"osv\":\"14\",\"capfp\":\"\",\"mem\":\"12GB\",\"sdv\":\"\"}"
        let tsMs = Int64(Date().timeIntervalSince1970 * 1000)
        let fpPayload = ParcelCrypto.jcapRandom(Int(tsMs % 19)) + ParcelCrypto.jcapPad("\(sid.count)", width: 4) + sid + devInfo + "\(tsMs)"
        let (fpObj, _) = try await postForm("https://wxapplogin.m.jd.com/jcap/cgi-bin/wxapp/fp", fields: [
            ("client", "wxapp"), ("si", sid), ("ct", ParcelCrypto.jcapEncrypt(fpPayload)), ("version", "2"), ("lang", "1"),
        ], guid: guid)
        let fpCode = Int(JSONUtil.double(fpObj, ["code"]) ?? -1)
        guard fpCode == 0,
              let st = JSONUtil.text(fpObj, ["st"]), !st.isEmpty,
              let fp = JSONUtil.text(fpObj, ["fp"]), !fp.isEmpty else {
            throw ParcelError(.other, JSONUtil.text(fpObj, ["msg"]) ?? "京东安全指纹获取失败")
        }
        lock.withLock {
            smsSession = SmsSession(phone: p, sid: sid, salt: salt, wxToken: wxToken, guid: guid, st: st, fp: fp)
        }
        var comps = URLComponents(string: "https://wxapplogin.m.jd.com/jcap/jcap/html/wx-captcha-v1.html")!
        comps.queryItems = [
            URLQueryItem(name: "baseUrl", value: "https://wxapplogin.m.jd.com/jcap"),
            URLQueryItem(name: "si", value: sid),
            URLQueryItem(name: "lang", value: "1"),
            URLQueryItem(name: "client", value: "wxapp"),
            URLQueryItem(name: "st", value: st),
            URLQueryItem(name: "fp", value: fp),
            URLQueryItem(name: "appid", value: appidWx),
        ]
        return comps.url!
    }

    func sendSmsWithVt(_ vt: String) async throws {
        guard let s = lock.withLock({ smsSession }) else {
            throw ParcelError(.other, "京东登录会话已失效，请重新发起")
        }
        let ts = "\(Int(Date().timeIntervalSince1970))"
        let sign = ParcelCrypto.md5Hex(appidNum + appidWx + clientVer + ts + "86" + s.phone + "34" + "10" + s.salt)
        let (obj, _) = try await postForm("https://wxapplogin.m.jd.com/cgi-bin/v2/sendlogincode", fields: [
            ("jcap_sid", s.sid), ("verify_token", vt), ("phone", s.phone),
            ("country_code", "86"), ("wx_token", s.wxToken),
            ("wxappid", appidWx), ("pappid", pappid), ("appid", appidNum),
            ("client_ver", clientVer), ("ts", ts), ("sign", sign),
        ], guid: s.guid)
        let errCode = Int(JSONUtil.double(obj, ["err_code"]) ?? -1)
        guard errCode == 0 else {
            throw ParcelError(.other, JSONUtil.text(obj, ["err_msg", "msg"]) ?? "京东发送短信失败（\(errCode)）")
        }
    }

    func verifySmsCode(_ smsCode: String) async throws -> ParcelCredential {
        guard let s = lock.withLock({ smsSession }) else {
            throw ParcelError(.other, "请先发送京东短信验证码")
        }
        let code = smsCode.trimmed
        guard !code.isEmpty else { throw ParcelError(.other, "请输入短信验证码") }
        let ts = "\(Int(Date().timeIntervalSince1970))"
        let sign = ParcelCrypto.md5Hex(appidNum + appidWx + clientVer + ts + "86" + s.phone + "34" + "11" + s.salt)
        let (obj, http) = try await postForm("https://wxapplogin.m.jd.com/cgi-bin/v2/dophonelogin", fields: [
            ("auth_code", code), ("phone", s.phone), ("country_code", "86"),
            ("agreement", ""), ("wx_token", s.wxToken),
            ("returnurl", "/pages/login/web-view/web-view"),
            ("wxappid", appidWx), ("pappid", pappid), ("appid", appidNum),
            ("client_ver", clientVer), ("ts", ts), ("sign", sign),
        ], guid: s.guid)
        let errCode = Int(JSONUtil.double(obj, ["err_code"]) ?? -1)
        guard errCode == 0 else {
            throw ParcelError(.other, JSONUtil.text(obj, ["err_msg", "msg"]) ?? "京东短信验证失败（\(errCode)）")
        }
        let cookies = ParcelCookieUtil.dictionary(from: ParcelCookieUtil.mergeSetCookies(existing: "", response: http))
        let ptKey = cookies["pt_key"] ?? JSONUtil.text(obj, ["pt_key"]) ?? ""
        let ptPin = cookies["pt_pin"] ?? cookies["pin"] ?? JSONUtil.text(obj, ["pt_pin", "pin"]) ?? ""
        guard !ptKey.isEmpty, !ptPin.isEmpty else {
            throw ParcelError(.other, "京东登录未返回有效凭证")
        }
        return makeManualCredential(ptKey: ptKey, ptPin: ptPin)
    }

    func makeManualCredential(ptKey: String, ptPin: String) -> ParcelCredential {
        let k = ptKey.trimmed
        let p = ptPin.trimmed
        return ParcelCredential(
            platform: .jd,
            token: "pt_key=\(k); pin=\(p)",
            capturedAtMs: Int64(Date().timeIntervalSince1970 * 1000),
            extra: ["pin": p]
        )
    }

    func fetchIdentityCode(cred: ParcelCredential) async throws -> ParcelIdentityCode {
        let map = ParcelCookieUtil.dictionary(from: cred.token)
        let ptKey = map["pt_key"] ?? ""
        let pin = map["pin"] ?? map["pt_pin"] ?? cred.extra["pin"] ?? ""
        guard !ptKey.isEmpty, !pin.isEmpty else {
            throw ParcelError(.needRelogin, "京东凭据不完整，请重新登录")
        }
        var req = URLRequest(url: URL(string: "https://lop-proxy.jd.com/generateIdentityCode")!)
        req.httpMethod = "POST"
        req.setValue("pt_key=\(ptKey); pin=\(pin);", forHTTPHeaderField: "Cookie")
        req.setValue("{\"client\":\"m\"}", forHTTPHeaderField: "ClientInfo")
        req.setValue("{\"appid\":\"2410\",\"ticket_type\":\"m\"}", forHTTPHeaderField: "AppParams")
        req.setValue("convenient-h5.jd.com", forHTTPHeaderField: "LOP-DN")
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = Data("[{\"source\":\"ConvenientH5\",\"jdPin\":-1}]".utf8)
        let (data, resp) = try await session.data(for: req)
        if let http = resp as? HTTPURLResponse, http.statusCode == 401 || http.statusCode == 403 {
            throw ParcelError(.needRelogin, "京东登录已失效，请重新登录")
        }
        let body = HTTP.text(data)
        let low = body.lowercased()
        let reloginHits = ["未登录", "请登录", "重新登录", "登录失效", "登录已过期", "notlogin", "needlogin", "nologin"]
        if reloginHits.contains(where: { low.contains($0) }) {
            throw ParcelError(.needRelogin, "京东登录已失效，请重新登录")
        }
        guard let code = LibParser.firstMatch(body, "\"identityCode\"\\s*:\\s*\"([^\"]+)\""), !code.isEmpty else {
            throw ParcelError(.other, "未获取到京东取件身份码")
        }
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        return ParcelIdentityCode(platform: .jd, content: code, expireAtMs: nowMs + 1_200_000)
    }

    func checkAlive(cred: ParcelCredential) async throws -> Bool {
        do {
            _ = try await fetchIdentityCode(cred: cred)
            return true
        } catch let e as ParcelError where e.kind == .needRelogin {
            return false
        }
    }
}

// MARK: - 顺丰快递客户端（MIMP H5 主路径 + 滑动 Cookie 持久化 + 离线伪动态身份码 + Legacy YJY 回退）

final class SfParcelClient {
    static let shared = SfParcelClient()

    private let mimpBase = "https://mcs-mimp-web.sf-express.com"
    private let legacyBase = "https://ant.yshoufa.com"
    private let mimpUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/144.0.0.0 Safari/537.36"

    private let session: URLSession
    private let lock = NSLock()
    private var preLoginCookies = ""
    private var refreshedMimpCookies: [String: String] = [:]
    private var lastBizCallAt: Double = 0

    private init() {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.httpShouldSetCookies = false
        cfg.httpCookieAcceptPolicy = .never
        cfg.timeoutIntervalForRequest = 20
        cfg.timeoutIntervalForResource = 25
        self.session = URLSession(configuration: cfg)
    }

    private func throttleIfNeeded() async {
        let waitSec: Double = lock.withLock {
            let now = Date().timeIntervalSince1970
            let gap = 3.0 + Double.random(in: 0..<1.0)
            let target = lastBizCallAt + gap
            if target > now {
                lastBizCallAt = target
                return target - now
            }
            lastBizCallAt = now
            return 0
        }
        if waitSec > 0 {
            try? await Task.sleep(nanoseconds: UInt64(waitSec * 1_000_000_000))
        }
    }

    private func mimpPost(path: String, body: [String: Any], cookie: String?, referer: String) async throws -> ([String: Any], HTTPURLResponse) {
        let ts = Int64(Date().timeIntervalSince1970 * 1000)
        var req = URLRequest(url: URL(string: mimpBase + path)!)
        req.httpMethod = "POST"
        req.setValue(mimpUA, forHTTPHeaderField: "User-Agent")
        req.setValue("application/json, text/plain, */*", forHTTPHeaderField: "Accept")
        req.setValue("application/json;charset=UTF-8", forHTTPHeaderField: "Content-Type")
        req.setValue("\(ts)", forHTTPHeaderField: "timestamp")
        req.setValue(ParcelCrypto.sfMimpSignature(timestampMs: ts), forHTTPHeaderField: "signature")
        req.setValue("MCS-MIMP-CORE", forHTTPHeaderField: "sysCode")
        req.setValue("weixin", forHTTPHeaderField: "channel")
        req.setValue("OTHER", forHTTPHeaderField: "platform")
        req.setValue(mimpBase, forHTTPHeaderField: "Origin")
        req.setValue(referer, forHTTPHeaderField: "Referer")
        if let c = cookie, !c.isEmpty { req.setValue(c, forHTTPHeaderField: "Cookie") }
        req.httpBody = try JSONSerialization.data(withJSONObject: body)

        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else {
            throw ParcelError(.other, "顺丰响应异常")
        }
        let obj = (JSONUtil.parse(data) as? [String: Any]) ?? [:]
        return (obj, http)
    }

    private func effectiveCookie(for cred: ParcelCredential) -> String {
        lock.withLock { refreshedMimpCookies[cred.token] ?? cred.token }
    }

    private func updateSlidingCookie(originalToken: String, currentCookie: String, response: HTTPURLResponse) {
        let merged = ParcelCookieUtil.mergeSetCookies(existing: currentCookie, response: response)
        guard !merged.isEmpty, merged != currentCookie else { return }
        lock.withLock { refreshedMimpCookies[originalToken] = merged }
        ParcelCredentialStore.shared.silentlyUpdate(platform: .sf, expectedToken: originalToken) { cred in
            cred.token = merged
        }
    }

    private func classifyMimpFailure(status: Int, obj: [String: Any]) -> ParcelError {
        if status == 401 || status == 403 {
            return ParcelError(.needRelogin, "顺丰登录已过期，请重新登录")
        }
        let ec = JSONUtil.text(obj, ["errorCode", "code"]) ?? ""
        let em = JSONUtil.text(obj, ["errorMessage", "message", "msg"]) ?? ""
        let combined = "\(ec) \(em)".trimmed.lowercased()
        if ["频繁", "限流", "太快", "rate", "limit", "too many", "frequent"].contains(where: { combined.contains($0) }) {
            return ParcelError(.rateLimited, em.isEmpty ? "顺丰请求过于频繁，请稍后再试" : em)
        }
        let reloginWords = [
            "100111", "用户信息失效", "请退出重新进入", "请重新进入", "用户未登录",
            "身份失效", "身份已失效", "登录信息失效", "登录状态失效", "凭证失效", "凭证已失效",
            "未登录", "请登录", "重新登录", "登录失效", "登录已失效", "登录过期", "登录已过期",
            "会话失效", "会话已失效", "会话过期", "session", "token", "unlogin", "nologin",
            "not login", "notlogin", "auth", "401", "403", "s0001", "a0001", "sso",
        ]
        if combined.isEmpty || reloginWords.contains(where: { combined.contains($0) }) {
            return ParcelError(.needRelogin, em.isEmpty ? "顺丰登录会话已失效，请重新登录" : em)
        }
        return ParcelError(.other, em.isEmpty ? "顺丰服务暂忙，请稍后重试" : em)
    }

    // MARK: - MIMP Geetest + SMS Login

    func sendSms(phone: String, geetest: SfGeetestArgs) async throws {
        let p = phone.trimmed
        guard p.count == 11, p.allSatisfy(\.isNumber) else {
            throw ParcelError(.other, "请输入正确的 11 位手机号")
        }
        let (obj, http) = try await mimpPost(
            path: "/mcs-mimp/sendValidCode",
            body: [
                "sendMobile": p,
                "captcha_args": [
                    "lot_number": geetest.lotNumber,
                    "captcha_output": geetest.captchaOutput,
                    "pass_token": geetest.passToken,
                    "gen_time": geetest.genTime,
                ],
            ],
            cookie: nil,
            referer: "\(mimpBase)/login"
        )
        lock.withLock {
            preLoginCookies = ParcelCookieUtil.mergeSetCookies(existing: "", response: http)
        }
        let ok = (obj["success"] as? Bool) != false && (JSONUtil.text(obj, ["errorCode"]) == nil)
        guard ok else {
            throw ParcelError(.other, JSONUtil.text(obj, ["errorMessage", "message", "msg"]) ?? "发送顺丰短信验证码失败")
        }
    }

    func loginWithSms(phone: String, smsCode: String) async throws -> ParcelCredential {
        let p = phone.trimmed
        let code = smsCode.trimmed
        guard p.count == 11, !code.isEmpty else {
            throw ParcelError(.other, "请填写手机号与短信验证码")
        }
        let pre = lock.withLock { preLoginCookies }
        let (obj, http) = try await mimpPost(
            path: "/mcs-mimp/loginByMobile",
            body: ["channel": "WEIXIN", "mobile": p, "validCode": code, "from": "weixin"],
            cookie: pre.isEmpty ? nil : pre,
            referer: "\(mimpBase)/login"
        )
        let merged = ParcelCookieUtil.mergeSetCookies(existing: pre, response: http)
        lock.withLock { preLoginCookies = "" }
        let map = ParcelCookieUtil.dictionary(from: merged)
        let hasSession = ["sessionId", "JSESSIONID", "_login_user_id_"].contains { !(map[$0] ?? "").isEmpty }
        guard hasSession else {
            throw ParcelError(.other, JSONUtil.text(obj, ["errorMessage", "message", "msg"]) ?? "顺丰短信登录失败，请检查验证码")
        }
        var extra: [String: String] = ["mobile": p, "mimp": "1"]
        var cred = ParcelCredential(
            platform: .sf,
            token: merged,
            capturedAtMs: Int64(Date().timeIntervalSince1970 * 1000),
            extra: extra
        )
        // 尝试立马拉取一次身份码，缓存永久 10 位 staticSeg（支持离线身份码）
        if let idRes = try? await fetchMimpIdentityCode(cred: cred),
           let seg = extractStaticSeg(from: idRes.content) {
            extra["staticSeg"] = seg
            cred.extra = extra
            cred.token = effectiveCookie(for: cred)
        }
        return cred
    }

    func makeLegacyCredential(yjyJwt: String) -> ParcelCredential {
        let jwt = yjyJwt.trimmed
        var extra: [String: String] = [:]
        if let exp = ParcelCrypto.decodeJwtExpMs(jwt) {
            extra["exp"] = String(exp)
        }
        return ParcelCredential(
            platform: .sf,
            token: jwt,
            capturedAtMs: Int64(Date().timeIntervalSince1970 * 1000),
            extra: extra
        )
    }

    private func extractStaticSeg(from code: String) -> String? {
        guard let r = code.range(of: "ACS") else { return nil }
        let seg = String(code[r.upperBound...]).trimmed
        return seg.count == 10 ? seg : nil
    }

    // MARK: - Business APIs

    func checkAlive(cred: ParcelCredential) async throws -> Bool {
        if let seg = cred.extra["staticSeg"], seg.count == 10 { return true }
        if cred.extra["mimp"] == "1" { return true }
        if let expStr = cred.extra["exp"], let expMs = Int64(expStr),
           Int64(Date().timeIntervalSince1970 * 1000) >= expMs {
            return false
        }
        return true
    }

    func fetchIdentityCode(cred: ParcelCredential) async throws -> ParcelIdentityCode {
        if let seg = cred.extra["staticSeg"], seg.count == 10 {
            let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
            return ParcelIdentityCode(
                platform: .sf,
                content: ParcelCrypto.sfOfflineIdentityCode(staticSeg: seg),
                expireAtMs: nowMs + 180_000,
                isOfflinePseudoDynamic: true
            )
        }
        if cred.extra["mimp"] == "1" {
            let res = try await fetchMimpIdentityCode(cred: cred)
            if let seg = extractStaticSeg(from: res.content) {
                ParcelCredentialStore.shared.silentlyUpdate(platform: .sf) { c in
                    c.extra["staticSeg"] = seg
                }
            }
            return res
        }
        return try await fetchLegacyIdentityCode(cred: cred)
    }

    private func fetchMimpIdentityCode(cred: ParcelCredential) async throws -> ParcelIdentityCode {
        await throttleIfNeeded()
        let cur = effectiveCookie(for: cred)
        let (obj, http) = try await mimpPost(
            path: "/mcs-mimp/commonPost/~memberManage~studentService~createIdentityCode",
            body: [:],
            cookie: cur,
            referer: "\(mimpBase)/origin/a/mimp-member-right/campusZoneId"
        )
        updateSlidingCookie(originalToken: cred.token, currentCookie: cur, response: http)
        if (obj["success"] as? Bool) == true, let code = JSONUtil.text(obj, ["obj"]), !code.isEmpty {
            let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
            return ParcelIdentityCode(platform: .sf, content: code, expireAtMs: nowMs + 180_000)
        }
        throw classifyMimpFailure(status: http.statusCode, obj: obj)
    }

    func fetchExpressListBatch(cred: ParcelCredential) async throws -> ParcelListBatch {
        if cred.extra["mimp"] == "1" {
            return try await fetchMimpCampusList(cred: cred)
        }
        return try await fetchLegacyList(cred: cred)
    }

    private func fetchMimpCampusList(cred: ParcelCredential) async throws -> ParcelListBatch {
        await throttleIfNeeded()
        let cur = effectiveCookie(for: cred)
        let (obj, http) = try await mimpPost(
            path: "/mcs-mimp/commonPost/~memberManage~studentService~queryStudentWaittingWaybill",
            body: [:],
            cookie: cur,
            referer: "\(mimpBase)/origin/a/mimp-member-right/campusZoneId"
        )
        updateSlidingCookie(originalToken: cred.token, currentCookie: cur, response: http)
        guard (obj["success"] as? Bool) == true else {
            throw classifyMimpFailure(status: http.statusCode, obj: obj)
        }

        var rows: [[String: Any]] = []
        if let arr = obj["obj"] as? [[String: Any]] {
            rows = arr
        } else if let dict = obj["obj"] as? [String: Any] {
            for k in ["list", "records", "waybillList", "rows", "data"] {
                if let arr = dict[k] as? [[String: Any]] { rows = arr; break }
            }
        }

        let items: [ParcelItem] = rows.map { row in
            let store = JSONUtil.text(row, ["storeName"]) ?? "顺丰校园站"
            let isFengchao = JSONUtil.text(row, ["waitingPickType"]) == "1"
            let station = isFengchao ? "\(store)（丰巢柜）" : store
            let pc = ParcelPickupPolicy.usableCode(JSONUtil.text(row, ["pickUpCode"]))
            let fromC = JSONUtil.text(row, ["originateContacts"]).map { "寄 \($0)" }
            let toC = JSONUtil.text(row, ["destinationContacts"]).map { "收 \($0)" }
            let summary = [fromC, toC].compactMap { $0 }.joined(separator: " · ")
            let resolved = SfCampusIdentityResolver.resolve(row, sha256Hex: ParcelCrypto.sha256Hex)
            let rawStr = (try? JSONSerialization.data(withJSONObject: row)).flatMap { String(data: $0, encoding: .utf8) } ?? ""
            return ParcelItem(
                id: resolved.id,
                platform: .sf,
                trackingNo: resolved.trackingNo,
                status: .waitPickup,
                station: station,
                pickupCode: pc,
                summary: summary,
                raw: rawStr
            )
        }
        return ParcelListBatch(items: items, truncated: false)
    }

    // MARK: - Legacy YJY-Auth Fallback

    private func legacyPost(path: String, body: [String: Any], jwt: String) async throws -> [String: Any] {
        await throttleIfNeeded()
        let bodyData = try JSONSerialization.data(withJSONObject: body)
        let bodyStr = String(data: bodyData, encoding: .utf8) ?? "{}"
        let nonce = UUID().uuidString.lowercased()
        let ts = Int64(Date().timeIntervalSince1970 * 1000)
        let sig = ParcelCrypto.sfLegacySign(method: "POST", nonce: nonce, timestampMs: ts, yjyAuth: jwt, bodyJson: bodyStr)

        var req = URLRequest(url: URL(string: legacyBase + path)!)
        req.httpMethod = "POST"
        req.setValue("application/json; charset=UTF-8", forHTTPHeaderField: "Content-Type")
        req.setValue("MD5", forHTTPHeaderField: "X-Ca-Sign-Type")
        req.setValue(nonce, forHTTPHeaderField: "X-Ca-Nonce")
        req.setValue("\(ts)", forHTTPHeaderField: "X-Ca-Timestamp")
        req.setValue(jwt, forHTTPHeaderField: "YJY-Auth")
        req.setValue(sig, forHTTPHeaderField: "X-Ca-Signature")
        req.httpBody = bodyData

        let (data, resp) = try await session.data(for: req)
        if let http = resp as? HTTPURLResponse, http.statusCode == 401 {
            throw ParcelError(.needRelogin, "顺丰登录已过期，请重新登录")
        }
        guard var obj = JSONUtil.parse(data) as? [String: Any] else {
            throw ParcelError(.other, "顺丰接口返回格式异常")
        }
        if let k = JSONUtil.text(obj, ["k"]), let v = JSONUtil.text(obj, ["v"]),
           let dec = ParcelCrypto.sfLegacyDecryptKv(k: k, vBase64: v),
           let inner = JSONUtil.parse(dec) as? [String: Any] {
            obj = inner
        }
        let code = JSONUtil.text(obj, ["code"]) ?? ""
        if code == "e-mini_200_B_101" {
            throw ParcelError(.needRelogin, "顺丰登录已失效，请重新登录")
        }
        let ok = (obj["success"] as? Bool) == true || code == "200"
        if !ok {
            throw ParcelError(.other, JSONUtil.text(obj, ["msg", "message"]) ?? "顺丰接口错误（\(code)）")
        }
        return obj
    }

    private func fetchLegacyIdentityCode(cred: ParcelCredential) async throws -> ParcelIdentityCode {
        let obj = try await legacyPost(path: "/e-mini/mini/credentialPerson", body: [:], jwt: cred.token)
        guard let code = JSONUtil.text(obj, ["data"]), !code.isEmpty else {
            throw ParcelError(.other, "未获取到顺丰身份码")
        }
        if let seg = extractStaticSeg(from: code) {
            ParcelCredentialStore.shared.silentlyUpdate(platform: .sf) { c in c.extra["staticSeg"] = seg }
        }
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        return ParcelIdentityCode(platform: .sf, content: code, expireAtMs: nowMs + 180_000)
    }

    private func fetchLegacyList(cred: ParcelCredential) async throws -> ParcelListBatch {
        let obj = try await legacyPost(path: "/e-mini/mini/searchWaybill", body: ["pageNum": 1, "pageSize": 20, "scanFlag": false], jwt: cred.token)
        let records = ((obj["data"] as? [String: Any])?["records"] as? [[String: Any]]) ?? []
        let items: [ParcelItem] = records.compactMap { row in
            guard let no = JSONUtil.text(row, ["billCode"]), !no.isEmpty else { return nil }
            let state = JSONUtil.text(row, ["state"]) ?? ""
            let outTime = JSONUtil.text(row, ["outTime"])
            let status: ParcelStatus = (state == "already_out_warehouse" || outTime != nil) ? .picked : (state == "wait_out_warehouse" ? .waitPickup : .unknown)
            return ParcelItem(
                id: no,
                platform: .sf,
                trackingNo: no,
                status: status,
                station: JSONUtil.text(row, ["stationName"]) ?? "顺丰驿站",
                pickupCode: ParcelPickupPolicy.usableCode(JSONUtil.text(row, ["pickupCode"])),
                arrivedAtMs: ParcelDateUtil.parseStrictDateTimeMs(JSONUtil.text(row, ["inTime"]))
            )
        }
        return ParcelListBatch(items: items, truncated: false)
    }
}
