package com.japt.pocket.v2.data.qzxy

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * 趣智校园（v3-api.china-qzxy.cn）签名、设备域 AES 解密与 MAC 换算工具（基于 MIT 开源项目 yehu-imei/linyu，纯 Kotlin 零 native .so）：
 * - 登录密码：MD5 后取后 10 位大写；
 * - 短信验证码 secret：MD5(手机号前3位 + 后4位 + "klcx")；
 * - 蓝牙水表签名：双层嵌套 MD5（内层 raw + "&key=" + loginCode，外层固定密钥）；
 * - 蓝牙结算写回 `clData`：AES-128-ECB（密钥 `20210118klcx@002`）解密后取 `-` 后段 HEX。
 */
object QzxyCrypto {
    private const val BLE_OUTER_KEY = "&key=sign-kailu-855c74a88b8b494187c99b08b8c9a744"
    private const val BLE_CLDATA_AES_KEY = "20210118klcx@002"
    private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun md5Hex(input: String): String =
        MessageDigest.getInstance("MD5")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** 趣智登录/改密密码格式：MD5 后取后 10 位大写。 */
    fun encryptPassword(rawPassword: String): String {
        val hash = md5Hex(rawPassword)
        return hash.takeLast(10).uppercase()
    }

    /** 发送短信验证码的动态签名参数 secret。 */
    fun smsSecret(telephone: String): String {
        val clean = telephone.trim()
        require(clean.length == 11) { "请输入 11 位手机号" }
        return md5Hex(clean.take(3) + clean.takeLast(4) + "klcx")
    }

    fun normalizeMacPlain(raw: String): String? {
        val plain = raw.replace(":", "").replace("-", "").trim().uppercase()
        return if (plain.length == 12 && plain.all { it in "0123456789ABCDEF" }) plain else null
    }

    fun normalizeMacColon(raw: String): String? =
        normalizeMacPlain(raw)?.chunked(2)?.joinToString(":")

    /**
     * 广播地址 → 台账 MAC（清除首字节最高两位 0xC0）。
     * 本来就是公开地址（最高两位已为 0）时返回 null。
     */
    fun publicAddressOf(mac: String): String? {
        val canon = normalizeMacPlain(mac) ?: return null
        val first = canon.substring(0, 2).toIntOrNull(16) ?: return null
        if ((first and 0xC0) == 0) return null
        return "%02X".format(first and 0x3F) + canon.substring(2)
    }

    /**
     * 台账 MAC → 蓝牙连接地址（首字节最高两位置 1，无分隔大写）。
     * 若输入已是广播地址（最高两位非 0），则直接返回归一化后的值。
     */
    fun connectAddressFor(ledgerMac: String): String {
        val canon = normalizeMacPlain(ledgerMac) ?: return ledgerMac
        val first = canon.substring(0, 2).toIntOrNull(16) ?: return canon
        if ((first and 0xC0) != 0) return canon
        return "%02X".format(first or 0xC0) + canon.substring(2)
    }

    /**
     * `/device/info/mac` 查询候选顺序：
     * 1) 原样冒号 MAC（台账 == 广播地址的学校首次即命中，无额外请求）；
     * 2) 广播地址派生的公开台账 MAC（小写无冒号及冒号两种写法）。
     */
    fun macLookupVariants(rawMac: String): List<String> {
        val canon = normalizeMacPlain(rawMac) ?: return listOf(rawMac)
        val out = LinkedHashSet<String>()
        normalizeMacColon(canon)?.let { out += it }
        publicAddressOf(canon)?.let { pub ->
            out += pub.lowercase()
            normalizeMacColon(pub)?.let { out += it }
        }
        return out.toList()
    }

