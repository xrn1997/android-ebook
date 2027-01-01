package com.ebook.api.config

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 网络基址和认证白名单只读 [effective]，重启后一起切换。设置页读最近一次确认写入的 [current]。
 * 历史远端 HTTP 地址仍可编辑，但在用户确认前不参与网络请求。
 */
@Singleton
class ServerAddressStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private data class Config(
        val address: ServerAddress?,
        val resetPending: Boolean,
        val needsConfirmation: Boolean = false,
    ) {
        val approved: ServerAddress? get() = address.takeUnless { needsConfirmation }
    }

    @Volatile
    private var config = readConfig()
    private val processAddress = config.approved

    fun effective(): ServerAddress? = processAddress

    fun current(): ServerAddress? = config.address

    val isConfigured: Boolean get() = config.approved != null

    val pendingRestart: Boolean get() = config.approved != processAddress

    private fun readConfig(): Config {
        val stored = sp.getString(KEY_ADDRESS, null)
        val address = stored?.let(ServerAddress::parse)
        if (stored != null && address == null) sp.edit {
            remove(KEY_ADDRESS)
            remove(KEY_HTTP_CONFIRMED)
        }
        val unconfirmed = address?.isCleartextToRemoteHost == true && !sp.getBoolean(KEY_HTTP_CONFIRMED, false)
        val pending = unconfirmed || sp.getBoolean(KEY_SESSION_RESET_PENDING, false)
        return Config(address, pending, unconfirmed)
    }

    /** 保存用户在设置页确认的地址。display 保留显式的 :80，避免重启后误补为 :9090。 */
    fun save(address: ServerAddress): Boolean = update { Config(address, resetPending = true) }

    fun reset(): Boolean = update { Config(null, resetPending = true) }

    fun hasSessionResetPending(): Boolean = config.resetPending

    fun clearSessionResetPending(): Boolean = update { copy(resetPending = false) }

    @Synchronized
    private fun update(change: Config.() -> Config): Boolean {
        val next = config.change()
        if (!next.editor().commit()) {
            // commit 先改进程内缓存。恢复上次确认的整份配置，避免后续写入夹带失败的地址。
            config.editor().apply()
            return false
        }
        config = next
        return true
    }

    private fun Config.editor() = sp.edit()
        .putString(KEY_ADDRESS, address?.display)
        .putBoolean(KEY_HTTP_CONFIRMED, approved?.isCleartextToRemoteHost == true)
        .putBoolean(KEY_SESSION_RESET_PENDING, resetPending)

    private companion object {
        const val PREFS_NAME = "server_address"
        const val KEY_ADDRESS = "address"
        const val KEY_HTTP_CONFIRMED = "http_confirmed"
        const val KEY_SESSION_RESET_PENDING = "session_reset_pending"
    }
}
