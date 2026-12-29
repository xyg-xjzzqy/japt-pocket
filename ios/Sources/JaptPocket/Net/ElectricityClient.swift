import Foundation

/// 完美校园「智能水电」免登录查询客户端（对齐 Android 端 ElectricityRepository 的 querySwaeAllBoundMeters / queryViaSwaeIndex）：
/// 1) `getbindroom`（account = 学号）→ 返回该学号在完美校园「智能水电」中绑定的宿舍电表（含空调等分表）；
/// 2) `h5_getstuindexpage`（roomverify + account + timestamp）→ 返回该房间电表读数、近 7 天日耗电、同宿舍预付费水表。
/// 两步使用同一个临时 Cookie 会话（acw_tc / SERVERID）。
final class ElectricityClient {
    static let shared = ElectricityClient()
    static let elecURL = "https://xqh5.17wanxiao.com/smartWaterAndElectricityService/SWAEServlet"
    static let userAgent = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/127.0.0.0 Mobile Safari/537.36 Wanxiao/5.8.6"

    private let session: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 15
        cfg.timeoutIntervalForResource = 40
        cfg.httpShouldSetCookies = true
        cfg.httpCookieAcceptPolicy = .always
        cfg.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        cfg.urlCache = nil
        cfg.waitsForConnectivity = false
        return URLSession(configuration: cfg)
    }()

    private init() {}

    private func swaePost(url: URL, errPrefix: String) async throws -> String {
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("com.newcapec.mobile.ncp", forHTTPHeaderField: "X-Requested-With")
        req.setValue("https://xqh5.17wanxiao.com/userwaterelecmini/index.html", forHTTPHeaderField: "Referer")
        req.setValue("https://xqh5.17wanxiao.com", forHTTPHeaderField: "Origin")
        req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        req.httpBody = Data()
        let data: Data
        let resp: URLResponse
        do {
            (data, resp) = try await session.data(for: req)
        } catch let e as URLError {
            if e.code == .timedOut { throw AppError.network("\(errPrefix)：连接完美校园服务超时，请稍后重试") }
            throw AppError.network("\(errPrefix)：无法连接完美校园服务，请检查网络后重试")
        } catch {
            throw AppError.network("\(errPrefix)：无法连接完美校园服务，请检查网络后重试")
        }
        guard let http = resp as? HTTPURLResponse else { throw AppError.parse("\(errPrefix)：返回非 HTTP 响应") }
        if !(200..<300).contains(http.statusCode) { throw AppError.server(http.statusCode, "\(errPrefix)（HTTP \(http.statusCode)）") }
        return String(data: data, encoding: .utf8) ?? String(decoding: data, as: UTF8.self)
    }

    private func buildURL(_ items: [(String, String)]) -> URL {
        var comps = URLComponents(string: Self.elecURL)!
        comps.queryItems = items.map { URLQueryItem(name: $0.0, value: $0.1) }
        return comps.url ?? URL(string: Self.elecURL)!
    }

    private func jsonParam(_ dict: [(String, Any)]) -> String {
        var obj: [String: Any] = [:]
        for (k, v) in dict { obj[k] = v }
        guard let data = try? JSONSerialization.data(withJSONObject: obj, options: []),
              let s = String(data: data, encoding: .utf8) else { return "{}" }
        return s
    }

    private static func timestampNow() -> String {
        let fmt = DateFormatter()
        fmt.locale = Locale(identifier: "en_US_POSIX")
        fmt.timeZone = CampusTime.zone
        fmt.dateFormat = "yyyyMMddHHmmss"
        return fmt.string(from: Date()) + "000"
    }

    /// 第一步：查询学号绑定的全部宿舍电表（getbindroom）。
    func fetchBoundRooms(schoolCode: String, account: String) async throws -> [BoundDormMeter] {
        let param = jsonParam([("cmd", "getbindroom"), ("account", account.trimmed)])
        let url = buildURL([
            ("param", param),
            ("customercode", schoolCode.trimmed),
            ("method", "getbindroom"),
        ])
        let raw = try await swaePost(url: url, errPrefix: "智能水电查询绑定房间失败")
        return try ElectricityParse.parseGetBindRoomResponse(raw)
    }

    /// 第二步：查询单个房间的电表读数 / 近 7 天日耗电 / 同宿舍水表（h5_getstuindexpage）。
    func fetchRoomIndex(schoolCode: String, roomVerify: String, account: String, fallbackName: String) async throws -> ElectricityParse.SwaeIndexResult {
        let param = jsonParam([
            ("cmd", "h5_getstuindexpage"),
            ("roomverify", roomVerify.trimmed),
            ("account", account.trimmed),
            ("timestamp", Self.timestampNow()),
        ])
        let url = buildURL([
            ("param", param),
            ("customercode", schoolCode.trimmed),
            ("method", "h5_getstuindexpage"),
            ("command", "JBSWaterElecService"),
        ])
        let raw = try await swaePost(url: url, errPrefix: "智能水电详情请求失败")
        return try ElectricityParse.parseSwaeIndexResult(raw, fallbackName: fallbackName)
    }
}
