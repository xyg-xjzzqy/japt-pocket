import Foundation

/// 12306 车站（电报码用于查询，拼音与简拼用于本地模糊筛选）。
struct TrainStation: Hashable, Identifiable {
    var name: String
    var telecode: String
    var pinyin: String
    var shortPinyin: String
    var id: String { telecode }
}

/// 一个车次的某席别余票；`有` 或正整数表示可购，`无`、候补等保持原始提示。
struct TrainSeat: Hashable, Identifiable {
    var label: String
    var availability: String
    var id: String { label }

    var isAvailable: Bool {
        availability == "有" || (Int(availability) ?? 0) > 0
    }
}

/// 一次成功查询得到的车次信息。时间保留 12306 原始 `HH:mm`，日期偏移由历时推算。
struct TrainTicket: Hashable, Identifiable {
    var trainCode: String
    var trainNo: String
    var fromStation: String
    var toStation: String
    var startStation: String
    var endStation: String
    var departTime: String
    var arriveTime: String
    var duration: String
    var arriveDayOffset: Int
    var bookable: Bool
    var purchaseHint: String
    var seats: [TrainSeat]

    var id: String { "\(trainCode)-\(trainNo)-\(departTime)-\(arriveTime)" }
}

/// 12306 查询错误：format 表示响应结构异常（清理匿名会话后重试一次），user 直接展示给用户。
enum TrainQueryError: Error, LocalizedError {
    case format(String)
    case user(String)

    var message: String {
        switch self {
        case .format(let m), .user(let m): return m
        }
    }
    var errorDescription: String? { message }
}

/// 无网络、无平台依赖的车票展示规则（对齐 Android 端 TrainTicketFormatting）。
enum TrainTicketFormatting {

    /// 本地站名检索：站名、全拼、简拼、电报码均可命中；完全匹配与前缀优先。
    static func filterStations(_ stations: [TrainStation], query: String) -> [TrainStation] {
        let q = query.trimmed.lowercased().replacingOccurrences(of: " ", with: "")
        if q.isEmpty { return stations }
        var ranked: [(station: TrainStation, rank: Int)] = []
        for station in stations {
            let name = station.name.lowercased()
            let rank: Int
            if name == q || station.shortPinyin == q { rank = 0 }
            else if name.hasPrefix(q) { rank = 1 }
            else if station.pinyin.hasPrefix(q) { rank = 2 }
            else if name.contains(q) || station.pinyin.contains(q) || station.shortPinyin.contains(q) { rank = 3 }
            else if station.telecode.lowercased() == q { rank = 4 }
            else { continue }
            ranked.append((station, rank))
        }
        return ranked.sorted { a, b in
            if a.rank != b.rank { return a.rank < b.rank }
            if a.station.name.count != b.station.name.count { return a.station.name.count < b.station.name.count }
            return a.station.name < b.station.name
        }.map { $0.station }
    }

    /// 把接口的 `10:54` 历时格式转成更好读的中文时长。
    static func formatTrainDuration(_ raw: String) -> String {
        let t = raw.trimmed
        let parts = t.split(separator: ":")
        guard parts.count == 2, let hour = Int(parts[0]), let minute = Int(parts[1]),
              hour >= 0, (0...59).contains(minute) else {
            return t.isEmpty ? "--" : raw
        }
        let hours = hour + minute / 60
        let rest = minute % 60
        if hours > 0 && rest > 0 { return "\(hours)小时\(rest)分" }
        if hours > 0 { return "\(hours)小时" }
        return "\(rest)分"
    }

    /// 车次首字母的粗略车型标签，仅用于列表的辅助识别。
    static func trainTypeLabel(_ trainCode: String) -> String {
        guard let first = trainCode.trimmed.first?.uppercased() else { return "普速" }
        switch first {
        case "G": return "高铁"
        case "D": return "动车"
        case "C": return "城际"
        case "Z": return "直达"
        case "T": return "特快"
        case "K": return "快速"
        case "S": return "市郊"
        case "Y": return "旅游"
        default: return "普速"
        }
    }
}
