package com.ebook.find.booksource

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.entity.BookSourceRule
import com.ebook.api.library.LibraryRevisions
import com.ebook.api.library.LibrarySource
import com.ebook.api.library.MockLibrarySync
import com.ebook.api.utils.MockAssets
import com.ebook.api.utils.NetworkModule
import com.ebook.common.domain.SessionReader
import com.ebook.common.domain.SignedInUser
import com.ebook.common.testing.ViewModelRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SourceSyncViewModelTest {
    @get:Rule val viewModels = ViewModelRule()
    private val sessions = object : SessionReader {
        override val currentUser = MutableStateFlow<SignedInUser?>(SignedInUser(7, "reader", "", ""))
    }
    private val local = FakeBookSourceManager(listOf(
        BookSourceRule(name = "甲", url = "https://a.example"),
        BookSourceRule(name = "乙", url = "https://b.example"),
    ))
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val remote = MockLibrarySync(context, MockAssets(context, NetworkModule.providesNetworkJson()))
    private val saved = CompletableDeferred<Unit>()
    private val api = object : LibraryRevisions by remote {
        override suspend fun saveSource(
            name: String, tag: String, dialect: String, ruleJson: String, baseRevision: Long, baseSourceId: Long,
        ): LibrarySource {
            remote.saveSource(name, tag, dialect, ruleJson, baseRevision, baseSourceId)
            saved.complete(Unit)
            awaitCancellation()
        }
    }

    private suspend fun startBatch(): SourceSyncViewModel {
        val plan = SourceSyncPlan(local, local, SourceImportPlan(local, local), api)
        val vm = SourceSyncViewModel(sessions, local, api, plan).also(viewModels::track)
        vm.onPageAttached()
        vm.uiState.first { !it.busy && it.missingTags.size == 2 }
        vm.dispatch(SourceSyncIntent.UploadMissing)
        val preview = vm.uiState.first { !it.busy && it.pending != null }.pending
        vm.dispatch(SourceSyncIntent.Confirm(requireNotNull(preview)))
        saved.await()
        return vm
    }

    @Test
    fun `手动中止只取消本批，保留已提交项并刷新缺失项`() = runTest {
        val vm = startBatch()
        vm.dispatch(SourceSyncIntent.StopBatch)
        assertEquals(SourceSyncEffect.Stopped, vm.uiEffect.first())
        val refreshed = vm.uiState.first { !it.busy && it.remote.size == 1 }
        assertEquals(listOf("https://b.example"), refreshed.missingTags)
    }

    @Test
    fun `同账号重登取消在途补传并关闭原页面，不续发下一项`() = runTest {
        val vm = startBatch()
        sessions.currentUser.value = SignedInUser(7, "reader", "", "")
        assertEquals(SourceSyncEffect.Close, vm.uiEffect.first())
        assertEquals(SourceSyncState(), vm.uiState.value)
        assertEquals("https://a.example", remote.sources().single().tag)
    }
}
