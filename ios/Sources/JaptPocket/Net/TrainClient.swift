import Foundation

/// 12306 公众余票查询（只读，不登录 12306、不保存乘客信息、不发起下单）。
/// 独立的匿名 URLSession 只保存 12306 初始化页下发的会话 Cookie；查询路径从初始化页动态发现，
/// 若会话或路径失效（响应结构异常）会重建匿名会话后有限重试一次。与 Android 端 TrainTicketRepository 对齐。
actor TrainClient {
    static let shared = TrainClient()

    nonisolated static let stations: [TrainStation] = TrainTicketParser.parseStationIndex(TrainStationData.tsv)
    nonisolated static let stationNames: [String: String] = Dictionary(
        uniqueKeysWithValues: stations.map { ($0.telecode, $0.name) }
    )

    private let host = "kyfw.12306.cn"
    private var session: URLSession
    private var queryPath: String?

    private init() {
        session = TrainClient.makeSession()
    }

    private static func makeSession() -> URLSession {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 15
        config.timeoutIntervalForResource = 30
        config.httpShouldSetCookies = true
        config.httpCookieAcceptPolicy = .always
        config.httpAdditionalHeaders = [
            "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
        ]
        config.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        config.urlCache = nil
        config.waitsForConnectivity = false
        return URLSession(configuration: config)
    }

    private func resetSession() {
        session.invalidateAndCancel()
        session = TrainClient.makeSession()
        queryPath = nil
    }

    /// 查询指定日期（yyyy-MM-dd）的余票。
    func search(dateString: String, from: TrainStation, to: TrainStation, studentTicket: Bool) async throws -> [TrainTicket] {
        var attempts = 0
        while attempts < 2 {
            attempts += 1
            do {
                let path = try await ensureQueryPath(forceRefresh: attempts > 1)
                var comps = URLComponents()
                comps.scheme = "https"
                comps.host = host
                comps.path = "/otn/" + path
                comps.queryItems = [
                    URLQueryItem(name: "leftTicketDTO.train_date", value: dateString),
                    URLQueryItem(name: "leftTicketDTO.from_station", value: from.telecode),
                    URLQueryItem(name: "leftTicketDTO.to_station", value: to.telecode),
                    URLQueryItem(name: "purpose_codes", value: studentTicket ? "0X00" : "ADULT"),
                ]
                guard let url = comps.url else { throw TrainQueryError.user("车票查询地址无效，请稍后重试") }
                let (data, http) = try await send(url, headers: [
                    "Accept": "application/json, text/javascript, */*; q=0.01",
                    "Referer": "https://\(host)/otn/leftTicket/init?linktypeid=dc",
                    "X-Requested-With": "XMLHttpRequest",
                ])
                guard (200..<300).contains(http.statusCode) else {
                    throw TrainQueryError.user("铁路12306暂时无响应（\(http.statusCode)），请稍后重试")
                }
                let text = String(data: data, encoding: .utf8) ?? ""
                return try TrainTicketParser.parseTickets(text, stationNames: TrainClient.stationNames)
            } catch let e as TrainQueryError {
                if case .format = e {
                    // 网页错误页、status=false 或接口改版：丢弃匿名会话和旧路径后再试一次。
                    resetSession()
                    continue
                }
                throw e
            } catch {
                throw mapNetwork(error)
            }
        }
        throw TrainQueryError.user("12306 未返回可查询的车次，请检查出发日期、站点后重试")
    }

    private func ensureQueryPath(forceRefresh: Bool) async throws -> String {
        if !forceRefresh, let cached = queryPath { return cached }
        if forceRefresh { resetSession() }
        guard let url = URL(string: "https://\(host)/otn/leftTicket/init?linktypeid=dc") else {
            throw TrainQueryError.user("车票查询地址无效，请稍后重试")
        }
        let (data, http) = try await send(url, headers: [
            "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Referer": "https://\(host)/",
        ])
        guard (200..<300).contains(http.statusCode) else {
            throw TrainQueryError.user("铁路12306暂时无响应（\(http.statusCode)），请稍后重试")
        }
        let html = String(data: data, encoding: .utf8) ?? ""
        guard let discovered = TrainTicketParser.parseInitQueryPath(html) else {
            throw TrainQueryError.format("unable to discover query path")
        }
        queryPath = discovered
        return discovered
    }

    private func send(_ url: URL, headers: [String: String]) async throws -> (Data, HTTPURLResponse) {
        var req = URLRequest(url: url)
        req.timeoutInterval = 15
        for (k, v) in headers { req.setValue(v, forHTTPHeaderField: k) }
        do {
            let (data, response) = try await session.data(for: req)
            guard let http = response as? HTTPURLResponse else {
                throw TrainQueryError.user("铁路12306返回异常，请稍后重试")
            }
            return (data, http)
        } catch let e as TrainQueryError {
            throw e
        } catch let e as URLError {
            if e.code == .timedOut { throw TrainQueryError.user("连接铁路12306超时，请稍后重试") }
            throw TrainQueryError.user("连接铁路12306失败，请检查网络后重试")
        } catch {
            throw TrainQueryError.user("连接铁路12306失败，请检查网络后重试")
        }
    }

    private func mapNetwork(_ error: Error) -> TrainQueryError {
        if let e = error as? TrainQueryError { return e }
        return TrainQueryError.user("连接铁路12306失败，请检查网络后重试")
    }
}
