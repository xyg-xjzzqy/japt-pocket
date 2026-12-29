import Foundation

/// 统一错误语义（对应 Android 端 core/error/AppError）。
enum AppError: Error, LocalizedError, Equatable {
    case network(String)
    case server(Int, String)
    case badCredentials(String)
    case captchaRequired(String)
    case otpRequired(String)
    case reLogin(String)
    case parse(String)
    case business(String)
    case outcomeUnknown(String)

    var message: String {
        switch self {
        case .network(let m): return m
        case .server(_, let m): return m
        case .badCredentials(let m): return m
        case .captchaRequired(let m): return m
        case .otpRequired(let m): return m
        case .reLogin(let m): return m
        case .parse(let m): return m
        case .business(let m): return m
        case .outcomeUnknown(let m): return m
        }
    }

    var errorDescription: String? { message }

    var isReLogin: Bool {
        if case .reLogin = self { return true }
        return false
    }

    var isCaptcha: Bool {
        if case .captchaRequired = self { return true }
        return false
    }

    /// 把任意 Error 归一成用户可读文案。
    static func userMessage(_ error: Error) -> String {
        if let e = error as? AppError { return e.message }
        return (error as NSError).localizedDescription
    }
}
