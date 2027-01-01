package com.ebook.common.repository

import android.content.Context
import androidx.room3.Room
import androidx.room3.withWriteTransaction
import androidx.test.core.app.ApplicationProvider
import com.ebook.common.analyze.source.FakeBookSourceManager
import com.ebook.common.analyze.source.RecordingBookParser
import com.ebook.common.di.TransactionModule
import com.ebook.common.store.BookStore
import com.ebook.common.store.ChapterContentCache
import com.ebook.db.AppDatabase
import com.ebook.db.entity.BookInfoEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.DownloadChapterEntity
import com.ebook.db.entity.PausedBookEntity
import com.ebook.db.entity.ShelfStats
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Room 实测稀疏目录、整行替换和书架摘要。页面到暂停保存的链路由 ReadingProgressFlowTest 覆盖。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChapterAppendProgressTest {

    private suspend fun storedBook() = checkNotNull(repository.getBookWithDetails(NOTE_URL))

    private companion object {
        const val SOURCE = "https://a.example"

        const val NOTE_URL = "a.example/book/1.html"

        fun chapter(index: Int) = ChapterListEntity(
            noteUrl = NOTE_URL,
            durChapterIndex = index,
            contentRef = "$SOURCE/chapter/${index + 1}.html",
            durChapterName = "第${index + 1}章",
            tag = SOURCE,
        )
    }

    private lateinit var db: AppDatabase
    @get:Rule val books = TemporaryFolder()
    private val manager = FakeBookSourceManager()
    private lateinit var repository: BookRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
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
            sourceResolver = manager,
            bookStore = BookStore(books.root),
            contentCache = ChapterContentCache(capacity = 3),
            transactions = TransactionModule.provideWriteTransactionRunner(db),
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `书架统计和元数据忽略孤儿 同时入架按原先顺序 进度变更后更新最近书名`() = runBlocking {
        val stats = repository.observeShelfStats().distinctUntilChanged().produceIn(this)
        try {
            withTimeout(10_000) {
                assertEquals(ShelfStats(0, null), stats.receive())
                db.withWriteTransaction {
                    db.bookShelfDao().insert(BookShelfEntity(noteUrl = "孤儿", finalDate = 2))
                    for (name in listOf("乙", "甲")) {
                        db.bookShelfDao().insert(BookShelfEntity(noteUrl = name, finalDate = 1))
                        db.bookInfoDao().insert(BookInfoEntity(noteUrl = name, name = name))
                    }
                }
                assertEquals(ShelfStats(2, "乙"), stats.receive())
                assertEquals(listOf("乙", "甲"), repository.observeBookShelf().first().map { it.bookInfo?.name })
                assertEquals(setOf("甲", "乙"), repository.observeShelfUrls().first())
                repository.saveProgress(checkNotNull(repository.getBookByUrl("甲")))
                assertEquals(ShelfStats(2, "甲"), stats.receive())
                assertEquals(listOf("甲", "乙"), repository.getShelfSummaries().map { it.name })
            }
        } finally {
            stats.cancel()
        }
    }

    @Test
    fun `只为目录未变且能唯一匹配的本地原件恢复进度`() = runBlocking {
        val shelf = db.bookShelfDao()
        val row = BookShelfEntity(noteUrl = NOTE_URL, tag = BookShelfEntity.LOCAL_TAG, bookFormat = "TXT", entryId = "id")
        shelf.insert(row)
        assertEquals(0, shelf.bindOriginal(NOTE_URL, row.entryId, "TXT", 1, "摘要"))
        db.chapterListDao().insertAll(listOf(chapter(0).copy(tag = row.tag)))
        assertEquals(1, shelf.bindOriginal(NOTE_URL, row.entryId, "TXT", 1, "摘要"))

        val another = row.copy(noteUrl = "other", entryId = "other", originalSha256 = "摘要")
        shelf.insert(another.copy(bookFormat = "EPUB"))
        assertEquals(NOTE_URL, repository.findOriginalUrl("TXT", "摘要"))
        shelf.insert(another)
        assertNull(repository.findOriginalUrl("TXT", "摘要"))
    }

    private suspend fun seedLocal(vararg indices: Int) = repository.addToShelf(
        BookShelfEntity(
            noteUrl = NOTE_URL, tag = SOURCE,
            bookInfo = BookInfoEntity(noteUrl = NOTE_URL, name = "斗破苍穹"),
            chapterList = indices.map { chapter(it) },
        )
    )

    @Test
    fun `移除暂停的书后同址重加不继承旧队列和暂停状态`() = runBlocking {
        val original = seedLocal(0)
        db.downloadChapterDao().insert(task())
        db.downloadChapterDao().pause(PausedBookEntity(NOTE_URL))

        repository.removeFromShelf(original)
        seedLocal(0)

        assertTrue(db.downloadChapterDao().getByNoteUrl(NOTE_URL).isEmpty())
        assertTrue(db.downloadChapterDao().pausedBooks().isEmpty())
    }

    @Test
    fun `丢失元数据的条目清除后重加 不会下载旧任务`() = runBlocking {
        seedLocal(0)
        db.downloadChapterDao().insert(task())
        db.bookInfoDao().deleteByUrl(NOTE_URL)
        assertTrue(repository.getShelfSummaries().isEmpty())

        seedLocal(0)
        assertEquals(null, db.downloadChapterDao().nextTask())
    }

    private fun task() = DownloadChapterEntity(
        noteUrl = NOTE_URL, tag = SOURCE, durChapterIndex = 0, durChapterUrl = chapter(0).contentRef,
    )

    private fun givenRemote(chapters: List<ChapterListEntity>) {
        val remote = BookShelfEntity(noteUrl = NOTE_URL, tag = SOURCE, chapterList = chapters)
        manager.putParser(SOURCE, RecordingBookParser(SOURCE, remote))
    }

    @Test
    fun `有缺章的目录重复追更只追加一次 保留原进度并能跳到新章`() = runBlocking {
        val entry = seedLocal(0, 1, 4, 5)
        repository.saveProgress(entry.copy(durChapter = 2))
        givenRemote(List(7, ::chapter))

        val first = repository.syncChaptersFromSource(entry, force = true) as ChapterSyncResult.Appended
        assertEquals(listOf(6), first.appended.map { it.durChapterIndex })
        assertEquals(ChapterSyncResult.UpToDate, repository.syncChaptersFromSource(entry, force = true))
        val current = storedBook()
        assertEquals(listOf(0, 1, 4, 5, 6), current.chapterList.map { it.durChapterIndex })
        assertEquals("第5章", repository.getShelfSummaries().single().readTo)

        repository.saveProgress(current.copy(durChapter = current.chapterList.lastIndex))
        val summary = repository.getShelfSummaries().single()
        assertEquals(5, summary.chapterCount)
        assertEquals("第7章", summary.readTo)
    }

    @Test
    fun `空目录补全后书架可以显示末章`() = runBlocking {
        val entry = seedLocal()
        givenRemote(List(3, ::chapter))
        repository.syncChaptersFromSource(entry, force = true)
        repository.saveProgress(storedBook().copy(durChapter = 2))
        assertEquals("第3章", repository.getShelfSummaries().single().readTo)
    }

    @Test
    fun `远端重复定位符不能覆盖已有章或插入部分新章`() = runBlocking {
        val entry = seedLocal(0, 1, 2)
        givenRemote(List(4, ::chapter) + chapter(2).copy(durChapterIndex = 4))
        val result = repository.syncChaptersFromSource(entry, force = true)
        assertTrue(result is ChapterSyncResult.Diverged)
        assertEquals(entry.chapterList, storedBook().chapterList)
    }
}
