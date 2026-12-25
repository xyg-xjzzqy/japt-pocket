package com.japt.pocket.v2.feature.campuscode

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 纯原生 ZXing 二维码位图生成器（复用项目已引入的 `com.google.zxing:core`）：
 * 在 `Dispatchers.Default` 上渲染高对比黑白二维码，与 ecardh5 `QrcodeVue(level="L")` 保持一致。
 */
internal object QrBitmapGenerator {

    suspend fun generateQrBitmap(
        content: String,
        sizePx: Int = 720,
    ): ImageBitmap? = withContext(Dispatchers.Default) {
        val text = content.trim()
        if (text.isEmpty() || sizePx <= 0) return@withContext null
        runCatching {
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
                EncodeHintType.MARGIN to 1,
            )
            val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val w = matrix.width
            val h = matrix.height
            val pixels = IntArray(w * h)
            for (y in 0 until h) {
                val offset = y * w
                for (x in 0 until w) {
                    pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565).apply {
                setPixels(pixels, 0, w, 0, 0, w, h)
            }.asImageBitmap()
        }.getOrNull()
    }
}
