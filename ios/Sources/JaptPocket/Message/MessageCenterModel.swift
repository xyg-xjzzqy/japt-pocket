import Foundation
import SwiftUI
import Combine

/// 消息待办状态机：消息列表 / 统一待办 / 事务计数 三来源独立刷新，单源失败沿用上次缓存；支持消息详情、全部已读、待办已读。
@MainActor
final class MessageCenterModel: ObservableObject {
    @Published var snapshot = MessageCenterSnapshot()
    @Published var refreshing = false
    @Published var loadedOnce = false
    @Published var tab: Int = 0                       // 0 消息 / 1 待办
    @Published var messagesError: String?
    @Published var todosError: String?
    @Published var countsError: String?
    @Published var globalError: String?
    @Published var infoMessage: String?
    @Published var busyAction: String?
    @Published var selectedMessage: PortalMessageItem?
    @Published var selectedTodo: UnifiedTodoItem?
    @Published var detailLoading = false

    private let service = MessageCenterService.shared
    private(set) var owner: String = ""

    var unreadMessageCount: Int { snapshot.unreadCount }
    var unreadTodoCount: Int { snapshot.todos.filter { !$0.isRead }.count }

    // MARK: - 加载与刷新

    func loadIfNeeded(owner: String) async {
        guard !owner.trimmed.isEmpty else { return }
        if self.owner != owner {
            // 切换账号：丢弃内存中的旧账号数据，尝试读取该账号自己的缓存
            self.owner = owner
            loadedOnce = false
            globalError = nil
            infoMessage = nil
            messagesError = nil
            todosError = nil
            countsError = nil
            snapshot = service.loadCache(owner: owner) ?? MessageCenterSnapshot()
        }
        if !loadedOnce {
            loadedOnce = true
            await refresh()
        }
    }

    func refresh() async {
        guard !refreshing, !owner.isEmpty else { return }
        refreshing = true
        globalError = nil
        defer { refreshing = false }
        do {
            let previous = snapshot
            let out = try await service.refresh(previous: previous, owner: owner)
            if let s = out.snapshot {
                snapshot = s
                service.saveCache(s, owner: owner)
            }
            messagesError = out.messagesError
            todosError = out.todosError
            countsError = out.countsError
            if out.allOk && infoMessage == nil {
                // 全部成功不额外提示
            }
        } catch let e as AppError where e.isReLogin {
            globalError = e.message
        } catch {
            globalError = AppError.userMessage(error)
        }
    }

    func clearMessages() {
        infoMessage = nil
        globalError = nil
    }

    private func handle(_ error: Error) {
        if let e = error as? AppError {
            globalError = e.isReLogin ? e.message : AppError.userMessage(error)
        } else {
            globalError = error.localizedDescription
        }
    }

    // MARK: - 消息

    /// 打开消息：先在本地标记为已读并立即展示，再拉取服务端详情（失败仍展示列表已有摘要）。
    func openMessage(_ item: PortalMessageItem) async {
        guard busyAction == nil, !detailLoading else { return }
        owner = owner.trimmed
        selectedMessage = item
        infoMessage = nil
        detailLoading = true
        defer { detailLoading = false }
        do {
            let detail = try await service.fetchMessageDetail(item)
            if selectedMessage?.id == item.id {
                selectedMessage = detail
            }
            // 详情接口成功后服务端已标记已读；更新本地缓存
            if let idx = snapshot.messages.firstIndex(where: { $0.id == item.id }) {
                snapshot.messages[idx] = detail
                service.saveCache(snapshot, owner: owner)
            }
        } catch {
            // 保留本地缓存展示，不把未确认的已读状态写进缓存
            if let e = error as? AppError, e.isReLogin { handle(error) }
        }
    }

    func closeMessage() {
        selectedMessage = nil
    }

    /// 全部标记已读：只有服务端明确受理且无业务失败才清本地未读状态。
    func markAllRead() async {
        guard busyAction == nil, unreadMessageCount > 0 else { return }
        busyAction = "readAll"
        infoMessage = nil
        globalError = nil
        defer { busyAction = nil }
        do {
            let msg = try await service.markAllMessagesRead()
            for i in snapshot.messages.indices { snapshot.messages[i].isRead = true }
            service.saveCache(snapshot, owner: owner)
            infoMessage = msg
        } catch {
            handle(error)
        }
    }

    // MARK: - 待办

    /// 打开待办详情；未读时调用服务端 readItem 标记已读，失败不改本地未读状态。
    func openTodo(_ todo: UnifiedTodoItem) async {
        selectedTodo = todo
        guard !todo.isRead, !todo.id.isEmpty, busyAction == nil else { return }
        busyAction = "todo-\(todo.id)"
        infoMessage = nil
        defer { busyAction = nil }
        do {
            try await service.markTodoRead(itemId: todo.id)
            if let idx = snapshot.todos.firstIndex(where: { $0.id == todo.id }) {
                snapshot.todos[idx].isRead = true
                if selectedTodo?.id == todo.id { selectedTodo?.isRead = true }
                service.saveCache(snapshot, owner: owner)
            }
            infoMessage = "已将该待办标记为已读"
        } catch {
            handle(error)
        }
    }

    func closeTodo() {
        selectedTodo = nil
    }
}
