import Foundation
import CoreFoundation

/// 胖乖生活（企鹅科技 userapi.qiekj.com）HTTP 客户端：
/// 短信登录 / Token 导入、账户余额与积分、今日签到与每日签到、常用设备与订单列表、扫码/SN 绑定设备、设备详情与档位费率查询。
/// 对齐 Android 端 data/qiekj/QiekjRepository.kt 的只读与账户接口；下单支付/开阀停水结算流程未移植。
struct QiekjClient {
    static let shared = QiekjClient()

    private final class NoRedirectDelegate: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }

    private static let noRedirectDelegate = NoRedirectDelegate()

    private let session: URLSession = {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 15
        config.timeoutIntervalForResource = 35
        config.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        config.urlCache = nil
        config.waitsForConnectivity = false
        return URLSession(configuration: config)
    }()

    private let noRedirectSession: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 10
        config.httpShouldSetCookies = false
        config.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        config.urlCache = nil
        return URLSession(configuration: config, delegate: QiekjClient.noRedirectDelegate, delegateQueue: nil)
    }()

    // MARK: - 登录

    func sendSmsCode(phone: String) async throws {
        let clean = phone.trimmed
        guard clean.count == 11, clean.allSatisfy({ $0.isNumber }) else { throw QiekjError.business("请输入 11 位手机号") }
        let res = try await postForm(path: "/common/sms/sendCode", fields: [("phone", clean), ("template", "reg")], token: "")
        try ensureOk(res, "验证码发送失败")
    }

    func loginWithSms(phone: String, code: String) async throws -> String {
        let res = try await postForm(
            path: "/user/reg",
            fields: [("channel", QiekjSigner.channel), ("phone", phone.trimmed), ("verify", code.trimmed)],
            token: ""
        )
        try ensureOk(res, "胖乖登录失败")
        if let d = res["data"] as? [String: Any], let tk = d.zStr("token"), !tk.isEmpty { return tk }
        if let s = res["data"] as? String, !s.trimmed.isEmpty { return s.trimmed }
        throw QiekjError.parse("登录成功但未返回有效 Token")
    }

    // MARK: - 账户信息

    struct BalanceInfo {
        var balance: String?
        var tokenCoin: String?
        var integral: String?
    }

    func fetchUserInfo(token: String) async throws -> [String: Any] {
        let obj = try await postForm(path: "/user/info", fields: [("token", token)], token: token)
        try ensureOk(obj, "刷新胖乖账户信息失败")
        guard let d = obj["data"] as? [String: Any] else { throw QiekjError.parse("账户信息响应 data 缺失或格式异常") }
        return d
    }

    func fetchBalance(token: String) async throws -> BalanceInfo {
        let obj = try await postForm(path: "/user/balance", fields: [("shopId", ""), ("token", token)], token: token)
        try ensureOk(obj, "刷新胖乖余额失败")
        guard let d = obj["data"] as? [String: Any] else { throw QiekjError.parse("账户余额响应 data 缺失或格式异常") }
        return BalanceInfo(balance: d.zStr("balance"), tokenCoin: d.zStr("tokenCoin"), integral: d.zStr("integral"))
    }

    func fetchTodaySignedIn(token: String) async throws -> Bool {
        let obj = try await postForm(path: "/signin/todaySignIn", fields: [("token", token)], token: token)
        try ensureOk(obj, "刷新今日签到状态失败")
        guard let d = obj["data"] as? [String: Any] else { throw QiekjError.parse("签到状态响应 data 缺失或格式异常") }
        guard let raw = d["isSignIn"], !(raw is NSNull) else { throw QiekjError.parse("签到状态响应缺少 isSignIn") }
        if let n = raw as? NSNumber {
            if CFGetTypeID(n) == CFBooleanGetTypeID() { return n.boolValue }
            return n.intValue != 0
        }
        if let s = raw as? String {
            switch s.trimmed.lowercased() {
            case "1", "true": return true
            case "0", "false": return false
            default: throw QiekjError.parse("签到状态格式异常")
            }
        }
        throw QiekjError.parse("签到状态格式异常")
    }

    func fetchLatestDevices(token: String) async throws -> [QiekjDevice] {
        let obj = try await postForm(path: "/goods/latestUsed", fields: [("categoryCode", ""), ("token", token)], token: token)
        try ensureOk(obj, "刷新常用设备失败")
        return try QiekjParser.parseDevicesStrict(obj["data"])
    }

    func fetchOrders(token: String) async throws -> [QiekjOrderItem] {
        let obj = try await postForm(
            path: "/order/list",
            fields: [("page", "1"), ("pageSize", "20"), ("displayTag", "0"), ("token", token)],
            token: token
        )
        try ensureOk(obj, "刷新胖乖订单失败")
        return try QiekjParser.parseOrdersStrict(obj["data"])
    }

    /// 每日一键签到领胖乖积分。返回给用户展示的提示文案。
    func doDailySignIn(token: String) async throws -> String {
        var actId = "600001"
        if let acts = try? await postForm(path: "/signin/signInAcList", fields: [("token", token)], token: token),
           let first = QiekjParser.firstActivityId(acts["data"]) {
            actId = first
        }
        let res = try await postForm(path: "/signin/doUserSignIn", fields: [("activityId", actId), ("token", token)], token: token)
        try ensureOk(res, "今日签到未成功")
        let d = res["data"] as? [String: Any]
        let total = d?.zStr("totalIntegral") ?? d?.zStr("integral") ?? ""
        let days = d?.zStr("totalDays") ?? ""
        var parts: [String] = ["签到成功"]
        if !days.isEmpty { parts.append("连续 \(days) 天") }
        if !total.isEmpty { parts.append("累计积分 \(total)") }
        return parts.joined(separator: "，")
    }

    // MARK: - 设备绑定 / 查询

    /// 解析扫码/SN/Token 迁移串并添加设备；若输入是 `qiekj-login:1|<token>` 则由调用方先行处理。
    func scanAndAddDevice(token: String, rawInput: String) async throws -> QiekjDevice {
        let trimmed = rawInput.trimmed
        var parsed = QiekjSigner.parseScanInput(trimmed)
        if parsed.loginToken != nil { throw QiekjError.business("这是登录 Token 迁移串，请使用「导入 Token」") }
        if !parsed.hasExplicitParams && trimmed.lowercased().hasPrefix("http") {
            if let resolved = await resolveRedirectScanPayload(trimmed) { parsed = resolved }
        }
        guard parsed.isValidDevice else {
            throw QiekjError.business("无法识别胖乖设备二维码或 SN，请核对后重试")
        }
        var res = try await postForm(
            path: "/goods/scan/v2",
            fields: [("NQT", parsed.nqt), ("SN", parsed.sn), ("IMEI", parsed.imei), ("token", token)],
            token: token
        )
        // 无显式参数名、仅从短链路径尾段提取的标识可能是 NQT 而非 SN；只读查询失败时回退试一次 NQT。
        if !isAccepted(res) && parsed.fromUrlTail && parsed.nqt.isEmpty && !parsed.sn.isEmpty
            && !isReLoginRejection(res, res.zStr("msg") ?? res.zStr("message") ?? "") {
            if let fallback = try? await postForm(
                path: "/goods/scan/v2",
                fields: [("NQT", parsed.sn), ("SN", ""), ("IMEI", ""), ("token", token)],
                token: token
            ), isAccepted(fallback) {
                res = fallback
            }
        }
        try ensureOk(res, "识别设备失败")
        guard let dataObj = res["data"] as? [String: Any] else { throw QiekjError.business("未查到对应胖乖设备") }
        guard var dev = QiekjParser.parseSingleDevice(dataObj) else { throw QiekjError.parse("设备数据缺少 goodsId") }
        dev.favorite = true
        return dev
    }

    /// 针对不含显式 NQT/SN 参数的胖乖短链二维码，只读探测最多 2 跳 302 Location 提取设备参数。
    private func resolveRedirectScanPayload(_ startUrl: String) async -> QiekjParsedScan? {
        var current = startUrl
        for _ in 0..<2 {
            guard let url = URL(string: current) else { return nil }
            var req = URLRequest(url: url)
            req.httpMethod = "GET"
            req.setValue(QiekjSigner.userAgent, forHTTPHeaderField: "User-Agent")
            guard let (_, response) = try? await noRedirectSession.data(for: req),
                  let http = response as? HTTPURLResponse,
                  let loc = http.value(forHTTPHeaderField: "Location")?.trimmed, !loc.isEmpty else { return nil }
            let parsed = QiekjSigner.parseScanInput(loc)
            if parsed.hasExplicitParams { return parsed }
            let lower = loc.lowercased()
            if !lower.hasPrefix("http://") && !lower.hasPrefix("https://") { return nil }
            current = loc
        }
        return nil
    }

    /// 读取设备详情与可用档位/费率。返回 .ready(设备, 档位) 或 .unpaid(未支付订单提示)。
    func inspectDevice(token: String, device: QiekjDevice) async throws -> QiekjInspectResult {
        let detRes = try await postForm(path: "/goods/normal/details", fields: [("goodsId", device.goodsId), ("token", token)], token: token)
        try ensureOk(detRes, "读取设备详情失败")
        let det = detRes["data"] as? [String: Any]

        if let errCode = det?.zStr("deviceErrorCode"), errCode != "0" {
            throw QiekjError.business(det?.zStr("deviceErrorMsg") ?? "设备状态异常（错误码 \(errCode)），请核对设备")
        }
        let soldState = det?.zInt("soldState")
        let isBluetooth = det?.zInt("isBluetooth") == 1 || det?.zBool("isBluetooth") == true
        var enriched = device
        if let n = det?.zStr("name"), !n.isEmpty { enriched.goodsName = n }
        if let c = det?.zStr("categoryCode"), !c.isEmpty { enriched.categoryCode = c }
        if let im = det?.zStr("imei"), !im.isEmpty { enriched.imei = im }
        if let og = det?.zStr("orgId"), !og.isEmpty { enriched.orgId = og }
        if let sh = det?.zStr("shopId"), !sh.isEmpty { enriched.shopId = sh }
        enriched.isBluetooth = isBluetooth
        enriched.soldState = soldState
        if let sold = soldState, sold != 1 {
            throw QiekjError.business("该设备当前离线或暂不可用（状态码 \(sold)），请确认设备在线后再试")
        }

        let skuRes = try await postForm(path: "/goods/normal/skus", fields: [("goodsId", device.goodsId), ("token", token)], token: token)
        // 未支付订单拦截（code=2128 或 data.incompleteOrderNo 非空）
        let skuData = skuRes["data"] as? [String: Any]
        let incompleteNo = skuData?.zStr("incompleteOrderNo") ?? ""
        if skuRes.zInt("code") == 2128 || !incompleteNo.isEmpty {
            let msg = skuRes.zStr("msg") ?? skuRes.zStr("message") ?? "账号存在未支付订单，结清后即可启动设备"
            return .unpaid(device: enriched, orderNo: incompleteNo, orderId: skuData?.zStr("incompleteOrderId"), message: msg)
        }
        try ensureOk(skuRes, "获取设备档位失败")

        let meteredUnit = QiekjParser.resolveMeteredUnit(det, enriched.category)
        var skus = QiekjParser.parseSkus(skuRes["data"], meteredUnit: meteredUnit)
        if skus.isEmpty {
            skus = QiekjParser.parseSkus(det?["skus"] ?? det?["skuList"], meteredUnit: meteredUnit)
        }
        if skus.isEmpty {
            var hint = "设备暂未返回可用档位"
            if let sold = soldState { hint += "（状态码 \(sold)）" }
            if isBluetooth { hint += "，该设备可能仅支持蓝牙连接" }
            hint += "，请确认设备在线或稍后重试"
            throw QiekjError.business(hint)
        }
        return .ready(device: enriched, skus: skus)
    }

    // MARK: - 请求底层

    /// 控设备/下单接口的风控元数据（categoryCode + imei，lat/lng 固定 "0"）。
    struct RiskMeta {
        var categoryCode: String
        var imei: String
        var lat: String = "0"
        var lng: String = "0"
    }

    // MARK: - 后付用水/淋浴 与 预付费设备（下单/支付/启停/停水结算）原始接口

    /// 后付资格与风控前置检查（饮水机）：全部为尽力调用，失败不阻断（与 Android 端 runCatching 一致）。
    func checkAfterpayEligibility(token: String, categoryCode: String, imei: String) async {
        _ = try? await postForm(path: "/userIntegral/checkUserIsRisk", fields: [("token", token)], token: token)
        _ = try? await postForm(path: "/payChannelRoute/addUserAfterPayChannel", fields: [("method", "15"), ("token", token)], token: token)
        if !imei.isEmpty {
            _ = try? await postForm(path: "/orderRisk/isCheckLocation", fields: [("categoryCode", categoryCode), ("imei", imei), ("token", token)], token: token)
        }
    }

    /// 后付解锁：饮水机 `/goods/water/unlock`，淋浴 `/goods/shower/unlock`（带 orderRisk 签名头）。返回原始信封。
    func unlockWaterOrShower(token: String, device: QiekjDevice, skuId: String) async throws -> [String: Any] {
        try ControlPlaneRuntime.shared.requireNativeWriteAllowed(ControlPlaneModuleIds.qiekj)
        let isShower = device.category == .shower
        let catCode = device.categoryCode.isEmpty ? (isShower ? "08" : "04") : device.categoryCode
        let path = isShower ? "/goods/shower/unlock" : "/goods/water/unlock"
        return try await postForm(
            path: path,
            fields: [("skuId", skuId), ("forbiddenPromotionTypes", ""), ("token", token)],
            token: token,
            risk: RiskMeta(categoryCode: catCode, imei: device.imei)
        )
    }

    /// 淋浴启动指令状态同步（msgId）。
    func msgSync(token: String, msgId: String) async throws -> [String: Any] {
        try await postForm(path: "/machine/msg/sync", fields: [("msgId", msgId), ("token", token)], token: token)
    }

    /// 只读同步设备工作状态：饮水机 `/goods/water/sync`，淋浴 `/goods/shower/sync`。
    func syncWaterOrShower(token: String, category: QiekjCategory, skuId: String) async throws -> [String: Any] {
        let path = category == .water ? "/goods/water/sync" : "/goods/shower/sync"
        return try await postForm(path: path, fields: [("skuId", skuId), ("token", token)], token: token)
    }

    /// 结束饮水机出水（带风控头）。
    func endWater(token: String, device: QiekjDevice) async throws -> [String: Any] {
        try await postForm(
            path: "/goods/endWater",
            fields: [("goodsId", device.goodsId), ("token", token)],
            token: token,
            risk: RiskMeta(categoryCode: device.categoryCode.isEmpty ? "04" : device.categoryCode, imei: device.imei)
        )
    }

    /// 远程结束淋浴。
    func remoteEndShower(token: String, device: QiekjDevice, orderNo: String) async throws -> [String: Any] {
        try await postForm(path: "/shower/goods/remoteEnd", fields: [("goodsId", device.goodsId), ("orderNo", orderNo), ("token", token)], token: token)
    }

    /// 后付账单生成/核对：`/order/afterPay/creating`。
    func afterPayCreating(token: String, orderNo: String) async throws -> [String: Any] {
        try await postForm(path: "/order/afterPay/creating", fields: [("orderNo", orderNo), ("token", token)], token: token)
    }

    func orderDetail(token: String, orderId: String) async throws -> [String: Any] {
        try await postForm(path: "/order/detail", fields: [("orderId", orderId), ("token", token)], token: token)
    }

    /// 统一通道预支付（原始信封，由 QiekjOperationLogic.classifyPaymentEnvelope 分类）。
    func prePay(token: String, orderNo: String) async throws -> [String: Any] {
        try await postForm(
            path: "/pay/unify/prePay",
            fields: [
                ("orderNo", orderNo), ("payType", QiekjOperationLogic.unifiedPayType), ("againFlag", "false"),
                ("outVoucherId", ""), ("thirdChannel", ""), ("channelDiscountToken", ""), ("token", token),
            ],
            token: token
        )
    }

    /// 统一通道确认支付。
    func pay(token: String, orderNo: String) async throws -> [String: Any] {
        try await postForm(
            path: "/pay/unify/pay",
            fields: [("orderNo", orderNo), ("payType", QiekjOperationLogic.unifiedPayType), ("token", token)],
            token: token
        )
    }

    /// 预付设备下单（`/trade/create`）：items = [{goodsId, skuId, quantity:1}]，promotions = []。
    func createTrade(token: String, device: QiekjDevice, skuId: String) async throws -> [String: Any] {
        try ControlPlaneRuntime.shared.requireNativeWriteAllowed(ControlPlaneModuleIds.qiekj)
        let itemObj: [[String: Any]] = [["goodsId": device.goodsId, "skuId": skuId, "quantity": 1]]
        let itemsData = try JSONSerialization.data(withJSONObject: itemObj)
        let items = String(data: itemsData, encoding: .utf8) ?? "[]"
        return try await postForm(
            path: "/trade/create",
            fields: [("items", items), ("promotions", "[]"), ("token", token)],
            token: token,
            risk: RiskMeta(categoryCode: device.categoryCode.isEmpty ? "00" : device.categoryCode, imei: device.imei)
        )
    }

    /// 查询预付订单的设备是否已启动。
    func deviceIsStart(token: String, orderNo: String) async throws -> [String: Any] {
        try await postForm(path: "/machine/device_is_start", fields: [("orderNo", orderNo), ("token", token)], token: token)
    }

    /// 补发预付设备启动指令。
    func tradeOrderStart(token: String, orderNo: String) async throws -> [String: Any] {
        try await postForm(path: "/trade/order/start", fields: [("orderNo", orderNo), ("token", token)], token: token)
    }

    func postForm(path: String, fields: [(String, String)], token: String, risk: RiskMeta? = nil) async throws -> [String: Any] {
        let ts = String(Int64(Date().timeIntervalSince1970 * 1000))
        let normPath = path.hasPrefix("/") ? path : "/" + path
        let sign = QiekjSigner.signRequest(encodedPath: normPath, timestamp: ts, token: token)
        let apiBase = ControlPlaneRuntime.shared.endpoint(
            moduleId: ControlPlaneModuleIds.qiekj,
            key: "apiBase",
            defaultURL: QiekjSigner.baseURL
        )
        guard let url = URL(string: apiBase + normPath) else { throw QiekjError.parse("胖乖接口地址无效") }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = 15
        req.httpBody = HTTP.formBody(fields)
        req.setValue("application/x-www-form-urlencoded; charset=UTF-8", forHTTPHeaderField: "Content-Type")
        req.setValue("application/json, text/plain, */*", forHTTPHeaderField: "Accept")
        req.setValue(QiekjSigner.userAgent, forHTTPHeaderField: "User-Agent")
        req.setValue(QiekjSigner.channel, forHTTPHeaderField: "channel")
        req.setValue(QiekjSigner.version, forHTTPHeaderField: "Version")
        req.setValue(QiekjSigner.phoneBrand, forHTTPHeaderField: "phoneBrand")
        req.setValue(QiekjSigner.deviceId, forHTTPHeaderField: "deviceId")
        req.setValue(ts, forHTTPHeaderField: "timestamp")
        req.setValue(sign, forHTTPHeaderField: "sign")
        req.setValue(token, forHTTPHeaderField: "Authorization")
        if !token.isEmpty { req.setValue(token, forHTTPHeaderField: "token") }
        if let r = risk {
            req.setValue(r.categoryCode, forHTTPHeaderField: "categoryCode")
            req.setValue(r.imei, forHTTPHeaderField: "imei")
            req.setValue(r.lat, forHTTPHeaderField: "lat")
            req.setValue(r.lng, forHTTPHeaderField: "lng")
            req.setValue(ts, forHTTPHeaderField: "orderRiskTimestamp")
            req.setValue(
                QiekjSigner.signOrderRisk(encodedPath: normPath, categoryCode: r.categoryCode, imei: r.imei,
                                          lat: r.lat, lng: r.lng, timestamp: ts, token: token),
                forHTTPHeaderField: "orderRiskSign"
            )
        }

        let data: Data
        let response: URLResponse
        do {
            (data, response) = try await session.data(for: req)
        } catch let e as URLError {
            if e.code == .timedOut { throw QiekjError.network("无法连接胖乖服务：连接超时，请稍后重试") }
            throw QiekjError.network("无法连接胖乖服务，请检查网络后重试")
        } catch {
            throw QiekjError.network("无法连接胖乖服务，请检查网络后重试")
        }
        let http = response as? HTTPURLResponse
        let code = http?.statusCode ?? 0
        if !(200..<300).contains(code) { throw QiekjError.network("胖乖服务返回 HTTP \(code)") }
        guard let obj = JSONUtil.parse(data) as? [String: Any] else {
            throw QiekjError.parse("胖乖接口返回非 JSON 响应")
        }
        return obj
    }

    func isAccepted(_ obj: [String: Any]?) -> Bool {
        guard let obj = obj, let code = obj.zInt("code") else { return false }
        let successFlag = obj.zBool("success")
        return (code == 0 || code == 200) && successFlag != false
    }

    func isReLoginRejection(_ obj: [String: Any], _ msg: String) -> Bool {
        if obj.zInt("code") == 2 { return true }
        if msg.contains("未登录") || msg.contains("登录失效") { return true }
        return msg.lowercased().contains("token")
    }

    func ensureOk(_ obj: [String: Any], _ fallback: String) throws {
        if isAccepted(obj) { return }
        let msg = obj.zStr("msg") ?? obj.zStr("message") ?? fallback
        if isReLoginRejection(obj, msg) { throw QiekjError.authExpired("胖乖登录状态已失效（\(msg)），请重新登录") }
        throw QiekjError.business(msg)
    }
}

