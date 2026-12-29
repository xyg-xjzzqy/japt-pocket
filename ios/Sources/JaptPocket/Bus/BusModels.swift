import Foundation
#if canImport(CommonCrypto)
import CommonCrypto
#endif

// MARK: - 公交查询数据模型与解析（完全对齐 Android 端 data/bus/BusParser.kt）

struct BusCity: Codable, Hashable, Identifiable {
    var id: String
    var name: String
    var pinyin: String = ""
    var hot: Bool = false
}

struct BusLine: Codable, Hashable, Identifiable {
    var id: String
    var name: String
    var start: String = ""
    var end: String = ""
    var firstTime: String = ""
    var lastTime: String = ""
    var direction: Int = 0
    var state: Int = -1
    var status: String = ""
    var price: String = ""
    var stationCount: Int = 0
    var intervalMinutes: Int = -1

    /// 长度前缀身份键，避免同 lineId 不同 direction 冲突。
    var identity: String {
        let dirStr = String(direction)
        return "\(id.count):\(id)|\(dirStr.count):\(dirStr)"
    }
}

struct BusStop: Codable, Hashable, Identifiable {
    var order: Int
    var name: String
    var id: String = ""
    var lat: Double = 0
    var lng: Double = 0

    var identity: String { "\(order)|\(id)|\(name)" }
}

struct BusStation: Codable, Hashable, Identifiable {
    var id: String
    var name: String
    var physicalId: String = ""
    var lat: Double = 0
    var lng: Double = 0
    var distanceMeters: Int = -1
}

struct BusArrival: Hashable {
    var stopsAway: Int = -1
    var etaMinutes: Int = -1
    var etaSeconds: Int = -1
    var arrivalAtEpochMs: Int64? = nil
    var state: Int = 0
    var vehicleId: String = ""

    func sortKey(nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) -> Int64 {
        if etaSeconds >= 0 { return Int64(etaSeconds) * 1000 }
        if etaMinutes == 0 { return 0 }
        if etaMinutes > 0 { return Int64(etaMinutes) * 60_000 }
        if let at = arrivalAtEpochMs { return max(0, at - nowMs) }
        if stopsAway == 0 { return 0 }
        if stopsAway > 0 { return Int64(stopsAway) * 180_000 }
        return Int64.max
    }
}

struct BusLineBoard: Hashable, Identifiable {
    var line: BusLine
    var arrivals: [BusArrival] = []
    var traffic: String = ""
    var intervalMinutes: Int = -1

    var id: String { line.identity }
}

struct BusNeighbourhood: Hashable, Identifiable {
    var station: BusStation
    var lines: [BusLineBoard] = []
    var distanceMeters: Int = -1

    var id: String { station.id }
}

struct BusVehicle: Hashable, Identifiable {
    var vehicleId: String = ""
    var nextStopOrder: Int = 0
    var nextStopName: String = ""
    var detail: String = ""
    var state: Int = 0
    var updatedAt: String = ""

    var identity: String {
        let ord = String(nextStopOrder)
        return "\(vehicleId.count):\(vehicleId)|\(ord.count):\(ord)|\(nextStopName.count):\(nextStopName)"
    }
    var id: String { identity }
}

struct BusLineDetail: Hashable {
    var line: BusLine?
    var stops: [BusStop] = []
    var vehicles: [BusVehicle] = []
    var prediction: String = ""
    var departureNote: String = ""
    var tip: String = ""
    var targetOrder: Int = 0
    var nearOrder: Int = 0
    var realTime: Bool = false
}

struct BusStationBoard: Hashable {
    var station: BusStation
    var lines: [BusLineBoard] = []
    var platformCount: Int = 1
}

struct BusSearchResult: Hashable {
    var lines: [BusLine] = []
    var stations: [BusStation] = []
}

struct BusFavoriteLine: Codable, Hashable, Identifiable {
    var cityId: String
    var cityName: String
    var line: BusLine
    var id: String { "\(cityId)|\(line.identity)" }
}

// MARK: - 展示格式化（对齐 Android BusPresentation）

