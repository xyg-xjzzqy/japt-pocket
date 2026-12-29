import Foundation

/// 纯 Swift 大数 + Montgomery 模幂，用于联奕 CAS 的「无填充教科书式 RSA」：
/// 密文 = (小端字节序明文整数) ^ e mod n，输出小写十六进制（与 Android 端 Crypto.encryptRawHex 完全一致）。
/// 只负责 RSA 原始加密，不用于任何签名/对称加密。
enum RSA {

    /// - Parameters:
    ///   - plain: 明文（UTF-8 字节，按小端解释为整数）
    ///   - modulusHex: 十六进制 modulus
    ///   - exponentHex: 十六进制 exponent
    /// - Returns: 小写十六进制密文，左侧按 16 位（4 个 hex）对齐补零。
    static func encryptRawHex(plain: String, modulusHex: String, exponentHex: String) -> String {
        let n = BigNumber(hex: modulusHex)
        let e = BigNumber(hex: exponentHex)
        let bytes = Array(plain.utf8)
        // BigInteger(1, bytes.reversedArray())：UTF-8 字节反转后按大端解释
        let m = BigNumber(bytesBigEndian: Array(bytes.reversed()))
        let c = modPow(base: m, exponent: e, modulus: n)
        let hex = c.hexString
        let digits = max(1, (c.bitLength + 15) / 16)
        let width = digits * 4
        if hex.count >= width { return hex }
        return String(repeating: "0", count: width - hex.count) + hex
    }

    // MARK: - 无符号大整数（小端 32 位 limb）

    struct BigNumber: Equatable {
        var limbs: [UInt32]

        init(limbs: [UInt32]) {
            self.limbs = limbs
            normalize()
        }

        init(uint: UInt32) {
            self.limbs = uint == 0 ? [] : [uint]
        }

        init(hex: String) {
            var s = hex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if s.hasPrefix("0x") { s.removeFirst(2) }
            if s.count % 2 == 1 { s = "0" + s }
            var bytes: [UInt8] = []
            var idx = s.startIndex
            while idx < s.endIndex, let next = s.index(idx, offsetBy: 2, limitedBy: s.endIndex), next > idx {
                if let b = UInt8(s[idx..<next], radix: 16) { bytes.append(b) }
                idx = next
            }
            self.init(bytesBigEndian: bytes)
        }

        init(bytesBigEndian bytes: [UInt8]) {
            var out: [UInt32] = []
            var i = bytes.count
            while i > 0 {
                var v: UInt32 = 0
                var shift: UInt32 = 0
                var k = 0
                while k < 4 && i > 0 {
                    i -= 1
                    v |= UInt32(bytes[i]) << shift
                    shift += 8
                    k += 1
                }
                out.append(v)
            }
            self.limbs = out
            normalize()
        }

        mutating func normalize() {
            while let last = limbs.last, last == 0 { limbs.removeLast() }
        }

        var isZero: Bool { limbs.isEmpty }

        var bitLength: Int {
            guard let top = limbs.last else { return 0 }
            return limbs.count * 32 - top.leadingZeroBitCount
        }

        func bit(_ index: Int) -> Bool {
            let limb = index / 32
            guard limb < limbs.count else { return false }
            return (limbs[limb] >> UInt32(index % 32)) & 1 == 1
        }

        var hexString: String {
            guard let top = limbs.last else { return "0" }
            var s = String(top, radix: 16)
            for l in limbs.dropLast().reversed() {
                s += String(format: "%08x", l)
            }
            return s
        }
    }

    // MARK: - Montgomery 模幂

    private static func validate(_ modulus: [UInt32]) -> Bool {
        !modulus.isEmpty && modulus[0] % 2 == 1
    }

    private static func compare(_ a: [UInt32], _ b: [UInt32]) -> Int {
        let n = max(a.count, b.count)
        var i = n - 1
        while i >= 0 {
            let av: UInt32 = i < a.count ? a[i] : 0
            let bv: UInt32 = i < b.count ? b[i] : 0
            if av != bv { return av < bv ? -1 : 1 }
            i -= 1
        }
        return 0
    }

    /// a -= b（等长 limb，忽略最终借位）
    private static func subtractInPlace(_ a: inout [UInt32], _ b: [UInt32]) {
        var borrow: UInt64 = 0
        for i in 0..<a.count {
            let ai = UInt64(a[i])
            let bi = UInt64(b[i]) + borrow
            if ai >= bi {
                a[i] = UInt32(truncatingIfNeeded: ai - bi)
                borrow = 0
            } else {
                a[i] = UInt32(truncatingIfNeeded: (1 << 32) + ai - bi)
                borrow = 1
            }
        }
    }

