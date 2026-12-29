import Foundation

/// 轻量 HTTP 封装：基于 URLSession + 共享 HTTPCookieStorage（正方教务会话 Cookie 由系统自动维护）。
enum HTTP {

    static let session: URLSession = {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 20
        config.timeoutIntervalForResource = 45
        config.httpShouldSetCookies = true
        config.httpCookieStorage = HTTPCookieStorage.shared
        config.httpCookieAcceptPolicy = .always
        config.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        config.urlCache = nil
        config.waitsForConnectivity = false
        return URLSession(configuration: config)
    }()

    static func formBody(_ pairs: [(String, String)]) -> Data {
        let allowed = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~")
        func enc(_ s: String) -> String {
            s.addingPercentEncoding(withAllowedCharacters: allowed) ?? s
        }
        return Data(pairs.map { "\(enc($0.0))=\(enc($0.1))" }.joined(separator: "&").utf8)
    }

    static func request(_ url: URL, method: String = "GET", headers: [String: String] = [:], body: Data? = nil) -> URLRequest {
        var req = URLRequest(url: url)
        req.httpMethod = method
        req.httpBody = body
        for (k, v) in headers { req.setValue(v, forHTTPHeaderField: k) }
        return req
    }

    /// 发送请求；自动跟随重定向，自动保存/携带 Cookie。
    /// - Returns: (HTTP 状态码, 响应体, 最终 URL)
    static func send(_ req: URLRequest) async throws -> (Int, Data, URL?) {
        do {
            let (data, response) = try await session.data(for: req)
            let http = response as? HTTPURLResponse
            let code = http?.statusCode ?? 0
            let finalURL = response.url ?? req.url
            return (code, data, finalURL)
        } catch let e as URLError {
            throw AppError.network(networkReason(e))
        } catch {
            throw AppError.network("网络请求失败，请稍后重试")
        }
    }

    static func networkReason(_ e: URLError) -> String {
        switch e.code {
        case .notConnectedToInternet, .networkConnectionLost: return "网络已断开，请检查网络连接"
        case .timedOut: return "连接超时，请稍后重试"
        case .cannotFindHost, .dnsLookupFailed: return "无法解析学校服务器域名，请检查网络"
        case .secureConnectionFailed, .serverCertificateUntrusted, .serverCertificateHasBadDate,
             .serverCertificateNotYetValid, .serverCertificateHasUnknownRoot:
            return "无法建立安全连接，请检查网络环境"
        default: return "网络请求失败，请检查网络后重试"
        }
    }

    static func text(_ data: Data) -> String {
        if let utf8 = String(data: data, encoding: .utf8) { return utf8 }
        let gb18030 = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue)))
        if let gb = String(data: data, encoding: gb18030) { return gb }
        return String(decoding: data, as: UTF8.self)
    }

    /// 清除某个域名（含子域）在学校系统里留下的所有 Cookie。
    static func clearCookies(domain: String) {
        guard let store = HTTPCookieStorage.shared.cookies else { return }
        let target = domain.lowercased()
        for c in store {
            let d = c.domain.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
            if d == target || d.hasSuffix("." + target) {
                HTTPCookieStorage.shared.deleteCookie(c)
            }
        }
    }
}
