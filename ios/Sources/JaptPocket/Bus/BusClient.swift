import Foundation
import CryptoKit

/// 公交查询客户端（完全对齐 Android 端 `data/bus/BusRepository.kt`，只读公众查询，无 Cookie）。
final class BusClient {
    static let shared = BusClient()

    private let base = "https://web.chelaile.net.cn"
    private let ua = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private let anonymousId: String
    private let session: URLSession

    private init() {
        let hex = UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased()
        self.anonymousId = "browser_" + String(hex.prefix(20))
        let cfg = URLSessionConfiguration.ephemeral
        cfg.httpShouldSetCookies = false
        cfg.httpCookieAcceptPolicy = .never
        cfg.timeoutIntervalForRequest = 20
        cfg.timeoutIntervalForResource = 25
        self.session = URLSession(configuration: cfg)
    }

    // MARK: - Params & Signing

    private func appParams(cityId: String, lat: Double = 0, lng: Double = 0) -> [(String, String)] {
        [
            ("s", "android"), ("v", "7.6.8"), ("vc", "436"), ("src", "android"), ("sign", "1"),
            ("userId", anonymousId), ("h5Id", anonymousId), ("cityId", cityId),
            ("geo_lat", "\(lat)"), ("geo_lng", "\(lng)"), ("lat", "\(lat)"), ("lng", "\(lng)"),
            ("gpstype", "wgs"),
        ]
    }

    private func h5Params(cityId: String, lat: Double = 0, lng: Double = 0) -> [(String, String)] {
        [
            ("s", "h5"), ("v", "9.1.2"), ("vc", "1"), ("src", "wechat_shaoguan"), ("sign", "1"),
            ("userId", anonymousId), ("h5Id", anonymousId), ("cityId", cityId),
            ("geo_lat", "\(lat)"), ("geo_lng", "\(lng)"), ("lat", "\(lat)"), ("lng", "\(lng)"),
            ("gpstype", "wgs"),
        ]
    }

    private func nearbyParams(cityId: String, lat: Double, lng: Double) -> [(String, String)] {
        appParams(cityId: cityId, lat: lat, lng: lng) + [("cityState", "2")]
    }

    private func lineDetailParams(cityId: String, line: BusLine, lat: Double, lng: Double) -> [(String, String)] {
        let signed: [(String, String)] = [
            ("lineId", line.id),
            ("lineName", line.name),
            ("direction", "\(max(0, line.direction))"),
            ("stationName", ""),
            ("nextStationName", ""),
            ("lineNo", line.name),
            ("targetOrder", "0"),
        ]
        let signText = signed.filter { !$0.1.isEmpty }.map { "\($0.0)=\($0.1)" }.joined(separator: "&")
        let digest = Insecure.MD5.hash(data: Data((signText + "qwihrnbtmj").utf8))
        let cryptoSign = digest.map { String(format: "%02x", $0) }.joined()
        return h5Params(cityId: cityId, lat: lat, lng: lng) + signed + [("cryptoSign", cryptoSign)]
    }