enum BusPresentation {
    static func arrivalLabel(_ a: BusArrival) -> String {
        var base: String
        if a.etaMinutes == 0 {
            base = "即将到站"
        } else if a.etaMinutes > 0 {
            base = "约\(a.etaMinutes)分钟"
        } else if a.etaSeconds >= 0 && a.etaSeconds <= 30 {
            base = "即将到站"
        } else if a.etaSeconds > 30 {
            base = "约\(Int(ceil(Double(a.etaSeconds) / 60.0)))分钟"
        } else if a.stopsAway == 0 {
            base = "即将到站"
        } else if let ms = a.arrivalAtEpochMs {
            let d = Date(timeIntervalSince1970: Double(ms) / 1000.0)
            let c = CampusTime.components(d)
            base = String(format: "预计 %02d:%02d 到站", c.hour ?? 0, c.minute ?? 0)
        } else {
            return "到站信息待更新"
        }
        if a.stopsAway > 0 {
            base += " · \(a.stopsAway)站"
        }
        return base
    }

    static func distanceLabel(_ meters: Int) -> String {
        if meters < 0 { return "" }
        if meters < 1000 { return "\(meters)米" }
        return String(format: "%.1f公里", Double(meters) / 1000.0)
    }

    static func directionLabel(_ line: BusLine) -> String {
        if !line.end.trimmed.isEmpty { return "开往 \(line.end.trimmed)" }
        return line.direction == 0 ? "上行" : "下行"
    }

    static func statusLabel(_ line: BusLine, hasArrivals: Bool) -> String {
        if !line.status.trimmed.isEmpty { return line.status.trimmed }
        if line.state < 0 && !hasArrivals { return "运营状态待确认" }
        if hasArrivals { return "运营中" }
        if line.state >= 0 { return "运营中 · 暂无实时到站" }
        return "运营中"
    }

    static func vehicleHeadline(_ v: BusVehicle) -> String {
        if !v.detail.trimmed.isEmpty { return v.detail.trimmed }
        if !v.nextStopName.trimmed.isEmpty { return "下一站：\(v.nextStopName.trimmed)" }
        return "官方已更新车辆动态"
    }
}

// MARK: - 解析器与 AES-256-ECB 解密

enum BusParser {
    private static let aesKeyString = "422556651C7F7B2B5C266EED06068230"

    static func unwrapEnvelope(_ raw: String, allowDirect: Bool = false, allowEmpty: Bool = false) throws -> [String: Any]? {
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.hasPrefix("**YGKJ") { s = String(s.dropFirst(6)) }
        if s.hasSuffix("YGKJ##") { s = String(s.dropLast(6)) }
        s = s.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let root = JSONUtil.parse(s) as? [String: Any] else {
            throw AppError.parse("公交接口返回非 JSON 内容")
        }
        let envelope: [String: Any]
        if let jsonr = root["jsonr"] as? [String: Any] {
            envelope = jsonr
        } else if allowDirect {
            envelope = root
        } else {
            throw AppError.parse("公交接口缺少 jsonr 包装")
        }
        let status = (JSONUtil.text(envelope, ["status"]) ?? "").trimmed
        if status == "01" && allowEmpty { return nil }
        let ok = status.isEmpty || status == "00" || status.caseInsensitiveCompare("OK") == .orderedSame
        if !ok {
            let msg = JSONUtil.text(envelope, ["errmsg", "msg", "message"]) ?? "接口状态 \(status)"
            throw AppError.business("公交服务：\(msg)")
        }
        if let data = envelope["data"] as? [String: Any] { return data }
        if let data = root["data"] as? [String: Any] { return data }
        if allowDirect { return root }
        if allowEmpty { return nil }
        throw AppError.parse("公交接口缺少 data 字段")
    }

    static func decryptPayloadIfNeeded(_ data: [String: Any]) throws -> [String: Any] {
        guard let enc = JSONUtil.text(data, ["encryptResult"]), !enc.isEmpty else {
            return data
        }
        guard let cipher = Data(base64Encoded: enc) else {
            throw AppError.parse("公交加密数据 Base64 解码失败")
        }
        guard let plain = aes256EcbDecrypt(cipher, keyString: aesKeyString),
              let obj = JSONUtil.parse(plain) as? [String: Any] else {
            throw AppError.parse("公交加密数据解密失败")
        }
        return obj
    }

