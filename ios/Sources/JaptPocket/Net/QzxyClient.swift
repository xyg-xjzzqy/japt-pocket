import Foundation

/// 趣智热水（v3-api.china-qzxy.cn）HTTP 客户端：短信登录、钱包/账单、设备查询、云端设备启停与结算。
/// 对齐 Android 端 data/qzxy/QzxyRepository.kt 的云端路径（蓝牙 BLE 路径未移植）。
struct QzxyClient {
    static let shared = QzxyClient()

    private let base = "https://v3-api.china-qzxy.cn"
    private static let projectKeys = "module_list,advertise_type,question_list,service_phone_list,banner_list_app,activity_list_app,aliCard_popup_config"

    private let session: URLSession = {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 15
        config.timeoutIntervalForResource = 40
        config.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        config.urlCache = nil
        config.waitsForConnectivity = false
        config.httpAdditionalHeaders = ["Accept": "application/json, text/plain, */*"]
        return URLSession(configuration: config)
    }()

    // MARK: - 登录

    func sendSmsCode(phone: String) async throws {
        let clean = phone.trimmed
        guard QzxyCrypto.isValidPhone(clean) else { throw QzxyError.business("请输入 11 位手机号") }
        guard let secret = QzxyCrypto.smsSecret(clean) else { throw QzxyError.business("请输入 11 位手机号") }
        let obj = try await requestJSON(
            "GET", path: "/user/verification/code/get",
            query: [("telephone", clean), ("secret", secret), ("typeId", "3"), ("platform", "1")],
            form: nil, projectId: "", fallback: "发送验证码失败"
        )
        try ensureSuccess(obj, "验证码发送失败")
    }

    func loginWithSms(phone: String, smsCode: String) async throws -> QzxySession {
        let clean = phone.trimmed
        let code = smsCode.trimmed
        guard QzxyCrypto.isValidPhone(clean) else { throw QzxyError.business("请输入 11 位手机号") }
        guard !code.isEmpty else { throw QzxyError.business("请输入短信验证码") }
        let obj = try await requestJSON(
            "POST", path: "/user/registerAndLogin", query: [],
            form: [("telephone", clean), ("smsCode", code), ("type", "5"), ("phoneSystem", "android"), ("version", "6.5.28")],
            projectId: "", fallback: "短信登录失败"
        )
        return try await handleLoginResponse(phone: clean, root: obj)
    }

    private func handleLoginResponse(phone: String, root: [String: Any]) async throws -> QzxySession {
        try ensureSuccess(root, "趣智登录失败")
        guard let data = root["data"] as? [String: Any] else { throw QzxyError.parse("登录响应缺少 data") }
        let acc = data["userAccount"] as? [String: Any]
        var session = QzxySession(
            loginCode: data.zStr("loginCode") ?? "",
            userId: data.zStr("userId") ?? "",
            accountId: (acc?.zStr("accountId")) ?? data.zStr("accountId") ?? "",
            projectId: (acc?.zStr("projectId")) ?? data.zStr("projectId") ?? "",
            telephone: phone,
            displayName: acc?.zStr("name") ?? ""
        )
        guard session.isLoggedIn else { throw QzxyError.parse("未获取到有效的趣智登录凭证") }
        // 顺带拉取多项目账户映射与学校名（不阻断登录成功）
        if let projects = try? await fetchProjectAccounts(session) {
            session.projectAccounts = projects
        }
        session.projectAccounts[session.projectId] = session.accountId
        if let school = try? await fetchSchoolName(session), !school.isEmpty {
            session.schoolName = school
        }
        return session
    }

    private func fetchProjectAccounts(_ session: QzxySession) async throws -> [String: String] {
        let obj = try await authedGET("/user/project/list", session: session)
        guard let arr = obj["data"] as? [Any] else { return [:] }
        var out: [String: String] = [:]
        for el in arr {
            guard let o = el as? [String: Any] else { continue }
            let pid = o.zStr("projectId") ?? ""
            let aid = o.zStr("accountId") ?? ""
            if !pid.isEmpty && !aid.isEmpty { out[pid] = aid }
        }
        return out
    }

