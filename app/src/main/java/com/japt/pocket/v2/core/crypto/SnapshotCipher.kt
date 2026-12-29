package com.japt.pocket.v2.core.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

interface TextCipher {
    fun encrypt(plainText: String): String
    fun decrypt(cipherText: String): String?
}

/**
 * 基于 Android Keystore AES-256-GCM 的本地快照加密器。
 * 密文格式：`Base64(iv[12] || ciphertext+tag)`。
 */
@Singleton
class AndroidKeystoreCipher @Inject constructor() : TextCipher {

    @Volatile
    private var cachedKey: SecretKey? = null

    override fun encrypt(plainText: String): String {
        val plainBytes = plainText.toByteArray(Charsets.UTF_8)
        return try {
            encryptWithKey(getOrCreateKey(), plainBytes)
        } catch (e: java.security.GeneralSecurityException) {
            cachedKey = null
            encryptWithKey(getOrCreateKey(), plainBytes)
        }
    }

    override fun decrypt(cipherText: String): String? {
        val combined = runCatching { Base64.getDecoder().decode(cipherText) }.getOrNull() ?: return null
        if (combined.size <= IV_BYTES) return null
        val iv = combined.copyOfRange(0, IV_BYTES)
        val body = combined.copyOfRange(IV_BYTES, combined.size)
        return runCatching { decryptWithKey(getOrCreateKey(), iv, body) }.getOrElse {
            // 若缓存密钥句柄失效，刷新一次 Keystore 密钥句柄后重试解密。
            cachedKey = null
            runCatching { decryptWithKey(getOrCreateKey(), iv, body) }.getOrNull()
        }
    }

    private fun encryptWithKey(key: SecretKey, plainBytes: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plainBytes)
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return Base64.getEncoder().encodeToString(combined)
    }

    private fun decryptWithKey(key: SecretKey, iv: ByteArray, body: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return String(cipher.doFinal(body), Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        synchronized(this) {
            cachedKey?.let { return it }
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = runCatching { keyStore.getKey(KEY_ALIAS, null) as? SecretKey }.getOrNull()
            if (existing != null) {
                cachedKey = existing
                return existing
            }

            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            generator.init(spec)
            return generator.generateKey().also { cachedKey = it }
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "japt_pocket_v2_snapshot_aes"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
