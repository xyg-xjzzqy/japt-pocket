import Foundation
import CoreFoundation

// MARK: - 闪开充电数据模型与解析（完全对齐 Android 端 data/charging/ChargingParser.kt）

enum ChargingAvailability: String, Codable, Hashable {
    case available = "AVAILABLE"
    case occupied = "OCCUPIED"
    case unknown = "UNKNOWN"

    var label: String {
        switch self {
        case .available: return "空闲可充"
        case .occupied: return "充电中"
        case .unknown: return "状态未知"
        }
    }
}

struct ChargingStation: Hashable, Identifiable {
    var id: Int64
    var name: String
    var code: String = ""
    var freeCount: Int = 0
    var distanceMeters: Int? = nil
    var locationWgs84: GeoPoint? = nil
    var address: String = ""
    var switchType: Int? = nil
}

struct ChargingNearbyResult: Hashable {
    var stations: [ChargingStation] = []
    var total: Int = 0
}

struct ChargingOutlet: Hashable, Identifiable {
    var outletNo: String
    var serialNo: Int
    var name: String
    var id: String { outletNo }
}

struct ChargingOutletStatus: Hashable, Identifiable {
    var outletNo: String
    var serialNo: Int
    var name: String
    var availability: ChargingAvailability = .unknown
    var hardwareOnline: Bool? = nil
    var outletSwitchOn: Bool? = nil
    var powerText: String = ""
    var billingFeeText: String = ""
    var usedMinutes: Int? = nil
    var usedFeeYuan: Double? = nil
    var chargingBeginTime: String = ""
    var recordId: Int64? = nil
    var isCurrentUserCharging: Bool = false
    var billingType: Int? = nil
    var stationBillingTypeId: Int64? = nil
    var safeOpenFlag: Int? = nil
    var closeWuyouSwitch: Int? = nil
    var safeOpenFeeYuan: Double? = nil

    var id: String { outletNo }
}

struct ChargingCaptcha: Hashable {
    var id: String
    var backgroundImageBase64: String
    var templateImageBase64: String
    var backgroundWidth: Int
    var backgroundHeight: Int
    var templateWidth: Int
    var templateHeight: Int
}

struct ChargingSliderPoint: Hashable {
    var x: Int
    var y: Int
    var type: String
    var timestampMillis: Int64
}

struct ChargingAccount: Hashable {
    var mobile: String = ""
    var balanceYuan: Double? = nil
    var couponBalanceYuan: Double? = nil
}

struct ChargingLoginResult: Hashable {
    var token: String
    var mobile: String
}

struct ChargingOpenResult: Hashable {
    var message: String
    var recordId: Int64?
}

struct ChargingSession: Codable, Hashable {
    var token: String = ""
    var mobile: String = ""
    var lastRecordId: String = ""
    var isLoggedIn: Bool { !token.trimmed.isEmpty }
}

struct ChargingError: LocalizedError {
    let message: String
    let authExpired: Bool
    let serverCode: String?

    init(_ message: String, authExpired: Bool = false, serverCode: String? = nil) {
        self.message = message
        self.authExpired = authExpired
        self.serverCode = serverCode
    }

    var errorDescription: String? { message }
}

// MARK: - 格式化与解析器

enum ChargingFormat {
    static func maskedMobile(_ raw: String) -> String {
        let s = raw.trimmed
        if s.count == 11 {
            return "\(s.prefix(3))****\(s.suffix(4))"
        }
        if s.count >= 4 {
            return "尾号 \(s.suffix(4))"
        }
        return "已登录"
    }

    static func distance(_ meters: Int?) -> String {
        guard let m = meters, m >= 0 else { return "" }
        if m < 1000 { return "\(m) m" }
        return String(format: "%.1f km", Double(m) / 1000.0)
    }

    static func yuan(_ v: Double?) -> String {
        guard let v = v, v.isFinite else { return "—" }
        return String(format: "¥%.2f", v)
    }
}

enum ChargingParser {
    static let authExpiredCode = "A0340"
    private static let neutralMessages: Set<String> = ["ok", "成功", "success", "操作成功", "请求成功"]
    private static let actionFailureWords: [String] = [
        "失败", "错误", "异常", "无效", "频繁", "超限", "过期", "拒绝", "不存在", "未找到", "failed", "error",
    ]
    private static let authPayloadKeys = [
        "token", "mobile", "userMobile", "funds", "id", "backgroundImage", "templateImage",
    ]

