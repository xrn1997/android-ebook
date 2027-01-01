package com.ebook.login

import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.tooling.preview.PreviewParameter
import com.ebook.common.event.KeyCode
import com.ebook.common.ui.preview.AppPreview
import com.ebook.login.mvvm.viewmodel.RegisterEffect
import com.ebook.login.mvvm.viewmodel.RegisterIntent
import com.ebook.login.mvvm.viewmodel.RegisterState
import com.ebook.login.mvvm.viewmodel.RegisterViewModel
import com.therouter.TheRouter
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
@Route(path = KeyCode.Login.REGISTER_PATH)
class RegisterActivity :
    BaseMviComposeActivity<RegisterState, RegisterIntent, RegisterEffect, RegisterViewModel>() {
    override val viewModel: RegisterViewModel by viewModels()

    @Composable
    override fun PageContent(state: RegisterState) {
        RegisterScreen(
            countdownSeconds = state.codeCountdown,
            onSendCode = { email ->
                viewModel.dispatch(RegisterIntent.SendCode(email))
            },
            onRegister = { email, code, password1, password2 ->
                viewModel.dispatch(RegisterIntent.Register(email, code, password1, password2))
            }
        )
    }

    override suspend fun handleEffect(effect: RegisterEffect) {
        when (effect) {
            is RegisterEffect.ShowToast -> showToast(effect.text)
            is RegisterEffect.NavigateToLogin -> {
                TheRouter.build(KeyCode.Login.LOGIN_PATH)
                    .withString("email", effect.email)
                    .navigation(this)
            }
            RegisterEffect.Finish -> finish()
        }
    }
}

@Composable
fun RegisterScreen(
    countdownSeconds: Int,
    onSendCode: (String) -> Unit,
    onRegister: (String, String, String, String) -> Unit
) {
    var password1 by remember { mutableStateOf("") }
    var password2 by remember { mutableStateOf("") }

    EmailVerificationForm(
        subtitle = R.string.register_subtitle,
        submitLabel = R.string.register,
        countdownSeconds = countdownSeconds,
        onSendCode = onSendCode,
        onSubmit = { email, code -> onRegister(email, code, password1, password2) },
    ) {
        AuthPasswordField(R.string.print_pwd, password1) { password1 = it }
        AuthPasswordField(R.string.print_pwd_again, password2) { password2 = it }
    }
}

@PreviewLightDark
@Composable
private fun RegisterScreenPreview(
    @PreviewParameter(CodeCountdownProvider::class) countdownSeconds: Int,
) {
    AppPreview {
        RegisterScreen(
            countdownSeconds = countdownSeconds,
            onSendCode = {},
            onRegister = { _, _, _, _ -> },
        )
    }
}
