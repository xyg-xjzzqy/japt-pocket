import Foundation

// MARK: - 胖乖生活：后付用水/淋浴 与 预付费设备 的订单/支付/停水状态模型（对齐 QiekjOperationLogic.kt / QiekjRepository.kt）

enum QiekjPaymentStatus { case confirmed, rejected, uncertain }

struct QiekjPaymentResult {
    var status: QiekjPaymentStatus
    var message: String = ""
}

enum QiekjOrderState { case pendingPayment, paid, terminalFailure, unknown }

enum QiekjStopStatus {
    case settled          // 已停止、账单已生成且确认已支付
    case unpaid           // 已停止、账单已生成，自动扣款被明确拒绝（如余额不足）
    case paymentUncertain // 已停止且账单确认，扣款结果不确定
    case stopUncertain    // 停止指令/停止状态尚未确认
    case billPending      // 已停止但账单未生成/未确认
    case orderClosed      // 账单关闭/取消/退款/失败终态

    /// 只有停止、账单和扣款都有明确结论时才允许清除活跃会话。
    var canClearActive: Bool { self == .settled || self == .unpaid || self == .orderClosed }
    var requiresStopHold: Bool { self == .stopUncertain || self == .billPending || self == .paymentUncertain }
}

struct QiekjWaterStopResult {
    var orderNo: String
    var orderId: String? = nil
    var autoPaid: Bool = false
    var payPriceYuan: String? = nil
    var status: QiekjStopStatus
    var message: String = ""
    var activeCleared: Bool { status.canClearActive }
}

struct QiekjPrepayOutcome: Codable {
    var orderNo: String
    var paidAndStarted: Bool
    /// confirmed / rejected / uncertain
    var paymentStatusRaw: String
    var message: String = ""
    var deviceName: String = ""
    var createdAt: Double = 0
    var ownerFingerprint: String = ""
    var accountPhone: String = ""

    init(
        orderNo: String,
        paidAndStarted: Bool,
        paymentStatusRaw: String,
        message: String = "",
        deviceName: String = "",
        createdAt: Double = 0,
        ownerFingerprint: String = "",
        accountPhone: String = ""
    ) {
        self.orderNo = orderNo
        self.paidAndStarted = paidAndStarted
        self.paymentStatusRaw = paymentStatusRaw
        self.message = message
        self.deviceName = deviceName
        self.createdAt = createdAt
        self.ownerFingerprint = ownerFingerprint
        self.accountPhone = accountPhone
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        orderNo = try c.decode(String.self, forKey: .orderNo)
        paidAndStarted = try c.decode(Bool.self, forKey: .paidAndStarted)
        paymentStatusRaw = try c.decode(String.self, forKey: .paymentStatusRaw)
        message = try c.decodeIfPresent(String.self, forKey: .message) ?? ""
        deviceName = try c.decodeIfPresent(String.self, forKey: .deviceName) ?? ""
        createdAt = try c.decodeIfPresent(Double.self, forKey: .createdAt) ?? 0
        ownerFingerprint = try c.decodeIfPresent(String.self, forKey: .ownerFingerprint) ?? ""
        accountPhone = try c.decodeIfPresent(String.self, forKey: .accountPhone) ?? ""
    }

    var paymentStatus: QiekjPaymentStatus {
        switch paymentStatusRaw {
        case "confirmed": return .confirmed
        case "rejected": return .rejected
        default: return .uncertain
        }
    }
    /// 仅“未扣款且明确被拒”的待支付订单可由用户手动重试支付。
    var canRetryPaymentManually: Bool { !paidAndStarted && paymentStatus == .rejected }
    /// 已扣款但尚未确认启动：只能手动重试启动，绝不能再支付。
    var canRetryStartManually: Bool { !paidAndStarted && paymentStatus == .confirmed }
}

/// 后付设备（饮水机/淋浴）的本机活跃会话。
struct QiekjActiveRun: Codable, Hashable {
    var device: QiekjDevice
    var skuId: String = ""
    var orderNo: String = ""
    var startedAtMillis: Int64 = Int64(Date().timeIntervalSince1970 * 1000)
    /// 已发出停止请求但尚未确认设备/账单/扣款结果；为 true 时禁止自动或盲目再次停止。
    var stopPendingConfirmation: Bool = false
    var ownerFingerprint: String = ""
    var accountPhone: String = ""

