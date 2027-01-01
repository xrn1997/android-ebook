package com.ebook.api.testfixture

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences

/** 模拟 Android 先更新内存、再返回落盘结果的行为。 */
class FakeSharedPreferences : SharedPreferences {
    private val values = mutableMapOf<String, Any?>()

    private var persisted = emptyMap<String, Any?>()
    var commitSucceeds = true
    var failNextCommit = false

    fun restart() {
        values.clear()
        values.putAll(persisted)
    }

    override fun getAll(): MutableMap<String, *> = values.toMutableMap()

    override fun getString(key: String?, defValue: String?): String? =
        values[key] as? String ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as? Set<String>)?.toMutableSet() ?: defValues

    override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue

    override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue

    override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue

    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        values[key] as? Boolean ?: defValue

    override fun contains(key: String?): Boolean = values.containsKey(key)

    override fun edit(): SharedPreferences.Editor = FakeEditor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    private inner class FakeEditor : SharedPreferences.Editor {
        private val puts = mutableMapOf<String, Any?>()
        private val removals = mutableSetOf<String>()
        private var clear = false

        override fun putString(key: String, value: String?) = apply { puts[key] = value }

        override fun putStringSet(key: String, values: MutableSet<String>?) =
            apply { puts[key] = values?.toSet() }

        override fun putInt(key: String, value: Int) = apply { puts[key] = value }

        override fun putLong(key: String, value: Long) = apply { puts[key] = value }

        override fun putFloat(key: String, value: Float) = apply { puts[key] = value }

        override fun putBoolean(key: String, value: Boolean) = apply { puts[key] = value }

        override fun remove(key: String) = apply { removals += key }

        override fun clear() = apply { clear = true }

        override fun commit(): Boolean {
            applyToValues()
            val saved = commitSucceeds && !failNextCommit
            failNextCommit = false
            if (saved) persisted = values.toMap()
            return saved
        }

        override fun apply() {
            applyToValues()
            persisted = values.toMap()
        }

        private fun applyToValues() {
            if (clear) values.clear()
            removals.forEach(values::remove)
            puts.forEach { (key, value) ->
                if (value == null) values.remove(key) else values[key] = value
            }
        }
    }
}

/** 只替换 getSharedPreferences 的 Context：其余行为与被包装的 Context 一致。 */
class FakeSpContext(
    base: Context,
    private val sp: SharedPreferences,
) : ContextWrapper(base) {
    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = sp
}
