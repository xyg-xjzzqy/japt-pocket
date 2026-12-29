import Foundation
import Security
import CommonCrypto
import CryptoKit

/// 完美校园加密工具（对齐 Android WanxiaoCrypto.kt）：
/// - RSA-1024 PKCS#1（SecKey 生成密钥对 + X.509 SPKI DER 封装，用于换取会话 3DES 密钥与虚拟卡密码加密）
/// - 3DES-CBC-PKCS7（24 字节 key + 固定 IV `"66666666"`）
/// - `campusSign` = lowercase hex SHA-256(uploadJson)
enum WanxiaoCrypto {

    private static let desIV = Data("66666666".utf8)

    struct RSAKeyPair {
        let privateKey: SecKey
        let spkiBase64: String
    }

    static func generateRSA1024() -> RSAKeyPair? {
        let attrs: [String: Any] = [
            kSecAttrKeyType as String: kSecAttrKeyTypeRSA,
            kSecAttrKeySizeInBits as String: 1024,
        ]
        var err: Unmanaged<CFError>?
        guard let priv = SecKeyCreateRandomKey(attrs as CFDictionary, &err),
              let pub = SecKeyCopyPublicKey(priv),
              let pkcs1 = SecKeyCopyExternalRepresentation(pub, &err) as Data? else {
            return nil
        }
        let spki = wrapPKCS1InSPKI(pkcs1)
        return RSAKeyPair(privateKey: priv, spkiBase64: spki.base64EncodedString())
    }

    static func rsaDecrypt(base64Cipher: String, privateKey: SecKey) -> Data? {
        let clean = base64Cipher
            .trimmingCharacters(in: CharacterSet(charactersIn: " \t\r\n\""))
            .replacingOccurrences(of: "\\s+", with: "", options: .regularExpression)
        guard let cipher = Data(base64Encoded: clean, options: [.ignoreUnknownCharacters]) else { return nil }
        var err: Unmanaged<CFError>?
        return SecKeyCreateDecryptedData(privateKey, .rsaEncryptionPKCS1, cipher as CFData, &err) as Data?
    }

    static func rsaEncrypt(plain: String, publicKeyBase64: String) -> String? {
        let cleaned = publicKeyBase64
            .replacingOccurrences(of: "-----BEGIN PUBLIC KEY-----", with: "")
            .replacingOccurrences(of: "-----END PUBLIC KEY-----", with: "")
            .replacingOccurrences(of: "-----BEGIN RSA PUBLIC KEY-----", with: "")
            .replacingOccurrences(of: "-----END RSA PUBLIC KEY-----", with: "")
            .replacingOccurrences(of: "\\s+", with: "", options: .regularExpression)
        guard let rawKey = Data(base64Encoded: cleaned, options: [.ignoreUnknownCharacters]) else { return nil }
        let attrs: [String: Any] = [
            kSecAttrKeyType as String: kSecAttrKeyTypeRSA,
            kSecAttrKeyClass as String: kSecAttrKeyClassPublic,
        ]
        var err: Unmanaged<CFError>?
        guard let pubKey = SecKeyCreateWithData(rawKey as CFData, attrs as CFDictionary, &err),
              let encrypted = SecKeyCreateEncryptedData(pubKey, .rsaEncryptionPKCS1, Data(plain.utf8) as CFData, &err) as Data? else {
            return nil
        }
        return encrypted.base64EncodedString()
    }

    static func des3EncryptBase64(_ plain: String, appKey: String) -> String? {
        guard let out = des3Crypt(Data(plain.utf8), appKey: appKey, operation: CCOperation(kCCEncrypt)) else { return nil }
        return out.base64EncodedString()
    }

    static func des3DecryptBase64(_ base64: String, appKey: String) -> String? {
        let clean = base64.replacingOccurrences(of: "\\s+", with: "", options: .regularExpression)
        guard let raw = Data(base64Encoded: clean, options: [.ignoreUnknownCharacters]),
              let plain = des3Crypt(raw, appKey: appKey, operation: CCOperation(kCCDecrypt)) else { return nil }
        return String(data: plain, encoding: .utf8)
    }

    static func sha256Hex(_ text: String) -> String {
        SHA256.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    private static func des3Crypt(_ input: Data, appKey: String, operation: CCOperation) -> Data? {
        var keyBytes = [UInt8](Data(appKey.utf8).prefix(kCCKeySize3DES))
        if keyBytes.count < kCCKeySize3DES {
            keyBytes.append(contentsOf: [UInt8](repeating: 0, count: kCCKeySize3DES - keyBytes.count))
        }
        let outCap = input.count + kCCBlockSize3DES + 16
        var outBuf = [UInt8](repeating: 0, count: outCap)
        var outLen: Int = 0
        let status: CCCryptorStatus = input.withUnsafeBytes { inPtr in
            desIV.withUnsafeBytes { ivPtr in
                CCCrypt(
                    operation,
                    CCAlgorithm(kCCAlgorithm3DES),
                    CCOptions(kCCOptionPKCS7Padding),
                    keyBytes, kCCKeySize3DES,
                    ivPtr.baseAddress,
                    inPtr.baseAddress, input.count,
                    &outBuf, outCap,
                    &outLen
                )
            }
        }
        guard status == kCCSuccess else { return nil }
        return Data(outBuf.prefix(outLen))
    }

    /// 将 Apple SecKey 导出的 PKCS#1 RSA 公钥封装为标准 X.509 SubjectPublicKeyInfo DER。
    private static func wrapPKCS1InSPKI(_ pkcs1: Data) -> Data {
        // AlgorithmIdentifier for rsaEncryption (1.2.840.113549.1.1.1 + NULL)
        let algId: [UInt8] = [0x30, 0x0D, 0x06, 0x09, 0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x01, 0x05, 0x00]
        var bitStringPayload = Data([0x00])
        bitStringPayload.append(pkcs1)
        var bitString = Data([0x03])
        bitString.append(asn1Length(bitStringPayload.count))
        bitString.append(bitStringPayload)

        var seqPayload = Data(algId)
        seqPayload.append(bitString)
        var spki = Data([0x30])
        spki.append(asn1Length(seqPayload.count))
        spki.append(seqPayload)
        return spki
    }

    private static func asn1Length(_ len: Int) -> Data {
        if len < 0x80 { return Data([UInt8(len)]) }
        if len < 0x100 { return Data([0x81, UInt8(len)]) }
        return Data([0x82, UInt8((len >> 8) & 0xFF), UInt8(len & 0xFF)])
    }
}