    private static func pad(_ a: [UInt32], _ k: Int) -> [UInt32] {
        var r = [UInt32](repeating: 0, count: k)
        for i in 0..<min(k, a.count) { r[i] = a[i] }
        return r
    }

    private static func inverseMod2Pow32(_ n0: UInt32) -> UInt32 {
        // Newton 迭代求 n0 的逆元（mod 2^32）
        var x: UInt32 = 1
        for _ in 0..<5 {
            x = x &* (2 &- n0 &* x)
        }
        return 0 &- x // -n0^{-1} mod 2^32
    }

    /// R^2 mod n，其中 R = 2^(32k)
    private static func computeR2(_ n: [UInt32]) -> [UInt32] {
        let k = n.count
        var r = [UInt32](repeating: 0, count: k)
        r[0] = 1
        if compare(r, n) >= 0 { subtractInPlace(&r, n) }
        for _ in 0..<(64 * k) {
            var carry: UInt32 = 0
            for i in 0..<k {
                let v = (UInt64(r[i]) << 1) | UInt64(carry)
                r[i] = UInt32(truncatingIfNeeded: v)
                carry = UInt32(truncatingIfNeeded: v >> 32)
            }
            if carry != 0 || compare(r, n) >= 0 {
                subtractInPlace(&r, n)
            }
        }
        return r
    }

    /// CIOS Montgomery 乘法：返回 a * b * R^-1 mod n
    private static func montMul(_ a: [UInt32], _ b: [UInt32], _ n: [UInt32], _ n0inv: UInt32) -> [UInt32] {
        let k = n.count
        var t = [UInt32](repeating: 0, count: k + 2)
        for i in 0..<k {
            var c: UInt64 = 0
            let ai = UInt64(a[i])
            for j in 0..<k {
                let uv = UInt64(t[j]) + ai * UInt64(b[j]) + c
                t[j] = UInt32(truncatingIfNeeded: uv)
                c = uv >> 32
            }
            var uv = UInt64(t[k]) + c
            t[k] = UInt32(truncatingIfNeeded: uv)
            t[k + 1] = UInt32(truncatingIfNeeded: uv >> 32)

            let m = t[0] &* n0inv
            var c2: UInt64 = (UInt64(t[0]) + UInt64(m) * UInt64(n[0])) >> 32
            for j in 1..<k {
                let uv2 = UInt64(t[j]) + UInt64(m) * UInt64(n[j]) + c2
                t[j - 1] = UInt32(truncatingIfNeeded: uv2)
                c2 = uv2 >> 32
            }
            uv = UInt64(t[k]) + c2
            t[k - 1] = UInt32(truncatingIfNeeded: uv)
            t[k] = t[k + 1] &+ UInt32(truncatingIfNeeded: uv >> 32)
            t[k + 1] = 0
        }
        var r = Array(t[0..<k])
        if t[k] != 0 || compare(r, n) >= 0 {
            subtractInPlace(&r, n)
        }
        return r
    }

    static func modPow(base: BigNumber, exponent: BigNumber, modulus: BigNumber) -> BigNumber {
        let n = modulus.limbs
        guard validate(n) else { return BigNumber(uint: 0) }
        let k = n.count
        let n0inv = inverseMod2Pow32(n[0])
        let r2 = computeR2(n)
        let one = pad([1], k)
        let oneM = montMul(r2, one, n, n0inv) // R mod n

        var baseLimbs = base.limbs
        if baseLimbs.count > k || compare(pad(baseLimbs, k), n) >= 0 {
            // 明文远小于模数；极端情况下简单约减
            baseLimbs = pad(baseLimbs, k)
            var guardCount = 0
            while compare(baseLimbs, n) >= 0 && guardCount < 10000 {
                subtractInPlace(&baseLimbs, n)
                guardCount += 1
            }
        }
        let baseM = montMul(pad(baseLimbs, k), r2, n, n0inv)

        var result = oneM
        let eBits = exponent.bitLength
        if eBits > 0 {
            var i = eBits - 1
            while i >= 0 {
                result = montMul(result, result, n, n0inv)
                if exponent.bit(i) {
                    result = montMul(result, baseM, n, n0inv)
                }
                i -= 1
            }
        }
        let out = montMul(result, one, n, n0inv)
        return BigNumber(limbs: out)
    }
}
