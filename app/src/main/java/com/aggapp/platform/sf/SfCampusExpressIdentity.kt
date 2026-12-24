package com.aggapp.platform.sf

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest

/**
 * 顺丰校园件的稳定标识。
 *
 * 取件码只是“驿站 + 类型”范围内的取件凭据，不是包裹 ID。服务端给出真实标识时
 * 优先使用运单号/id/meta key。接口文档 §5.3 只承诺 storeName / pickUpCode /
 * waitingPickType 与脱敏联系人/城市；没有真实标识、但存在这些额外内容字段时，
 * 用整行规范化内容的 SHA-256 做内容寻址 ID，使 ID 不随列表顺序或同键件数变化。
 * 只有恰好仅含旧三字段（没有其它可区分信息）的行保留旧复合键，兼容旧响应与去重。
 */
internal data class SfCampusExpressIdentity(
    val id: String,
    val waybillNo: String?,
)

internal object SfCampusExpressIdentityResolver {
    private val WAYBILL_KEYS = listOf(
        "waybillNo", "waybillCode", "waybill_no", "waybill_code",
        "billCode", "mailNo", "mail_no", "trackingNo", "tracking_no",
    )
    private val RECORD_ID_KEYS = listOf(
        "waybillId", "waybill_id", "recordId", "record_id",
        "metaKey", "meta_key", "uuid", "id", "key", "rowKey", "row_key",
    )
    private val LEGACY_BUSINESS_KEYS = setOf("storeName", "pickUpCode", "waitingPickType")

    fun resolve(o: JsonObject): SfCampusExpressIdentity {
        val waybillNo = firstRealValue(o, WAYBILL_KEYS)
        if (waybillNo != null) return SfCampusExpressIdentity(id = waybillNo, waybillNo = waybillNo)

        val recordId = firstRealValue(o, RECORD_ID_KEYS)
        if (recordId != null) return SfCampusExpressIdentity(id = recordId, waybillNo = null)

        val legacy = legacyKey(o)
        // 仅旧三字段时，响应里没有任何能区分同键真实件的信息，保留旧键以兼容旧数据。
        // 一旦有联系人/城市等额外内容，就始终内容寻址；不能因同键件数变化而改 ID。
        val id = if (hasOnlyLegacyBusinessFields(o)) legacy else "$legacy#${fingerprint(o)}"
        return SfCampusExpressIdentity(id = id, waybillNo = null)
    }

    /** 无真实标识时返回旧版复合键（诊断/兼容用）；有真实标识返回 null。 */
    fun legacyFallbackKey(o: JsonObject): String? {
        if (firstRealValue(o, WAYBILL_KEYS) != null) return null
        if (firstRealValue(o, RECORD_ID_KEYS) != null) return null
        return legacyKey(o)
    }

    /** 与旧版 mapCampusExpress 的 id 完全一致，作为旧数据兼容键和指纹 ID 的可读前缀。 */
    private fun legacyKey(o: JsonObject): String =
        listOf(
            o.stringValue("storeName").orEmpty(),
            o.stringValue("pickUpCode").orEmpty(),
            o.stringValue("waitingPickType").orEmpty(),
        ).joinToString("|").ifBlank { "campus" }

    private fun firstRealValue(o: JsonObject, keys: List<String>): String? {
        for (key in keys) {
            val value = o.stringValue(key)?.trim()
            if (!value.isNullOrEmpty()) return value
        }
        return null
    }

    private fun JsonObject.stringValue(key: String): String? {
        val value = this[key] as? JsonPrimitive ?: return null
        if (value is kotlinx.serialization.json.JsonNull) return null
        return value.content
    }

    private fun hasOnlyLegacyBusinessFields(o: JsonObject): Boolean =
        o.all { (key, value) -> !isMeaningful(value) || key in LEGACY_BUSINESS_KEYS }

    private fun isMeaningful(value: JsonElement): Boolean = when (value) {
        JsonNull -> false
        is JsonPrimitive -> value.content.isNotBlank()
        is JsonArray -> value.isNotEmpty()
        is JsonObject -> value.isNotEmpty()
    }

    private fun fingerprint(o: JsonObject): String {
        val canonical = canonicalize(o)?.toString().orEmpty().toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(canonical).joinToString("") { byte ->
            (byte.toInt() and 0xff).toString(16).padStart(2, '0')
        }
    }

    /**
     * 规范化用于内容寻址：对象按键排序，去掉 null/空白可选字段，字符串去首尾空白；
     * 数组保持顺序。字段顺序、空白或可选 null 字段变化不应改变同一真实件的 ID。
     */
    private fun canonicalize(element: JsonElement): JsonElement? = when (element) {
        JsonNull -> null
        is JsonObject -> {
            val normalized = element.keys.sorted().mapNotNull { key ->
                val value = canonicalize(element.getValue(key)) ?: return@mapNotNull null
                key to value
            }
            if (normalized.isEmpty()) null else JsonObject(normalized.toMap())
        }
        is JsonArray -> JsonArray(element.mapNotNull(::canonicalize))
        is JsonPrimitive -> element.content.trim().takeIf { it.isNotEmpty() }?.let(::JsonPrimitive)
    }
}
