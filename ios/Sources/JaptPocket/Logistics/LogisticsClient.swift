import Foundation
import CryptoKit

// MARK: - 后勤综合服务模型（`https://bx.japt.com.cn`，FudEIIS，对齐 Android data/logistics）

struct LogisticsProfile: Codable, Equatable {
    var username: String = ""
    var mobile: String = ""
    var school: String = ""
    var orderCount: Int = 0
    var guestCount: Int = 0
    var lostCount: Int = 0
    var tradCount: Int = 0
}

struct LogisticsAttrNode: Hashable, Identifiable {
    var id: String
    var name: String
    var fatherId: String = ""
    var level: Int = 0
    var children: [LogisticsAttrNode] = []
}

struct RepairOrder: Hashable, Identifiable {
    var id: String
    var status: Int = 0
    var repairTypeId: String = "2000"
    var address: String = ""
    var projectName: String = ""
    var remarks: String = ""
    var star: Int = 0
    var createDate: String = ""
    var realPrice: String = ""

    var statusLabel: String {
        switch status {
        case 0: return "待派单"
        case 1: return "待确认"
        case 2: return "已确认"
        case 3: return "维修完成"
        case 4: return "已作废"
        case 9: return "已撤单"
        default: return "处理中"
        }
    }
    var canCancel: Bool { (0...2).contains(status) }
    var canRate: Bool { status == 3 && star == 0 }
}

struct GuestbookReply: Hashable, Identifiable {
    var id: String
    var type: String = "回复"
    var message: String
    var username: String = ""
    var time: String = ""
    var pinned: Bool = false
}

struct GuestbookPost: Hashable, Identifiable {
    var id: String
    var type: String = "留言"
    var message: String
    var username: String = ""
    var time: String = ""
    var school: String = ""
    var replyCount: Int = 0
    var pinned: Bool = false
    var photos: [String] = []
    var replies: [GuestbookReply] = []
}

struct LostFoundItem: Hashable, Identifiable {
    var id: String
    var typeId: String // "1" 招领, "2" 寻物
    var message: String
    var createDate: String = ""
    var linkMan: String = ""
    var tel: String = ""
    var address: String = ""
    var photos: [String] = []

    var typeLabel: String { typeId == "1" ? "招领" : "寻物" }
}

struct MarketComment: Hashable, Identifiable {
    var id: String
    var username: String = ""
    var message: String
    var time: String = ""
    var isDeleted: Bool = false
}

struct MarketItem: Hashable, Identifiable {
    var id: String
    var commType: String = "qita"
    var degree: String = ""
    var price: String = ""
    var tradingWay: String = ""
    var content: String
    var linkMan: String = ""
    var mobile: String = ""
    var wxqq: String = ""
    var school: String = ""
    var createDate: String = ""
    var hits: Int = 0
    var photos: [String] = []

    static let categories: [(code: String, label: String)] = [
        ("", "全部"), ("shouji", "手机"), ("diannao", "电脑"), ("shuma", "数码"),
        ("fuzhuang", "服装"), ("tushu", "图书"), ("wenti", "文体"), ("che", "代步"),
        ("lipin", "礼品"), ("kaquan", "卡券"), ("qita", "其他"), ("__mine__", "我的"),
    ]
}

// MARK: - 客户端

final class LogisticsClient {
    static let shared = LogisticsClient()

    private struct BxSession {
        var token: String
        var prikey: String
        var casVersion: Int
        var profile: LogisticsProfile
    }

