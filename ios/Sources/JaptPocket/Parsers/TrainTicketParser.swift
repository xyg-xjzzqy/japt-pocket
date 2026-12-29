import Foundation

/// 12306 公众查询接口的纯解析与展示规则（对齐 Android 端 TrainTicketParser.kt）。
/// 车票接口返回的 `result` 每行是 `|` 分隔的数组，席别余票位于固定列；只抽取界面需要的车次、时刻、历时与余票。
enum TrainTicketParser {

    static let defaultQueryPath = "leftTicket/queryG"

    /// 从初始化页提取当前查询路径（如 `leftTicket/queryG`），只接受 `leftTicket/query…` 白名单。
    static func parseInitQueryPath(_ html: String) -> String? {
        let pattern = "var\\s+CLeftTicketUrl\\s*=\\s*['\"]([^'\"]+)['\"]"
        guard let re = try? NSRegularExpression(pattern: pattern, options: []),
              let m = re.firstMatch(in: html, options: [], range: NSRange(html.startIndex..., in: html)),
              let r = Range(m.range(at: 1), in: html) else { return nil }
        let raw = String(html[r]).trimmed
        if raw.isEmpty || raw.contains("://") || raw.hasPrefix("//") { return nil }
        var normalized = raw
        while normalized.hasPrefix("/") { normalized.removeFirst() }
        if normalized.hasPrefix("otn/") { normalized.removeFirst(4) }
        guard normalized.range(of: "^leftTicket/query[A-Za-z0-9]{1,8}$", options: .regularExpression) != nil else { return nil }
        return normalized
    }

    /// 解析随包内置的车站索引（制表符分隔：站名、电报码、全拼、简拼）。
    static func parseStationIndex(_ raw: String) -> [TrainStation] {
        var seen = Set<String>()
        var out: [TrainStation] = []
        for rawLine in raw.split(separator: "\n", omittingEmptySubsequences: false) {
            var line = String(rawLine)
            if line.hasPrefix("\u{FEFF}") { line.removeFirst() }
            if line.hasSuffix("\r") { line.removeLast() }
            let trimmed = line.trimmed
            if trimmed.isEmpty || trimmed.hasPrefix("#") { continue }
            let fields = line.components(separatedBy: "\t")
            if fields.count < 4 { continue }
            let name = fields[0].trimmed
            let code = fields[1].trimmed.uppercased()
            if name.isEmpty || code.isEmpty { continue }
            let station = TrainStation(
                name: name,
                telecode: code,
                pinyin: fields[2].trimmed.lowercased(),
                shortPinyin: fields[3].trimmed.lowercased()
            )
            if seen.insert(code).inserted { out.append(station) }
        }
        return out
    }

    static func filterStations(_ stations: [TrainStation], query: String) -> [TrainStation] {
        TrainTicketFormatting.filterStations(stations, query: query)
    }

    /// 解析实时余票响应。结构无效时抛 TrainQueryError.format；有效但无车次时返回空列表。
    static func parseTickets(_ raw: String, stationNames: [String: String] = [:]) throws -> [TrainTicket] {
        var text = raw.trimmed
        if text.hasPrefix("\u{FEFF}") { text.removeFirst() }
        if text.isEmpty { throw TrainQueryError.format("empty payload") }
        guard let root = JSONUtil.parse(text) as? [String: Any] else {
            throw TrainQueryError.format("not a json object")
        }
        if JSONUtil.stringValue(root["status"]) == "false" {
            throw TrainQueryError.format("12306 status=false")
        }
        guard let data = root["data"] as? [String: Any] else { throw TrainQueryError.format("missing data") }
        guard let result = data["result"] as? [Any] else { throw TrainQueryError.format("missing data.result") }

        var names = stationNames
        if let map = data["map"] as? [String: Any] {
            for (code, value) in map {
                if let name = JSONUtil.stringValue(value), !name.isEmpty {
                    names[code.uppercased()] = name
                }
            }
        }
        var tickets: [TrainTicket] = []
        for element in result {
            if let row = element as? String, let t = parseTicketRow(row, names: names) { tickets.append(t) }
        }
        if !result.isEmpty && tickets.isEmpty {
            throw TrainQueryError.format("no valid ticket rows")
        }
        return tickets
    }

    /// 12306 各席别在 `data.result` 行中的固定列；只展示响应里实际给出了数据的席别。
    private static let seatColumns: [(index: Int, label: String)] = [
        (32, "商务座"), (31, "一等座"), (30, "二等座"), (25, "特等座"),
        (21, "高级软卧"), (33, "动卧"), (23, "软卧"), (28, "硬卧"),
        (24, "软座"), (29, "硬座"), (26, "无座"),
    ]

    private static func parseTicketRow(_ row: String, names: [String: String]) -> TrainTicket? {
        let fields = row.components(separatedBy: "|")
        if fields.count < 33 { return nil }
        let trainCode = fields[3].trimmed
        if trainCode.isEmpty { return nil }
        let departTime = fields[8].trimmed
        let arriveTime = fields[9].trimmed
        let duration = fields[10].trimmed
        guard let departMinutes = parseClockMinutes(departTime) else { return nil }
        let durationMinutes = parseDurationMinutes(duration)
        let arriveMinutes = parseClockMinutes(arriveTime)
        let dayOffset: Int
        if let dm = durationMinutes {
            dayOffset = (departMinutes + dm) / 1440
        } else if let am = arriveMinutes, am < departMinutes {
            dayOffset = 1
        } else {
            dayOffset = 0
        }

        var seats: [TrainSeat] = []
        for col in seatColumns where col.index < fields.count {
            let value = fields[col.index].trimmed
            if value.isEmpty || value == "*" || value == "--" { continue }
            seats.append(TrainSeat(label: col.label, availability: value))
        }

        func stationName(_ code: String) -> String {
            let normalized = code.trimmed.uppercased()
            return names[normalized] ?? normalized
        }

        return TrainTicket(
            trainCode: trainCode,
            trainNo: fields[2].trimmed,
            fromStation: stationName(fields[6]),
            toStation: stationName(fields[7]),
            startStation: stationName(fields[4]),
            endStation: stationName(fields[5]),
            departTime: departTime,
            arriveTime: arriveTime,
            duration: duration,
            arriveDayOffset: dayOffset,
            bookable: fields[11].trimmed.uppercased() == "Y",
            purchaseHint: fields[1].trimmed,
            seats: seats
        )
    }

    // MARK: - 时间解析

    private static func parseClockMinutes(_ raw: String) -> Int? {
        let t = raw.trimmed
        let parts = t.split(separator: ":")
        guard parts.count == 2, let hour = Int(parts[0]), let minute = Int(parts[1]),
              (0...24).contains(hour), (0...59).contains(minute) else { return nil }
        return hour * 60 + minute
    }

    private static func parseDurationMinutes(_ raw: String) -> Int? {
        let t = raw.trimmed
        let parts = t.split(separator: ":")
        guard parts.count == 2, let hour = Int(parts[0]), let minute = Int(parts[1]),
              hour >= 0, (0...59).contains(minute) else { return nil }
        return hour * 60 + minute
    }
}