    private static func aes256EcbDecrypt(_ data: Data, keyString: String) -> Data? {
        #if canImport(CommonCrypto)
        let keyBytes = Array(keyString.utf8)
        guard keyBytes.count == kCCKeySizeAES256 else { return nil }
        let outCapacity = data.count + kCCBlockSizeAES128
        var outBuf = [UInt8](repeating: 0, count: outCapacity)
        var outLen: Int = 0
        let status = data.withUnsafeBytes { inPtr in
            CCCrypt(
                CCOperation(kCCDecrypt),
                CCAlgorithm(kCCAlgorithmAES),
                CCOptions(kCCOptionECBMode | kCCOptionPKCS7Padding),
                keyBytes, keyBytes.count,
                nil,
                inPtr.baseAddress, data.count,
                &outBuf, outCapacity,
                &outLen
            )
        }
        guard status == kCCSuccess else { return nil }
        return Data(outBuf.prefix(outLen))
        #else
        return nil
        #endif
    }

    private static func intVal(_ obj: [String: Any], _ keys: [String], default def: Int = 0) -> Int {
        guard let d = JSONUtil.double(obj, keys) else { return def }
        return Int(d.rounded())
    }

    private static func int64Val(_ obj: [String: Any], _ keys: [String]) -> Int64? {
        guard let d = JSONUtil.double(obj, keys), d.isFinite else { return nil }
        return Int64(d.rounded())
    }

    private static func boolVal(_ obj: [String: Any], _ keys: [String]) -> Bool {
        for k in keys {
            guard let v = obj[k], !(v is NSNull) else { continue }
            if let b = v as? Bool { return b }
            if let n = v as? NSNumber { return n.intValue != 0 }
            if let s = v as? String {
                let low = s.trimmed.lowercased()
                if low == "1" || low == "true" { return true }
                if low == "0" || low == "false" { return false }
            }
        }
        return false
    }

    static func parseCities(_ raw: String) throws -> [BusCity] {
        guard let data = try unwrapEnvelope(raw, allowDirect: true, allowEmpty: true) else { return [] }
        let arr = (data["allRealtimeCity"] as? [[String: Any]]) ?? []
        var seen = Set<String>()
        var out: [BusCity] = []
        for o in arr {
            guard let id = JSONUtil.text(o, ["cityId"]), !id.isEmpty,
                  let name = JSONUtil.text(o, ["cityName"]), !name.isEmpty,
                  seen.insert(id).inserted else { continue }
            out.append(BusCity(
                id: id,
                name: name,
                pinyin: JSONUtil.text(o, ["pinyin"]) ?? "",
                hot: intVal(o, ["hot"], default: 0) == 1
            ))
        }
        out.sort { a, b in
            if a.hot != b.hot { return a.hot && !b.hot }
            return a.name.localizedCompare(b.name) == .orderedAscending
        }
        return out
    }

    static func parseCityLines(_ raw: String) throws -> [BusLine] {
        guard let data = try unwrapEnvelope(raw, allowEmpty: true) else { return [] }
        let allLines = (data["allLines"] as? [String: Any])?["all"] as? [[String: Any]] ?? []
        var seen = Set<String>()
        var out: [BusLine] = []
        for o in allLines {
            guard let id = JSONUtil.text(o, ["lineId"]), !id.isEmpty,
                  let name = JSONUtil.text(o, ["lineName", "name", "lineNo"]), !name.isEmpty else { continue }
            let line = BusLine(
                id: id,
                name: name,
                start: JSONUtil.text(o, ["startStopName", "startSn"]) ?? "",
                end: JSONUtil.text(o, ["endStopName", "endSn"]) ?? "",
                firstTime: JSONUtil.text(o, ["firstTime"]) ?? "",
                lastTime: JSONUtil.text(o, ["lastTime"]) ?? "",
                direction: max(0, intVal(o, ["direction"], default: 0))
            )
            if seen.insert(line.identity).inserted { out.append(line) }
        }
        return out
    }

    static func parseStops(_ raw: String) throws -> [BusStop] {
        guard let data = try unwrapEnvelope(raw, allowEmpty: true) else { return [] }
        return parseStopsArray(data["stations"] as? [[String: Any]] ?? [])
    }

    private static func parseStopsArray(_ arr: [[String: Any]]) -> [BusStop] {
        var seen = Set<Int>()
        var out: [BusStop] = []
        for o in arr {
            let order = intVal(o, ["order"], default: 0)
            guard order > 0, let name = JSONUtil.text(o, ["sn", "name"]), !name.isEmpty,
                  seen.insert(order).inserted else { continue }
            out.append(BusStop(
                order: order,
                name: name,
                id: JSONUtil.text(o, ["sId", "id"]) ?? "",
                lat: JSONUtil.double(o, ["lat"]) ?? 0,
                lng: JSONUtil.double(o, ["lng"]) ?? 0
            ))
        }
        out.sort { $0.order < $1.order }
        return out
    }

