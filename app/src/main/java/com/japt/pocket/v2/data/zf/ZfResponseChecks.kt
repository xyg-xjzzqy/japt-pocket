package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.json.JsonTree.textOf
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 教务接口响应的严格校验结果：
 * - [Data] 只会在响应是合法 JSON 且包含可识别的数据容器时返回；[explicitRows] 表示响应里存在
 *   显式数组/总数为 0，此时空列表才代表“真实为空”。
 * - [Failure] 表示空白、非 JSON、业务失败或结构无法识别，调用方不得覆盖已有缓存/界面数据。
 */
sealed interface ZfRowsResult<out T> {
    data class Data<T>(val value: T, val explicitRows: Boolean = true) : ZfRowsResult<T>
    data class Failure(val message: String) : ZfRowsResult<Nothing>
}

/** 正方各类接口共用的“失败响应”识别与数据容器判断，避免把登录页/业务错误当成真实空数据。 */
object ZfResponseChecks {
    private val OK_CODES = setOf("0", "200", "success", "ok", "true", "0000")
    private val FAIL_WORDS = setOf("false", "fail", "failed", "error", "err")
    private val TOTAL_KEYS = setOf("totalResult", "totalCount", "total", "recordsTotal", "totalNum", "totalRows", "count")

    fun businessFailure(root: JsonElement, hasRows: Boolean): String? {
        val obj = root as? JsonObject ?: return null
        val msg = obj.textOf(
            "message", "msg", "error", "errmsg", "errMsg", "errorMessage", "error_message", "errorMsg",
        )?.trim()?.takeIf { it.isNotBlank() }
        val success = (obj["success"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
        if (success != null && success in FAIL_WORDS) return msg ?: "教务接口返回失败"
        val flag = (obj["flag"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
        if (flag != null && flag in FAIL_WORDS) return msg ?: "教务接口返回失败"
        val status = obj.textOf("status", "result")?.trim()?.lowercase()
        if (status != null && status in FAIL_WORDS) return msg ?: "教务接口返回失败"
        val code = obj.textOf("code", "status_code", "statusCode", "errcode", "errorCode", "error_code")?.trim()
        if (!hasRows && code != null && code.lowercase() !in OK_CODES) {
            return msg ?: "教务接口返回错误（code=$code）"
        }
        return null
    }

    /** 是否存在任意数组（包括空数组）；空数组代表接口显式返回了列表。 */
    fun hasAnyArray(root: JsonElement): Boolean = when (root) {
        is JsonArray -> true
        is JsonObject -> root.values.any { hasAnyArray(it) }
        else -> false
    }

    /** 顶层或嵌套 data 中的总数字段是否为 0。 */
    fun totalIsZero(root: JsonElement): Boolean = when (root) {
        is JsonObject -> root.entries.any { (k, v) ->
            when {
                k in TOTAL_KEYS -> (v as? JsonPrimitive)?.contentOrNull?.trim()?.toDoubleOrNull() == 0.0
                v is JsonObject -> totalIsZero(v)
                else -> false
            }
        }
        else -> false
    }
}
