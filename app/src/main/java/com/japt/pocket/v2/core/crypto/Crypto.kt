package com.japt.pocket.v2.core.crypto

import java.math.BigInteger
import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher

object Crypto {

    private const val PKCS1_TRANSFORMATION = "RSA/ECB/PKCS1Padding"

    /** 联奕 CAS 公钥：十六进制 modulus + exponent。 */
    fun rsaPublicKeyFromHex(modulusHex: String, exponentHex: String): RSAPublicKey {
        val spec = RSAPublicKeySpec(BigInteger(modulusHex, 16), BigInteger(exponentHex, 16))
        return KeyFactory.getInstance("RSA").generatePublic(spec) as RSAPublicKey
    }

    /**
     * 联奕 CAS 前端 jsbn 同款无填充（textbook）小端 RSA 加密，输出小写十六进制。
     */
    fun encryptRawHex(plain: String, publicKey: RSAPublicKey): String {
        val bytes = plain.toByteArray(Charsets.UTF_8)
        val message = BigInteger(1, bytes.reversedArray())
        val cipher = message.modPow(publicKey.publicExponent, publicKey.modulus)
        val digits = ((cipher.bitLength() + 15) / 16).coerceAtLeast(1)
        return cipher.toString(16).padStart(4 * digits, '0')
    }

    /**
     * 正方教务（jwglxt）`/xtgl/login_getPublicKey.html` 返回的 Base64 modulus + exponent 公钥。
     */
    fun rsaPublicKeyFromBase64(modulusBase64: String, exponentBase64: String): RSAPublicKey {
        val decoder = Base64.getDecoder()
        val modulus = BigInteger(1, decoder.decode(modulusBase64.trim()))
        val exponent = BigInteger(1, decoder.decode(exponentBase64.trim()))
        return KeyFactory.getInstance("RSA")
            .generatePublic(RSAPublicKeySpec(modulus, exponent)) as RSAPublicKey
    }

    /**
     * 正方教务原生登录 RSA/PKCS#1 v1.5 加密，输出标准 Base64（与正方 `rsa.js` `hex2b64(rsaKey.encrypt(mm))` 一致）。
     */
    fun encryptZfPassword(
        plain: String,
        modulusBase64: String,
        exponentBase64: String,
    ): String {
        val publicKey = rsaPublicKeyFromBase64(modulusBase64, exponentBase64)
        val cipher = Cipher.getInstance(PKCS1_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(encrypted)
    }
}
