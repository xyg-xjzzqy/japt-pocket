package com.japt.pocket.v2.core.crypto

import java.net.URLDecoder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 完美校园（17wanxiao）登录加密工具（参考 Apache-2.0 开源项目 school-charge-open）：
 * - RSA-1024 PKCS1Padding 交换会话密钥；
 * - 3DES-CBC-PKCS5Padding（IV = "66666666"）加密逐字符密码与登录载荷；
 * - SHA-256 计算 `campusSign` 请求头。
 * 全部纯标准 JCA 实现，零第三方加密库依赖，支持 JVM 单元测试直接验证。
 */
object WanxiaoCrypto {

    private const val DEFAULT_IV = "66666666"

    data class RsaKeyMaterial(
        val publicKeyBase64: String,
        val privateKey: PrivateKey,
    )

    fun generateRsa1024(): RsaKeyMaterial {
        val gen = KeyPairGenerator.getInstance("RSA")
        gen.initialize(1024)
        val kp = gen.generateKeyPair()
        val pubB64 = Base64.getEncoder().encodeToString(kp.public.encoded)
        return RsaKeyMaterial(publicKeyBase64 = pubB64, privateKey = kp.private)
    }

    fun rsaDecrypt(cipherBase64: String, privateKey: PrivateKey): String {
        val bytes = Base64.getDecoder().decode(cipherBase64.replace("\n", "").replace("\r", "").trim())
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.DECRYPT_MODE, privateKey)
        return String(cipher.doFinal(bytes), Charsets.UTF_8)
    }

    /**
     * 使用服务端下发的 PEM / X.509 Base64 公钥进行 RSA PKCS#1 v1.5 加密（与 ecardh5 前端 JSEncrypt 等价）。
     */
    fun rsaEncryptWithPublicKey(plain: String, publicKeyPemOrBase64: String): String {
        val normalized = publicKeyPemOrBase64
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace("-----BEGIN RSA PUBLIC KEY-----", "")
            .replace("-----END RSA PUBLIC KEY-----", "")
            .replace(Regex("""\s+"""), "")
        require(normalized.isNotEmpty()) { "RSA 公钥为空" }
        val keyBytes = Base64.getDecoder().decode(normalized)
        val pubKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, pubKey)
        return Base64.getEncoder().encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    fun des3EncryptBase64(plain: String, key24: String, iv: String = DEFAULT_IV): String {
        require(key24.toByteArray(Charsets.UTF_8).size >= 24) { "3DES 密钥长度不足 24 字节" }
        val keyBytes = key24.toByteArray(Charsets.UTF_8).copyOf(24)
        val ivBytes = iv.toByteArray(Charsets.UTF_8).copyOf(8)
        val cipher = Cipher.getInstance("DESede/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "DESede"), IvParameterSpec(ivBytes))
        return Base64.getEncoder().encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    fun des3Decrypt(cipherBase64: String, key24: String, iv: String = DEFAULT_IV): String {
        val keyBytes = key24.toByteArray(Charsets.UTF_8).copyOf(24)
        val ivBytes = iv.toByteArray(Charsets.UTF_8).copyOf(8)
        val cipher = Cipher.getInstance("DESede/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "DESede"), IvParameterSpec(ivBytes))
        val raw = Base64.getDecoder().decode(cipherBase64.replace("\n", "").replace("\r", "").trim())
        return String(cipher.doFinal(raw), Charsets.UTF_8)
    }

    /** 完美校园登录接口要求将密码按字符逐个 3DES 加密成数组。 */
    fun encryptPasswordChars(password: String, key24: String): List<String> =
        password.map { ch -> des3EncryptBase64(ch.toString(), key24) }

    fun sha256Hex(raw: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    data class ParsedWanxiaoLink(
        val schoolCode: String? = null,
        val roomVerify: String? = null,
        val payProId: String? = null,
    )

    /** 从用户粘贴或扫码的完美校园电费链接中提取学校编码、房间编码与缴费项目 ID。 */
    fun parseWanxiaoLink(raw: String): ParsedWanxiaoLink {
        val s = raw.trim()
        if (s.isEmpty()) return ParsedWanxiaoLink()
        fun extract(vararg keys: String): String? {
            for (k in keys) {
                val m = Regex("""(?:[?&#]|^)$k=([^&#\s]+)""", RegexOption.IGNORE_CASE).find(s)
                val v = m?.groupValues?.get(1)?.trim()
                if (!v.isNullOrBlank()) {
                    return runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
                }
            }
            return null
        }
        return ParsedWanxiaoLink(
            schoolCode = extract("customercode", "schoolcode", "customerCode", "schoolCode"),
            roomVerify = extract("roomverify", "roomVerify", "roomid", "roomId"),
            payProId = extract("payProId", "payproid"),
        )
    }
}
