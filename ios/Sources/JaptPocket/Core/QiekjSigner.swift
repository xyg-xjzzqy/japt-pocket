import Foundation
import CryptoKit

/// 胖乖生活（企鹅科技 userapi.qiekj.com）请求签名与扫码解析工具（对齐 Android 端 data/qiekj/QiekjSigner.kt）。
enum QiekjSigner {
    static let baseURL = "https://userapi.qiekj.com"
    static let channel = "android_app"
    static let version = "1.151.1"
    static let phoneBrand = "Redmi"
    static let deviceId = "0000000000000000"
    static let userAgent = "QEUser/1.151.1 (com.qiekj.user; build:402; Android 14; userChannel:android_app; version:1.151.1) OkHttp/4.12.0"
    private static let appSecret = "nFU9pbG8YQoAe1kFh+E7eyrdlSLglwEJeA0wwHB1j5o="

    static func sha256Hex(_ raw: String) -> String {
        SHA256.hash(data: Data(raw.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    /// 标准接口 `sign` 请求头（SHA-256 小写十六进制）。
    static func signRequest(encodedPath: String, timestamp: String, token: String) -> String {
        let normPath = encodedPath.hasPrefix("/") ? encodedPath : "/" + encodedPath
        let raw = "appSecret=\(appSecret)&channel=\(channel)&timestamp=\(timestamp)&token=\(token)&version=\(version)&\(normPath)"
        return sha256Hex(raw)
    }

    /// 控设备与下单接口的 `orderRiskSign` 请求头（含末尾 version 与归一化路径）。
    static func signOrderRisk(encodedPath: String, categoryCode: String, imei: String, lat: String, lng: String, timestamp: String, token: String) -> String {
        let normPath = encodedPath.hasPrefix("/") ? encodedPath : "/" + encodedPath
        let raw = "appSecret=\(appSecret)&categoryCode=\(categoryCode)&channel=\(channel)&imei=\(imei)&lat=\(lat)&lng=\(lng)&timestamp=\(timestamp)&token=\(token)&version=\(version)&\(normPath)"
        return sha256Hex(raw)
    }

    /// 解析胖乖设备二维码 / 纯 SN / 跨机迁移码（qiekj-login:1|<token>）。
    /// 支持 URL 参数 NQT/SN/IMEI、嵌套 URL 编码的小程序码、企鹅/胖乖路径尾段、纯 SN 码。
    static func parseScanInput(_ raw: String) -> QiekjParsedScan {
        let s = raw.trimmed
        if s.isEmpty { return QiekjParsedScan() }
        if s.lowercased().hasPrefix("qiekj-login:1|") {
            let tk = String(s.dropFirst("qiekj-login:1|".count)).trimmed
            return QiekjParsedScan(loginToken: tk.isEmpty ? nil : tk)
        }

        func extractParam(_ source: String, _ name: String) -> String {
            let pattern = "(?i)(?:[?&#=]|^)\(NSRegularExpression.escapedPattern(for: name))=([^&#\\s]+)"
            guard let re = try? NSRegularExpression(pattern: pattern),
                  let m = re.firstMatch(in: source, options: [], range: NSRange(source.startIndex..., in: source)),
                  let r = Range(m.range(at: 1), in: source) else { return "" }
            let rawValue = String(source[r])
            let decoded = rawValue.removingPercentEncoding ?? rawValue
            return decoded.trimmed
        }

        func extractExplicit(_ source: String) -> QiekjParsedScan? {
            let nqt = extractParam(source, "NQT")
            let sn = extractParam(source, "SN")
            let imei = extractParam(source, "IMEI")
            if !nqt.isEmpty || !sn.isEmpty || !imei.isEmpty {
                return QiekjParsedScan(nqt: nqt, sn: sn, imei: imei, hasExplicitParams: true)
            }
            return nil
        }

        if let explicit = extractExplicit(s) { return explicit }
        // 兼容支付宝/微信聚合码中对内层链接做了一次 URL 编码的情况（如 query=NQT%3Dxxxx）
        if let decodedOnce = s.removingPercentEncoding, decodedOnce != s {
            if let explicit = extractExplicit(decodedOnce) { return explicit }
            if let decodedTwice = decodedOnce.removingPercentEncoding, decodedTwice != decodedOnce {
                if let explicit = extractExplicit(decodedTwice) { return explicit }
            }
        }
        if s.lowercased().hasPrefix("http") {
            var tail = s
            if let q = tail.firstIndex(of: "?") { tail = String(tail[..<q]) }
            if let h = tail.firstIndex(of: "#") { tail = String(tail[..<h]) }
            while tail.hasSuffix("/") { tail.removeLast() }
            if let slash = tail.lastIndex(of: "/") { tail = String(tail[tail.index(after: slash)...]) }
            tail = tail.trimmed
            let allowed = tail.allSatisfy { $0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" }
            if tail.count >= 6 && allowed {
                return QiekjParsedScan(sn: tail, fromUrlTail: true)
            }
            return QiekjParsedScan()
        }
        let copyAllowed = s.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-" || $0 == "_") }
        return (s.count >= 6 && copyAllowed) ? QiekjParsedScan(sn: s) : QiekjParsedScan()
    }
}
