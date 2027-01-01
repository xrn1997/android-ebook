package com.ebook.me.preview

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.ebook.common.ui.preview.AppPreview
import com.ebook.me.R
import com.ebook.api.config.ServerAddress
import com.ebook.me.mvvm.viewmodel.AddressError
import com.ebook.me.mvvm.viewmodel.ServerAddressUi
import com.ebook.me.mvvm.viewmodel.SettingIntent
import com.ebook.me.view.ServerAddressScreen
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
class ServerAddressScreenRenderTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun show(state: ServerAddressUi, onIntent: (SettingIntent) -> Unit = {}) {
        composeRule.setContent {
            AppPreview { ServerAddressScreen(state, onIntent, onRestartApp = {}) }
        }
    }

    private fun text(resId: Int) = composeRule.onNodeWithText(composeRule.activity.getString(resId))

    @Test
    fun `初次进入没有预填地址也不能清除配置`() {
        show(ServerAddressUi())
        composeRule.onNode(hasSetTextAction()).assert(hasText(""))
        text(R.string.setting_server_address_reset).assertDoesNotExist()
    }

    @Test
    fun `远端明文连接需要单独确认`() {
        val address = ServerAddress.parse("http://192.168.0.156:9090")!!
        val sent = mutableListOf<SettingIntent>()
        show(ServerAddressUi(display = address.display, confirmHttp = address)) { sent += it }
        assertEquals(emptyList<SettingIntent>(), sent)
        text(R.string.setting_server_address_accept_http).performClick()
        assertEquals(listOf(SettingIntent.ConfirmHttp), sent)
    }

    @Test
    fun `清除地址需要二次确认`() {
        val sent = mutableListOf<SettingIntent>()
        show(ServerAddressUi(display = "https://host.example:443", isConfigured = true)) { sent += it }
        text(R.string.setting_server_address_reset).performClick()
        assertEquals(emptyList<SettingIntent>(), sent)
        text(R.string.setting_server_address_reset_confirm_action).performClick()
        assertEquals(listOf(SettingIntent.ResetServerAddress), sent)
    }

    @Test
    fun `地址写入期间禁用保存`() {
        show(ServerAddressUi(saving = true))
        text(R.string.setting_server_address_save).assertIsNotEnabled()
    }

    @Test
    fun `保存失败允许重试不催重启`() {
        show(ServerAddressUi(error = AddressError.WriteFailed))
        text(R.string.setting_server_address_save_failed).assertIsDisplayed()
        text(R.string.setting_server_address_saved_title).assertDoesNotExist()
    }

    @Test
    fun `重建后仍提示立即重启`() {
        show(ServerAddressUi(pendingRestart = true))
        text(R.string.setting_server_address_restart_now).assertIsDisplayed()
    }
}
