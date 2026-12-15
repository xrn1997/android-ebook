package com.ebook.me.mvvm.viewmodel

import androidx.lifecycle.viewModelScope
import com.ebook.api.config.ServerAddress
import com.ebook.api.config.ServerAddressStore
import com.ebook.common.analyze.source.SourceCatalog
import com.ebook.common.domain.ThemeMode
import com.ebook.common.domain.ThemeModeManager
import com.ebook.common.domain.UserSessionManager
import com.ebook.common.provider.ILoginProvider
import com.ebook.common.util.formatSize
import com.ebook.me.R
import com.ebook.me.repository.CacheModel
import com.ebook.me.repository.ReleaseRepository
import com.ebook.me.repository.ReleaseStateStore
import com.therouter.TheRouter
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.Overlay
import com.xrn1997.common.mvi.OverlayState
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiText
import com.xrn1997.common.util.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/** 设置页与服务器地址页共用 MVI 状态。 */
data class SettingUiState(
    val isLoggedIn: Boolean = false,
    val cacheSize: String = "",
    val updateState: UpdateState = UpdateState.Idle,
    val hasUpdateAvailable: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val sourcesCount: Int = 0,
    val serverAddressState: ServerAddressUi = ServerAddressUi(
        display = null,
        isConfigured = false,
        pendingRestart = false,
    ),
    val addressChangeInProgress: Boolean = false,
    override val overlay: Overlay = Overlay.None,
) : OverlayState

/** 设置页与服务器地址页用户意图。 */
sealed interface SettingIntent : UiIntent {
    data object RefreshCacheSize : SettingIntent
    data object RefreshUpdateBadge : SettingIntent
    data object CheckUpdate : SettingIntent
    data object ConsumeUpdateDialog : SettingIntent
    data class SetThemeMode(val mode: ThemeMode) : SettingIntent
    data object Logout : SettingIntent
    data class SaveServerAddress(
        val raw: String,
        val onOutcome: (ServerAddressSaveOutcome) -> Unit,
    ) : SettingIntent
    data class ResetServerAddress(
        val onOutcome: (ServerAddressSaveOutcome) -> Unit,
    ) : SettingIntent
}

/** 设置页一次性副作用。 */
sealed interface SettingEffect : UiEffect {
    data class ShowToast(val text: UiText) : SettingEffect
    data object Finish : SettingEffect
}

/**
 * 设置页 ViewModel。
 *
 * 职责：
 * - 缓存：展示 cacheDir 总占用（点击入口跳缓存管理页做分类清理，本页不再直接清理）
 * - 版本更新检查：主动（用户点「检查更新」即时）与静默（进设置页且距上次 ≥7 天）两种触发
 * - 外观主题：经 [ThemeModeManager] 读写并在 [SettingUiState.themeMode] 投影
 * - 退出登录：整条收尾（作废服务端 → 清本地 → 提示 + 关页）都在 [viewModelScope] 内跑完
 * - 服务器地址：暴露当前地址、是否自定义与「待重启」（[SettingUiState.serverAddressState]）
 * - 书源入口计数：给「通用」组的「书源管理」行提供副标题（[SettingUiState.sourcesCount]）
 */
