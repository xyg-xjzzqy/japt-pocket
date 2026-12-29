import Foundation

/// 智慧门户消息中心（对齐 Android 端 data/message/MessageCenterRepository.kt）：
/// - 校内消息：`api/uppmessage/message/queryUserMessagePage`（4 套参数变体依次回退）
/// - 统一待办：POST `api/uppcard/unifiedtodo/queryItemDataPage`（2 套 body 变体）
/// - 事务中心计数：`api/uppcard/affairCenter/queryTabItems?isCount=1`
/// - 消息详情 `queryMessageDetail/{id}`、全部已读 `quickMarkRead`、待办已读 `readItem`
/// 三个来源独立成功/失败：成功来源（含真实空列表）才更新，失败来源沿用上次缓存；会话失效优先抛出。
final class MessageCenterService {
    static let shared = MessageCenterService()
    private let portal = PortalClient.shared

    struct RefreshResult {
        var outcome: MessageCenterRefreshOutcome
    }

    // MARK: - 本地缓存（按账号隔离）

    private func cacheName(_ owner: String) -> String {
        let safe = owner.trimmed.map { $0.isLetter || $0.isNumber ? $0 : "_" }
        return "message-center-\(String(safe).prefix(48)).json"
    }

    func loadCache(owner: String) -> MessageCenterSnapshot? {
        guard !owner.trimmed.isEmpty else { return nil }
        return DiskStore.load(MessageCenterSnapshot.self, name: cacheName(owner))
    }

    func saveCache(_ snapshot: MessageCenterSnapshot, owner: String) {
        guard !owner.trimmed.isEmpty else { return }
        DiskStore.save(snapshot, name: cacheName(owner))
    }

    // MARK: - 刷新（三个来源并行，各自提交结果）

    func refresh(previous: MessageCenterSnapshot?, owner: String) async throws -> MessageCenterRefreshOutcome {
        async let mTask = capture { try await self.fetchMessages() }
        async let tTask = capture { try await self.fetchUnifiedTodos() }
        async let cTask = capture { try await self.fetchAffairCounts() }
        let (mr, tr, cr) = await (mTask, tTask, cTask)

        let errors: [Error] = [mr.failure, tr.failure, cr.failure].compactMap { $0 }
        if let reLogin = errors.compactMap({ $0 as? AppError }).first(where: { $0.isReLogin }) {
            throw reLogin
        }

        let messages: [PortalMessageItem]? = mr.value
        let todos: [UnifiedTodoItem]? = tr.value
        let counts: AffairCounts? = cr.value
        let anySuccess = messages != nil || todos != nil || counts != nil

        var out = MessageCenterRefreshOutcome()
        out.messagesError = mr.failure.map { Self.userMessage($0) }
        out.todosError = tr.failure.map { Self.userMessage($0) }
        out.countsError = cr.failure.map { Self.userMessage($0) }
        if anySuccess {
            let base = previous ?? MessageCenterSnapshot()
            out.snapshot = MessageCenterSnapshot(
                messages: messages ?? base.messages,
                todos: todos ?? base.todos,
                affairCounts: counts ?? base.affairCounts
            )
        }
        return out
    }

    private struct Captured<T> {
        var value: T?
        var failure: Error?
    }

    private func capture<T>(_ block: @escaping () async throws -> T) async -> Captured<T> {
        do {
            return Captured(value: try await block(), failure: nil)
        } catch {
            return Captured(value: nil, failure: error)
        }
    }

    private static func userMessage(_ error: Error) -> String {
        if let a = error as? AppError {
            if case .server(_, let m) = a {
                let t = m.trimmingCharacters(in: .whitespacesAndNewlines)
                return t.isEmpty ? "学校服务暂时不可用，请稍后重试。" : t
            }
            if a.isReLogin { return a.message }
        }
        return AppError.userMessage(error)
    }

    private static func serviceUnavailableMessage(_ fallback: String, _ env: PortalClient.Envelope?) -> String {
        guard let env = env else { return fallback }
        let raw = env.message.trimmingCharacters(in: .whitespacesAndNewlines)
        let upstream = env.statusCode ?? 0
        let lower = raw.lowercased()
        let unavailable = env.httpCode == 401 || env.httpCode == 403 || env.httpCode >= 500
            || upstream == 401 || upstream == 403 || upstream >= 500
            || raw.isEmpty || lower == "false" || lower == "null"
            || raw.contains("未授权") || lower.contains("unauthorized") || lower.contains("forbidden")
        return unavailable ? fallback : raw
    }

    // MARK: - 消息列表（4 套参数变体）

    private static func messagePageParams(pageNum: Int, pageSize: Int, messageTypeId: String = "", keyword: String = "",
                                          sorter: String = "", unreadOnly: Bool = false, readStoreOnly: Bool = false,
                                          readTodayOnly: Bool = false) -> [(String, String)] {
        [
            ("sorter", sorter), ("keyword", keyword),
            ("unreadOnly", unreadOnly ? "true" : "false"),
            ("readStoreOnly", readStoreOnly ? "true" : "false"),
            ("readTodayOnly", readTodayOnly ? "true" : "false"),
            ("pageNum", String(pageNum)), ("pageSize", String(pageSize)),
            ("messageTypeId", messageTypeId),
        ]
    }

    private static let messageQueryVariants: [[(String, String)]] = [
        [("sorter", ""), ("unreadOnly", "false"), ("readStoreOnly", "false"), ("readTodayOnly", "false"), ("pageNum", "1"), ("pageSize", "20"), ("messageTypeId", "")],
        messagePageParams(pageNum: 1, pageSize: 30),
        [("pageNum", "1"), ("pageSize", "30"), ("unreadOnly", "false")],
        [("pageNum", "1"), ("pageSize", "30")],
    ]