// MARK: - 解析工具（对齐 QiekjRepository 的 parseSingleDevice / parseSkus / parseOrders）

enum QiekjParser {

    static func extractRefreshListArray(_ el: Any?) -> [Any]? {
        if let arr = el as? [Any] { return arr }
        if let obj = el as? [String: Any] {
            if let a = obj["list"] as? [Any] { return a }
            if let a = obj["records"] as? [Any] { return a }
            if let a = obj["items"] as? [Any] { return a }
        }
        return nil
    }

    static func parseSingleDevice(_ o: [String: Any]) -> QiekjDevice? {
        guard let id = o.zStr("goodsId") ?? o.zStr("id"), !id.isEmpty else { return nil }
        let name = o.zStr("goodsName") ?? o.zStr("name") ?? "胖乖设备 \(id)"
        var locParts: [String] = []
        for v in [o.zStr("parentPointName"), o.zStr("childPointName"), o.zStr("orgName")] {
            if let v = v, !v.isEmpty, !locParts.contains(v) { locParts.append(v) }
        }
        return QiekjDevice(
            goodsId: id,
            goodsName: name,
            categoryCode: o.zStr("categoryCode") ?? "",
            sn: o.zStr("sn") ?? "",
            imei: o.zStr("imei") ?? "",
            orgId: o.zStr("orgId") ?? "",
            shopId: o.zStr("shopId") ?? "",
            locationLabel: locParts.joined(separator: " · "),
            workStatus: o.zInt("workStatus") ?? 0
        )
    }

