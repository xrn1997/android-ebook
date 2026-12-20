package com.ebook.book.sync

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.library.LibraryBook
import com.ebook.api.library.LibraryPosition
import com.ebook.api.library.LibrarySync
import com.ebook.api.library.MockLibrarySync
import com.ebook.api.utils.CoroutineAdapter.ApiException
import com.ebook.api.utils.NetworkModule
import com.ebook.book.reader.ReaderTextAnchor
import com.ebook.common.analyze.source.FakeBookSourceManager
import com.ebook.common.domain.UserSession
import com.ebook.common.domain.UserSessionManager
import com.ebook.common.repository.BookRepository
import com.ebook.common.repository.DirectTransactionRunner
import com.ebook.common.repository.FakeDaos
import com.ebook.common.store.BookStore
import com.ebook.common.store.ChapterContentCache
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.BookShelfFullInfo
import com.ebook.db.entity.ChapterListEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryProgressViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val main = StandardTestDispatcher()
    private val me = UserSession(7, "reader", "", "", "")
    private val sessions = object : UserSessionManager {
        override val isLoggedIn = MutableStateFlow(true)
        override val currentUser = MutableStateFlow<UserSession?>(me)
        override suspend fun saveSession(session: UserSession, refreshToken: String): Unit = error("unused")
        override suspend fun rotateCredentials(accessToken: String, refreshToken: String): Unit = error("unused")
        override fun clearSession(): Boolean = error("unused")
        override suspend fun endSession(): Unit = error("unused")
        override fun getRefreshToken(): String? = error("unused")
    }
    private val book = LibraryBook(19, "山海", "作者", "txt", "a".repeat(64), 15, "", "", false)
    private val anchor = checkNotNull(ReaderTextAnchor.at("　　📘abc", 4))
    private val local = BookShelfEntity(
        "local", durChapter = 1, durChapterPage = 4, tag = BookShelfEntity.LOCAL_TAG,
        bookFormat = "TXT", originalSha256 = book.sha256,
        progressRef = "second", progressOffset = anchor.offset, progressContext = anchor.contextSha256,
        chapterList = listOf(
            ChapterListEntity("local", 0, "first", "第一章", BookShelfEntity.LOCAL_TAG),
            ChapterListEntity("local", 4, "second", "第二章", BookShelfEntity.LOCAL_TAG),
        ),
    )
    private val daos = FakeDaos()
    private val writes = mutableListOf<Long>()
    private var remote: LibraryPosition? = null
    private var conflict = false
    private var revoked = false
    private var gate: CompletableDeferred<Unit>? = null
    private lateinit var vm: LibraryProgressViewModel
    private val state get() = vm.uiState.value

    private fun putLocal(row: BookShelfEntity = local) {
        daos.shelf.fullInfoSeed.clear()
        daos.shelf.fullInfoSeed.add(BookShelfFullInfo(row.copy(), null, row.chapterList))
    }

    private fun saved(chapter: Int, revision: Long = 2): LibraryPosition {
        val mark = checkNotNull(ChapterPosition.local(local.copy(durChapter = chapter)))
        return LibraryPosition(book.id, revision, mark.locator(), "2026-12-19T13:00:00Z")
    }

    @Before
    fun setup() {
        Dispatchers.setMain(main)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val backing = MockLibrarySync(app, NetworkModule.providesNetworkJson(), NetworkModule.providesTestAssetManager(app))
        val client = object : LibrarySync by backing {
            override suspend fun books(): List<LibraryBook> = error("不能为了单本进度读取全库")
            override suspend fun book(bookId: Long): LibraryBook {
                assertEquals(book.id, bookId)
                if (revoked) throw ApiException("A0404", "gone")
                return book
            }
            override suspend fun position(bookId: Long): LibraryPosition? {
                assertEquals(book.id, bookId)
                gate?.let { withContext(NonCancellable) { it.await() } }
                return remote
            }
            override suspend fun savePosition(bookId: Long, baseRevision: Long, locator: JsonObject): LibraryPosition {
                assertEquals(book.id, bookId)
                writes += baseRevision
                if (conflict) throw ApiException("A0409", "stale")
                val saved = LibraryPosition(book.id, baseRevision + 1, locator, "2026-12-19T13:05:00Z")
                remote = saved
                return saved
            }
        }
        val shelf = BookRepository(
            daos.shelf, daos.info, daos.chapter, daos.group, daos.download, emptyMap(),
            FakeBookSourceManager(), BookStore(tmp.newFolder()), ChapterContentCache(), DirectTransactionRunner,
        )
        val handle = SavedStateHandle(mapOf("reader_id" to me.userId, "book_id" to book.id))
        vm = LibraryProgressViewModel(handle, sessions, client, shelf) { error("不应下载原件") }
    }

    @After
    fun stop() {
        vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private suspend fun open(): ProgressReview {
        daos.shelf.insert(local.copy())
        putLocal()
        vm.onPageAttached()
        return requireNotNull(vm.uiState.first { !it.busy && (it.review != null || it.notice != null) }.review)
    }

    private suspend fun confirm(action: ProgressAction, baseline: ProgressReview) {
        vm.dispatch(ProgressIntent.Confirm(action, baseline))
        vm.uiState.first { !it.busy }
    }

    @Test
    fun `访客可首次上传本账号的进度，重复确认失效`() = runTest(main) {
        val review = open()
        assertTrue(review.canUpload)
        assertTrue(writes.isEmpty())
        confirm(ProgressAction.UPLOAD, review)
        assertEquals(ProgressNotice.UPLOADED, state.notice)
        assertEquals(anchor, state.review?.saved?.anchor)
        assertFalse(requireNotNull(state.review).canUpload)
        confirm(ProgressAction.UPLOAD, review)
        assertEquals(listOf(0L), writes)
    }

    @Test
    fun `展示后本机或远端变化都中止旧操作，提交时冲突不重试`() = runTest(main) {
        val initial = open()
        putLocal(local.copy(durChapterPage = 9))
        confirm(ProgressAction.UPLOAD, initial)
        assertEquals(ProgressNotice.CHANGED, state.notice)
        val second = requireNotNull(state.review)
        remote = saved(0)
        confirm(ProgressAction.UPLOAD, second)
        assertTrue(writes.isEmpty())
        assertEquals(ProgressNotice.CHANGED, state.notice)
        conflict = true
        confirm(ProgressAction.UPLOAD, requireNotNull(state.review))
        assertEquals(listOf(2L), writes)
        assertEquals(ProgressNotice.CHANGED, state.notice)
        assertNull(state.review)
        assertEquals(saved(0), remote)
    }

    @Test
    fun `按服务器位置打开只发阅读请求，原书架和远端都不改写`() = runTest(main) {
        remote = saved(0)
        val review = open()
        confirm(ProgressAction.READ, review)
        val effect = vm.uiEffect.first() as ProgressEffect.Read
        assertEquals(0, effect.resume.shelf.durChapter)
        assertNull(effect.resume.anchor)
        assertEquals(1, daos.shelf.getBookByUrl("local")?.durChapter)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun `等待确认时撤权会清空预览并禁止上传`() = runTest(main) {
        val review = open()
        revoked = true
        confirm(ProgressAction.UPLOAD, review)
        assertEquals(ProgressNotice.UNAVAILABLE, state.notice)
        assertNull(state.review)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun `等待进度请求期间换号，旧请求即使返回也不能打开书或跨号写入`() = runTest(main) {
        val review = open()
        val blocked = CompletableDeferred<Unit>()
        gate = blocked
        vm.dispatch(ProgressIntent.Confirm(ProgressAction.UPLOAD, review))
        advanceUntilIdle()
        assertTrue(state.busy)
        sessions.currentUser.value = me.copy(userId = 8)
        advanceUntilIdle()
        blocked.complete(Unit)
        advanceUntilIdle()
        assertEquals(ProgressEffect.Close, vm.uiEffect.first())
        assertNull(state.review)
        assertFalse(vm.active())
        assertTrue(writes.isEmpty())
    }
}
