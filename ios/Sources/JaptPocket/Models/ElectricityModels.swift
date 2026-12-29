import Foundation
import CoreFoundation

// MARK: - 宿舍电费（完美校园 · 智能水电免登录查询，对齐 Android 端 data/electricity）

struct DailyElectricUse: Codable, Hashable, Identifiable {
    var dayDate: String
    var weekday: String = ""
    var dayUseKwh: Double
    var id: String { "\(dayDate)|\(weekday)" }
}

struct BoundDormMeter: Codable, Hashable, Identifiable {
    var roomVerify: String
    var roomName: String
    var deviceName: String = ""
    var remainingKwh: Double? = nil
    var todayUseKwh: Double? = nil
    var totalUsedKwh: Double? = nil
    var unitPriceYuan: Double? = nil
    var statusLabel: String = ""
    var weeklyDailyUses: [DailyElectricUse] = []
    var id: String { roomVerify }
}

struct DormWaterMeter: Codable, Hashable {
    var remainingTons: Double
    var todayUseTons: Double? = nil
    var unitPriceYuan: Double? = nil
    var statusLabel: String = ""
    var deviceName: String = ""
    var weeklyDailyUses: [DailyElectricUse] = []
}

struct ElectricityReading: Codable, Hashable {
    var timestampMillis: Int64
    var dateKey: String
    var remainingKwh: Double
    var roomFullName: String = ""
    var todayUseKwh: Double? = nil
    var unitPriceYuan: Double? = nil
    var lineStatusLabel: String = ""
    var sourceLabel: String = "智能水电免登录"
}

struct ElectricityConfig: Codable {
    var schoolCode: String = "3109"
    var schoolName: String = "吉安职业技术学院"
    var studentAccount: String = ""
    var roomVerify: String = ""
    var roomDisplayName: String = ""
    var lowBalanceThreshold: Double = 10.0

    /// 免登录智能水电：学校编码 + 学号（绑定房间），或学校编码 + 房间验证码即可查询。
    var isConfigured: Bool { !schoolCode.isEmpty && (!roomVerify.isEmpty || !studentAccount.isEmpty) }
}

struct ElectricitySnapshot: Codable {
    var config: ElectricityConfig = ElectricityConfig()
    var latest: ElectricityReading? = nil
    var history: [ElectricityReading] = []
    var weeklyDailyUses: [DailyElectricUse] = []
    var boundMeters: [BoundDormMeter] = []
    var waterMeter: DormWaterMeter? = nil
    var updatedAtMillis: Double = 0

    /// 优先采用电表返回的近 7 天日耗电均值（0 度日同样计入分母）；否则按本地历史抄表估算（忽略充值跳升）。
    func dailyAverageKwh() -> Double? {
        let validDaily = weeklyDailyUses.map { $0.dayUseKwh }.filter { $0.isFinite && $0 >= 0 }
        if !validDaily.isEmpty {
            let avg = validDaily.reduce(0, +) / Double(validDaily.count)
            if avg.isFinite { return avg }
        }
        let ordered = history.filter { $0.remainingKwh.isFinite && $0.timestampMillis > 0 }.sorted { $0.timestampMillis < $1.timestampMillis }
        if ordered.count < 2 { return nil }
        var totalUsed = 0.0
        var totalDays = 0.0
        for i in 1..<ordered.count {
            let prev = ordered[i - 1]
            let cur = ordered[i]
            let dtDays = Double(cur.timestampMillis - prev.timestampMillis) / 86_400_000.0
            let diff = prev.remainingKwh - cur.remainingKwh
            if dtDays.isFinite && dtDays >= 0.2 && dtDays <= 30.0 && diff.isFinite && diff > 0.05 {
                totalUsed += diff
                totalDays += dtDays
            }
        }
        if totalDays < 0.5 || totalUsed <= 0.05 { return nil }
        let avg = totalUsed / totalDays
        return (avg.isFinite && avg > 0) ? avg : nil
    }

