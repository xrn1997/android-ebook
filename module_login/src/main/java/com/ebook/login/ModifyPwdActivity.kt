package com.ebook.login

import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import com.ebook.common.event.KeyCode
import com.ebook.common.ui.preview.AppPreview
import com.ebook.login.mvvm.viewmodel.ModifyPwdEffect
import com.ebook.login.mvvm.viewmodel.ModifyPwdIntent
import com.ebook.login.mvvm.viewmodel.ModifyPwdState
import com.ebook.login.mvvm.viewmodel.ModifyPwdViewModel
import com.therouter.TheRouter
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
@Route(path = KeyCode.Login.MODIFY_PWD_PATH)
class ModifyPwdActivity :
    BaseMviComposeActivity<ModifyPwdState, ModifyPwdIntent, ModifyPwdEffect, ModifyPwdViewModel>() {
    override val viewModel: ModifyPwdViewModel by viewModels()

    /**
     * RESET 模式下用「重置密码」覆写 Toolbar 标题：
     * 基类默认回退 manifest label（修改密码），而该 label 无法感知路由携带的模式。
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getStringExtra(EXTRA_MODE) == MODE_RESET) {
            toolbarTitle.value = getString(R.string.title_reset_pwd)
        }
    }

    @Composable
    override fun PageContent(state: ModifyPwdState) {
        // RESET 模式所需的 email/验证码由上一步经路由参数携带
        val isResetMode = intent.getStringExtra(EXTRA_MODE) == MODE_RESET
        val email = intent.getStringExtra(EXTRA_EMAIL).orEmpty()
        val code = intent.getStringExtra(EXTRA_CODE).orEmpty()
        ModifyPwdScreen(
            isResetMode = isResetMode,
            onModifyLogged = { oldPwd, newPwd1, newPwd2 ->
                viewModel.dispatch(ModifyPwdIntent.Modify(oldPwd, newPwd1, newPwd2))
            },
            onReset = { newPwd1, newPwd2 ->
                viewModel.dispatch(ModifyPwdIntent.Reset(email, code, newPwd1, newPwd2))
            }
        )
    }

    override suspend fun handleEffect(effect: ModifyPwdEffect) {
        when (effect) {
            is ModifyPwdEffect.ShowToast -> showToast(effect.text)
            is ModifyPwdEffect.NavigateToLogin -> {
                val builder = TheRouter.build(KeyCode.Login.LOGIN_PATH)
                effect.email?.let { builder.withString("email", it) }
                builder.navigation(this)
            }
            is ModifyPwdEffect.NavigateToReset -> Unit
            ModifyPwdEffect.Finish -> finish()
        }
    }

    companion object {
        /** intent/路由参数键：页面模式（[MODE_RESET] / [MODE_LOGGED_IN]） */
        const val EXTRA_MODE = "mode"

        /** intent/路由参数键：重置模式下的账号邮箱 */
        const val EXTRA_EMAIL = "email"

        /** intent/路由参数键：重置模式下的邮箱验证码 */
        const val EXTRA_CODE = "code"

        /** 忘记密码重置模式（验证码 + 新密码） */
        const val MODE_RESET = "reset"

        /** 已登录改密模式（旧密码 + 新密码） */
        const val MODE_LOGGED_IN = "logged_in"
    }
}

@Composable
fun ModifyPwdScreen(
    isResetMode: Boolean,
    onModifyLogged: (String, String, String) -> Unit,
    onReset: (String, String) -> Unit
) {
    var oldPassword by remember { mutableStateOf("") }
    var password1 by remember { mutableStateOf("") }
    var password2 by remember { mutableStateOf("") }

    AuthForm(
        subtitle = if (isResetMode) R.string.reset_pwd_subtitle else R.string.modify_pwd_subtitle,
        submitLabel = R.string.confirm_modify,
        onSubmit = {
            if (isResetMode) onReset(password1, password2)
            else onModifyLogged(oldPassword, password1, password2)
        },
    ) {
        if (!isResetMode) {
            AuthPasswordField(R.string.print_old_pwd, oldPassword) { oldPassword = it }
        }
        AuthPasswordField(R.string.print_new_pwd, password1) { password1 = it }
        AuthPasswordField(R.string.print_new_pwd_again, password2) { password2 = it }
    }
}

@PreviewLightDark
@Composable
private fun ModifyPwdScreenPreview(
    @PreviewParameter(ModifyPwdModeProvider::class) isResetMode: Boolean,
) {
    AppPreview {
        ModifyPwdScreen(
            isResetMode = isResetMode,
            onModifyLogged = { _, _, _ -> },
            onReset = { _, _ -> },
        )
    }
}

/** 两档模式：false = 已登录改密（三栏），true = 忘记密码重置（两栏） */
private class ModifyPwdModeProvider : PreviewParameterProvider<Boolean> {
    private val modeCases = listOf(false, true)

    override val values: Sequence<Boolean>
        get() = modeCases.asSequence()

    override fun getDisplayName(index: Int): String =
        if (modeCases[index]) "重置模式" else "已登录改密"
}
