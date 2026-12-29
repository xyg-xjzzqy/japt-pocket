package com.japt.pocket.v2.data.announcement

import android.content.Context
import com.japt.pocket.v2.data.chat.ChatClient
import com.japt.pocket.v2.data.chat.ServerAnnouncementDto
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class AppAnnouncement(
    val id: Long,
    val title: String,
    val content: String,
    val level: String = "info",
    val pinned: Boolean = false,
    val actionLabel: String = "",
    val actionUrl: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    /** 含修订时间戳的唯一已读键：服务端编辑内容后 updatedAt 递增，客户端会自动重新弹出一次。 */
    val versionKey: String get() = "$id:$updatedAt"
    val isImportant: Boolean get() = level.equals("important", ignoreCase = true)
}

internal fun selectPendingAnnouncementPopup(
    announcements: List<AppAnnouncement>,
    acknowledgedKeys: Set<String>,
): AppAnnouncement? = announcements.firstOrNull { it.versionKey !in acknowledgedKeys }

internal fun selectPinnedAnnouncementBanner(
    announcements: List<AppAnnouncement>,
): AppAnnouncement? = announcements.firstOrNull { it.pinned }

/**
 * 服务器下发应用公告仓库：
 * - 复用 [ChatClient] 的固定证书 HTTPS 通道，无需用户登录聊天室即可拉取公开公告；
 * - 本地持久化最新公告快照与已读 versionKey 集合，离线可见置顶横幅、新公告/修订公告自动弹窗一次；
 * - [chatClient] 使用 [Lazy] 注入，冷启动首帧零开销。
 */
@Singleton
class AppAnnouncementRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val chatClient: Lazy<ChatClient>,
) {
    private val appContext = context.applicationContext
    private val prefs by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val json = Json { ignoreUnknownKeys = true }
    private val refreshMutex = Mutex()
    @Volatile
    private var lastFetchedAt: Long = 0L

    private val _announcements = MutableStateFlow<List<AppAnnouncement>>(emptyList())
    val announcements: StateFlow<List<AppAnnouncement>> = _announcements.asStateFlow()

    private val _acknowledgedKeys = MutableStateFlow<Set<String>>(emptySet())
    val acknowledgedKeys: StateFlow<Set<String>> = _acknowledgedKeys.asStateFlow()

    @Volatile
    private var cacheLoaded = false

    private fun ensureCacheLoaded() {
        if (cacheLoaded) return
        synchronized(this) {
            if (cacheLoaded) return
            val cachedRaw = prefs.getString(KEY_CACHED_LIST, null)
            val parsed = cachedRaw?.let { raw ->
                runCatching { json.decodeFromString<List<AppAnnouncement>>(raw) }.getOrNull()
            }.orEmpty()
            val ack = prefs.getStringSet(KEY_ACK_KEYS, emptySet()).orEmpty().toSet()
            _announcements.value = parsed
            _acknowledgedKeys.value = ack
            cacheLoaded = true
        }
    }

    suspend fun refresh(force: Boolean = false) {
        withContext(Dispatchers.IO) {
            ensureCacheLoaded()
            val now = System.currentTimeMillis()
            if (!force && now - lastFetchedAt < MIN_REFRESH_INTERVAL_MS) return@withContext
            refreshMutex.withLock {
                val innerNow = System.currentTimeMillis()
                if (!force && innerNow - lastFetchedAt < MIN_REFRESH_INTERVAL_MS) return@withLock
                val remote = try {
                    chatClient.get().fetchActiveAnnouncements()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                } ?: return@withLock
                val mapped = remote.mapNotNull { it.toDomain() }
                lastFetchedAt = System.currentTimeMillis()
                _announcements.value = mapped
                runCatching {
                    prefs.edit().putString(KEY_CACHED_LIST, json.encodeToString(mapped)).apply()
                }
            }
        }
    }

    fun markPopupAcknowledged(announcement: AppAnnouncement) {
        ensureCacheLoaded()
        val updated = (_acknowledgedKeys.value + announcement.versionKey)
            .toList()
            .takeLast(MAX_STORED_ACK_KEYS)
            .toSet()
        _acknowledgedKeys.value = updated
        prefs.edit().putStringSet(KEY_ACK_KEYS, updated).apply()
    }

    private fun ServerAnnouncementDto.toDomain(): AppAnnouncement? {
        val cleanTitle = title.trim()
        val cleanContent = content.trim()
        if (id <= 0L || cleanTitle.isEmpty() || cleanContent.isEmpty() || !active) return null
        return AppAnnouncement(
            id = id,
            title = cleanTitle,
            content = cleanContent,
            level = level.trim().ifBlank { "info" },
            pinned = pinned,
            actionLabel = actionLabel.trim(),
            actionUrl = actionUrl.trim(),
            createdAt = createdAt,
            updatedAt = updatedAt,
        )
    }

    private companion object {
        const val PREFS_NAME = "japt_app_announcements_v1"
        const val KEY_CACHED_LIST = "cached_announcements_json"
        const val KEY_ACK_KEYS = "acknowledged_version_keys"
        const val MIN_REFRESH_INTERVAL_MS = 60_000L
        const val MAX_STORED_ACK_KEYS = 80
    }
}
