package com.japt.pocket.v2.data.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 硬件 Keystore（AES-256-GCM / AES-256-SIV）加密凭据与会话存储。
 * - 仅保存在本机应用沙盒内且已排除云端备份，绝不上传任何第三方服务器；
 * - 支持异步预热，避免冷启动阻塞主线程；
 * - 默认开启本地加密凭据保活，支持在「我的」中随时关闭并一键擦除。
 */
@Singleton
class TokenStore private constructor(
    prefsProvider: Lazy<SharedPreferences>,
    private val ioScope: CoroutineScope,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        prefsProvider = lazy { createEncryptedPrefs(context) },
        ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    )

    /** 仅用于进程内单元测试注入内存实现；生产环境始终使用硬件加密的 [createEncryptedPrefs]。 */
    internal constructor(prefs: SharedPreferences) : this(
        prefsProvider = lazyOf(prefs),
        ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    )

    private val prefs: SharedPreferences by prefsProvider
    private val secretLock = Any()

    /** 在 Application 启动时于后台线程提前完成 Keystore + Tink 密钥集初始化，消除首帧卡顿。 */
    fun prewarmAsync() {
        ioScope.launch { runCatching { prefs } }
    }

    var autoReloginEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_RELOGIN, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_RELOGIN, value).apply()

    var casTgt: String?
        get() = prefs.getString(KEY_CAS_TGT, null)
        set(value) = prefs.edit().putString(KEY_CAS_TGT, value).apply()

    var casTgtIssuedAt: Long
        get() = prefs.getLong(KEY_CAS_TGT_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_CAS_TGT_AT, value).apply()

    var casAccountHint: String?
        get() = prefs.getString(KEY_CAS_ACCOUNT, null)
        set(value) = prefs.edit().putString(KEY_CAS_ACCOUNT, value).apply()

    var casSavedPassword: String?
        get() = prefs.getString(KEY_CAS_SECRET, null)
        set(value) = putOrRemove(KEY_CAS_SECRET, value)

    var zfLoggedIn: Boolean
        get() = prefs.getBoolean(KEY_ZF_LOGGED_IN, false)
        set(value) = prefs.edit().putBoolean(KEY_ZF_LOGGED_IN, value).apply()

    var zfLoginAt: Long
        get() = prefs.getLong(KEY_ZF_LOGIN_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_ZF_LOGIN_AT, value).apply()

    var zfAccountHint: String?
        get() = prefs.getString(KEY_ZF_ACCOUNT, null)
        set(value) = prefs.edit().putString(KEY_ZF_ACCOUNT, value).apply()

    var zfSavedPassword: String?
        get() = prefs.getString(KEY_ZF_SECRET, null)
        set(value) = putOrRemove(KEY_ZF_SECRET, value)

    /** 4 套业务系统的加密持久化 Cookie 快照（冷启动免重签 ST / 免重登）。 */
    var zfCookiesJson: String?
        get() = prefs.getString(KEY_ZF_COOKIES, null)
        set(value) = putOrRemove(KEY_ZF_COOKIES, value)

    /** 校园聊天的独立设备身份与会话；只保存硬件加密后的 token，绝不复用校园账号 Cookie。 */
    var chatDeviceId: String?
        get() = prefs.getString(KEY_CHAT_DEVICE_ID, null)
        set(value) = putOrRemove(KEY_CHAT_DEVICE_ID, value)

    var chatToken: String?
        get() = prefs.getString(KEY_CHAT_TOKEN, null)
        set(value) = putOrRemove(KEY_CHAT_TOKEN, value)

    var chatUserId: String?
        get() = prefs.getString(KEY_CHAT_USER_ID, null)
        set(value) = putOrRemove(KEY_CHAT_USER_ID, value)

    var chatNickname: String?
        get() = prefs.getString(KEY_CHAT_NICKNAME, null)
        set(value) = putOrRemove(KEY_CHAT_NICKNAME, value)

    /** 签发当前聊天会话时绑定到服务端审批的学号；换号后不能复用旧会话。 */
    var chatStudentId: String?
        get() = prefs.getString(KEY_CHAT_STUDENT_ID, null)
        set(value) = putOrRemove(KEY_CHAT_STUDENT_ID, value)

    var portalCookiesJson: String?
        get() = prefs.getString(KEY_PORTAL_COOKIES, null)
        set(value) = putOrRemove(KEY_PORTAL_COOKIES, value)

    var libCookiesJson: String?
        get() = prefs.getString(KEY_LIB_COOKIES, null)
        set(value) = putOrRemove(KEY_LIB_COOKIES, value)

    var bpmCookiesJson: String?
        get() = prefs.getString(KEY_BPM_COOKIES, null)
        set(value) = putOrRemove(KEY_BPM_COOKIES, value)

    /** 最近一次会话异常/被踢下线/失效提示，用于「账号安全与隐私」页面向用户透明提示。 */
    var lastSessionAlert: String?
        get() = prefs.getString(KEY_LAST_SESSION_ALERT, null)
        set(value) = putOrRemove(KEY_LAST_SESSION_ALERT, value)

    var lastSessionAlertAt: Long
        get() = prefs.getLong(KEY_LAST_SESSION_ALERT_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_SESSION_ALERT_AT, value).apply()

    /** 供宿舍电费、趣智热水、胖乖生活等模块复用的硬件加密键值读写（绝不落明文）。 */
    fun getSecret(key: String): String? = synchronized(secretLock) {
        prefs.getString("ext_$key", null)
    }

    fun putSecret(key: String, value: String?) = synchronized(secretLock) {
        putOrRemove("ext_$key", value)
    }

    /**
     * 原子条件写：仅当 [tokenKey] 当前值仍严格等于 [expectedToken] 时，才写入或清除 [key]。
     * 令牌校验与写入在同一临界区完成，并与 [putSecret] 串行，换号或退出后的迟到响应无法覆盖新账号数据。
     *
     * @return 是否实际写入；令牌已变化或为空时返回 false 且不触碰 [key]。
     */
    fun commitSecretIfToken(
        expectedToken: String,
        key: String,
        value: String?,
        tokenKey: String = CHARGING_TOKEN_KEY,
    ): Boolean = synchronized(secretLock) {
        if (expectedToken.isBlank()) return@synchronized false
        if (prefs.getString("ext_$tokenKey", null) != expectedToken) return@synchronized false
        putOrRemove("ext_$key", value)
        true
    }

    fun hasSavedCredentials(): Boolean =
        (!casAccountHint.isNullOrBlank() && !casSavedPassword.isNullOrBlank()) ||
            (!zfAccountHint.isNullOrBlank() && !zfSavedPassword.isNullOrBlank())

    fun clearSavedCredentials() {
        prefs.edit()
            .remove(KEY_CAS_SECRET)
            .remove(KEY_ZF_SECRET)
            .apply()
    }

    fun clearCas() {
        prefs.edit()
            .remove(KEY_CAS_TGT)
            .remove(KEY_CAS_TGT_AT)
            .remove(KEY_CAS_ACCOUNT)
            .remove(KEY_CAS_SECRET)
            .remove(KEY_PORTAL_COOKIES)
            .remove(KEY_LIB_COOKIES)
            .remove(KEY_BPM_COOKIES)
            .apply()
    }

    fun clearZf() {
        prefs.edit()
            .remove(KEY_ZF_LOGGED_IN)
            .remove(KEY_ZF_LOGIN_AT)
            .remove(KEY_ZF_ACCOUNT)
            .remove(KEY_ZF_SECRET)
            .remove(KEY_ZF_COOKIES)
            .apply()
    }

    fun clearChatSession() {
        prefs.edit()
            .remove(KEY_CHAT_TOKEN)
            .remove(KEY_CHAT_USER_ID)
            .remove(KEY_CHAT_NICKNAME)
            .remove(KEY_CHAT_STUDENT_ID)
            .apply()
    }

    private fun putOrRemove(key: String, value: String?) {
        if (value.isNullOrBlank()) {
            prefs.edit().remove(key).apply()
        } else {
            prefs.edit().putString(key, value).apply()
        }
    }

    companion object {
        /** 闪开充电访问令牌在 [getSecret]/[putSecret] 中使用的键名。 */
        const val CHARGING_TOKEN_KEY = "issks_charge_token"

        private const val FILE_NAME = "secure_prefs_v2"
        private const val KEY_AUTO_RELOGIN = "auto_relogin_enabled"
        private const val KEY_CAS_TGT = "cas_tgt"
        private const val KEY_CAS_TGT_AT = "cas_tgt_at"
        private const val KEY_CAS_ACCOUNT = "cas_account_hint"
        private const val KEY_CAS_SECRET = "cas_secret_enc"
        private const val KEY_ZF_LOGGED_IN = "zf_logged_in"
        private const val KEY_ZF_LOGIN_AT = "zf_login_at"
        private const val KEY_ZF_ACCOUNT = "zf_account_hint"
        private const val KEY_ZF_SECRET = "zf_secret_enc"
        private const val KEY_ZF_COOKIES = "zf_cookies_json"
        private const val KEY_PORTAL_COOKIES = "portal_cookies_json"
        private const val KEY_LIB_COOKIES = "lib_cookies_json"
        private const val KEY_BPM_COOKIES = "bpm_cookies_json"
        private const val KEY_CHAT_DEVICE_ID = "chat_device_id"
        private const val KEY_CHAT_TOKEN = "chat_token_enc"
        private const val KEY_CHAT_USER_ID = "chat_user_id"
        private const val KEY_CHAT_NICKNAME = "chat_nickname"
        private const val KEY_CHAT_STUDENT_ID = "chat_student_id"
        private const val KEY_LAST_SESSION_ALERT = "last_session_alert"
        private const val KEY_LAST_SESSION_ALERT_AT = "last_session_alert_at"

        private fun createEncryptedPrefs(context: Context): SharedPreferences {
            fun open(): SharedPreferences {
                val masterKey = MasterKey.Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                return EncryptedSharedPreferences.create(
                    context,
                    FILE_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                )
            }
            return runCatching { open() }.getOrElse {
                runCatching { context.deleteSharedPreferences(FILE_NAME) }
                runCatching { open() }.getOrElse {
                    // 安全降级：Keystore/Tink 不可用时只保留进程内临时存储，绝不把 TGT、密码、Cookie 明文落盘。
                    MemorySharedPreferences()
                }
            }
        }
    }
}

