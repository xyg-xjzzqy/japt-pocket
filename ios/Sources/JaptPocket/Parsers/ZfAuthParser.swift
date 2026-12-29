import Foundation

/// 正方教务登录落点判定（对齐 Android 端 ZfAuthParser 的已登录判定部分）。
enum ZfAuthParser {
    static func isAuthenticatedLanding(finalUrl: String, html: String) -> Bool {
        if finalUrl.localizedCaseInsensitiveContains(SchoolConfig.zfHomeMark) { return true }
        if finalUrl.localizedCaseInsensitiveContains(SchoolConfig.zfLocalLoginMark) { return false }
        if !finalUrl.localizedCaseInsensitiveContains("/jwglxt/") { return false }
        let hasLoginForm = html.range(of: "<input\\b[^>]*name\\s*=\\s*[\"']yhm[\"']", options: [.regularExpression, .caseInsensitive]) != nil
        return !hasLoginForm
    }
}
