import Foundation
import CryptoKit
import CommonCrypto

/// 趣智蓝牙水表协议（对齐 Android 端 qzxy/QzxyBleProtocol.kt）：
/// - 二进制帧：`0x60 0x00 (data.size+3) 0x80 cmd 0x00 data[...] crc 0x16`
/// - 线上帧：`#` + 二进制帧大写 HEX 文本 + `\n`
enum QzxyBleFrame {
    static let head: UInt8 = 0x60
    static let tail: UInt8 = 0x16
    static let wireStart: UInt8 = 0x23   // '#'
    static let wireEnd: UInt8 = 0x0A     // '\n'
    private static let flag: UInt8 = 0x80
    private static let hexChars = Array("0123456789ABCDEF")

    static func build(cmd: UInt8, data: [UInt8] = []) -> [UInt8] {
        let len = data.count + 3
        var frame = [UInt8](repeating: 0, count: data.count + 8)
        frame[0] = head
        frame[1] = 0
        frame[2] = UInt8(truncatingIfNeeded: len)
        frame[3] = flag
        frame[4] = cmd
        frame[5] = 0
        for (i, b) in data.enumerated() { frame[6 + i] = b }
        var sum = 0
        for b in data { sum += Int(b) }
        frame[6 + data.count] = UInt8((sum + Int(flag) + Int(cmd)) % 256)
        frame[7 + data.count] = tail
        return frame
    }

    static func toWire(_ frame: [UInt8]) -> [UInt8] {
        let hex = Array(toHex(frame).utf8)
        var out = [UInt8](repeating: 0, count: hex.count + 2)
        out[0] = wireStart
        for (i, b) in hex.enumerated() { out[1 + i] = b }
        out[out.count - 1] = wireEnd
        return out
    }

    static func cmdToWire(cmd: UInt8, data: [UInt8] = []) -> [UInt8] {
        toWire(build(cmd: cmd, data: data))
    }

    static func verify(_ frame: [UInt8]) -> Bool {
        guard frame.count >= 8 else { return false }
        guard frame[0] == head else { return false }
        let len = Int(frame[2])
        guard frame.count == len + 5 else { return false }
        guard frame.last == tail else { return false }
        let dataLen = len - 3
        guard dataLen >= 0, 6 + dataLen <= frame.count - 2 else { return false }
        var sum = 0
        if dataLen > 0 {
            for i in 0..<dataLen { sum += Int(frame[6 + i]) }
        }
        let expected = (sum + Int(frame[3]) + Int(frame[4])) % 256
        return Int(frame[frame.count - 2]) == expected
    }

    static func parseWire(_ wire: [UInt8]) -> [UInt8]? {
        guard !wire.isEmpty, wire.last == wireEnd else { return nil }
        let start = (wire[0] == wireStart) ? 1 : 0
        let hexLen = wire.count - start - 1
        guard hexLen > 0, hexLen % 2 == 0 else { return nil }
        let hex = String(bytes: wire[start..<(start + hexLen)], encoding: .ascii) ?? ""
        guard let frame = fromHex(hex), verify(frame) else { return nil }
        return frame
    }

    static func cmdOf(_ frame: [UInt8]) -> UInt8 { frame.count > 4 ? frame[4] : 0 }

    static func payloadOf(_ frame: [UInt8]) -> [UInt8]? {
        guard verify(frame) else { return nil }
        let dataLen = Int(frame[2]) - 3
        guard dataLen >= 0, 6 + dataLen <= frame.count else { return nil }
        return Array(frame[6..<(6 + dataLen)])
    }

    static func toHex(_ bytes: [UInt8]) -> String {
        var s = ""
        s.reserveCapacity(bytes.count * 2)
        for b in bytes {
            s.append(hexChars[Int(b >> 4)])
            s.append(hexChars[Int(b & 0xF)])
        }
        return s
    }

    static func fromHex(_ hex: String) -> [UInt8]? {
        let chars = Array(hex)
        guard chars.count % 2 == 0 else { return nil }
        var out = [UInt8](repeating: 0, count: chars.count / 2)
        for i in 0..<out.count {
            guard let hi = hexDigit(chars[i * 2]), let lo = hexDigit(chars[i * 2 + 1]) else { return nil }
            out[i] = (hi << 4) | lo
        }
        return out
    }

    private static func hexDigit(_ c: Character) -> UInt8? {
        switch c {
        case "0"..."9": return UInt8(c.asciiValue! - 48)
        case "a"..."f": return UInt8(c.asciiValue! - 87)
        case "A"..."F": return UInt8(c.asciiValue! - 55)
        default: return nil
        }
    }
}

/// 0x23 状态查询应答解析。
struct QzxyBleQueryState: Equatable {
    var protocolType: String
    var randomNumber: String
    var state: Int
    var devType: Int
    var a1: Int
}

enum QzxyBleQueryParser {
    static func requestData() -> [UInt8] { [0] }