    private func fetchSchoolName(_ session: QzxySession) async throws -> String {
        let obj = try await authedGET("/project/info/triple", session: session)
        return (obj["data"] as? [String: Any])?.zStr("projectName") ?? ""
    }

    // MARK: - 钱包 / 账单

    struct WalletResult {
        var walletYuan: Double?
        var campusSigned: Bool
        var campusYuan: Double?
        var bills: [QzxyBillItem]
    }

    func fetchWalletAndBills(session: QzxySession) async throws -> WalletResult {
        let wObj = try await authedGET("/account/wallet", session: session)
        try ensureSuccess(wObj, "获取钱包余额失败")
        let wallet = try parseWalletBalance(wObj)

        var campusSigned = false
        var campusYuan: Double? = nil
        if let cObj = try? await authedGET("/settlement/campus/userInfo", session: session) {
            if !isUnsupportedCampusPayment(cObj) {
                if let state = try? parseCampusCardState(cObj) {
                    campusSigned = state.0
                    campusYuan = state.1
                }
            }
        }

        var bills: [QzxyBillItem] = []
        if let recent = try? await fetchRecentBills(session: session) { bills = recent }
        return WalletResult(walletYuan: wallet, campusSigned: campusSigned, campusYuan: campusYuan, bills: bills)
    }

    private func fetchRecentBills(session: QzxySession) async throws -> [QzxyBillItem] {
        let fmt = DateFormatter()
        fmt.locale = Locale(identifier: "en_US_POSIX")
        fmt.timeZone = CampusTime.zone
        fmt.dateFormat = "yyyy-MM"
        let cal = CampusTime.calendar
        let now = Date()
        let prev = cal.date(byAdding: .month, value: -1, to: now) ?? now
        let months = [fmt.string(from: now), fmt.string(from: prev)]
        var out: [QzxyBillItem] = []
        var seen = Set<String>()
        for month in months {
            let obj = try await authedGET(
                "/order/query/account/bill/list", session: session,
                extraQuery: [("month", month), ("billRequestType", "2")]
            )
            try ensureSuccess(obj, "获取消费账单失败")
            let items = try parseBillsResponse(obj)
            for item in items where seen.insert("\(item.orderId)_\(item.consumeDate)").inserted {
                out.append(item)
            }
        }
        return out
    }

    // MARK: - 设备查询

    /// 输入 12 位 MAC / 冒号 MAC / 扫码得到的设备串，查询并返回设备。优先使用数据库台账 MAC 变体。
    func lookupDevice(session: QzxySession, rawInput: String) async throws -> QzxyDevice {
        let rawPlain = QzxyCrypto.normalizeMacPlain(rawInput)
            ?? extractMacFromScan(rawInput).flatMap { QzxyCrypto.normalizeMacPlain($0) }
        guard let rawPlain = rawPlain else {
            throw QzxyError.business("无法识别设备 MAC，请扫设备贴纸或输入 12 位 MAC 地址")
        }
        let variants = QzxyCrypto.macLookupVariants(rawPlain)
        var matchedData: [String: Any]? = nil
        var matchedVariant = variants.first ?? rawPlain
        var lastResponse: [String: Any]? = nil
        for variant in variants {
            let obj = try await authedGET("/device/info/mac", session: session, extraQuery: [("macAddress", variant)])
            lastResponse = obj
            if let d = obj["data"] as? [String: Any], obj.zBool("success") == true {
                matchedData = d
                matchedVariant = variant
                break
            }
        }
        guard let d = matchedData else {
            if let last = lastResponse {
                let msg = last.zStr("errorMessage") ?? last.zStr("msg") ?? ""
                if last.zBool("success") != true && !msg.isEmpty { throw QzxyError.business(msg) }
            }
            throw QzxyError.business("未查到该 MAC 对应的趣智设备，请确认设备贴纸上的 MAC 地址")
        }
        let ledgerMac = QzxyCrypto.normalizeMacPlain(d.zStr("macAddress") ?? "") ?? QzxyCrypto.normalizeMacPlain(matchedVariant) ?? rawPlain
        let realMac = QzxyCrypto.normalizeMacPlain(d.zStr("realMac") ?? "")
        let connectMac = realMac ?? (rawPlain != ledgerMac ? rawPlain : "")
        let isBle = (d.zBool("isBle") == true) || (d.zInt("isBle") == 1) || (d.zInt("communicationTypeId") == 1)
        let device = QzxyDevice(
            deviceId: d.zStr("deviceId") ?? "",
            deviceName: {
                let n = d.zStr("deviceName") ?? ""
                return n.isEmpty ? "趣智设备 \(ledgerMac)" : n
            }(),
            snCode: {
                let s = d.zStr("snCode") ?? ""
                return s.isEmpty ? ledgerMac : s
            }(),
            macPlain: ledgerMac,
            projectId: {
                let p = d.zStr("projectId") ?? ""
                return p.isEmpty ? session.projectId : p
            }(),
            bigTypeId: d.zInt("bigTypeId") ?? 0,
            smallTypeId: d.zInt("smallTypeId") ?? 0,
            withholdMoney: d.zDbl("withholdMoney") ?? 0.0,
            onlineStatusId: d.zInt("onlineStatusId") ?? 1,
            isBle: isBle,
            connectMac: connectMac
        )
        return device
    }