    static func parseDevicesStrict(_ el: Any?) throws -> [QiekjDevice] {
        guard let arr = extractRefreshListArray(el) else { throw QiekjError.parse("常用设备列表响应格式异常") }
        if arr.isEmpty { return [] }
        let parsed = arr.compactMap { ($0 as? [String: Any]).flatMap(parseSingleDevice) }
        if parsed.count != arr.count { throw QiekjError.parse("常用设备列表存在无法解析的条目") }
        return parsed
    }

    static func parseOrders(_ el: Any?) -> [QiekjOrderItem] {
        guard let arr = extractRefreshListArray(el) else { return [] }
        return arr.compactMap { item -> QiekjOrderItem? in
            guard let o = item as? [String: Any] else { return nil }
            guard let id = o.zStr("id") ?? o.zStr("orderNo") else { return nil }
            return QiekjOrderItem(
                id: id,
                orderNo: o.zStr("orderNo") ?? id,
                machineName: o.zStr("machineName") ?? "胖乖设备",
                functionName: o.zStr("machineFunctionName") ?? "",
                payPrice: o.zStr("payPrice") ?? o.zStr("markPrice") ?? "0.00",
                createTime: o.zStr("createTime") ?? o.zStr("payTime") ?? "",
                shopName: o.zStr("shopName") ?? "",
                orderStatus: o.zInt("orderStatus") ?? 0
            )
        }
    }

