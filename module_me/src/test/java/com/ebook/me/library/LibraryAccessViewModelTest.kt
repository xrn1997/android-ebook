package com.ebook.me.library

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.config.ServerAddress
import com.ebook.api.config.ServerAddressStore
import com.ebook.api.library.LibraryKey
import com.ebook.api.library.LibraryKeys
import com.ebook.api.library.MockLibrarySync
import com.ebook.api.utils.MockAssets
import com.ebook.api.utils.NetworkModule
import com.ebook.common.domain.SessionReader
import com.ebook.common.domain.SignedInUser
import com.ebook.common.testing.ViewModelRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryAccessViewModelTest {
    @get:Rule val viewModels = ViewModelRule()

    @Test
    fun `模拟书库不配置服务器也能列出凭据及导出备份`() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sessions = object : SessionReader {
            override val currentUser = MutableStateFlow<SignedInUser?>(SignedInUser(7, "reader", "", ""))
        }
        val mock = MockLibrarySync(app, MockAssets(app, NetworkModule.providesNetworkJson()))
        val key = mock.issueKey("平板")
        val vm = LibraryAccessViewModel(mock, mock, sessions, app, ServerAddressStore(app))
        viewModels.track(vm)
        vm.onPageAttached()
        advanceUntilIdle()
        val state = vm.uiState.value
        assertNull(state.catalog)
        assertTrue(state.acceptsExport(state.sessionId))
        assertEquals(key.id, vm.uiState.first { it.keys.isNotEmpty() }.keys.single().id)
    }

    @Test
    fun `同账号重登重新加载凭据，旧签发不能弹密码或接收旧的备份位置`() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertTrue(ServerAddressStore(app).save(ServerAddress("https", "own.example", 443)))
        val sessions = object : SessionReader {
            override val currentUser = MutableStateFlow<SignedInUser?>(SignedInUser(7, "reader", "", ""))
        }
        val issued = CompletableDeferred<LibraryKey>()
        var loads = 0
        var issues = 0
        var revocations = 0
        val keys = object : LibraryKeys {
            override suspend fun keys(): List<LibraryKey> {
                loads++
                return listOf(LibraryKey(2, "平板", "2026-12-01"))
            }
            override suspend fun issueKey(name: String): LibraryKey {
                issues++
                return withContext(NonCancellable) { issued.await() }
            }
            override suspend fun revokeKey(id: Long) {
                revocations++
            }
        }
        val vm = LibraryAccessViewModel(keys, { error("旧会话不得导出") }, sessions, app, ServerAddressStore(app))
        viewModels.track(vm)
        vm.onPageAttached()
        advanceUntilIdle()
        val picker = vm.uiState.value.sessionId
        assertEquals(1, loads)
        val oldIssue = LibraryAccessIntent.Issue(picker, "旧设备")
        val oldRevoke = LibraryAccessIntent.Revoke(picker, vm.uiState.value.keys.single().id)
        vm.dispatch(oldIssue)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.keyBusy)
        sessions.currentUser.value = SignedInUser(7, "reader", "", "")
        advanceUntilIdle()
        assertEquals(2, loads)
        assertNotEquals(picker, vm.uiState.value.sessionId)
        issued.complete(LibraryKey(3, "旧设备", "2026-12-01", "secret"))
        advanceUntilIdle()
        assertEquals(2L, vm.uiState.value.keys.single().id)
        assertNull(vm.uiState.value.password)
        vm.dispatch(LibraryAccessIntent.Export(picker, Uri.parse("content://files/old")))
        assertFalse(vm.uiState.value.exporting)
        vm.dispatch(oldIssue)
        advanceUntilIdle()
        assertEquals("旧弹窗的确认不能在新登录下签发", 1, issues)
        vm.dispatch(oldRevoke)
        advanceUntilIdle()
        assertEquals(0, revocations)
        vm.dispatch(LibraryAccessIntent.Revoke(vm.uiState.value.sessionId, 2))
        advanceUntilIdle()
        assertEquals("新登录仍能确认同一条凭据", 1, revocations)
    }
}