    static func flexibleBool(_ obj: [String: Any], _ key: String) -> Bool? {
        guard let v = obj[key], !(v is NSNull) else { return nil }
        if let b = v as? Bool { return b }
        if let n = v as? NSNumber {
            if CFGetTypeID(n) == CFBooleanGetTypeID() { return n.boolValue }
            if n.intValue == 1 { return true }
            if n.intValue == 0 { return false }
        }
        if let s = v as? String {
            switch s.trimmed.lowercased() {
            case "1", "true": return true
            case "0", "false": return false
            default: return nil
            }
        }
        return nil
    }

    static func intVal(_ obj: [String: Any], _ keys: [String]) -> Int? {
        guard let d = JSONUtil.double(obj, keys), d.isFinite else { return nil }
        return Int(d.rounded())
    }

    static func int64Val(_ obj: [String: Any], _ keys: [String]) -> Int64? {
        guard let d = JSONUtil.double(obj, keys), d.isFinite else { return nil }
        return Int64(d.rounded())
    }

    static func isExplicitActionFailureMessage(_ msg: String?) -> Bool {
        guard let m = msg?.trimmed.lowercased(), !m.isEmpty else { return false }
        return actionFailureWords.contains { m.contains($0) }
    }

    static func looksLikeSessionToken(_ s: String?) -> Bool {
        guard let t = s?.trimmed, t.count >= 8 else { return false }
        return t.unicodeScalars.allSatisfy { $0.value >= 33 && $0.value <= 126 }
    }

    static func parseEnvelope(_ raw: String, allowedCodes: Set<String>) throws -> ([String: Any], Any?) {
        guard let root = JSONUtil.parse(raw) as? [String: Any] else {
            throw ChargingError("闪开充电返回数据格式异常")
        }
        let code = JSONUtil.text(root, ["code"])
        let success = flexibleBool(root, "success")
        let msg = JSONUtil.text(root, ["msg", "message"])

        let rejected = (code != nil && !allowedCodes.contains(code!))
            || (success == false)
            || (code == nil && success != true)
        if rejected {
            let expired = (code == authExpiredCode)
            let errText = expired ? "闪开登录已过期，请重新登录" : (msg ?? "闪开充电服务返回异常")
            throw ChargingError(errText, authExpired: expired, serverCode: code)
        }
        return (root, root["data"])
    }

    static func unwrapAuthObject(_ any: Any?, depth: Int = 0) -> [String: Any]? {
        guard depth <= 3, let any = any, !(any is NSNull) else { return nil }
        let obj: [String: Any]
        if let d = any as? [String: Any] {
            obj = d
        } else if let s = any as? String, s.trimmed.hasPrefix("{"), let d = JSONUtil.parse(s) as? [String: Any] {
            obj = d
        } else {
            return nil
        }
        if obj["code"] != nil, obj["data"] != nil, let inner = unwrapAuthObject(obj["data"], depth: depth + 1) {
            return inner
        }
        return obj
    }

    private static func hasAuthPayloadFields(_ obj: [String: Any]) -> Bool {
        authPayloadKeys.contains { obj[$0] != nil && !(obj[$0] is NSNull) }
    }

    static func authData(_ raw: String) throws -> [String: Any] {
        let (root, data) = try parseEnvelope(raw, allowedCodes: ["1", "200"])
        if let inner = unwrapAuthObject(data) { return inner }
        if hasAuthPayloadFields(root) { return root }
        throw ChargingError("闪开认证响应缺少数据内容")
    }

    static func parseNearbyStations(_ raw: String) throws -> ChargingNearbyResult {
        let (_, dataAny) = try parseEnvelope(raw, allowedCodes: ["1"])
        guard let data = dataAny as? [String: Any] else { return ChargingNearbyResult() }
        let arr = data["elecStationData"] as? [[String: Any]] ?? []
        var seen = Set<Int64>()
        var out: [ChargingStation] = []
        for o in arr {
            guard let id = int64Val(o, ["stationId"]),
                  let name = JSONUtil.text(o, ["stationName"]), !name.isEmpty,
                  seen.insert(id).inserted else { continue }
            let free = max(0, intVal(o, ["freeNum"]) ?? 0)
            let dist = JSONUtil.double(o, ["distance"]).flatMap { $0.isFinite && $0 >= 0 ? Int($0.rounded()) : nil }
            var loc: GeoPoint? = nil
            if let lat = JSONUtil.double(o, ["latitude"]), let lng = JSONUtil.double(o, ["longitude"]) {
                let gcj = GeoPoint(latitude: lat, longitude: lng)
                if gcj.isValid { loc = ChinaCoordinates.gcj02ToWgs84(gcj) }
            }
            out.append(ChargingStation(
                id: id,
                name: name,
                code: JSONUtil.text(o, ["stationNo"]) ?? "",
                freeCount: free,
                distanceMeters: dist,
                locationWgs84: loc,
                address: JSONUtil.text(o, ["address"]) ?? "",
                switchType: intVal(o, ["switchType"])
            ))
        }
        let total = max(intVal(data, ["totalRows"]) ?? 0, out.count)
        return ChargingNearbyResult(stations: out, total: total)
    }