    static func parseOrdersStrict(_ el: Any?) throws -> [QiekjOrderItem] {
        guard let arr = extractRefreshListArray(el) else { throw QiekjError.parse("订单列表响应格式异常") }
        if arr.isEmpty { return [] }
        let parsed = parseOrders(arr)
        if parsed.count != arr.count { throw QiekjError.parse("订单列表存在无法解析的条目") }
        return parsed
    }

    static func resolveMeteredUnit(_ det: [String: Any]?, _ category: QiekjCategory) -> String {
        guard category == .water || category == .shower else { return "" }
        guard let ext = parseJsonObjectOrString(det?["extAttr"]) else { return "/秒" }
        return (ext.zInt("flowmeter") ?? 0) == 1 ? "/L" : "/秒"
    }

    static func parseSkus(_ el: Any?, meteredUnit: String = "") -> [QiekjSkuOption] {
        var arr: [Any]? = nil
        if let a = el as? [Any] {
            arr = a
        } else if let obj = el as? [String: Any] {
            for key in ["skus", "goodsSkus", "skuList", "skuVoList", "functionList", "list", "items"] {
                if let a = obj[key] as? [Any] { arr = a; break }
            }
        }
        guard let list = arr else { return [] }
        var out: [QiekjSkuOption] = []
        for item in list {
            guard let o = item as? [String: Any] else { continue }
            guard let skuId = o.zStr("skuId") ?? o.zStr("id") ?? o.zStr("goodsSkuId") else { continue }
            let name = o.zStr("name") ?? o.zStr("skuName") ?? o.zStr("desc") ?? "标准模式"
            let meteredPrice = extractMeteredLevelPrice(o["extAttr"])
            let price = meteredPrice ?? o.zStr("price") ?? o.zStr("salePrice") ?? o.zStr("markPrice") ?? "0.00"
            let unit = meteredPrice != nil ? meteredUnit : ""
            let dur = o.zStr("time") ?? o.zStr("realTime") ?? ""
            let available = o.zBool("scanAvailable") != false
            out.append(QiekjSkuOption(skuId: skuId, name: name, priceYuan: price, durationLabel: dur, billingUnit: unit, available: available))
        }
        return out
    }