    init(
        device: QiekjDevice,
        skuId: String = "",
        orderNo: String = "",
        startedAtMillis: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        stopPendingConfirmation: Bool = false,
        ownerFingerprint: String = "",
        accountPhone: String = ""
    ) {
        self.device = device
        self.skuId = skuId
        self.orderNo = orderNo
        self.startedAtMillis = startedAtMillis
        self.stopPendingConfirmation = stopPendingConfirmation
        self.ownerFingerprint = ownerFingerprint
        self.accountPhone = accountPhone
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        device = try c.decode(QiekjDevice.self, forKey: .device)
        skuId = try c.decodeIfPresent(String.self, forKey: .skuId) ?? ""
        orderNo = try c.decodeIfPresent(String.self, forKey: .orderNo) ?? ""
        startedAtMillis = try c.decodeIfPresent(Int64.self, forKey: .startedAtMillis) ?? Int64(Date().timeIntervalSince1970 * 1000)
        stopPendingConfirmation = try c.decodeIfPresent(Bool.self, forKey: .stopPendingConfirmation) ?? false
        ownerFingerprint = try c.decodeIfPresent(String.self, forKey: .ownerFingerprint) ?? ""
        accountPhone = try c.decodeIfPresent(String.self, forKey: .accountPhone) ?? ""
    }
}

enum QiekjObservation { case running, stopped, unknown }

enum QiekjOperationLogic {
    static let activeAfterpayBlockMessage = "已有后付设备正在运行中，请先结束当前设备后再启动"
    static let unifiedPayType = "2"

    /// 0 待支付；1 已支付；2 已完成；3-9 为取消/关闭/退款/失败终态。
    static func classifyOrderStatus(_ raw: Int?) -> QiekjOrderState {
        guard let raw = raw else { return .unknown }
        switch raw {
        case 0: return .pendingPayment
        case 1, 2: return .paid
        case 3, 4, 5, 6, 7, 8, 9: return .terminalFailure
        default: return .unknown
        }
    }

    /// 支付调用返回封装分类：
    /// - code 0/200 且无 success=false 冲突 → confirmed；
    /// - 明确拒绝文案（余额不足/小票不足/支付失败等）→ rejected；
    /// - 缺 code、冲突、处理中/系统繁忙 → uncertain。
    static func classifyPaymentEnvelope(_ obj: [String: Any]?) -> QiekjPaymentResult {
        guard let obj = obj else {
            return QiekjPaymentResult(status: .uncertain, message: "未收到支付结果，请核对订单，切勿重复支付")
        }
        let code = obj.zInt("code")
        let successFlag = obj.zBool("success")
        let msg = obj.zStr("msg") ?? obj.zStr("message") ?? obj.zStr("errorMessage")
        guard let code = code else {
            return QiekjPaymentResult(status: .uncertain, message: msg ?? "支付返回缺少明确业务码，请核对订单，切勿重复支付")
        }
        if code == 0 || code == 200 {
            if successFlag == false {
                return QiekjPaymentResult(status: .uncertain, message: msg ?? "支付返回结果冲突，请核对订单，切勿重复支付")
            }
            return QiekjPaymentResult(status: .confirmed, message: msg ?? "支付成功")
        }
        if successFlag == true {
            return QiekjPaymentResult(status: .uncertain, message: msg ?? "支付返回结果冲突（业务码 \(code)），请核对订单，切勿重复支付")
        }
        let rejectHints = ["余额不足", "小票不足", "余额或小票不足", "支付失败", "扣款失败", "订单不存在", "订单已关闭", "订单已取消", "不支持", "参数错误", "无可用支付", "未绑定", "账户异常"]
        if let m = msg, rejectHints.contains(where: { m.contains($0) }) {
            return QiekjPaymentResult(status: .rejected, message: m)
        }
        return QiekjPaymentResult(status: .uncertain, message: msg ?? "支付结果尚未明确（业务码 \(code)），请核对订单，切勿重复支付")
    }

    /// 普通操作（下单/启停/同步）的明确业务受理判断。
    static func isActionAccepted(_ obj: [String: Any]?) -> Bool {
        guard let obj = obj, let code = obj.zInt("code") else { return false }
        let successFlag = obj.zBool("success")
        return (code == 0 || code == 200) && successFlag != false
    }

    /// 只读同步判定：必须明确成功信封、data 对象与可解析 workStatus；2 表示仍在工作，其余明确整数表示已停止。
    static func classifyWaterOrShowerObservation(_ category: QiekjCategory, _ envelope: [String: Any]?) -> QiekjObservation {
        guard category == .water || category == .shower else { return .unknown }
        guard isActionAccepted(envelope), let env = envelope, let data = env["data"] as? [String: Any], let status = data.zInt("workStatus") else { return .unknown }
        return status == 2 ? .running : .stopped
    }
}