    private func getText(_ path: String, params: [(String, String)]) async throws -> String {
        var comps = URLComponents(string: base + path)!
        comps.queryItems = params.map { URLQueryItem(name: $0.0, value: $0.1) }
        guard let url = comps.url else { throw AppError.network("无效的公交请求地址") }

        var lastErr: Error?
        for attempt in 0..<2 {
            var req = URLRequest(url: url)
            req.httpMethod = "GET"
            req.setValue("application/json, text/plain, */*", forHTTPHeaderField: "Accept")
            req.setValue(base + "/", forHTTPHeaderField: "Referer")
            req.setValue(ua, forHTTPHeaderField: "User-Agent")
            if attempt > 0 { req.setValue("close", forHTTPHeaderField: "Connection") }
            do {
                let (data, resp) = try await session.data(for: req)
                if let http = resp as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
                    throw AppError.network("公交服务返回异常（HTTP \(http.statusCode)）")
                }
                let text = HTTP.text(data)
                if text.trimmed.isEmpty { throw AppError.parse("公交服务返回空响应") }
                return text
            } catch let e as AppError {
                throw e
            } catch {
                lastErr = error
                if attempt == 0 { try? await Task.sleep(nanoseconds: 160_000_000) }
            }
        }
        throw AppError.network("公交查询网络异常：\(lastErr?.localizedDescription ?? "请稍后重试")")
    }

    // MARK: - APIs

    func loadCities() async throws -> [BusCity] {
        let raw = try await getText("/cdatasource/citylist", params: [
            ("type", "all"), ("s", "android"), ("v", "3.80.0"), ("src", "webapp_default"),
        ])
        return try BusParser.parseCities(raw)
    }

    func loadLines(cityId: String) async throws -> [BusLine] {
        let raw = try await getText("/api/bus/cityLineList", params: appParams(cityId: cityId))
        return try BusParser.parseCityLines(raw)
    }

    func loadStops(cityId: String, lineId: String) async throws -> [BusStop] {
        let raw = try await getText("/api/bus/line!lineRoute.action", params: appParams(cityId: cityId) + [("lineId", lineId)])
        return try BusParser.parseStops(raw)
    }

    func searchPlaces(cityId: String, query: String) async throws -> BusSearchResult {
        let q = query.trimmed
        guard !q.isEmpty else { return BusSearchResult() }
        let raw = try await getText("/api/bus/query!encryptedNSearch.action", params: h5Params(cityId: cityId) + [("key", q)])
        return try BusParser.parsePlaceSearch(raw)
    }

    func loadNearby(cityId: String, lat: Double, lng: Double) async throws -> [BusNeighbourhood] {
        let pt = GeoPoint(latitude: lat, longitude: lng)
        guard pt.isValid else { return [] }
        async let phyTask: [BusStation] = {
            (try? await self.getText("/api/bus/stop!nearPhysicalStns.action", params: self.nearbyParams(cityId: cityId, lat: lat, lng: lng)))
                .flatMap { try? BusParser.parseNearbyStations($0) } ?? []
        }()
        let linesRaw = try await getText("/api/bus/stop!nearlines.action", params: nearbyParams(cityId: cityId, lat: lat, lng: lng))
        let groups = try BusParser.parseNeighbourhoods(linesRaw)
        let phyList = await phyTask

        var bestPhy: [String: BusStation] = [:]
        for p in phyList {
            if let old = bestPhy[p.id] {
                if p.distanceMeters >= 0 && (old.distanceMeters < 0 || p.distanceMeters < old.distanceMeters) {
                    bestPhy[p.id] = p
                }
            } else {
                bestPhy[p.id] = p
            }
        }

        var merged: [BusNeighbourhood] = groups.map { g in
            var copy = g
            if let phy = bestPhy[g.station.id] {
                if phy.lat != 0 { copy.station.lat = phy.lat }
                if phy.lng != 0 { copy.station.lng = phy.lng }
                if !phy.physicalId.isEmpty { copy.station.physicalId = phy.physicalId }
                if phy.distanceMeters >= 0 {
                    copy.station.distanceMeters = phy.distanceMeters
                    copy.distanceMeters = phy.distanceMeters
                }
            }
            return copy
        }
        merged.sort { a, b in
            let da = a.station.distanceMeters
            let db = b.station.distanceMeters
            if da >= 0 && db >= 0 && da != db { return da < db }
            if (da >= 0) != (db >= 0) { return da >= 0 }
            return a.lines.count > b.lines.count
        }
        return merged
    }

    func loadStationBoard(cityId: String, station: BusStation) async throws -> BusStationBoard? {
        if !station.physicalId.isEmpty {
            let raw = try await getText(
                "/api/bus/stop!encryptedPhyStnDetail.action",
                params: h5Params(cityId: cityId, lat: station.lat, lng: station.lng) + [
                    ("physicalStId", station.physicalId), ("stnName", station.name),
                ]
            )
            if let board = try BusParser.parseStationBoard(raw, station: station) {
                return board
            }
        }
        let pt = GeoPoint(latitude: station.lat, longitude: station.lng)
        guard pt.isValid else { return nil }
        let raw = try await getText("/api/bus/stop!nearlines.action", params: nearbyParams(cityId: cityId, lat: station.lat, lng: station.lng))
        let groups = try BusParser.parseNeighbourhoods(raw)
        if let g = groups.first(where: { $0.station.id == station.id }) {
            var st = g.station
            if st.lat == 0 { st.lat = station.lat }
            if st.lng == 0 { st.lng = station.lng }
            if st.physicalId.isEmpty { st.physicalId = station.physicalId }
            return BusStationBoard(station: st, lines: g.lines, platformCount: 1)
        }
        return nil
    }

    func loadLineDetail(cityId: String, line: BusLine, lat: Double = 0, lng: Double = 0) async throws -> BusLineDetail? {
        let raw = try await getText("/api/bus/line!encryptedLineDetail.action", params: lineDetailParams(cityId: cityId, line: line, lat: lat, lng: lng))
        guard let staticDetail = try BusParser.parseLineDetail(raw) else { return nil }
        if !staticDetail.vehicles.isEmpty { return staticDetail }
        let dynParams = appParams(cityId: cityId, lat: lat, lng: lng) + [
            ("lineId", line.id), ("lineName", line.name), ("direction", "\(max(0, line.direction))"), ("targetOrder", "0"),
        ]
        let dyn = (try? await getText("/api/bus/line!timeTable.action", params: dynParams)).flatMap { try? BusParser.parseLineDetail($0) }
        return BusParser.mergeDynamic(staticDetail: staticDetail, dynamicDetail: dyn)
    }
}
