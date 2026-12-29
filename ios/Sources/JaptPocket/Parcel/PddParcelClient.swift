import Foundation

// MARK: - 拼多多快递 / 多多驿站客户端（对齐 Android PddQrClient + PddAdapter）

final class PddParcelClient {
    static let shared = PddParcelClient()

    struct QrInfo {
        var secretKey: String
        var qrData: String
    }

    enum QrCheckResult {
        case waiting
        case expired
        case ticket(String)
    }

    enum AuthResult {
        case ok(ParcelCredential)
        case needVerify(verifyAuthToken: String)
    }

    private final class NoRedirectDelegate: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }

    private let base = "https://mobile.yangkeduo.com/proxy/api"
    private let session: URLSession
    private let noRedirectDelegate = NoRedirectDelegate()

    private let stateLock = NSLock()
    private var aesKey16: String?
    private var aesIv16: String?
    private var trackRateLimitUntil: Double = 0
    private var isBusy = false
    private var waiters: [CheckedContinuation<Void, Never>] = []

    private init() {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.httpShouldSetCookies = false
        cfg.httpCookieAcceptPolicy = .never
        cfg.timeoutIntervalForRequest = 25
        cfg.timeoutIntervalForResource = 35
        self.session = URLSession(configuration: cfg, delegate: noRedirectDelegate, delegateQueue: nil)
    }

    // MARK: - Global Serialization (prevents 54001)

    private func withMutex<T>(_ op: () async throws -> T) async throws -> T {
        await acquire()
        defer { release() }
        return try await op()
    }

    private func acquire() async {
        let shouldWait: Bool = stateLock.withLock {
            if !isBusy { isBusy = true; return false }
            return true
        }
        if !shouldWait { return }
        await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
            stateLock.withLock { waiters.append(cont) }
        }
    }

    private func release() {
        let next: CheckedContinuation<Void, Never>? = stateLock.withLock {
            if !waiters.isEmpty { return waiters.removeFirst() }
            isBusy = false
            return nil
        }
        next?.resume()
    }

    // MARK: - Raw Requests

    private func antiContent() async throws -> String {
        try await PddAntiContentBridge.shared.generate()
    }

    private func postLoginJson(_ api: String, body: [String: Any], ac: String) async throws -> ([String: Any], HTTPURLResponse) {
        var req = URLRequest(url: URL(string: "\(base)/\(api)?pdduid=0")!)
        req.httpMethod = "POST"
        req.setValue("application/json;charset=UTF-8", forHTTPHeaderField: "Content-Type")
        req.setValue(ac, forHTTPHeaderField: "anti-content")
        req.setValue("https://mobile.yangkeduo.com/login.html", forHTTPHeaderField: "Referer")
        req.httpBody = try JSONSerialization.data(withJSONObject: body)
        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else {
            throw ParcelError(.other, "拼多多响应异常")
        }
        let obj = (JSONUtil.parse(data) as? [String: Any]) ?? [:]
        return (obj, http)
    }

    private func postBiz(_ path: String, body: [String: Any], cred: ParcelCredential) async throws -> [String: Any] {
        let ac = try await antiContent()
        var req = URLRequest(url: URL(string: "\(base)\(path)")!)
        req.httpMethod = "POST"
        req.setValue("application/json;charset=UTF-8", forHTTPHeaderField: "Content-Type")
        req.setValue(ac, forHTTPHeaderField: "anti-content")
        req.setValue(cred.token, forHTTPHeaderField: "accesstoken")
        req.httpBody = try JSONSerialization.data(withJSONObject: body)
        let (data, _) = try await session.data(for: req)
        guard let obj = JSONUtil.parse(data) as? [String: Any] else {
            throw ParcelError(.other, "拼多多返回格式异常")
        }
        try checkBizError(obj)
        return obj
    }

    private func getBiz(_ pathWithQuery: String, cred: ParcelCredential) async throws -> [String: Any] {
        let ac = try await antiContent()
        var req = URLRequest(url: URL(string: "\(base)\(pathWithQuery)")!)
        req.httpMethod = "GET"
        req.setValue(ac, forHTTPHeaderField: "anti-content")
        req.setValue(cred.token, forHTTPHeaderField: "accesstoken")
        let (data, _) = try await session.data(for: req)
        guard let obj = JSONUtil.parse(data) as? [String: Any] else {
            throw ParcelError(.other, "拼多多轨迹返回格式异常")
        }
        try checkBizError(obj)
        return obj
    }

    private func checkBizError(_ obj: [String: Any]) throws {
        if let ec = JSONUtil.text(obj, ["error_code"]), !ec.isEmpty, ec != "0" {
            let msg = JSONUtil.text(obj, ["error_msg", "msg", "message"]) ?? "错误码 \(ec)"
            if ec == "40001" { throw ParcelError(.needRelogin, "拼多多登录已失效，请重新登录") }
            if ec == "54001" { throw ParcelError(.rateLimited, "拼多多请求过于频繁，请稍后再试") }
            throw ParcelError(.other, "拼多多：\(msg)")
        }
    }

    // MARK: - QR Login + 2FA

    func genQr() async throws -> QrInfo {
        try await withMutex {
            let ac = try await antiContent()
            let (obj, _) = try await postLoginJson("api/cupid/query_qr_code", body: [
                "pdd_biz_scene": "AUTH_LOGIN",
                "anti_content": ac,
                "scene_data": ["app_id": 512],
            ], ac: ac)
            guard let sk = JSONUtil.text(obj, ["secret_key"]), !sk.isEmpty,
                  let data = JSONUtil.text(obj, ["data"]), !data.isEmpty else {
                let msg = JSONUtil.text(obj, ["error_msg", "msg"]) ?? "获取拼多多二维码失败"
                throw ParcelError(.other, msg)
            }
            return QrInfo(secretKey: sk, qrData: data)
        }
    }

    func checkQr(secretKey: String) async throws -> QrCheckResult {
        try await withMutex {
            let ac = try await antiContent()
            let (obj, _) = try await postLoginJson("api/cupid/login/check_qr_code", body: [
                "secret_key": secretKey,
                "anti_content": ac,
                "pdd_biz_scene": "AUTH_LOGIN",
            ], ac: ac)
            if let tk = JSONUtil.text(obj, ["ticket"]), !tk.isEmpty {
                return .ticket(tk)
            }
            if JSONUtil.text(obj, ["error_code"]) == "60020" {
                return .expired
            }
            return .waiting
        }
    }

    func authTicket(ticket: String, secretKey: String, verifyAuthToken: String? = nil, status: Int? = nil) async throws -> AuthResult {
        try await withMutex {
            let ac = try await antiContent()
            var body: [String: Any] = [
                "ticket": ticket,
                "secret_key": secretKey,
                "add_cookie": true,
                "anti_content": ac,
            ]
            if let vat = verifyAuthToken, !vat.isEmpty { body["verify_auth_token"] = vat }
            if let st = status { body["status"] = st }

            let (obj, http) = try await postLoginJson("api/sigerus/auth/ticket", body: body, ac: ac)
            let merged = ParcelCookieUtil.mergeSetCookies(existing: "", response: http)
            let map = ParcelCookieUtil.dictionary(from: merged)
            if let accessToken = map["PDDAccessToken"], !accessToken.isEmpty {
                var extra: [String: String] = [:]
                if let uid = map["pdd_user_id"], !uid.isEmpty { extra["pdd_user_id"] = uid }
                if let uin = map["pdd_user_uin"], !uin.isEmpty { extra["pdd_uin"] = uin }
                let cred = ParcelCredential(
                    platform: .pdd,
                    token: accessToken,
                    capturedAtMs: Int64(Date().timeIntervalSince1970 * 1000),
                    extra: extra
                )
                return .ok(cred)
            }
            if JSONUtil.text(obj, ["error_code"]) == "54002",
               let vat = JSONUtil.text(obj, ["verify_auth_token"]), !vat.isEmpty {
                return .needVerify(verifyAuthToken: vat)
            }
            let msg = JSONUtil.text(obj, ["error_msg", "msg"]) ?? "拼多多扫码授权失败"
            throw ParcelError(.other, msg)
        }
    }

    private func encryptEnvelope(params: [String: Any], vat: String) throws -> [String: Any] {
        let (k, iv) = stateLock.withLock { (aesKey16, aesIv16) }
        guard let key16 = k, let iv16 = iv else {
            throw ParcelError(.other, "拼多多验证会话尚未初始化")
        }
        let plain = try JSONSerialization.data(withJSONObject: params)
        guard let enc = ParcelCrypto.aes128CbcEncryptBase64(plain, key16: key16, iv16: iv16) else {
            throw ParcelError(.other, "拼多多验证参数加密失败")
        }
        return ["e": true, "verify_auth_token": vat, "content": enc]
    }

    private func decryptResponse(_ outer: [String: Any]) -> [String: Any] {
        let isEnc = (outer["e"] as? Bool) == true || JSONUtil.text(outer, ["e"]) == "true"
        guard isEnc, let content = JSONUtil.text(outer, ["content"]), !content.isEmpty else {
            return outer
        }
        let (k, iv) = stateLock.withLock { (aesKey16, aesIv16) }
        guard let key16 = k, let iv16 = iv,
              let plain = ParcelCrypto.aes128CbcDecryptBase64(content, key16: key16, iv16: iv16),
              let inner = JSONUtil.parse(plain) as? [String: Any] else {
            return outer
        }
        return inner
    }

    func vcPreCkSalt(verifyAuthToken vat: String) async throws -> String {
        try await withMutex {
            let ac = try await antiContent()
            let key16 = ParcelCrypto.randomPddKey16()
            let iv16 = ParcelCrypto.randomPddKey16()
            stateLock.withLock {
                self.aesKey16 = key16
                self.aesIv16 = iv16
            }
            let params: [String: Any] = [
                "anti_content": ac,
                "sdk_type": 1,
                "client_time": Int64(Date().timeIntervalSince1970 * 1000),
            ]
            let plain = try JSONSerialization.data(withJSONObject: params)
            guard let encContent = ParcelCrypto.aes128CbcEncryptBase64(plain, key16: key16, iv16: iv16),
                  let rsaA = ParcelCrypto.pddRsaEncryptBase64(key16),
                  let rsaV = ParcelCrypto.pddRsaEncryptBase64(iv16) else {
                throw ParcelError(.other, "拼多多加密初始化失败")
            }
            let (outer, _) = try await postLoginJson("api/phantom/vc_pre_ck", body: [
                "e": true,
                "verify_auth_token": vat,
                "content": encContent,
                "a": rsaA,
                "v": rsaV,
            ], ac: ac)
            let inner = decryptResponse(outer)
            guard let salt = JSONUtil.text(inner, ["salt"]), !salt.isEmpty else {
                throw ParcelError(.other, JSONUtil.text(inner, ["error_msg", "msg"]) ?? "获取拼多多验证 salt 失败")
            }
            return salt
        }
    }

    func obtainCaptcha(verifyAuthToken vat: String, salt: String) async throws -> Int {
        try await withMutex {
            let ac = try await antiContent()
            let body = try encryptEnvelope(params: [
                "anti_content": ac,
                "verify_auth_token": vat,
                "captcha_collect": "",
                "salt": salt,
                "wp": false,
            ], vat: vat)
            let (outer, _) = try await postLoginJson("api/phantom/obtain_captcha", body: body, ac: ac)
            let inner = decryptResponse(outer)
            let code = Int(JSONUtil.double(inner, ["code"]) ?? -1)
            if code != 0 { return -1 }
            return Int(JSONUtil.double(inner, ["type"]) ?? -1)
        }
    }

    func userVerifySms(verifyAuthToken vat: String, salt: String, code: String) async throws -> Bool {
        try await withMutex {
            let ac = try await antiContent()
            let body = try encryptEnvelope(params: [
                "anti_content": ac,
                "verify_auth_token": vat,
                "salt": salt,
                "captcha_collect": "",
                "verify_code": code.trimmed,
            ], vat: vat)
            let (outer, _) = try await postLoginJson("api/phantom/user_verify", body: body, ac: ac)
            let inner = decryptResponse(outer)
            return Int(JSONUtil.double(inner, ["code"]) ?? -1) == 0
        }
    }

    func challengeCaptcha(verifyAuthToken vat: String, salt: String) async throws -> PddQuizQuestion? {
        try await withMutex {
            let ac = try await antiContent()
            let body = try encryptEnvelope(params: [
                "anti_content": ac,
                "verify_auth_token": vat,
                "salt": salt,
            ], vat: vat)
            let (outer, _) = try await postLoginJson("api/phantom/challenge_captcha", body: body, ac: ac)
            let inner = decryptResponse(outer)
            let code = Int(JSONUtil.double(inner, ["code"]) ?? -1)
            guard code == 0 else { return nil }
            return parseQuizQuestion(inner)
        }
    }

    func challengeVerify(
        verifyAuthToken vat: String,
        salt: String,
        questionId: Int,
        userOptions: [String],
        orderNumber: Int
    ) async throws -> PddQuizVerifyResult {
        try await withMutex {
            let ac = try await antiContent()
            // challenge_verify 使用明文 JSON 提交
            let (outer, _) = try await postLoginJson("api/phantom/challenge_verify", body: [
                "anti_content": ac,
                "verify_auth_token": vat,
                "useNativeAntiToken": true,
                "salt": salt,
                "question_id": questionId,
                "user_options": userOptions,
                "question_order_number": orderNumber,
            ], ac: ac)
            let inner = decryptResponse(outer)
            let code = Int(JSONUtil.double(inner, ["code"]) ?? -1)
            let msg = JSONUtil.text(inner, ["error_msg", "msg", "message"]) ?? ""
            let nextQ = parseQuizQuestion(inner)
            return PddQuizVerifyResult(code: code, message: msg, nextQuestion: nextQ)
        }
    }

    private func parseQuizQuestion(_ obj: [String: Any]) -> PddQuizQuestion? {
        guard let optDict = obj["options"] as? [String: Any], !optDict.isEmpty else { return nil }
        let opts: [(key: String, value: String)] = optDict.keys.sorted().compactMap { k in
            guard let v = JSONUtil.stringValue(optDict[k]) else { return nil }
            return (key: k, value: v)
        }
        guard !opts.isEmpty else { return nil }
        return PddQuizQuestion(
            questionId: Int(JSONUtil.double(obj, ["question_id"]) ?? 0),
            desc: JSONUtil.text(obj, ["question_desc"]) ?? "请选择正确的验证选项",
            style: JSONUtil.text(obj, ["question_style"]) ?? "",
            options: opts,
            correctAnswerCnt: max(1, Int(JSONUtil.double(obj, ["correct_answer_cnt"]) ?? 1)),
            questionOrder: Int(JSONUtil.double(obj, ["question_order"]) ?? 0)
        )
    }

    func verifyWebUrl(verifyAuthToken vat: String, secretKey: String, ticket: String) -> URL? {
        var comps = URLComponents(string: "https://mobile.yangkeduo.com/psnl_verification.html")
        comps?.queryItems = [
            URLQueryItem(name: "VerifyAuthToken", value: vat),
            URLQueryItem(name: "secret_key", value: secretKey),
            URLQueryItem(name: "ticket", value: ticket),
            URLQueryItem(name: "from", value: "qr_code_login"),
        ]
        return comps?.url
    }

    // MARK: - Business APIs

    func checkAlive(cred: ParcelCredential) async throws -> Bool {
        try await withMutex {
            do {
                _ = try await postBiz("/api/express_trackbox/station/package", body: [:], cred: cred)
                return true
            } catch let e as ParcelError where e.kind == .needRelogin {
                return false
            }
        }
    }

    func fetchIdentityCode(cred: ParcelCredential) async throws -> ParcelIdentityCode {
        try await withMutex {
            let obj = try await postBiz("/api/express_trackbox/generate_identification_code", body: ["entry_source": "WX"], cred: cred)
            guard let res = obj["result"] as? [String: Any],
                  let code = JSONUtil.text(res, ["identification_code"]), !code.isEmpty else {
                throw ParcelError(.other, "未获取到拼多多身份码")
            }
            let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
            let rawExp = JSONUtil.double(res, ["expire_mills"]).map { Int64($0.rounded()) }
            return ParcelIdentityCode(
                platform: .pdd,
                content: code,
                expireAtMs: ParcelDateUtil.normalizePddExpiryMs(rawExp, nowMs: nowMs)
            )
        }
    }

    func fetchExpressListBatch(cred: ParcelCredential) async throws -> ParcelListBatch {
        try await withMutex {
            var byTrack: [String: ParcelItem] = [:]
            var order: [String] = []
            var truncated = false

            // Source 1: 快递助手分页
            var offset = 0
            for page in 0..<50 {
                if page > 0 { try? await Task.sleep(nanoseconds: 1_500_000_000) }
                let obj = try await postBiz("/api/express_trackbox/list", body: [
                    "offset": offset,
                    "count": 20,
                    "channel": "express",
                    "entry_source": "assistant_search",
                    "status_type": 0,
                    "query_type": 0,
                ], cred: cred)
                let list = ((obj["result"] as? [String: Any])?["track_info_list"] as? [[String: Any]]) ?? []
                var addedNew = false
                for row in list {
                    guard let no = JSONUtil.text(row, ["tracking_number"]), !no.isEmpty else { continue }
                    let stCode = Int(JSONUtil.double(row, ["status_type"]) ?? 0)
                    let status: ParcelStatus
                    switch stCode {
                    case 200: status = .inTransit
                    case 400: status = .waitPickup
                    case 500: status = .picked
                    default: status = .unknown
                    }
                    let trackDesc = JSONUtil.text(row, ["track_desc"]) ?? ""
                    let station = extractPddStation(from: trackDesc, fallback: JSONUtil.text(row, ["status_type_desc"]) ?? "拼多多快递")
                    var pc = JSONUtil.text(row, ["pickup_code", "pick_up_code"]) ?? ""
                    if pc.hasPrefix("取件码") { pc = String(pc.dropFirst(3)).trimmed }
                    let validPc = ParcelPickupPolicy.usableCode(pc)
                    let rawStr = (try? JSONSerialization.data(withJSONObject: row)).flatMap { String(data: $0, encoding: .utf8) } ?? ""
                    let item = ParcelItem(
                        id: no,
                        platform: .pdd,
                        trackingNo: no,
                        status: status,
                        station: station,
                        pickupCode: validPc,
                        summary: JSONUtil.text(row, ["goods_name", "shipping_name"]) ?? "",
                        imageUrl: JSONUtil.text(row, ["pic_url"]) ?? "",
                        arrivedAtMs: ParcelDateUtil.parseStrictDateTimeMs(JSONUtil.text(row, ["operation_time", "track_time"])),
                        raw: rawStr
                    )
                    if let existing = byTrack[no] {
                        byTrack[no] = ParcelMergePolicy.merge(existing, item)
                    } else {
                        byTrack[no] = item
                        order.append(no)
                        addedNew = true
                    }
                }
                if list.count < 20 || !addedNew { break }
                offset += 20
                if page == 49 { truncated = true }
            }

            try? await Task.sleep(nanoseconds: 800_000_000)

            // Source 2: 多多驿站待取与已取包裹
            let stObj = try await postBiz("/api/express_trackbox/station/package", body: ["entry_source": "WX"], cred: cred)
            let stRes = stObj["result"] as? [String: Any] ?? [:]

            for grp in (stRes["combine_list"] as? [[String: Any]] ?? []) {
                let stName = JSONUtil.text(grp, ["company_name", "address"]) ?? "多多驿站"
                let stAddr = JSONUtil.text(grp, ["address"]) ?? ""
                for row in (grp["combine_track_list"] as? [[String: Any]] ?? []) {
                    guard let no = JSONUtil.text(row, ["tracking_number"]), !no.isEmpty else { continue }
                    let pc = ParcelPickupPolicy.usableCode(JSONUtil.text(row, ["pickup_code", "pick_up_code"]))
                    let arrived = ParcelDateUtil.parseStrictDateTimeMs(JSONUtil.text(row, ["operation_time"]))
                    let rawStr = (try? JSONSerialization.data(withJSONObject: row)).flatMap { String(data: $0, encoding: .utf8) } ?? ""
                    let item = ParcelItem(
                        id: no,
                        platform: .pdd,
                        trackingNo: no,
                        status: .waitPickup,
                        station: stName,
                        stationAddress: stAddr,
                        pickupCode: pc,
                        summary: JSONUtil.text(row, ["shipping_name", "goods_name"]) ?? "",
                        imageUrl: JSONUtil.text(row, ["pic_url"]) ?? "",
                        arrivedAtMs: arrived,
                        raw: rawStr
                    )
                    if var existing = byTrack[no] {
                        if !stName.isEmpty { existing.station = stName }
                        byTrack[no] = ParcelMergePolicy.merge(existing, item)
                    } else {
                        byTrack[no] = item
                        order.append(no)
                    }
                }
            }

            // package_out_list: 最高优先级 PICKED
            for grp in (stRes["package_out_list"] as? [[String: Any]] ?? []) {
                let stName = JSONUtil.text(grp, ["company_name", "address"]) ?? "多多驿站"
                let subList = (grp["combine_track_list"] as? [[String: Any]]).flatMap { $0.isEmpty ? nil : $0 } ?? [grp]
                for row in subList {
                    guard let no = JSONUtil.text(row, ["tracking_number"]), !no.isEmpty else { continue }
                    let rawStr = (try? JSONSerialization.data(withJSONObject: row)).flatMap { String(data: $0, encoding: .utf8) } ?? ""
                    let item = ParcelItem(
                        id: no,
                        platform: .pdd,
                        trackingNo: no,
                        status: .picked,
                        station: stName,
                        summary: JSONUtil.text(row, ["shipping_name", "goods_name"]) ?? "",
                        imageUrl: JSONUtil.text(row, ["pic_url"]) ?? "",
                        arrivedAtMs: ParcelDateUtil.parseStrictDateTimeMs(JSONUtil.text(row, ["operation_time"])),
                        raw: rawStr
                    )
                    if var existing = byTrack[no] {
                        existing = ParcelMergePolicy.merge(existing, item)
                        existing.status = .picked
                        byTrack[no] = existing
                    } else {
                        byTrack[no] = item
                        order.append(no)
                    }
                }
            }

            return ParcelListBatch(items: order.compactMap { byTrack[$0] }, truncated: truncated)
        }
    }

    func fetchPickupCode(cred: ParcelCredential, trackingNo: String) async throws -> String? {
        try await withMutex {
            var hint: String? = nil
            var offset = 0
            for page in 0..<20 {
                if page > 0 { try? await Task.sleep(nanoseconds: 1_500_000_000) }
                let obj = try await postBiz("/api/express_trackbox/list", body: [
                    "offset": offset, "count": 20, "channel": "express",
                    "entry_source": "assistant_search", "status_type": 0, "query_type": 0,
                ], cred: cred)
                let list = ((obj["result"] as? [String: Any])?["track_info_list"] as? [[String: Any]]) ?? []
                if let match = list.first(where: { JSONUtil.text($0, ["tracking_number"]) == trackingNo }) {
                    var rawPc = JSONUtil.text(match, ["pickup_code", "pick_up_code"]) ?? ""
                    if rawPc.hasPrefix("取件码") { rawPc = String(rawPc.dropFirst(3)).trimmed }
                    if let valid = ParcelPickupPolicy.usableCode(rawPc) { return valid }
                    hint = rawPc.isEmpty ? nil : rawPc
                    break
                }
                if list.count < 20 { break }
                offset += 20
            }

            try? await Task.sleep(nanoseconds: 800_000_000)
            let stObj = try await postBiz("/api/express_trackbox/station/package", body: ["entry_source": "WX"], cred: cred)
            let combines = ((stObj["result"] as? [String: Any])?["combine_list"] as? [[String: Any]]) ?? []
            for grp in combines {
                for row in (grp["combine_track_list"] as? [[String: Any]] ?? []) {
                    if JSONUtil.text(row, ["tracking_number"]) == trackingNo {
                        let rawPc = JSONUtil.text(row, ["pickup_code", "pick_up_code"])
                        if let valid = ParcelPickupPolicy.usableCode(rawPc) { return valid }
                        if hint == nil, let r = rawPc, !r.isEmpty { hint = r }
                    }
                }
            }
            return hint
        }
    }

    func fetchDetail(cred: ParcelCredential, item: ParcelItem) async throws -> ParcelDetail? {
        try await withMutex {
            let no = (item.trackingNo ?? item.id).trimmed
            guard !no.isEmpty else { return nil }
            let rawObj = (JSONUtil.parse(item.raw) as? [String: Any]) ?? [:]
            var shippingId = JSONUtil.text(rawObj, ["shipping_id"]) ?? ""
            var shippingName = JSONUtil.text(rawObj, ["shipping_name"]) ?? ""
            var orderSn = JSONUtil.text(rawObj, ["order_sn"]) ?? ""
            let sourceType = JSONUtil.text(rawObj, ["source_type"]) ?? "6"

            if shippingId.isEmpty || shippingName.isEmpty || orderSn.isEmpty {
                if let searchObj = try? await postBiz("/api/express_trackbox/express/tracking/search", body: ["tracking_number": no], cred: cred),
                   let res = searchObj["result"] as? [String: Any] {
                    if shippingId.isEmpty { shippingId = JSONUtil.text(res, ["shipping_id"]) ?? "" }
                    if shippingName.isEmpty { shippingName = JSONUtil.text(res, ["shipping_name"]) ?? "" }
                    if orderSn.isEmpty, let jump = JSONUtil.text(res, ["jump_url"]),
                       let m = LibParser.firstMatch(jump, "order_sn=([^&]+)") {
                        orderSn = m.removingPercentEncoding ?? m
                    }
                }
            }

            var shipping: [String: Any]? = nil
            let now = Date().timeIntervalSince1970
            let rateLimited = stateLock.withLock { now < trackRateLimitUntil }
            if !rateLimited {
                let q = "/api/express/shipping/track?tracking_number=\(no.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? no)&entry_source=9&shipping_id=\(shippingId)&source_type=\(sourceType)"
                do {
                    let obj = try await getBiz(q, cred: cred)
                    shipping = (obj["shipping"] as? [String: Any]) ?? ((obj["result"] as? [String: Any])?["shipping"] as? [String: Any]) ?? obj
                } catch let e as ParcelError where e.kind == .rateLimited {
                    stateLock.withLock { trackRateLimitUntil = Date().timeIntervalSince1970 + 90 }
                    throw e
                } catch let e as ParcelError where e.kind == .needRelogin {
                    throw e
                } catch {
                    shipping = nil
                }
            }

            if shipping == nil || ((shipping?["traces"] as? [[String: Any]])?.isEmpty ?? true) {
                let obj = try await postBiz("/api/express/dsd/trackbox/shipping/track", body: [
                    "order_sn": orderSn,
                    "shipping_id": shippingId,
                    "shipping_name": shippingName,
                    "tracking_number": no,
                    "source_type": sourceType,
                    "entry_source": 9,
                    "partial_shipment_period": "",
                ], cred: cred)
                shipping = (obj["shipping"] as? [String: Any]) ?? ((obj["result"] as? [String: Any])?["shipping"] as? [String: Any]) ?? obj
            }

            guard let s = shipping else { return nil }
            let traces = (s["traces"] as? [[String: Any]] ?? []).compactMap { t -> ParcelTrackPoint? in
                let info = JSONUtil.text(t, ["info", "desc", "context"]) ?? ""
                let time = JSONUtil.text(t, ["time", "op_time", "scan_time"]) ?? ""
                let tag = JSONUtil.text(t, ["statusTag", "op_name", "status_desc"]) ?? ""
                if info.isEmpty && time.isEmpty { return nil }
                return ParcelTrackPoint(opName: tag, opTime: time, description: info)
            }
            let stVal = Int(JSONUtil.double(s, ["shipping_status", "status"]) ?? 0)
            let stText: String
            switch stVal {
            case 20, 200: stText = "运输中"
            case 40, 400: stText = "待取件"
            case 50, 500: stText = "已签收"
            default: stText = item.status.label
            }
            return ParcelDetail(statusText: stText, tracks: traces)
        }
    }

    private func extractPddStation(from desc: String, fallback: String) -> String {
        if let m = try? NSRegularExpression(pattern: "到达\\[([^\\]]+)\\]([^，。\\s]{2,25})")
            .firstMatch(in: desc, range: NSRange(location: 0, length: (desc as NSString).length)),
           m.numberOfRanges >= 3 {
            let ns = desc as NSString
            return ns.substring(with: m.range(at: 1)) + ns.substring(with: m.range(at: 2))
        }
        if desc.range(of: "投递|派送|代收|驿站|放至|存放", options: .regularExpression) != nil,
           let br = LibParser.firstMatch(desc, "【([^】]+)】"), !br.trimmed.isEmpty {
            return br.trimmed
        }
        return fallback
    }
}