    private func extractMacFromScan(_ raw: String) -> String? {
        // 扫码结果中可能包含 macAddress=XX:XX:... 或 mac= 参数
        let patterns = ["macAddress=([0-9A-Fa-f:%\\-]{12,17})", "mac=([0-9A-Fa-f:%\\-]{12,17})", "([0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5})"]
        for p in patterns {
            if let re = try? NSRegularExpression(pattern: p),
               let m = re.firstMatch(in: raw, range: NSRange(raw.startIndex..., in: raw)),
               let r = Range(m.range(at: 1), in: raw) {
                return String(raw[r])
            }
        }
        return nil
    }

    // MARK: - 云端启停（tcpDevice）

    /// 启动云端设备：下发起动指令 → 轮询确认订单号（最多 8 次）→ 兜底查 queryUsing。
    /// 返回确认到的订单号；可能为空字符串（调用方必须把空订单号视为「启动结果未知」）。
    func startCloudDevice(session: QzxySession, device: QzxyDevice) async throws -> String {
        let sn = device.snCode.isEmpty ? device.macPlain : device.snCode
        let startObj = try await authedPOST(
            "/order/tcpDevice/downRate/rateOrder", session: session,
            extraFields: [("xfModel", "0"), ("snCode", sn)], targetProjectId: device.projectId,
            fallback: "开启设备失败"
        )
        try ensureSuccess(startObj, "开启设备失败")

        var confirmedOrderNo = ""
        for attempt in 0..<8 {
            let delayMs: UInt64 = attempt == 0 ? 600 : 850
            try? await Task.sleep(nanoseconds: delayMs * 1_000_000)
            if let res = try? await authedPOST(
                "/order/tcpDevice/query/downRateResult", session: session,
                extraFields: [("snCode", sn)], targetProjectId: device.projectId
            ) {
                let d = res["data"] as? [String: Any]
                let ono = d?.zStr("orderNo") ?? ""
                if res.zBool("success") == true && !ono.isEmpty {
                    confirmedOrderNo = ono
                    break
                }
            }
        }
        if confirmedOrderNo.isEmpty {
            if let using = try? await authedPOST(
                "/order/tcpDevice/query/rateOrder/using", session: session,
                extraFields: [("xfModel", "0"), ("snCode", sn)], targetProjectId: device.projectId
            ), using.zBool("success") == true {
                confirmedOrderNo = (using["data"] as? [String: Any])?.zStr("orderNo") ?? ""
            }
        }
        return confirmedOrderNo
    }

    /// 查询进行中的云端订单号（queryUsing），失败返回空串。
    func queryUsingOrderNo(session: QzxySession, device: QzxyDevice) async -> String {
        let sn = device.snCode.isEmpty ? device.macPlain : device.snCode
        guard let using = try? await authedPOST(
            "/order/tcpDevice/query/rateOrder/using", session: session,
            extraFields: [("xfModel", "0"), ("snCode", sn)], targetProjectId: device.projectId
        ), using.zBool("success") == true else { return "" }
        return (using["data"] as? [String: Any])?.zStr("orderNo") ?? ""
    }

