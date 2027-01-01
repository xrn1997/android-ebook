package com.ebook.common.domain

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.auth.RefreshUnavailableException
import com.ebook.api.entity.RefreshTokenRequest
import com.ebook.api.service.user.SessionRefresh
import com.ebook.api.service.user.TokenRefresh
import com.ebook.api.testfixture.FakeSharedPreferences
import com.xrn1997.common.di.TokenHolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidUserSessionManagerTest {

    private lateinit var application: Application

    private lateinit var sessionSp: SharedPreferences
    private lateinit var legacy: SharedPreferences

    private lateinit var tokenHolder: TokenHolder
    private lateinit var manager: AndroidUserSessionManager

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        legacy = application.getSharedPreferences(SP_UTILS_NAME, Context.MODE_PRIVATE)

        sessionSp = application.getSharedPreferences(PREFS_USER_SESSION, Context.MODE_PRIVATE)
        sessionSp.edit().clear().commit()
        legacy.edit().clear().commit()
    }

    private fun createSubjects() {
        tokenHolder = TokenHolder()
        manager = AndroidUserSessionManager(application, tokenHolder)
    }

    private fun session(token: String = ACCESS_TOKEN) = UserSession(
        userId = USER_ID,
        username = USERNAME,
        nickname = NICKNAME,
        avatar = AVATAR,
        token = token,
        refreshToken = REFRESH_TOKEN,
    )

    @Test
    fun `升级保留本人最后编辑的资料 随后重登只采用新会话且不再复制账号数据`() = runBlocking {
        sessionSp.edit()
            .putBoolean(KEY_IS_LOGGED_IN, true).putString("user_id", USER_ID.toString())
            .putString("nickname", "登录时").putString("avatar", "原图").commit()
        legacy.edit().putLong("sp_user_id", USER_ID).putString("sp_nickname", "后来编辑")
            .putString("sp_image", "新图").commit()
        createSubjects()
        assertEquals(UserProfile("后来编辑", "新图"), manager.currentUser.value?.profile?.value)
        assertTrue(manager.saveSession(session()))
        assertEquals(ACCESS_TOKEN, tokenHolder.token)
        createSubjects()
        assertEquals(USERNAME, manager.currentUser.value?.username)
        assertEquals(UserProfile(NICKNAME, AVATAR), manager.currentUser.value?.profile?.value)
        assertTrue(legacy.all.isEmpty())
        assertNull(tokenHolder.token)
    }

    @Test
    fun `资料写入只属于本次登录 重启可读 旧登录和旧资料应答均不能回写`() = runBlocking {
        createSubjects()
        val login = manager.version
        manager.saveSession(session(), login)
        val first = checkNotNull(manager.currentUser.value)
        assertTrue(manager.updateProfile(first, nickname = "新昵称"))
        val restored = AndroidUserSessionManager(application, TokenHolder()).currentUser.value
        assertEquals(UserProfile("新昵称", AVATAR), restored?.profile?.value)

        manager.saveSession(session().copy(nickname = "重登"))
        assertFalse(manager.updateProfile(first, avatar = "旧应答"))
        assertFalse(manager.saveSession(session(), login))
        assertEquals(UserProfile("重登", AVATAR), manager.currentUser.value?.profile?.value)
        assertTrue(manager.clearSession())
        assertNull(manager.currentUser.value)
    }

    @Test
    fun `退出后重启仍为未登录且清掉旧版账号残留`() = runBlocking {
        createSubjects()
        manager.saveSession(session())

        legacy.edit().putBoolean("sp_is_login", true).putString("sp_username", USERNAME).commit()
        assertTrue(manager.clearSession())

        assertNull(manager.currentUser.value)
        assertNull(tokenHolder.token)
        assertFalse(sessionSp.contains(KEY_REFRESH_TOKEN))
        assertTrue(legacy.all.isEmpty())
        assertNull(AndroidUserSessionManager(application, TokenHolder()).currentUser.value)
    }

    @Test
    fun `明文密码既不落盘也已在启动清理中被抹除`() = runBlocking {
        sessionSp.edit().putString(KEY_LEGACY_PASSWORD, PLAINTEXT_PASSWORD).commit()
        legacy.edit().putString(KEY_SP_LEGACY_PASSWORD, PLAINTEXT_PASSWORD).commit()

        createSubjects()

        assertFalse(sessionSp.contains(KEY_LEGACY_PASSWORD))
        assertFalse(legacy.contains(KEY_SP_LEGACY_PASSWORD))

        manager.saveSession(session())

        assertTrue(sessionSp.all.values.none { it == ACCESS_TOKEN })
        assertTrue(legacy.all.values.none { it == ACCESS_TOKEN || it == REFRESH_TOKEN })
        assertTrue(sessionSp.all.values.none { it == PLAINTEXT_PASSWORD })
        assertTrue(legacy.all.values.none { it == PLAINTEXT_PASSWORD })
    }

    @Test
    fun `页面的在途请求跨凭据轮换仍属于原登录，同账号重登才关闭`() = runTest {
        createSubjects()
        assertTrue(manager.saveSession(session()))
        val page = SignedInPage(backgroundScope, manager)
        val closed = CompletableDeferred<Unit>()
        page.closeOnChange { closed.complete(Unit) }
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var delivered = false
        val task = checkNotNull(page.launch {
            started.complete(Unit)
            release.await()
            page.ensureCurrent()
            delivered = true
        })
        started.await()
        val before = manager.version
        assertTrue(manager.rotateIfCurrent(before, TokenRefresh.Rotated("next", "renewed")))
        assertNotSame(before, manager.version)
        release.complete(Unit)
        task.join()
        assertTrue(delivered)
        assertFalse(closed.isCompleted)
        assertTrue(manager.saveSession(session()))
        closed.await()
        assertFalse(page.isCurrent())
    }

    @Test
    fun `endSession 在调用协程被取消后仍完成退出`() = runBlocking {
        createSubjects()
        manager.saveSession(session())

        val entered = CompletableDeferred<Unit>()
        val job = launch {
            entered.complete(Unit)
            manager.endSession()
        }
        entered.await()
        job.cancelAndJoin()

        assertNull(manager.currentUser.value)
        assertNull(tokenHolder.token)
        assertFalse(sessionSp.contains(KEY_REFRESH_TOKEN))
    }

    @Test
    fun `恢复证明未落盘时不发续期，存储恢复后仍用原凭证发起轮换`() = runBlocking {
        val prefs = FakeSharedPreferences()
        val app = SessionSpApplication(application, PREFS_USER_SESSION, prefs)
        val sessions = AndroidUserSessionManager(app, TokenHolder())
        check(sessions.saveSession(session()))
        val sent = mutableListOf<RefreshTokenRequest>()
        val endpoint = object : SessionRefresh {
            override suspend fun refresh(refreshToken: RefreshTokenRequest): TokenRefresh {
                sent += refreshToken
                return TokenRefresh.Rotated("new", "next")
            }
        }
        val refresher = SessionTokenRefresher(sessions) { endpoint }

        prefs.commitSucceeds = false
        val failure = runCatching { refresher.refresh(sessions.version, supportsRecovery = true) }
        assertTrue(sent.isEmpty())
        assertTrue(failure.exceptionOrNull() is RefreshUnavailableException)

        prefs.commitSucceeds = true
        assertTrue(refresher.refresh(sessions.version, supportsRecovery = true))
        val request = sent.single()
        assertEquals(REFRESH_TOKEN, request.refreshToken)
        assertNotNull(request.recoveryChallenge)
        assertNull(request.recoveryVerifier)
    }

    @Test
    fun `续期短暂写盘失败后可冷启 持续失败只提示一次且保留当前登录`() = runBlocking {
        val prefs = FakeSharedPreferences()
        val app = SessionSpApplication(application, PREFS_USER_SESSION, prefs)
        val sessions = AndroidUserSessionManager(app, TokenHolder())
        check(sessions.saveSession(session()))
        val sent = mutableListOf<String>()
        val endpoint = object : SessionRefresh {
            override suspend fun refresh(refreshToken: RefreshTokenRequest): TokenRefresh {
                sent += refreshToken.refreshToken
                if (sent.size == 1) prefs.failNextCommit = true else prefs.commitSucceeds = false
                return TokenRefresh.Rotated("access-${sent.size}", "next-${sent.size}")
            }
        }
        assertTrue(SessionTokenRefresher(sessions) { endpoint }.refresh(sessions.version, true))
        assertNull(sessions.pending.value)
        prefs.restart()
        val holder = TokenHolder()
        val cold = AndroidUserSessionManager(app, holder)
        assertTrue(SessionTokenRefresher(cold) { endpoint }.refresh(cold.version, true))
        assertEquals(listOf(REFRESH_TOKEN, "next-1"), sent)
        assertEquals("access-2", holder.token)
        val warning = checkNotNull(cold.pending.value)
        assertTrue(warning is SessionExpiry.Notice.CredentialsNotSaved)
        assertTrue(cold.consume(warning))
        assertFalse(cold.consume(warning))
    }

    @Test
    fun `换址清理任一文件未落盘时反馈失败并立即撤销内存身份`() = runBlocking {
        for (file in listOf(PREFS_USER_SESSION, SP_UTILS_NAME)) {
            val failing = FakeSharedPreferences().apply { commitSucceeds = false }
            val holder = TokenHolder()
            val sessions = AndroidUserSessionManager(SessionSpApplication(application, file, failing), holder)
            sessions.saveSession(session())
            assertFalse(file, sessions.clearSession())
            assertNull(holder.token)
            assertNull(sessions.currentUser.value)
            val active = if (file == PREFS_USER_SESSION) failing else sessionSp
            assertFalse(active.contains(KEY_REFRESH_TOKEN))
        }
    }

    @Test
    fun `未登录时触发过期不发过期提示且不影响并发登录提交`() = runBlocking {
        createSubjects()
        val owner = manager.version
        assertFalse(manager.expireIfCurrent(owner))
        assertNull(manager.pending.value)
        assertTrue(manager.saveSession(session(), owner))
        assertEquals(USER_ID, manager.currentUser.value?.userId)
    }

    @Test
    fun `endSession 的同步 commit 不落在调用线程`() = runBlocking {
        val recording = CommitThreadRecordingSp(FakeSharedPreferences())
        val managerOverRecordingSp = AndroidUserSessionManager(
            SessionSpApplication(application, PREFS_USER_SESSION, recording),
            TokenHolder(),
        )
        val callingThread = Thread.currentThread()

        managerOverRecordingSp.endSession()

        assertNotNull("清理必须真的落过一笔 commit", recording.lastCommitThread)
        assertNotSame("同步 commit 不得落在调用线程", callingThread, recording.lastCommitThread)
    }

    private class SessionSpApplication(
        private val delegate: Application,
        private val spName: String,
        private val sp: SharedPreferences,
    ) : Application() {
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
            if (name == spName) sp else delegate.getSharedPreferences(name, mode)
    }

    private class CommitThreadRecordingSp(
        private val delegate: SharedPreferences,
    ) : SharedPreferences by delegate {
        @Volatile
        var lastCommitThread: Thread? = null
            private set

        override fun edit(): SharedPreferences.Editor = RecordingEditor(delegate.edit())

        private inner class RecordingEditor(
            private val delegate: SharedPreferences.Editor,
        ) : SharedPreferences.Editor by delegate {
            override fun remove(key: String?): SharedPreferences.Editor {
                delegate.remove(key)
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                delegate.clear()
                return this
            }

            override fun commit(): Boolean {
                lastCommitThread = Thread.currentThread()
                return delegate.commit()
            }
        }
    }

    private companion object {
        const val PREFS_USER_SESSION = "user_session"
        const val KEY_IS_LOGGED_IN = "is_logged_in"
        const val KEY_REFRESH_TOKEN = "refresh_token"
        const val SP_UTILS_NAME = "spUtils"

        const val KEY_LEGACY_PASSWORD = "password"
        const val KEY_SP_LEGACY_PASSWORD = "sp_password"

        const val PLAINTEXT_PASSWORD = "S3cr3t-Pa55!"

        const val USER_ID = 1001L
        const val USERNAME = "login_name"
        const val NICKNAME = "展示昵称"
        const val AVATAR = "https://example.com/avatar.png"
        const val ACCESS_TOKEN = "access-token-abc"
        const val REFRESH_TOKEN = "refresh-token-xyz"
    }
}
