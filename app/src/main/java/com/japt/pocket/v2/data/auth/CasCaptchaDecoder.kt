package com.japt.pocket.v2.data.auth

import android.graphics.BitmapFactory
import android.util.Base64

/**
 * 把 CAS `/kaptcha` 返回的 `data:image/png;base64,...` 解码为位图并交给 [CasCaptchaSolver]。
 * 与网络/存储无关；供后台无感续签与登录页共用。
 */
object CasCaptchaDecoder {

    /** @return 识别结果；base64 损坏、图片无法解码或字形不符合已知样式时返回 null。 */
    fun solve(content: String): CasCaptchaSolver.Solution? {
        val raw = content.substringAfter("base64,", missingDelimiterValue = "")
        if (raw.isBlank()) return null
        val bytes = runCatching { Base64.decode(raw, Base64.DEFAULT) }.getOrNull() ?: return null
        val bitmap = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() ?: return null
        try {
            val width = bitmap.width
            val height = bitmap.height
            if (width <= 0 || height <= 0) return null
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            return CasCaptchaSolver.solveArgb(pixels, width, height)
        } finally {
            bitmap.recycle()
        }
    }
}