    /// 云端关阀 + 轮询确认设备空闲 + 查询消费结算金额（厘转元，可能为 nil）。
    func stopCloudDevice(session: QzxySession, device: QzxyDevice, orderNo initialOrderNo: String) async throws -> Double? {
        let sn = device.snCode.isEmpty ? device.macPlain : device.snCode
        var orderNo = initialOrderNo
        if orderNo.isEmpty { orderNo = await queryUsingOrderNo(session: session, device: device) }
        guard !orderNo.isEmpty else {
            throw QzxyError.business("未获取到进行中的订单号，请稍后重试或到账单核对")
        }

        let closeObj = try await authedPOST(
            "/order/tcpDevice/closeOrder", session: session,
            extraFields: [("snCode", sn), ("orderNo", orderNo)], targetProjectId: device.projectId
        )
        let closeCode = closeObj.zInt("errorCode") ?? 0
        if closeObj.zBool("success") != true && closeCode != 307 {
            throw QzxyError.business(closeObj.zStr("errorMessage") ?? "关水指令未受理")
        }

        // 轮询 queryUsing 确认空闲（最多 8 次）；查询失败或仍在用都不能当作已停止。
        var confirmedIdle = false
        for _ in 0..<8 {
            try? await Task.sleep(nanoseconds: 850_000_000)
            if let using = try? await authedPOST(
                "/order/tcpDevice/query/rateOrder/using", session: session,
                extraFields: [("xfModel", "0"), ("snCode", sn)], targetProjectId: device.projectId
            ), isCloudDeviceIdle(using, expectedOrderNo: orderNo) {
                confirmedIdle = true
                break
            }
        }
        guard confirmedIdle else {
            throw QzxyError.network("关水指令已受理，但尚未确认设备停止，已保留活跃订单；请核对设备状态后稍后重试，切勿重复关水")
        }

        // 查询消费结果（consumeMoney 单位为厘，1 元 = 1000 厘）
        for _ in 0..<4 {
            try? await Task.sleep(nanoseconds: 700_000_000)
            if let settle = try? await authedPOST(
                "/order/consumeOrder/result/query", session: session,
                extraFields: [("snCode", sn), ("orderNo", orderNo)], targetProjectId: device.projectId
            ), settle.zBool("success") == true {
                if let li = ((settle["data"] as? [String: Any])?.zDbl("consumeMoney")) {
                    return li / 1000.0
                }
            }
        }
        return nil
    }

    /// 只读探测：true=仍在为当前订单工作，false=明确已停止/换成其它订单，nil=无法确认。
    func probeCloudRunning(session: QzxySession, device: QzxyDevice, orderNo: String) async -> Bool? {
        guard !orderNo.isEmpty else { return nil }
        let sn = device.snCode.isEmpty ? device.macPlain : device.snCode
        guard let using = try? await authedPOST(
            "/order/tcpDevice/query/rateOrder/using", session: session,
            extraFields: [("xfModel", "0"), ("snCode", sn)], targetProjectId: device.projectId
        ) else { return nil }
        if using.zBool("success") != true { return nil }
        guard let data = using["data"] as? [String: Any] else { return nil }
        let activeNo = data.zStr("orderNo") ?? ""
        return activeNo == orderNo
    }

    /// 云端停水轮询：只有明确成功的查询返回“无订单或不是当前订单”才能确认设备已空闲。
    func isCloudDeviceIdle(_ using: [String: Any]?, expectedOrderNo: String) -> Bool {
        guard let using = using, !expectedOrderNo.isEmpty else { return false }
        if using.zBool("success") != true { return false }
        let activeOrderNo = (using["data"] as? [String: Any])?.zStr("orderNo") ?? ""
        return activeOrderNo.isEmpty || activeOrderNo != expectedOrderNo
    }

    // MARK: - 解析

