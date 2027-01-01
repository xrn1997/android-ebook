package debug

import com.ebook.common.event.KeyCode
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class TestApplication : BaseTestApplication() {
    override val pathReplacements: Map<String, String> = mapOf(
        KeyCode.Login.LOGIN_PATH to KeyCode.Me.TEST_LOGIN_PATH,
        KeyCode.Login.MODIFY_PATH to KeyCode.Me.TEST_LOGIN_PATH,
    )

    override fun routerInterceptors() = listOf(
        loginInterceptor(KeyCode.Me.TEST_LOGIN_PATH),
    )
}
