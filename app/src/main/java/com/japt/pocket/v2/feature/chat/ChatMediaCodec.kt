package com.japt.pocket.v2.feature.chat

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.Drawable
import android.net.Uri
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

private const val MAX_IMAGE_SIDE = 1280
private const val MAX_STICKER_SIDE = 512
private const val MAX_STATIC_BYTES = 512 * 1024
private const val MAX_GIF_BYTES = 1_572_864 // 1.5 MiB
private const val MAX_DISK_CACHE_FILES = 180

internal data class EncodedChatMedia(
    val bytes: ByteArray,
    val mime: String,
    val width: Int,
    val height: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EncodedChatMedia) return false
        return mime == other.mime && width == other.width && height == other.height && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + mime.hashCode()
        result = 31 * result + width
        result = 31 * result + height
        return result
    }
}

/**
 * 读取并压缩聊天图片/表情包：
 * - GIF 动图在 1.5MB 以内原样保留，确保动效完整播放；
 * - 静态图片按目标长边（图片 1280px / 表情包 512px）缩放，压成 <=512KB 的 JPEG（透明贴纸优先保留 PNG 若 <=512KB）。
 */
internal fun encodeChatMedia(
    resolver: ContentResolver,
    uri: Uri,
    forSticker: Boolean,
): EncodedChatMedia {
    val rawMime = resolver.getType(uri)?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    val rawBytes = readBoundedBytes(resolver, uri, MAX_GIF_BYTES + 1)
    if (rawBytes != null && rawBytes.size <= MAX_GIF_BYTES && isGifBytes(rawBytes)) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val w = bounds.outWidth.coerceAtLeast(1)
        val h = bounds.outHeight.coerceAtLeast(1)
        return EncodedChatMedia(bytes = rawBytes, mime = "image/gif", width = w, height = h)
    }
    if (rawMime == "image/gif" && (rawBytes == null || rawBytes.size > MAX_GIF_BYTES)) {
        throw IOException("GIF 动图超过 1.5MB，请换一张更小的动图")
    }

    val maxSide = if (forSticker) MAX_STICKER_SIDE else MAX_IMAGE_SIDE
    val source = ImageDecoder.createSource(resolver, uri)
    val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val w = info.size.width
        val h = info.size.height
        val longest = max(w, h)
        if (longest > maxSide && w > 0 && h > 0) {
            val scale = maxSide.toFloat() / longest.toFloat()
            decoder.setTargetSize(
                max(1, (w * scale).roundToInt()),
                max(1, (h * scale).roundToInt()),
            )
        }
    }
    try {
        val w = bitmap.width.coerceAtLeast(1)
        val h = bitmap.height.coerceAtLeast(1)
        // 透明表情包优先尝试 PNG 保留透明通道，体积超限时自动降级为 JPEG。
        if (forSticker && bitmap.hasAlpha()) {
            val pngOut = ByteArrayOutputStream()
            if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, pngOut)) {
                val pngBytes = pngOut.toByteArray()
                if (pngBytes.size <= MAX_STATIC_BYTES) {
                    return EncodedChatMedia(bytes = pngBytes, mime = "image/png", width = w, height = h)
                }
            }
        }
        val out = ByteArrayOutputStream()
        var quality = 86
        var encoded = ByteArray(0)
        while (true) {
            out.reset()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                throw IOException("图片压缩失败")
            }
            encoded = out.toByteArray()
            if (encoded.size <= MAX_STATIC_BYTES || quality <= 38) break
            quality -= 10
        }
        if (encoded.size > MAX_STATIC_BYTES) {
            throw IOException("图片体积过大，请换一张图片重试")
        }
        return EncodedChatMedia(bytes = encoded, mime = "image/jpeg", width = w, height = h)
    } finally {
        bitmap.recycle()
    }
}

internal fun isGifBytes(bytes: ByteArray): Boolean {
    if (bytes.size < 6) return false
    return bytes[0] == 'G'.code.toByte() &&
        bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() &&
        bytes[3] == '8'.code.toByte() &&
        (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
        bytes[5] == 'a'.code.toByte()
}

private fun readBoundedBytes(resolver: ContentResolver, uri: Uri, maxBytes: Int): ByteArray? {
    resolver.openInputStream(uri)?.use { input ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }
    return null
}

/**
 * 使用 Android 12+ 系统内置 ImageDecoder 解码静态图与 AnimatedImageDrawable（GIF 动图），
 * 零第三方图片框架依赖。
 */
internal fun decodeChatDrawable(bytes: ByteArray): Drawable? = runCatching {
    val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
    ImageDecoder.decodeDrawable(source) { decoder, _, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
}.getOrNull()

/**
 * 聊天媒体二级缓存（内存 LruCache + cacheDir/chat_media 磁盘缓存），
 * 滚动消息流或再次打开聊天室时直接命中，不重复消耗流量。
 */
internal object ChatMediaCache {
    private val memory = object : LruCache<String, Pair<ByteArray, String>>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Pair<ByteArray, String>): Int = value.first.size
    }

    fun getMemory(mediaId: String): Pair<ByteArray, String>? = memory.get(mediaId)

    fun get(context: Context, mediaId: String): Pair<ByteArray, String>? {
        memory.get(mediaId)?.let { return it }
        val file = findDiskFile(context, mediaId) ?: return null
        val bytes = runCatching { file.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        val mime = extToMime(file.extension)
        val entry = bytes to mime
        memory.put(mediaId, entry)
        return entry
    }

    fun put(context: Context, mediaId: String, bytes: ByteArray, mime: String) {
        if (mediaId.isBlank() || bytes.isEmpty()) return
        memory.put(mediaId, bytes to mime)
        runCatching {
            val dir = cacheDir(context)
            dir.mkdirs()
            val file = File(dir, "$mediaId.${mimeToExt(mime)}")
            val tmp = File(dir, ".$mediaId.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                file.writeBytes(bytes)
                tmp.delete()
            }
            pruneDiskCache(dir)
        }
    }

    private fun cacheDir(context: Context): File = File(context.cacheDir, "chat_media")

    private fun findDiskFile(context: Context, mediaId: String): File? {
        val dir = cacheDir(context)
        if (!dir.isDirectory) return null
        for (ext in listOf("jpg", "png", "webp", "gif")) {
            val candidate = File(dir, "$mediaId.$ext")
            if (candidate.isFile) return candidate
        }
        return null
    }

    private fun pruneDiskCache(dir: File) {
        val files = dir.listFiles { f -> f.isFile && !f.name.startsWith(".") } ?: return
        if (files.size <= MAX_DISK_CACHE_FILES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_DISK_CACHE_FILES)
            .forEach { it.delete() }
    }

    private fun mimeToExt(mime: String): String = when (mime.lowercase()) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> "jpg"
    }

    private fun extToMime(ext: String): String = when (ext.lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        else -> "image/jpeg"
    }
}
