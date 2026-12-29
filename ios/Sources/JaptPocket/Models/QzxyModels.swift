import Foundation
#if canImport(CryptoKit)
import CryptoKit
#endif

// MARK: - 趣智校园（v3-api.china-qzxy.cn）模型，对齐 Android 端 data/qzxy

struct QzxySession: Codable, Equatable {
    var loginCode: String = ""
    var userId: String = ""
    var accountId: String = ""
    var projectId: String = ""
    var telephone: String = ""
    var displayName: String = ""
    var schoolName: String = ""
    var projectAccounts: [String: String] = [:]

    var isLoggedIn: Bool { !loginCode.isEmpty && !userId.isEmpty }
    var ownerKey: String { "\(userId)\u{0}\(telephone)" }
    var maskedPhone: String {
        guard telephone.count == 11 else { return telephone }
        return String(telephone.prefix(3)) + "****" + String(telephone.suffix(4))
    }

    /// 与 Android QzxySession.authFields 一致。
    func authFields(targetProjectId: String? = nil) -> [(String, String)] {
        let pid: String
        if let target = targetProjectId, !target.isEmpty, target != "0" { pid = target } else { pid = projectId }
        let aid = (pid != projectId) ? (projectAccounts[pid] ?? accountId) : accountId
        return [
            ("loginCode", loginCode), ("userId", userId), ("accountId", aid), ("projectId", pid),
            ("telephone", telephone), ("telPhone", telephone),
            ("phoneSystem", "android"), ("version", "6.5.28"),
        ]
    }
}

struct QzxyDevice: Codable, Hashable, Identifiable {
    var deviceId: String = ""
    var deviceName: String = ""
    var snCode: String = ""
    var macPlain: String = ""
    var projectId: String = ""
    var bigTypeId: Int = 0
    var smallTypeId: Int = 0
    var withholdMoney: Double = 0.0
    var onlineStatusId: Int = 1
    var isBle: Bool = false
    var connectMac: String = ""

    var id: String { macPlain.isEmpty ? snCode : macPlain }
    var isOnline: Bool { onlineStatusId == 1 }
    var isHairDryer: Bool { bigTypeId == 7 || deviceName.contains("吹风") }
    var isDrinkingWater: Bool { deviceName.contains("饮水") || deviceName.contains("直饮") }
    var kindLabel: String {
        if isHairDryer { return "吹风机" }
        if isDrinkingWater { return "饮水机" }
        return "热水表"
    }
}

struct QzxyDryerMode: Codable, Hashable, Identifiable {
    var modeId: Int
    var modeName: String = ""
    var priceYuan: Double = 0.0
    var durationMinutes: String = ""
    var id: Int { modeId }
}

struct QzxyBillItem: Codable, Hashable, Identifiable {
    var orderId: String = ""
    var consumeDate: String = ""
    var consumeMoneyYuan: String = "0.00"
    var description: String = "趣智校园消费"
    var id: String { "\(orderId)_\(consumeDate)_\(description)" }
}

struct QzxyUseCode: Codable, Hashable {
    var useCode: String = ""
    var enabled: Bool = false
    var startTime: String = ""
    var canResetToday: Bool = false
    var resetReason: String = ""
}

struct QzxyWalletSnapshot: Codable {
    var walletYuan: Double? = nil
    var campusCardYuan: Double? = nil
    var campusSigned: Bool = false
    var useCode: QzxyUseCode? = nil
    var bills: [QzxyBillItem] = []
    var updatedAt: Double = 0
}

struct QzxyActiveOrder: Codable, Hashable {
    var device: QzxyDevice
    var orderNo: String
    var startedAtMillis: Int64
    var viaBle: Bool = false
    var ownerKey: String = ""

    init(device: QzxyDevice, orderNo: String, startedAtMillis: Int64, viaBle: Bool = false, ownerKey: String = "") {
        self.device = device
        self.orderNo = orderNo
        self.startedAtMillis = startedAtMillis
        self.viaBle = viaBle
        self.ownerKey = ownerKey
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        device = try c.decode(QzxyDevice.self, forKey: .device)
        orderNo = try c.decode(String.self, forKey: .orderNo)
        startedAtMillis = try c.decode(Int64.self, forKey: .startedAtMillis)
        viaBle = try c.decodeIfPresent(Bool.self, forKey: .viaBle) ?? false
        ownerKey = try c.decodeIfPresent(String.self, forKey: .ownerKey) ?? ""
    }
}

/// 蓝牙水表开启后的本机活跃订单（iOS 端蓝牙字段 + CoreBluetooth 外设标识）。
struct QzxyBleActiveOrder: Codable, Hashable {
    var device: QzxyDevice
    var orderNo: String
    var consumeDate: String = ""
    var protocolType: String = ""
    var randomNumber: String = ""
    var startedAtMillis: Int64
    /// NONE / START_UNCONFIRMED / STOP_UNCONFIRMED / START_AND_STOP_UNCONFIRMED
    var pending: String = "NONE"
    var peripheralId: String = ""
    var peripheralName: String = ""
    var ownerKey: String = ""

    var isPending: Bool { pending != "NONE" }
    /// 开阀是否从未获得明确确认：若后续水表确认空闲(state=0)，必须上报 bleFail 作废预扣款。
    var needsStartVoidIfIdle: Bool {
        pending == "START_UNCONFIRMED" || pending == "START_AND_STOP_UNCONFIRMED"
    }

