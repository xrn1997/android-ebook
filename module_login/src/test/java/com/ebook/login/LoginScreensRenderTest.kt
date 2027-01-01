package com.ebook.login

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.ebook.common.ui.preview.AppPreview
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class LoginScreensRenderTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun node(id: Int, vararg args: Any) =
        composeRule.onNodeWithText(composeRule.activity.getString(id, *args))

    @Test
    fun `登录预填邮箱 注册与找回密码各走自己的入口`() {
        val opened = mutableListOf<String>()
        composeRule.setContent {
            AppPreview {
                LoginScreen(
                    email = "reader@example.com", password = "",
                    onEmailChange = {}, onPasswordChange = {}, onLogin = {},
                    onRegisterClick = { opened += "register" },
                    onForgetPwdClick = { opened += "forgot" },
                )
            }
        }
        composeRule.onNodeWithText("reader@example.com").assertIsDisplayed()
        node(R.string.register_entry).performClick()
        node(R.string.fgt_pwd).performClick()
        composeRule.runOnIdle { assertEquals(listOf("register", "forgot"), opened) }
    }

    @Test
    fun `注册发码使用当前邮箱 倒计时禁用重发且保留输入`() {
        val remaining = mutableIntStateOf(0)
        val sent = mutableListOf<String>()
        var submitted: List<String>? = null
        composeRule.setContent {
            AppPreview {
                RegisterScreen(
                    countdownSeconds = remaining.intValue,
                    onSendCode = {
                        sent += it
                        remaining.intValue = 37
                    },
                    onRegister = { email, code, first, second -> submitted = listOf(email, code, first, second) },
                )
            }
        }
        node(R.string.print_email).performTextInput("reader@example.com")
        node(R.string.get_verify_code).performClick()
        node(R.string.code_countdown, 37).assertIsNotEnabled()
        node(R.string.print_verify_code).performTextInput("123456")
        node(R.string.print_pwd).performTextInput("first")
        node(R.string.print_pwd_again).performTextInput("second")
        node(R.string.register).performClick()
        composeRule.runOnIdle {
            assertEquals(listOf("reader@example.com"), sent)
            assertEquals(listOf("reader@example.com", "123456", "first", "second"), submitted)
        }
    }

    @Test
    fun `验证身份把邮箱和验证码交给重置流程`() {
        var next: Pair<String, String>? = null
        composeRule.setContent {
            AppPreview {
                VerifyUserScreen(countdownSeconds = 0, onSendCode = {}) { email, code -> next = email to code }
            }
        }
        node(R.string.print_email).performTextInput("reset@example.com")
        node(R.string.print_verify_code).performTextInput("012345")
        node(R.string.next).performClick()
        composeRule.runOnIdle { assertEquals("reset@example.com" to "012345", next) }
    }

    @Test
    fun `登录后改密提交旧密码与两次输入的新密码`() {
        var sent: List<String>? = null
        composeRule.setContent {
            AppPreview {
                ModifyPwdScreen(
                    isResetMode = false,
                    onModifyLogged = { old, first, second -> sent = listOf(old, first, second) },
                    onReset = { _, _ -> error("误入重置流程") },
                )
            }
        }
        node(R.string.print_old_pwd).performTextInput("old")
        enterNewPassword()
        composeRule.runOnIdle { assertEquals(listOf("old", "first", "second"), sent) }
    }

    @Test
    fun `忘记密码可以直接重置 不需要旧密码`() {
        var sent: Pair<String, String>? = null
        composeRule.setContent {
            AppPreview {
                ModifyPwdScreen(
                    isResetMode = true,
                    onModifyLogged = { _, _, _ -> error("误入登录改密流程") },
                    onReset = { first, second -> sent = first to second },
                )
            }
        }
        node(R.string.print_old_pwd).assertDoesNotExist()
        enterNewPassword()
        composeRule.runOnIdle { assertEquals("first" to "second", sent) }
    }

    private fun enterNewPassword() {
        node(R.string.print_new_pwd).performTextInput("first")
        node(R.string.print_new_pwd_again).performTextInput("second")
        node(R.string.confirm_modify).performClick()
    }
}