    func estimatedDaysLeft() -> Int? {
        guard let rem = latest?.remainingKwh, rem.isFinite, rem >= 0 else { return nil }
        guard let avg = dailyAverageKwh(), avg.isFinite, avg >= 0.05 else { return nil }
        let days = Int(rem / avg)
        return min(999, max(0, days))
    }

    var isLowBalance: Bool {
        if let latest = latest, latest.remainingKwh <= config.lowBalanceThreshold { return true }
        return boundMeters.contains { ($0.remainingKwh ?? Double.greatestFiniteMagnitude) <= config.lowBalanceThreshold }
    }
}

/// 智能水电响应解析（对齐 Android ElectricityRepository 的 parseGetBindRoomResponse / parseSwaeIndexResult 等纯函数）。
enum ElectricityParse {
    struct SwaeIndexResult {
        var reading: ElectricityReading
        var weekly: [DailyElectricUse]
        var waterMeter: DormWaterMeter?
    }

    // MARK: JSON 小工具

    static func str(_ o: [String: Any], _ k: String) -> String? {
        guard let v = o[k], !(v is NSNull), let s = JSONUtil.stringValue(v) else { return nil }
        let t = s.trimmed
        return t.isEmpty ? nil : t
    }

    static func dbl(_ o: [String: Any], _ k: String) -> Double? {
        guard let v = o[k], !(v is NSNull) else { return nil }
        if let n = v as? NSNumber {
            if CFGetTypeID(n) == CFBooleanGetTypeID() { return nil }
            return n.doubleValue
        }
        if let s = v as? String { return Double(s.trimmed) }
        return nil
    }

    static func equalsIgnoreCase(_ raw: String?, _ target: String) -> Bool {
        guard let r = raw else { return false }
        return r.lowercased() == target.lowercased()
    }

    static func objectArray(_ v: Any?) -> [[String: Any]] {
        guard let a = v as? [Any] else { return [] }
        return a.compactMap { $0 as? [String: Any] }
    }

    // MARK: 水表 / 电表条目识别

    /// bt=1/2 或设备名含「水表/冷水/热水」视为水表；绝不把水量当电量。
    static func isWaterMeterItem(_ o: [String: Any]) -> Bool {
        if let bt = str(o, "bussnesstype") ?? str(o, "businesstype"), bt == "1" || bt == "2" { return true }
        let dev = str(o, "devicename") ?? ""
        return dev.contains("水表") || dev.contains("冷水") || dev.contains("热水")
    }

    /// 只挑选真正的电表条目：先排除水表；优先 bussnesstype=0，其次设备名含「电」，否则第一个非水表条目。
    static func pickElectricityItem(_ items: [[String: Any]]) -> [String: Any]? {
        if items.isEmpty { return nil }
        let nonWater = items.filter { !isWaterMeterItem($0) }
        if nonWater.isEmpty { return nil }
        if let zeroBt = nonWater.first(where: { (str($0, "bussnesstype") ?? str($0, "businesstype")) == "0" }) { return zeroBt }
        if let named = nonWater.first(where: { (str($0, "devicename") ?? "").contains("电") }) { return named }
        return nonWater.first
    }

    /// 响应 body 可能是对象、JSON 字符串，或缺失（此时外层本身就是 body）。
    static func unwrapSwaeBody(_ outer: [String: Any]) -> [String: Any]? {
        guard let bodyEl = outer["body"], !(bodyEl is NSNull) else { return outer }
        if let d = bodyEl as? [String: Any] { return d }
        if let s = bodyEl as? String {
            if let parsed = JSONUtil.parse(s) as? [String: Any] { return parsed }
            return nil
        }
        if let n = bodyEl as? NSNumber {
            if let parsed = JSONUtil.parse(n.stringValue) as? [String: Any] { return parsed }
            return nil
        }
        return outer
    }

