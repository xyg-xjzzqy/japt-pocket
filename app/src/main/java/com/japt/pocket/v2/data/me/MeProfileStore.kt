package com.japt.pocket.v2.data.me

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

const val ME_DEFAULT_SIGNATURE = "在校园里，认真记录每一天。"
const val ME_SIGNATURE_MAX_LENGTH = 40

/** 去掉首尾空白与换行，按 Unicode 字符数截断，避免把表情符号截成半个代理项。 */
fun normalizeMeSignature(raw: String): String {
    val compact = raw.replace(Regex("\\s+"), " ").trim()
    if (compact.isEmpty()) return ME_DEFAULT_SIGNATURE
    val count = compact.codePointCount(0, compact.length)
    if (count <= ME_SIGNATURE_MAX_LENGTH) return compact
    val end = compact.offsetByCodePoints(0, ME_SIGNATURE_MAX_LENGTH)
    return compact.substring(0, end).trimEnd()
}

fun limitMeSignatureInput(raw: String): String {
    val singleLine = raw.replace(Regex("[\\r\\n\\u2028\\u2029]+"), " ")
    if (singleLine.codePointCount(0, singleLine.length) <= ME_SIGNATURE_MAX_LENGTH) return singleLine
    val end = singleLine.offsetByCodePoints(0, ME_SIGNATURE_MAX_LENGTH)
    return singleLine.substring(0, end)
}

fun meSignatureLength(raw: String): Int = raw.codePointCount(0, raw.length)

data class MeProfileCustomization(
    val avatarPath: String? = null,
    val coverPath: String? = null,
    val signature: String = ME_DEFAULT_SIGNATURE,
)

private val Context.meProfileDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "me_profile_preferences_v1",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * “我的”页本机自定义：头像、封面照片复制到应用私有目录并重新编码，个性签名只保存在本机。
 * 所有路径都来自本类生成的私有文件，不读取或保存相册原始 URI / 权限。
 */
@Singleton
class MeProfileStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val imageMutex = Mutex()

    val customization: Flow<MeProfileCustomization> = context.meProfileDataStore.data
        .catch { emit(emptyPreferences()) }
        .map { p ->
            MeProfileCustomization(
                avatarPath = p[KEY_AVATAR_PATH],
                coverPath = p[KEY_COVER_PATH],
                signature = p[KEY_SIGNATURE] ?: ME_DEFAULT_SIGNATURE,
            )
        }

    suspend fun setSignature(raw: String) {
        val normalized = normalizeMeSignature(raw)
        context.meProfileDataStore.edit { p ->
            if (normalized == ME_DEFAULT_SIGNATURE) p.remove(KEY_SIGNATURE)
            else p[KEY_SIGNATURE] = normalized
        }
    }

    suspend fun setAvatar(uri: Uri) = imageMutex.withLock {
        val target = newImageFile("avatar")
        writePhotoToJpeg(uri, target, targetWidth = 512, targetHeight = 512)
        val oldPath = customization.first().avatarPath
        try {
            context.meProfileDataStore.edit { it[KEY_AVATAR_PATH] = target.absolutePath }
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
        deleteManagedImage(oldPath, except = target.absolutePath)
    }

    suspend fun resetAvatar() = imageMutex.withLock {
        val oldPath = customization.first().avatarPath
        context.meProfileDataStore.edit { it.remove(KEY_AVATAR_PATH) }
        deleteManagedImage(oldPath)
    }

    suspend fun setCover(uri: Uri) = imageMutex.withLock {
        val target = newImageFile("cover")
        writePhotoToJpeg(uri, target, targetWidth = 1600, targetHeight = 960)
        val oldPath = customization.first().coverPath
        try {
            context.meProfileDataStore.edit { it[KEY_COVER_PATH] = target.absolutePath }
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
        deleteManagedImage(oldPath, except = target.absolutePath)
    }

    suspend fun resetCover() = imageMutex.withLock {
        val oldPath = customization.first().coverPath
        context.meProfileDataStore.edit { it.remove(KEY_COVER_PATH) }
        deleteManagedImage(oldPath)
    }

    private fun newImageFile(prefix: String): File {
        val directory = File(context.filesDir, PROFILE_IMAGE_DIRECTORY).apply { mkdirs() }
        return File(directory, "${prefix}_${UUID.randomUUID()}.jpg")
    }

    private fun deleteManagedImage(path: String?, except: String? = null) {
        if (path.isNullOrBlank() || path == except) return
        runCatching {
            val root = File(context.filesDir, PROFILE_IMAGE_DIRECTORY).canonicalFile
            val candidate = File(path).canonicalFile
            if (candidate.parentFile == root && candidate.isFile) candidate.delete()
        }
    }

    private suspend fun writePhotoToJpeg(
        uri: Uri,
        target: File,
        targetWidth: Int,
        targetHeight: Int,
    ) = withContext(Dispatchers.IO) {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val sourceWidth = info.size.width
            val sourceHeight = info.size.height
            if (sourceWidth <= 0 || sourceHeight <= 0) throw IOException("图片尺寸无效")
            // 先按最长边限制解码尺寸，EXIF 旋转由 ImageDecoder 处理；随后再用 Canvas 居中裁切。
            val longest = max(sourceWidth, sourceHeight)
            val scale = min(1f, MAX_DECODE_SIDE.toFloat() / longest.toFloat())
            decoder.setTargetSize(
                max(1, (sourceWidth * scale).roundToInt()),
                max(1, (sourceHeight * scale).roundToInt()),
            )
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val output = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
        val temp = File(target.parentFile, "${target.name}.tmp")
        try {
            val sourceRatio = decoded.width.toFloat() / decoded.height.toFloat()
            val targetRatio = targetWidth.toFloat() / targetHeight.toFloat()
            val sourceRect = if (sourceRatio > targetRatio) {
                val cropWidth = max(1, (decoded.height * targetRatio).roundToInt()).coerceAtMost(decoded.width)
                val left = (decoded.width - cropWidth) / 2
                Rect(left, 0, left + cropWidth, decoded.height)
            } else {
                val cropHeight = max(1, (decoded.width / targetRatio).roundToInt()).coerceAtMost(decoded.height)
                val top = (decoded.height - cropHeight) / 2
                Rect(0, top, decoded.width, top + cropHeight)
            }
            Canvas(output).apply {
                drawColor(android.graphics.Color.WHITE)
                drawBitmap(
                    decoded,
                    sourceRect,
                    Rect(0, 0, targetWidth, targetHeight),
                    Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
                )
            }
            FileOutputStream(temp).use { stream ->
                if (!output.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)) {
                    throw IOException("图片编码失败")
                }
                stream.flush()
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        } finally {
            runCatching { decoded.recycle() }
            runCatching { output.recycle() }
        }
    }

    private companion object {
        const val PROFILE_IMAGE_DIRECTORY = "me_profile"
        const val MAX_DECODE_SIDE = 2048
        const val JPEG_QUALITY = 88
        val KEY_AVATAR_PATH = stringPreferencesKey("avatar_path")
        val KEY_COVER_PATH = stringPreferencesKey("cover_path")
        val KEY_SIGNATURE = stringPreferencesKey("signature")
    }
}
