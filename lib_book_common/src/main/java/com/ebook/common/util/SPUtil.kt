package com.ebook.common.util

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import com.ebook.common.event.KeyCode

/**
 * Kotlin 风格 SPUtil
 * 单例 + 多 SP 文件 + 运算符重载
 */
@SuppressLint("ApplySharedPref")
object SPUtil {

    private const val DEFAULT_SP_NAME = "spUtils"
    private val spMap = mutableMapOf<String, SharedPreferences>()
    private lateinit var appContext: Context

    /**
     * 初始化 SP 上下文（在 `BookApplication.onCreate` 跳过 `:js` 隔离进程之后调用）。
     *
     * 重置缓存映射，保证测试切换宿主 `Application` 时不残留旧实例。
     */
    fun init(context: Context) {
        appContext = context.applicationContext
        spMap.clear()
    }

    /**
     * 获取指定名称的 SharedPreferences
     */
    @SuppressLint("WrongConstant")
    fun getSharedPreferences(
        name: String = DEFAULT_SP_NAME,
        mode: Int = Context.MODE_PRIVATE
    ): SharedPreferences {
        check(::appContext.isInitialized) { "SPUtil.init(context) must be called before accessing SharedPreferences" }
        val spName = name.takeIf { it.isNotBlank() } ?: DEFAULT_SP_NAME
        return spMap.getOrPut(spName) {
            appContext.getSharedPreferences(spName, mode)
        }
    }

    /* -------------------- put -------------------- */
    fun put(key: String, value: Any?, spName: String = DEFAULT_SP_NAME, isCommit: Boolean = false) {
        val editor = getSharedPreferences(spName).edit()
        when (value) {
            is String -> editor.putString(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is Boolean -> editor.putBoolean(key, value)
            is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            null -> editor.remove(key)
            else -> throw IllegalArgumentException("Unsupported type: ${value::class.java}")
        }
        if (isCommit) editor.commit() else editor.apply()
    }

    /* -------------------- get -------------------- */
    @Suppress("UNCHECKED_CAST")
    fun <T> get(key: String, default: T, spName: String = DEFAULT_SP_NAME): T {
        val sp = getSharedPreferences(spName)
        return when (default) {
            is String -> sp.getString(key, default) as T
            is Int -> sp.getInt(key, default) as T
            is Long -> sp.getLong(key, default) as T
            is Float -> sp.getFloat(key, default) as T
            is Boolean -> sp.getBoolean(key, default) as T
            is Set<*> -> sp.getStringSet(key, default as Set<String>) as T
            else -> throw IllegalArgumentException("Unsupported type: ${default!!::class.java}")
        }
    }

    /* -------------------- 辅助方法 -------------------- */
    fun contains(key: String, spName: String = DEFAULT_SP_NAME): Boolean =
        getSharedPreferences(spName).contains(key)

    fun remove(key: String, spName: String = DEFAULT_SP_NAME, isCommit: Boolean = false) {
        val editor = getSharedPreferences(spName).edit().remove(key)
        if (isCommit) editor.commit() else editor.apply()
    }

    fun clear(spName: String = DEFAULT_SP_NAME, isCommit: Boolean = false) {
        val editor = getSharedPreferences(spName).edit().clear()
        if (isCommit) editor.commit() else editor.apply()
    }

    /**
     * 仅清除认证相关数据，保留其他偏好设置。
     *
     * @return 同步落盘时返回 `commit()` 的结果；异步 `apply()` 没有失败反馈，恒为 true。
     *   清会话的安全收尾必须用 `isCommit = true` 并检查返回值（ADR-0052）。
     */
    fun clearAuthData(spName: String = DEFAULT_SP_NAME, isCommit: Boolean = false): Boolean {
        val editor = getSharedPreferences(spName).edit()
        editor.remove(KeyCode.Login.SP_IS_LOGIN)
        editor.remove(KeyCode.Login.SP_USERNAME)
        editor.remove(KeyCode.Login.SP_NICKNAME)
        editor.remove(KeyCode.Login.SP_USER_ID)
        editor.remove(KeyCode.Login.SP_IMAGE)
        return if (isCommit) editor.commit() else {
            editor.apply()
            true
        }
    }

    fun getAll(spName: String = DEFAULT_SP_NAME): Map<String, *> =
        getSharedPreferences(spName).all
}
