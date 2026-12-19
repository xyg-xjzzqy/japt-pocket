package com.japt.pocket.v2.feature.qiekj

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle

/**
 * 胖乖登录迁移码属于长期凭证：写入剪贴板时标记为敏感内容，并在短时间后自动清除。
 * 服务端目前没有一次性迁移码接口，不能在本地伪造；这里只降低剪贴板被预览、读取和残留的风险。
 */
internal object QiekjClipboard {
    const val MIGRATION_TOKEN_TTL_MS = 30_000L
    private const val CLIP_LABEL = "qiekj_login_migration"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var pendingClear: Runnable? = null

    fun copyMigrationToken(context: Context, token: String): Boolean {
        if (token.isBlank()) return false
        val appContext = context.applicationContext
        val clipboard = appContext.getSystemService(ClipboardManager::class.java) ?: return false
        val migrationCode = "qiekj-login:1|$token"
        val clip = ClipData.newPlainText(CLIP_LABEL, migrationCode).apply {
            description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        return try {
            clipboard.setPrimaryClip(clip)
            val clearTask = Runnable { clearIfUnchanged(appContext, migrationCode) }
            synchronized(lock) {
                pendingClear?.let { mainHandler.removeCallbacks(it) }
                pendingClear = clearTask
            }
            mainHandler.postDelayed(clearTask, MIGRATION_TOKEN_TTL_MS)
            true
        } catch (_: RuntimeException) {
            // 剪贴板服务不可用时不留下半完成状态，也不把敏感内容复制到别处。
            false
        }
    }

    private fun clearIfUnchanged(context: Context, expected: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val current = try {
            clipboard.primaryClip
        } catch (_: RuntimeException) {
            null
        } ?: return
        if (current.description.label?.toString() != CLIP_LABEL || current.itemCount <= 0) return
        if (current.getItemAt(0).text?.toString() != expected) return
        try {
            clipboard.clearPrimaryClip()
        } catch (_: RuntimeException) {
            // 系统剪贴板已由用户或系统接管时无需额外处理。
        }
        synchronized(lock) {
            pendingClear = null
        }
    }
}
