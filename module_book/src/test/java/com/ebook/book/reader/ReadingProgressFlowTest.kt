package com.ebook.book.reader

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.room3.Room
import androidx.test.core.app.ApplicationProvider
import com.ebook.book.detail.BookDetailIntent
import com.ebook.book.detail.BookDetailViewModel
import com.ebook.common.analyze.source.FakeBookSourceManager
import com.ebook.common.analyze.source.RecordingBookParser
import com.ebook.common.di.TransactionModule
import com.ebook.common.domain.CommentKey
import com.ebook.common.event.KeyCode
import com.ebook.common.event.RouteArgs
import com.ebook.common.repository.BookRepository
import com.ebook.common.repository.BookShelfEvent
import com.ebook.common.store.BookStore
import com.ebook.common.store.ChapterContentCache
import com.ebook.common.store.ReaderPreferences
import com.ebook.common.store.ReaderResumeStore
import com.ebook.db.AppDatabase
import com.ebook.db.entity.BookGroupEntity
import com.ebook.db.entity.BookInfoEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.SearchBookEntity
import com.therouter.router.RouteItem
import com.therouter.router.addRouteItem
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
class ReadingProgressFlowTest {

    private companion object {
        const val SOURCE_A = "https://a.example"
        const val SOURCE_B = "https://b.example"
        const val NOTE_URL = "a.example/book/1.html"

        fun chapter(source: String, index: Int) = ChapterListEntity(
            noteUrl = NOTE_URL,
            durChapterIndex = index,
            contentRef = "$source/chapter/${index + 1}.html",
            durChapterName = "第${index + 1}章",
            tag = source,
        )
    }

    private lateinit var db: AppDatabase
    private lateinit var repository: BookRepository
    private val sources = FakeBookSourceManager()
    private var readerJob: Job? = null

    @get:Rule val books = TemporaryFolder()

    @Before
    fun setUp() {
        // Room 使用真实 IO。测试时钟自动快进会先触发离页保存的超时。
        Dispatchers.setMain(Dispatchers.Unconfined)
        val context = ApplicationProvider.getApplicationContext<Context>()
        ReaderPreferences.init(context)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BookRepository(
            bookShelfDao = db.bookShelfDao(),
            bookInfoDao = db.bookInfoDao(),
            chapterListDao = db.chapterListDao(),
            bookGroupDao = db.bookGroupDao(),
            downloadChapterDao = db.downloadChapterDao(),
            chapterReaders = emptyMap(),
            sourceResolver = sources,
            bookStore = BookStore(books.root),
            contentCache = ChapterContentCache(capacity = 3),
            transactions = TransactionModule.provideWriteTransactionRunner(db),
        )
    }

    @After
    fun tearDown() = runTest {
        try {
            readerJob?.cancelAndJoin()
        } finally {
            Dispatchers.resetMain()
            db.close()
        }
    }

    private fun remote(source: String, count: Int = 5): RecordingBookParser {
        val book = BookShelfEntity(
            noteUrl = NOTE_URL,
            tag = source,
            chapterList = List(count) { chapter(source, it) },
        )
        return RecordingBookParser(source, book).also { sources.putParser(source, it) }
    }

    private suspend fun seedLocal(
        source: String = SOURCE_A,
        localIndices: List<Int>,
        durChapter: Int = 0,
    ) {
        repository.addToShelf(
            BookShelfEntity(noteUrl = NOTE_URL, tag = source, durChapter = durChapter).apply {
                bookInfo = BookInfoEntity(noteUrl = NOTE_URL, name = "斗破苍穹", origin = source)
                chapterList = localIndices.map { chapter(source, it) }
            }
        )
    }

    /** 入架会刷新检查时间，重置后才能覆盖到期追更。 */
    private suspend fun markTocCheckDue() {
        db.bookInfoDao().setFinalRefreshData(NOTE_URL, 0L)
    }

    private suspend fun readToChapter(): ChapterListEntity? =
        checkNotNull(repository.getBookWithDetails(NOTE_URL)).let { it.chapterList.getOrNull(it.durChapter) }

    private suspend fun shelfRow(): BookShelfEntity? = db.bookShelfDao().getBookByUrl(NOTE_URL)

