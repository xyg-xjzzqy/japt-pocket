import Foundation
import CoreFoundation

/// 宽松 JSON 读取工具（对应 Android 端 core/json/JsonTree.kt）。
/// 正方教务接口字段大小写/类型混杂（数字或字符串），这里统一转成文本。
enum JSONUtil {

    static func parse(_ data: Data) -> Any? {
        (try? JSONSerialization.jsonObject(with: data, options: [.fragmentsAllowed]))
    }

    static func parse(_ string: String) -> Any? {
        guard let d = string.data(using: .utf8) else { return nil }
        return parse(d)
    }

    /// 把 JSON 标量转成文本；空串/NSNull 返回 nil。
    static func stringValue(_ any: Any?) -> String? {
        guard let any = any, !(any is NSNull) else { return nil }
        if let s = any as? String {
            let t = s.trimmingCharacters(in: .whitespacesAndNewlines)
            return t.isEmpty ? nil : t
        }
        if let n = any as? NSNumber {
            if CFGetTypeID(n) == CFBooleanGetTypeID() {
                return n.boolValue ? "true" : "false"
            }
            let d = n.doubleValue
            if d.isFinite, d == d.rounded(), abs(d) < 1e15 {
                return String(Int64(d))
            }
            return n.stringValue
        }
        return nil
    }

    /// 任意 JSON 值 → 展示文本（用于成绩 extra 字段）。
    static func displayValue(_ any: Any?) -> String {
        guard let any = any, !(any is NSNull) else { return "" }
        if let arr = any as? [Any] {
            return arr.map { displayValue($0) }.filter { !$0.isEmpty }.joined(separator: "、")
        }
        if let dict = any as? [String: Any] {
            return dict.keys.sorted().compactMap { k -> String? in
                let v = displayValue(dict[k])
                return v.isEmpty ? nil : "\(k)=\(v)"
            }.joined(separator: "、")
        }
        return stringValue(any) ?? ""
    }

    static func dict(_ any: Any?) -> [String: Any]? { any as? [String: Any] }
    static func array(_ any: Any?) -> [Any]? { any as? [Any] }

    /// 依次尝试多个 key，返回第一个非空文本。
    static func text(_ obj: [String: Any], _ keys: [String]) -> String? {
        for k in keys {
            if let v = stringValue(obj[k]) { return v }
        }
        return nil
    }

    static func hasAny(_ obj: [String: Any], _ keys: [String]) -> Bool {
        for k in keys {
            guard let v = obj[k], !(v is NSNull) else { continue }
            if let s = v as? String {
                if !s.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return true }
            } else {
                return true
            }
        }
        return false
    }

    static func double(_ obj: [String: Any], _ keys: [String]) -> Double? {
        for k in keys {
            if let v = obj[k], !(v is NSNull) {
                if let n = v as? NSNumber { return n.doubleValue }
                if let s = v as? String, let d = Double(s.trimmingCharacters(in: .whitespaces)), d.isFinite { return d }
            }
        }
        return nil
    }

    /// 递归拾取“看起来像业务行”的对象数组（与 Kotlin JsonTree.pickRows 相同语义）。
    static func pickRows(_ root: Any, match: ([String: Any]) -> Bool) -> [[String: Any]] {
        var out: [[String: Any]] = []
        func walk(_ node: Any) {
            if let dict = node as? [String: Any] {
                for (_, v) in dict { walk(v) }
            } else if let arr = node as? [Any] {
                let objects = arr.compactMap { $0 as? [String: Any] }
                if !objects.isEmpty, objects.contains(where: match) {
                    out.append(contentsOf: objects)
                }
                for o in objects { walk(o) }
            }
        }
        walk(root)
        return out
    }
}

// MARK: - JSON 便捷读取

extension Dictionary where Key == String, Value == Any {
    func zStr(_ key: String) -> String? {
        guard let v = self[key], !(v is NSNull) else { return nil }
        if let s = v as? String {
            let t = s.trimmed
            return t.isEmpty ? nil : t
        }
        if let b = v as? Bool { return b ? "true" : "false" }
        if let i = v as? Int { return String(i) }
        if let n = v as? NSNumber { return n.stringValue }
        return nil
    }

    func zInt(_ key: String) -> Int? {
        guard let v = self[key], !(v is NSNull) else { return nil }
        if let i = v as? Int { return i }
        if let b = v as? Bool { return b ? 1 : 0 }
        if let n = v as? NSNumber { return n.intValue }
        if let s = v as? String { return Int(s.trimmed) }
        return nil
    }

    func zDbl(_ key: String) -> Double? {
        guard let v = self[key], !(v is NSNull) else { return nil }
        if let d = v as? Double { return d }
        if let i = v as? Int { return Double(i) }
        if let n = v as? NSNumber { return n.doubleValue }
        if let s = v as? String { return Double(s.trimmed) }
        return nil
    }

    func zBool(_ key: String) -> Bool? {
        guard let v = self[key], !(v is NSNull) else { return nil }
        if let b = v as? Bool { return b }
        if let i = v as? Int { return i != 0 }
        if let n = v as? NSNumber {
            if CFGetTypeID(n) == CFBooleanGetTypeID() { return n.boolValue }
            return n.intValue != 0
        }
        if let s = v as? String {
            switch s.trimmed.lowercased() {
            case "true", "1": return true
            case "false", "0": return false
            default: return nil
            }
        }
        return nil
    }
}
