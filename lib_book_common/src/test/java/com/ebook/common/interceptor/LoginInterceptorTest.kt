package com.ebook.common.interceptor

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ebook.common.event.KeyCode
import com.ebook.common.event.RouteArgs
import com.therouter.TheRouter
import com.therouter.router.RouteItem
import com.therouter.router.addRouteItem
import com.therouter.router.addRouterReplaceInterceptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoginInterceptorTest {
    @Test
    fun `拦截登录后完整恢复章评键和标题，主动登录不沿用上次目标`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        addRouteItem(RouteItem(KeyCode.Login.LOGIN_PATH, "example.Login", "", ""))
        addRouteItem(RouteItem(KeyCode.Book.COMMENT_PATH, "example.Comments", "", "").apply {
            addParams("needLogin", "true")
        })
        var signedIn = false
        addRouterReplaceInterceptor(LoginInterceptor(KeyCode.Login.LOGIN_PATH) { signedIn })

        val login = RouteArgs.chapterComments("ck1:new#2", "登岸 & 潮汐 # 3", "春天 & 夏天", sequenceOf("ck1:old#2"))
            .createIntent(context)
        assertEquals("example.Login", login.component?.className)
        signedIn = true
        val comments = requireNotNull(login.interceptedRoute()).createIntent(context)
        assertEquals("example.Comments", comments.component?.className)
        assertEquals("ck1:new#2", comments.getStringExtra(RouteArgs.PRIMARY_COMMENT_KEY))
        assertEquals("ck1:new#2,ck1:old#2", comments.getStringExtra(RouteArgs.COMMENT_KEY))
        assertEquals("登岸 & 潮汐 # 3", comments.getStringExtra(RouteArgs.CHAPTER_NAME))
        assertEquals("春天 & 夏天", comments.getStringExtra(RouteArgs.BOOK_NAME))

        val direct = TheRouter.build(KeyCode.Login.LOGIN_PATH).withString("email", "a@example.invalid")
        assertNull(direct.createIntent(context).interceptedRoute())
    }
}
