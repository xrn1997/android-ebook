package com.ebook.common

import android.app.Application
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import com.ebook.api.config.ServerAddressStore
import com.ebook.common.domain.SessionExpiry
import com.ebook.common.domain.ThemeMode
import com.ebook.common.domain.ThemeModeManager
import com.ebook.common.domain.UserSessionManager
import com.ebook.common.event.KeyCode
import com.ebook.common.interceptor.LoginInterceptor
import com.ebook.common.store.ReaderPreferences
import com.ebook.source.sandbox.SandboxProcess
import com.xrn1997.common.BaseApplication
import com.xrn1997.common.ui.theme.AppTheme
import com.xrn1997.common.ui.theme.MyApplicationTheme
import com.xrn1997.common.util.Logger
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

private const val TAG = "BookApplication"

open class BookApplication : BaseApplication() {
    private val sessionEntryPoint by lazy {
        EntryPointAccessors.fromApplication(this, SessionEntryPoint::class.java)
    }

    protected fun loginInterceptor(path: String = KeyCode.Login.LOGIN_PATH) =
        LoginInterceptor(path) { sessionEntryPoint.userSessionManager().currentUser.value != null }

    override fun onCreate() {
        super.onCreate()
        // 隔离的脚本进程也会创建 Application，但不能访问宿主数据。
        if (SandboxProcess.isInIsolatedProcess) return
        instance = this
        ReaderPreferences.init(applicationContext)
        registerActivityLifecycleCallbacks(SessionExpiryAlerts { sessionEntryPoint.sessionExpiry() })

        // 首个请求前完成换址补清，避免用旧 refresh token 向新地址认证。
        try {
            applyPendingAddressSessionReset(sessionEntryPoint.serverAddressStore()) {
                sessionEntryPoint.userSessionManager()
            }
        } catch (e: Exception) {
            Logger.w(TAG, "换址兜底清会话失败，保留标记待下次启动重试", e)
        }
        AppTheme.install { content ->
            val manager = ThemeModeManager.instance
            val modeState = manager?.themeMode?.collectAsState()
            val mode = modeState?.value ?: ThemeMode.SYSTEM
            val darkTheme = when (mode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            MyApplicationTheme(darkTheme = darkTheme, content = content)
        }
        // Hilt 注入完成后把 ThemeModeManager 挂到伴生对象，供上方 lambda 在 Compose 重组时读取
        val themeModeManager = EntryPointAccessors.fromApplication(
            applicationContext,
            ThemeModeManagerEntryPoint::class.java,
        ).themeModeManager()
        themeModeManager.installIntoCompanion()
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ThemeModeManagerEntryPoint {
        fun themeModeManager(): ThemeModeManager
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface SessionEntryPoint {
        fun serverAddressStore(): ServerAddressStore
        fun userSessionManager(): UserSessionManager
        fun sessionExpiry(): SessionExpiry
    }

    companion object {
        @Volatile
        private var instance: Application? = null

        /**
         * 返回已初始化的 [Application] 实例。
         *
         * 供非 Hilt 托管的 TheRouter 服务（如 `LoginProvider`）在延迟初始化时获取应用上下文；
         * 不在 `BookApplication` 上挂静态 `context` 字段的理由：保留显式初始化门与可空守卫。
         */
        fun requireApplication(): Application =
            checkNotNull(instance) { "BookApplication has not been initialized" }
    }
}

/** 换址时先清会话再清标记，任一步落盘失败都保留重试机会。无标记时无需构建会话。 */
internal fun applyPendingAddressSessionReset(
    store: ServerAddressStore,
    sessionManager: () -> UserSessionManager,
): Boolean {
    if (!store.hasSessionResetPending()) return true

    val cleared = try {
        sessionManager().clearSession()
    } catch (e: Exception) {
        Logger.w(TAG, "启动补清旧地址会话失败，保留标记待下次启动重试", e)
        false
    }
    if (!cleared) {
        Logger.w(TAG, "旧地址会话未确认清干净，保留标记待下次启动重试")
        return false
    }

    if (!store.clearSessionResetPending()) {
        Logger.w(TAG, "换址标记清除未落盘，下次启动将重复清理（幂等）")
        return false
    }
    Logger.i(TAG, "检测到服务器地址变更，已清除旧地址的会话")
    return true
}