    static func parse(_ payload: [UInt8]) -> QzxyBleQueryState? {
        guard !payload.isEmpty, payload[0] == 0x80 else { return nil }
        if payload.count == 28 {
            return QzxyBleQueryState(
                protocolType: "",
                randomNumber: QzxyBleFrame.toHex(Array(payload[21..<23])),
                state: Int(payload[19]),
                devType: Int(payload[23]),
                a1: Int(payload[24])
            )
        }
        if payload.count >= 31 {
            return QzxyBleQueryState(
                protocolType: String(format: "%02X", payload[19]),
                randomNumber: QzxyBleFrame.toHex(Array(payload[24..<28])),
                state: Int(payload[28]),
                devType: Int(payload[29]),
                a1: Int(payload[30])
            )
        }
        return nil
    }
}

enum QzxyBleAckOutcome {
    case confirmed
    case rejected
    case unknown
}

enum QzxyBleAck {
    static func classify(_ payload: [UInt8]?, successCodes: Set<Int>) -> QzxyBleAckOutcome {
        guard let payload = payload, let first = payload.first else { return .unknown }
        return successCodes.contains(Int(first)) ? .confirmed : .rejected
    }

    /// 0x21 开阀：只有 0x80 是明确成功；0x81 等其它非空状态码均属明确拒绝（未启动）。
    static func classifyRate(_ payload: [UInt8]?) -> QzxyBleAckOutcome {
        classify(payload, successCodes: [0x80])
    }

    /// 0x22 关阀：只有 0x80（已关）与 0x81（本来已关）是明确成功。
    static func classifyClose(_ payload: [UInt8]?) -> QzxyBleAckOutcome {
        classify(payload, successCodes: [0x80, 0x81])
    }
}

// MARK: - 蓝牙签名字段（对齐 QzxyCrypto 的 klcxkjSign 系列）

extension QzxyCrypto {
    private static let bleOuterKey = "&key=sign-kailu-855c74a88b8b494187c99b08b8c9a744"

    /// 台账 MAC → 蓝牙连接地址（首字节最高两位置 1，无分隔大写）；已是广播地址则原样返回。
    static func connectAddressFor(ledgerMac: String) -> String {
        guard let canon = normalizeMacPlain(ledgerMac), let first = UInt8(canon.prefix(2), radix: 16) else { return ledgerMac }
        if (first & 0xC0) != 0 { return canon }
        return String(format: "%02X", first | 0xC0) + String(canon.dropFirst(2))
    }

    static func macType(devType: Int, a1: Int) -> String {
        String(format: "%02x%02x", devType & 0xFF, a1 & 0xFF)
    }

    private static func joinSortedParams(_ params: [(String, String)]) -> String {
        params.sorted { $0.0 < $1.0 }.map { $0.0 + $0.1 }.joined()
    }

    static func klcxkjSign(loginCode: String, raw: String) -> String? {
        if loginCode.isEmpty { return nil }
        let inner = md5Hex(raw + "&key=" + loginCode)
        return md5Hex(inner + bleOuterKey)
    }

    static func signBleRateOrder(loginCode: String, telephone: String, deviceId: String, xfModel: String, randomNumber: String) -> String? {
        klcxkjSign(loginCode: loginCode, raw: joinSortedParams([
            ("telephone", telephone), ("deviceId", deviceId), ("xfModel", xfModel), ("randomNumber", randomNumber.lowercased()),
        ]))
    }

    static func signBleUpload(loginCode: String, telephone: String, xfDataLower: String) -> String? {
        klcxkjSign(loginCode: loginCode, raw: joinSortedParams([
            ("loginCode", loginCode), ("telephone", telephone), ("xfData", xfDataLower.lowercased()),
        ]))
    }

    static func signBleFail(loginCode: String, telephone: String, consumeDate: String) -> String? {
        klcxkjSign(loginCode: loginCode, raw: joinSortedParams([
            ("consumeDate", consumeDate), ("loginCode", loginCode), ("telephone", telephone),
        ]))
    }

    // MARK: clData 解密（0x86 写回数据）

    private static let bleClDataAesKey = "20210118klcx@002"

    /// 解密 `/order/upload/bluetooth/data` 返回的 `clData` 明文（`<前缀>-<dataHex>`）。
    static func decryptClDataRaw(_ cipherBase64: String) -> String? {
        var t = cipherBase64
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
            .filter { !$0.isWhitespace && !$0.isNewline }
        if t.isEmpty { return nil }
        let rem = t.count % 4
        if rem != 0 { t += String(repeating: "=", count: 4 - rem) }
        guard let decoded = Data(base64Encoded: t, options: [.ignoreUnknownCharacters]), !decoded.isEmpty else { return nil }
        var decrypted: Data
        if decoded.count % 16 == 0, let dec = aesEcbDecryptNoPadding(decoded) {
            decrypted = dec
        } else {
            decrypted = decoded
        }
        let text = stripPaddingToText([UInt8](decrypted))
        return text.isEmpty ? nil : text
    }

