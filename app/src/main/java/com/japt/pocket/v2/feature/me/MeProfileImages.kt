package com.japt.pocket.v2.feature.me

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.util.concurrent.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MAX_PROFILE_IMAGE_SIDE_PX = 1280
private val profileBitmapCache = LruCache<String, ImageBitmap>(4)

private fun decodeSampledProfileImage(path: String): ImageBitmap? {
    val file = File(path)
    if (!file.isFile) return null
    val cacheKey = "$path|${file.lastModified()}|${file.length()}"
    profileBitmapCache.get(cacheKey)?.let { return it }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sampleSize = 1
    while (
        bounds.outWidth / (sampleSize * 2) >= MAX_PROFILE_IMAGE_SIDE_PX ||
        bounds.outHeight / (sampleSize * 2) >= MAX_PROFILE_IMAGE_SIDE_PX
    ) {
        sampleSize *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    val decoded = BitmapFactory.decodeFile(path, opts)?.asImageBitmap() ?: return null
    profileBitmapCache.put(cacheKey, decoded)
    return decoded
}

/** 只在 IO 线程按路径采样解码并 LRU 缓存头像/封面，避免大原图内存膨胀与切页重复读盘。 */
@Composable
internal fun rememberMeProfileImage(path: String?): ImageBitmap? {
    var bitmap by remember(path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(path) {
        bitmap = if (path.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                try {
                    decodeSampledProfileImage(path)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    null
                }
            }
        }
    }
    return bitmap
}
