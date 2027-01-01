package com.ebook.book.download

import android.content.Context
import androidx.room3.Room
import androidx.test.core.app.ApplicationProvider
import com.ebook.common.di.TransactionModule
import com.ebook.common.store.WriteTransactionRunner
import com.ebook.db.AppDatabase
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.DownloadChapterEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadBatchTest {
    private lateinit var db: AppDatabase
    private lateinit var batch: DownloadBatch
    private val tasks get() = db.downloadChapterDao()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        batch = DownloadBatch(tasks, TransactionModule.provideWriteTransactionRunner(db))
    }

    @After
    fun close() = db.close()

    private fun target(book: String) = DownloadBook(book, "source", "id-$book")

    private fun task(book: String, index: Int) = DownloadChapterEntity(
        noteUrl = book, durChapterIndex = index, durChapterUrl = "chapter/$index", tag = "source",
    )

    private suspend fun seed(book: String, count: Int, time: Long = 0, step: Int = 1): List<DownloadChapterEntity> {
        db.bookShelfDao().insert(BookShelfEntity(noteUrl = book, tag = "source", entryId = target(book).entryId, finalDate = time))
        val indices = List(count) { it * step }
        db.chapterListDao().insertAll(indices.map { index ->
            ChapterListEntity(noteUrl = book, durChapterIndex = index, contentRef = "chapter/$index", tag = "source")
        })
        return indices.map { task(book, it) }
    }

    @Test
    fun `按书架顺序选首章 跳过暂停本地与孤儿任务`() = runBlocking {
        assertNull(tasks.nextTask())
        batch.addTasks(target("old"), seed("old", 1, time = 1))
        batch.addTasks(target("recent"), seed("recent", 4, time = 2).reversed())
        db.bookShelfDao().insert(BookShelfEntity(noteUrl = "local", tag = BookShelfEntity.LOCAL_TAG, finalDate = 3))
        tasks.insertAll(listOf(task("local", 0), task("ghost", 0)))
        assertEquals(setOf("id-old", "id-recent"), tasks.summaries(null).map { it.entryId }.toSet())
        assertEquals("recent", tasks.nextTask()?.noteUrl)
        assertEquals(0, tasks.nextTask()?.durChapterIndex)
        batch.pauseBook(target("recent"))
        assertEquals("old", tasks.nextTask()?.noteUrl)
        batch.pauseBook(target("old"))
        tasks.pause(com.ebook.db.entity.PausedBookEntity("ghost"))
        assertNull(tasks.nextTask())
        batch.deleteOrphans()
        assertEquals(5, tasks.count())
        assertEquals(setOf("recent", "old"), tasks.pausedBooks().toSet())
        batch.deleteTasksForBook(target("recent"))
        assertEquals(listOf("old"), tasks.pausedBooks())
        assertEquals(1, tasks.count())
    }

    @Test
    fun `下载列表按书统计，插队不改变活跃章，撤销重排不继承旧进度`() = runBlocking {
        val chapters = seed("a", 2, step = 2)
        batch.addTasks(target("a"), listOf(chapters.last()))
        val active = checkNotNull(tasks.nextTask())
        batch.addTasks(target("a"), listOf(chapters.first().copy(bookName = "甲")))
        batch.addTasks(target("b"), seed("b", 3))
        batch.pauseBook(target("b"))

        val books = tasks.summaries(active.id).associateBy { it.noteUrl }
        val a = books.getValue("a")
        val b = books.getValue("b")
        assertEquals("甲", a.bookName)
        assertEquals(2, a.remaining)
        assertEquals(active, a.active?.task)
        assertEquals(2, a.active?.number)
        assertEquals(3, b.remaining)
        assertTrue(b.paused)
        assertNull(b.active)

        batch.deleteTasksForBook(target("a"))
        batch.addTasks(target("a"), chapters)
        assertNull(tasks.summaries(active.id).single { it.noteUrl == "a" }.active)
    }

    @Test
    fun `跨书同址独立排队 强刷升级保留任务编号且旧下载不能替它出队`() = runBlocking {
        val chapters = seed("a", 1001)
        batch.addTasks(target("a"), chapters)
        batch.addTasks(target("b"), seed("b", 1))
        val first = tasks.getByNoteUrl("a").first()
        batch.addTasks(target("a"), listOf(first.copy(forceRefresh = true), first))
        batch.addTasks(target("a"), chapters)
        assertEquals(0, tasks.deleteIfCurrent(first.id, first.forceRefresh))
        val upgraded = tasks.getByNoteUrl("a").first()
        assertEquals(first.copy(forceRefresh = true), upgraded)
        assertFalse(tasks.getByNoteUrl("b").single().forceRefresh)
        assertEquals(1002, tasks.count())
        assertEquals(1, tasks.deleteIfCurrent(upgraded.id, upgraded.forceRefresh))
        assertEquals(1001, tasks.count())
    }

    @Test
    fun `同址同源重新入架后旧选章不会下发任务或恢复暂停`() = runBlocking {
        val selection = seed("book", 1)
        val original = checkNotNull(db.bookShelfDao().getBookByUrl("book"))
        db.bookShelfDao().insert(original.copy(entryId = "new"))
        val current = target("book").copy(entryId = "new")
        batch.addTasks(current, selection)
        batch.pauseBook(current)
        val result = runCatching { batch.addTasks(target("book"), selection.map { it.copy(forceRefresh = true) }) }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        batch.resumeBook(target("book"))
        batch.deleteTasksForBook(target("book"))
        assertFalse(tasks.getByNoteUrl("book").single().forceRefresh)
        assertEquals(listOf("book"), tasks.pausedBooks())
    }

    @Test
    fun `无效请求回滚整批并保留原暂停状态`() = runBlocking {
        val valid = seed("a", 901)
        val book = target("a")
        batch.addTasks(book, valid.take(1))
        batch.pauseBook(book)
        val bad = valid.last().copy(durChapterIndex = 12)
        val failure = runCatching { batch.addTasks(book, valid + bad) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(1, tasks.count())
        assertEquals(listOf("a"), tasks.pausedBooks())
        batch.addTasks(book, valid)
        assertEquals(valid.size, tasks.count())
        assertTrue(tasks.pausedBooks().isEmpty())
    }

    @Test
    fun `清空队列时晚到的任务不受影响`() = runBlocking {
        batch.addTasks(target("old"), seed("old", 1))
        batch.pauseBook(target("old"))
        val fresh = seed("fresh", 1)
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val runner = TransactionModule.provideWriteTransactionRunner(db)
        val gated = DownloadBatch(tasks, object : WriteTransactionRunner {
            override suspend fun <R> run(block: suspend () -> R): R {
                if (started.complete(Unit)) resume.await()
                return runner.run(block)
            }
        })
        val clear = launch { gated.clearAllTasks() }
        started.await()
        val add = launch(start = CoroutineStart.UNDISPATCHED) { gated.addTasks(target("fresh"), fresh) }
        resume.complete(Unit)
        clear.join()
        add.join()
        assertEquals("fresh", tasks.summaries(null).single().noteUrl)
        assertTrue(tasks.pausedBooks().isEmpty())
    }
}