    private func fetchMessages() async throws -> [PortalMessageItem] {
        var last: PortalClient.Envelope? = nil
        for params in Self.messageQueryVariants {
            let env = try await portal.get("api/uppmessage/message/queryUserMessagePage", params: params)
            if env.statusCode == PortalClient.reloginCode {
                throw AppError.reLogin("统一身份认证已失效，请重新连接校园账号")
            }
            if env.success, let data = env.data {
                return MessageCenterParser.parseMessages(data)
            }
            last = env
        }
        throw AppError.server(last?.httpCode ?? 200, Self.serviceUnavailableMessage("校内消息服务暂时不可用，请稍后重试；不影响待办与事务审批", last))
    }

    // MARK: - 统一待办（2 套 body 变体）

    private static let todoPageBody = "{\"pageNum\":1,\"pageSize\":30,\"status\":\"0\"}"
    private static let todoCondition = "{'type':'mytodo','status':'todo','origin':'swzx'}"
    private static let todoConditionPageBody = "{\"pageNum\":1,\"pageSize\":30,\"status\":\"0\",\"condition\":\"{'type':'mytodo','status':'todo','origin':'swzx'}\"}"
    private static let todoQueryBodies: [String] = [todoPageBody, todoConditionPageBody]

    private func fetchUnifiedTodos() async throws -> [UnifiedTodoItem] {
        var last: PortalClient.Envelope? = nil
        var sawBusinessFailure = false
        for body in Self.todoQueryBodies {
            let env = try await portal.postQuery("api/uppcard/unifiedtodo/queryItemDataPage", bodyJson: body)
            if env.statusCode == PortalClient.reloginCode {
                throw AppError.reLogin("统一身份认证已失效，请重新连接校园账号")
            }
            if !env.success || env.data == nil {
                last = env
                continue
            }
            // 有些网关把业务失败包装成 meta.success=true + data.success=false；不能当作“零条待办”清空旧数据。
            if MessageCenterParser.isExplicitBusinessFailure(env.data) {
                last = env
                sawBusinessFailure = true
                continue
            }
            return MessageCenterParser.parseTodos(env.data)
        }
        if sawBusinessFailure {
            throw AppError.server(last?.httpCode ?? 200, "统一待办服务暂时不可用，请稍后重试")
        }
        throw AppError.server(last?.httpCode ?? 200, Self.serviceUnavailableMessage("服务暂时不可用，请稍后重试", last))
    }

    // MARK: - 事务中心计数

    private func fetchAffairCounts() async throws -> AffairCounts {
        let env = try await portal.get("api/uppcard/affairCenter/queryTabItems", params: [("isCount", "1")])
        if env.statusCode == PortalClient.reloginCode {
            throw AppError.reLogin("统一身份认证已失效，请重新连接校园账号")
        }
        if !env.success || env.data == nil {
            throw AppError.server(env.httpCode, Self.serviceUnavailableMessage("服务暂时不可用，请稍后重试", env))
        }
        guard let counts = MessageCenterParser.parseAffairCounts(env.data) else {
            throw AppError.parse("事务中心计数返回格式异常")
        }
        return counts
    }

    // MARK: - 消息详情 / 全部已读 / 待办已读

    func fetchMessageDetail(_ item: PortalMessageItem) async throws -> PortalMessageItem {
        let env = try await portal.get("api/uppmessage/message/queryMessageDetail/\(item.id)")
        if env.statusCode == PortalClient.reloginCode {
            throw AppError.reLogin("统一身份认证已失效，请重新连接校园账号")
        }
        if !env.success {
            throw AppError.server(env.httpCode, env.message.isEmpty ? "加载消息详情失败" : env.message)
        }
        guard let data = env.data as? [String: Any] else { throw AppError.parse("消息详情返回格式异常") }
        var detail = MessageCenterParser.parseMessageDetail(data, fallback: item)
        detail.isRead = true
        return detail
    }

    func markAllMessagesRead() async throws -> String {
        // 与门户消息中心“全部已读”请求一致：messageTypeId 为空表示全部类型。写请求不自动重放。
        let env = try await portal.post("api/uppmessage/message/quickMarkRead", bodyJson: "{\"messageTypeId\":\"\"}")
        if env.statusCode == PortalClient.reloginCode {
            throw AppError.reLogin("统一身份认证已失效，请重新连接校园账号")
        }
        if !env.success {
            throw AppError.server(env.httpCode, env.message.isEmpty ? "全部标记已读失败，本地未读状态未修改" : env.message)
        }
        // 门户网关可能外层 success=true，但 data 明确返回业务失败；此时绝不能清掉本地未读状态。
        if MessageCenterParser.isExplicitBusinessFailure(env.data) {
            throw AppError.server(env.httpCode, "全部标记已读失败，本地未读状态未修改")
        }
        return env.message.isEmpty ? "已将全部消息标记为已读" : env.message
    }

    func markTodoRead(itemId: String) async throws {
        if itemId.isEmpty { return }
        let env = try await portal.get("api/uppcard/unifiedtodo/readItem", params: [("itemId", itemId), ("id", itemId)])
        if env.statusCode == PortalClient.reloginCode {
            throw AppError.reLogin("统一身份认证已失效，请重新连接校园账号")
        }
        if !env.success {
            throw AppError.server(env.httpCode, env.message.isEmpty ? "待办标记已读失败，状态未修改" : env.message)
        }
        if MessageCenterParser.isExplicitBusinessFailure(env.data) {
            throw AppError.server(env.httpCode, "待办标记已读失败，状态未修改")
        }
    }
}
