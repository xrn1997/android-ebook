package com.ebook.me.mvvm.viewmodel

import androidx.lifecycle.viewModelScope
import com.ebook.api.auth.SessionVersion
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
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 设置页与服务器地址页共用 MVI 状态。 */
data class SettingUiState(
    val session: SessionVersion? = null,
    val cacheSize: String = "",
    val updateState: UpdateState = UpdateState.Idle,
    val hasUpdateAvailable: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val sourcesCount: Int = 0,
    val serverAddressState: ServerAddressUi = ServerAddressUi(),
    override val overlay: Overlay = Overlay.None,
) : OverlayState

/** 设置页与服务器地址页用户意图。 */
sealed interface SettingIntent : UiIntent {
    data object RefreshSettings : SettingIntent
    data object CheckUpdate : SettingIntent
    data object ConsumeUpdateDialog : SettingIntent
    data class SetThemeMode(val mode: ThemeMode) : SettingIntent
    data class Logout(val session: SessionVersion) : SettingIntent
    data class SaveServerAddress(val raw: String) : SettingIntent
    data object ConfirmHttp : SettingIntent
    data object DismissAddressNotice : SettingIntent
    data object ResetServerAddress : SettingIntent
}

/** 设置页一次性副作用。 */
sealed interface SettingEffect : UiEffect {
    data class ShowToast(val text: UiText) : SettingEffect
    data object Finish : SettingEffect
}

@HiltViewModel
class SettingViewModel @Inject constructor(
    private val cacheModel: CacheModel,
    private val userSessionManager: UserSessionManager,
    releaseRepository: ReleaseRepository,
    releaseStateStore: ReleaseStateStore,
    private val themeModeManager: ThemeModeManager,
    private val sourceCatalog: SourceCatalog,
    private val serverAddressStore: ServerAddressStore,
) : MviViewModel<SettingUiState, SettingIntent, SettingEffect>(
    SettingUiState(
        session = userSessionManager.currentUser.value?.session,
        themeMode = themeModeManager.themeMode.value,
        serverAddressState = serverAddressStore.snapshot(),
    )
) {

    private val checkController = ReleaseCheckController(
        state = releaseStateStore,
        checkLatestRelease = releaseRepository::checkLatestRelease,
        scope = viewModelScope,
    )

    val appVersionName: String = releaseStateStore.currentVersionName.orEmpty()

    init {
        viewModelScope.launch {
            userSessionManager.currentUser.collect { user ->
                setState { copy(session = user?.session) }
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
    }

    override fun handleIntent(intent: SettingIntent) {
        when (intent) {
            SettingIntent.RefreshSettings -> {
                refreshCacheSize()
                checkController.refresh()
                val address = serverAddressStore.snapshot()
                updateAddress { if (saving) this else address }
            }
            SettingIntent.CheckUpdate -> checkController.check()
            SettingIntent.ConsumeUpdateDialog -> checkController.consumeDialog()
            is SettingIntent.SetThemeMode -> themeModeManager.setThemeMode(intent.mode)
            is SettingIntent.Logout -> runLogout(intent.session, TheRouter.get(ILoginProvider::class.java))
            is SettingIntent.SaveServerAddress -> saveAddress(intent.raw)
            SettingIntent.ConfirmHttp -> currentState.serverAddressState.confirmHttp?.let(::changeAddress)
            SettingIntent.DismissAddressNotice -> updateAddress { copy(error = null, confirmHttp = null) }
            SettingIntent.ResetServerAddress -> changeAddress(null)
        }
    }

    private fun refreshCacheSize() {
        viewModelScope.launch {
            val size = formatSize(cacheModel.cacheSizeBytes())
            setState { copy(cacheSize = size) }
        }
    }

    private fun updateAddress(change: ServerAddressUi.() -> ServerAddressUi) {
        setState { copy(serverAddressState = serverAddressState.change()) }
    }

    private fun saveAddress(raw: String) {
        val state = currentState.serverAddressState
        if (state.saving) return
        val address = ServerAddress.parse(raw)
        when {
            address == null -> updateAddress { copy(error = AddressError.Invalid) }
            state.isConfigured && address == serverAddressStore.current() -> Unit
            address.isCleartextToRemoteHost -> updateAddress { copy(confirmHttp = address, error = null) }
            else -> changeAddress(address)
        }
    }

    private fun changeAddress(address: ServerAddress?) {
        if (currentState.serverAddressState.saving || address == null && serverAddressStore.current() == null) return
        updateAddress { copy(saving = true, error = null, confirmHttp = null) }
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO + NonCancellable) {
                val written = if (address == null) serverAddressStore.reset() else serverAddressStore.save(address)
                if (written) clearPreviousSession()
                written
            }
            val result = serverAddressStore.snapshot()
            updateAddress { if (saved) result else result.copy(error = AddressError.WriteFailed) }
        }
    }

    private fun clearPreviousSession() {
        val retry = "地址已保存，启动时将重试清理会话"
        try {
            if (!userSessionManager.clearSession()) Logger.w(TAG, retry)
        } catch (e: Exception) {
            Logger.w(TAG, "$retry（${e.javaClass.simpleName}）")
        }
    }

    /** 退出请求可与重新登录交错。只允许结束发起请求时的会话。 */
    internal fun runLogout(owner: SessionVersion, provider: ILoginProvider?) {
        if (currentState.overlay == Overlay.Loading || !userSessionManager.version.sameSession(owner)) return
        setState { copy(overlay = Overlay.Loading) }
        viewModelScope.launch(owner) {
            try {
                if (!userSessionManager.version.sameSession(owner)) return@launch
                val ended: Boolean
                try {
                    provider?.logout()?.getOrThrow()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Logger.w(TAG, "服务端登出失败，仍继续清本地会话")
                } finally {
                    ended = userSessionManager.endSession(owner)
                }
                if (ended) {
                    sendEffect(SettingEffect.ShowToast(UiText.Res(R.string.setting_logout_success)))
                    sendEffect(SettingEffect.Finish)
                }
            } finally {
                setState { copy(overlay = Overlay.None) }
            }
        }
    }
}

enum class AddressError { Invalid, WriteFailed }

data class ServerAddressUi(
    val display: String? = null,
    val isConfigured: Boolean = false,
    val pendingRestart: Boolean = false,
    val saving: Boolean = false,
    val error: AddressError? = null,
    val confirmHttp: ServerAddress? = null,
)

private fun ServerAddressStore.snapshot() = ServerAddressUi(current()?.display, isConfigured, pendingRestart)
