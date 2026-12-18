package com.japt.pocket.v2.core.qr

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.Result
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.GenericMultipleBarcodeReader
import com.google.zxing.multi.qrcode.QRCodeMultiReader

/**
 * 超轻纯 Java 二维码/条码解码器（基于 ZXing Core，零 native .so 体积负担）。
 * 支持相机 Y 平面实时解码、相册图片解码，以及趣智校园 / 胖乖生活 / 完美校园设备码解析。
 */
object QrDecoder {
    private val FORMATS = listOf(
        BarcodeFormat.QR_CODE,
        BarcodeFormat.DATA_MATRIX,
        BarcodeFormat.CODE_128,
        BarcodeFormat.CODE_39,
    )
    private val HEX_12 = Regex("[0-9A-F]{12}")
    private val HEX_12_FIND = Regex("(?:[0-9A-Fa-f]{2}[:\\-]?){5}[0-9A-Fa-f]{2}")

    /** 从趣智校园设备贴纸或纯 MAC 文本中提取 12 位大写无冒号 MAC。 */
    fun parseQzxyMac(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val afterComma = text.substringAfterLast(',').trim().replace(":", "").replace("-", "").uppercase()
        if (HEX_12.matches(afterComma)) return afterComma
        val stripped = text.replace(":", "").replace("-", "").uppercase()
        if (HEX_12.matches(stripped)) return stripped
        val embedded = HEX_12_FIND.find(text)?.value?.replace(":", "")?.replace("-", "")?.uppercase()
        return embedded?.takeIf { HEX_12.matches(it) }
    }

    /** 相机 Y 平面亮度帧实时解码，返回原始二维码文本。 */
    fun decodeCameraFrame(
        y: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int,
        rotationDegrees: Int,
        accept: (String) -> String? = { it.trim().takeIf(String::isNotBlank) },
    ): String? {
        if (width <= 0 || height <= 0 || rowStride < width || (height - 1L) * rowStride + width > y.size) {
            return null
        }
        val frame = rotate(y, width, height, rotationDegrees, rowStride)
        return decode(frame.toLuminanceSource(), tryHarder = false, accept = accept)
    }

    /** 相册 Bitmap 解码（自动限缩大图并启用 TRY_HARDER）。 */
    fun decodeBitmap(
        bitmap: Bitmap,
        accept: (String) -> String? = { it.trim().takeIf(String::isNotBlank) },
    ): String? {
        val maxSide = 1600
        val scale = minOf(1f, maxSide.toFloat() / maxOf(bitmap.width, bitmap.height))
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            bitmap
        }
        return try {
            val w = scaled.width
            val h = scaled.height
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            if (w <= 0 || h <= 0) null
            else decode(RGBLuminanceSource(w, h, pixels), tryHarder = true, accept = accept)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    private fun decode(
        source: LuminanceSource,
        tryHarder: Boolean,
        accept: (String) -> String?,
    ): String? {
        val hints = mutableMapOf<DecodeHintType, Any>(DecodeHintType.POSSIBLE_FORMATS to FORMATS)
        if (tryHarder) hints[DecodeHintType.TRY_HARDER] = true
        val reader = MultiFormatReader().apply { setHints(hints) }
        return try {
            val normal = BinaryBitmap(HybridBinarizer(source))
            val first = decodeOrNull { reader.decodeWithState(normal) }
            first?.text?.let(accept)?.let { return it }

            val inverted = BinaryBitmap(HybridBinarizer(source.invert()))
            val firstInv = decodeOrNull { reader.decodeWithState(inverted) }
            firstInv?.text?.let(accept)?.let { return it }

            val qrMulti = QRCodeMultiReader()
            for (img in listOf(normal, inverted)) {
                decodeOrNull { qrMulti.decodeMultiple(img, hints) }
                    ?.firstNotNullOfOrNull { accept(it.text) }
                    ?.let { return it }
            }
            if (first == null && firstInv == null) return null
            val generic = GenericMultipleBarcodeReader(reader)
            fun others(img: BinaryBitmap, initial: Result?): String? =
                if (initial == null) null
                else decodeOrNull { generic.decodeMultiple(img, hints) }?.firstNotNullOfOrNull { accept(it.text) }
            others(normal, first) ?: others(inverted, firstInv)
        } finally {
            reader.reset()
        }
    }

    private inline fun <T> decodeOrNull(block: () -> T): T? = try {
        block()
    } catch (_: Exception) {
        null
    }

    internal fun rotate(
        bytes: ByteArray,
        width: Int,
        height: Int,
        degrees: Int,
        rowStride: Int = width,
    ): Rotated {
        val deg = ((degrees % 360) + 360) % 360
        if (deg != 90 && deg != 180 && deg != 270) return Rotated(bytes, width, height, rowStride)
        val out = ByteArray(width * height)
        when (deg) {
            90 -> {
                for (srcY in 0 until height) {
                    val start = srcY * rowStride
                    for (srcX in 0 until width) {
                        out[srcX * height + height - 1 - srcY] = bytes[start + srcX]
                    }
                }
                return Rotated(out, height, width)
            }
            180 -> {
                for (srcY in 0 until height) {
                    val start = srcY * rowStride
                    val dst = (height - srcY) * width - 1
                    for (srcX in 0 until width) {
                        out[dst - srcX] = bytes[start + srcX]
                    }
                }
                return Rotated(out, width, height)
            }
            270 -> {
                for (srcY in 0 until height) {
                    val start = srcY * rowStride
                    for (srcX in 0 until width) {
                        out[(width - 1 - srcX) * height + srcY] = bytes[start + srcX]
                    }
                }
                return Rotated(out, height, width)
            }
        }
        return Rotated(bytes, width, height, rowStride)
    }

    internal class Rotated(
        val bytes: ByteArray,
        val width: Int,
        val height: Int,
        private val rowStride: Int = width,
    ) {
        fun toLuminanceSource(): LuminanceSource =
            PlanarYUVLuminanceSource(bytes, rowStride, height, 0, 0, width, height, false)
    }
}
