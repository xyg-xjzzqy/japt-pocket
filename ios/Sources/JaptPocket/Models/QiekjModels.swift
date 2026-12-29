import Foundation

// MARK: - 胖乖生活（企鹅科技 userapi.qiekj.com）模型，对齐 Android 端 data/qiekj

enum QiekjCategory: String, Codable, CaseIterable {
    case water = "04"
    case shower = "08"
    case wash = "00"
    case shoe = "01"
    case dryer = "02"
    case hair = "03"
    case charge = "05"
    case other = ""

    var labelZh: String {
        switch self {
        case .water: return "饮水机"
        case .shower: return "淋浴"
        case .wash: return "洗衣机"
        case .shoe: return "洗鞋机"
        case .dryer: return "烘干机"
        case .hair: return "吹风机"
        case .charge: return "充电桩"
        case .other: return "校园设备"
        }
    }

    /// 预付类设备（下单支付后启动）；其余为后付类（先用后付）。
    var isPrepay: Bool {
        switch self {
        case .wash, .shoe, .dryer, .hair, .charge: return true
        default: return false
        }
    }

    static func fromCode(_ raw: String?) -> QiekjCategory {
        let norm = (raw ?? "").trimmed
        let padded = norm.count >= 2 ? norm : String(repeating: "0", count: 2 - norm.count) + norm
        return QiekjCategory.allCases.first(where: { !$0.rawValue.isEmpty && $0.rawValue == padded }) ?? .other
    }
}

struct QiekjAccountInfo: Codable, Equatable {
    var userName: String = ""
    var phone: String = ""
    var campusName: String = ""
    var balanceYuan: String = "0.00"
    var tokenCoin: String = "0.00"
    var integral: String = "0"
    var signedInToday: Bool = false
}

struct QiekjDevice: Codable, Hashable, Identifiable {
    var goodsId: String
    var goodsName: String
    var categoryCode: String = ""
    var sn: String = ""
    var imei: String = ""
    var orgId: String = ""
    var shopId: String = ""
    var locationLabel: String = ""
    var workStatus: Int = 0
    var favorite: Bool = false
    var isBluetooth: Bool = false
    var soldState: Int? = nil

    var id: String { goodsId }
    var category: QiekjCategory { QiekjCategory.fromCode(categoryCode) }

    var workStatusLabel: String {
        switch workStatus {
        case 2: return "工作中"
        case 1: return "空闲"
        case 0: return "离线/未知"
        default: return "状态 \(workStatus)"
        }
    }
}

struct QiekjSkuOption: Codable, Hashable, Identifiable {
    var skuId: String
    var name: String
    var priceYuan: String = "0.00"
    var durationLabel: String = ""
    var billingUnit: String = ""
    var available: Bool = true
    var id: String { skuId }
}

struct QiekjOrderItem: Codable, Hashable, Identifiable {
    var id: String
    var orderNo: String
    var machineName: String
    var functionName: String = ""
    var payPrice: String = "0.00"
    var createTime: String = ""
    var shopName: String = ""
    var orderStatus: Int = 0

    var statusLabel: String {
        switch orderStatus {
        case 0: return "待支付"
        case 1, 2: return "已支付"
        case 3: return "已取消"
        case 4, 8: return "已关闭"
        case 5: return "退款中"
        case 6: return "已退款"
        case 7, 9: return "支付失败"
        default: return "状态 \(orderStatus)"
        }
    }
}

struct QiekjSnapshot: Codable {
    var account: QiekjAccountInfo = QiekjAccountInfo()
    var devices: [QiekjDevice] = []
    var orders: [QiekjOrderItem] = []
    var ownerFingerprint: String = ""
}

/// 扫码输入解析结果（对应 QiekjSigner.ParsedScan）。
struct QiekjParsedScan: Equatable {
    var nqt: String = ""
    var sn: String = ""
    var imei: String = ""
    var loginToken: String? = nil
    var hasExplicitParams: Bool = false
    var fromUrlTail: Bool = false

    var isValidDevice: Bool { !nqt.isEmpty || !sn.isEmpty || !imei.isEmpty }
}

enum QiekjError: Error, LocalizedError {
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

/// 设备详情/档位检查结果。
enum QiekjInspectResult {
    case ready(device: QiekjDevice, skus: [QiekjSkuOption])
    case unpaid(device: QiekjDevice, orderNo: String, orderId: String?, message: String)
}
