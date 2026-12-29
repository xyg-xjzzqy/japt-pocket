import Foundation

// MARK: - 智慧门户：校内消息 / 统一待办 / 事务中心计数（对齐 Android 端 data/message）

struct PortalMessageItem: Codable, Hashable, Identifiable {
    var id: String
    var title: String
    var content: String = ""
    var sender: String = ""
    var typeName: String = ""
    var timeText: String = ""
    var isRead: Bool = false
    var url: String = ""
}

struct UnifiedTodoItem: Codable, Hashable, Identifiable {
    var id: String
    var title: String
    var sourceApp: String = ""
    var sender: String = ""
    var status: String = ""
    var timeText: String = ""
    var isRead: Bool = false
    var url: String = ""
    var processId: String = ""
}

struct AffairCounts: Codable, Equatable {
    var todo: Int? = nil
    var apply: Int? = nil
    var done: Int? = nil
    var hasAny: Bool { todo != nil || apply != nil || done != nil }
}

struct MessageCenterSnapshot: Codable {
    var messages: [PortalMessageItem] = []
    var todos: [UnifiedTodoItem] = []
    var affairCounts: AffairCounts = AffairCounts()
    var unreadCount: Int { messages.filter { !$0.isRead }.count }
}

/// 一次刷新的分区结果：成功的数据源合并进 snapshot，失败分区沿用上次缓存并单独报告错误。
struct MessageCenterRefreshOutcome {
    var snapshot: MessageCenterSnapshot? = nil
    var messagesError: String? = nil
    var todosError: String? = nil
    var countsError: String? = nil
    var allOk: Bool { messagesError == nil && todosError == nil && countsError == nil }
    var anySucceeded: Bool { snapshot != nil }
}

enum MessageCenterParser {

    // MARK: 业务失败判定

    /// 识别包在 HTTP/meta 成功外层的业务失败（data.success=false / 0，或 data 内 code/statusCode 非 0/200）；成功空列表不受影响。
    static func isExplicitBusinessFailure(_ data: Any?) -> Bool {
        guard let obj = data as? [String: Any] else { return false }
        func badFlag(_ v: Any?) -> Bool {
            guard let v = v, !(v is NSNull), let s = JSONUtil.stringValue(v) else { return false }
            let t = s.trimmed.lowercased()
            return t == "false" || t == "0"
        }
        if obj.keys.contains("success") && badFlag(obj["success"]) { return true }
        if let meta = obj["meta"] as? [String: Any], meta.keys.contains("success") && badFlag(meta["success"]) { return true }
        let metaDict = obj["meta"] as? [String: Any]
        let codeEl: Any? = obj["code"] ?? obj["statusCode"] ?? metaDict?["code"] ?? metaDict?["statusCode"]
        if let c = codeEl, !(c is NSNull) {
            let raw = JSONUtil.stringValue(c) ?? ""
            guard let n = Int(raw.trimmed) else { return true }
            if n != 0 && n != 200 { return true }
        }
        return false
    }

    // MARK: 通用 JSON 读取（对齐 JsonTree.pickRows / hasAny / textOf）

    private static func textOf(_ obj: [String: Any], _ keys: [String]) -> String? {
        for k in keys {
            if let v = obj[k], !(v is NSNull), let s = JSONUtil.stringValue(v), !s.isEmpty { return s }
        }
        return nil
    }

    private static func hasAny(_ obj: [String: Any], _ keys: [String]) -> Bool {
        for k in keys {
            guard let v = obj[k] else { continue }
            if v is NSNull { continue }
            if let s = JSONUtil.stringValue(v) { if !s.isEmpty { return true } } else { return true }
        }
        return false
    }

    /// 深度遍历所有对象数组：若数组内至少一个对象满足 match，则收集整个数组的对象，并继续递归其元素。
    static func pickRows(_ root: Any?, match: ([String: Any]) -> Bool) -> [[String: Any]] {
        var out: [[String: Any]] = []
        func walk(_ node: Any?) {
            guard let node = node, !(node is NSNull) else { return }
            if let d = node as? [String: Any] {
                for (_, v) in d { walk(v) }
            } else if let a = node as? [Any] {
                let objs = a.compactMap { $0 as? [String: Any] }
                if !objs.isEmpty && objs.contains(where: match) { out.append(contentsOf: objs) }
                for o in objs { walk(o) }
            }
        }
        walk(root)
        return out
    }