    private final class RedirectBlocker: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }

    private static let readWhitelist: Set<String> = [
        "/api/member/get", "/api/attr/get", "/api/order/get",
        "/api/guestbook/get", "/api/lost/get", "/api/oldtrading/get",
        "/api/oldtrading/leavemsg/get",
    ]

    private let blocker = RedirectBlocker()
    private let mutex = AsyncMutex()
    private var httpSession: URLSession
    private var activeSession: BxSession?

    private init() {
        httpSession = LogisticsClient.makeSession(delegate: blocker)
    }

    private static func makeSession(delegate: RedirectBlocker) -> URLSession {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 18
        cfg.timeoutIntervalForResource = 40
        cfg.httpShouldSetCookies = true
        cfg.httpCookieAcceptPolicy = .always
        return URLSession(configuration: cfg, delegate: delegate, delegateQueue: nil)
    }

    func resetSession() {
        activeSession = nil
        httpSession.invalidateAndCancel()
        httpSession = LogisticsClient.makeSession(delegate: blocker)
    }

    static func resolvePhotoURLs(_ raw: String?) -> [String] {
        guard let raw = raw?.trimmed, !raw.isEmpty else { return [] }
        return raw.split(separator: "|").compactMap { part in
            let p = String(part).trimmed
            guard !p.isEmpty else { return nil }
            if p.lowercased().hasPrefix("http") { return p }
            let clean = p
                .replacingOccurrences(of: "../img_upload/", with: "")
                .replacingOccurrences(of: "/img_upload/", with: "")
                .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            return "\(SchoolConfig.bxBase)/img_upload/\(clean)"
        }
    }

    // MARK: - 认证与签名

    private func ensureSession(casVersion: Int, force: Bool, ticketProvider: @escaping (String) async throws -> String) async throws -> BxSession {
        if let s = activeSession, !force, s.casVersion == casVersion { return s }
        await mutex.acquire()
        defer { mutex.release() }
        if let s = activeSession, !force, s.casVersion == casVersion { return s }
        if force || activeSession?.casVersion != casVersion { resetSession() }

        // 1. 探测 SSO 入口
        var probeReq = URLRequest(url: URL(string: SchoolConfig.bxSSOURL)!)
        probeReq.setValue(SchoolConfig.mobileUserAgent, forHTTPHeaderField: "User-Agent")
        let (pData, pResp) = try await httpSession.data(for: probeReq)
        guard let pHttp = pResp as? HTTPURLResponse else { throw AppError.network("后勤服务响应异常") }
        let loc = pHttp.value(forHTTPHeaderField: "Location")
        var ssoId = extractSsoId(loc) ?? extractSsoId(HTTP.text(pData))

        if ssoId == nil {
            let service = PortalWire.casServiceFrom(loc) ?? SchoolConfig.bxSSOURL
            let st = try await ticketProvider(service)
            var current = PortalWire.appendCasTicket(service, st)
            for _ in 0..<7 {
                guard let u = URL(string: current) else { break }
                var req = URLRequest(url: u)
                req.setValue(SchoolConfig.mobileUserAgent, forHTTPHeaderField: "User-Agent")
                let (d, r) = try await httpSession.data(for: req)
                guard let h = r as? HTTPURLResponse else { break }
                let nextLoc = h.value(forHTTPHeaderField: "Location")
                if let found = extractSsoId(nextLoc) ?? extractSsoId(h.url?.absoluteString) ?? extractSsoId(HTTP.text(d)) {
                    ssoId = found
                    break
                }
                if [301, 302, 303, 307, 308].contains(h.statusCode), let nl = nextLoc,
                   let resolved = URL(string: nl, relativeTo: u)?.absoluteURL,
                   resolved.absoluteString.lowercased().hasPrefix(SchoolConfig.bxBase.lowercased()) {
                    current = resolved.absoluteString
                    continue
                }
                break
            }
        }
        guard let validSsoId = ssoId, !validSsoId.isEmpty else {
            throw AppError.reLogin("后勤单点登录未能换取 ssoid，请重新登录统一身份认证")
        }

        // 2. 用 ssoid 换 token + prikey
        let loginBody = try JSONSerialization.data(withJSONObject: ["logintype": "sso", "canal": "weixin", "loginname": validSsoId])
        var loginReq = URLRequest(url: URL(string: "\(SchoolConfig.bxBase)/api/member/login")!)
        loginReq.httpMethod = "POST"
        loginReq.httpBody = loginBody
        loginReq.setValue("application/x-www-form-urlencoded; charset=UTF-8", forHTTPHeaderField: "Content-Type")
        loginReq.setValue(SchoolConfig.mobileUserAgent, forHTTPHeaderField: "User-Agent")
        loginReq.setValue("XMLHttpRequest", forHTTPHeaderField: "X-Requested-With")
        loginReq.setValue("\(SchoolConfig.bxBase)/main/index.html", forHTTPHeaderField: "Referer")
        loginReq.setValue(SchoolConfig.bxBase, forHTTPHeaderField: "Origin")
        let (lData, lResp) = try await httpSession.data(for: loginReq)
        guard let lHttp = lResp as? HTTPURLResponse, (200..<300).contains(lHttp.statusCode),
              let root = JSONUtil.parse(lData) as? [String: Any],
              let dataObj = root["data"] as? [String: Any],
              let tokObj = dataObj["token"] as? [String: Any],
              let token = JSONUtil.stringValue(tokObj["token"]), !token.isEmpty,
              let prikey = JSONUtil.stringValue(tokObj["prikey"]), !prikey.isEmpty else {
            let msg = (JSONUtil.parse(lData) as? [String: Any]).flatMap { JSONUtil.text($0, ["message", "msg"]) } ?? "后勤登录失败"
            throw AppError.business(msg)
        }
        let uinfo = dataObj["userinfo"] as? [String: Any] ?? [:]
        let prof = LogisticsProfile(
            username: JSONUtil.text(uinfo, ["username", "name"]) ?? "",
            mobile: JSONUtil.text(uinfo, ["mobile", "tel"]) ?? "",
            school: JSONUtil.text(uinfo, ["school"]) ?? ""
        )
        let session = BxSession(token: token, prikey: prikey, casVersion: casVersion, profile: prof)
        activeSession = session
        return session
    }

    private func extractSsoId(_ text: String?) -> String? {
        guard let t = text, !t.isEmpty else { return nil }
        return LibParser.firstMatch(t, "ssoid=([A-Za-z0-9_-]{8,128})")
    }

    private func post(path: String, json: [String: Any]? = nil, casVersion: Int, ticketProvider: @escaping (String) async throws -> String) async throws -> Any? {
        let isRead = Self.readWhitelist.contains(path)
        let s = try await ensureSession(casVersion: casVersion, force: false, ticketProvider: ticketProvider)
        do {
            return try await postOnce(path: path, json: json, session: s)
        } catch let e as AppError where e.isReLogin {
            if isRead {
                let fresh = try await ensureSession(casVersion: casVersion, force: true, ticketProvider: ticketProvider)
                return try await postOnce(path: path, json: json, session: fresh)
            } else {
                resetSession()
                throw AppError.reLogin("后勤会话已失效，请先刷新列表确认未重复提交后再重试")
            }
        } catch {
            if !isRead {
                throw AppError.outcomeUnknown("提交结果待确认：网络异常，请先刷新列表核对是否已提交成功。")
            }
            throw error
        }
    }

    private func postOnce(path: String, json: [String: Any]?, session: BxSession) async throws -> Any? {
        let nowSecMs = (Int64(Date().timeIntervalSince1970 * 1000) / 1000) * 1000
        let ts = String(nowSecMs)
        let signRaw = session.token + ts + session.prikey
        let sign = Insecure.MD5.hash(data: Data(signRaw.utf8)).map { String(format: "%02x", $0) }.joined()

        var req = URLRequest(url: URL(string: SchoolConfig.bxBase + path)!)
        req.httpMethod = "POST"
        if let json {
            req.httpBody = try JSONSerialization.data(withJSONObject: json)
        } else {
            req.httpBody = Data()
        }
        req.setValue("application/x-www-form-urlencoded; charset=UTF-8", forHTTPHeaderField: "Content-Type")
        req.setValue("application/json, text/javascript, */*; q=0.01", forHTTPHeaderField: "Accept")
        req.setValue(SchoolConfig.mobileUserAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("XMLHttpRequest", forHTTPHeaderField: "X-Requested-With")
        req.setValue("\(SchoolConfig.bxBase)/main/index.html", forHTTPHeaderField: "Referer")
        req.setValue(SchoolConfig.bxBase, forHTTPHeaderField: "Origin")
        req.setValue(session.token, forHTTPHeaderField: "token")
        req.setValue(ts, forHTTPHeaderField: "timestamp")
        req.setValue(sign, forHTTPHeaderField: "sign")

        let (data, resp) = try await httpSession.data(for: req)
        guard let http = resp as? HTTPURLResponse else { throw AppError.network("后勤服务响应异常") }
        if http.statusCode == 401 || http.statusCode == 403 || (300..<400).contains(http.statusCode) {
            throw AppError.reLogin("后勤会话已失效")
        }
        guard (200..<300).contains(http.statusCode) else {
            throw AppError.network("后勤服务返回 HTTP \(http.statusCode)")
        }
        guard let obj = JSONUtil.parse(data) as? [String: Any] else {
            throw AppError.parse("后勤接口返回非 JSON 数据")
        }
        let code = JSONUtil.text(obj, ["resultCode", "code"]).flatMap(Int.init) ?? -1
        let msg = JSONUtil.text(obj, ["message", "msg"]) ?? ""
        if code == 10000 { throw AppError.reLogin(msg.isEmpty ? "后勤会话已失效" : msg) }
        guard code == 0 else { throw AppError.business(msg.isEmpty ? "后勤请求失败（code \(code)）" : msg) }
        return obj["data"]
    }

    // MARK: - 业务方法

    func fetchProfile(casVersion: Int, ticket: @escaping (String) async throws -> String) async throws -> LogisticsProfile {
        let data = try await post(path: "/api/member/get", casVersion: casVersion, ticketProvider: ticket)
        let d = data as? [String: Any] ?? [:]
        let amt = d["amount"] as? [String: Any] ?? [:]
        return LogisticsProfile(
            username: JSONUtil.text(d, ["username", "name"]) ?? activeSession?.profile.username ?? "",
            mobile: JSONUtil.text(d, ["mobile", "tel"]) ?? activeSession?.profile.mobile ?? "",
            school: JSONUtil.text(d, ["school"]) ?? activeSession?.profile.school ?? "",
            orderCount: JSONUtil.stringValue(amt["order"]).flatMap(Int.init) ?? 0,
            guestCount: JSONUtil.stringValue(amt["guest"]).flatMap(Int.init) ?? 0,
            lostCount: JSONUtil.stringValue(amt["lost"]).flatMap(Int.init) ?? 0,
            tradCount: JSONUtil.stringValue(amt["trad"]).flatMap(Int.init) ?? 0
        )
    }

    func fetchAttrTree(casVersion: Int, ticket: @escaping (String) async throws -> String) async throws -> [LogisticsAttrNode] {
        let data = try await post(path: "/api/attr/get", casVersion: casVersion, ticketProvider: ticket)
        guard let arr = data as? [[String: Any]] else { return [] }
        return arr.compactMap(parseAttrNode)
    }

    private func parseAttrNode(_ d: [String: Any]) -> LogisticsAttrNode? {
        guard let id = JSONUtil.text(d, ["attrid", "AttrID", "id"]), !id.isEmpty,
              let name = JSONUtil.text(d, ["name", "AttrName", "attrname"]), !name.isEmpty else { return nil }
        let children = (d["children"] as? [[String: Any]] ?? []).compactMap(parseAttrNode)
        return LogisticsAttrNode(
            id: id,
            name: name,
            fatherId: JSONUtil.text(d, ["fatherid", "FatherID"]) ?? "",
            level: JSONUtil.text(d, ["attrlevel", "AttrLevel"]).flatMap(Int.init) ?? 0,
            children: children
        )
    }

    func fetchOrders(casVersion: Int, ticket: @escaping (String) async throws -> String) async throws -> [RepairOrder] {
        let data = try await post(path: "/api/order/get", casVersion: casVersion, ticketProvider: ticket)
        let rows = (data as? [[String: Any]]) ?? ((data as? [String: Any])?["list"] as? [[String: Any]]) ?? []
        return rows.compactMap { r in
            guard let id = JSONUtil.text(r, ["id", "oid"]), !id.isEmpty else { return nil }
            let items = r["repairsitem"] as? [[String: Any]] ?? []
            let firstProj = items.first.map {
                [JSONUtil.text($0, ["pname1"]), JSONUtil.text($0, ["pname2"]), JSONUtil.text($0, ["pname3"])]
                    .compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " / ")
            } ?? ""
            return RepairOrder(
                id: id,
                status: JSONUtil.text(r, ["status"]).flatMap(Int.init) ?? 0,
                repairTypeId: JSONUtil.text(r, ["repairstypeid"]) ?? "2000",
                address: JSONUtil.text(r, ["address", "school"]) ?? "",
                projectName: firstProj.isEmpty ? (JSONUtil.text(r, ["repairsprojectname"]) ?? "校园报修") : firstProj,
                remarks: JSONUtil.text(r, ["remarks"]) ?? "",
                star: JSONUtil.text(r, ["star"]).flatMap(Int.init) ?? 0,
                createDate: JSONUtil.text(r, ["createdate", "CreateDate", "createtime"]) ?? "",
                realPrice: JSONUtil.text(r, ["realprice"]) ?? ""
            )
        }
    }

    func createRepairOrder(payload: [String: Any], casVersion: Int, ticket: @escaping (String) async throws -> String) async throws {
        _ = try await post(path: "/api/order/create", json: payload, casVersion: casVersion, ticketProvider: ticket)
    }

    func cancelOrder(oid: String, casVersion: Int, ticket: @escaping (String) async throws -> String) async throws {
        _ = try await post(path: "/api/order/put", json: ["oid": oid, "act": "cancellations", "star": 0], casVersion: casVersion, ticketProvider: ticket)
    }

    func evaluateOrder(oid: String, star: Int, repaired: Bool, review: String, casVersion: Int, ticket: @escaping (String) async throws -> String) async throws {
        _ = try await post(path: "/api/order/put", json: [
            "oid": oid, "act": "evaluate", "star": min(max(star, 1), 5),
            "represult": repaired ? "1" : "2", "review": review.trimmed,
        ], casVersion: casVersion, ticketProvider: ticket)
    }

    // MARK: 意见通

    func fetchGuestbook(filter: String, casVersion: Int, ticket: @escaping (String) async throws -> String) async throws -> [GuestbookPost] {
        let body: [String: Any] = filter == "__mine__" ? ["scon": "myaccount"] : ["scon": "public", "type": filter]
        let data = try await post(path: "/api/guestbook/get", json: body, casVersion: casVersion, ticketProvider: ticket)
        return parseGuestbookList(data)
    }

    func fetchGuestbookDetail(gid: String, casVersion: Int, ticket: @escaping (String) async throws -> String) async throws -> GuestbookPost? {
        let data = try await post(path: "/api/guestbook/get", json: ["scon": "public", "gid": gid], casVersion: casVersion, ticketProvider: ticket)
        return parseGuestbookList(data).first
    }

    func createGuestbook(type: String, message: String, casVersion: Int, ticket: @escaping (String) async throws -> String) async throws {
        _ = try await post(path: "/api/guestbook/create", json: ["type": type, "msg": message.trimmed, "msg_photo": ""], casVersion: casVersion, ticketProvider: ticket)
    }

    func replyGuestbook(gid: String, message: String, casVersion: Int, ticket: @escaping (String) async throws -> String) async throws {
        _ = try await post(path: "/api/guestbook/create", json: ["type": "回复", "msg": message.trimmed, "repid": gid], casVersion: casVersion, ticketProvider: ticket)
    }

    func deleteGuestbook(id: String, casVersion: Int, ticket: @escaping (String) async throws -> String) async throws {
        _ = try await post(path: "/api/guestbook/delete", json: ["id": id], casVersion: casVersion, ticketProvider: ticket)
    }

    private func parseGuestbookList(_ data: Any?) -> [GuestbookPost] {
        let rows: [[String: Any]]
        if let arr = data as? [[String: Any]] { rows = arr }
        else if let d = data as? [String: Any] { rows = [d] }
        else { rows = [] }
        return rows.compactMap { r in
            guard let id = JSONUtil.text(r, ["id", "gid"]), !id.isEmpty else { return nil }
            let rawReplies = r["remsgItem"] as? [[String: Any]] ?? []
            let replies: [GuestbookReply] = rawReplies.compactMap { rr in
                guard let rid = JSONUtil.text(rr, ["id"]), !rid.isEmpty else { return nil }
                return GuestbookReply(
                    id: rid,
                    type: JSONUtil.text(rr, ["type"]) ?? "回复",
                    message: JSONUtil.text(rr, ["msg", "message"]) ?? "",
                    username: JSONUtil.text(rr, ["uname", "username"]) ?? "",
                    time: JSONUtil.text(rr, ["lt", "createtime", "createdate"]) ?? "",
                    pinned: JSONUtil.text(rr, ["top"]) == "1"
                )
            }
            return GuestbookPost(
                id: id,
                type: JSONUtil.text(r, ["type"]) ?? "留言",
                message: JSONUtil.text(r, ["msg", "message"]) ?? "",
                username: JSONUtil.text(r, ["uname", "username"]) ?? "",
                time: JSONUtil.text(r, ["lt", "createtime", "createdate"]) ?? "",
                school: JSONUtil.text(r, ["school"]) ?? "",
                replyCount: JSONUtil.text(r, ["count"]).flatMap(Int.init) ?? replies.count,
                pinned: JSONUtil.text(r, ["top"]) == "1",
                photos: Self.resolvePhotoURLs(JSONUtil.text(r, ["photoitem", "msg_photo"])),
                replies: replies
            )
        }
    }

    // MARK: 失物招领

    func fetchLostFound(filter: String, casVersion: Int, ticket: @escaping (String) async throws -> String) async throws -> [LostFoundItem] {
        let body: [String: Any] = filter == "__mine__" ? ["scon": "myaccount"] : ["scon": "public", "type": filter]
        let data = try await post(path: "/api/lost/get", json: body, casVersion: casVersion, ticketProvider: ticket)
        let rows = data as? [[String: Any]] ?? []
        return rows.compactMap { r in
            guard let id = JSONUtil.text(r, ["ID", "id"]), !id.isEmpty else { return nil }
            return LostFoundItem(
                id: id,
                typeId: JSONUtil.text(r, ["TypeID", "typeid", "type"]) ?? "1",
                message: JSONUtil.text(r, ["Message", "message", "msg"]) ?? "",
                createDate: JSONUtil.text(r, ["CreateDate", "createdate", "createtime"]) ?? "",
                linkMan: JSONUtil.text(r, ["LinkMan", "linkman", "username"]) ?? "",
                tel: JSONUtil.text(r, ["Tel", "tel", "mobile"]) ?? "",
                address: JSONUtil.text(r, ["Address", "address", "school"]) ?? "",
                photos: Self.resolvePhotoURLs(JSONUtil.text(r, ["PhotoUrl", "photourl", "photoitem"]))
            )
        }
    }

    func createLostFound(typeId: String, message: String, linkMan: String, tel: String, address: String, casVersion: Int, ticket: @escaping (String) async throws -> String) async throws {
        _ = try await post(path: "/api/lost/create", json: [
            "typeid": typeId, "msg": message.trimmed, "linkman": linkMan.trimmed,
            "tel": tel.trimmed, "address": address.trimmed, "photourl": "",
        ], casVersion: casVersion, ticketProvider: ticket)
    }

    func deleteLostFound(id: String, casVersion: Int, ticket: @escaping (String) async throws -> String) async throws {
        _ = try await post(path: "/api/lost/del", json: ["id": id], casVersion: casVersion, ticketProvider: ticket)
    }

    // MARK: 二手市场

    func fetchMarket(category: String, casVersion: Int, ticket: @escaping (String) async throws -> String) async throws -> [MarketItem] {
        let body: [String: Any] = category == "__mine__"
            ? ["scon": "myaccount", "comm_type": ""]
            : ["scon": "public", "comm_type": category, "sort": "asc"]
        let data = try await post(path: "/api/oldtrading/get", json: body, casVersion: casVersion, ticketProvider: ticket)
        let rows = data as? [[String: Any]] ?? []
        return rows.compactMap { r in
            guard let id = JSONUtil.text(r, ["id"]), !id.isEmpty else { return nil }
            return MarketItem(
                id: id,
                commType: JSONUtil.text(r, ["comm_type"]) ?? "qita",
                degree: JSONUtil.text(r, ["comm_degree"]) ?? "",
                price: JSONUtil.text(r, ["comm_price"]) ?? "",
                tradingWay: JSONUtil.text(r, ["tradingway"]) ?? "",
                content: JSONUtil.text(r, ["comm_content", "content"]) ?? "",
                linkMan: JSONUtil.text(r, ["linkman", "username"]) ?? "",
                mobile: JSONUtil.text(r, ["mobile", "tel"]) ?? "",
                wxqq: JSONUtil.text(r, ["wxqq"]) ?? "",
                school: JSONUtil.text(r, ["school"]) ?? "",
                createDate: JSONUtil.text(r, ["createdate", "createtime"]) ?? "",
                hits: JSONUtil.text(r, ["hits"]).flatMap(Int.init) ?? 0,
                photos: Self.resolvePhotoURLs(JSONUtil.text(r, ["comm_photo"]))
            )
        }
    }

    func createMarketItem(type: String, degree: String, way: String, price: String, content: String, linkMan: String, mobile: String, wxqq: String, casVersion: Int, ticket: @escaping (String) async throws -> String) async throws {
        _ = try await post(path: "/api/oldtrading/create", json: [
            "comm_type": type, "comm_degree": degree, "tradingway": way,
            "comm_price": price.trimmed, "validdays": "7", "comm_content": content.trimmed,
            "linkman": linkMan.trimmed, "mobile": mobile.trimmed, "wxqq": wxqq.trimmed,
            "comm_photo": "", "id": "",
        ], casVersion: casVersion, ticketProvider: ticket)
    }

    func deleteMarketItem(id: String, casVersion: Int, ticket: @escaping (String) async throws -> String) async throws {
        _ = try await post(path: "/api/oldtrading/delete", json: ["id": id], casVersion: casVersion, ticketProvider: ticket)
    }

    func fetchMarketComments(tradId: String, casVersion: Int, ticket: @escaping (String) async throws -> String) async throws -> [MarketComment] {
        _ = try? await post(path: "/api/oldtrading/put", json: ["id": tradId, "act": "counter"], casVersion: casVersion, ticketProvider: ticket)
        let data = try await post(path: "/api/oldtrading/leavemsg/get", json: ["tradid": tradId], casVersion: casVersion, ticketProvider: ticket)
        let rows = data as? [[String: Any]] ?? []
        return rows.compactMap { r in
            guard let id = JSONUtil.text(r, ["id"]), !id.isEmpty else { return nil }
            return MarketComment(
                id: id,
                username: JSONUtil.text(r, ["username", "uname"]) ?? "",
                message: JSONUtil.text(r, ["message", "msg"]) ?? "",
                time: JSONUtil.text(r, ["createtime", "createdate"]) ?? "",
                isDeleted: JSONUtil.text(r, ["isdel"]) == "1"
            )
        }
    }

    func addMarketComment(tradId: String, message: String, casVersion: Int, ticket: @escaping (String) async throws -> String) async throws {
        _ = try await post(path: "/api/oldtrading/leavemsg/create", json: ["msg": message.trimmed, "tradid": tradId], casVersion: casVersion, ticketProvider: ticket)
    }
}