    /// 从 `clData` 解密结果提取 0x86 写回 HEX（取 `-` 之后区段并校验偶数位合法 HEX）。
    static func decryptBleWriteBackHex(_ clData: String) -> String? {
        guard let plain = decryptClDataRaw(clData) else { return nil }
        let candidate: String
        if let dash = plain.range(of: "-") {
            candidate = String(plain[dash.upperBound...]).trimmed
        } else {
            candidate = plain.trimmed
        }
        guard !candidate.isEmpty, QzxyBleFrame.fromHex(candidate) != nil else { return nil }
        return candidate
    }

    private static func aesEcbDecryptNoPadding(_ data: Data) -> Data? {
        let key = Array(bleClDataAesKey.utf8)
        var out = Data(count: data.count + kCCBlockSizeAES128)
        let outCapacity = out.count
        var moved = 0
        let status = out.withUnsafeMutableBytes { outPtr -> CCCryptorStatus in
            data.withUnsafeBytes { inPtr -> CCCryptorStatus in
                key.withUnsafeBytes { keyPtr -> CCCryptorStatus in
                    // 必须是 AES-128-ECB（对齐 Android Cipher "AES/ECB/NoPadding"）：
                    // CommonCrypto 默认是 CBC，不传 kCCOptionECBMode 会解出乱码，导致 0x86 写回数据取不到。
                    CCCrypt(
                        CCOperation(kCCDecrypt), CCAlgorithm(kCCAlgorithmAES), CCOptions(kCCOptionECBMode),
                        keyPtr.baseAddress, key.count, nil,
                        inPtr.baseAddress, data.count,
                        outPtr.baseAddress, outCapacity, &moved
                    )
                }
            }
        }
        guard status == kCCSuccess else { return nil }
        out.removeSubrange(moved..<out.count)
        return out
    }

    private static func stripPaddingToText(_ decrypted: [UInt8]) -> String {
        let n = decrypted.count
        if n == 0 { return "" }
        let last = Int(decrypted[n - 1])
        var effective = decrypted
        if last >= 1 && last <= 16 && last <= n {
            let start = n - last
            var validPkcs7 = true
            var i = n - 1
            while i >= start {
                if Int(decrypted[i]) != last { validPkcs7 = false; break }
                i -= 1
            }
            if validPkcs7 {
                effective = Array(decrypted[0..<(n - last)])
            }
        }
        let zeroIndex = effective.firstIndex(of: 0)
        let end = zeroIndex ?? effective.count
        return String(bytes: effective[0..<end], encoding: .utf8) ?? ""
    }
}

// MARK: - 蓝牙结算上传响应分类（对齐 Android classifyQzxyBleUpload）

enum QzxyBleUploadStatus {
    case accepted
    case signatureRejected
    case rejected
    case uncertain
}

struct QzxyBleUploadDecision {
    let status: QzxyBleUploadStatus
    let message: String
}

enum QzxyBleUploadClassifier {
    /// 只有明确的 success=true 且无错误码或为已知可接受错误码（0/206/209）才算受理；
    /// 不能把 success=false、缺少 success 或错误码冲突当作成功，否则会清掉唯一的水表离线记录。
    static func classify(_ obj: [String: Any]) -> QzxyBleUploadDecision {
        guard let success = obj.zBool("success") else {
            return QzxyBleUploadDecision(status: .uncertain, message: "蓝牙结算上传响应缺少明确的 success，受理结果未确认，未清理本地水表记录，请靠近重试核对")
        }
        let code = obj.zInt("errorCode")
        let serverMsg = obj.zStr("errorMessage") ?? obj.zStr("msg") ?? obj.zStr("message")
        if success {
            if code == nil || [0, 206, 209].contains(code!) {
                return QzxyBleUploadDecision(status: .accepted, message: "")
            }
            if code == 170 {
                return QzxyBleUploadDecision(status: .signatureRejected, message: "结算签名校验未通过（170），请靠近水表重试")
            }
            return QzxyBleUploadDecision(
                status: .rejected,
                message: "蓝牙结算上传未获受理（错误码 \(code!)）\(serverMsg.map { "：\($0)" } ?? "")，未清理本地水表记录"
            )
        }
        let message: String
        if let c = code, let m = serverMsg {
            message = "蓝牙结算上传被拒绝（错误码 \(c)）：\(m)"
        } else if let c = code {
            message = "蓝牙结算上传被拒绝（错误码 \(c)），未清理本地水表记录"
        } else if let m = serverMsg {
            message = "蓝牙结算上传被拒绝：\(m)"
        } else {
            message = "蓝牙结算上传被服务端拒绝，未清理本地水表记录"
        }
        return QzxyBleUploadDecision(status: .rejected, message: message)
    }
}