    private static func extractMeteredLevelPrice(_ extEl: Any?) -> String? {
        guard let ext = parseJsonObjectOrString(extEl) else { return nil }
        guard let levels = ext["level"] as? [Any], let first = levels.first as? [String: Any] else { return nil }
        return first.zStr("price")
    }

    private static func parseJsonObjectOrString(_ el: Any?) -> [String: Any]? {
        if let o = el as? [String: Any] { return o }
        if let s = el as? String {
            let t = s.trimmed
            if t.hasPrefix("{"), let parsed = JSONUtil.parse(t) as? [String: Any] { return parsed }
        }
        return nil
    }

    /// 从 /signin/signInAcList 的 data 中取第一个活动 ID（data 为数组或 data.list）。
    static func firstActivityId(_ data: Any?) -> String? {
        var arr: [Any]? = nil
        if let a = data as? [Any] { arr = a }
        else if let o = data as? [String: Any] { arr = o["list"] as? [Any] }
        guard let first = arr?.first as? [String: Any] else { return nil }
        let id = first.zStr("activityId") ?? first.zStr("id")
        return (id?.isEmpty == false) ? id : nil
    }

    static func mergeDevices(primary: [QiekjDevice], secondary: [QiekjDevice]) -> [QiekjDevice] {
        var map: [String: QiekjDevice] = [:]
        var order: [String] = []
        for d in primary {
            if map[d.goodsId] == nil { order.append(d.goodsId) }
            map[d.goodsId] = d
        }
        for d in secondary {
            if let existing = map[d.goodsId] {
                var updated = existing
                updated.workStatus = d.workStatus
                updated.favorite = existing.favorite || d.favorite
                map[d.goodsId] = updated
            } else {
                order.append(d.goodsId)
                map[d.goodsId] = d
            }
        }
        return order.compactMap { map[$0] }
    }
}