    static func parseOutlets(_ raw: String) throws -> [ChargingOutlet] {
        let (_, dataAny) = try parseEnvelope(raw, allowedCodes: ["1"])
        guard let arr = dataAny as? [[String: Any]] else { return [] }
        var seen = Set<String>()
        var out: [ChargingOutlet] = []
        for (idx, o) in arr.enumerated() {
            guard let no = JSONUtil.text(o, ["outletNo"]), !no.isEmpty,
                  seen.insert(no).inserted else { continue }
            let serial = intVal(o, ["outletSerialNo"]) ?? (idx + 1)
            let name = JSONUtil.text(o, ["vOutletName"]) ?? "插座 \(serial)"
            out.append(ChargingOutlet(outletNo: no, serialNo: serial, name: name))
        }
        return out
    }

    static func parseOutletStatus(_ raw: String, fallback: ChargingOutlet) throws -> ChargingOutletStatus {
        let (_, dataAny) = try parseEnvelope(raw, allowedCodes: ["1"])
        guard let data = dataAny as? [String: Any],
              let outletObj = data["outlet"] as? [String: Any] else {
            throw ChargingError("插座状态缺少 outlet 字段")
        }
        let recordIdRaw = int64Val(outletObj, ["iCurrentChargingRecordId"])
        let switchOn = intVal(outletObj, ["iState"]).map { $0 != 0 }
        let hwState = (data["station"] as? [String: Any]).flatMap { JSONUtil.text($0, ["iHardWareState"]) }
        let hwOnline: Bool?
        if hwState == "在线" { hwOnline = true }
        else if hwState == "离线" { hwOnline = false }
        else { hwOnline = nil }

        let avail: ChargingAvailability
        if recordIdRaw == nil || hwOnline != true {
            avail = .unknown
        } else if let rid = recordIdRaw, rid > 0 {
            avail = .occupied
        } else if recordIdRaw == 0 && switchOn == true {
            avail = .available
        } else {
            avail = .unknown
        }

        let powerFee = data["powerFee"] as? [String: Any]
        let usedMin = intVal(data, ["usedmin"]).flatMap { $0 >= 0 ? $0 : nil }
        let usedFee = JSONUtil.double(data, ["usedfee"]).flatMap { $0.isFinite && $0 >= 0 ? $0 : nil }

        let bills = data["billListDtoList"] as? [[String: Any]] ?? []
        let selectedBill = bills.first(where: { intVal($0, ["isDefaultBilling"]) == 1 }) ?? bills.first
        let billingType = selectedBill.flatMap { intVal($0, ["billingType"]) }
        let billingTypeId = selectedBill.flatMap { int64Val($0, ["stationBillingTypeId"]) }.flatMap { $0 > 0 ? $0 : nil }

        return ChargingOutletStatus(
            outletNo: JSONUtil.text(outletObj, ["vOutletNo"]) ?? fallback.outletNo,
            serialNo: fallback.serialNo,
            name: JSONUtil.text(outletObj, ["vOutletName"]) ?? fallback.name,
            availability: avail,
            hardwareOnline: hwOnline,
            outletSwitchOn: switchOn,
            powerText: powerFee.flatMap { JSONUtil.text($0, ["billingPower"]) } ?? "",
            billingFeeText: powerFee.flatMap { JSONUtil.text($0, ["billingFee"]) } ?? "",
            usedMinutes: usedMin,
            usedFeeYuan: usedFee,
            chargingBeginTime: JSONUtil.text(data, ["chargingBeginTime"]) ?? "",
            recordId: recordIdRaw.flatMap { $0 > 0 ? $0 : nil },
            isCurrentUserCharging: flexibleBool(data, "currentUser") == true,
            billingType: billingType,
            stationBillingTypeId: billingTypeId,
            safeOpenFlag: intVal(data, ["safeOpenFlag"]),
            closeWuyouSwitch: intVal(data, ["closeWuyouSwitch"]),
            safeOpenFeeYuan: JSONUtil.double(data, ["safeOpenFee"]).flatMap { $0.isFinite && $0 >= 0 ? $0 : nil }
        )
    }

