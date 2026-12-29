import Foundation

// MARK: - 校园卡与吉职码数据模型（对齐 Android data/card + data/campuscode）

struct WanxiaoSession: Codable, Equatable {
    var phone: String = ""
    /// 握手阶段返回的 sessionId，后续 YKT/ecardh5 全部用它作为 token（绝不用 user.token）。
    var sessionId: String = ""
    var appKey: String = ""
    var deviceId: String = ""
    var updatedAt: Double = 0

    var isLoggedIn: Bool { !sessionId.trimmed.isEmpty }
}

struct CampusCardInfo: Codable, Equatable {
    var holderName: String = ""
    var studentNo: String = ""
    var schoolName: String = ""
    var cardNo: String = ""
    var mainBalanceYuan: Double = 0
    var subsidyBalanceYuan: Double = 0
    var totalBalanceYuan: Double = 0
    var statusLabel: String = "正常"
    var validDate: String = ""
    var sourceLabel: String = "完美校园"
    var updatedAt: Double = 0
}

struct CampusCardBill: Codable, Hashable, Identifiable {
    var id: String
    var title: String
    var merchant: String = ""
    var amountYuan: Double = 0
    var isExpense: Bool = true
    var timeText: String = ""
    var balanceAfterYuan: Double? = nil
    var cardKind: String = "校园卡"
}

struct CampusCardSnapshot: Codable {
    var info: CampusCardInfo = CampusCardInfo()
    var bills: [CampusCardBill] = []
}

struct CampusCodePayResult: Equatable {
    var payCode: String
    var refreshSeconds: Int
    var holderName: String
    var studentNo: String
    var title: String
    var fetchedAt: Date
}

enum CampusCodeState: Equatable {
    case idle
    case loading(String)
    case ready(CampusCodePayResult)
    case needsSms(mobile: String, hint: String)
    case needsCardPassword(rsaPublicKey: String, deviceId: String, title: String)
    case error(String)
}

// MARK: - 完美校园客户端（校园卡 + 吉职码）

final class WanxiaoCardClient {
    static let shared = WanxiaoCardClient()

    private static let ecardUA = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/127.0.0.0 Mobile Safari/537.36 Wanxiao/5.8.6"
    private static let dalvikUA = "Dalvik/2.1.0 (Linux; U; Android 14; Pixel_8 Build/UQ1A.240205.002)"
    private static let deviceModel = "Pixel 8"

    private static let sessionKeychainService = "com.japt.pocket.ios.wanxiao"
    private static let sessionKeychainAccount = "session.v1"
    private static let sessionFallbackFile = "wanxiao-session.secure.json"
    private static let snapshotFile = "wanxiao-card-snapshot.json"
    private static let deviceIdDefaultsKey = "japt.wanxiao.deviceId"
    private static let vcardDeviceIdDefaultsKey = "japt.wanxiao.vcardDeviceId."

    private struct PendingSms {
        let phone: String
        let sessionId: String
        let appKey: String
        let host: String
        let issuedAt: Date
    }

