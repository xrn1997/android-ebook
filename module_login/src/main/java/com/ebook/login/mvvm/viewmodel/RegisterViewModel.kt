package com.ebook.login.mvvm.viewmodel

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

/**
 * 注册 ViewModel：三步注册
 * （按邮箱发码 → register(邮箱+验证码+密码) → 用户主动登录）。
 *
 * 注册即激活但不发 token，因此注册成功不保存会话、直接引导去登录页。
 */
@HiltViewModel
class RegisterViewModel @Inject constructor(
    private val userRepository: UserRepository,
) : MviViewModel<RegisterState, RegisterIntent, RegisterEffect>(RegisterState()) {

    /** 发码倒计时的共享实现（60 秒频控口径见 [CodeResendCountdown]） */
    private val codeResendCountdown = CodeResendCountdown()

    init {
        viewModelScope.launch {
            codeResendCountdown.seconds.collect { sec ->
                setState { copy(codeCountdown = sec) }
            }
        }
    }

    override fun handleIntent(intent: RegisterIntent) {
        when (intent) {
            is RegisterIntent.SendCode -> sendCode(intent.email)
            is RegisterIntent.Register ->
                register(intent.email, intent.code, intent.firstPwd, intent.secondPwd)
        }
    }

    /**
     * 发送注册验证码（注册专用发码端点，与忘记密码发码分离）。
     * 仅在请求成功后启动倒计时：失败（邮箱为空/网络错误等）不锁按钮，用户可立即重试。
     */
    private fun sendCode(email: String) {
        if (email.isEmpty()) {
            sendEffect(RegisterEffect.ShowToast(UiText.Res(R.string.email_empty)))
            return
        }
        viewModelScope.launch {
            setState { copy(overlay = Overlay.Loading) }
            try {
                val result = userRepository.sendRegisterCode(email)
                result.onSuccess {
                    sendEffect(RegisterEffect.ShowToast(UiText.Res(R.string.code_sent)))
                    startResendCountdown()
                }.onFailure { exception ->
                    reportFailure(TAG, exception) { msg ->
                        sendEffect(RegisterEffect.ShowToast(UiText.Raw(msg)))
                    }
                }
            } finally {
                setState { copy(overlay = Overlay.None) }
            }
        }
    }

    /**
     * 启动 60 秒重发倒计时（秒级递减，归零后按钮恢复可点）。
     * 倒计时驻留 ViewModel 而非 Compose 局部状态：配置变更（旋转）不丢倒计时进度。
     */
    private fun startResendCountdown() = codeResendCountdown.start(viewModelScope)

    /**
     * 注册：邮箱 + 验证码 + 密码。
     *
     * 客户端只做完整性校验（非空/6 位/两次一致），邮箱格式与验证码正确性
     * 交给服务端业务码；成功后跳登录页并预填邮箱（注册不发 token，需主动登录）。
     */
    private fun register(email: String, code: String, firstPwd: String, secondPwd: String) {
        if (email.isEmpty()) { //邮箱为空
            sendEffect(RegisterEffect.ShowToast(UiText.Res(R.string.email_empty)))
            return
        }
        if (code.trim().length != 6) { //验证码应为 6 位
            sendEffect(RegisterEffect.ShowToast(UiText.Res(R.string.verify_code_invalid)))
            return
        }
        if (firstPwd.isEmpty() || secondPwd.isEmpty()) {
            sendEffect(RegisterEffect.ShowToast(UiText.Res(R.string.pwd_incomplete)))
            return
        }
        if (firstPwd != secondPwd) { //两次密码不一致
            sendEffect(RegisterEffect.ShowToast(UiText.Res(R.string.pwd_mismatch)))
            return
        }
        viewModelScope.launch {
            setState { copy(overlay = Overlay.Loading) }
            try {
                val result = userRepository.register(email, code.trim(), firstPwd)
                result.onSuccess {
                    sendEffect(RegisterEffect.ShowToast(UiText.Res(R.string.register_success)))
                    sendEffect(RegisterEffect.NavigateToLogin(email))
                    sendEffect(RegisterEffect.Finish)
                }.onFailure { exception ->
                    reportFailure(TAG, exception) { msg ->
                        sendEffect(RegisterEffect.ShowToast(UiText.Raw(msg)))
                    }
                }
            } finally {
                setState { copy(overlay = Overlay.None) }
            }
        }
    }
}
