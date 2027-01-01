package com.ebook.login.mvvm.viewmodel

import androidx.lifecycle.viewModelScope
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
import javax.inject.Inject
import kotlinx.coroutines.launch

data class LoginState(
    override val overlay: Overlay = Overlay.None,
) : OverlayState

sealed interface LoginIntent : UiIntent {
    data class Login(val email: String, val password: String) : LoginIntent
}

sealed interface LoginEffect : UiEffect {
    data class ShowToast(val text: UiText) : LoginEffect
    data object SignedIn : LoginEffect
}

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val userRepository: UserRepository,
    private val userSessionManager: UserSessionManager,
) : MviViewModel<LoginState, LoginIntent, LoginEffect>(LoginState()) {

    override fun handleIntent(intent: LoginIntent) {
        when (intent) {
            is LoginIntent.Login -> login(intent.email, intent.password)
        }
    }

    private fun login(email: String, password: String) {
        if (currentState.overlay == Overlay.Loading) return
        if (email.isBlank()) {
            sendEffect(LoginEffect.ShowToast(UiText.Res(R.string.email_empty)))
            return
        }
        if (password.isEmpty()) {
            sendEffect(LoginEffect.ShowToast(UiText.Res(R.string.pwd_empty)))
            return
        }
        val owner = userSessionManager.version
        setState { copy(overlay = Overlay.Loading) }
        viewModelScope.launch(owner) {
            try {
                val result = userRepository.login(email.trim(), password)
                result.onSuccess { session ->
                    if (userSessionManager.saveSession(session, owner)) sendEffect(LoginEffect.SignedIn)
                }.onFailure { throwable ->
                    reportFailure(TAG, throwable) { msg ->
                        sendEffect(LoginEffect.ShowToast(UiText.Raw(msg)))
                    }
                }
            } finally {
                setState { copy(overlay = Overlay.None) }
            }
        }
    }
}
