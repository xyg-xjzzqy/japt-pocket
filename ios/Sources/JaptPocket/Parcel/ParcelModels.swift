import Foundation

// MARK: - 取快递统一领域模型与策略（纯 Foundation，对齐 Android domain/parcel/*）

enum ParcelPlatform: String, Codable, CaseIterable, Hashable, Identifiable {
    case pdd = "PDD"
    case taobao = "TAOBAO"
    case jd = "JD"
    case sf = "SF"

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .pdd: return "拼多多"
        case .taobao: return "淘宝"
        case .jd: return "京东"
        case .sf: return "顺丰"
        }
    }

    var brandHex: UInt32 {
        switch self {
        case .pdd: return 0xE02E24
        case .taobao: return 0xFF6200
        case .jd: return 0xC81623
        case .sf: return 0x30343B
        }
    }

    var supportsExpressList: Bool { self != .jd }
    var supportsDetail: Bool { self == .pdd || self == .taobao }
    var detailIsBestEffort: Bool { self == .sf }
    var supportsIdentityCode: Bool { true }
    var supportsPickupCode: Bool { self != .jd }
}

enum ParcelStatus: String, Codable, Hashable {
    case waitPickup = "WAIT_PICKUP"
    case inTransit = "IN_TRANSIT"
    case picked = "PICKED"
    case timeout = "TIMEOUT"
    case unknown = "UNKNOWN"

    var label: String {
        switch self {
        case .waitPickup: return "待取件"
        case .inTransit: return "运输中"
        case .picked: return "已签收"
        case .timeout: return "已超时"
        case .unknown: return "状态未知"
        }
    }

    /// 合并优先级：PICKED > WAIT_PICKUP > IN_TRANSIT > TIMEOUT > UNKNOWN
    var mergePriority: Int {
        switch self {
        case .picked: return 5
        case .waitPickup: return 4
        case .inTransit: return 3
        case .timeout: return 2
        case .unknown: return 1
        }
    }

    /// UI 排序顺序：待取件 → 运输中 → 未知 → 已签收 → 超时
    var sortRank: Int {
        switch self {
        case .waitPickup: return 0
        case .inTransit: return 1
        case .unknown: return 2
        case .picked: return 3
        case .timeout: return 4
        }
    }
}

enum ParcelFilter: String, CaseIterable, Identifiable {
    case waitPickup = "待取件"
    case inTransit = "运输中"
    case picked = "已签收"
    case all = "全部"

    var id: String { rawValue }

    func matches(_ status: ParcelStatus) -> Bool {
        switch self {
        case .waitPickup: return status == .waitPickup
        case .inTransit: return status == .inTransit || status == .unknown
        case .picked: return status == .picked || status == .timeout
        case .all: return true
        }
    }
}

struct ParcelItem: Codable, Hashable, Identifiable {
    var id: String
    var platform: ParcelPlatform
    var trackingNo: String? = nil
    var status: ParcelStatus = .unknown
    var station: String = ""
    var stationAddress: String = ""
    var pickupCode: String? = nil
    var summary: String = ""
    var imageUrl: String = ""
    var arrivedAtMs: Int64? = nil
    var raw: String = ""

    var dedupeKey: String? {
        let primary = (trackingNo?.trimmed).flatMap { $0.isEmpty ? nil : $0 } ?? id.trimmed
        guard !primary.isEmpty else { return nil }
        return "\(platform.rawValue):\(primary)"
    }

    var trackingTail: String {
        let t = (trackingNo ?? id).trimmed
        if t.count <= 4 { return t }
        return String(t.suffix(4))
    }
}

struct ParcelTrackPoint: Hashable, Identifiable {
    var id: String { "\(opTime)|\(opName)|\(description)" }
    var opName: String
    var opTime: String
    var description: String
}

struct ParcelDetail: Hashable {
    var statusText: String = ""
    var receiver: String = ""
    var signTimeDesc: String = ""
    var tracks: [ParcelTrackPoint] = []
}

struct ParcelIdentityCode: Hashable {
    var platform: ParcelPlatform
    var content: String
    var expireAtMs: Int64?
    var isOfflinePseudoDynamic: Bool = false
}

struct ParcelCredential: Codable, Hashable {
    var platform: ParcelPlatform
    var token: String
    var capturedAtMs: Int64
    var extra: [String: String] = [:]

    var isUsable: Bool { !token.trimmed.isEmpty }
}

struct ParcelListBatch {
    var items: [ParcelItem] = []
    var truncated: Bool = false
}

enum ParcelErrorKind: Equatable {
    case needRelogin
    case rateLimited
    case needActivate
    case unsupported
    case other
}

struct ParcelError: LocalizedError {
    let kind: ParcelErrorKind
    let message: String

    init(_ kind: ParcelErrorKind, _ message: String) {
        self.kind = kind
        self.message = message
    }

    var errorDescription: String? { message }
}

// MARK: - 策略：取件码校验 / 合并去重 / 错误分类 / 同账号判定

