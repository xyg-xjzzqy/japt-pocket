package com.japt.pocket.v2.feature.chat

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val AVATAR_OUTPUT_SIZE = 128
private const val AVATAR_DECODE_SIZE = 256
// 服务端上限为 32 KiB 原始图片；base64 后约 43.7 KiB，也低于请求体 64 KiB 上限。
private const val MAX_AVATAR_BYTES = 32 * 1024

/**
 * 从相册读取一张图片，居中裁成方形，压成较小的 JPEG data URL。
 * 只在 IO 线程调用；解码目标尺寸有上限，避免直接载入原始大图造成卡顿或内存峰值。
 */
internal fun encodeChatAvatar(resolver: ContentResolver, uri: Uri): String {
    val square = decodeSquareAvatar(resolver, uri)
    val scaled = if (square.width == AVATAR_OUTPUT_SIZE && square.height == AVATAR_OUTPUT_SIZE) {
        square
    } else {
        Bitmap.createScaledBitmap(square, AVATAR_OUTPUT_SIZE, AVATAR_OUTPUT_SIZE, true).also {
            if (it !== square) square.recycle()
        }
    }
    try {
        val out = ByteArrayOutputStream()
        var quality = 82
        var bytes = ByteArray(0)
        while (true) {
            out.reset()
            if (!scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                throw IOException("头像编码失败")
            }
            bytes = out.toByteArray()
            if (bytes.size <= MAX_AVATAR_BYTES || quality <= 34) break
            quality -= 12
        }
        if (bytes.size > MAX_AVATAR_BYTES) throw IOException("压缩后的头像仍然过大")
        return "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    } finally {
        scaled.recycle()
    }
}

private fun decodeSquareAvatar(resolver: ContentResolver, uri: Uri): Bitmap {
    val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val source = ImageDecoder.createSource(resolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val width = info.size.width
            val height = info.size.height
            if (width > 0 && height > 0) {
                val scale = AVATAR_DECODE_SIZE.toFloat() / min(width, height)
                decoder.setTargetSize(
                    max(1, (width * scale).roundToInt()),
                    max(1, (height * scale).roundToInt()),
                )
            }
        }
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            ?: throw IOException("无法读取图片")
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("无法识别图片")
        var sample = 1
        while (max(bounds.outWidth / sample, bounds.outHeight / sample) > AVATAR_DECODE_SIZE * 2) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IOException("无法解码图片")
    }
    val side = min(decoded.width, decoded.height)
    if (side <= 0) {
        decoded.recycle()
        throw IOException("图片尺寸无效")
    }
    val squared = Bitmap.createBitmap(
        decoded,
        (decoded.width - side) / 2,
        (decoded.height - side) / 2,
        side,
        side,
    )
    if (squared !== decoded) decoded.recycle()
    return squared
}