    private func parseWalletBalance(_ obj: [String: Any]) throws -> Double? {
        guard let rawData = obj["data"] else { throw QzxyError.parse("钱包余额响应缺少 data") }
        if rawData is NSNull { return nil }
        guard let d = rawData as? [String: Any] else { throw QzxyError.parse("钱包余额响应 data 格式异常") }
        if d["money"] == nil && d["accountRealMoney"] == nil { throw QzxyError.parse("钱包余额响应缺少金额字段") }
        return try strictDouble(d, "money") ?? strictDouble(d, "accountRealMoney")
    }

    private func parseCampusCardState(_ obj: [String: Any]) throws -> (Bool, Double?) {
        guard let rawData = obj["data"] else { throw QzxyError.parse("校园卡响应缺少 data") }
        if rawData is NSNull { return (false, nil) }
        guard let d = rawData as? [String: Any] else { throw QzxyError.parse("校园卡响应 data 格式异常") }
        guard d["signStatus"] != nil else { throw QzxyError.parse("校园卡响应缺少 signStatus") }
        let signed = (try strictInt(d, "signStatus") ?? 0) == 1
        if signed {
            guard let yuan = try strictDouble(d, "amount") else { throw QzxyError.parse("校园卡余额响应缺少金额字段") }
            return (true, yuan)
        }
        return (false, nil)
    }

    private func isUnsupportedCampusPayment(_ obj: [String: Any]) -> Bool {
        if obj.zBool("success") == true { return false }
        if obj.zInt("errorCode") != 12 { return false }
        let message = obj.zStr("errorMessage") ?? obj.zStr("msg") ?? obj.zStr("displayMessage") ?? ""
        return message == "无效支付配置"
    }

    private func parseBillsResponse(_ obj: [String: Any]) throws -> [QzxyBillItem] {
        guard let rawData = obj["data"] else { throw QzxyError.parse("消费账单响应缺少 data") }
        if rawData is NSNull { return [] }
        guard let arr = rawData as? [Any] else { throw QzxyError.parse("消费账单响应 data 格式异常") }
        if arr.isEmpty { return [] }
        var out: [QzxyBillItem] = []
        for el in arr {
            guard let wrapper = el as? [String: Any] else { continue }
            let dto = (wrapper["consumeBillDTO"] as? [String: Any]) ?? wrapper
            let date = dto.zStr("consumeDate") ?? ""
            let money = dto.zStr("consumeMoney") ?? ""
            let desc = dto.zStr("description") ?? ""
            if date.isEmpty && desc.isEmpty { continue }
            out.append(QzxyBillItem(
                orderId: dto.zStr("orderId") ?? "",
                consumeDate: date,
                consumeMoneyYuan: money.isEmpty ? "0.00" : money,
                description: desc.isEmpty ? "趣智校园消费" : desc
            ))
        }
        if out.isEmpty { throw QzxyError.parse("消费账单列表格式异常") }
        return out
    }

    private func strictDouble(_ obj: [String: Any], _ key: String) throws -> Double? {
        guard let raw = obj[key] else { return nil }
        if raw is NSNull { return nil }
        if let n = raw as? NSNumber { return n.doubleValue }
        if let s = raw as? String {
            let t = s.trimmed
            guard let d = Double(t) else { throw QzxyError.parse("字段 \(key) 数值格式异常") }
            return d
        }
        throw QzxyError.parse("字段 \(key) 格式异常")
    }

    private func strictInt(_ obj: [String: Any], _ key: String) throws -> Int? {
        guard let raw = obj[key] else { return nil }
        if raw is NSNull { return nil }
        if let n = raw as? NSNumber { return n.intValue }
        if let s = raw as? String {
            let t = s.trimmed
            guard let v = Int(t) else { throw QzxyError.parse("字段 \(key) 数值格式异常") }
            return v
        }
        throw QzxyError.parse("字段 \(key) 格式异常")
    }

    // MARK: - 请求底层

