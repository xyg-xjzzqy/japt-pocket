package com.japt.pocket.v2.core.qr

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.Reader
import com.google.zxing.Result
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.datamatrix.DataMatrixReader
import com.google.zxing.multi.GenericMultipleBarcodeReader
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import com.google.zxing.oned.Code128Reader
import com.google.zxing.oned.Code39Reader
import com.google.zxing.qrcode.QRCodeReader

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
    private val QR_HINTS: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.CHARACTER_SET to "UTF-8",
    )
    private val MULTI_HINTS_NORMAL: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to FORMATS,
        DecodeHintType.CHARACTER_SET to "UTF-8",
    )
    private val MULTI_HINTS_HARDER: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to FORMATS,
        DecodeHintType.CHARACTER_SET to "UTF-8",
        DecodeHintType.TRY_HARDER to true,
    )

    /** 仅组合业务实际支持的 4 种解码器，替代全量 MultiFormatReader，便于 R8 裁掉 Aztec/PDF417/RSS/UPC 等冗余解码器并免除每帧重建。 */
    private class ScopedBarcodeReader : Reader {
        private val readers: Array<Reader> = arrayOf(
            QRCodeReader(),
            DataMatrixReader(),
            Code128Reader(),
            Code39Reader(),
        )

        override fun decode(image: BinaryBitmap): Result = decode(image, MULTI_HINTS_NORMAL)

        override fun decode(image: BinaryBitmap, hints: Map<DecodeHintType, *>?): Result {
            for (reader in readers) {
                try {
                    return reader.decode(image, hints)
                } catch (_: Exception) {
                    // try next format reader
                }
            }
            throw com.google.zxing.NotFoundException.getNotFoundInstance()
        }

        override fun reset() {
            for (reader in readers) reader.reset()
        }
    }

    private val threadQrReader = ThreadLocal.withInitial { QRCodeReader() }
    private val threadMultiReader = ThreadLocal.withInitial { ScopedBarcodeReader() }
    private val threadQrMultiReader = ThreadLocal.withInitial { QRCodeMultiReader() }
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

    /**
     * 相机 Y 平面亮度帧实时解码，返回原始二维码文本：
     * 1. 优先裁切中心取景框 78% 区域（QR 码旋转不变，免旋转开销）依次尝试：
     *    原始帧 -> 3×3 可分离暗像素桥接滤波（闭合点阵 LCD 屏的白色像素网格缝）-> 2×2 盒式降采样（消除摩尔纹）；
     * 2. 未命中再尝试整帧未旋转 QR（原始 / 暗像素桥接 / 2×2 降采样）；
     * 3. 最后旋转整帧走全格式解码（兼顾条码/DataMatrix）。
     */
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
        val minSide = minOf(width, height)
        if (minSide >= 160) {
            val cropSize = (minSide * 0.78f).toInt().coerceIn(1, minSide)
            val cropLeft = (width - cropSize) / 2
            val cropTop = (height - cropSize) / 2
            val roiSource = PlanarYUVLuminanceSource(
                y,
                rowStride,
                height,
                cropLeft,
                cropTop,
                cropSize,
                cropSize,
                false,
            )
            decodeQrOnly(roiSource, accept)?.let { return it }

            val roiBridged = minFilter3x3(y, rowStride, cropLeft, cropTop, cropSize, cropSize)
            decodeQrOnly(
                PlanarYUVLuminanceSource(roiBridged, cropSize, cropSize, 0, 0, cropSize, cropSize, false),
                accept,
            )?.let { return it }

            if (cropSize >= 240) {
                val dw = cropSize / 2
                val dh = cropSize / 2
                val roiDown = boxDownsample2x2(y, rowStride, cropLeft, cropTop, cropSize, cropSize)
                decodeQrOnly(
                    PlanarYUVLuminanceSource(roiDown, dw, dh, 0, 0, dw, dh, false),
                    accept,
                )?.let { return it }
            }
        }
        val fullUnrotated = PlanarYUVLuminanceSource(y, rowStride, height, 0, 0, width, height, false)
        decodeQrOnly(fullUnrotated, accept)?.let { return it }

        val fullBridged = minFilter3x3(y, rowStride, 0, 0, width, height)
        decodeQrOnly(
            PlanarYUVLuminanceSource(fullBridged, width, height, 0, 0, width, height, false),
            accept,
        )?.let { return it }

        if (minSide >= 240) {
            val dw = width / 2
            val dh = height / 2
            val fullDown = boxDownsample2x2(y, rowStride, 0, 0, width, height)
            decodeQrOnly(
                PlanarYUVLuminanceSource(fullDown, dw, dh, 0, 0, dw, dh, false),
                accept,
            )?.let { return it }
        }

        val frame = rotate(y, width, height, rotationDegrees, rowStride)
        return decode(frame.toLuminanceSource(), tryHarder = true, accept = accept)
    }

    /** 相册 Bitmap 解码（支持蓝底点阵 LCD 暗像素桥接滤波、双二值化、2×2 降采样及居中裁切重试）。 */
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
            if (w <= 0 || h <= 0) return null
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            val fullSource = RGBLuminanceSource(w, h, pixels)
            decode(fullSource, tryHarder = true, accept = accept)?.let { return it }

            // 蓝白点阵 LCD 屏中蓝色点阵在红通道最暗，使用偏红灰度 + 3×3 暗像素桥接闭合像素缝隙。
            val gray = ByteArray(pixels.size)
            for (i in pixels.indices) {
                val c = pixels[i]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                gray[i] = ((r * 3 + g * 2 + b) / 6).toByte()
            }
            val bridged = minFilter3x3(gray, w, 0, 0, w, h)
            decodeQrOnly(
                PlanarYUVLuminanceSource(bridged, w, h, 0, 0, w, h, false),
                accept,
            )?.let { return it }

            val minSide = minOf(w, h)
            if (minSide >= 320) {
                val dw = w / 2
                val dh = h / 2
                val down = boxDownsample2x2(gray, w, 0, 0, w, h)
                decodeQrOnly(
                    PlanarYUVLuminanceSource(down, dw, dh, 0, 0, dw, dh, false),
                    accept,
                )?.let { return it }
            }
            if (minSide >= 600) {
                val cropSize = (minSide * 0.72f).toInt()
                val left = (w - cropSize) / 2
                val top = (h - cropSize) / 2
                val cropped = fullSource.crop(left, top, cropSize, cropSize)
                decode(cropped, tryHarder = true, accept = accept)?.let { return it }
                val cropBridged = minFilter3x3(gray, w, left, top, cropSize, cropSize)
                decodeQrOnly(
                    PlanarYUVLuminanceSource(cropBridged, cropSize, cropSize, 0, 0, cropSize, cropSize, false),
                    accept,
                )
            } else {
                null
            }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    private fun decodeQrOnly(
        source: LuminanceSource,
        accept: (String) -> String?,
    ): String? {
        val qrReader = threadQrReader.get() ?: QRCodeReader()
        return try {
            // 按命中概率惰性构造 BinaryBitmap，首张直出命中时跳过后续 3 次二值化与反色分配。
            qrReader.reset()
            decodeOrNull { qrReader.decode(BinaryBitmap(HybridBinarizer(source)), QR_HINTS) }
                ?.text?.let(accept)?.let { return it }

            qrReader.reset()
            decodeOrNull { qrReader.decode(BinaryBitmap(GlobalHistogramBinarizer(source)), QR_HINTS) }
                ?.text?.let(accept)?.let { return it }

            val inverted = source.invert()
            qrReader.reset()
            decodeOrNull { qrReader.decode(BinaryBitmap(HybridBinarizer(inverted)), QR_HINTS) }
                ?.text?.let(accept)?.let { return it }

            qrReader.reset()
            decodeOrNull { qrReader.decode(BinaryBitmap(GlobalHistogramBinarizer(inverted)), QR_HINTS) }
                ?.text?.let(accept)?.let { return it }

            null
        } finally {
            qrReader.reset()
        }
    }

    private fun decode(
        source: LuminanceSource,
        tryHarder: Boolean,
        accept: (String) -> String?,
    ): String? {
        val hints = if (tryHarder) MULTI_HINTS_HARDER else MULTI_HINTS_NORMAL
        val reader = threadMultiReader.get() ?: ScopedBarcodeReader()
        return try {
            val normalHybrid = BinaryBitmap(HybridBinarizer(source))
            val first = decodeOrNull { reader.decode(normalHybrid, hints) }
            first?.text?.let(accept)?.let { return it }

            val normalGlobal = BinaryBitmap(GlobalHistogramBinarizer(source))
            val firstGlobal = decodeOrNull { reader.decode(normalGlobal, hints) }
            firstGlobal?.text?.let(accept)?.let { return it }

            val inverted = source.invert()
            val invertedHybrid = BinaryBitmap(HybridBinarizer(inverted))
            val firstInv = decodeOrNull { reader.decode(invertedHybrid, hints) }
            firstInv?.text?.let(accept)?.let { return it }

            val invertedGlobal = BinaryBitmap(GlobalHistogramBinarizer(inverted))
            val firstInvGlobal = decodeOrNull { reader.decode(invertedGlobal, hints) }
            firstInvGlobal?.text?.let(accept)?.let { return it }

            val qrMulti = threadQrMultiReader.get() ?: QRCodeMultiReader()
            for (img in listOf(normalHybrid, normalGlobal, invertedHybrid, invertedGlobal)) {
                decodeOrNull { qrMulti.decodeMultiple(img, hints) }
                    ?.firstNotNullOfOrNull { accept(it.text) }
                    ?.let { return it }
            }
            if (first == null && firstGlobal == null && firstInv == null && firstInvGlobal == null) return null
            val generic = GenericMultipleBarcodeReader(reader)
            fun others(img: BinaryBitmap, initial: Result?): String? =
                if (initial == null) null
                else decodeOrNull { generic.decodeMultiple(img, hints) }?.firstNotNullOfOrNull { accept(it.text) }
            others(normalHybrid, first)
                ?: others(normalGlobal, firstGlobal)
                ?: others(invertedHybrid, firstInv)
                ?: others(invertedGlobal, firstInvGlobal)
        } finally {
            reader.reset()
        }
    }

    private inline fun <T> decodeOrNull(block: () -> T): T? = try {
        block()
    } catch (_: Exception) {
        null
    }

    /**
     * 可分离 3×3 暗像素最小滤波（形态学亮腐蚀 / 暗膨胀）：
     * 专门用于闭合点阵 LCD 屏（如饮水机蓝白点阵屏）像素间的 1~2px 白色网格缝隙，恢复定位框 1:1:3:1:1 连续比例。
     */
    internal fun minFilter3x3(
        y: ByteArray,
        rowStride: Int,
        left: Int,
        top: Int,
        cropW: Int,
        cropH: Int,
    ): ByteArray {
        val tmp = ByteArray(cropW * cropH)
        for (row in 0 until cropH) {
            val srcRow = (top + row) * rowStride + left
            val dstRow = row * cropW
            for (col in 0 until cropW) {
                val c0 = y[srcRow + (if (col > 0) col - 1 else 0)].toInt() and 0xFF
                val c1 = y[srcRow + col].toInt() and 0xFF
                val c2 = y[srcRow + (if (col + 1 < cropW) col + 1 else cropW - 1)].toInt() and 0xFF
                var m = if (c0 < c1) c0 else c1
                if (c2 < m) m = c2
                tmp[dstRow + col] = m.toByte()
            }
        }
        val out = ByteArray(cropW * cropH)
        for (row in 0 until cropH) {
            val r0 = (if (row > 0) row - 1 else 0) * cropW
            val r1 = row * cropW
            val r2 = (if (row + 1 < cropH) row + 1 else cropH - 1) * cropW
            for (col in 0 until cropW) {
                val v0 = tmp[r0 + col].toInt() and 0xFF
                val v1 = tmp[r1 + col].toInt() and 0xFF
                val v2 = tmp[r2 + col].toInt() and 0xFF
                var m = if (v0 < v1) v0 else v1
                if (v2 < m) m = v2
                out[r1 + col] = m.toByte()
            }
        }
        return out
    }

    /** 2×2 盒式平均降采样：平滑点阵屏幕网格与高频摩尔纹。 */
    internal fun boxDownsample2x2(
        y: ByteArray,
        rowStride: Int,
        left: Int,
        top: Int,
        cropW: Int,
        cropH: Int,
    ): ByteArray {
        val outW = cropW / 2
        val outH = cropH / 2
        val out = ByteArray(outW * outH)
        for (oy in 0 until outH) {
            val s0 = (top + oy * 2) * rowStride + left
            val s1 = s0 + rowStride
            val oRow = oy * outW
            for (ox in 0 until outW) {
                val sx = ox * 2
                val sum = (y[s0 + sx].toInt() and 0xFF) +
                    (y[s0 + sx + 1].toInt() and 0xFF) +
                    (y[s1 + sx].toInt() and 0xFF) +
                    (y[s1 + sx + 1].toInt() and 0xFF)
                out[oRow + ox] = (sum ushr 2).toByte()
            }
        }
        return out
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