    static func parsePlaceSearch(_ raw: String) throws -> BusSearchResult {
        guard let data = try unwrapEnvelope(raw, allowEmpty: true) else { return BusSearchResult() }
        let payload = try decryptPayloadIfNeeded(data)
        let result = (payload["result"] as? [String: Any]) ?? payload

        var lineSeen = Set<String>()
        var lines: [BusLine] = []
        for o in (result["lines"] as? [[String: Any]] ?? []) {
            guard let id = JSONUtil.text(o, ["lineId"]), !id.isEmpty,
                  let name = JSONUtil.text(o, ["name", "lineNo", "lineName"]), !name.isEmpty else { continue }
            let l = BusLine(
                id: id,
                name: name,
                start: JSONUtil.text(o, ["startSn", "startStopName"]) ?? "",
                end: JSONUtil.text(o, ["endSn", "endStopName"]) ?? "",
                firstTime: JSONUtil.text(o, ["firstTime"]) ?? "",
                lastTime: JSONUtil.text(o, ["lastTime"]) ?? "",
                direction: max(0, intVal(o, ["direction"], default: 0))
            )
            if lineSeen.insert(l.identity).inserted { lines.append(l) }
        }

        var stSeen = Set<String>()
        var stations: [BusStation] = []
        for o in (result["stations"] as? [[String: Any]] ?? []) {
            guard let id = JSONUtil.text(o, ["sId", "id"]), !id.isEmpty,
                  let name = JSONUtil.text(o, ["sn", "name"]), !name.isEmpty,
                  stSeen.insert(id).inserted else { continue }
            stations.append(BusStation(
                id: id,
                name: name,
                physicalId: JSONUtil.text(o, ["physicalStId"]) ?? "",
                lat: JSONUtil.double(o, ["lat"]) ?? 0,
                lng: JSONUtil.double(o, ["lng"]) ?? 0
            ))
        }
        return BusSearchResult(lines: lines, stations: stations)
    }

    static func parseNearbyStations(_ raw: String) throws -> [BusStation] {
        guard let data = try unwrapEnvelope(raw, allowEmpty: true) else { return [] }
        let arr = data["nearStations"] as? [[String: Any]] ?? []
        var seen = Set<String>()
        var out: [BusStation] = []
        for o in arr {
            guard let id = JSONUtil.text(o, ["sId"]), !id.isEmpty,
                  let name = JSONUtil.text(o, ["sn"]), !name.isEmpty else { continue }
            let phy = JSONUtil.text(o, ["physicalStId"]) ?? ""
            let key = phy.isEmpty ? id : phy
            guard seen.insert(key).inserted else { continue }
            let dist = intVal(o, ["distance"], default: -1)
            out.append(BusStation(
                id: id,
                name: name,
                physicalId: phy,
                lat: JSONUtil.double(o, ["lat"]) ?? 0,
                lng: JSONUtil.double(o, ["lng"]) ?? 0,
                distanceMeters: dist >= 0 ? dist : -1
            ))
        }
        return out
    }

    private static func parseDetailLine(_ o: [String: Any]) -> BusLine? {
        guard let id = JSONUtil.text(o, ["lineId"]), !id.isEmpty,
              let name = JSONUtil.text(o, ["name", "lineName", "lineNo"]), !name.isEmpty else { return nil }
        let st = intVal(o, ["state"], default: -1)
        let interval = intVal(o, ["depIntervalM"], default: -1)
        return BusLine(
            id: id,
            name: name,
            start: JSONUtil.text(o, ["startSn", "startStopName"]) ?? "",
            end: JSONUtil.text(o, ["endSn", "endStopName"]) ?? "",
            firstTime: JSONUtil.text(o, ["firstTime"]) ?? "",
            lastTime: JSONUtil.text(o, ["lastTime"]) ?? "",
            direction: max(0, intVal(o, ["direction"], default: 0)),
            state: st >= 0 ? st : -1,
            status: JSONUtil.text(o, ["desc", "shortDesc"]) ?? "",
            price: JSONUtil.text(o, ["price"]) ?? "",
            stationCount: max(0, intVal(o, ["stationsNum"], default: 0)),
            intervalMinutes: interval >= 0 ? interval : -1
        )
    }

