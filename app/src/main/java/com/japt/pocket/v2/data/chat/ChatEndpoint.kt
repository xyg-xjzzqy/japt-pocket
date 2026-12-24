package com.japt.pocket.v2.data.chat

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * 聊天服务的运行时入口。
 *
 * 入口只以受掩码保护的数值片段存在于安装包中，避免被静态扫描直接提取。
 * 这是提高逆向成本的混淆层，不是服务端鉴权或访问控制的替代品。
 */
internal object ChatEndpoint {
    private const val SEED_A = 0x6D2B79F5
    private const val SEED_B = -1640531527
    private const val SEED_C = -2048144789
    private val ENCODED = intArrayOf(172, 110, 16, 118, 138, 119, 25, 134, 17, 36, 103, 242, 175, 160)

    internal fun host(): String = decodeEndpoint(ENCODED)

    fun resolve(): HttpUrl = ("https://" + host()).toHttpUrl()

    /**
     * 解码步骤：去位置掩码 → 还原滚动偏移 → 去每索引流密钥。
     * 解码算法独立供单元测试验证，不在日志或异常中输出还原后的入口。
     */
    internal fun decodeEndpoint(encoded: IntArray, seedA: Int = SEED_A, seedB: Int = SEED_B, seedC: Int = SEED_C): String {
        val bytes = ByteArray(encoded.size)
        var rolling = 0
        for (index in encoded.indices) {
            var word = seedB xor ((index + 1) * seedC)
            word = word xor (word shl 13)
            word = word xor (word ushr 17)
            word = word xor (word shl 5)
            val mask = (word xor seedA) and 0xFF
            rolling = (rolling * 31 + 17) and 0xFF
            val value = encoded[index] xor ((index * 73 + 0x5A) and 0xFF)
            bytes[index] = (((value - rolling) and 0xFF) xor mask).toByte()
        }
        return bytes.toString(Charsets.UTF_8)
    }
}
