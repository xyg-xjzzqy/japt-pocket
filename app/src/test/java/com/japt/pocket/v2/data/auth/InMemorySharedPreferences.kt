package com.japt.pocket.v2.data.auth

import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap

/** 进程内线程安全 SharedPreferences，仅用于不依赖 Android Keystore 的 JVM 单测。 */
internal class InMemorySharedPreferences : SharedPreferences {
    private val lock = Any()
    private val values = ConcurrentHashMap<String, Any>()

    override fun getAll(): MutableMap<String, *> = HashMap(values)

    override fun getString(key: String, defValue: String?): String? =
        values[key] as? String ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as? Set<String>)?.toMutableSet() ?: defValues

    override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue

    override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue

    override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue

    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        values[key] as? Boolean ?: defValue

    override fun contains(key: String): Boolean = values.containsKey(key)

    override fun edit(): SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    private inner class Editor : SharedPreferences.Editor {
        private val updates = LinkedHashMap<String, Any>()
        private var clearRequested = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor {
            if (value == null) remove(key) else updates[key] = value
            return this
        }

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor {
            if (values == null) remove(key) else updates[key] = values.toSet()
            return this
        }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor {
            updates[key] = value
            return this
        }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor {
            updates[key] = value
            return this
        }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor {
            updates[key] = value
            return this
        }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor {
            updates[key] = value
            return this
        }

        override fun remove(key: String): SharedPreferences.Editor {
            updates[key] = REMOVED
            return this
        }

        override fun clear(): SharedPreferences.Editor {
            clearRequested = true
            updates.clear()
            return this
        }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            synchronized(lock) {
                if (clearRequested) values.clear()
                updates.forEach { (key, value) ->
                    if (value === REMOVED) values.remove(key) else values[key] = value
                }
            }
        }
    }

    private companion object {
        val REMOVED = Any()
    }
}
