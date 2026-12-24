package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.json.JsonTree.hasAny
import com.japt.pocket.v2.core.json.JsonTree.pickRows
import com.japt.pocket.v2.core.json.JsonTree.textOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

data class RoomEntry(
    val name: String,
    val building: String,
    val statusText: String,
    val id: String = "",
    val campusCode: String = "",
)

object ZfRoomParser {
    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    private val ROOM_NAME_KEYS = arrayOf("CDMC", "cdmc", "JASMC", "jasmc", "JSMC", "jsmc", "JSH", "jsh", "JASH", "jash")

    fun parse(raw: String): List<RoomEntry> {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val rows = pickRows(root) { it.hasAny(*ROOM_NAME_KEYS) }
        return rows.mapNotNull(::rowToEntry).distinctBy { it.name to it.building }
    }

    /**
     * 严格解析空闲教室响应：
     * - 空体/非 JSON/非对象数组/缺少数据容器 → Failure（多为会话失效或网关错误页）；
     * - 容器存在但行对象不是教室结构（字段改名/返回了别的业务数据）→ Failure，避免显示成“无空闲教室”；
     * - 明确的空 rows/total=0 → Data(emptyList())，才是真实空结果。
     */
    fun parseChecked(raw: String): ZfRowsResult<List<RoomEntry>> {
        if (raw.isBlank()) return ZfRowsResult.Failure("空闲教室接口返回空响应，可能登录已失效，请重新登录后重试。")
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull()
            ?: return ZfRowsResult.Failure("空闲教室数据解析失败（响应不是 JSON，可能登录已失效或教务接口变更）。")
        if (root !is JsonObject && root !is JsonArray) {
            return ZfRowsResult.Failure("空闲教室数据格式异常，请稍后重试。")
        }
        val explicit = ZfResponseChecks.hasAnyArray(root) || ZfResponseChecks.totalIsZero(root)
        if (!explicit) {
            return ZfRowsResult.Failure("空闲教室响应中未找到教室列表，可能登录已失效或接口变更，请重新登录后重试。")
        }
        val rowObjects = collectRowObjects(root)
        ZfResponseChecks.businessFailure(root, hasRows = rowObjects.isNotEmpty())?.let {
            return ZfRowsResult.Failure(it)
        }
        val roomRows = rowObjects.filter { it.hasAny(*ROOM_NAME_KEYS) }
        if (rowObjects.isNotEmpty() && roomRows.isEmpty()) {
            return ZfRowsResult.Failure("空闲教室数据格式异常（未识别到教室字段），请稍后重试。")
        }
        val entries = roomRows.mapNotNull(::rowToEntry).distinctBy { it.name to it.building }
        if (roomRows.isNotEmpty() && entries.isEmpty()) {
            return ZfRowsResult.Failure("空闲教室数据格式异常（教室名称为空），请稍后重试。")
        }
        return ZfRowsResult.Data(entries, explicitRows = explicit)
    }

    private fun collectRowObjects(node: JsonElement): List<JsonObject> = when (node) {
        is JsonArray -> node.filterIsInstance<JsonObject>()
        is JsonObject -> node.flatMap { (key, value) ->
            when {
                key in ROW_CONTAINER_KEYS && value is JsonArray -> value.filterIsInstance<JsonObject>()
                value is JsonObject || value is JsonArray -> collectRowObjects(value)
                else -> emptyList()
            }
        }
        else -> emptyList()
    }

    private val ROW_CONTAINER_KEYS = setOf("rows", "items", "data", "list", "records", "datas")

    private fun rowToEntry(row: JsonObject): RoomEntry? {
        val name = row.textOf(*ROOM_NAME_KEYS) ?: return null
        if (name.isBlank()) return null
        val building = listOfNotNull(
            row.textOf("XQMC", "xqmc"),
            row.textOf("JXLMC", "jxlmc", "LH", "lh", "JXL", "jxl", "JXLDM", "jxldm"),
        ).distinct().joinToString(" · ")
        val explicitStatus = row.textOf("SYZT", "syzt", "SFQY", "sfqy", "ZT", "zt", "KX", "kx", "SYZTM", "syztm").orEmpty()
        val seats = row.textOf("ZWS", "zws")?.trim()?.takeIf { it.isNotBlank() && it != "0" }?.let { "${it}座" }
        val category = row.textOf("CDLBMC", "cdlbmc")?.trim()?.takeIf { it.isNotBlank() }
        val status = explicitStatus.ifBlank {
            listOfNotNull("空闲", seats, category).joinToString(" · ")
        }
        return RoomEntry(
            name = name.trim(),
            building = building.trim(),
            statusText = status.trim(),
            id = row.textOf("CD_ID", "cd_id", "CDID", "cdid").orEmpty().trim(),
            campusCode = row.textOf("XQH_ID", "xqh_id", "XQHID", "xqhid").orEmpty().trim(),
        )
    }

    /**
     * 状态文案归一：先识别明确的“空闲”，再识别占用/禁用。
     * 注意“未占用”包含“占用”、“不可用”包含“可用”，不能简单按子串先后判断。
     */
    fun isFree(statusText: String): Boolean? {
        val text = statusText.trim()
        if (text.isEmpty()) return null
        val explicitlyFree = listOf("空闲", "未占用", "无人", "空教室").any { text.contains(it) } ||
            (text.contains("可用") && !text.contains("不可用"))
        if (explicitlyFree) return true
        val unavailable = listOf("不可用", "占用", "上课", "有课", "已借", "维修").any { text.contains(it) }
        return if (unavailable) false else null
    }
}