enum ParcelPickupPolicy {
    static func usableCode(_ raw: String?) -> String? {
        guard let s = raw?.trimmed, !s.isEmpty else { return nil }
        if s.contains("***") { return nil }
        guard s.unicodeScalars.allSatisfy({ $0.value >= 0x20 && $0.value <= 0x7E }) else { return nil }
        return s
    }

    static func unavailableNotice(_ raw: String?) -> String? {
        guard let s = raw?.trimmed, !s.isEmpty else { return nil }
        if s.unicodeScalars.contains(where: { $0.value > 0x7E }) {
            return "平台提示：\(String(s.prefix(80)))"
        }
        return nil
    }
}

enum ParcelMergePolicy {
    static func merge(_ first: ParcelItem, _ second: ParcelItem) -> ParcelItem {
        var out = first
        if second.status.mergePriority > out.status.mergePriority {
            out.status = second.status
        }
        if (out.trackingNo?.trimmed ?? "").isEmpty, let t = second.trackingNo?.trimmed, !t.isEmpty { out.trackingNo = t }
        if out.station.trimmed.isEmpty, !second.station.trimmed.isEmpty { out.station = second.station }
        if out.stationAddress.trimmed.isEmpty, !second.stationAddress.trimmed.isEmpty { out.stationAddress = second.stationAddress }
        if ParcelPickupPolicy.usableCode(out.pickupCode) == nil, let pc = ParcelPickupPolicy.usableCode(second.pickupCode) {
            out.pickupCode = pc
        }
        if out.summary.trimmed.isEmpty, !second.summary.trimmed.isEmpty { out.summary = second.summary }
        if out.imageUrl.trimmed.isEmpty, !second.imageUrl.trimmed.isEmpty { out.imageUrl = second.imageUrl }
        if out.arrivedAtMs == nil, let ts = second.arrivedAtMs { out.arrivedAtMs = ts }
        if out.raw.trimmed.isEmpty, !second.raw.trimmed.isEmpty { out.raw = second.raw }
        return out
    }

    static func dedupeAndSort(_ items: [ParcelItem]) -> [ParcelItem] {
        var map: [String: ParcelItem] = [:]
        var order: [String] = []
        for item in items {
            guard let key = item.dedupeKey else { continue }
            if let existing = map[key] {
                map[key] = merge(existing, item)
            } else {
                map[key] = item
                order.append(key)
            }
        }
        var result = order.compactMap { map[$0] }
        result.sort { a, b in
            if a.status.sortRank != b.status.sortRank { return a.status.sortRank < b.status.sortRank }
            let ta = a.arrivedAtMs ?? Int64.min
            let tb = b.arrivedAtMs ?? Int64.min
            if ta != tb { return ta > tb }
            return a.station.localizedCompare(b.station) == .orderedAscending
        }
        return result
    }
}

enum ParcelErrorPolicy {
    private static let reloginTokens = [
        "100111", "用户信息失效", "请退出重新进入", "身份失效", "登录信息失效",
        "未登录", "请登录", "请先登录", "重新登录", "登录失效", "登录已失效",
        "登录已过期", "登录过期", "会话失效", "会话已失效",
        "notlogin", "needlogin", "nologin", "session_expired", "session expired",
        "sessionexpired", "token_empty", "token_expired", "token_exoired", "40001",
    ]
    private static let rateLimitTokens = [
        "54001", "频繁", "频率", "太快", "限频", "冷却",
        "rate limit", "ratelimit", "too many requests", "too frequent", "limit",
    ]
    private static let activateTokens = [
        "未激活", "去激活", "需激活", "需要激活", "激活物流", "物流未激活",
        "未开通", "未建立档案", "waybill-5026", "手淘用户不存在",
        "needactivate", "need_activate", "not activated",
    ]

    static func classify(_ error: Error) -> ParcelErrorKind {
        if let pe = error as? ParcelError { return pe.kind }
        return classifyMessage(error.localizedDescription)
    }

    static func classifyMessage(_ msg: String) -> ParcelErrorKind {
        let low = msg.trimmed.lowercased()
        if reloginTokens.contains(where: { low.contains($0) }) { return .needRelogin }
        if rateLimitTokens.contains(where: { low.contains($0) }) { return .rateLimited }
        if activateTokens.contains(where: { low.contains($0) }) { return .needActivate }
        return .other
    }
}

enum ParcelAccountPolicy {
    static func accountFingerprint(_ cred: ParcelCredential) -> String {
        switch cred.platform {
        case .pdd:
            if let id = cred.extra["pdd_user_id"] ?? cred.extra["pdd_uin"], !id.trimmed.isEmpty { return "pdd:\(id.trimmed)" }
        case .taobao:
            if let id = cred.extra["unb"] ?? cred.extra["mobile"], !id.trimmed.isEmpty { return "tb:\(id.trimmed)" }
        case .jd:
            if let id = cred.extra["pin"], !id.trimmed.isEmpty { return "jd:\(id.trimmed)" }
            if let fromCookie = extractCookieValue(cred.token, names: ["pin", "pt_pin"]) { return "jd:\(fromCookie)" }
        case .sf:
            if let id = cred.extra["userId"] ?? cred.extra["mobile"], !id.trimmed.isEmpty { return "sf:\(id.trimmed)" }
        }
        return "token:\(cred.token)"
    }

