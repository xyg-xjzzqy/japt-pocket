package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.json.JsonTree.textOf
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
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
    internal val ROW_CONTAINER_KEYS = setOf(
        "rows", "items", "data", "list", "records", "datas",
        "kbList", "sjkList", "cjList", "kcList", "xscjList", "resultList", "aaData",
    )
    private val DOMAIN_ROW_MARKER_KEYS = setOf(
        "kcmc", "KCMC", "kcmc_name", "coursename", "COURSENAME",
        "cdmc", "CDMC", "cd_id", "CD_ID",
        "kssj", "KSSJ", "ksmc", "KSMC",
        "bfzcj", "zpcj", "jxb_id", "JXB_ID",
    )

    private val PERMISSION_DENIED_TOKENS = listOf(
        "没有访问权限", "无访问权限", "无功能权限", "无权访问", "未授权",
    )

    fun isPermissionDeniedMessage(message: String): Boolean =
        PERMISSION_DENIED_TOKENS.any { message.contains(it, ignoreCase = true) }

    fun businessFailure(root: JsonElement, hasRows: Boolean): String? {
        if (root is JsonPrimitive && root !is JsonNull) {
            val text = root.content.trim()
            if (root.isString) {
                if (text.isNotEmpty() && !text.startsWith("{") && !text.startsWith("[") && !text.startsWith("<")) {
                    return text
                }
            } else if (text.equals("false", ignoreCase = true)) {
                return "教务接口返回失败"
            }
            return null
        }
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

    /** 是否存在已知行容器数组（包括空数组）；不把无关元数据数组（如 errors/foo）误当成真实空列表。 */
    fun hasAnyArray(root: JsonElement): Boolean = when (root) {
        is JsonArray -> true
        is JsonObject -> root.entries.any { (key, value) ->
            (key in ROW_CONTAINER_KEYS && value is JsonArray) ||
                (value is JsonObject && hasAnyArray(value))
        }
        else -> false
    }

    /** 即使服务端把数组外层键名改成非标准键，只要数组元素确实包含正方课程/教室/考试核心字段，也应识别为有效行数据。 */
    fun hasRecognizedDomainRow(root: JsonElement): Boolean = when (root) {
        is JsonArray -> root.any { elem ->
            elem is JsonObject && elem.entries.any { (k, v) ->
                k in DOMAIN_ROW_MARKER_KEYS && v is JsonPrimitive && !v.contentOrNull.isNullOrBlank()
            }
        }
        is JsonObject -> root.values.any { child ->
            (child is JsonArray || child is JsonObject) && hasRecognizedDomainRow(child)
        }
        else -> false
    }

    /** 顶层或嵌套 data 中的总数字段是否为 0（兼容正方分页空结果 `totalPage=0 && (currentResult=0 || items=null)`）。 */
    fun totalIsZero(root: JsonElement): Boolean = when (root) {
        is JsonObject -> {
            val hasZeroTotal = root.entries.any { (k, v) ->
                when {
                    k in TOTAL_KEYS -> (v as? JsonPrimitive)?.contentOrNull?.trim()?.toDoubleOrNull() == 0.0
                    v is JsonObject -> totalIsZero(v)
                    else -> false
                }
            }
            if (hasZeroTotal) {
                true
            } else {
                val totalPageZero = (root["totalPage"] as? JsonPrimitive)?.contentOrNull?.trim()?.toDoubleOrNull() == 0.0
                val currentResultZero = (root["currentResult"] as? JsonPrimitive)?.contentOrNull?.trim()?.toDoubleOrNull() == 0.0
                val hasNullContainer = ROW_CONTAINER_KEYS.any { k -> root[k] is JsonNull }
                totalPageZero && (currentResultZero || hasNullContainer)
            }
        }
        else -> false
    }
}
