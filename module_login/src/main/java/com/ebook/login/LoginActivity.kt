package com.ebook.login

import android.content.Intent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import com.ebook.common.event.KeyCode
import com.ebook.common.interceptor.interceptedRoute
import com.ebook.common.ui.preview.AppPreview
import com.ebook.login.mvvm.viewmodel.LoginEffect
import com.ebook.login.mvvm.viewmodel.LoginIntent
import com.ebook.login.mvvm.viewmodel.LoginState
import com.ebook.login.mvvm.viewmodel.LoginViewModel
import com.therouter.TheRouter
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
@Route(path = KeyCode.Login.LOGIN_PATH)
class LoginActivity : BaseMviComposeActivity<LoginState, LoginIntent, LoginEffect, LoginViewModel>() {
    override val viewModel: LoginViewModel by viewModels()

    // singleTask 会复用登录页。即使回填同一邮箱，新请求也必须清空上一份密码。
    private var newRequest by mutableStateOf<Intent?>(null)

    override fun enableToolbar() = false
    override fun enableFitsSystemWindows() = false

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        newRequest = intent
    }

    @Composable
    override fun PageContent(state: LoginState) {
        val request = newRequest ?: intent
        var email by remember(request) { mutableStateOf(request.getStringExtra("email").orEmpty()) }
        var password by remember(request) { mutableStateOf("") }
        LoginScreen(
            email = email,
            password = password,
            onEmailChange = { email = it },
            onPasswordChange = { password = it },
            onLogin = { viewModel.dispatch(LoginIntent.Login(email, password)) },
            onRegisterClick = { toRegisterActivity() },
            onForgetPwdClick = { toForgetPwdActivity() },
        )
    }

    override suspend fun handleEffect(effect: LoginEffect) {
        when (effect) {
            is LoginEffect.ShowToast -> showToast(effect.text)
            LoginEffect.SignedIn -> {
                showToast(getString(R.string.login_success))
                val target = intent.interceptedRoute() ?: TheRouter.build(KeyCode.Main.MAIN_PATH)
                    .withFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                target.navigation(this)
                finish()
            }
        }
    }

    private fun toRegisterActivity() {
        startActivity(Intent(this, RegisterActivity::class.java))
    }

    private fun toForgetPwdActivity() {
        startActivity(Intent(this, VerifyUserActivity::class.java))
    }
}

@Composable
fun LoginScreen(
    email: String,
    password: String,
    onEmailChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onLogin: () -> Unit,
    onRegisterClick: () -> Unit,
    onForgetPwdClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                // enableFitsSystemWindows()=false：内容延伸到状态栏下，这里手动避让
                .statusBarsPadding()
                .padding(horizontal = 24.dp)
        ) {
            // 品牌标题区：取代顶栏，主色品牌字 + 弱化的副标题
            Spacer(modifier = Modifier.height(48.dp))
            Text(
                text = stringResource(R.string.ebook),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.displayMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.login_subtitle),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium
            )

            Spacer(modifier = Modifier.height(48.dp))

            // 邮箱输入框（格式校验交给服务端业务码，客户端不做假语义校验）
            OutlinedTextField(
                value = email,
                onValueChange = onEmailChange,
                label = { Text(stringResource(R.string.print_email)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(16.dp))

            // 密码输入框：64 位上限与服务端约束一致（超限不回调，输入停在 64 位）
            OutlinedTextField(
                value = password,
                onValueChange = {
                    if (it.length <= 64) {
                        onPasswordChange(it)
                    }
                },
                label = { Text(stringResource(R.string.print_pwd)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(32.dp))

            // 登录主操作按钮
            // 高度与注册/验证/改密同一个常量、字级不覆写（用 M3 默认 labelLarge）：
            // 原先这里写死 56.dp 且覆盖成 titleMedium，登录↔注册来回切时按钮会跳高 4dp、字号也差两级
            Button(
                onClick = onLogin,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(AuthButtonHeight)
            ) {
                Text(
                    text = stringResource(R.string.login),
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // 注册和忘记密码：两端对齐的次级入口
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TextButton(onClick = onRegisterClick) {
                    Text(text = stringResource(R.string.register_entry))
                }

                TextButton(onClick = onForgetPwdClick) {
                    Text(text = stringResource(R.string.fgt_pwd))
                }
            }
        }
    }
}

/**
 * 预览：登录页**空表单**（深浅两档）。
 *
 * 空表单是每次冷启动都要经过的一态，也是最容易画错的一态：label 未上浮时落在输入框的
 * 基线上，品牌标题区又把首屏撑得很满——只预览填过的样子看不出这一点。
 * 深浅两档由官方 `@PreviewLightDark` 翻 `uiMode` 给出，与运行时 `ThemeMode.SYSTEM` 同一个判定。
 */
@PreviewLightDark
@Composable
private fun LoginScreenEmptyPreview() {
    AppPreview {
        LoginScreen(
            email = "",
            password = "",
            onEmailChange = {},
            onPasswordChange = {},
            onLogin = {},
            onRegisterClick = {},
            onForgetPwdClick = {},
        )
    }
}

/**
 * 预览：登录页三种「输入已有内容」的形态——手填、注册成功后预填邮箱、超长邮箱地址。
 *
 * 这三档都是跳回本页时真实会出现的状态（`RegisterViewModel.register` 与
 * `ModifyPwdViewModel.reset` 成功后都带 email 跳登录），而「预填了邮箱、密码仍是空」
 * 与「两个框都有值」的 label 上浮态不同，只拍一种就看不出另一种的留位。第三档看的是
 * `singleLine` 输入框在地址远超宽度时的表现（不折行，靠横向滚动），这类边界只能对着图判断。
 * 密码经 `PasswordVisualTransformation` 渲染成点位，图上读不到长度与内容。
 */
@Preview(showBackground = true)
@Composable
private fun LoginScreenPrefilledPreview(
    @PreviewParameter(LoginPrefillProvider::class) prefill: LoginPrefillCase,
) {
    AppPreview {
        LoginScreen(
            email = prefill.email,
            password = prefill.password,
            onEmailChange = {},
            onPasswordChange = {},
            onLogin = {},
            onRegisterClick = {},
            onForgetPwdClick = {},
        )
    }
}

/**
 * 登录页预填样例：本页的状态全是裸字符串（邮箱 / 密码），而 `PreviewSamples` 只收 ebook 域实体
 * （书架条目、书源定义），没有账号类出口，所以样例在这一页就地给——先例是 module_find 书城页里
 * 同样就地构造的 `sampleBookTypes` 那份。
 */
private data class LoginPrefillCase(
    val email: String,
    val password: String,
    val label: String,
)

/** 三档：手填中 / 注册成功后只预填邮箱 / 超长地址（看单行输入框的横向行为） */
private class LoginPrefillProvider : PreviewParameterProvider<LoginPrefillCase> {
    private val cases = listOf(
        LoginPrefillCase("reader@example.com", "mima123456", "手填邮箱与密码"),
        LoginPrefillCase("new-user@example.com", "", "注册成功预填邮箱"),
        LoginPrefillCase("a-very-long-local-part-for-layout-check@some-really-long-domain-name.example.com", "", "超长邮箱"),
    )

    override val values: Sequence<LoginPrefillCase>
        get() = cases.asSequence()

    override fun getDisplayName(index: Int): String = cases[index].label
}