    static func extractStatusLabel(_ mod: [String: Any]) -> String {
        if let line = objectArray(mod["linestatus"]).first, let desc = str(line, "desc") {
            if let r = desc.range(of: ":") {
                let t = String(desc[r.upperBound...]).trimmed
                if !t.isEmpty { return t }
            } else {
                let t = desc.trimmed
                if !t.isEmpty { return t }
            }
        }
        if let m = objectArray(mod["modstatus"]).first, let desc = str(m, "desc") { return desc.trimmed }
        switch str(mod, "status") ?? "" {
        case "1": return "正常送电"
        case "0": return "已断电"
        default: return ""
        }
    }

    static func parseWeeklyUses(_ el: Any?) -> [DailyElectricUse] {
        objectArray(el).compactMap { o -> DailyElectricUse? in
            guard let d = str(o, "daydate") ?? str(o, "date"), !d.isEmpty else { return nil }
            guard let raw = dbl(o, "dayuse") ?? dbl(o, "use"), raw.isFinite else { return nil }
            return DailyElectricUse(dayDate: d, weekday: str(o, "weekday") ?? "", dayUseKwh: raw)
        }
    }

    // MARK: getbindroom

    /// 解析智能水电 `getbindroom` 返回的单房间或多房间列表，只保留真正含电表条目的房间；按 roomVerify 去重。
    static func parseGetBindRoomResponse(_ raw: String) throws -> [BoundDormMeter] {
        guard let outer = JSONUtil.parse(raw) as? [String: Any] else { throw AppError.parse("智能水电返回格式异常") }
        let outerCode = str(outer, "code_")
        let outerOk: Bool
        if let code = outerCode {
            outerOk = code == "0" && !equalsIgnoreCase(str(outer, "result_"), "false")
        } else {
            outerOk = equalsIgnoreCase(str(outer, "result_"), "true")
        }
        if !outerOk {
            let msg = str(outer, "message_") ?? str(outer, "exception_") ?? "学校编码不存在或服务异常"
            throw AppError.parse("智能水电接口提示：\(msg)")
        }
        guard let body = unwrapSwaeBody(outer) else { throw AppError.parse("智能水电响应缺少 body 数据") }
        if let innerResult = str(body, "result"), innerResult != "0" {
            let msg = str(body, "message") ?? str(body, "msg") ?? "错误码 \(innerResult)"
            throw AppError.parse("智能水电返回：\(msg)")
        }
        if str(body, "existflag") == "0" { return [] }

        var roomObjs: [[String: Any]] = []
        let listed = objectArray(body["roomlist"])
        if !listed.isEmpty {
            roomObjs = listed
        } else if str(body, "roomverify") != nil || str(body, "roomfullname") != nil {
            roomObjs = [body]
        }

        var out: [BoundDormMeter] = []
        var seen = Set<String>()
        for (idx, room) in roomObjs.enumerated() {
            let rv = str(room, "roomverify") ?? ""
            let name = str(room, "roomfullname") ?? str(room, "roomname") ?? str(room, "roomName") ?? "宿舍 \(idx + 1)"
            let detailArr = objectArray(room["detaillist"])
            var elecDetail = pickElectricityItem(detailArr)
            if elecDetail == nil && detailArr.isEmpty && !isWaterMeterItem(room) && dbl(room, "odd") != nil {
                elecDetail = room
            }
            guard let detail = elecDetail else { continue }   // 只有水表或没有电表条目的房间不生成电表
            let statusText: String
            switch str(detail, "status") ?? "" {
            case "1": statusText = "正常送电"
            case "0": statusText = "已断电"
            case let s: statusText = s
            }
            let key = rv.isEmpty ? "room_\(idx)" : rv
            if seen.contains(key) { continue }
            seen.insert(key)
            let remaining = dbl(detail, "odd").flatMap { $0.isFinite ? $0 : nil }
            let used = dbl(detail, "use").flatMap { $0.isFinite ? $0 : nil }
            out.append(BoundDormMeter(
                roomVerify: key, roomName: name, deviceName: str(detail, "devicename") ?? "",
                remainingKwh: remaining, todayUseKwh: nil, totalUsedKwh: used, unitPriceYuan: nil,
                statusLabel: statusText, weeklyDailyUses: []
            ))
        }
        return out
    }

    // MARK: h5_getstuindexpage

