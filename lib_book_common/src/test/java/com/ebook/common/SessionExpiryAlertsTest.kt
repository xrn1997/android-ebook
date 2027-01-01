package com.ebook.common

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import com.ebook.common.domain.AndroidUserSessionManager
import com.ebook.common.domain.UserSession
import com.xrn1997.common.di.TokenHolder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SessionExpiryAlertsTest {
    @Test
    fun `全屏业务页立即处理过期 后台过期等恢复且新登录撤销旧提示`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sessions = AndroidUserSessionManager(app, TokenHolder())
        val user = UserSession(1, "甲", "", "", "token", "refresh")
        val main = shadowOf(Looper.getMainLooper())
        val home = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val page = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val shown = mutableListOf<String>()
        home.get().observeSessionExpiry({ sessions }) { shown += "home" }
        page.get().observeSessionExpiry({ sessions }) { shown += "page" }
        home.pause().stop()
        main.idle()

        sessions.saveSession(user)
        sessions.expireIfCurrent(sessions.version)
        main.idle()
        assertEquals(listOf("page"), shown)
        page.pause().stop().destroy()

        sessions.saveSession(user)
        sessions.expireIfCurrent(sessions.version)
        main.idle()
        assertEquals(listOf("page"), shown)
        home.restart().start().resume()
        main.idle()
        assertEquals(listOf("page", "home"), shown)

        home.pause().stop()
        sessions.saveSession(user)
        sessions.expireIfCurrent(sessions.version)
        sessions.saveSession(user)
        home.restart().start().resume()
        main.idle()
        assertEquals(listOf("page", "home"), shown)
        home.pause().stop().destroy()
        sessions.clearSession()
        Unit
    }
}
