import Foundation
import Security

/// 钥匙串封装：只存放本机敏感会话（CAS TGT 等）。
enum KeychainStore {

    @discardableResult
    static func save(_ data: Data, service: String, account: String) -> Bool {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        let attrs: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        let status = SecItemUpdate(query as CFDictionary, attrs as CFDictionary)
        if status == errSecItemNotFound {
            var add = query
            add[kSecValueData as String] = data
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            return SecItemAdd(add as CFDictionary, nil) == errSecSuccess
        }
        return status == errSecSuccess
    }

    static func load(service: String, account: String) -> Data? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var out: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &out)
        guard status == errSecSuccess, let data = out as? Data else { return nil }
        return data
    }

    static func delete(service: String, account: String) {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        SecItemDelete(query as CFDictionary)
    }
}

/// 会话安全存储：优先钥匙串，失败时退化为 App 沙盒内受保护文件（仍仅本机可读）。
enum SecureSessionStore {
    static let service = "com.japt.pocket.ios.session"
    static let account = "session.v1"
    static let fallbackName = "session.secure.json"

    static func save(_ data: Data) {
        if KeychainStore.save(data, service: service, account: account) {
            DiskStore.delete(name: fallbackName)
        } else {
            DiskStore.writeRaw(data, name: fallbackName)
        }
    }

    static func load() -> Data? {
        if let d = KeychainStore.load(service: service, account: account) { return d }
        return DiskStore.readRaw(name: fallbackName)
    }

    static func clear() {
        KeychainStore.delete(service: service, account: account)
        DiskStore.delete(name: fallbackName)
    }
}
