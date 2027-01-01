package com.ebook.me.mvvm.viewmodel

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.auth.SessionVersion
import com.ebook.api.config.ServerAddress
import com.ebook.api.config.ServerAddressStore
import com.ebook.api.entity.BookSourceRule
import com.ebook.api.entity.ReleaseAsset
import com.ebook.api.entity.ReleaseResponse
import com.ebook.api.service.release.ReleaseDataSource
import com.ebook.api.testfixture.FakeSharedPreferences
import com.ebook.api.testfixture.FakeSpContext
import com.ebook.common.domain.AndroidUserSessionManager
import com.ebook.common.domain.SignedInUser
import com.ebook.common.domain.ThemeModeManager
import com.ebook.common.domain.UserSession
import com.ebook.common.domain.UserSessionManager
import com.ebook.common.provider.ILoginProvider
import com.ebook.common.testing.ViewModelRule
import com.ebook.me.repository.CacheModel
import com.ebook.me.repository.ReleaseCheckResult
import com.ebook.me.repository.ReleaseRepository
import com.ebook.me.repository.ReleaseStateStore
import com.ebook.me.repository.installCurrentVersion
import com.xrn1997.common.di.TokenHolder
import com.xrn1997.common.mvi.Overlay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingViewModelTest {
    @get:Rule val viewModels = ViewModelRule()

    private class GatedStub(
        private val outcome: () -> ReleaseResponse,
    ) : ReleaseDataSource {
        val requested = mutableListOf<String>()
        val entered = CompletableDeferred<Unit>()
        private val gate = CompletableDeferred<Unit>()

        fun letThrough() {
            gate.complete(Unit)
        }

        override suspend fun getLatest(endpoint: String): ReleaseResponse {
            requested += endpoint
            entered.complete(Unit)
            gate.await()
            return outcome()
        }
    }

    private class RecordingSessionManager(
        private val calls: MutableList<String> = mutableListOf(),
    ) : UserSessionManager {
        var clearCount = 0
            private set

        @Volatile
        var clearThread: Thread? = null
            private set

        var clear: () -> Boolean = { true }

        override val version = SessionVersion()
        override val currentUser: StateFlow<SignedInUser?> = MutableStateFlow(SignedInUser(7, "user", "", "", version))
        override suspend fun saveSession(session: UserSession, expected: SessionVersion) = true
        override fun clearSession(): Boolean {
            clearCount++
            clearThread = Thread.currentThread()
            calls += "clearSession"
            return clear()
        }
        override suspend fun endSession(expected: SessionVersion): Boolean = clearSession()
    }

    private class FakeLoginProvider(
        private val calls: MutableList<String> = mutableListOf(),
        private val outcome: Result<Unit> = Result.success(Unit),
        private val gate: CompletableDeferred<Unit>? = null,
    ) : ILoginProvider {

        val entered = CompletableDeferred<Unit>()

        override suspend fun logout(): Result<Unit> {
            entered.complete(Unit)
            calls += "provider.logout"
            gate?.await()
            return outcome
        }
    }

    private fun releaseResponse() = ReleaseResponse(
        tagName = "V1.2.0",
        name = "V1.2.0",
        body = "说明",
        assets = listOf(
            ReleaseAsset(name = "android-ebook-1.2.0.apk", browserDownloadUrl = "https://d/x.apk")
        ),
    )

    private fun newViewModel(
        stub: GatedStub = GatedStub { releaseResponse() },
        sessionManager: UserSessionManager = RecordingSessionManager(),
        sourceCatalog: FakeSourceCatalog = FakeSourceCatalog(),
        serverAddressStore: ServerAddressStore? = null,
    ): SettingViewModel {
        val app = ApplicationProvider.getApplicationContext<Application>()
        return SettingViewModel(
            cacheModel = CacheModel(app.cacheDir),
            userSessionManager = sessionManager,
            releaseRepository = ReleaseRepository(stub),
            releaseStateStore = ReleaseStateStore(app),
            themeModeManager = ThemeModeManager(app),
            sourceCatalog = sourceCatalog,
            serverAddressStore = serverAddressStore ?: ServerAddressStore(app),
        ).also(viewModels::track)
    }

    @Test
    fun `用户点击版本行后收到在途检查的结果`() = runTest {
        installCurrentVersion("1.0.0")
        val stub = GatedStub { releaseResponse() }
        val vm = newViewModel(stub)
        vm.dispatch(SettingIntent.RefreshSettings)
        stub.entered.await()
        assertEquals(UpdateState.Idle, vm.uiState.value.updateState)

        vm.dispatch(SettingIntent.CheckUpdate)
        vm.uiState.first { it.updateState == UpdateState.Checking }
        stub.letThrough()
        val result = vm.uiState.first { it.updateState is UpdateState.HasUpdate }
        assertEquals(UpdateState.HasUpdate(ReleaseCheckResult("V1.2.0", "说明", "https://d/x.apk")), result.updateState)
        assertEquals(1, stub.requested.size)
    }

    @Test
    fun `旧会话退出请求完成时保留随后登录的用户`() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sessions = AndroidUserSessionManager(app, TokenHolder())
        val old = UserSession(7, "old", "", "", "a")
        val next = old.copy(userId = 8, username = "new", token = "b")
        sessions.saveSession(old.copy(refreshToken = "r1"))
        val gate = CompletableDeferred<Unit>()
        val viewModel = newViewModel(sessionManager = sessions)
        val provider = FakeLoginProvider(gate = gate)
        viewModel.runLogout(sessions.version, provider)
        provider.entered.await()
        sessions.saveSession(next.copy(refreshToken = "r2"))
        gate.complete(Unit)
        viewModel.uiState.first { it.overlay == Overlay.None }
        assertEquals(next.userId, sessions.currentUser.value?.userId)
    }

    @Test
    fun `旧确认框不能退出后来登录的同一账号`() = runTest {
        val sessions = AndroidUserSessionManager(ApplicationProvider.getApplicationContext(), TokenHolder())
        val account = UserSession(7, "user", "", "", "a")
        sessions.saveSession(account)
        val vm = newViewModel(sessionManager = sessions)
        val old = checkNotNull(vm.uiState.value.session)
        sessions.saveSession(account.copy(token = "b"))
        val current = sessions.currentUser.value
        val calls = mutableListOf<String>()
        vm.runLogout(old, FakeLoginProvider(calls))
        advanceUntilIdle()
        assertTrue(calls.isEmpty())
        assertEquals(current, sessions.currentUser.value)
    }

    @Test
    fun `确认退出后离开页面仍清理本次登录`() = runTest {
        val sessions = AndroidUserSessionManager(ApplicationProvider.getApplicationContext(), TokenHolder())
        sessions.saveSession(UserSession(7, "user", "", "", "a", refreshToken = "r1"))
        val provider = FakeLoginProvider(gate = CompletableDeferred())
        val vm = newViewModel(sessionManager = sessions)
        vm.runLogout(sessions.version, provider)
        provider.entered.await()
        vm.viewModelScope.cancel()
        assertNull(sessions.currentUser.first { it == null })
    }

    @Test
    fun `重复退出时只撤销一次且服务端失败也会清本地会话`() = runTest {
        val calls = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val session = RecordingSessionManager(calls)
        val provider = FakeLoginProvider(calls, Result.failure(java.io.IOException()), gate)
        val vm = newViewModel(sessionManager = session)

        vm.runLogout(session.version, provider)
        vm.runLogout(session.version, provider)
        advanceUntilIdle()
        assertEquals(Overlay.Loading, vm.uiState.value.overlay)
        assertEquals(listOf("provider.logout"), calls)
        gate.complete(Unit)
        vm.uiState.first { it.overlay == Overlay.None }
        assertEquals(listOf("provider.logout", "clearSession"), calls)
    }

    @Test
    fun `没有登录服务仍能从设置退出`() = runTest {
        val session = RecordingSessionManager()
        val vm = newViewModel(sessionManager = session)
        vm.dispatch(SettingIntent.Logout(session.version))
        advanceUntilIdle()
        assertEquals(1, session.clearCount)
    }

    @Test
    fun `书源入口数量含禁用项`() = runTest {
        val vm = newViewModel(sourceCatalog = FakeSourceCatalog(initial = listOf(
            BookSourceRule(name = "甲站", url = "https://a.example"),
            BookSourceRule(name = "乙站", url = "https://b.example", enabled = false),
        )))
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.sourcesCount)
    }

    private fun addressStore() = ServerAddressStore(ApplicationProvider.getApplicationContext())

    private suspend fun SettingViewModel.submit(intent: SettingIntent): ServerAddressUi {
        dispatch(intent)
        return uiState.first { !it.serverAddressState.saving }.serverAddressState
    }

    @Test
    fun `非法地址和未确认的明文地址不会改变配置或清会话`() = runTest {
        val session = RecordingSessionManager()
        val vm = newViewModel(sessionManager = session)
        for (raw in listOf("", "https://host.example/api")) {
            assertEquals(AddressError.Invalid, vm.submit(SettingIntent.SaveServerAddress(raw)).error)
        }
        val raw = "http://192.168.9.9:8080"
        val prompt = vm.submit(SettingIntent.SaveServerAddress(raw))
        assertEquals(raw, prompt.confirmHttp?.display)
        vm.dispatch(SettingIntent.DismissAddressNotice)
        vm.submit(SettingIntent.ConfirmHttp)
        assertNull(addressStore().current())
        assertEquals(0, session.clearCount)

        vm.dispatch(SettingIntent.SaveServerAddress(raw))
        val confirmed = vm.submit(SettingIntent.ConfirmHttp)
        assertEquals(raw, confirmed.display)
        assertTrue(confirmed.pendingRestart)
        assertEquals(1, session.clearCount)
    }

    @Test
    fun `换址后在主线程外清会话并提示重启 反复保存同一地址不再清理`() = runTest {
        val session = RecordingSessionManager()
        val vm = newViewModel(sessionManager = session)
        val mainThread = Thread.currentThread()
        val save = SettingIntent.SaveServerAddress("192.168.9.9:8080")
        val saved = vm.submit(save)
        assertTrue(saved.pendingRestart)
        assertEquals("https://192.168.9.9:8080", saved.display)
        assertEquals(saved.display, addressStore().effective()?.display)
        assertNotSame(mainThread, session.clearThread)
        vm.submit(save)
        assertEquals(1, session.clearCount)
    }

    @Test
    fun `写入期间拒绝重复保存和清除 完成后允许清除`() = runTest {
        addressStore().save(ServerAddress.parse("original.example")!!)
        val session = RecordingSessionManager()
        val vm = newViewModel(sessionManager = session)
        vm.dispatch(SettingIntent.SaveServerAddress("first.example"))
        assertTrue(vm.uiState.value.serverAddressState.saving)
        vm.dispatch(SettingIntent.SaveServerAddress("second.example"))
        vm.dispatch(SettingIntent.ResetServerAddress)
        vm.uiState.first { !it.serverAddressState.saving }
        assertEquals("first.example", addressStore().current()?.host)
        assertEquals(1, session.clearCount)

        val cleared = vm.submit(SettingIntent.ResetServerAddress)
        assertNull(cleared.display)
        assertTrue(cleared.pendingRestart)
        assertFalse(addressStore().isConfigured)
        assertEquals(2, session.clearCount)
    }

    @Test
    fun `地址写盘失败时原地址仍可用且不清会话`() = runTest {
        val fake = FakeSharedPreferences()
        val store = ServerAddressStore(FakeSpContext(ApplicationProvider.getApplicationContext(), fake))
        val old = ServerAddress.parse("old.example")!!
        store.save(old)
        val session = RecordingSessionManager()
        val vm = newViewModel(sessionManager = session, serverAddressStore = store)
        fake.commitSucceeds = false
        for (intent in listOf(SettingIntent.SaveServerAddress("new.example"), SettingIntent.ResetServerAddress)) {
            val result = vm.submit(intent)
            assertEquals(AddressError.WriteFailed, result.error)
            assertEquals(old.display, result.display)
            assertEquals(0, session.clearCount)
        }
    }

    @Test
    fun `换址后的会话清理失败会留下启动补清标记`() = runTest {
        val session = RecordingSessionManager()
        val vm = newViewModel(sessionManager = session)
        session.clear = { false }
        val first = vm.submit(SettingIntent.SaveServerAddress("first.example"))
        assertTrue(first.pendingRestart)
        assertTrue(addressStore().hasSessionResetPending())

        session.clear = { throw IllegalStateException("存储不可用") }
        val target = "https://next.example:9091"
        val next = vm.submit(SettingIntent.SaveServerAddress(target))
        assertEquals(target, next.display)
        assertTrue(next.pendingRestart)
        assertTrue(addressStore().hasSessionResetPending())
    }
}
