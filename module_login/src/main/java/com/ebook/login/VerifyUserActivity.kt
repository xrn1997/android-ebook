package com.ebook.login

import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.tooling.preview.PreviewParameter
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
@Route(path = KeyCode.Login.MODIFY_PATH)
class VerifyUserActivity :
    BaseMviComposeActivity<ModifyPwdState, ModifyPwdIntent, ModifyPwdEffect, ModifyPwdViewModel>() {
    override val viewModel: ModifyPwdViewModel by viewModels()

    @Composable
    override fun PageContent(state: ModifyPwdState) {
        VerifyUserScreen(
            countdownSeconds = state.codeCountdown,
            onSendCode = { email ->
                viewModel.dispatch(ModifyPwdIntent.SendForgotCode(email))
            },
            onNext = { email, code ->
                viewModel.dispatch(ModifyPwdIntent.ToResetPage(email, code))
            }
        )
    }

    override suspend fun handleEffect(effect: ModifyPwdEffect) {
        when (effect) {
            is ModifyPwdEffect.ShowToast -> showToast(effect.text)
            is ModifyPwdEffect.NavigateToReset -> {
                TheRouter.build(KeyCode.Login.MODIFY_PWD_PATH)
                    .withString(ModifyPwdActivity.EXTRA_MODE, ModifyPwdActivity.MODE_RESET)
                    .withString(ModifyPwdActivity.EXTRA_EMAIL, effect.email)
                    .withString(ModifyPwdActivity.EXTRA_CODE, effect.code)
                    .navigation(this)
            }
            is ModifyPwdEffect.NavigateToLogin -> Unit
            ModifyPwdEffect.Finish -> finish()
        }
    }
}

@Composable
fun VerifyUserScreen(
    countdownSeconds: Int,
    onSendCode: (String) -> Unit,
    onNext: (String, String) -> Unit
) {
    EmailVerificationForm(
        subtitle = R.string.verify_user_subtitle,
        submitLabel = R.string.next,
        countdownSeconds = countdownSeconds,
        onSendCode = onSendCode,
        onSubmit = onNext,
    )
}

@PreviewLightDark
@Composable
private fun VerifyUserScreenPreview(
    @PreviewParameter(CodeCountdownProvider::class) countdownSeconds: Int,
) {
    AppPreview {
        VerifyUserScreen(
            countdownSeconds = countdownSeconds,
            onSendCode = {},
            onNext = { _, _ -> },
        )
    }
}
