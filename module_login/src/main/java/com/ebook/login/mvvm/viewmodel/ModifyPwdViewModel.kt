package com.ebook.login.mvvm.viewmodel

import androidx.lifecycle.viewModelScope
import com.ebook.common.domain.UserSessionManager
import com.ebook.common.util.reportFailure
import com.ebook.login.R
import com.ebook.login.repository.UserRepository
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import com.xrn1997.common.mvi.UiText
import com.xrn1997.common.util.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 密码管理页（验证身份 / 修改重置密码）共用状态。 */
data class ModifyPwdState(
    val codeCountdown: Int = 0,
) : UiState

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

/**
 * 密码管理 ViewModel：承载双路径（已登录改密 / 忘记密码重置）。
 *
 * - 忘记密码路径：[ModifyPwdIntent.SendForgotCode] 按邮箱发码 → [ModifyPwdIntent.ToResetPage]
 *   携 email+验证码进入 [com.ebook.login.ModifyPwdActivity] 的 RESET 模式 → [ModifyPwdIntent.Reset]
 *   由服务端校验验证码并重置；
 * - 已登录改密路径：[ModifyPwdIntent.Modify] 携旧密码调改密端点（旧密码由服务端校验，A0210）。
 */
@HiltViewModel
class ModifyPwdViewModel @Inject constructor(
    private val userRepository: UserRepository,
    private val userSessionManager: UserSessionManager,
) : MviViewModel<ModifyPwdState, ModifyPwdIntent, ModifyPwdEffect>(ModifyPwdState()) {

    /** 发码倒计时的共享实现（60 秒频控口径见 [CodeResendCountdown]） */
    private val codeResendCountdown = CodeResendCountdown()

    init {
        viewModelScope.launch {
            codeResendCountdown.seconds.collect { sec ->
                setState { copy(codeCountdown = sec) }
            }
        }
    }

    override fun handleIntent(intent: ModifyPwdIntent) {
        when (intent) {
            is ModifyPwdIntent.SendForgotCode -> sendForgotCode(intent.email)
            is ModifyPwdIntent.ToResetPage -> toResetPage(intent.email, intent.code)
            is ModifyPwdIntent.Modify -> modify(intent.oldPwd, intent.newPwd, intent.confirmPwd)
            is ModifyPwdIntent.Reset -> reset(intent.email, intent.code, intent.newPwd, intent.confirmPwd)
        }
    }

    /**
     * 忘记密码发码：纯邮箱入参，服务端发 6 位验证码邮件（频控命中返回 A0241）。
     * 仅在请求成功后启动倒计时：失败（邮箱为空/网络错误等）不锁按钮，用户可立即重试。
     */
    private fun sendForgotCode(email: String) {
        if (email.isEmpty()) {
            sendEffect(ModifyPwdEffect.ShowToast(UiText.Res(R.string.email_empty)))
            return
        }
        viewModelScope.launch {
            val result = userRepository.sendForgotPasswordCode(email)
            result.onSuccess {
                sendEffect(ModifyPwdEffect.ShowToast(UiText.Res(R.string.code_sent)))
                startResendCountdown()
            }.onFailure { exception ->
                reportFailure(TAG, exception) { msg ->
                    sendEffect(ModifyPwdEffect.ShowToast(UiText.Raw(msg)))
                }
            }
        }
    }

    /**
     * 启动 60 秒重发倒计时（秒级递减，归零后按钮恢复可点）。
     * 倒计时驻留 ViewModel 而非 Compose 局部状态：配置变更（旋转）不丢倒计时进度。
     */
    private fun startResendCountdown() = codeResendCountdown.start(viewModelScope)

    /**
     * 携邮箱与验证码进入改密页 RESET 模式。
     *
     * 客户端只校验填写完整性；验证码正确性由服务端在 [reset] 时校验，
     * 避免本地校验与服务端状态（过期/次数）脱节。
     */
    private fun toResetPage(email: String, code: String) {
        if (email.isEmpty()) {
            sendEffect(ModifyPwdEffect.ShowToast(UiText.Res(R.string.email_empty)))
            return
        }
        val trimmedCode = code.trim()
        if (trimmedCode.length != 6) {
            sendEffect(ModifyPwdEffect.ShowToast(UiText.Res(R.string.verify_code_invalid)))
            return
        }
        Logger.d(TAG, "toResetPage: email:$email")
        sendEffect(ModifyPwdEffect.NavigateToReset(email, trimmedCode))
    }

    /**
     * 已登录改密：旧密码由服务端校验（A0210 旧密码错误）。
     * 改密成功即视为会话失效：清会话并回登录页（服务端改密已使该用户全部 token 失效）。
     *
     * [UserSessionManager.endSession] 是清会话的挂起出口（线程/取消/失败日志契约收在接口，
     * ADR-0056），内部单点经 `clearSession` 一次覆盖用户会话的三处镜像
     * （`user_session` SP、`spUtils` 兼容键、ProfileRepository 进程内身份流），
     * 故此处不得再补调资料侧的清理方法。
     */
    private fun modify(oldPwd: String, newPwd: String, confirmPwd: String) {
        if (oldPwd.isEmpty() || newPwd.isEmpty() || confirmPwd.isEmpty()) {
            sendEffect(ModifyPwdEffect.ShowToast(UiText.Res(R.string.pwd_incomplete)))
            return
        }
        if (newPwd != confirmPwd) { //两次密码不一致
            sendEffect(ModifyPwdEffect.ShowToast(UiText.Res(R.string.pwd_mismatch)))
            return
        }
        // 日志不输出密码，避免敏感信息进入 logcat（release 裁剪之前的残留风险）
        Logger.d(TAG, "modify: 已登录改密")
        viewModelScope.launch {
            val result = userRepository.modifyPwd(oldPwd, newPwd)
            result.onSuccess {
                sendEffect(ModifyPwdEffect.ShowToast(UiText.Res(R.string.modify_success)))
                // 清会话单点收口：token + isLoggedIn + 三处镜像，见方法 KDoc。
                userSessionManager.endSession()
                sendEffect(ModifyPwdEffect.NavigateToLogin())
                sendEffect(ModifyPwdEffect.Finish)
            }.onFailure { exception ->
                reportFailure(TAG, exception) { msg ->
                    sendEffect(ModifyPwdEffect.ShowToast(UiText.Raw(msg)))
                }
            }
        }
    }

    /**
     * 忘记密码重置：邮箱 + 验证码 + 新密码（验证码由服务端校验，A0132/A0241）。
     * 重置成功后引导用户主动登录（预填邮箱）。
     */
    private fun reset(email: String, code: String, newPwd: String, confirmPwd: String) {
        if (newPwd.isEmpty() || confirmPwd.isEmpty()) {
            sendEffect(ModifyPwdEffect.ShowToast(UiText.Res(R.string.pwd_incomplete)))
            return
        }
        if (newPwd != confirmPwd) { //两次密码不一致
            sendEffect(ModifyPwdEffect.ShowToast(UiText.Res(R.string.pwd_mismatch)))
            return
        }
        viewModelScope.launch {
            val result = userRepository.resetPassword(email, code, newPwd)
            result.onSuccess {
                sendEffect(ModifyPwdEffect.ShowToast(UiText.Res(R.string.pwd_reset_success)))
                sendEffect(ModifyPwdEffect.NavigateToLogin(email = email))
                sendEffect(ModifyPwdEffect.Finish)
            }.onFailure { exception ->
                reportFailure(TAG, exception) { msg ->
                    sendEffect(ModifyPwdEffect.ShowToast(UiText.Raw(msg)))
                }
            }
        }
    }
}
