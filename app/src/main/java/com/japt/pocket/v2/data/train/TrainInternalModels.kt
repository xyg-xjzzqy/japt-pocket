package com.japt.pocket.v2.data.train

/** 12306 返回了非预期结构；仅数据层据此决定是否重建匿名会话重试。 */
internal class TrainPayloadFormatException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
