package com.japt.pocket.v2.data.zf

import com.japt.pocket.v2.core.json.JsonTree.hasAny
import com.japt.pocket.v2.core.json.JsonTree.pickRows
import com.japt.pocket.v2.core.json.JsonTree.textOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

data class RoomEntry(
    val name: String,
    val building: String,
    val statusText: String,
)

object ZfRoomParser {
    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    private val ROOM_NAME_KEYS = arrayOf("CDMC", "cdmc", "JASMC", "jasmc", "JSMC", "jsmc", "JSH", "jsh", "JASH", "jash")

    fun parse(raw: String): List<RoomEntry> {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val rows = pickRows(root) { it.hasAny(*ROOM_NAME_KEYS) }
        return rows.mapNotNull(::rowToEntry).distinctBy { it.name to it.building }
    }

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
        return RoomEntry(name.trim(), building.trim(), status.trim())
    }

    fun isFree(statusText: String): Boolean? = when {
        statusText.isBlank() -> null
        listOf("空闲", "可用", "未占用", "无人", "空教室").any { statusText.contains(it) } -> true
        listOf("占用", "上课", "有课", "已借", "维修").any { statusText.contains(it) } -> false
        else -> null
    }
}
