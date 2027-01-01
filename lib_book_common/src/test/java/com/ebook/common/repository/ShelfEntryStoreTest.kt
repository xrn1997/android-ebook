package com.ebook.common.repository

import com.ebook.common.store.WriteTransactionRunner
import com.ebook.db.entity.BookGroupEntity
import com.ebook.db.entity.BookInfoEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfEntryStoreTest {

    private class RecordingRunner : WriteTransactionRunner {
        var runs = 0
        var committed = false

        override suspend fun <R> run(block: suspend () -> R): R {
            runs++
            val result = block()
            committed = true
            return result
        }
    }

    private fun shelf(
        noteUrl: String,
        name: String = "斗破苍穹",
        chapters: Int = 2,
    ): BookShelfEntity = BookShelfEntity(noteUrl = noteUrl).apply {
        tag = "https://source.example"
        bookInfo = BookInfoEntity(name = name, author = "天蚕土豆")
        chapterList = (0 until chapters).map { i ->
            ChapterListEntity(contentRef = "$noteUrl/ch/$i", durChapterIndex = i)
        }
    }

    private fun store(
        daos: FakeDaos = FakeDaos(),
        runner: WriteTransactionRunner = RecordingRunner(),
        events: MutableSharedFlow<BookShelfEvent> = MutableSharedFlow(extraBufferCapacity = 8),
    ) = ShelfEntryStore(
        bookShelfDao = daos.shelf,
        bookInfoDao = daos.info,
        chapterListDao = daos.chapter,
        bookGroupDao = daos.group,
        downloads = daos.download,
        transactions = runner,
        events = events,
    )

    @Test
    fun `add 在同一笔写事务里写满四张表`() = runTest {
        val daos = FakeDaos()
        val runner = RecordingRunner()
        val entry = shelf("http://book")

        store(daos, runner).add(entry)

        assertEquals("整个条目只该提交一次", 1, runner.runs)
        assertEquals("http://book", daos.shelf.getBookByUrl("http://book")?.noteUrl)
        assertEquals("斗破苍穹", daos.info.getBookInfoByUrl("http://book")?.name)
        assertEquals(2, daos.chapter.getChaptersForBook("http://book").size)
        assertTrue(daos.chapter.getChaptersForBook("http://book").all { it.noteUrl == "http://book" })
        assertEquals(1, daos.group.storedValues().size)
        assertTrue(daos.group.storedValues().single().isPrimary)
    }

    @Test
    fun `add 在事务提交后才发 Added 事件`() = runTest {
        val daos = FakeDaos()
        val runner = RecordingRunner()
        val events = MutableSharedFlow<BookShelfEvent>(extraBufferCapacity = 8)
        val received = mutableListOf<BookShelfEvent>()
        val committedAtEvent = mutableListOf<Boolean>()
        // Unconfined：收集器在 emit 的同一调用栈里执行，才能取到「事件送达那一刻」的事务状态；
        // 默认调度器要等 add() 返回后才收集，committed 恒为 true，断言会假绿。
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            events.collect { event ->
                received += event
                committedAtEvent += runner.committed
            }
        }
        runCurrent()

        store(daos, runner, events).add(shelf("http://book"))
        runCurrent()

        assertEquals(1, received.size)
        assertTrue(received.single() is BookShelfEvent.Added)
        assertEquals("事件只能在事务正常返回之后发", listOf(true), committedAtEvent)
    }

    @Test
    fun `事务失败时不发 Added 事件`() = runTest {
        val daos = FakeDaos()
        val events = MutableSharedFlow<BookShelfEvent>(extraBufferCapacity = 8)
        val received = mutableListOf<BookShelfEvent>()
        backgroundScope.launch { events.toList(received) }
        runCurrent()
        val rollback = IllegalStateException("rollback")
        val failing = object : WriteTransactionRunner {
            override suspend fun <R> run(block: suspend () -> R): R {
                block()
                throw rollback
            }
        }

        val failure = try {
            store(daos, failing, events).add(shelf("http://book"))
            null
        } catch (e: IllegalStateException) {
            e
        }
        runCurrent()

        assertEquals(rollback.message, failure?.message)
        assertTrue("回滚的写不是事实，不得广播 Added", received.isEmpty())
    }

    @Test
    fun `replaceRows 在同一笔事务里删旧写新并吸收评论键`() = runTest {
        val daos = FakeDaos()
        val runner = RecordingRunner()
        val events = MutableSharedFlow<BookShelfEvent>(extraBufferCapacity = 8)
        val received = mutableListOf<BookShelfEvent>()
        val old = shelf("http://old")
        val new = shelf("http://new")
        val stored = store(daos, runner, events).add(old)
        daos.group.addSecondary(BookGroupEntity(commentKey = "secondary", noteUrl = old.noteUrl))
        backgroundScope.launch { events.toList(received) }
        runCurrent()

        val runsBefore = runner.runs
        store(daos, runner, events).replaceRows(new, stored)
        runCurrent()

        assertEquals("替换只该多一笔事务", runsBefore + 1, runner.runs)
        assertNull(daos.shelf.getBookByUrl(old.noteUrl))
        assertEquals("http://new", daos.shelf.getBookByUrl(new.noteUrl)?.noteUrl)
        assertTrue(daos.chapter.getChaptersForBook(old.noteUrl).isEmpty())
        assertEquals(2, daos.chapter.getChaptersForBook(new.noteUrl).size)
        assertTrue(
            "旧条目攒下的 secondary 键必须先搬到新条目",
            daos.group.getAllForNoteUrl(new.noteUrl).any { it.commentKey == "secondary" },
        )
        assertEquals(2, received.size)
        assertTrue(received.first() is BookShelfEvent.Removed)
        assertTrue(received.last() is BookShelfEvent.Added)
    }

    @Test
    fun `移除时清理整本书及其关联并发出一次移除事件`() = runTest {
        val daos = FakeDaos()
        val events = MutableSharedFlow<BookShelfEvent>(extraBufferCapacity = 8)
        val received = mutableListOf<BookShelfEvent>()
        val entry = shelf("http://book")
        val stored = store(daos, events = events).add(entry)
        backgroundScope.launch { events.toList(received) }
        runCurrent()

        store(daos, events = events).remove(stored)
        runCurrent()

        assertNull(daos.shelf.getBookByUrl(entry.noteUrl))
        assertNull(daos.info.getBookInfoByUrl(entry.noteUrl))
        assertTrue(daos.chapter.getChaptersForBook(entry.noteUrl).isEmpty())
        assertTrue(daos.group.getAllForNoteUrl(entry.noteUrl).isEmpty())
        assertTrue(received.single() is BookShelfEvent.Removed)
    }

    @Test
    fun `appendTailAndRemove 在同一笔事务里补章并删新条目`() = runTest {
        val daos = FakeDaos()
        val runner = RecordingRunner()
        val events = MutableSharedFlow<BookShelfEvent>(extraBufferCapacity = 8)
        val store = store(daos, runner, events)
        val old = store.add(shelf("http://old", chapters = 1).copy(
            tag = BookShelfEntity.LOCAL_TAG, originalSha256 = "e".repeat(64), durChapterPage = 3,
        ))
        val new = store.add(shelf("http://new", chapters = 2).copy(tag = BookShelfEntity.LOCAL_TAG))
        val received = mutableListOf<BookShelfEvent>()
        backgroundScope.launch { events.toList(received) }
        runCurrent()

        val tail = listOf(
            ChapterListEntity(
                noteUrl = old.noteUrl,
                durChapterIndex = 1,
                contentRef = "${old.noteUrl}/tail",
            )
        )
        val runsBefore = runner.runs
        store.appendTailAndRemove(old, new, tail)
        runCurrent()

        assertEquals("补章与删新条目只该多一笔事务", runsBefore + 1, runner.runs)
        assertNull(daos.shelf.getBookByUrl(old.noteUrl)?.originalSha256)
        assertEquals(3, daos.shelf.getBookByUrl(old.noteUrl)?.durChapterPage)
        assertEquals(2, daos.chapter.getChaptersForBook(old.noteUrl).size)
        assertNull(daos.shelf.getBookByUrl(new.noteUrl))
        assertTrue(received.single() is BookShelfEvent.Removed)
    }

    @Test
    fun `覆盖时替代书已被重新加入则保留旧书和评论关联`() = runTest {
        val daos = FakeDaos()
        val runner = RecordingRunner()
        val store = store(daos, runner)
        val target = store.add(shelf("http://target", chapters = 0))
        val source = store.add(shelf("http://source", chapters = 0))
        daos.group.addSecondary(BookGroupEntity(commentKey = "secondary", noteUrl = "http://source"))
        store.remove(target)
        store.add(target)

        val replacement = ImportReplacement(target, store.getBookMatch(target.noteUrl).primaryKey)
        assertTrue(runCatching { store.remove(source, replacement) }.isFailure)
        assertEquals(source.entryId, daos.shelf.getBookByUrl(source.noteUrl)?.entryId)
        assertTrue(daos.group.getAllForNoteUrl(source.noteUrl).any { it.commentKey == "secondary" })
        assertTrue(daos.group.getAllForNoteUrl(target.noteUrl).none { it.commentKey == "secondary" })
    }
}