/** 仅存在于进程内存中的 SharedPreferences 降级实现；进程结束即丢失，不写任何磁盘文件。 */
private class MemorySharedPreferences : SharedPreferences {
    private val values = ConcurrentHashMap<String, Any>()
    private val listeners = CopyOnWriteArraySet<SharedPreferences.OnSharedPreferenceChangeListener>()

    override fun getAll(): MutableMap<String, *> = HashMap(values)

    override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as? Set<String>)?.toMutableSet() ?: defValues

    override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue

    override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue

    override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue

    override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue

    override fun contains(key: String): Boolean = values.containsKey(key)

    override fun edit(): SharedPreferences.Editor = MemoryEditor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) {
        if (listener != null) listeners.add(listener)
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) {
        if (listener != null) listeners.remove(listener)
    }

    private inner class MemoryEditor : SharedPreferences.Editor {
        private val pending = LinkedHashMap<String, Any?>()
        private var clearRequested = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor = apply {
            pending[key] = value
        }

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            pending[key] = values?.toSet()
        }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { pending[key] = value }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { pending[key] = value }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { pending[key] = value }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { pending[key] = value }

        override fun remove(key: String): SharedPreferences.Editor = apply { pending[key] = null }

        override fun clear(): SharedPreferences.Editor = apply {
            clearRequested = true
            pending.clear()
        }

        override fun commit(): Boolean {
            applyChanges()
            return true
        }

        override fun apply() {
            applyChanges()
        }

        private fun applyChanges() {
            val changed = LinkedHashSet<String>()
            if (clearRequested) {
                changed.addAll(values.keys)
                values.clear()
            }
            pending.forEach { (key, value) ->
                if (value == null) values.remove(key) else values[key] = value
                changed.add(key)
            }
            changed.forEach { key ->
                listeners.forEach { listener ->
                    runCatching { listener.onSharedPreferenceChanged(this@MemorySharedPreferences, key) }
                }
            }
        }
    }
}