    static func parseSwaeIndexResult(_ raw: String, fallbackName: String, nowMillis: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
                                     dateKey: String = ElectricityParse.todayKey()) throws -> SwaeIndexResult {
        guard let outer = JSONUtil.parse(raw) as? [String: Any] else { throw AppError.parse("电费接口返回格式异常") }
        if equalsIgnoreCase(str(outer, "result_"), "false") {
            throw AppError.parse(str(outer, "message_") ?? str(outer, "exception_") ?? "电费查询失败")
        }
        if let outerCode = str(outer, "code_"), outerCode != "0" {
            throw AppError.parse(str(outer, "message_") ?? "电费查询失败（code=\(outerCode)）")
        }
        guard let body = unwrapSwaeBody(outer) else { throw AppError.parse("未从电费响应中解出 body 数据") }
        if let bodyResult = str(body, "result"), bodyResult != "0" {
            throw AppError.parse(str(body, "message") ?? str(body, "msg") ?? "电费查询失败（result=\(bodyResult)）")
        }

        let roomName = str(body, "roomfullname") ?? fallbackName
        let modList = objectArray(body["modlist"])
        let detailList = objectArray(body["detaillist"])
        var bodyAsMeter: [String: Any]? = nil
        if modList.isEmpty && detailList.isEmpty && !isWaterMeterItem(body) && (dbl(body, "odd") != nil || dbl(body, "quantity") != nil) {
            bodyAsMeter = body
        }
        guard let target = pickElectricityItem(modList) ?? pickElectricityItem(detailList) ?? bodyAsMeter else {
            throw AppError.parse("未找到有效电表读数（响应仅含水表或无电表），无法读取剩余电量")
        }
        guard let kwh = dbl(target, "odd") ?? dbl(target, "quantity") else {
            throw AppError.parse("未找到剩余电量（请核对学校编码与学号）")
        }
        if !kwh.isFinite { throw AppError.parse("剩余电量数值异常") }
        let dayUse = (dbl(target, "todayuse") ?? dbl(target, "dayuse")).flatMap { $0.isFinite ? $0 : nil }
        let unitPrice = dbl(target, "price").flatMap { $0.isFinite ? $0 : nil }
        let lineStatus = extractStatusLabel(target)
        let weekly = parseWeeklyUses(target["weekuselist"])

        // 同宿舍预付费水表（bt=1/2 或设备名含「水表/冷水/热水」），单独解析、绝不与电表混用
        var waterMeter: DormWaterMeter? = nil
        if let water = (modList + detailList).first(where: { isWaterMeterItem($0) }), let tons = dbl(water, "odd"), tons.isFinite {
            waterMeter = DormWaterMeter(
                remainingTons: tons,
                todayUseTons: (dbl(water, "todayuse") ?? dbl(water, "dayuse")).flatMap { $0.isFinite ? $0 : nil },
                unitPriceYuan: dbl(water, "price").flatMap { $0.isFinite ? $0 : nil },
                statusLabel: extractStatusLabel(water),
                deviceName: str(water, "devicename") ?? "",
                weeklyDailyUses: parseWeeklyUses(water["weekuselist"])
            )
        }

        let reading = ElectricityReading(
            timestampMillis: nowMillis, dateKey: dateKey, remainingKwh: kwh, roomFullName: roomName,
            todayUseKwh: dayUse, unitPriceYuan: unitPrice, lineStatusLabel: lineStatus, sourceLabel: "智能水电免登录"
        )
        return SwaeIndexResult(reading: reading, weekly: weekly, waterMeter: waterMeter)
    }

    static func mergeHistory(_ existing: [ElectricityReading], _ latest: ElectricityReading) -> [ElectricityReading] {
        let filtered = existing.filter { $0.dateKey != latest.dateKey }
        return Array((filtered + [latest]).sorted { $0.timestampMillis < $1.timestampMillis }.suffix(90))
    }

    static func todayKey(_ date: Date = Date()) -> String {
        let c = CampusTime.calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", c.year ?? 0, c.month ?? 0, c.day ?? 0)
    }
}
