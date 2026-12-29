import Foundation
import CoreFoundation

/// 严格校验结果：只有响应是合法 JSON 且含可识别数据容器时才返回 data；
/// failure 表示空白/非 JSON/业务失败/结构异常，调用方不得覆盖已有缓存。
enum RowsResult<T> {
    case data(T)
    case failure(String)
}

/// 正方各类接口共用的“失败响应”识别与数据容器判断（与 Android 端 ZfResponseChecks 一致）。
enum ZfResponseChecks {
    static let okCodes: Set<String> = ["0", "200", "success", "ok", "true", "0000"]
    static let failWords: Set<String> = ["false", "fail", "failed", "error", "err"]
    static let totalKeys: Set<String> = ["totalResult", "totalCount", "total", "recordsTotal", "totalNum", "totalRows", "count"]
    static let rowContainerKeys: Set<String> = [
        "rows", "items", "data", "list", "records", "datas",
        "kbList", "sjkList", "cjList", "kcList", "xscjList", "resultList", "aaData",
    ]
    static let domainRowMarkerKeys: Set<String> = [
        "kcmc", "KCMC", "kcmc_name", "coursename", "COURSENAME",
        "cdmc", "CDMC", "cd_id", "CD_ID",
        "kssj", "KSSJ", "ksmc", "KSMC",
        "bfzcj", "zpcj", "jxb_id", "JXB_ID",
    ]
    private static let permissionDeniedTokens = ["没有访问权限", "无访问权限", "无功能权限", "无权访问", "未授权"]

    static func isPermissionDeniedMessage(_ message: String) -> Bool {
        permissionDeniedTokens.contains { message.localizedCaseInsensitiveContains($0) }
    }

    static func businessFailure(_ root: Any, hasRows: Bool) -> String? {
        if !(root is [String: Any]) && !(root is [Any]) {
            if root is NSNull { return nil }
            if let s = root as? String {
                let t = s.trimmed
                if !t.isEmpty && !t.hasPrefix("{") && !t.hasPrefix("[") && !t.hasPrefix("<") { return t }
                return nil
            }
            if let n = root as? NSNumber, CFGetTypeID(n) == CFBooleanGetTypeID(), !n.boolValue {
                return "教务接口返回失败"
            }
            return nil
        }
        guard let obj = root as? [String: Any] else { return nil }
        let msg = JSONUtil.text(obj, ["message", "msg", "error", "errmsg", "errMsg", "errorMessage", "error_message", "errorMsg"])
            .map { $0.trimmed }.flatMap { $0.isEmpty ? nil : $0 }
        if let s = JSONUtil.stringValue(obj["success"])?.lowercased(), failWords.contains(s) { return msg ?? "教务接口返回失败" }
        if let s = JSONUtil.stringValue(obj["flag"])?.lowercased(), failWords.contains(s) { return msg ?? "教务接口返回失败" }
        if let s = JSONUtil.text(obj, ["status", "result"])?.lowercased(), failWords.contains(s) { return msg ?? "教务接口返回失败" }
        if let code = JSONUtil.text(obj, ["code", "status_code", "statusCode", "errcode", "errorCode", "error_code"]) {
            if !hasRows && !okCodes.contains(code.lowercased()) {
                return msg ?? "教务接口返回错误（code=\(code)）"
            }
        }
        return nil
    }

    static func hasAnyArray(_ root: Any) -> Bool {
        if root is [Any] { return true }
        guard let dict = root as? [String: Any] else { return false }
        for (key, value) in dict {
            if rowContainerKeys.contains(key), value is [Any] { return true }
            if let child = value as? [String: Any], hasAnyArray(child) { return true }
        }
        return false
    }

    static func hasRecognizedDomainRow(_ root: Any) -> Bool {
        if let arr = root as? [Any] {
            return arr.contains { elem in
                guard let obj = elem as? [String: Any] else { return false }
                return obj.contains { (k, v) in
                    domainRowMarkerKeys.contains(k) && JSONUtil.stringValue(v) != nil
                }
            }
        }
        if let dict = root as? [String: Any] {
            for (_, child) in dict {
                if child is [Any] || child is [String: Any], hasRecognizedDomainRow(child) { return true }
            }
        }
        return false
    }

    static func totalIsZero(_ root: Any) -> Bool {
        guard let dict = root as? [String: Any] else { return false }
        var hasZeroTotal = false
        for (k, v) in dict {
            if totalKeys.contains(k) {
                if let s = JSONUtil.stringValue(v), let d = Double(s), d == 0.0 { hasZeroTotal = true }
            } else if let child = v as? [String: Any], totalIsZero(child) {
                hasZeroTotal = true
            }
        }
        if hasZeroTotal { return true }
        let totalPageZero = JSONUtil.stringValue(dict["totalPage"]).flatMap { Double($0) } == 0.0
        let currentResultZero = JSONUtil.stringValue(dict["currentResult"]).flatMap { Double($0) } == 0.0
        let hasNullContainer = rowContainerKeys.contains { dict[$0] is NSNull }
        return totalPageZero && (currentResultZero || hasNullContainer)
    }

    static func collectRowObjects(_ node: Any) -> [[String: Any]] {
        if let arr = node as? [Any] {
            return arr.compactMap { $0 as? [String: Any] }
        }
        guard let dict = node as? [String: Any] else { return [] }
        var out: [[String: Any]] = []
        for (key, value) in dict {
            if rowContainerKeys.contains(key), let arr = value as? [Any] {
                out.append(contentsOf: arr.compactMap { $0 as? [String: Any] })
                continue
            }
            if value is [String: Any] || value is [Any] {
                out.append(contentsOf: collectRowObjects(value))
            }
        }
        return out
    }
}
