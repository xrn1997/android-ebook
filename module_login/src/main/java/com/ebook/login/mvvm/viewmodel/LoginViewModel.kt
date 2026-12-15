package com.ebook.login.mvvm.viewmodel

import android.os.Bundle
import androidx.lifecycle.viewModelScope
import com.ebook.common.domain.UserSessionManager
import com.ebook.common.event.KeyCode
import com.ebook.common.interceptor.LoginInterceptor
import com.ebook.common.repository.ProfileRepository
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

/** 登录页 UI 状态（覆盖层）。 */
data class LoginState(
    override val overlay: Overlay = Overlay.None,
) : OverlayState

/** 登录页用户意图。 */
sealed interface LoginIntent : UiIntent {
    data class Login(
        val email: String,
        val password: String,
        val bundle: Bundle?,
    ) : LoginIntent
}

/** 登录页一次性副作用。 */
sealed interface LoginEffect : UiEffect {
    data class ShowToast(val text: UiText) : LoginEffect
    data class NavigateToTarget(val interceptPath: String?) : LoginEffect
    data object Finish : LoginEffect
}

/**
 * 登录 ViewModel：邮箱 + 密码登录（邮箱为登录主标识，见 ADR-0009）。
 *
 * 登录成功后经 [UserSessionManager.saveSession] 建立会话（身份 + 双 token 持久化，
 * access token 同步写入 TokenHolder），并按来源路径发出回跳副作用。
 * A0230 过期由网络层单飞静默刷新收口，本页失败分支只处理「救不回来」以外的异常。
 */
@HiltViewModel
class LoginViewModel @Inject constructor(
    private val userRepository: UserRepository,
    private val profileRepository: ProfileRepository,
    private val userSessionManager: UserSessionManager,
) : MviViewModel<LoginState, LoginIntent, LoginEffect>(LoginState()) {

    /** 防重复点击登录：请求在途时忽略后续触发 */
    private var isLoggingIn = false

    override fun handleIntent(intent: LoginIntent) {
        when (intent) {
            is LoginIntent.Login -> login(intent.email, intent.password, intent.bundle)
        }
    }

    /**
     * 发起登录：客户端只做非空校验，账号/密码正确性交给服务端业务码。
     * 成功后保存会话、刷新本地资料缓存（头像/昵称）并下发跳转与关闭副作用。
     */
    private fun login(email: String, password: String, bundle: Bundle?) {
        if (isLoggingIn) return  // 防止重复登录
        if (email.isEmpty()) {
            sendEffect(LoginEffect.ShowToast(UiText.Res(R.string.email_empty)))
            return
        }
        if (password.isEmpty()) {
            sendEffect(LoginEffect.ShowToast(UiText.Res(R.string.pwd_empty)))
            return
        }
        viewModelScope.launch {
            isLoggingIn = true
            setState { copy(overlay = Overlay.Loading) }
            try {
                val result = userRepository.login(email, password)
                result.onSuccess { session ->
                    // 保存会话信息到 UserSessionManager
                    // saveSession 会将 token 写入 TokenHolder，AuthInterceptor 自动附加到请求头
                    userSessionManager.saveSession(session, session.refreshToken)
                    profileRepository.updatePicture(session.avatar)
                    profileRepository.updateNickname(session.nickname)
                    sendSuccessEffects(bundle)
                }.onFailure { throwable ->
                    reportFailure(TAG, throwable) { msg ->
                        sendEffect(LoginEffect.ShowToast(UiText.Raw(msg)))
                    }
                }
            } finally {
                isLoggingIn = false
                setState { copy(overlay = Overlay.None) }
            }
        }
    }

    /**
     * 登录成功后的导航与收尾副作用：
     *
     * - **拦截回跳**：页面被 [LoginInterceptor] 拦截跳登录时，TheRouter 自动写入的
     *   `therouter_path` 是**原始目标页** URL（如书籍详情页）→ 登录成功后回跳原页；
     * - **主动跳登录**（改密/注册/会话过期后）：`therouter_path` 是 LOGIN_PATH 自身
     *   （或其带参形式 `login?email=xxx`）→ 此时登录页只是流程中转站，应清掉中间
     *   链路页面（编辑资料/注册等）回主界面，而非回退到改密/注册前的页面。
     *
     * 提示先于跳转/关闭发出（`Channel` FIFO），保证页面在销毁前消费完 Toast。
     */
    private fun sendSuccessEffects(bundle: Bundle?) {
        val path = bundle?.getString(KeyCode.Login.PATH)
        val interceptTarget = path?.takeUnless {
            it == KeyCode.Login.LOGIN_PATH || it.startsWith("${KeyCode.Login.LOGIN_PATH}?")
        }
        sendEffect(LoginEffect.ShowToast(UiText.Res(R.string.login_success)))
        sendEffect(LoginEffect.NavigateToTarget(interceptTarget))
        sendEffect(LoginEffect.Finish)
    }
}