    @Test
    fun `旧书架无关联时补建主键 只有次键时保留原关联`() = runTest {
        seedLocal(localIndices = listOf(0, 2))
        val groups = db.bookGroupDao()
        groups.deleteFor(NOTE_URL)
        repository.reconcileContentStore()
        val expected = CommentKey.compute("斗破苍穹", "")
        assertEquals(expected, groups.getAllForNoteUrl(NOTE_URL).single { it.isPrimary }.commentKey)

        groups.deleteFor(NOTE_URL)
        val secondary = BookGroupEntity("old", NOTE_URL, isPrimary = false)
        groups.addSecondary(secondary)
        repository.reconcileContentStore()
        assertEquals(listOf(secondary), groups.getAllForNoteUrl(NOTE_URL))
    }

    @Test
    fun `目录有缺章时章评按持久序号读取所有关联且只写当前主键`() = runTest {
        seedLocal(localIndices = listOf(0, 2))
        val shelf = checkNotNull(repository.getBookWithDetails(NOTE_URL))
        val old = repository.getBookMatch(NOTE_URL)
        val primary = repository.updateMatchMeta(old, "校准书名", "作者")

        val title = "章".repeat(199) + "🌊"
        val chapter = shelf.chapterList[1].copy(contentRef = "长".repeat(600_000), durChapterName = title + "末")
        addRouteItem(RouteItem(KeyCode.Book.COMMENT_PATH, "example.Comments", "", ""))
        val intent = repository.chapterCommentRoute(shelf, chapter)
            .createIntent(ApplicationProvider.getApplicationContext<Context>())
        val keys = checkNotNull(intent.getStringExtra(RouteArgs.COMMENT_KEY)).split(",")
        assertEquals(listOf("$primary#2", "${old.primaryKey}#2"), keys)
        assertEquals("$primary#2", intent.getStringExtra(RouteArgs.PRIMARY_COMMENT_KEY))
        assertEquals(title, intent.getStringExtra(RouteArgs.CHAPTER_NAME))

        val parcel = android.os.Parcel.obtain()
        try {
            intent.writeToParcel(parcel, 0)
            assertTrue("评论路由应只传关联键和展示信息，实际 ${parcel.dataSize()} 字节", parcel.dataSize() < 100_000)
        } finally {
            parcel.recycle()
        }
    }

    private fun gateway() = RepositoryReaderSessionGateway(repository, repository, repository)
    private fun reader() = BookReadViewModel(gateway()) { error("无外部文件") }
        .also { readerJob = it.viewModelScope.coroutineContext.job }

    @Test
    fun `空目录恢复失败后不再自动打开 且不清除新条目的标记`() = runTest {
        seedLocal(localIndices = emptyList())
        val entry = checkNotNull(shelfRow())
        val request = BookReadIntent.OpenFromStore(NOTE_URL, entry.entryId)
        val vm = reader()
        suspend fun failToOpen() {
            vm.dispatch(request)
            val failure = vm.uiEffect.first() as BookReadEffect.Failed
            assertEquals(ReaderOperation.OPEN, failure.operation)
            assertNull(failure.cause)
        }

        ReaderResumeStore.markReading(NOTE_URL, entry.entryId)
        failToOpen()
        assertNull(ReaderResumeStore.pending())

        ReaderResumeStore.markReading(NOTE_URL, "new")
        failToOpen()
        assertEquals(ReaderResumeStore.Entry(NOTE_URL, "new"), ReaderResumeStore.pending())
    }

    private suspend fun ReaderSession.pauseOnFirstPage() {
        val index = state.value.chapterIndex
        val chapter = checkNotNull(chapterAt(index))
        saveProgress(ReaderPageUi.Loaded(chapter.durChapterName, index, 0, 1, "正文", chapter.contentRef))
    }