    /// Java/Kotlin String.hashCode()（用作无 id 条目的稳定回退标识）。
    static func javaHash(_ s: String) -> Int32 {
        var h: Int32 = 0
        for u in s.utf16 { h = h &* 31 &+ Int32(Int16(bitPattern: u)) }
        return h
    }

    // MARK: HTML 处理（对齐 ServiceHallParser.stripHtml / extractProcessId）

    static func stripHtml(_ raw: String) -> String {
        var s = raw
        if let re = try? NSRegularExpression(pattern: "<[^>]+>") {
            s = re.stringByReplacingMatches(in: s, range: NSRange(s.startIndex..., in: s), withTemplate: " ")
        }
        s = s.replacingOccurrences(of: "&nbsp;", with: " ")
        s = s.replacingOccurrences(of: "&amp;", with: "&")
        s = s.replacingOccurrences(of: "&lt;", with: "<")
        s = s.replacingOccurrences(of: "&gt;", with: ">")
        if let re = try? NSRegularExpression(pattern: "\\s+") {
            s = re.stringByReplacingMatches(in: s, range: NSRange(s.startIndex..., in: s), withTemplate: " ")
        }
        return s.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func extractProcessId(_ url: String) -> String {
        if url.isEmpty { return "" }
        let patterns = ["(?:processId|lcid|flowId)=([A-Za-z0-9_-]{8,80})", "/process/apply/([A-Za-z0-9_-]{8,80})"]
        for p in patterns {
            if let re = try? NSRegularExpression(pattern: p, options: [.caseInsensitive]),
               let m = re.firstMatch(in: url, range: NSRange(url.startIndex..., in: url)),
               let r = Range(m.range(at: 1), in: url) {
                return String(url[r])
            }
        }
        return ""
    }

    private static func prefix19(_ s: String) -> String { String(s.prefix(19)) }

    // MARK: 事务中心计数

    /// 解析 `queryTabItems?isCount=1` 的官方数组 `[{ "tabId": "todo", "count": 0 }, ...]`；只采用真实返回且非负的计数，缺失保持 nil。
    static func parseAffairCounts(_ data: Any?) -> AffairCounts? {
        var rows: [Any]? = nil
        if let arr = data as? [Any] { rows = arr }
        else if let obj = data as? [String: Any] {
            if let a = obj["data"] as? [Any] { rows = a }
            else if let a = obj["list"] as? [Any] { rows = a }
            else if let a = obj["records"] as? [Any] { rows = a }
        }
        guard let list = rows else { return nil }
        var todo: Int? = nil
        var apply: Int? = nil
        var done: Int? = nil
        for el in list {
            guard let o = el as? [String: Any] else { continue }
            guard let tabRaw = textOf(o, ["tabId", "tab", "type", "code", "name"]) else { continue }
            let tab = tabRaw.trimmed.lowercased()
            guard let countRaw = JSONUtil.stringValue(o["count"]), let n = Int(countRaw.trimmed), n >= 0 else { continue }
            switch tab {
            case "todo": todo = n
            case "apply": apply = n
            case "done": done = n
            default: break
            }
        }
        let counts = AffairCounts(todo: todo, apply: apply, done: done)
        return counts.hasAny ? counts : nil
    }

    // MARK: 消息列表

    static func parseMessages(_ data: Any?) -> [PortalMessageItem] {
        guard let data = data, !(data is NSNull) else { return [] }
        let rows = pickRows(data) { hasAny($0, ["messageTitle", "title", "messageContent", "content"]) }
        var seen = Set<String>()
        var out: [PortalMessageItem] = []
        for obj in rows {
            let title = (textOf(obj, ["messageTitle", "title", "subject"]) ?? "").trimmed
            let rawContent = textOf(obj, ["messageContent", "content", "summary", "body"]) ?? ""
            let cleanContent = stripHtml(rawContent)
            if title.isEmpty && cleanContent.isEmpty { continue }
            var id = textOf(obj, ["messageId", "id", "msgId"]) ?? ""
            if id.isEmpty { id = String(javaHash("\(title)_\(String(cleanContent.prefix(24)))")) }
            if !seen.insert(id).inserted { continue }
            let readRaw = (textOf(obj, ["readStatus", "isRead", "readFlag", "status"]) ?? "").lowercased()
            let isRead = ["1", "true", "read", "已读"].contains(readRaw)
            out.append(PortalMessageItem(
                id: id,
                title: title.isEmpty ? String(cleanContent.prefix(36)) : title,
                content: cleanContent,
                sender: textOf(obj, ["senderName", "sendUserName", "fromUserName", "sourceName", "deptName"]) ?? "",
                typeName: textOf(obj, ["messageTypeName", "typeName", "categoryName"]) ?? "",
                timeText: prefix19(textOf(obj, ["createTime", "sendTime", "publishTime", "updateTime"]) ?? ""),
                isRead: isRead,
                url: textOf(obj, ["messageUrl", "pcUrl", "mobileUrl", "url"]) ?? ""
            ))
        }
        return out
    }

    static func parseMessageDetail(_ data: Any?, fallback: PortalMessageItem) -> PortalMessageItem {
        guard let obj = data as? [String: Any] else { return fallback }
        let content = stripHtml(textOf(obj, ["messageContent", "content", "body", "detail"]) ?? "")
        let title = textOf(obj, ["messageTitle", "title", "subject"]) ?? ""
        let sender = textOf(obj, ["senderName", "sendUserName", "fromUserName", "sourceName"]) ?? ""
        let timeText = prefix19(textOf(obj, ["createTime", "sendTime", "publishTime"]) ?? "")
        let url = textOf(obj, ["messageUrl", "pcUrl", "mobileUrl", "url"]) ?? ""
        var out = fallback
        if !title.isEmpty { out.title = title }
        if !content.isEmpty { out.content = content }
        if !sender.isEmpty { out.sender = sender }
        if !timeText.isEmpty { out.timeText = timeText }
        if !url.isEmpty { out.url = url }
        out.isRead = true
        return out
    }

    // MARK: 统一待办

    static func parseTodos(_ data: Any?) -> [UnifiedTodoItem] {
        guard let data = data, !(data is NSNull) else { return [] }
        let rows = pickRows(data) { hasAny($0, ["title", "subject", "itemTitle", "taskName", "workName", "affairName"]) }
        var seen = Set<String>()
        var out: [UnifiedTodoItem] = []
        for obj in rows {
            let title = (textOf(obj, ["itemTitle", "title", "subject", "taskName", "workName", "affairName"]) ?? "").trimmed
            if title.isEmpty { continue }
            var id = textOf(obj, ["itemId", "id", "taskId", "orunId", "docUnId", "docunId"]) ?? ""
            if id.isEmpty { id = String(javaHash(title)) }
            if !seen.insert("\(id)|\(title)").inserted { continue }
            let url = textOf(obj, ["mobileUrl", "pcUrl", "itemUrl", "url", "linkUrl", "link"]) ?? ""
            var processId = textOf(obj, ["processId", "wfProcessId", "flowId"]) ?? ""
            if processId.isEmpty { processId = extractProcessId(url) }
            let readRaw = (textOf(obj, ["isRead", "readFlag", "readStatus"]) ?? "").lowercased()
            let isRead = ["1", "true", "已读"].contains(readRaw)
            let status = textOf(obj, ["statusName", "stateName", "status"]) ?? ""
            out.append(UnifiedTodoItem(
                id: id,
                title: title,
                sourceApp: textOf(obj, ["appName", "sourceName", "sysName", "typeName"]) ?? "",
                sender: textOf(obj, ["senderName", "creatorName", "applyUserName", "applyUser", "handlerName"]) ?? "",
                status: status.isEmpty ? "待办理" : status,
                timeText: prefix19(textOf(obj, ["createTime", "receiveTime", "arriveTime", "applyTime", "updateTime"]) ?? ""),
                isRead: isRead,
                url: url,
                processId: processId
            ))
        }
        return out
    }
}