    private func authedGET(_ path: String, session: QzxySession, targetProjectId: String? = nil,
                           extraQuery: [(String, String)] = [], fallback: String = "请求趣智服务失败") async throws -> [String: Any] {
        let fields = session.authFields(targetProjectId: targetProjectId)
        var q = fields
        for (k, v) in extraQuery {
            if let idx = q.firstIndex(where: { $0.0 == k }) { q[idx] = (k, v) } else { q.append((k, v)) }
        }
        let pid = fields.first(where: { $0.0 == "projectId" })?.1 ?? ""
        return try await requestJSON("GET", path: path, query: q, form: nil, projectId: pid, fallback: fallback)
    }

    private func authedPOST(_ path: String, session: QzxySession, extraFields: [(String, String)],
                            targetProjectId: String? = nil, bleCompat: Bool = false,
                            fallback: String = "请求趣智服务失败") async throws -> [String: Any] {
        var fields = session.authFields(targetProjectId: targetProjectId)
        if bleCompat {
            // 蓝牙三接口兼容参数：服务端自 2026-12 起对旧蓝牙接口拦截 phoneSystem=android，仅放行 ios + 6.5.34。
            fields = fields.map { (k, v) in
                if k == "phoneSystem" { return (k, "ios") }
                if k == "version" { return (k, "6.5.34") }
                return (k, v)
            }
        }
        var form = extraFields
        for (k, v) in fields where !extraFields.contains(where: { $0.0 == k }) { form.append((k, v)) }
        let pid = fields.first(where: { $0.0 == "projectId" })?.1 ?? ""
        return try await requestJSON("POST", path: path, query: [], form: form, projectId: pid, fallback: fallback)
    }

    // MARK: - 蓝牙水表接口（ios/6.5.34 兼容通道）

    struct BleRatePayload {
        var downHex: String
        var consumeDate: String
        var orderNo: String
    }

    /// 向服务端请求蓝牙费率包：返回需写入 0x21 的 downData(HEX)、consumeDate 与订单号。
    func bleRateOrder(session: QzxySession, device: QzxyDevice, protocolType: String, randomNumberLower: String,
                      macType: String, signature: String) async throws -> BleRatePayload {
        let fields: [(String, String)] = [
            ("deviceId", device.deviceId),
            ("macAddress", device.macPlain),
            ("macType", macType),
            ("bigTypeId", String(device.bigTypeId)),
            ("smallTypeId", String(device.smallTypeId)),
            ("protocolType", protocolType),
            ("randomNumber", randomNumberLower.lowercased()),
            ("xfModel", "0"),
            ("signature", signature),
        ]
        let obj = try await authedPOST(
            "/order/downRate/bluetooth/rateOrder", session: session, extraFields: fields,
            targetProjectId: device.projectId, bleCompat: true
        )
        try ensureSuccess(obj, "获取蓝牙费率包失败")
        guard let d = obj["data"] as? [String: Any] else { throw QzxyError.parse("蓝牙费率包响应为空") }
        return BleRatePayload(
            downHex: d.zStr("downData") ?? "",
            consumeDate: d.zStr("consumeDate") ?? "",
            orderNo: d.zStr("orderNo") ?? d.zStr("liquidOrderNo") ?? ""
        )
    }

    /// 设备明确拒绝/确认未启动后上报作废；返回服务端是否明确受理（success=true）。
    @discardableResult
    func bleFail(session: QzxySession, projectId: String = "", consumeDate: String, signature: String) async -> Bool {
        guard let obj = try? await authedPOST(
            "/order/upload/bluetooth/fail", session: session,
            extraFields: [("consumeDate", consumeDate), ("signature", signature)],
            targetProjectId: projectId, bleCompat: true
        ) else { return false }
        return obj.zBool("success") == true
    }

    /// 上传蓝牙水表采集到的消费数据结算（返回原始响应，由上层按 success/errorCode 分类）。
    func bleUpload(session: QzxySession, device: QzxyDevice, protocolType: String, randomNumberLower: String,
                   xfDataLower: String, signature: String) async throws -> [String: Any] {
        let fields: [(String, String)] = [
            ("protocolType", protocolType),
            ("randomNumber", randomNumberLower.lowercased()),
            ("xfData", xfDataLower.lowercased()),
            ("signature", signature),
        ]
        return try await authedPOST(
            "/order/upload/bluetooth/data", session: session, extraFields: fields,
            targetProjectId: device.projectId, bleCompat: true
        )
    }