    init(
        device: QzxyDevice,
        orderNo: String,
        consumeDate: String = "",
        protocolType: String = "",
        randomNumber: String = "",
        startedAtMillis: Int64,
        pending: String = "NONE",
        peripheralId: String = "",
        peripheralName: String = "",
        ownerKey: String = ""
    ) {
        self.device = device
        self.orderNo = orderNo
        self.consumeDate = consumeDate
        self.protocolType = protocolType
        self.randomNumber = randomNumber
        self.startedAtMillis = startedAtMillis
        self.pending = pending
        self.peripheralId = peripheralId
        self.peripheralName = peripheralName
        self.ownerKey = ownerKey
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        device = try c.decode(QzxyDevice.self, forKey: .device)
        orderNo = try c.decode(String.self, forKey: .orderNo)
        consumeDate = try c.decodeIfPresent(String.self, forKey: .consumeDate) ?? ""
        protocolType = try c.decodeIfPresent(String.self, forKey: .protocolType) ?? ""
        randomNumber = try c.decodeIfPresent(String.self, forKey: .randomNumber) ?? ""
        startedAtMillis = try c.decode(Int64.self, forKey: .startedAtMillis)
        pending = try c.decodeIfPresent(String.self, forKey: .pending) ?? "NONE"
        peripheralId = try c.decodeIfPresent(String.self, forKey: .peripheralId) ?? ""
        peripheralName = try c.decodeIfPresent(String.self, forKey: .peripheralName) ?? ""
        ownerKey = try c.decodeIfPresent(String.self, forKey: .ownerKey) ?? ""
    }
}

/// 发现水表正在出水（state=1）但本机无活跃订单时，弹窗征询用户是否强制关阀结算。
struct QzxyOccupiedBlePrompt: Identifiable, Equatable {
    let id = UUID()
    let device: QzxyDevice
    let peripheralId: UUID
    let peripheralName: String
}

enum QzxyError: Error, LocalizedError {
    case authExpired(String)
    case business(String)
    case network(String)
    case parse(String)

    var message: String {
        switch self {
        case .authExpired(let m), .business(let m), .network(let m), .parse(let m): return m
        }
    }
    var errorDescription: String? { message }
    var isAuthExpired: Bool {
        if case .authExpired = self { return true }
        return false
    }
}

// MARK: - 纯工具

enum QzxyCrypto {
#if canImport(CryptoKit)
    static func md5Hex(_ input: String) -> String {
        Insecure.MD5.hash(data: Data(input.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    /// 趣智登录密码格式：MD5 后取后 10 位大写。
    static func encryptPassword(_ rawPassword: String) -> String {
        String(md5Hex(rawPassword).suffix(10)).uppercased()
    }

    /// 发送短信验证码的动态签名参数 secret = MD5(手机号前3位 + 后4位 + "klcx")。
    static func smsSecret(_ telephone: String) -> String? {
        let clean = telephone.trimmed
        guard clean.count == 11 else { return nil }
        return md5Hex(String(clean.prefix(3)) + String(clean.suffix(4)) + "klcx")
    }
#endif

    static func isValidPhone(_ raw: String) -> Bool {
        let t = raw.trimmed
        return t.count == 11 && t.allSatisfy { $0.isNumber } && t.hasPrefix("1")
    }

    static func normalizeMacPlain(_ raw: String) -> String? {
        let plain = raw.replacingOccurrences(of: ":", with: "").replacingOccurrences(of: "-", with: "").trimmed.uppercased()
        guard plain.count == 12, plain.allSatisfy({ $0.isHexDigit }) else { return nil }
        return plain
    }

    static func normalizeMacColon(_ raw: String) -> String? {
        guard let plain = normalizeMacPlain(raw) else { return nil }
        var parts: [String] = []
        var idx = plain.startIndex
        while idx < plain.endIndex {
            let next = plain.index(idx, offsetBy: 2)
            parts.append(String(plain[idx..<next]))
            idx = next
        }
        return parts.joined(separator: ":")
    }

    /// 广播地址 → 公开台账 MAC（清除首字节最高两位 0xC0）；已经是公开地址时返回 nil。
    static func publicAddressOf(_ mac: String) -> String? {
        guard let canon = normalizeMacPlain(mac), let first = UInt8(canon.prefix(2), radix: 16) else { return nil }
        if (first & 0xC0) == 0 { return nil }
        return String(format: "%02X", first & 0x3F) + String(canon.dropFirst(2))
    }

    /// /device/info/mac 查询候选顺序：原样冒号 MAC → 公开台账 MAC（小写无冒号）→ 公开台账 MAC（冒号写法）。
    static func macLookupVariants(_ rawMac: String) -> [String] {
        guard let canon = normalizeMacPlain(rawMac) else { return [rawMac] }
        var out: [String] = []
        if let colon = normalizeMacColon(canon) { out.append(colon) }
        if let pub = publicAddressOf(canon) {
            let lower = pub.lowercased()
            if !out.contains(lower) { out.append(lower) }
            if let colonPub = normalizeMacColon(pub), !out.contains(colonPub) { out.append(colonPub) }
        }
        return out
    }
}
