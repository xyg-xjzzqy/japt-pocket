package com.japt.pocket.v2.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import com.japt.pocket.v2.domain.logistics.AttachmentEncoder
import com.japt.pocket.v2.domain.logistics.EncodedAttachment
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Android 图片附件适配器：与原先 LogisticsViewModel 内的采样、缩放、JPEG 75 和
 * Base64.NO_WRAP 输出保持一致，便于服务端继续接收同格式的 data URL。
 */
@Singleton
class AndroidImageAttachmentEncoder @Inject constructor(
    @ApplicationContext private val context: Context,
) : AttachmentEncoder {

    override suspend fun encode(uri: String): EncodedAttachment? = withContext(Dispatchers.IO) {
        val rawBytes = context.contentResolver.openInputStream(Uri.parse(uri))?.use { it.readBytes() }
            ?: return@withContext null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val maxSide = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
        var sample = 1
        while (maxSide / sample > 1200) sample *= 2
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts) ?: return@withContext null
        val scaled = if (bmp.width > 1000 || bmp.height > 1000) {
            val scale = 1000f / maxOf(bmp.width, bmp.height)
            Bitmap.createScaledBitmap(
                bmp,
                (bmp.width * scale).toInt().coerceAtLeast(1),
                (bmp.height * scale).toInt().coerceAtLeast(1),
                true,
            ).also { if (it !== bmp) bmp.recycle() }
        } else {
            bmp
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 75, out)
        scaled.recycle()
        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        EncodedAttachment("data:image/jpeg;base64,$b64")
    }
}
