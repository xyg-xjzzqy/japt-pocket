import Foundation
import CryptoKit
import CommonCrypto
import Security

// MARK: - 取快递 4 平台加密 / 签名 / URL 策略 / Cookie 工具

enum ParcelCrypto {

    static func md5Hex(_ s: String) -> String {
        Insecure.MD5.hash(data: Data(s.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    static func sha256Hex(_ s: String) -> String {
        SHA256.hash(data: Data(s.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    static func sha1Bytes(_ s: String) -> [UInt8] {
        Array(Insecure.SHA1.hash(data: Data(s.utf8)))
    }

    // MARK: - PDD AES-128-CBC & RSA-2048 PKCS#1 v1.5

    static let pddKeyCharset = Array("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/")
    private static let pddRsaModulusHex = "B5F32E7F62AC544E16C185366CC4D743A28C6D23D94648862530A1A984090ED6B59C6C8F04C4874245F26C9693C8085AE5E36A411D29D769C2210FFEDFE330254812D88C559E9618AE945FD4AD197FE8E4C148B439F3C277E78B38B90058759C8EAC3E67C7A6EB4B3B76650971BCA6B6E41FC74437A4012ECE410D8B0AD194C1B5CDD8BED891670274A4F88AAA4438361A384A5CA89EA6DBAB27E7934A5B82EFD5854D114803195572EAC50908C9335A523B81AD0C5AFA8E50C626B403965F2622CF38BDD2246A807B552D7344D6EE1A6E30A4E3B3A4A94C6CA76C3A96782639521FF91D3C0C076150F117DEE1E36E0A35E8A50AC1A465686DAD1AB7078592C1"

    static func randomPddKey16() -> String {
        String((0..<16).map { _ in pddKeyCharset[Int.random(in: 0..<pddKeyCharset.count)] })
    }

    static func aes128CbcEncryptBase64(_ plain: Data, key16: String, iv16: String) -> String? {
        let keyBytes = Array(key16.utf8)
        let ivBytes = Array(iv16.utf8)
        guard keyBytes.count == kCCKeySizeAES128, ivBytes.count == kCCBlockSizeAES128 else { return nil }
        let outCap = plain.count + kCCBlockSizeAES128
        var out = [UInt8](repeating: 0, count: outCap)
        var outLen = 0
        let status = plain.withUnsafeBytes { ptr in
            CCCrypt(
                CCOperation(kCCEncrypt), CCAlgorithm(kCCAlgorithmAES), CCOptions(kCCOptionPKCS7Padding),
                keyBytes, keyBytes.count, ivBytes,
                ptr.baseAddress, plain.count,
                &out, outCap, &outLen
            )
        }
        guard status == kCCSuccess else { return nil }
        return Data(out.prefix(outLen)).base64EncodedString()
    }

    static func aes128CbcDecryptBase64(_ b64: String, key16: String, iv16: String) -> Data? {
        guard let cipher = Data(base64Encoded: b64) else { return nil }
        let keyBytes = Array(key16.utf8)
        let ivBytes = Array(iv16.utf8)
        guard keyBytes.count == kCCKeySizeAES128, ivBytes.count == kCCBlockSizeAES128 else { return nil }
        let outCap = cipher.count + kCCBlockSizeAES128
        var out = [UInt8](repeating: 0, count: outCap)
        var outLen = 0
        let status = cipher.withUnsafeBytes { ptr in
            CCCrypt(
                CCOperation(kCCDecrypt), CCAlgorithm(kCCAlgorithmAES), CCOptions(kCCOptionPKCS7Padding),
                keyBytes, keyBytes.count, ivBytes,
                ptr.baseAddress, cipher.count,
                &out, outCap, &outLen
            )
        }
        guard status == kCCSuccess else { return nil }
        return Data(out.prefix(outLen))
    }

    static func pddRsaEncryptBase64(_ plain: String) -> String? {
        guard let mod = hexToData(pddRsaModulusHex) else { return nil }
        let der = buildRsaPublicKeyPKCS1DER(modulus: mod, exponent: Data([0x01, 0x00, 0x01]))
        let attrs: [String: Any] = [
            kSecAttrKeyType as String: kSecAttrKeyTypeRSA,
            kSecAttrKeyClass as String: kSecAttrKeyClassPublic,
            kSecAttrKeySizeInBits as String: mod.count * 8,
        ]
        var err: Unmanaged<CFError>?
        guard let secKey = SecKeyCreateWithData(der as CFData, attrs as CFDictionary, &err) else { return nil }
        guard let cipher = SecKeyCreateEncryptedData(secKey, .rsaEncryptionPKCS1, Data(plain.utf8) as CFData, &err) as Data? else {
            return nil
        }
        return cipher.base64EncodedString()
    }

    private static func buildRsaPublicKeyPKCS1DER(modulus: Data, exponent: Data) -> Data {
        func derLen(_ n: Int) -> Data {
            if n < 0x80 { return Data([UInt8(n)]) }
            var lenBytes: [UInt8] = []
            var v = n
            while v > 0 { lenBytes.insert(UInt8(v & 0xFF), at: 0); v >>= 8 }
            return Data([UInt8(0x80 | lenBytes.count)] + lenBytes)
        }
        func derInt(_ raw: Data) -> Data {
            var body = raw
            if let first = body.first, first & 0x80 != 0 {
                body.insert(0x00, at: 0)
            }
            return Data([0x02]) + derLen(body.count) + body
        }
        let seqBody = derInt(modulus) + derInt(exponent)
        return Data([0x30]) + derLen(seqBody.count) + seqBody
    }

    static func hexToData(_ hex: String) -> Data? {
        let chars = Array(hex)
        guard chars.count % 2 == 0 else { return nil }
        var out = Data(capacity: chars.count / 2)
        for i in stride(from: 0, to: chars.count, by: 2) {
            guard let b = UInt8(String(chars[i...i+1]), radix: 16) else { return nil }
            out.append(b)
        }
        return out
    }

    // MARK: - JD JCAP Modified XXTEA + Base64URL

    static let jcapKey = "E736B80A35290F193C2034A8021CC63B"
    private static let jcapDelta: UInt32 = 0x9E3779B9
    private static let jcapRandChars = Array("0123456789abcdefghijklmnopqrstuvwxyz")

    static func jcapRandom(_ n: Int) -> String {
        guard n > 0 else { return "" }
        return String((0..<n).map { _ in jcapRandChars[Int(Double.random(in: 0..<1) * 35.0)] })
    }

    static func jcapPad(_ str: String, width: Int) -> String {
        if str.count >= width { return str }
        return String(repeating: "0", count: width - str.count) + str
    }

    static func jcapEncrypt(_ plain: String) -> String {
        let bytes = Array(plain.utf8)
        let keyBytes = Array(jcapKey.utf8)
        var v = toLongs(bytes, includeLength: true)
        var k = toLongs(keyBytes, includeLength: false)
        while k.count < 4 { k.append(0) }
        let n = v.count
        if n >= 2 {
            var z = v[n - 1]
            var sum: UInt32 = 0
            let rounds = 6 + 52 / n
            for _ in 0..<rounds {
                sum &+= jcapDelta
                let e = Int((sum >> 2) & 3)
                for p in 0..<n {
                    let y = v[(p + 1) % n]
                    let base = (((z >> 5) ^ (y << 2)) &+ ((y >> 3) ^ (z << 4))) ^ ((sum ^ y) &+ (k[(p & 3) ^ e] ^ z))
                    let extra = ((y >> 2) ^ (z << 2)) &+ (((sum >> 3) & 63) ^ (((z &+ y) >> 1) & 63))
                    v[p] = v[p] &+ (base ^ extra)
                    z = v[p]
                }
            }
        }
        let out = longsToBytes(v)
        return Data(out).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    private static func toLongs(_ bytes: [UInt8], includeLength: Bool) -> [UInt32] {
        let count = (bytes.count + 3) / 4
        var out = [UInt32](repeating: 0, count: count + (includeLength ? 1 : 0))
        for i in 0..<bytes.count {
            out[i >> 2] |= UInt32(bytes[i]) << UInt32((i & 3) * 8)
        }
        if includeLength {
            out[count] = UInt32(bytes.count)
        }
        return out
    }

    private static func longsToBytes(_ longs: [UInt32]) -> [UInt8] {
        var out = [UInt8](repeating: 0, count: longs.count * 4)
        for i in 0..<longs.count {
            let v = longs[i]
            out[i * 4] = UInt8(v & 0xFF)
            out[i * 4 + 1] = UInt8((v >> 8) & 0xFF)
            out[i * 4 + 2] = UInt8((v >> 16) & 0xFF)
            out[i * 4 + 3] = UInt8((v >> 24) & 0xFF)
        }
        return out
    }

    // MARK: - SF MIMP & Legacy YJY-Auth Crypto

    static func sfMimpSignature(timestampMs: Int64) -> String {
        md5Hex("token=wwesldfs29aniversaryvdld29&timestamp=\(timestampMs)&sysCode=MCS-MIMP-CORE")
    }

    static func sfOfflineIdentityCode(staticSeg: String, nowSec: Int64 = Int64(Date().timeIntervalSince1970)) -> String {
        "\(nowSec - 1_640_010_000)ACS\(staticSeg)"
    }

    static func sfLegacyDecryptKv(k: String, vBase64: String) -> Data? {
        guard let cipher = Data(base64Encoded: vBase64) else { return nil }
        let keyBytes = Array(sha1Bytes("iYsM5rKhgq2NNoMX" + k).prefix(16))
        let outCap = cipher.count + kCCBlockSizeAES128
        var out = [UInt8](repeating: 0, count: outCap)
        var outLen = 0
        let status = cipher.withUnsafeBytes { ptr in
            CCCrypt(
                CCOperation(kCCDecrypt), CCAlgorithm(kCCAlgorithmAES),
                CCOptions(kCCOptionECBMode | kCCOptionPKCS7Padding),
                keyBytes, keyBytes.count, nil,
                ptr.baseAddress, cipher.count,
                &out, outCap, &outLen
            )
        }
        guard status == kCCSuccess else { return nil }
        return Data(out.prefix(outLen))
    }

    static func sfLegacySign(
        method: String,
        nonce: String,
        timestampMs: Int64,
        yjyAuth: String,
        query: [String: String] = [:],
        bodyJson: String? = nil
    ) -> String {
        var fields: [String: String] = [
            "METHOD": method.uppercased(),
            "X-Ca-Sign-Type": "MD5",
            "X-Ca-Nonce": nonce,
            "X-Ca-Timestamp": "\(timestampMs)",
            "YJY-Auth": yjyAuth,
        ]
        for (k, v) in query where !v.isEmpty { fields[k] = v }
        if let b = bodyJson, !b.isEmpty {
            fields["BODY"] = md5Hex(b)
        }
        let joined = fields.keys.sorted()
            .compactMap { k -> String? in
                guard let v = fields[k], !v.isEmpty else { return nil }
                return "\(k)=\(v)"
            }
            .joined(separator: "&")
        return md5Hex(joined + "&key=VMnINXNTHW9ij3Il")
    }

    static func decodeJwtExpMs(_ jwt: String) -> Int64? {
        let parts = jwt.split(separator: ".")
        guard parts.count >= 2 else { return nil }
        var b64 = String(parts[1]).replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while b64.count % 4 != 0 { b64 += "=" }
        guard let data = Data(base64Encoded: b64),
              let obj = JSONUtil.parse(data) as? [String: Any],
              let exp = JSONUtil.double(obj, ["exp"]) else { return nil }
        return Int64(exp) * 1000
    }
}

// MARK: - 严格淘宝 URL 白名单策略 & Cookie 合并

enum TaobaoUrlPolicy {
    private static let exactHosts: Set<String> = [
        "passport.alibaba.com", "login.alibaba.com", "passport.m.alibaba.com", "login.m.alibaba.com",
        "iv.alibaba.com", "aq.alibaba.com", "sec.alibaba.com", "havana.alibaba.com", "accounts.alibaba.com",
        "passport.cainiao.com", "login.cainiao.com",
    ]
    private static let resourceSuffixes = [
        "taobao.com", "tmall.com", "alicdn.com", "alibaba.com", "aliyuncs.com",
        "tbcdn.cn", "taobaocdn.com", "mmstat.com", "cainiao.com",
    ]

    static func isMainHost(_ host: String) -> Bool {
        let h = host.lowercased()
        if h == "taobao.com" || h.hasSuffix(".taobao.com") { return true }
        if h == "tmall.com" || h.hasSuffix(".tmall.com") { return true }
        return exactHosts.contains(h)
    }

    static func isAllowedResourceHost(_ host: String) -> Bool {
        let h = host.lowercased()
        return resourceSuffixes.contains { h == $0 || h.hasSuffix("." + $0) }
    }

    static func sanitizeTrustedHttpsUrl(_ raw: String, relativeTo base: URL? = nil) -> URL? {
        let cleaned = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty,
              !cleaned.contains("\\"),
              !cleaned.unicodeScalars.contains(where: { $0.value < 0x20 || $0.value == 0x7F }) else {
            return nil
        }
        guard var url = URL(string: cleaned, relativeTo: base)?.absoluteURL else { return nil }
        if url.scheme?.lowercased() == "http" {
            var comps = URLComponents(url: url, resolvingAgainstBaseURL: false)
            comps?.scheme = "https"
            if let upgraded = comps?.url { url = upgraded }
        }
        guard url.scheme?.lowercased() == "https",
              url.user == nil, url.password == nil,
              (url.port == nil || url.port == 443),
              let host = url.host, isMainHost(host) else {
            return nil
        }
        return url
    }

    static func isRiskUrl(_ urlString: String) -> Bool {
        let low = urlString.lowercased()
        return ["iv/verify_modes", "aq.taobao.com", "sec.taobao.com", "punish", "validate.htm", "baxia"]
            .contains { low.contains($0) }
    }

    static func isRiskHtml(_ html: String) -> Bool {
        let low = html.lowercased()
        return ["window.ivmodel", "list_strategy_tpl", "/iv/verify_modes", "nc_1_n1z", "baxia-dialog"]
            .contains { low.contains($0) }
    }
}

enum ParcelCookieUtil {
    static func parseHeader(_ header: String) -> [(String, String)] {
        var out: [(String, String)] = []
        var idxMap: [String: Int] = [:]
        for part in header.split(separator: ";") {
            let s = part.trimmingCharacters(in: .whitespaces)
            guard let eq = s.firstIndex(of: "=") else { continue }
            let k = String(s[..<eq]).trimmed
            let v = String(s[s.index(after: eq)...]).trimmed
            guard !k.isEmpty else { continue }
            if let i = idxMap[k] {
                out[i] = (k, v)
            } else {
                idxMap[k] = out.count
                out.append((k, v))
            }
        }
        return out
    }

    static func mergeSetCookies(existing: String, response: HTTPURLResponse) -> String {
        let setCookies = extractSetCookieHeaders(from: response)
        return mergeSetCookieStrings(existing: existing, setCookies: setCookies)
    }

    static func extractSetCookieHeaders(from response: HTTPURLResponse) -> [String] {
        guard let url = response.url else { return [] }
        // 利用 HTTPCookie.cookies(withResponseHeaderFields:for:) 正确拆分含逗号 Expires 的多个 Set-Cookie
        var stringHeaders: [String: String] = [:]
        for (k, v) in response.allHeaderFields {
            if let ks = k as? String, let vs = v as? String {
                stringHeaders[ks] = vs
            }
        }
        let parsed = HTTPCookie.cookies(withResponseHeaderFields: stringHeaders, for: url)
        return parsed.map { c in
            var line = "\(c.name)=\(c.value)"
            if let exp = c.expiresDate, exp.timeIntervalSinceNow <= 0 {
                line += "; max-age=0"
            }
            return line
        }
    }

    static func mergeSetCookieStrings(existing: String, setCookies: [String]) -> String {
        var pairs = parseHeader(existing)
        var map = Dictionary(uniqueKeysWithValues: pairs.enumerated().map { ($0.element.0, $0.offset) })
        for sc in setCookies {
            let segments = sc.split(separator: ";").map { $0.trimmingCharacters(in: .whitespaces) }
            guard let first = segments.first, let eq = first.firstIndex(of: "=") else { continue }
            let k = String(first[..<eq]).trimmed
            let v = String(first[first.index(after: eq)...]).trimmed
            guard !k.isEmpty else { continue }
            let lowerAttrs = segments.dropFirst().map { $0.lowercased() }
            let expired = v.isEmpty || v.lowercased() == "deleted" || lowerAttrs.contains {
                $0 == "max-age=0" || $0.hasPrefix("max-age=-")
            }
            if expired {
                if let i = map[k] {
                    pairs[i] = ("", "")
                    map.removeValue(forKey: k)
                }
            } else if let i = map[k] {
                pairs[i] = (k, v)
            } else {
                map[k] = pairs.count
                pairs.append((k, v))
            }
        }
        return pairs.filter { !$0.0.isEmpty }.map { "\($0.0)=\($0.1)" }.joined(separator: "; ")
    }

    static func dictionary(from header: String) -> [String: String] {
        var d: [String: String] = [:]
        for (k, v) in parseHeader(header) { d[k] = v }
        return d
    }
}
