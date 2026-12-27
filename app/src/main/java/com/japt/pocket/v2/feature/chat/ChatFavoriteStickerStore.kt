package com.japt.pocket.v2.feature.chat

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
internal data class FavoriteSticker(
    val id: String,
    val mediaId: String? = null,
    val fileName: String,
    val mime: String,
    val width: Int = 0,
    val height: Int = 0,
    val addedAt: Long = System.currentTimeMillis(),
)

/**
 * 本地收藏表情包仓库（支持静态图与 GIF 动图）：
 * - 可从相册导入，或直接在聊天室长按/预览图里一键“存为表情包”；
 * - 原始二进制存放在 filesDir/chat_stickers/ 下，索引保存在 index.json。
 */
internal object ChatFavoriteStickerStore {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val lock = Any()
    private const val MAX_FAVORITE_STICKERS = 80

    private fun dir(context: Context): File = File(context.filesDir, "chat_stickers")
    private fun indexFile(context: Context): File = File(dir(context), "index.json")

    fun loadAll(context: Context): List<FavoriteSticker> = synchronized(lock) {
        val file = indexFile(context)
        if (!file.isFile) return emptyList()
        val parsed = runCatching { json.decodeFromString<List<FavoriteSticker>>(file.readText()) }
            .getOrDefault(emptyList())
        val base = dir(context)
        parsed.filter { File(base, it.fileName).isFile }
    }

    fun readBytes(context: Context, sticker: FavoriteSticker): ByteArray? = synchronized(lock) {
        val file = File(dir(context), sticker.fileName)
        if (!file.isFile) return null
        runCatching { file.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    fun addFromBytes(
        context: Context,
        bytes: ByteArray,
        mime: String,
        width: Int,
        height: Int,
        mediaId: String? = null,
    ): FavoriteSticker = synchronized(lock) {
        val base = dir(context).apply { mkdirs() }
        val existing = loadAll(context)
        if (!mediaId.isNullOrBlank()) {
            existing.firstOrNull { it.mediaId == mediaId }?.let { return it }
        }
        val id = "stk_" + UUID.randomUUID().toString().replace("-", "").take(16)
        val ext = when (mime.lowercase()) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            else -> "jpg"
        }
        val fileName = "$id.$ext"
        File(base, fileName).writeBytes(bytes)
        val item = FavoriteSticker(
            id = id,
            mediaId = mediaId,
            fileName = fileName,
            mime = mime,
            width = width,
            height = height,
            addedAt = System.currentTimeMillis(),
        )
        val next = (listOf(item) + existing).take(MAX_FAVORITE_STICKERS)
        if (existing.size >= MAX_FAVORITE_STICKERS) {
            existing.drop(MAX_FAVORITE_STICKERS - 1).forEach { old ->
                File(base, old.fileName).delete()
            }
        }
        saveIndexLocked(context, next)
        item
    }

    fun updateMediaId(context: Context, stickerId: String, mediaId: String) = synchronized(lock) {
        val existing = loadAll(context)
        val updated = existing.map {
            if (it.id == stickerId) it.copy(mediaId = mediaId) else it
        }
        saveIndexLocked(context, updated)
    }

    fun remove(context: Context, stickerId: String): List<FavoriteSticker> = synchronized(lock) {
        val base = dir(context)
        val existing = loadAll(context)
        val target = existing.firstOrNull { it.id == stickerId }
        val next = existing.filterNot { it.id == stickerId }
        if (target != null) {
            File(base, target.fileName).delete()
        }
        saveIndexLocked(context, next)
        next
    }

    private fun saveIndexLocked(context: Context, list: List<FavoriteSticker>) {
        val base = dir(context).apply { mkdirs() }
        val tmp = File(base, ".index.json.tmp")
        val target = indexFile(context)
        tmp.writeText(json.encodeToString(list))
        if (!tmp.renameTo(target)) {
            target.writeText(json.encodeToString(list))
            tmp.delete()
        }
    }
}
