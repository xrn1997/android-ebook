package debug

import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class TestApplication : BaseTestApplication() {
    override fun routerInterceptors() = listOf(loginInterceptor())
}