    private static func parseLineBoard(_ wrapper: [String: Any]) -> BusLineBoard? {
        guard let lineObj = wrapper["line"] as? [String: Any],
              let line = parseDetailLine(lineObj) else { return nil }
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        var arrivals: [BusArrival] = []
        for s in (wrapper["stnStates"] as? [[String: Any]] ?? []) {
            let stopsAway = intVal(s, ["value"], default: -1)
            let etaMin = intVal(s, ["time"], default: -1)
            let secRaw = intVal(s, ["seconds"], default: -1)
            let trRaw = intVal(s, ["travelTime"], default: -1)
            let etaSec = secRaw >= 0 ? secRaw : (trRaw >= 0 ? trRaw : -1)
            let atRaw = int64Val(s, ["arrivalTime"])
            let atMs = (atRaw ?? 0) > 0 ? atRaw : nil
            if stopsAway < 0 && etaMin < 0 && etaSec < 0 && atMs == nil { continue }
            arrivals.append(BusArrival(
                stopsAway: stopsAway >= 0 ? stopsAway : -1,
                etaMinutes: etaMin >= 0 ? etaMin : -1,
                etaSeconds: etaSec,
                arrivalAtEpochMs: atMs,
                state: intVal(s, ["state"], default: 0),
                vehicleId: JSONUtil.text(s, ["busId", "licence"]) ?? ""
            ))
        }
        arrivals.sort { $0.sortKey(nowMs: nowMs) < $1.sortKey(nowMs: nowMs) }
        let interval = intVal(wrapper, ["depIntervalM"], default: -1)
        return BusLineBoard(
            line: line,
            arrivals: arrivals,
            traffic: JSONUtil.text(wrapper, ["traffic"]) ?? "",
            intervalMinutes: interval >= 0 ? interval : line.intervalMinutes
        )
    }

    private static func dedupeBoards(_ boards: [BusLineBoard]) -> [BusLineBoard] {
        var map: [String: BusLineBoard] = [:]
        var order: [String] = []
        for b in boards {
            let key = b.line.identity
            if let old = map[key] {
                if b.arrivals.count > old.arrivals.count { map[key] = b }
            } else {
                map[key] = b
                order.append(key)
            }
        }
        return order.compactMap { map[$0] }
    }

    static func parseNeighbourhoods(_ raw: String) throws -> [BusNeighbourhood] {
        guard let data = try unwrapEnvelope(raw, allowEmpty: true) else { return [] }
        let groups = data["nearLines"] as? [[String: Any]] ?? []
        var seen = Set<String>()
        var out: [BusNeighbourhood] = []
        for g in groups {
            guard let id = JSONUtil.text(g, ["sId"]), !id.isEmpty,
                  let name = JSONUtil.text(g, ["sn"]), !name.isEmpty,
                  seen.insert(id).inserted else { continue }
            let station = BusStation(
                id: id,
                name: name,
                physicalId: JSONUtil.text(g, ["physicalStId"]) ?? "",
                lat: JSONUtil.double(g, ["lat"]) ?? 0,
                lng: JSONUtil.double(g, ["lng"]) ?? 0
            )
            let boards = dedupeBoards((g["lines"] as? [[String: Any]] ?? []).compactMap(parseLineBoard))
            out.append(BusNeighbourhood(station: station, lines: boards, distanceMeters: -1))
        }
        return out
    }

    static func parseVehicles(_ arr: [[String: Any]]) -> [BusVehicle] {
        var seen = Set<String>()
        var out: [BusVehicle] = []
        for o in arr {
            var parts: [String] = []
            for key in ["busDesc", "assistDesc"] {
                if let t = JSONUtil.text(o, [key]), !t.isEmpty, !parts.contains(t) { parts.append(t) }
            }
            let detail = parts.joined(separator: " · ")
            let vid = JSONUtil.text(o, ["busId", "licence"]) ?? ""
            let nextName = JSONUtil.text(o, ["nextStationName"]) ?? ""
            if vid.isEmpty && nextName.isEmpty && detail.isEmpty { continue }
            let v = BusVehicle(
                vehicleId: vid,
                nextStopOrder: max(0, intVal(o, ["order"], default: 0)),
                nextStopName: nextName,
                detail: detail,
                state: intVal(o, ["state"], default: 0),
                updatedAt: JSONUtil.text(o, ["timeStr"]) ?? ""
            )
            if seen.insert(v.identity).inserted { out.append(v) }
        }
        return out
    }

