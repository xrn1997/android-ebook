package com.ebook.book.sync

import android.app.Application
import android.net.Uri
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.ebook.api.library.LibraryBook
import com.ebook.api.library.LibraryComment
import com.ebook.api.library.LibraryGrant
import com.ebook.api.library.LibrarySync
import com.ebook.api.library.MockLibrarySync
import com.ebook.api.utils.CoroutineAdapter.ApiException
import com.ebook.api.utils.NetworkModule
import com.ebook.book.importer.DuplicateResolution
import com.ebook.book.importer.LocalBookImporter
import com.ebook.book.importer.LocalImportCoordinator
import com.ebook.common.analyze.local.BookFormat
import com.ebook.common.analyze.local.TxtSourceReader
import com.ebook.common.analyze.source.FakeBookSourceManager
import com.ebook.common.domain.DuplicateBookDetector
import com.ebook.common.domain.UserSession
import com.ebook.common.domain.UserSessionManager
import com.ebook.common.repository.BookRepository
import com.ebook.common.repository.DirectTransactionRunner
import com.ebook.common.repository.FakeDaos
import com.ebook.common.store.BookStore
import com.ebook.common.store.ChapterContentCache
import java.io.File
import java.io.IOException
import java.security.MessageDigest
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class LibraryManagementTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private val me = UserSession(1, "owner", "", "", "")
    private val sessions = object : UserSessionManager {
        override val isLoggedIn = MutableStateFlow(true)
        override val currentUser = MutableStateFlow<UserSession?>(me)
        override suspend fun saveSession(session: UserSession, refreshToken: String): Unit = error("unused")
        override suspend fun rotateCredentials(accessToken: String, refreshToken: String): Unit = error("unused")
        override fun clearSession(): Boolean = error("unused")
        override suspend fun endSession(): Unit = error("unused")
        override fun getRefreshToken(): String? = error("unused")
    }
    private val owned = LibraryBook(1, "山海", "", "txt", "", 30L, "", "", true)
    private val guest = owned.copy(id = 2, owned = false)
    private val books = mutableListOf(owned, guest)
    private val reader = LibraryGrant(5L, "reader")
    private val readers = mutableListOf(reader)
    private val writes = mutableListOf<String>()
    private var grantRequests = 0
    private var failReaders = false
    private var failComment = false
    private var failDelete = false
    private var pauseReaders: CompletableDeferred<Unit>? = null
    private val daos = FakeDaos()
    private lateinit var importer: LocalBookImporter
    private val downloaded = "第一章 起\n来自服务器"
    private lateinit var vm: LibrarySyncViewModel
    private val state get() = vm.uiState.value

    @Before
    fun start() {
        Dispatchers.setMain(dispatcher)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val backing = MockLibrarySync(app, NetworkModule.providesNetworkJson(), NetworkModule.providesTestAssetManager(app))
        val api = object : LibrarySync by backing {
            override suspend fun books() = books.toList()
            override suspend fun download(book: LibraryBook, destination: File) {
                destination.writeText(downloaded)
            }
            override suspend fun comments(bookId: Long) = listOf(
                LibraryComment(10 * bookId, 1, "owner", "甲", ""),
                LibraryComment(10 * bookId + 1, 5, "reader", "乙", ""),
            )
            override suspend fun comment(bookId: Long, content: String): LibraryComment {
                if (failComment) throw IOException("offline")
                return LibraryComment(10 * bookId + 9, me.userId, me.username, content, "")
            }
            override suspend fun deleteComment(bookId: Long, commentId: Long) {
                if (failComment) throw IOException("offline")
                writes += "comment/$bookId/$commentId"
            }
            override suspend fun grants(bookId: Long): List<LibraryGrant> {
                grantRequests++
                if (failReaders) throw IOException("offline")
                // 模拟已经取消的调用仍返回数据，验证旧结果不能写入新账号。
                pauseReaders?.let { withContext(NonCancellable) { it.await() } }
                return readers.toList()
            }
            override suspend fun share(bookId: Long, userId: Long, enabled: Boolean) {
                writes += "share/$bookId/$userId/$enabled"
                if (enabled) readers.add(LibraryGrant(userId, "new")) else readers.removeAll { it.userId == userId }
            }
            override suspend fun deleteBook(bookId: Long) {
                writes += "delete/$bookId"
                if (failDelete) throw ApiException("A0404", "gone")
                books.removeAll { it.id == bookId }
            }
        }
        val store = BookStore(tmp.newFolder())
        val resolver = FakeBookSourceManager()
        val shelf = BookRepository(
            daos.shelf, daos.info, daos.chapter, daos.group, daos.download, emptyMap(),
            resolver, store, ChapterContentCache(), DirectTransactionRunner,
        )
        importer = LocalBookImporter(
            store, tmp.newFolder(), mapOf(BookFormat.TXT to TxtSourceReader(store)),
            daos.shelf, daos.info, daos.chapter, shelf,
        )
        val coordinator = LocalImportCoordinator(
            importer, DuplicateBookDetector(daos.shelf, daos.info, daos.group), shelf, shelf,
        )
        vm = LibrarySyncViewModel(sessions, api, LibraryFiles(app, api, importer, coordinator), shelf, resolver)
        vm.onPageAttached()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(books, state.books)
    }

    @After
    fun stop() {
        if (::vm.isInitialized) vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private fun send(intent: LibraryIntent) {
        vm.dispatch(intent)
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun `授权变更后重新读取列表，已撤销与已授权的操作不能重复提交`() {
        send(LibraryIntent.Discuss(owned))
        val target = requireNotNull(state.ownedBook)
        send(LibraryIntent.ManageAccess(target))
        assertEquals(listOf(reader), state.access?.readers)
        repeat(2) { send(LibraryIntent.Share(target, reader.userId, false)) }
        assertEquals(emptyList<LibraryGrant>(), state.access?.readers)
        repeat(2) { send(LibraryIntent.Share(target, 8, true)) }
        assertEquals(8L, state.access?.readers?.single()?.userId)
        send(LibraryIntent.Share(target, 1, true))
        assertEquals(3, grantRequests)
        assertEquals(listOf("share/1/5/false", "share/1/8/true"), writes)
    }

    @Test
    fun `授权刷新失败不展示旧读者，保留草稿且可重试读取`() = runTest(dispatcher) {
        send(LibraryIntent.Discuss(owned))
        send(LibraryIntent.Edit("草稿"))
        val target = requireNotNull(state.ownedBook)
        send(LibraryIntent.ManageAccess(target))
        failReaders = true
        send(LibraryIntent.Share(target, reader.userId, false))
        assertEquals(LibraryEffect.AccessChanged(false), vm.uiEffect.first())
        assertTrue((vm.uiEffect.first() as LibraryEffect.Failure).cause is IOException)
        assertEquals(BookAccess(failed = true), state.access)
        assertFalse(state.failed)
        assertEquals("草稿", state.draft)
        send(LibraryIntent.Share(target, 8, true))
        assertEquals(listOf("share/1/5/false"), writes)
        failReaders = false
        send(LibraryIntent.ManageAccess(target))
        assertEquals(BookAccess(), state.access)
    }

    @Test
    fun `只有本次恢复弹出的处置框能确认覆盖，换号取消等待且不改旧书`() = runTest(dispatcher) {
        val existing = tmp.newFile("书名 作者：作者.txt").apply { writeText("第一章 起\n旧正文") }
        val original = importer.import(existing).bookShelf
        val digest = MessageDigest.getInstance("SHA-256").digest(downloaded.toByteArray()).toHexString()
        val item = owned.copy(title = "书名", author = "作者", sha256 = digest)
        books[0] = item
        send(LibraryIntent.Refresh)
        send(LibraryIntent.Restore(item))
        val first = requireNotNull(vm.uiState.first { it.duplicate != null || !it.busy }.duplicate)
        send(LibraryIntent.Resolve(first.copy(), DuplicateResolution.OVERWRITE))
        assertTrue(state.duplicate === first && state.busy)
        send(LibraryIntent.Resolve(first, DuplicateResolution.CANCEL))
        vm.uiState.first { !it.busy }
        assertNull(state.duplicate)
        assertFalse(first.file.exists())

        send(LibraryIntent.Restore(item))
        val second = requireNotNull(vm.uiState.first { it.duplicate != null || !it.busy }.duplicate)
        sessions.currentUser.value = me.copy(userId = 3)
        advanceUntilIdle()
        send(LibraryIntent.Resolve(second, DuplicateResolution.OVERWRITE))
        assertNull(state.duplicate)
        assertEquals(3L, state.userId)
        assertEquals(original.noteUrl, daos.shelf.storedValues().single().noteUrl)
    }

    @Test
    fun `书主可管理当前书下的访客评论，访客只可删除自己的评论`() {
        send(LibraryIntent.Discuss(guest))
        val another = state.comments.single { it.userId == reader.userId }
        send(LibraryIntent.Delete(another))
        assertTrue(writes.isEmpty())
        send(LibraryIntent.Delete(state.comments.single { it.userId == me.userId }))
        assertEquals(listOf("comment/2/20"), writes)
        send(LibraryIntent.CloseDiscussion)
        send(LibraryIntent.Discuss(owned))
        send(LibraryIntent.Delete(another))
        assertEquals(1, writes.size)
        val readerComment = state.comments.single { it.userId == reader.userId }
        repeat(2) { send(LibraryIntent.Delete(readerComment)) }
        assertEquals(listOf("comment/2/20", "comment/1/11"), writes)
        assertEquals(1L, state.comments.single().userId)
    }

    @Test
    fun `访客伪造拥有权或拿另一书的确认结果也不能查询授权或执行管理操作`() {
        send(LibraryIntent.Discuss(guest.copy(owned = true)))
        assertNull(state.discussion)
        send(LibraryIntent.Discuss(guest))
        assertNull(state.ownedBook)
        for (id in listOf(owned.id, guest.id)) {
            val target = OwnedBook(state.sessionId, id)
            send(LibraryIntent.ManageAccess(target))
            send(LibraryIntent.Share(target, 8, true))
            send(LibraryIntent.DeleteBook(target))
        }
        assertEquals(0, grantRequests)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun `删除成功后退出讨论并刷新书籍，重复回调不能再次删除`() = runTest(dispatcher) {
        send(LibraryIntent.Discuss(owned))
        send(LibraryIntent.Edit("草稿"))
        val target = requireNotNull(state.ownedBook)
        repeat(2) { send(LibraryIntent.DeleteBook(target)) }
        assertEquals(LibraryEffect.BookDeleted, vm.uiEffect.first())
        assertEquals(listOf("delete/1"), writes)
        assertEquals(listOf(guest), state.books)
        assertNull(state.discussion)
        assertTrue(state.comments.isEmpty())
        assertEquals("", state.draft)
    }

    @Test
    fun `书籍失效时丢弃旧详情和列表，手动刷新后可用`() {
        send(LibraryIntent.Discuss(owned))
        val target = requireNotNull(state.ownedBook)
        failDelete = true
        send(LibraryIntent.DeleteBook(target))
        assertTrue(state.failed)
        assertTrue(state.books.isEmpty())
        assertNull(state.discussion)
        books.remove(owned)
        send(LibraryIntent.Refresh)
        assertFalse(state.failed)
        assertEquals(listOf(guest), state.books)
    }

    @Test
    fun `讨论区内单次发评或删评失败保留已有评论和草稿`() = runTest(dispatcher) {
        send(LibraryIntent.Discuss(owned))
        val initial = state.comments
        assertEquals(2, initial.size)
        send(LibraryIntent.Edit("未发出的评论"))
        failComment = true
        send(LibraryIntent.Post)
        assertTrue((vm.uiEffect.first() as LibraryEffect.Failure).cause is IOException)
        assertFalse(state.failed)
        assertEquals(initial, state.comments)
        assertEquals("未发出的评论", state.draft)
        send(LibraryIntent.Delete(initial.first()))
        assertTrue((vm.uiEffect.first() as LibraryEffect.Failure).cause is IOException)
        assertFalse(state.failed)
        assertEquals(initial, state.comments)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun `换号后迟到的授权、旧确认与文件选择结果失效，同账号重登也不恢复`() = runTest(dispatcher) {
        send(LibraryIntent.Discuss(owned))
        val target = requireNotNull(state.ownedBook)
        val gate = CompletableDeferred<Unit>()
        pauseReaders = gate
        send(LibraryIntent.ManageAccess(target))
        assertEquals(1, grantRequests)
        assertTrue(state.busy)
        sessions.currentUser.value = me.copy(userId = 3)
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()
        assertNull(state.access)
        assertNull(state.discussion)
        assertEquals(3L, state.userId)
        sessions.currentUser.value = me
        advanceUntilIdle()
        assertNotEquals(target.sessionId, state.sessionId)
        vm.dispatch(LibraryIntent.Upload(target.sessionId, Uri.EMPTY))
        assertFalse(state.busy)
        vm.dispatch(LibraryIntent.Save(target.sessionId, owned, Uri.EMPTY))
        assertFalse(state.busy)
        send(LibraryIntent.Discuss(owned))
        send(LibraryIntent.ManageAccess(target))
        send(LibraryIntent.DeleteBook(target))
        assertEquals(1, grantRequests)
        assertTrue(writes.isEmpty())
    }
}