    private let httpSession: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 18
        cfg.timeoutIntervalForResource = 35
        cfg.httpShouldSetCookies = false
        return URLSession(configuration: cfg)
    }()

    private var ecardSession: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 18
        cfg.timeoutIntervalForResource = 35
        cfg.httpShouldSetCookies = true
        cfg.httpCookieAcceptPolicy = .always
        return URLSession(configuration: cfg)
    }()

    private var pendingSms: PendingSms?
    private var cachedEcardToken: String = ""
    private var cachedRsaPublicKey: String = ""
    private var cachedHolderName: String = ""
    private var cachedStudentNo: String = ""
    private var cachedQrTitle: String = "吉职码"

    private init() {}

    // MARK: - 本地凭据与缓存

    func deviceId() -> String {
        if let saved = UserDefaults.standard.string(forKey: Self.deviceIdDefaultsKey), saved.count == 36 {
            return saved
        }
        let fresh = UUID().uuidString.lowercased()
        UserDefaults.standard.set(fresh, forKey: Self.deviceIdDefaultsKey)
        return fresh
    }

    func loadSession() -> WanxiaoSession? {
        let data = KeychainStore.load(service: Self.sessionKeychainService, account: Self.sessionKeychainAccount)
            ?? DiskStore.readRaw(name: Self.sessionFallbackFile)
        guard let d = data else { return nil }
        return try? JSONDecoder().decode(WanxiaoSession.self, from: d)
    }

    func saveSession(_ session: WanxiaoSession) {
        guard let data = try? JSONEncoder().encode(session) else { return }
        if KeychainStore.save(data, service: Self.sessionKeychainService, account: Self.sessionKeychainAccount) {
            DiskStore.delete(name: Self.sessionFallbackFile)
        } else {
            DiskStore.writeRaw(data, name: Self.sessionFallbackFile)
        }
    }

    func clearSession() {
        KeychainStore.delete(service: Self.sessionKeychainService, account: Self.sessionKeychainAccount)
        DiskStore.delete(name: Self.sessionFallbackFile)
        DiskStore.delete(name: Self.snapshotFile)
        resetEcardSession()
    }

    func loadSnapshot() -> CampusCardSnapshot? {
        DiskStore.load(CampusCardSnapshot.self, name: Self.snapshotFile)
    }

    func saveSnapshot(_ snap: CampusCardSnapshot) {
        DiskStore.save(snap, name: Self.snapshotFile)
    }

    private func resetEcardSession() {
        ecardSession.invalidateAndCancel()
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 18
        cfg.timeoutIntervalForResource = 35
        cfg.httpShouldSetCookies = true
        cfg.httpCookieAcceptPolicy = .always
        ecardSession = URLSession(configuration: cfg)
        cachedEcardToken = ""
    }

    // MARK: - 1. 密钥交换 & 登录

    private func exchangeKey() async throws -> (sessionId: String, appKey: String) {
        guard let kp = WanxiaoCrypto.generateRSA1024() else {
            throw AppError.business("RSA 密钥初始化失败")
        }
        let body = try JSONSerialization.data(withJSONObject: ["key": kp.spkiBase64])
        var req = URLRequest(url: URL(string: "https://server.17wanxiao.com/campus/cam_iface46/exchangeSecretkey.action")!)
        req.httpMethod = "POST"
        req.httpBody = body
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.setValue(Self.dalvikUA, forHTTPHeaderField: "User-Agent")
        let (data, resp) = try await httpSession.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else { throw AppError.network("完美校园握手失败（HTTP \(code)）") }
        let cipherB64 = HTTP.text(data)
        guard let decrypted = WanxiaoCrypto.rsaDecrypt(base64Cipher: cipherB64, privateKey: kp.privateKey),
              let obj = JSONUtil.parse(decrypted) as? [String: Any],
              let sid = JSONUtil.stringValue(obj["session"]), !sid.isEmpty,
              let rawKey = JSONUtil.stringValue(obj["key"]), rawKey.count >= 24 else {
            throw AppError.parse("完美校园握手响应解析失败")
        }
        return (sid, String(rawKey.prefix(24)))
    }

    func sendSmsCode(phone: String) async throws {
        let clean = phone.trimmed
        guard clean.count == 11, clean.allSatisfy({ $0.isNumber }) else {
            throw AppError.business("请输入 11 位完美校园手机号")
        }
        let (sid, appKey) = try await exchangeKey()
        let plainDict: [String: Any] = [
            "action": "registAndLogin",
            "confirm": false,
            "deviceId": deviceId(),
            "mobile": clean,
            "requestMethod": "cam_iface46/gainMatrixCaptcha543.action",
            "type": "sms",
        ]
        let (obj, usedHost) = try await postSignedWanxiao(
            hosts: ["app.17wanxiao.com", "app.59wanmei.com"],
            path: "/campus/cam_iface46/gainMatrixCaptcha543.action",
            sessionId: sid,
            appKey: appKey,
            plainDict: plainDict
        )
        let codeStr = JSONUtil.stringValue(obj["code_"]) ?? ""
        let resultVal = JSONUtil.stringValue(obj["result_"])?.lowercased()
        guard codeStr == "0" && (resultVal == nil || resultVal == "true") else {
            let msg = JSONUtil.stringValue(obj["message_"]) ?? "验证码发送失败，请稍后重试"
            throw AppError.business(msg)
        }
        pendingSms = PendingSms(phone: clean, sessionId: sid, appKey: appKey, host: usedHost, issuedAt: Date())
    }

    func loginWithSms(phone: String, smsCode: String) async throws -> WanxiaoSession {
        let clean = phone.trimmed
        let code = smsCode.trimmed
        guard let pending = pendingSms, pending.phone == clean, Date().timeIntervalSince(pending.issuedAt) < 600 else {
            throw AppError.business("验证码已过期，请重新获取短信验证码")
        }
        guard !code.isEmpty else { throw AppError.business("请输入短信验证码") }
        let plainDict: [String: Any] = [
            "appCode": "M002",
            "deviceId": deviceId(),
            "netWork": "wifi",
            "qudao": "tencent",
            "requestMethod": "cam_iface46/registerUsersByTelAndLoginNew.action",
            "shebeixinghao": Self.deviceModel,
            "sms": code,
            "systemType": "android",
            "telephoneInfo": "12",
            "telephoneModel": Self.deviceModel,
            "mobile": clean,
            "wanxiaoVersion": 10583101,
        ]
        let hosts = pending.host == "app.59wanmei.com" ? ["app.59wanmei.com", "app.17wanxiao.com"] : ["app.17wanxiao.com", "app.59wanmei.com"]
        let (obj, _) = try await postSignedWanxiao(
            hosts: hosts,
            path: "/campus/cam_iface46/registerUsersByTelAndLoginNew.action",
            sessionId: pending.sessionId,
            appKey: pending.appKey,
            plainDict: plainDict
        )
        let codeStr = JSONUtil.stringValue(obj["code_"]) ?? ""
        let resultVal = JSONUtil.stringValue(obj["result_"])?.lowercased()
        guard codeStr == "0" && resultVal != "false" else {
            throw AppError.business(JSONUtil.stringValue(obj["message_"]) ?? "验证码错误或登录失败")
        }
        if let encData = JSONUtil.stringValue(obj["data"]), !encData.isEmpty {
            guard let dec = WanxiaoCrypto.des3DecryptBase64(encData, appKey: pending.appKey),
                  let parsed = JSONUtil.parse(dec) as? [String: Any],
                  let user = parsed["user"] as? [String: Any],
                  let utok = JSONUtil.stringValue(user["token"]), !utok.isEmpty else {
                throw AppError.business("完美校园登录态校验失败，请重试")
            }
        }
        // 关键：后续 YKT/ecardh5 全部使用握手阶段的 sessionId！
        let session = WanxiaoSession(phone: clean, sessionId: pending.sessionId, appKey: pending.appKey, deviceId: deviceId(), updatedAt: Date().timeIntervalSince1970)
        pendingSms = nil
        saveSession(session)
        return session
    }

    func loginWithPassword(phone: String, password: String) async throws -> WanxiaoSession {
        let clean = phone.trimmed
        guard clean.count == 11, clean.allSatisfy({ $0.isNumber }) else { throw AppError.business("请输入 11 位完美校园手机号") }
        guard !password.isEmpty else { throw AppError.business("请输入完美校园密码") }
        let (sid, appKey) = try await exchangeKey()
        let encChars: [String] = try password.map { ch in
            guard let enc = WanxiaoCrypto.des3EncryptBase64(String(ch), appKey: appKey) else {
                throw AppError.business("密码加密失败")
            }
            return enc
        }
        let plainDict: [String: Any] = [
            "appCode": "M002",
            "deviceId": deviceId(),
            "netWork": "wifi",
            "password": encChars,
            "qudao": "tencent",
            "requestMethod": "cam_iface46/loginnew.action",
            "shebeixinghao": Self.deviceModel,
            "systemType": "android",
            "telephoneInfo": "12",
            "telephoneModel": Self.deviceModel,
            "type": "1",
            "userName": clean,
            "wanxiaoVersion": 10583101,
            "yunyingshang": "07",
        ]
        let (obj, _) = try await postSignedWanxiao(
            hosts: ["app.59wanmei.com", "app.17wanxiao.com"],
            path: "/campus/cam_iface46/loginnew.action",
            sessionId: sid,
            appKey: appKey,
            plainDict: plainDict
        )
        guard JSONUtil.stringValue(obj["result_"])?.lowercased() == "true" else {
            throw AppError.business(JSONUtil.stringValue(obj["message_"]) ?? "完美校园账号或密码错误")
        }
        let session = WanxiaoSession(phone: clean, sessionId: sid, appKey: appKey, deviceId: deviceId(), updatedAt: Date().timeIntervalSince1970)
        saveSession(session)
        return session
    }

    private func postSignedWanxiao(hosts: [String], path: String, sessionId: String, appKey: String, plainDict: [String: Any]) async throws -> ([String: Any], String) {
        let plainData = try JSONSerialization.data(withJSONObject: plainDict)
        guard let plainStr = String(data: plainData, encoding: .utf8),
              let encStr = WanxiaoCrypto.des3EncryptBase64(plainStr, appKey: appKey) else {
            throw AppError.business("请求加密失败")
        }
        let uploadData = try JSONSerialization.data(withJSONObject: ["session": sessionId, "data": encStr])
        let uploadStr = String(data: uploadData, encoding: .utf8) ?? "{}"
        let sign = WanxiaoCrypto.sha256Hex(uploadStr)

        var lastError: Error = AppError.network("连接完美校园失败")
        for (idx, host) in hosts.enumerated() {
            var req = URLRequest(url: URL(string: "https://\(host)\(path)")!)
            req.httpMethod = "POST"
            req.httpBody = uploadData
            req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
            req.setValue(Self.dalvikUA, forHTTPHeaderField: "User-Agent")
            req.setValue(sign, forHTTPHeaderField: "campusSign")
            do {
                let (data, resp) = try await httpSession.data(for: req)
                let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
                if [404, 405, 410, 421].contains(code), idx + 1 < hosts.count { continue }
                guard (200..<300).contains(code) else {
                    throw AppError.network("完美校园服务异常（HTTP \(code)）")
                }
                guard let obj = JSONUtil.parse(data) as? [String: Any] else {
                    throw AppError.parse("完美校园返回非 JSON 响应")
                }
                return (obj, host)
            } catch let e as URLError where idx + 1 < hosts.count && [.cannotFindHost, .dnsLookupFailed, .cannotConnectToHost, .secureConnectionFailed].contains(e.code) {
                lastError = e
                continue
            } catch {
                throw error
            }
        }
        throw lastError
    }

    // MARK: - 2. 校园卡余额与月度账单（YKT_Interface/xyk + 门户兜底）

    func refreshCard(session: WanxiaoSession) async throws -> CampusCardSnapshot {
        let baseData = try await callYkt(token: session.sessionId, method: "XYK_BASE_INFO", param: "{}")
        let wxData = try? await callYkt(token: session.sessionId, method: "WX_BASE_INFO", param: "{}")

        let mainBal = doubleVal(baseData, ["mainFare", "mainfare", "oddfare", "balance"]) ?? 0
        let subBal = doubleVal(baseData, ["subsidyFare", "subsidyfare", "subsidy"]) ?? 0
        let totalBal = ((mainBal + subBal) * 100).rounded() / 100
        let statusCode = JSONUtil.text(baseData, ["status", "cardStatus"]) ?? "1"
        let statusLabel: String
        switch statusCode {
        case "1": statusLabel = "正常"
        case "3": statusLabel = "已挂失"
        case "4": statusLabel = "已冻结"
        case "5": statusLabel = "灰色状态"
        case "6": statusLabel = "已停用"
        case "99": statusLabel = "未发卡"
        default: statusLabel = statusCode.isEmpty ? "正常" : statusCode
        }
        let info = CampusCardInfo(
            holderName: JSONUtil.text(baseData, ["name", "username", "trueName"]) ?? JSONUtil.text(wxData ?? [:], ["name", "trueName", "userName"]) ?? "",
            studentNo: JSONUtil.text(baseData, ["outid", "stuNo"]) ?? JSONUtil.text(wxData ?? [:], ["outid", "stuNo", "account"]) ?? "",
            schoolName: JSONUtil.text(wxData ?? [:], ["customerName", "schoolName"]) ?? "吉安职业技术学院",
            cardNo: JSONUtil.text(baseData, ["cardNo", "cardno", "account"]) ?? "",
            mainBalanceYuan: mainBal,
            subsidyBalanceYuan: subBal,
            totalBalanceYuan: totalBal,
            statusLabel: statusLabel,
            validDate: JSONUtil.text(baseData, ["nouseDate", "validDate"]) ?? "",
            sourceLabel: "完美校园",
            updatedAt: Date().timeIntervalSince1970
        )

        // 拉取本月 + 上月消费记录
        let now = Date()
        let cal = CampusTime.calendar
        let comps = cal.dateComponents([.year, .month], from: now)
        let curMonthStart = cal.date(from: comps) ?? now
        let prevMonthEnd = cal.date(byAdding: .day, value: -1, to: curMonthStart) ?? now
        let prevComps = cal.dateComponents([.year, .month], from: prevMonthEnd)
        let prevMonthStart = cal.date(from: prevComps) ?? prevMonthEnd

        var allBills: [CampusCardBill] = []
        var seen = Set<String>()
        for (start, end) in [(curMonthStart, now), (prevMonthStart, prevMonthEnd)] {
            let beginStr = CampusTime.dayString(start)
            let endStr = CampusTime.dayString(end)
            var beginIndex = 0
            for _ in 0..<5 {
                let param = "{\"beginDate\":\"\(beginStr)\",\"endDate\":\"\(endStr)\",\"beginIndex\":\(beginIndex),\"count\":30}"
                guard let pageObj = try? await callYkt(token: session.sessionId, method: "XYK_TRADE_DETAIL", param: param) else { break }
                let rows = extractRows(pageObj)
                if rows.isEmpty { break }
                var added = 0
                for row in rows {
                    let b = parseBill(row)
                    if seen.insert(b.id).inserted {
                        allBills.append(b)
                        added += 1
                    }
                }
                if rows.count < 30 || added == 0 { break }
                beginIndex += rows.count
            }
        }
        allBills.sort { $0.timeText > $1.timeText }
        let snap = CampusCardSnapshot(info: info, bills: Array(allBills.prefix(50)))
        saveSnapshot(snap)
        return snap
    }

    /// 门户余额兜底查询（无需完美校园账号，使用 CAS 门户会话）。
    func fetchPortalBalanceFallback() async throws -> CampusCardInfo {
        let uid = try await PortalClient.shared.currentUserId()
        let env = try await PortalClient.shared.get("api/uppexcard/ext/dynamicData/YKT/YKTYE", params: [("loginUserId", uid)])
        guard env.success, let dict = env.data as? [String: Any] else {
            throw AppError.business("门户一卡通接口暂未返回余额，请登录完美校园账号查看")
        }
        let bal = doubleVal(dict, ["JYYE", "balance", "amount", "ye"]) ?? 0
        return CampusCardInfo(
            holderName: "",
            studentNo: uid,
            schoolName: "吉安职业技术学院",
            mainBalanceYuan: bal,
            totalBalanceYuan: bal,
            statusLabel: "正常",
            sourceLabel: "智慧门户",
            updatedAt: Date().timeIntervalSince1970
        )
    }

    private func callYkt(token: String, method: String, param: String) async throws -> [String: Any] {
        let primaryUrl = ControlPlaneRuntime.shared.endpoint(
            moduleId: ControlPlaneModuleIds.wanxiaoCard,
            key: "xykPrimary",
            defaultURL: "https://server.59wanmei.com/YKT_Interface/xyk"
        )
        let fallbackUrl = ControlPlaneRuntime.shared.endpoint(
            moduleId: ControlPlaneModuleIds.wanxiaoCard,
            key: "xykFallback",
            defaultURL: "https://server.17wanxiao.com/YKT_Interface/xyk"
        )
        let endpointUrls = primaryUrl == fallbackUrl ? [primaryUrl] : [primaryUrl, fallbackUrl]
        var lastErr: Error = AppError.network("连接完美校园一卡通接口失败")
        for (idx, endpointUrl) in endpointUrls.enumerated() {
            guard let parsedUrl = URL(string: endpointUrl) else { continue }
            let origin = endpointUrl.components(separatedBy: "/YKT_Interface").first ?? "https://server.59wanmei.com"
            var req = URLRequest(url: parsedUrl)
            req.httpMethod = "POST"
            req.httpBody = HTTP.formBody([("token", token), ("method", method), ("param", param)])
            req.setValue("application/x-www-form-urlencoded; charset=UTF-8", forHTTPHeaderField: "Content-Type")
            req.setValue(Self.ecardUA, forHTTPHeaderField: "User-Agent")
            req.setValue(origin, forHTTPHeaderField: "Origin")
            req.setValue("\(origin)/YKT_Interface/v2/index.html?utm_source=app&utm_medium=card&UAinfo=wanxiao&versioncode=10583101&systemType=Android&token=\(token)", forHTTPHeaderField: "Referer")
            req.setValue("com.newcapec.mobile.ncp", forHTTPHeaderField: "X-Requested-With")
            do {
                let (data, resp) = try await httpSession.data(for: req)
                let httpCode = (resp as? HTTPURLResponse)?.statusCode ?? 0
                guard (200..<300).contains(httpCode) else {
                    throw AppError.network("一卡通服务返回 HTTP \(httpCode)")
                }
                guard let root = JSONUtil.parse(data) as? [String: Any] else {
                    throw AppError.parse("一卡通返回非 JSON 响应")
                }
                let code = JSONUtil.stringValue(root["code_"]).flatMap(Int.init)
                let msg = JSONUtil.stringValue(root["message_"]) ?? ""
                var bodyObj: [String: Any]? = root["body"] as? [String: Any]
                if bodyObj == nil, let bodyStr = root["body"] as? String {
                    bodyObj = JSONUtil.parse(bodyStr) as? [String: Any]
                }
                let bodyMsg = JSONUtil.stringValue(bodyObj?["_message"]) ?? ""
                let combinedMsg = msg.isEmpty ? bodyMsg : msg
                let expiredHints = ["token", "失效", "过期", "重新登录", "未登录", "会话", "认证失败", "登录超时"]
                if (code == 401 || code == -1) && bodyObj == nil {
                    throw AppError.reLogin("完美校园会话已失效，请重新登录")
                }
                if expiredHints.contains(where: { combinedMsg.lowercased().contains($0) }) {
                    throw AppError.reLogin("完美校园会话已失效，请重新登录")
                }
                if let c = code, c != 0 {
                    throw AppError.business(combinedMsg.isEmpty ? "一卡通查询失败（code \(c)）" : combinedMsg)
                }
                if let b = bodyObj, let res = JSONUtil.stringValue(b["_result"]).flatMap(Int.init), res != 1 {
                    throw AppError.business(combinedMsg.isEmpty ? "一卡通查询未成功" : combinedMsg)
                }
                if let inner = bodyObj?["data"] as? [String: Any] { return inner }
                if let arr = bodyObj?["data"] as? [[String: Any]] { return ["rows": arr] }
                return bodyObj ?? root
            } catch let e as URLError where idx + 1 < endpointUrls.count {
                lastErr = e
                continue
            } catch {
                throw error
            }
        }
        throw lastErr
    }

    private func extractRows(_ dict: [String: Any]) -> [[String: Any]] {
        for k in ["rows", "list", "data", "records"] {
            if let arr = dict[k] as? [[String: Any]] { return arr }
        }
        return []
    }

    private func parseBill(_ row: [String: Any]) -> CampusCardBill {
        let rawAmt = JSONUtil.text(row, ["opfare", "amount"]) ?? "0"
        let cleanAmt = rawAmt.replacingOccurrences(of: "+", with: "").replacingOccurrences(of: "-", with: "").trimmed
        let amount = abs(Double(cleanAmt) ?? 0)
        let title = JSONUtil.text(row, ["accdscrp", "description"]) ?? "校园卡消费"
        let flag = JSONUtil.text(row, ["flag"]) ?? ""
        let isExpense: Bool
        if flag == "1" { isExpense = true }
        else if flag == "0" { isExpense = false }
        else if rawAmt.hasPrefix("-") { isExpense = true }
        else if rawAmt.hasPrefix("+") || ["充值", "补助", "退款", "领款", "入账", "圈存"].contains(where: { title.contains($0) }) { isExpense = false }
        else { isExpense = true }
        let timeText = JSONUtil.text(row, ["businessopdt", "opdt"]) ?? ""
        let merchant = JSONUtil.text(row, ["termName"]) ?? ""
        let balAfter = doubleVal(row, ["oddfare"])
        let typeCode = JSONUtil.text(row, ["type"]) ?? ""
        let kind = ["10", "11", "12"].contains(typeCode) ? "虚拟卡" : "校园卡"
        let id = JSONUtil.text(row, ["journo", "id"]) ?? "\(timeText)|\(title)|\(amount)|\(merchant)"
        return CampusCardBill(id: id, title: title, merchant: merchant, amountYuan: amount, isExpense: isExpense, timeText: timeText, balanceAfterYuan: balAfter, cardKind: kind)
    }

    // MARK: - 3. 吉职码（ecardh5 动态付款码）

    func fetchCampusCode(session: WanxiaoSession, forceBootstrap: Bool = false) async -> CampusCodeState {
        do {
            if forceBootstrap || cachedEcardToken != session.sessionId {
                try await bootstrapEcardSession(token: session.sessionId)
            }
            return try await runCampusCodeMachine(session: session)
        } catch let e as AppError {
            if e.isReLogin {
                cachedEcardToken = ""
                return .error(e.message)
            }
            return .error(e.message)
        } catch {
            return .error(AppError.userMessage(error))
        }
    }

    func sendVcardSms(mobile: String) async throws {
        let res = try await postBootcallback(gotowhere: "SEND_VCARD_SMS", extra: [("mobile", mobile.trimmed)])
        guard res.ok else { throw AppError.business(res.message.isEmpty ? "安全验证码发送失败" : res.message) }
    }

    func verifyVcardSms(code: String, session: WanxiaoSession) async -> CampusCodeState {
        do {
            let res = try await postBootcallback(gotowhere: "VALIDATE_VCARD_SMS", extra: [("smsCode", code.trimmed)])
            guard res.ok else { return .error(res.message.isEmpty ? "短信验证失败" : res.message) }
            return try await runCampusCodeMachine(session: session)
        } catch {
            return .error(AppError.userMessage(error))
        }
    }

    func activateVcardWithPassword(_ pwd6: String, rsaPublicKey: String, deviceId: String, session: WanxiaoSession) async -> CampusCodeState {
        guard let enc = WanxiaoCrypto.rsaEncrypt(plain: pwd6, publicKeyBase64: rsaPublicKey) else {
            return .error("消费密码加密失败")
        }
        do {
            let res = try await postBootcallback(gotowhere: "VCARD_ACTIVATE_ENCRYPT", extra: [("password", enc), ("deviceid", deviceId)])
            guard res.ok else { return .error(res.message.isEmpty ? "虚拟卡激活失败，请检查消费密码" : res.message) }
            return try await runCampusCodeMachine(session: session)
        } catch {
            return .error(AppError.userMessage(error))
        }
    }

    private func bootstrapEcardSession(token: String) async throws {
        resetEcardSession()
        let lightUrl = "https://hub.17wanxiao.com/bsacs/light.action?flag=wanxiao_ecardh5&token=\(token)&systemType=Android&UAinfo=wanxiao"
        var req = URLRequest(url: URL(string: lightUrl)!)
        req.setValue(Self.ecardUA, forHTTPHeaderField: "User-Agent")
        let (data, _) = try await ecardSession.data(for: req)
        let html = HTTP.text(data)

        let rawDataParam = LibParser.firstMatch(html, "data\\s*:\\s*['\"](data=\\{[^'\"]+\\})['\"]")
            ?? "data={\"ecardFunc\":\"HB_2DCode\",\"flag\":\"wanxiao_ecardh5\"}"
        var rReq = URLRequest(url: URL(string: "https://hub.17wanxiao.com/bsacs/redirect.action")!)
        rReq.httpMethod = "POST"
        rReq.httpBody = Data(rawDataParam.utf8)
        rReq.setValue("application/x-www-form-urlencoded; charset=UTF-8", forHTTPHeaderField: "Content-Type")
        rReq.setValue(Self.ecardUA, forHTTPHeaderField: "User-Agent")
        rReq.setValue(lightUrl, forHTTPHeaderField: "Referer")
        rReq.setValue("https://hub.17wanxiao.com", forHTTPHeaderField: "Origin")
        rReq.setValue("XMLHttpRequest", forHTTPHeaderField: "X-Requested-With")
        let (rData, _) = try await ecardSession.data(for: rReq)
        guard let rObj = JSONUtil.parse(rData) as? [String: Any],
              let targetUrlStr = JSONUtil.stringValue(rObj["url"]), !targetUrlStr.isEmpty,
              let targetUrl = URL(string: targetUrlStr) else {
            let msg = (JSONUtil.parse(rData) as? [String: Any]).flatMap { JSONUtil.stringValue($0["message"]) } ?? "吉职码会话未建立成功，请重新验证完美校园账号"
            throw AppError.reLogin(msg)
        }

        var landReq = URLRequest(url: targetUrl)
        landReq.setValue(Self.ecardUA, forHTTPHeaderField: "User-Agent")
        landReq.setValue("https://hub.17wanxiao.com/", forHTTPHeaderField: "Referer")
        _ = try await ecardSession.data(for: landReq)
        cachedEcardToken = token
    }

    private func runCampusCodeMachine(session: WanxiaoSession) async throws -> CampusCodeState {
        let userRes = try await postBootcallback(gotowhere: "userInfo")
        if userRes.sessionExpired {
            try await bootstrapEcardSession(token: session.sessionId)
            let retryUser = try await postBootcallback(gotowhere: "userInfo")
            guard retryUser.ok else { throw AppError.reLogin("吉职码会话未建立成功，请重新验证完美校园账号") }
            extractUserMeta(retryUser.data)
        } else if userRes.ok {
            extractUserMeta(userRes.data)
        } else {
            throw AppError.business(userRes.message.isEmpty ? "获取吉职码用户信息失败" : userRes.message)
        }

        if let outRes = try? await postBootcallback(gotowhere: "onlyOutid"), outRes.ok,
           let outid = (outRes.data as? [String: Any]).flatMap({ JSONUtil.stringValue($0["outid"]) }), !outid.isEmpty {
            cachedStudentNo = outid
        }

        // 安全验证检查
        if let sec = try? await postBootcallback(gotowhere: "VCARD_SECURITY_VALIDATE"),
           let d = sec.data as? [String: Any],
           JSONUtil.stringValue(d["code"]) == "1" {
            let mobile = JSONUtil.stringValue(d["mobile"]) ?? session.phone
            return .needsSms(mobile: mobile, hint: "首次使用吉职码需完成完美校园短信安全校验")
        }

        // 设备 ID
        let devKey = Self.vcardDeviceIdDefaultsKey + session.phone
        var vcardDevId = UserDefaults.standard.string(forKey: devKey) ?? ""
        if vcardDevId.isEmpty {
            let devRes = try await postBootcallback(gotowhere: "vcard_pay_deviceid")
            if let d = devRes.data as? [String: Any] {
                vcardDevId = JSONUtil.stringValue(d["deviceid"]) ?? JSONUtil.stringValue(d["deviceId"]) ?? ""
            }
            if !vcardDevId.isEmpty { UserDefaults.standard.set(vcardDevId, forKey: devKey) }
        }

        // 激活状态检查
        let actRes = try await postBootcallback(gotowhere: "vcard_activate_status", extra: [("deviceid", vcardDevId)])
        let activated = ((actRes.data as? [String: Any]).flatMap { JSONUtil.stringValue($0["virtualCardStatus"]) } ?? "1") != "0"
        if !activated {
            let typeRes = try await postBootcallback(gotowhere: "vcard_activate_type", extra: [("deviceid", vcardDevId)])
            let actType = (typeRes.data as? [String: Any]).flatMap { JSONUtil.stringValue($0["activateType"]) } ?? ""
            if actType == "2" {
                let nopass = try await postBootcallback(gotowhere: "vcard_activate_nopass", extra: [("deviceid", vcardDevId)])
                if !nopass.ok {
                    return .needsCardPassword(rsaPublicKey: cachedRsaPublicKey, deviceId: vcardDevId, title: "请输入 6 位校园卡消费密码激活吉职码")
                }
            } else {
                return .needsCardPassword(rsaPublicKey: cachedRsaPublicKey, deviceId: vcardDevId, title: "请输入 6 位校园卡消费密码激活吉职码")
            }
        }

        // 拉取动态码
        let codeRes = try await postBootcallback(gotowhere: "vcard_pay_code", extra: [("deviceid", vcardDevId)])
        guard codeRes.ok, let d = codeRes.data as? [String: Any],
              let paycode = JSONUtil.stringValue(d["paycode"]) ?? JSONUtil.stringValue(d["payCode"]), !paycode.isEmpty else {
            throw AppError.business(codeRes.message.isEmpty ? "获取动态吉职码失败，请点击刷新重试" : codeRes.message)
        }
        let age = min(max(JSONUtil.stringValue(d["age"]).flatMap(Int.init) ?? 30, 15), 300)
        return .ready(CampusCodePayResult(
            payCode: paycode,
            refreshSeconds: age,
            holderName: cachedHolderName,
            studentNo: cachedStudentNo,
            title: cachedQrTitle,
            fetchedAt: Date()
        ))
    }

    private func extractUserMeta(_ data: Any?) {
        guard let d = data as? [String: Any] else { return }
        if let n = JSONUtil.stringValue(d["name"]), !n.isEmpty { cachedHolderName = n }
        if let s = JSONUtil.text(d, ["outid", "stuNo"]), !s.isEmpty { cachedStudentNo = s }
        if let rsa = JSONUtil.stringValue(d["rsaPublicKey"]), !rsa.isEmpty { cachedRsaPublicKey = rsa }
        if let vcDoc = d["vcDoc"] as? [String: Any], let t = JSONUtil.stringValue(vcDoc["qrPageTitle"]), !t.isEmpty {
            cachedQrTitle = t
        }
    }

    private struct BootReply {
        let ok: Bool
        let sessionExpired: Bool
        let message: String
        let data: Any?
    }

    private func postBootcallback(gotowhere: String, extra: [(String, String)] = []) async throws -> BootReply {
        var req = URLRequest(url: URL(string: "https://ecardh5.17wanxiao.com/ecardh5/bootcallback")!)
        req.httpMethod = "POST"
        req.httpBody = HTTP.formBody([("gotowhere", gotowhere)] + extra)
        req.setValue("application/x-www-form-urlencoded; charset=UTF-8", forHTTPHeaderField: "Content-Type")
        req.setValue(Self.ecardUA, forHTTPHeaderField: "User-Agent")
        req.setValue("https://ecardh5.17wanxiao.com", forHTTPHeaderField: "Origin")
        req.setValue("https://ecardh5.17wanxiao.com/ecardh5/ecard_t/virtualCard.html", forHTTPHeaderField: "Referer")
        req.setValue("XMLHttpRequest", forHTTPHeaderField: "X-Requested-With")
        let (data, _) = try await ecardSession.data(for: req)
        let text = HTTP.text(data)
        if text.trimmed.hasPrefix("<") {
            return BootReply(ok: false, sessionExpired: true, message: "会话已过期", data: nil)
        }
        guard let obj = JSONUtil.parse(data) as? [String: Any] else {
            return BootReply(ok: false, sessionExpired: false, message: "响应格式异常", data: nil)
        }
        let code = JSONUtil.text(obj, ["code_", "code"]).flatMap(Int.init)
        let successFlag = JSONUtil.stringValue(obj["success"])?.lowercased() == "true"
            || JSONUtil.stringValue(obj["result_"])?.lowercased() == "true"
        let ok = code == 0 || successFlag
        let msg = JSONUtil.text(obj, ["message_", "message", "msg"]) ?? ""
        let expiredHints = ["会话失效", "过期", "登录失效", "重新登录", "token", "缺少app参数", "超时"]
        let expired = !ok && (code == 998 || code == 4001 || expiredHints.contains { msg.lowercased().contains($0) })
        return BootReply(ok: ok, sessionExpired: expired, message: msg, data: obj["data"] ?? obj)
    }

    private func doubleVal(_ dict: [String: Any], _ keys: [String]) -> Double? {
        for k in keys {
            if let s = JSONUtil.stringValue(dict[k]), let v = Double(s) { return v }
        }
        return nil
    }
}