    static func parseLineDetail(_ raw: String) throws -> BusLineDetail? {
        guard let data = try unwrapEnvelope(raw, allowEmpty: true) else { return nil }
        let payload = try decryptPayloadIfNeeded(data)
        let line = (payload["line"] as? [String: Any]).flatMap(parseDetailLine)
        let stops = parseStopsArray(payload["stations"] as? [[String: Any]] ?? [])
        let vehicles = parseVehicles(payload["buses"] as? [[String: Any]] ?? [])
        if line == nil && stops.isEmpty && vehicles.isEmpty { return nil }
        return BusLineDetail(
            line: line,
            stops: stops,
            vehicles: vehicles,
            prediction: JSONUtil.text(payload, ["predictionText"]) ?? "",
            departureNote: JSONUtil.text(payload, ["depDesc"]) ?? "",
            tip: JSONUtil.text(payload, ["tip"]) ?? "",
            targetOrder: max(0, intVal(payload, ["targetOrder"], default: 0)),
            nearOrder: max(0, intVal(payload, ["nearStnOrder"], default: 0)),
            realTime: boolVal(payload, ["realData"])
        )
    }

    static func mergeDynamic(staticDetail: BusLineDetail, dynamicDetail: BusLineDetail?) -> BusLineDetail {
        guard let dyn = dynamicDetail else { return staticDetail }
        var mergedLine = staticDetail.line
        if let dl = dyn.line {
            if var sl = mergedLine {
                if dl.state >= 0 { sl.state = dl.state }
                if !dl.status.isEmpty { sl.status = dl.status }
                if sl.price.isEmpty { sl.price = dl.price }
                if sl.stationCount == 0 { sl.stationCount = dl.stationCount }
                if sl.intervalMinutes < 0 { sl.intervalMinutes = dl.intervalMinutes }
                if sl.firstTime.isEmpty { sl.firstTime = dl.firstTime }
                if sl.lastTime.isEmpty { sl.lastTime = dl.lastTime }
                if sl.start.isEmpty { sl.start = dl.start }
                if sl.end.isEmpty { sl.end = dl.end }
                mergedLine = sl
            } else {
                mergedLine = dl
            }
        }
        return BusLineDetail(
            line: mergedLine,
            stops: staticDetail.stops.isEmpty ? dyn.stops : staticDetail.stops,
            vehicles: staticDetail.vehicles.isEmpty ? dyn.vehicles : staticDetail.vehicles,
            prediction: staticDetail.prediction.isEmpty ? dyn.prediction : staticDetail.prediction,
            departureNote: dyn.departureNote.isEmpty ? staticDetail.departureNote : dyn.departureNote,
            tip: staticDetail.tip.isEmpty ? dyn.tip : staticDetail.tip,
            targetOrder: dyn.targetOrder > 0 ? dyn.targetOrder : staticDetail.targetOrder,
            nearOrder: dyn.nearOrder > 0 ? dyn.nearOrder : staticDetail.nearOrder,
            realTime: staticDetail.realTime || dyn.realTime
        )
    }

    static func parseStationBoard(_ raw: String, station: BusStation) throws -> BusStationBoard? {
        guard let data = try unwrapEnvelope(raw, allowEmpty: true) else { return nil }
        let payload = try decryptPayloadIfNeeded(data)
        let list = payload["stationList"] as? [[String: Any]] ?? []
        let filtered = list.filter { o in
            if !station.physicalId.isEmpty {
                return JSONUtil.text(o, ["physicalStId"]) == station.physicalId
            }
            return JSONUtil.text(o, ["sId"]) == station.id
        }
        let entries = filtered.isEmpty ? list : filtered
        guard !entries.isEmpty else { return nil }
        var allBoards: [BusLineBoard] = []
        for entry in entries {
            for lw in (entry["lines"] as? [[String: Any]] ?? []) {
                if let b = parseLineBoard(lw) { allBoards.append(b) }
            }
        }
        let first = entries[0]
        var st = station
        if let lat = JSONUtil.double(first, ["lat"]), lat != 0 { st.lat = lat }
        if let lng = JSONUtil.double(first, ["lng"]), lng != 0 { st.lng = lng }
        if let phy = JSONUtil.text(first, ["physicalStId"]), !phy.isEmpty { st.physicalId = phy }
        let dist = intVal(first, ["distance"], default: -1)
        if dist >= 0 { st.distanceMeters = dist }
        return BusStationBoard(station: st, lines: dedupeBoards(allBoards), platformCount: entries.count)
    }
}
