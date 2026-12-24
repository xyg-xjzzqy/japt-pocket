package com.japt.pocket.v2.domain.logistics

/**
 * 后勤报修/留言/二手发布的附件编码端口。
 *
 * 领域层只关心「一个平台无关的 Uri 字符串能否转换成可上传的数据 URL」，不接触
 * Android 的 Context、Uri、Bitmap 或 Base64 实现；平台能力由 data 层适配。
 */
fun interface AttachmentEncoder {
    /** 读取、缩放并压缩图片；无法读取或解码时返回 null，取消必须向上传播。 */
    suspend fun encode(uri: String): EncodedAttachment?
}

@JvmInline
value class EncodedAttachment(val dataUrl: String)
