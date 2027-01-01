package com.ebook.login.mvvm.viewmodel

import androidx.annotation.StringRes
import androidx.lifecycle.viewModelScope
import com.ebook.api.auth.SessionVersion
import com.ebook.common.domain.UserSessionManager
import com.ebook.common.util.reportFailure
import com.ebook.login.R
import com.ebook.login.repository.UserRepository
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.Overlay
import com.xrn1997.common.mvi.OverlayState
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.coroutines.EmptyCoroutineContext

/** 密码管理页（验证身份 / 修改重置密码）共用状态。 */
data class ModifyPwdState(
    val codeCountdown: Int = 0,
    override val overlay: Overlay = Overlay.None,
) : OverlayState

/** 密码管理页用户意图。 */
sealed interface ModifyPwdIntent : UiIntent {
    data class SendForgotCode(val email: String) : ModifyPwdIntent
    data class ToResetPage(val email: String, val code: String) : ModifyPwdIntent
    data class Modify(val oldPwd: String, val newPwd: String, val confirmPwd: String) : ModifyPwdIntent
    data class Reset(
        val email: String,
        val code: String,
        val newPwd: String,
        val confirmPwd: String,
    ) : ModifyPwdIntent
}

/** 密码管理页一次性副作用。 */
sealed interface ModifyPwdEffect : UiEffect {
    data class ShowToast(val text: UiText) : ModifyPwdEffect
    data class NavigateToReset(val email: String, val code: String) : ModifyPwdEffect
    data class NavigateToLogin(val email: String? = null) : ModifyPwdEffect
    data object Finish : ModifyPwdEffect
}

@HiltViewModel
class ModifyPwdViewModel @Inject constructor(
    private val userRepository: UserRepository,
    private val userSessionManager: UserSessionManager,
) : MviViewModel<ModifyPwdState, ModifyPwdIntent, ModifyPwdEffect>(ModifyPwdState()) {

    private val countdown = CodeResendCountdown { seconds -> setState { copy(codeCountdown = seconds) } }
    private val formSession = userSessionManager.currentUser.value?.session

    override fun handleIntent(intent: ModifyPwdIntent) {
        if (currentState.overlay == Overlay.Loading) return
        when (intent) {
            is ModifyPwdIntent.SendForgotCode -> sendForgotCode(intent.email)
            is ModifyPwdIntent.ToResetPage -> toResetPage(intent.email, intent.code)
            is ModifyPwdIntent.Modify -> modify(intent.oldPwd, intent.newPwd, intent.confirmPwd)
            is ModifyPwdIntent.Reset -> reset(intent.email, intent.code, intent.newPwd, intent.confirmPwd)
        }
    }

    private fun sendForgotCode(email: String) {
        if (currentState.codeCountdown > 0) return
        if (email.isBlank()) return toast(R.string.email_empty)
        submit(request = { userRepository.sendForgotPasswordCode(email.trim()) }) {
            countdown.start(viewModelScope)
            toast(R.string.code_sent)
        }
    }

    private fun toResetPage(email: String, code: String) {
        if (email.isBlank()) return toast(R.string.email_empty)
        if (code.trim().length != 6) return toast(R.string.verify_code_invalid)
        sendEffect(ModifyPwdEffect.NavigateToReset(email.trim(), code.trim()))
    }

    private fun modify(oldPwd: String, newPwd: String, confirmPwd: String) {
        if (oldPwd.isEmpty()) return toast(R.string.pwd_incomplete)
        if (!validPassword(newPwd, confirmPwd)) return
        val owner = formSession
        if (owner == null || !userSessionManager.version.sameSession(owner)) {
            sendEffect(ModifyPwdEffect.Finish)
            return
        }
        submit(owner, { userRepository.modifyPwd(oldPwd, newPwd) }) {
            if (!userSessionManager.endSession(owner)) return@submit
            toast(R.string.modify_success)
            sendEffect(ModifyPwdEffect.NavigateToLogin())
            sendEffect(ModifyPwdEffect.Finish)
        }
    }

    private fun reset(email: String, code: String, newPwd: String, confirmPwd: String) {
        if (!validPassword(newPwd, confirmPwd)) return
        submit(request = { userRepository.resetPassword(email, code, newPwd) }) {
            toast(R.string.pwd_reset_success)
            sendEffect(ModifyPwdEffect.NavigateToLogin(email))
            sendEffect(ModifyPwdEffect.Finish)
        }
    }

    private fun validPassword(password: String, confirmation: String): Boolean {
        when {
            password.isEmpty() || confirmation.isEmpty() -> toast(R.string.pwd_incomplete)
            password != confirmation -> toast(R.string.pwd_mismatch)
            else -> return true
        }
        return false
    }

    private fun submit(
        owner: SessionVersion? = null,
        request: suspend () -> Result<Unit>,
        success: suspend () -> Unit,
    ) {
        setState { copy(overlay = Overlay.Loading) }
        viewModelScope.launch(owner ?: EmptyCoroutineContext) {
            try {
                if (owner != null && !userSessionManager.version.sameSession(owner)) return@launch
                request().onSuccess { success() }.onFailure { error ->
                    reportFailure(TAG, error) { sendEffect(ModifyPwdEffect.ShowToast(UiText.Raw(it))) }
                }
            } finally {
                setState { copy(overlay = Overlay.None) }
            }
        }
    }

    private fun toast(@StringRes text: Int) = sendEffect(ModifyPwdEffect.ShowToast(UiText.Res(text)))
}