@HiltViewModel
class SettingViewModel @Inject constructor(
    private val cacheModel: CacheModel,
    private val userSessionManager: UserSessionManager,
    private val releaseRepository: ReleaseRepository,
    private val releaseStateStore: ReleaseStateStore,
    private val themeModeManager: ThemeModeManager,
    private val sourceCatalog: SourceCatalog,
    private val serverAddressStore: ServerAddressStore,
) : MviViewModel<SettingUiState, SettingIntent, SettingEffect>(
    SettingUiState(
        isLoggedIn = userSessionManager.isLoggedIn.value,
        themeMode = themeModeManager.themeMode.value,
        serverAddressState = ServerAddressUi(
            display = serverAddressStore.current()?.display,
            isConfigured = serverAddressStore.isConfigured,
            pendingRestart = serverAddressStore.pendingRestart,
        ),
    )
) {

    /**
     * 版本检查会话：单飞、静默→弹窗升级、关窗取消与结论落盘都归它（见 [ReleaseCheckController]）。
     */
    private val checkController = ReleaseCheckController(
        state = releaseStateStore,
        checkLatestRelease = releaseRepository::checkLatestRelease,
        scope = viewModelScope,
    )

    /**
     * 版本行展示的本地版本号（读不到为空串，占位文案由 UI 层经字符串资源决定）。
     */
    val appVersionName: String = releaseStateStore.currentVersionName.orEmpty()

    /**
     * 登出在途标志：连点「退出登录」只放行一次（服务端作废与本地清理都不该重跑）。
     */
    private val logoutInProgress = AtomicBoolean(false)

    /**
     * 地址写入在途标志：save 与 reset 共用一笔闸门。
     */
    private val addressChangeGate = AtomicBoolean(false)

    init {
        viewModelScope.launch {
            userSessionManager.isLoggedIn.collect { loggedIn ->
                setState { copy(isLoggedIn = loggedIn) }
            }
        }
        viewModelScope.launch {
            checkController.uiState.collect { update ->
                setState { copy(updateState = update) }
            }
        }
        viewModelScope.launch {
            checkController.hasUpdateAvailable.collect { hasUpdate ->
                setState { copy(hasUpdateAvailable = hasUpdate) }
            }
        }
        viewModelScope.launch {
            themeModeManager.themeMode.collect { mode ->
                setState { copy(themeMode = mode) }
            }
        }
        viewModelScope.launch {
            sourceCatalog.observeSources().collect { items ->
                setState { copy(sourcesCount = items.size) }
            }
        }
        refreshCacheSize()
        // 进设置页时按 7 天限频静默刷新「是否有新版本」的角标状态（不弹窗）
        checkController.startSilentRefresh()
    }

    override fun handleIntent(intent: SettingIntent) {
        when (intent) {
            SettingIntent.RefreshCacheSize -> refreshCacheSize()
            SettingIntent.RefreshUpdateBadge -> refreshUpdateBadge()
            SettingIntent.CheckUpdate -> {
                checkController.check(manual = true)
                setState { copy(updateState = checkController.uiState.value) }
            }
            SettingIntent.ConsumeUpdateDialog -> {
                checkController.consumeDialog()
                setState { copy(updateState = checkController.uiState.value) }
            }
            is SettingIntent.SetThemeMode -> themeModeManager.setThemeMode(intent.mode)
            SettingIntent.Logout -> runLogout(TheRouter.get(ILoginProvider::class.java))
            is SettingIntent.SaveServerAddress -> saveServerAddress(intent.raw, intent.onOutcome)
            is SettingIntent.ResetServerAddress -> resetServerAddress(intent.onOutcome)
        }
    }

    private fun refreshCacheSize() {
        viewModelScope.launch {
            val size = formatSize(cacheModel.cacheSizeBytes())
            setState { copy(cacheSize = size) }
        }
    }

    private fun refreshUpdateBadge() {
        checkController.refreshBadge()
    }

    /** 保存服务器地址。 */
    private fun saveServerAddress(raw: String, onOutcome: (ServerAddressSaveOutcome) -> Unit) {
        val parsed = ServerAddress.parse(raw)
        when {
            parsed == null -> {
                onOutcome(ServerAddressSaveOutcome.Invalid)
                return
            }
            parsed == serverAddressStore.current() -> {
                onOutcome(ServerAddressSaveOutcome.Unchanged)
                return
            }
            !addressChangeGate.compareAndSet(false, true) -> {
                onOutcome(ServerAddressSaveOutcome.InProgress)
                return
            }
        }
        launchAddressChange(
            write = { serverAddressStore.save(parsed) },
            onOutcome = onOutcome,
        )
    }

    /** 清除配置（回到未配置）：未配置时是空操作；已配置时与换址同处置。 */
    private fun resetServerAddress(onOutcome: (ServerAddressSaveOutcome) -> Unit) {
        when {
            !serverAddressStore.isConfigured -> {
                onOutcome(ServerAddressSaveOutcome.Unchanged)
                return
            }
            !addressChangeGate.compareAndSet(false, true) -> {
                onOutcome(ServerAddressSaveOutcome.InProgress)
                return
            }
        }
        launchAddressChange(
            write = { serverAddressStore.reset() },
            onOutcome = onOutcome,
        )
    }

    private fun launchAddressChange(
        write: () -> Boolean,
        onOutcome: (ServerAddressSaveOutcome) -> Unit,
    ) {
        setState { copy(addressChangeInProgress = true) }
        viewModelScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO + NonCancellable) {
                    if (!write()) {
                        return@withContext ServerAddressSaveOutcome.Failed
                    }
                    if (!userSessionManager.clearSession()) {
                        Logger.w(TAG, "地址已保存，但会话未确认清干净；启动兜底将按标记重试")
                    }
                    val nextAddress = currentServerAddressUi()
                    setState { copy(serverAddressState = nextAddress) }
                    ServerAddressSaveOutcome.Saved
                }
                onOutcome(outcome)
            } finally {
                addressChangeGate.set(false)
                setState { copy(addressChangeInProgress = false) }
            }
        }
    }

    /** 从 store 现读三档，作为状态流的唯一来源（初始与每次写后都走这里）。 */
    private fun currentServerAddressUi() = ServerAddressUi(
        display = serverAddressStore.current()?.display,
        isConfigured = serverAddressStore.isConfigured,
        pendingRestart = serverAddressStore.pendingRestart,
    )

    /**
     * 登出编排：闸门 → 等待态 → 尽力作废服务端 → 无条件清本地 → 提示 + 关页。
     *
     * internal 是给测试留的最小接缝，验证顺序、闸门与覆盖层。
     */
    internal fun runLogout(provider: ILoginProvider?) {
        if (!logoutInProgress.compareAndSet(false, true)) return
        viewModelScope.launch {
            setState { copy(overlay = Overlay.Loading) }
            try {
                provider?.logout()?.onFailure {
                    Logger.w(TAG, "服务端登出失败，仍继续清本地会话：${it.message}")
                }
                // 清会话走挂起出口：IO 派发、NonCancellable 段与失败日志都收在接口里（ADR-0056）
                userSessionManager.endSession()
                sendEffect(SettingEffect.ShowToast(UiText.Res(R.string.setting_logout_success)))
                sendEffect(SettingEffect.Finish)
            } finally {
                setState { copy(overlay = Overlay.None) }
                logoutInProgress.set(false)
            }
        }
    }
}

/** 设置页「服务器地址」行与服务器地址页的展示态。 */
data class ServerAddressUi(
    /** 当前配置的完整地址；null = 未配置（应用不带默认地址，ADR-0053）。 */
    val display: String?,
    /** 是否已配置：false 即未配置，决定行徽标（未配置/自定义）与「清除配置」按钮显隐。 */
    val isConfigured: Boolean,
    /** 已改地址（含清除）但本进程尚未重启：[com.ebook.api.config.ServerAddressStore.pendingRestart] 的转发。 */
    val pendingRestart: Boolean,
)

/** 保存/清除配置的一次性结果，由 UI 决定关窗、行内报错或弹重启提示。 */
sealed interface ServerAddressSaveOutcome {
    data object Invalid : ServerAddressSaveOutcome
    data object Unchanged : ServerAddressSaveOutcome

    /** 写入在途期间的重复触发：保持对话框，不重复落盘/清会话。 */
    data object InProgress : ServerAddressSaveOutcome

    /** 落盘失败：不清会话、不催重启，UI 留在对话框并提示重试。 */
    data object Failed : ServerAddressSaveOutcome
    data object Saved : ServerAddressSaveOutcome
}