    private func requestJSON(_ method: String, path: String, query: [(String, String)], form: [(String, String)]?,
                             projectId: String, fallback: String) async throws -> [String: Any] {
        var comps = URLComponents(string: base + path)!
        if !query.isEmpty {
            comps.queryItems = query.map { URLQueryItem(name: $0.0, value: $0.1) }
        }
        guard let url = comps.url else { throw QzxyError.parse("\(fallback)：请求地址无效") }
        var req = URLRequest(url: url)
        req.httpMethod = method
        req.timeoutInterval = 15
        if !projectId.isEmpty && projectId != "0" {
            req.setValue(projectId, forHTTPHeaderField: "Config-Project")
            req.setValue(Self.projectKeys, forHTTPHeaderField: "Config-Keys")
        }
        if let form = form {
            req.httpBody = HTTP.formBody(form)
            req.setValue("application/x-www-form-urlencoded; charset=UTF-8", forHTTPHeaderField: "Content-Type")
        }
        let data: Data
        let response: URLResponse
        do {
            (data, response) = try await session.data(for: req)
        } catch let e as URLError {
            if e.code == .timedOut { throw QzxyError.network("\(fallback)：连接趣智服务器超时，请稍后重试") }
            throw QzxyError.network("\(fallback)：连接趣智服务器失败，请检查网络后重试")
        } catch {
            throw QzxyError.network("\(fallback)：连接趣智服务器失败，请检查网络后重试")
        }
        let http = response as? HTTPURLResponse
        let code = http?.statusCode ?? 0
        if code == 401 || code == 403 { throw QzxyError.authExpired("趣智登录状态已失效，请重新登录") }
        if !(200..<300).contains(code) { throw QzxyError.network("\(fallback)（HTTP \(code)）") }
        guard let obj = JSONUtil.parse(data) as? [String: Any] else {
            throw QzxyError.parse("\(fallback)：响应非 JSON 格式")
        }
        return obj
    }

    private func ensureSuccess(_ obj: [String: Any], _ fallback: String) throws {
        if obj.zBool("success") == true { return }
        let msg = obj.zStr("errorMessage") ?? obj.zStr("msg") ?? fallback
        let hints = ["登录", "token", "失效", "过期", "认证", "未登录", "请重新"]
        if hints.contains(where: { msg.localizedCaseInsensitiveContains($0) }) {
            throw QzxyError.authExpired("趣智会话已过期（\(msg)），请重新登录")
        }
        throw QzxyError.business(msg)
    }
}

// MARK: - JSON 便捷读取

extension Dictionary where Key == String, Value == Any {
    func zStr(_ key: String) -> String? {
        guard let v = self[key], !(v is NSNull) else { return nil }
        if let s = v as? String {
            let t = s.trimmed
            return t.isEmpty ? nil : t
        }
        if let n = v as? NSNumber { return n.stringValue }
        return nil
    }

    func zInt(_ key: String) -> Int? {
        guard let v = self[key], !(v is NSNull) else { return nil }
        if let n = v as? NSNumber { return n.intValue }
        if let s = v as? String { return Int(s.trimmed) }
        return nil
    }

    func zDbl(_ key: String) -> Double? {
        guard let v = self[key], !(v is NSNull) else { return nil }
        if let n = v as? NSNumber { return n.doubleValue }
        if let s = v as? String { return Double(s.trimmed) }
        return nil
    }

    func zBool(_ key: String) -> Bool? {
        guard let v = self[key], !(v is NSNull) else { return nil }
        if let n = v as? NSNumber {
            if CFGetTypeID(n) == CFBooleanGetTypeID() { return n.boolValue }
            return n.intValue != 0
        }
        if let s = v as? String {
            switch s.trimmed.lowercased() {
            case "true", "1": return true
            case "false", "0": return false
            default: return nil
            }
        }
        return nil
    }
}