    @Test
    fun `从搜索进详情读到末章跳最新，书架读至仍指得到那一章`(): Unit = runTest {
        seedLocal(localIndices = listOf(0, 1, 2))
        val parser = remote(SOURCE_A)
        val detail = BookDetailViewModel(repository, sources, repository)
        try {
            detail.dispatch(BookDetailIntent.InitFromSearch(SearchBookEntity(noteUrl = NOTE_URL, tag = SOURCE_A)))
            val loaded = detail.uiState.first { it.bookShelf?.chapterList?.size == 5 }
            val reader = ReaderSession(gateway()).apply { adopt(checkNotNull(loaded.bookShelf)) }

            reader.updateProgress(4, 0)
            assertEquals(ReaderAppendResult.Skipped, reader.appendIfAtTail())
            assertEquals("详情页刚刷新过，无需再请求目录", 1, parser.chapterListCalls.size)
            reader.pauseOnFirstPage()
            assertEquals("第5章", readToChapter()?.durChapterName)
        } finally {
            detail.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `详情在开读后追加，末章命中限频仍接住新章且不跳页`() = runTest {
        seedLocal(localIndices = listOf(0))
        val book = checkNotNull(repository.getBookWithDetails(NOTE_URL))
        val reader = ReaderSession(gateway()).apply { adopt(book.copy(durChapterPage = 4)) }
        val parser = remote(SOURCE_A, count = 2)
        repository.syncChaptersFromSource(book, force = true)

        assertEquals(ReaderAppendResult.Appended(1), reader.appendIfAtTail())
        assertEquals("第2章", reader.chapterAt(1)?.durChapterName)
        assertEquals(4, reader.state.value.pageIndex)
        assertEquals(1, parser.chapterListCalls.size)
    }

    @Test
    fun `从书架直接进阅读器读到末章追更后跳最新，读至同样有效`(): Unit = runTest {
        seedLocal(localIndices = listOf(0, 1, 2), durChapter = 2)
        markTocCheckDue()
        remote(SOURCE_A)
        val reader = ReaderSession(gateway()).apply {
            adopt(checkNotNull(repository.getBookWithDetails(NOTE_URL)))
        }

        assertEquals("末章该追到新章 2 章", ReaderAppendResult.Appended(2), reader.appendIfAtTail())
        assertEquals("追更后内存与库同一份目录", 5, reader.state.value.chapterCount)

        reader.updateProgress(reader.state.value.chapterCount - 1, 0)
        reader.pauseOnFirstPage()
        assertEquals(4, checkNotNull(repository.getBookWithDetails(NOTE_URL)).durChapter)
        assertNotNull(reader.chapterAt(reader.state.value.chapterIndex))
    }

    @Test
    fun `未加书架时中途加书架，进度不该被落点钳制抹掉`(): Unit = runTest {
        val carrier = BookShelfEntity(noteUrl = NOTE_URL, tag = SOURCE_A).apply {
            bookInfo = BookInfoEntity(noteUrl = NOTE_URL, name = "斗破苍穹", origin = SOURCE_A)
        }
        val reader = ReaderSession(gateway()).apply {
            adopt(carrier.copy(chapterList = (0 until 100).map { chapter(SOURCE_A, it) }))
        }
        reader.updateProgress(99, 0)
        reader.pauseOnFirstPage()
        assertNull("未加书架不写半行：进度行不能先于 book_info 出现在库里", shelfRow())

        reader.addToShelf()
        assertEquals(100, checkNotNull(repository.getBookWithDetails(NOTE_URL)).chapterList.size)

        assertEquals(
            "加书架写进去的进度必须还是用户在读的那一章",
            "第100章",
            readToChapter()?.durChapterName,
        )
    }

    @Test
    fun `跨源打开的书在阅读器里读到末章，追更该被归属门静默跳过`(): Unit = runTest {
        seedLocal(localIndices = listOf(0, 1, 2))
        markTocCheckDue()
        val parser = remote(SOURCE_B)
        val reader = ReaderSession(gateway()).apply {
            val stored = checkNotNull(repository.getBookWithDetails(NOTE_URL))
            adopt(stored.copy(tag = SOURCE_B, durChapter = 2))
        }

        assertEquals(
            "tag 与书架行不符，追更必须整次跳过",
            ReaderAppendResult.Skipped,
            reader.appendIfAtTail(),
        )
        assertTrue(parser.chapterListCalls.isEmpty())
        val stored = checkNotNull(repository.getBookWithDetails(NOTE_URL))
        assertEquals(listOf(0, 1, 2), stored.chapterList.map { it.durChapterIndex })
        assertEquals(0L, db.bookInfoDao().getBookInfoByUrl(NOTE_URL)?.finalRefreshData)
    }

    @Test
    fun `未加书架读到末章，追更该被归属门跳过而不是写出孤行`(): Unit = runTest {
        val parser = remote(SOURCE_A)
        val reader = ReaderSession(gateway()).apply {
            adopt(
                BookShelfEntity(noteUrl = NOTE_URL, tag = SOURCE_A, durChapter = 2)
                    .copy(chapterList = (0 until 3).map { chapter(SOURCE_A, it) })
            )
        }

        assertEquals(
            "不在书架上的书追更必须整次跳过",
            ReaderAppendResult.Skipped,
            reader.appendIfAtTail(),
        )
        assertTrue(parser.chapterListCalls.isEmpty())
        assertEquals(0, db.chapterListDao().countForBook(NOTE_URL))
        assertNull("也不该写出书架行", shelfRow())
    }

    @Test
    fun `读完一章再翻向无缓存的章，暂停时仍保存上次成功显示的正文`() = runTest {
        seedLocal(localIndices = listOf(0, 1, 2))
        val shelf = checkNotNull(repository.getBookWithDetails(NOTE_URL))
        val reader = reader()
        reader.dispatch(BookReadIntent.AdoptBook(shelf))
        reader.dispatch(BookReadIntent.UpdateProgress(1, 3))
        val anchor = checkNotNull(ReaderTextAnchor.at("示例正文", 2))
        val page = ReaderPageUi.Loaded("章", 1, 3, 5, "正文", shelf.chapterList[1].contentRef, anchor)
        reader.dispatch(BookReadIntent.PageDisplayed(page))
        reader.dispatch(BookReadIntent.UpdateProgress(2, 0))
        assertEquals(0, shelfRow()?.durChapter)
        val saved = async(start = CoroutineStart.UNDISPATCHED) {
            repository.bookShelfEvents.first { it is BookShelfEvent.ProgressUpdated }
        }
        reader.dispatch(BookReadIntent.SaveProgress(null))
        saved.await()
        assertEquals(3, shelfRow()?.durChapterPage)
        assertEquals(2, shelfRow()?.progressOffset)
        assertEquals(2, reader.uiState.value.chapterIndex)
    }

    @Test
    fun `阅读器 UI 状态经 Intent 推进并保存进度落库`(): Unit = runTest {
        seedLocal(localIndices = listOf(0, 1, 2))
        val shelf = checkNotNull(repository.getBookWithDetails(NOTE_URL))
        val reader = reader()

        reader.dispatch(BookReadIntent.AdoptBook(shelf))
        assertEquals("AdoptBook 后 UI 状态立即拿到书架快照", NOTE_URL, reader.uiState.value.shelf?.noteUrl)

        reader.dispatch(BookReadIntent.UpdateProgress(1, 3))
        assertEquals("实时章号进入 MVI 状态", 1, reader.uiState.value.chapterIndex)
        assertEquals("实时页码进入 MVI 状态", 3, reader.uiState.value.pageIndex)

        val anchor = checkNotNull(ReaderTextAnchor.at("示例正文", 2))
        val ref = shelf.chapterList[1].contentRef
        val page = ReaderPageUi.Loaded("标题", 1, 3, 8, "正文", ref, anchor)
        // 过期的预取结果（位置或章节定位符不一致）不能写入进度。
        reader.dispatch(BookReadIntent.SaveProgress(page.copy(durPageIndex = 4)))
        reader.dispatch(BookReadIntent.SaveProgress(page.copy(contentRef = "elsewhere")))
        assertNull(shelfRow()?.progressOffset)
        val saved = async(start = CoroutineStart.UNDISPATCHED) {
            repository.bookShelfEvents.first { it is BookShelfEvent.ProgressUpdated }
        }
        reader.dispatch(BookReadIntent.SaveProgress(page))
        saved.await()
        val row = checkNotNull(shelfRow())
        assertEquals(ref, row.progressRef)
        assertEquals(2, row.progressOffset)
        assertEquals(anchor.contextSha256, row.progressContext)
    }
}
