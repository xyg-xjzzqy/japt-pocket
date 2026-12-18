package com.japt.pocket.v2.domain.auth

object LoginInput {

    const val MAX_RSA_BYTES = 109

    sealed class Issue {
        abstract val message: String
        open val fixableByHalfWidth: Boolean = false

        data object FullWidth : Issue() {
            override val message = "检测到全角字符（中文输入法全角状态），请切回英文或点击「转为半角」"
            override val fixableByHalfWidth = true
        }

        data object NonAscii : Issue() {
            override val message = "检测到中文或非英文字符，认证仅接受英文、数字和半角符号"
        }

        data class TooLong(val bytes: Int) : Issue() {
            override val message = "输入过长（$bytes 字节，单次上限 $MAX_RSA_BYTES 字节），请检查是否粘贴了多余内容"
        }
    }

    fun inspect(text: String): Issue? {
        if (text.isEmpty()) return null
        val bytes = text.toByteArray(Charsets.UTF_8).size
        if (bytes > MAX_RSA_BYTES) return Issue.TooLong(bytes)
        var hasNonAscii = false
        for (ch in text) {
            if (isFullWidthAscii(ch)) return Issue.FullWidth
            if (ch.code > 0x7F) hasNonAscii = true
        }
        return if (hasNonAscii) Issue.NonAscii else null
    }

    private fun isFullWidthAscii(ch: Char): Boolean =
        ch.code in 0xFF01..0xFF5E || ch.code == 0x3000

    fun toHalfWidth(text: String): String = buildString {
        text.forEach { ch ->
            when (val code = ch.code) {
                0x3000 -> append(' ')
                in 0xFF01..0xFF5E -> append((code - 0xFEE0).toChar())
                else -> append(ch)
            }
        }
    }
}