    static func parseCaptcha(_ raw: String) throws -> ChargingCaptcha {
        let obj = try authData(raw)
        guard let id = JSONUtil.text(obj, ["id"]), !id.isEmpty,
              let bgRaw = JSONUtil.text(obj, ["backgroundImage"]), !bgRaw.isEmpty,
              let tplRaw = JSONUtil.text(obj, ["templateImage"]), !tplRaw.isEmpty,
              let bgW = intVal(obj, ["backgroundImageWidth", "bgImageWidth"]), bgW > 0,
              let bgH = intVal(obj, ["backgroundImageHeight", "bgImageHeight"]), bgH > 0,
              let tplW = intVal(obj, ["templateImageWidth", "templateWidth"]), tplW > 0, tplW < bgW,
              let tplH = intVal(obj, ["templateImageHeight", "templateHeight"]), tplH > 0 else {
            throw ChargingError("滑块验证码参数不完整")
        }
        let stripPrefix: (String) -> String = { s in
            if let r = s.range(of: "base64,") { return String(s[r.upperBound...]) }
            return s
        }
        return ChargingCaptcha(
            id: id,
            backgroundImageBase64: stripPrefix(bgRaw),
            templateImageBase64: stripPrefix(tplRaw),
            backgroundWidth: bgW,
            backgroundHeight: bgH,
            templateWidth: tplW,
            templateHeight: tplH
        )
    }

    static func buildSliderPayload(
        captcha: ChargingCaptcha,
        points: [ChargingSliderPoint],
        renderedBgWidth: Int,
        renderedBgHeight: Int,
        renderedTplWidth: Int,
        renderedTplHeight: Int
    ) throws -> Data {
        guard points.count >= 2,
              points.first?.type == "down",
              points.last?.type == "up" else {
            throw ChargingError("滑块轨迹不完整，请重新拖动")
        }
        let startTime = points.first!.timestampMillis
        let stopTime = max(startTime, points.last!.timestampMillis)
        let trackList: [[String: Any]] = points.map { pt in
            [
                "x": pt.x,
                "y": pt.y,
                "type": pt.type,
                "t": max(0, pt.timestampMillis - startTime),
            ]
        }
        let payload: [String: Any] = [
            "id": captcha.id,
            "data": [
                "bgImageWidth": renderedBgWidth > 0 ? renderedBgWidth : captcha.backgroundWidth,
                "bgImageHeight": renderedBgHeight > 0 ? renderedBgHeight : captcha.backgroundHeight,
                "startTime": startTime,
                "stopTime": stopTime,
                "templateImageWidth": renderedTplWidth > 0 ? renderedTplWidth : captcha.templateWidth,
                "templateImageHeight": renderedTplHeight > 0 ? renderedTplHeight : captcha.templateHeight,
                "trackList": trackList,
            ],
        ]
        return try JSONSerialization.data(withJSONObject: payload, options: [])
    }

    static func parseSliderVerifyToken(_ raw: String) throws -> String {
        let obj = try authData(raw)
        if let token = JSONUtil.text(obj, ["token"]), looksLikeSessionToken(token) {
            return token
        }
        throw ChargingError("滑块验证未通过，请重试")
    }

    static func parseSmsSendResult(_ raw: String) throws -> String {
        let (root, _) = try parseEnvelope(raw, allowedCodes: ["1", "200"])
        let msg = JSONUtil.text(root, ["msg", "message"])
        if isExplicitActionFailureMessage(msg) {
            throw ChargingError(msg ?? "短信发送失败")
        }
        if let m = msg, !neutralMessages.contains(m.lowercased()) {
            return m
        }
        return "验证码已发送，请留意短信"
    }

