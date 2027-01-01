package com.ebook.login.mvvm.viewmodel

import androidx.annotation.StringRes
import androidx.lifecycle.viewModelScope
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

/** 注册页 UI 状态（发码倒计时 + 覆盖层）。 */
data class RegisterState(
    val codeCountdown: Int = 0,
    override val overlay: Overlay = Overlay.None,
) : OverlayState

/** 注册页用户意图。 */
sealed interface RegisterIntent : UiIntent {
    data class SendCode(val email: String) : RegisterIntent
    data class Register(
        val email: String,
        val code: String,
        val firstPwd: String,
        val secondPwd: String,
    ) : RegisterIntent
}

/** 注册页一次性副作用。 */
sealed interface RegisterEffect : UiEffect {
    data class ShowToast(val text: UiText) : RegisterEffect
    data class NavigateToLogin(val email: String) : RegisterEffect
    data object Finish : RegisterEffect
}

/** 注册成功后由用户主动登录。 */
@HiltViewModel
class RegisterViewModel @Inject constructor(
    private val userRepository: UserRepository,
) : MviViewModel<RegisterState, RegisterIntent, RegisterEffect>(RegisterState()) {

    private val countdown = CodeResendCountdown { seconds -> setState { copy(codeCountdown = seconds) } }

    override fun handleIntent(intent: RegisterIntent) {
        if (currentState.overlay == Overlay.Loading) return
        when (intent) {
            is RegisterIntent.SendCode -> sendCode(intent.email)
            is RegisterIntent.Register ->
                register(intent.email, intent.code, intent.firstPwd, intent.secondPwd)
        }
    }

    private fun sendCode(email: String) {
        if (currentState.codeCountdown > 0) return
        if (email.isBlank()) return toast(R.string.email_empty)
        submit({ userRepository.sendRegisterCode(email.trim()) }) {
            countdown.start(viewModelScope)
            toast(R.string.code_sent)
        }
    }

    private fun register(email: String, code: String, firstPwd: String, secondPwd: String) {
        if (email.isBlank()) return toast(R.string.email_empty)
        if (code.trim().length != 6) return toast(R.string.verify_code_invalid)
        if (firstPwd.isEmpty() || secondPwd.isEmpty()) return toast(R.string.pwd_incomplete)
        if (firstPwd != secondPwd) return toast(R.string.pwd_mismatch)
        val address = email.trim()
        submit({ userRepository.register(address, code.trim(), firstPwd) }) {
            toast(R.string.register_success)
            sendEffect(RegisterEffect.NavigateToLogin(address))
            sendEffect(RegisterEffect.Finish)
        }
    }

    private fun submit(request: suspend () -> Result<Unit>, success: () -> Unit) {
        setState { copy(overlay = Overlay.Loading) }
        viewModelScope.launch {
            try {
                request().onSuccess { success() }.onFailure { error ->
                    reportFailure(TAG, error) { sendEffect(RegisterEffect.ShowToast(UiText.Raw(it))) }
                }
            } finally {
                setState { copy(overlay = Overlay.None) }
            }
        }
    }

    private fun toast(@StringRes text: Int) =
        sendEffect(RegisterEffect.ShowToast(UiText.Res(text)))
}
