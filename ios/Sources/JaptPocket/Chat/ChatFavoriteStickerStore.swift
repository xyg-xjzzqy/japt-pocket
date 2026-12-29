import Foundation

struct ChatFavoriteSticker: Codable, Hashable, Identifiable {
    var id: String
    var mediaId: String? = nil
    var fileName: String
    var mime: String
    var width: Int = 0
    var height: Int = 0
    var addedAt: Double = Date().timeIntervalSince1970
}

/// 本地「我的表情包」持久化仓库（支持静图与 GIF 动图，对齐 Android ChatFavoriteStickerStore）。
enum ChatFavoriteStickerStore {
    private static let maxCount = 80
    private static let lock = NSLock()

    private static var dir: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        let folder = base.appendingPathComponent("JaptPocket/chat_stickers", isDirectory: true)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder
    }

    private static var indexURL: URL { dir.appendingPathComponent("index.json") }

    static func loadAll() -> [ChatFavoriteSticker] {
        lock.lock()
        defer { lock.unlock() }
        return loadAllLocked()
    }

    static func readData(_ sticker: ChatFavoriteSticker) -> Data? {
        lock.lock()
        defer { lock.unlock() }
        let url = dir.appendingPathComponent(sticker.fileName)
        guard let d = try? Data(contentsOf: url), !d.isEmpty else { return nil }
        return d
    }

    @discardableResult
    static func addFromData(_ data: Data, mime: String, width: Int, height: Int, mediaId: String? = nil) -> [ChatFavoriteSticker] {
        lock.lock()
        defer { lock.unlock() }
        var list = loadAllLocked()
        if let mid = mediaId, !mid.isEmpty, list.contains(where: { $0.mediaId == mid }) {
            return list
        }
        let id = "stk_" + UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(16)
        let ext: String
        switch mime.lowercased() {
        case "image/png": ext = "png"
        case "image/webp": ext = "webp"
        case "image/gif": ext = "gif"
        default: ext = "jpg"
        }
        let fileName = "\(id).\(ext)"
        let target = dir.appendingPathComponent(fileName)
        try? data.write(to: target, options: .atomic)
        let item = ChatFavoriteSticker(
            id: String(id),
            mediaId: mediaId,
            fileName: fileName,
            mime: mime,
            width: width,
            height: height,
            addedAt: Date().timeIntervalSince1970
        )
        list.insert(item, at: 0)
        if list.count > maxCount {
            let removed = list.suffix(from: maxCount)
            for old in removed { try? FileManager.default.removeItem(at: dir.appendingPathComponent(old.fileName)) }
            list = Array(list.prefix(maxCount))
        }
        saveLocked(list)
        return list
    }

    @discardableResult
    static func updateMediaId(stickerId: String, mediaId: String) -> [ChatFavoriteSticker] {
        lock.lock()
        defer { lock.unlock() }
        var list = loadAllLocked()
        for i in list.indices where list[i].id == stickerId {
            list[i].mediaId = mediaId
        }
        saveLocked(list)
        return list
    }

    @discardableResult
    static func remove(stickerId: String) -> [ChatFavoriteSticker] {
        lock.lock()
        defer { lock.unlock() }
        var list = loadAllLocked()
        if let target = list.first(where: { $0.id == stickerId }) {
            try? FileManager.default.removeItem(at: dir.appendingPathComponent(target.fileName))
        }
        list.removeAll { $0.id == stickerId }
        saveLocked(list)
        return list
    }

    private static func loadAllLocked() -> [ChatFavoriteSticker] {
        guard let data = try? Data(contentsOf: indexURL),
              let decoded = try? JSONDecoder().decode([ChatFavoriteSticker].self, from: data) else {
            return []
        }
        let fm = FileManager.default
        return decoded.filter { fm.fileExists(atPath: dir.appendingPathComponent($0.fileName).path) }
    }

    private static func saveLocked(_ list: [ChatFavoriteSticker]) {
        guard let data = try? JSONEncoder().encode(list) else { return }
        try? data.write(to: indexURL, options: .atomic)
    }
}