    static func parseLoginResult(_ raw: String, inputMobile: String) throws -> ChargingLoginResult {
        guard let root = JSONUtil.parse(raw) as? [String: Any] else {
            throw ChargingError("登录返回数据异常")
        }
        let success = flexibleBool(root, "success")
        let code = JSONUtil.text(root, ["code"])
        let message = JSONUtil.text(root, ["msg", "message"])

        let normalizedCode: String? = code.map { c in
            if c.unicodeScalars.allSatisfy({ $0.value >= 48 && $0.value <= 57 }) {
                let stripped = c.drop(while: { $0 == "0" })
                return stripped.isEmpty ? "0" : String(stripped)
            }
            return c
        }
        let recognizedSuccess = normalizedCode.map { ["0", "1", "200"].contains($0) } ?? false
        let explicitFailure = (success == false) || (code != nil && !recognizedSuccess)
        let successSignal = recognizedSuccess
            || (success == true && code == nil)
            || (code == nil && message != nil && ["注册成功", "登录成功", "操作成功"].contains(message!))

        let payload = unwrapAuthObject(root["data"]) ?? (hasAuthPayloadFields(root) ? root : nil)
        let tokenCandidate = payload.flatMap { JSONUtil.text($0, ["token"]) } ?? (root["data"] as? String)?.trimmed
        if !explicitFailure, successSignal, let tk = tokenCandidate, looksLikeSessionToken(tk) {
            let mob = payload.flatMap { JSONUtil.text($0, ["mobile", "userMobile"]) } ?? inputMobile
            return ChargingLoginResult(token: tk, mobile: mob)
        }

        let strict = try authData(raw)
        guard let tk = JSONUtil.text(strict, ["token"]), looksLikeSessionToken(tk) else {
            throw ChargingError(message ?? "短信登录失败，请检查验证码")
        }
        let mob = JSONUtil.text(strict, ["mobile", "userMobile"]) ?? inputMobile
        return ChargingLoginResult(token: tk, mobile: mob)
    }

    static func parseAccount(_ raw: String, fallbackMobile: String) throws -> ChargingAccount {
        let obj = try authData(raw)
        return ChargingAccount(
            mobile: JSONUtil.text(obj, ["userMobile", "mobile"]) ?? fallbackMobile,
            balanceYuan: JSONUtil.double(obj, ["funds"]).flatMap { $0.isFinite && $0 >= 0 ? $0 : nil },
            couponBalanceYuan: JSONUtil.double(obj, ["couponFunds"]).flatMap { $0.isFinite && $0 >= 0 ? $0 : nil }
        )
    }

    static func parseOpenResult(_ raw: String) throws -> ChargingOpenResult {
        let (root, dataAny) = try parseEnvelope(raw, allowedCodes: ["1", "200"])
        let data = dataAny as? [String: Any]
        if let d = data, flexibleBool(d, "state") == false {
            let err = JSONUtil.text(d, ["message", "msg"]) ?? "开启充电未成功，请检查插头连接"
            throw ChargingError(err)
        }
        let rootMsg = JSONUtil.text(root, ["msg", "message"])
        let msg = data.flatMap { JSONUtil.text($0, ["message", "msg"]) }
            ?? (rootMsg != "成功" ? rootMsg : nil)
            ?? "已发送启动指令"
        let rid = data.flatMap { int64Val($0, ["recordId"]) }.flatMap { $0 > 0 ? $0 : nil }
        return ChargingOpenResult(message: msg, recordId: rid)
    }

    static func parseStopResult(_ raw: String) throws -> String {
        let (root, dataAny) = try parseEnvelope(raw, allowedCodes: ["1", "200"])
        let code = JSONUtil.text(root, ["code"])
        var text: String? = nil
        if let d = dataAny as? [String: Any] {
            if flexibleBool(d, "state") == false || flexibleBool(d, "success") == false {
                let err = JSONUtil.text(d, ["message", "msg"]) ?? "结束充电未成功，请刷新插座状态"
                throw ChargingError(err, serverCode: code)
            }
            text = JSONUtil.text(d, ["message", "msg"])
        } else if let s = dataAny as? String {
            let t = s.trimmed
            if !t.isEmpty && t.lowercased() != "null" { text = t }
        }
        if text == nil {
            let rootMsg = JSONUtil.text(root, ["msg", "message"])
            if rootMsg != "成功" { text = rootMsg }
        }
        if isExplicitActionFailureMessage(text) {
            throw ChargingError(text ?? "结束充电失败", serverCode: code)
        }
        return text ?? "已发送结束指令"
    }
}