    static func sameAccount(_ a: ParcelCredential, _ b: ParcelCredential) -> Bool {
        a.platform == b.platform && accountFingerprint(a) == accountFingerprint(b)
    }

    static func extractCookieValue(_ cookieHeader: String, names: [String]) -> String? {
        for part in cookieHeader.split(separator: ";") {
            let trimmed = part.trimmingCharacters(in: .whitespaces)
            guard let eq = trimmed.firstIndex(of: "=") else { continue }
            let k = String(trimmed[..<eq]).trimmed
            let v = String(trimmed[trimmed.index(after: eq)...]).trimmed
            if names.contains(k), !v.isEmpty { return v }
        }
        return nil
    }
}

enum ParcelDateUtil {
    private static let formatter: DateFormatter = {
        let f = DateFormatter()
        f.calendar = Calendar(identifier: .gregorian)
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = CampusTime.zone
        f.dateFormat = "yyyy-MM-dd HH:mm:ss"
        return f
    }()

    static func parseStrictDateTimeMs(_ raw: String?) -> Int64? {
        guard let s = raw?.trimmed, !s.isEmpty else { return nil }
        guard let d = formatter.date(from: s) else { return nil }
        return Int64(d.timeIntervalSince1970 * 1000)
    }

    static func normalizePddExpiryMs(_ raw: Int64?, nowMs: Int64) -> Int64? {
        guard let r = raw, r > 0 else { return nil }
        if r >= 100_000_000_000 { return r }
        if r >= 1_000_000_000 { return r * 1000 }
        if r >= 100_000 { return nowMs + r }
        return nowMs + r * 1000
    }

    static func relativeTimeText(epochMs: Int64) -> String {
        let d = Date(timeIntervalSince1970: Double(epochMs) / 1000.0)
        let c = CampusTime.components(d)
        return String(format: "%02d-%02d %02d:%02d", c.month ?? 0, c.day ?? 0, c.hour ?? 0, c.minute ?? 0)
    }
}

// MARK: - 拼多多问答数据结构（支持多题 3002 续题逻辑）

struct PddQuizQuestion: Hashable {
    var questionId: Int
    var desc: String
    var style: String
    var options: [(key: String, value: String)]
    var correctAnswerCnt: Int
    var questionOrder: Int

    var isImageGrid: Bool {
        !options.isEmpty && options.allSatisfy { $0.value.lowercased().hasPrefix("http") }
    }

    static func == (lhs: PddQuizQuestion, rhs: PddQuizQuestion) -> Bool {
        lhs.questionId == rhs.questionId && lhs.questionOrder == rhs.questionOrder && lhs.desc == rhs.desc
    }
    func hash(into hasher: inout Hasher) {
        hasher.combine(questionId); hasher.combine(questionOrder); hasher.combine(desc)
    }
}

struct PddQuizVerifyResult {
    var code: Int
    var message: String
    var nextQuestion: PddQuizQuestion?
}

struct TbAccountOption: Hashable, Identifiable {
    var uniqId: String
    var taobaoNick: String
    var imageUrl: String = ""
    var isMostFrequently: Bool = false
    var lastActiveTime: String = ""
    var id: String { uniqId }
}

// MARK: - 顺丰校园待取件稳定身份键

enum SfCampusIdentityResolver {
    private static let waybillKeys = [
        "waybillNo", "waybillCode", "waybill_no", "waybill_code",
        "billCode", "mailNo", "mail_no", "trackingNo", "tracking_no",
    ]
    private static let recordKeys = [
        "waybillId", "waybill_id", "recordId", "record_id",
        "metaKey", "meta_key", "uuid", "id", "key", "rowKey", "row_key",
    ]

    static func resolve(_ obj: [String: Any], sha256Hex: (String) -> String) -> (id: String, trackingNo: String?) {
        if let wb = JSONUtil.text(obj, waybillKeys), !wb.isEmpty {
            return (wb, wb)
        }
        if let rid = JSONUtil.text(obj, recordKeys), !rid.isEmpty {
            return (rid, nil)
        }
        let store = JSONUtil.text(obj, ["storeName"]) ?? ""
        let code = JSONUtil.text(obj, ["pickUpCode"]) ?? ""
        let wType = JSONUtil.text(obj, ["waitingPickType"]) ?? ""
        let legacyRaw = "\(store)|\(code)|\(wType)"
        let legacy = (store.isEmpty && code.isEmpty && wType.isEmpty) ? "campus" : legacyRaw

        let nonBlankKeys = obj.keys.filter { k in
            guard let v = obj[k], !(v is NSNull) else { return false }
            if let s = v as? String { return !s.trimmed.isEmpty }
            return true
        }
        let legacyKeySet: Set<String> = ["storeName", "pickUpCode", "waitingPickType"]
        if Set(nonBlankKeys).isSubset(of: legacyKeySet) {
            return (legacy, nil)
        }
        let canonical = nonBlankKeys.sorted().map { "\($0)=\(JSONUtil.displayValue(obj[$0]))" }.joined(separator: "&")
        return ("\(legacy)#\(sha256Hex(canonical))", nil)
    }
}
