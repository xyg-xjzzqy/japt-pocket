package com.japt.pocket.v2.core.json

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

object JsonTree {

    fun pickRows(root: JsonElement, match: (JsonObject) -> Boolean): List<JsonObject> {
        val out = mutableListOf<JsonObject>()
        fun walk(node: JsonElement) {
            when (node) {
                is JsonObject -> node.values.forEach(::walk)
                is JsonArray -> {
                    val objects = node.mapNotNull { it as? JsonObject }
                    if (objects.isNotEmpty() && objects.any(match)) out += objects
                    objects.forEach(::walk)
                }
                else -> Unit
            }
        }
        walk(root)
        return out
    }

    fun arrays(root: JsonElement): List<Pair<String, List<JsonObject>>> {
        val out = mutableListOf<Pair<String, List<JsonObject>>>()
        fun walk(node: JsonElement, name: String) {
            when (node) {
                is JsonObject -> node.forEach { (k, v) -> walk(v, k) }
                is JsonArray -> {
                    val objects = node.filterIsInstance<JsonObject>()
                    if (objects.isNotEmpty()) {
                        out += name.ifBlank { "(数组)" } to objects
                        objects.forEach { walk(it, name) }
                    }
                }
                else -> Unit
            }
        }
        walk(root, "")
        return out
    }

    fun objectKeys(root: JsonElement): List<String> =
        (root as? JsonObject)?.keys?.toList().orEmpty()

    fun JsonObject.hasAny(vararg keys: String): Boolean = keys.any { k ->
        when (val v = this[k]) {
            is JsonPrimitive -> v.contentOrNull.orEmpty().isNotBlank()
            null -> false
            else -> true
        }
    }

    fun JsonObject.textOf(vararg keys: String): String? = keys.firstNotNullOfOrNull { k ->
        (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    fun JsonObject.doubleOf(vararg keys: String): Double? = keys.firstNotNullOfOrNull { k ->
        (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.toDoubleOrNull()
    }
}
