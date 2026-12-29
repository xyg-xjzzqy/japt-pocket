import Foundation

/// App 沙盒内 JSON 文件存储（Application Support/JaptPocket）。
enum DiskStore {

    static var directory: URL {
        let fm = FileManager.default
        let base = (try? fm.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true))
            ?? fm.temporaryDirectory
        let dir = base.appendingPathComponent("JaptPocket", isDirectory: true)
        if !fm.fileExists(atPath: dir.path) {
            try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        }
        return dir
    }

    private static func url(_ name: String) -> URL {
        directory.appendingPathComponent(name)
    }

    static func save<T: Encodable>(_ value: T, name: String) {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .secondsSince1970
        guard let data = try? encoder.encode(value) else { return }
        writeRaw(data, name: name)
    }

    static func load<T: Decodable>(_ type: T.Type, name: String) -> T? {
        guard let data = readRaw(name: name) else { return nil }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .secondsSince1970
        return try? decoder.decode(type, from: data)
    }

    static func writeRaw(_ data: Data, name: String) {
        let target = url(name)
        do {
            try data.write(to: target, options: [.atomic])
            try? FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: target.path)
        } catch {
            // 磁盘写入失败不致命：界面仍保留内存态，下次刷新重试
        }
    }

    static func readRaw(name: String) -> Data? {
        try? Data(contentsOf: url(name))
    }

    static func delete(name: String) {
        try? FileManager.default.removeItem(at: url(name))
    }

    static func deleteAll() {
        let fm = FileManager.default
        if let items = try? fm.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil) {
            for item in items { try? fm.removeItem(at: item) }
        }
    }
}