    /** 解密 `/order/upload/bluetooth/data` 返回的 `clData` 明文（`<前缀>-<dataHex>`）。 */
    fun decryptClDataRaw(cipherBase64: String): String? {
        if (cipherBase64.isBlank()) return null
        return runCatching {
            val decoded = base64Decode(cipherBase64)
            val decrypted = if (decoded.isNotEmpty() && decoded.size % 16 == 0) {
                aesEcbDecrypt(decoded) ?: decoded
            } else {
                decoded
            }
            stripPaddingToText(decrypted).takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    /** 从 `clData` 解密结果提取 0x86 写回 HEX（取 `-` 之后区段并校验偶数位合法 HEX）。 */
    fun decryptBleWriteBackHex(clData: String): String? {
        val plain = decryptClDataRaw(clData) ?: return null
        val candidate = (if ('-' in plain) plain.substringAfter('-') else plain).trim()
        if (candidate.isEmpty() || QzxyBleFrame.fromHex(candidate) == null) return null
        return candidate
    }

    private fun aesEcbDecrypt(data: ByteArray): ByteArray? = runCatching {
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(BLE_CLDATA_AES_KEY.toByteArray(Charsets.US_ASCII), "AES"))
        cipher.doFinal(data)
    }.getOrNull()

    private fun stripPaddingToText(decrypted: ByteArray): String {
        val n = decrypted.size
        if (n == 0) return ""
        val last = decrypted[n - 1].toInt() and 0xFF
        var effective = decrypted
        // PKCS#7 填充长度只可能落在 AES 块长 1..16 内；非有效填充时回退原始去零字节，避免误返回空串。
        if (last in 1..16 && last <= n) {
            val start = n - last
            var validPad = true
            for (i in n - 1 downTo start) {
                if ((decrypted[i].toInt() and 0xFF) != last) {
                    validPad = false
                    break
                }
            }
            if (validPad) {
                effective = decrypted.copyOf(n - last)
            }
        }
        val zeroIndex = effective.indexOfFirst { it.toInt() == 0 }
        val end = if (zeroIndex >= 0) zeroIndex else effective.size
        return String(effective, 0, end, Charsets.UTF_8)
    }

    private fun base64Decode(input: String): ByteArray {
        val out = ByteArrayOutputStream()
        val quad = IntArray(4)
        var cnt = 0
        for (rawCh in input) {
            if (rawCh == '\r' || rawCh == '\n' || rawCh == ' ' || rawCh == '\t') continue
            if (rawCh == '=') break
            val ch = when (rawCh) {
                '-' -> '+'
                '_' -> '/'
                else -> rawCh
            }
            val idx = B64_ALPHABET.indexOf(ch)
            if (idx < 0) break
            quad[cnt++] = idx
            if (cnt == 4) {
                out.write(((quad[0] shl 2) or ((quad[1] and 0x30) shr 4)) and 0xFF)
                out.write((((quad[1] and 0x0F) shl 4) or ((quad[2] and 0x3C) shr 2)) and 0xFF)
                out.write((((quad[2] and 0x03) shl 6) or quad[3]) and 0xFF)
                cnt = 0
            }
        }
        if (cnt == 2) {
            out.write(((quad[0] shl 2) or ((quad[1] and 0x30) shr 4)) and 0xFF)
        } else if (cnt == 3) {
            out.write(((quad[0] shl 2) or ((quad[1] and 0x30) shr 4)) and 0xFF)
            out.write((((quad[1] and 0x0F) shl 4) or ((quad[2] and 0x3C) shr 2)) and 0xFF)
        }
        return out.toByteArray()
    }

    fun macType(devType: Int, a1: Int): String =
        "%02x%02x".format(devType and 0xFF, a1 and 0xFF)

    private fun joinSortedParams(params: Map<String, String?>): String =
        params.keys.sorted().joinToString("") { k ->
            val v = params[k] ?: return@joinToString ""
            k + v
        }

    fun klcxkjSign(loginCode: String, raw: String): String? {
        if (loginCode.isBlank()) return null
        val inner = md5Hex("$raw&key=$loginCode")
        return md5Hex(inner + BLE_OUTER_KEY)
    }

    fun signBleRateOrder(
        loginCode: String,
        telephone: String,
        deviceId: String,
        xfModel: String,
        randomNumber: String,
    ): String? = klcxkjSign(
        loginCode = loginCode,
        raw = joinSortedParams(
            mapOf(
                "telephone" to telephone,
                "deviceId" to deviceId,
                "xfModel" to xfModel,
                "randomNumber" to randomNumber.lowercase(),
            ),
        ),
    )

    fun signBleUpload(
        loginCode: String,
        telephone: String,
        xfDataLower: String,
    ): String? = klcxkjSign(
        loginCode = loginCode,
        raw = joinSortedParams(
            mapOf(
                "loginCode" to loginCode,
                "telephone" to telephone,
                "xfData" to xfDataLower.lowercase(),
            ),
        ),
    )

    fun signBleFail(
        loginCode: String,
        telephone: String,
        consumeDate: String,
    ): String? = klcxkjSign(
        loginCode = loginCode,
        raw = joinSortedParams(
            mapOf(
                "consumeDate" to consumeDate,
                "loginCode" to loginCode,
                "telephone" to telephone,
            ),
        ),
    )
}
