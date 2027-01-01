package com.ebook.common.domain

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.auth.RefreshUnavailableException
import com.ebook.api.entity.RefreshTokenRequest
import com.ebook.api.service.user.SessionRefresh
import com.ebook.api.service.user.TokenRefresh
import com.ebook.api.utils.CoroutineAdapter
import com.xrn1997.common.constant.ErrorCode
import com.xrn1997.common.di.TokenHolder
import com.xrn1997.common.dto.RespDTO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SessionTokenRefresherTest {
    private val holder = TokenHolder()
    private lateinit var app: Application
    private lateinit var sessions: AndroidUserSessionManager
    private val user = UserSession(1, "甲", "昵称", "", "t0", "r0")
    private val expired = RespDTO<Unit>(ErrorCode.USER_ERROR_A0230.code, "expired")
    private val ok = RespDTO(ErrorCode.SUCCESS.code, "", Unit)
    private val rotated = TokenRefresh.Rotated("t1", "r1")
    private val rejected = TokenRefresh.Rejected(expired.code, expired.error)

    @Before
    fun signIn() = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        sessions = AndroidUserSessionManager(app, holder)
        check(sessions.saveSession(user))
    }

    private fun adapter(refresh: suspend () -> TokenRefresh): CoroutineAdapter {
        val endpoint = object : SessionRefresh {
            override suspend fun refresh(refreshToken: RefreshTokenRequest) = refresh()
        }
        return CoroutineAdapter(SessionTokenRefresher(sessions) { endpoint })
    }

    private suspend fun staggeredRequests(
        api: CoroutineAdapter,
        expectedCalls: Int,
        afterFirst: suspend () -> Unit = {},
    ) = coroutineScope {
        var calls = 0
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val late = async {
            api.safeApiCall {
                calls++
                if (holder.token == "t0") {
                    started.complete(Unit)
                    release.await()
                    expired
                } else ok
            }
        }
        started.await()
        val early = api.safeApiCall {
            calls++
            if (holder.token == "t0") expired else ok
        }
        afterFirst()
        release.complete(Unit)
        val results = listOf(early, late.await())
        assertEquals(expectedCalls, calls)
        results
    }

    @Test
    fun `同一凭据下错峰过期的两个请求共享一次刷新并各自重放`() = runBlocking {
        var refreshes = 0
        val signedIn = sessions.currentUser.value
        val api = adapter { refreshes++; rotated }
        staggeredRequests(api, expectedCalls = 4).forEach { it.getOrThrow() }
        assertEquals(1, refreshes)
        assertEquals("t1", holder.token)
        assertSame(signedIn, sessions.currentUser.value)
        assertEquals("r1", restoredRefresh())
    }

    @Test
    fun `换号或同账号重登后旧刷新不能写凭据、重放或触发退出`() = runBlocking {
        for (next in listOf(user.copy(userId = 2, username = "乙", token = "tb"), user)) {
            for (reply in listOf(rotated, rejected, TokenRefresh.NotEstablished)) {
                sessions.saveSession(user)
                val api = adapter {
                    sessions.endSession()
                    sessions.saveSession(next.copy(refreshToken = "next"))
                    reply
                }
                var attempts = 0
                val result = api.safeApiCall { attempts++; expired }
                assertTrue(result.isFailure)
                assertEquals(1, attempts)
                assertEquals(next.userId, sessions.currentUser.value?.userId)
                assertEquals(next.token, holder.token)
                assertEquals("next", restoredRefresh())
                assertNull(sessions.pending.value)
            }
        }
    }

    @Test
    fun `续期暂时不可用时原请求报错 保留登录供下次请求重试`() = runBlocking {
        val signedIn = sessions.currentUser.value
        var attempts = 0
        val api = adapter { if (++attempts == 1) TokenRefresh.NotEstablished else rotated }
        val original = staggeredRequests(api, expectedCalls = 2) {
            assertEquals(1, attempts)
            assertSame(signedIn, sessions.currentUser.value)
            assertNull(sessions.pending.value)
            assertEquals("r0", restoredRefresh())
            api.safeApiCall { if (holder.token == "t1") ok else expired }.getOrThrow()
        }
        for (result in original) {
            val failure = requireNotNull(result.exceptionOrNull())
            assertTrue(failure is RefreshUnavailableException)
        }
        assertEquals(2, attempts)
        assertEquals("r1", restoredRefresh())
    }

    @Test
    fun `没有宿主时拒绝刷新也会结束会话`() = runBlocking {
        val failure = adapter { rejected }.safeApiCall { expired }.exceptionOrNull()
        assertTrue(failure is CoroutineAdapter.SessionExpiredException)
        assertNull(sessions.currentUser.value)
        assertNull(holder.token)
        assertNull(restoredRefresh())
        val pending = checkNotNull(sessions.pending.value)
        assertTrue(sessions.consume(pending))
        assertFalse(sessions.consume(pending))
        assertNull(sessions.pending.value)
    }

    @Test
    fun `新登录使未消费的过期提示失效`() = runBlocking {
        adapter { rejected }.safeApiCall { expired }
        val old = checkNotNull(sessions.pending.value)
        sessions.saveSession(user.copy(refreshToken = "r2"))
        assertFalse(sessions.consume(old))
        assertNull(sessions.pending.value)
        assertEquals(user.userId, sessions.currentUser.value?.userId)
    }

    @Test
    fun `请求返回前换址退出不会再用旧会话刷新`() = runBlocking {
        var refreshes = 0
        val result = adapter { refreshes++; rotated }.safeApiCall {
            sessions.clearSession()
            expired
        }
        assertTrue(result.isFailure)
        assertEquals(0, refreshes)
        assertNull(sessions.pending.value)
        assertNull(restoredRefresh())
    }

    @Test
    fun `冷启动无 access 时仍可刷新且服务端未轮换 refresh 时沿用原值`() = runBlocking {
        sessions = AndroidUserSessionManager(app, holder)
        assertNull(holder.token)
        val api = adapter { TokenRefresh.Rotated("t1", null) }
        api.safeApiCall { if (holder.token == "t1") ok else expired }.getOrThrow()
        assertEquals("r0", restoredRefresh())
    }

    @Test
    fun `重放再次过期就返回业务失败`() = runBlocking {
        var attempts = 0
        val result = adapter { rotated }.safeApiCall { attempts++; expired }
        assertEquals(2, attempts)
        assertEquals(expired.code, (result.exceptionOrNull() as CoroutineAdapter.ApiException).code)
    }

    @Test
    fun `发起页关闭后继续完成已送达的续期，只重放仍在等待的请求`() = runBlocking {
        val received = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<TokenRefresh>()
        val api = adapter { if (received.complete(Unit)) reply.await() else rejected }
        var calls = 0
        val leaving = async { api.safeApiCall { calls++; expired } }
        received.await()
        val waiting = CompletableDeferred<Unit>()
        val other = async {
            api.safeApiCall {
                waiting.complete(Unit)
                if (holder.token == "t1") ok else expired
            }
        }
        waiting.await()
        leaving.cancel()
        reply.complete(rotated)
        leaving.join()

        other.await().getOrThrow()
        assertTrue(leaving.isCancelled)
        assertEquals(1, calls)
        assertEquals("r1", restoredRefresh())
    }

    @Test
    fun `取消刷新不吞取消信号也不使用户退出`() = runBlocking {
        val cancelled = CancellationException("refresh cancelled")
        try {
            adapter { throw cancelled }.safeApiCall { expired }
            error("刷新取消应传播给调用方")
        } catch (caught: CancellationException) {
            assertEquals(cancelled.message, caught.message)
        }
        assertEquals(user.userId, sessions.currentUser.value?.userId)
        assertEquals("r0", restoredRefresh())
    }

    private fun restoredRefresh() =
        AndroidUserSessionManager(app, TokenHolder()).run { refreshTokenFor(version) }
}
