package com.ebook.book.download

import com.ebook.common.analyze.local.BookFormat
import com.ebook.common.analyze.local.BookLocation
import com.ebook.common.analyze.local.ChapterContent
import com.ebook.common.analyze.source.FakeBookSourceManager
import com.ebook.common.analyze.source.JsoupSourceReader
import com.ebook.common.store.BookStore
import com.ebook.db.entity.DownloadChapterEntity
import com.ebook.source.analyze.BookSourceNotFoundException
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadRunnerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun task(forceRefresh: Boolean = false) = DownloadChapterEntity(
        noteUrl = "book",
        durChapterIndex = 2,
        durChapterUrl = "https://source/ch/2",
        durChapterName = "第三章",
        tag = "https://source",
        bookName = "书",
        forceRefresh = forceRefresh,
    )

    private class Harness(
        var readable: Boolean = false,
        var content: () -> ChapterContent = { ChapterContent("章", listOf("正文")) },
        var keepRunning: () -> Boolean = { true },
        var failDeletes: Boolean = false,
        var current: Boolean = true,
    ) {
        var reads = 0
        var deletes = 0
        var forced = false
        var delays = 0

        val runner = DownloadRunner(
            hasReadableCopy = { _, _ -> readable },
            readChapter = { entry, _, _ ->
                forced = entry.forceRefresh
                reads++
                content()
            },
            isCurrent = { current },
            deleteTask = {
                deletes++
                if (failDeletes) throw IOException("db locked")
                current
            },
            retryDelay = { delays++ },
            maxAttempts = 3,
        )

        suspend fun run(task: DownloadChapterEntity): DownloadOutcome = runner.run(task, keepRunning)
    }

    @Test
    fun `任务检查返回时已删书，登记加载后不再查源或重建缓存`() = runTest {
        val store = BookStore(tmp.root)
        val sources = FakeBookSourceManager()
        val reader = JsoupSourceReader(store, sources)
        val task = task(forceRefresh = true)
        val location = BookLocation(task.noteUrl, BookFormat.NETWORK, task.tag)
        var checks = 0
        val runner = DownloadRunner(
            reader::readIfCurrent, reader::hasReadableCopy,
            isCurrent = {
                val beforeRemoval = checks++ == 0
                if (beforeRemoval) store.deleteBook(location)
                beforeRemoval
            },
            deleteTask = { error("旧任务不应出队") },
            retryDelay = {},
        )
        assertEquals(DownloadOutcome.Superseded, runner.run(task) { true })
        assertTrue(checks >= 2)
        assertTrue(sources.parserForCalls.isEmpty())
        assertTrue(!store.bookDir(location).exists())
    }

    @Test
    fun `离线时仅有可读副本的章节能完成普通下载或在强刷失败后报保留`() = runTest {
        val store = BookStore(tmp.root)
        val sources = FakeBookSourceManager()
        val reader = JsoupSourceReader(store, sources)
        val runner = DownloadRunner(
            reader::readIfCurrent, reader::hasReadableCopy, isCurrent = { true }, deleteTask = { true }, retryDelay = {},
        )
        val task = task()
        val location = BookLocation(task.noteUrl, BookFormat.NETWORK, task.tag)
        val file = store.chapterFile(location, task.durChapterIndex, task.durChapterUrl)
        file.parentFile!!.mkdirs()
        file.writeText("可读正文")
        assertEquals(DownloadOutcome.Completed, runner.run(task) { true })
        assertTrue("命中可读旧章无需查源", sources.parserForCalls.isEmpty())
        assertEquals(DownloadOutcome.KeptCached, runner.run(task(forceRefresh = true)) { true })
        assertEquals(3, sources.parserForCalls.size)
        for (invalid in listOf("\uFEFF".toByteArray(), byteArrayOf(0xc3.toByte()))) {
            file.writeBytes(invalid)
            assertEquals(DownloadOutcome.Skipped, runner.run(task) { true })
            assertEquals(DownloadOutcome.Skipped, runner.run(task(forceRefresh = true)) { true })
        }
    }

    @Test
    fun `重试中失去旧副本不能沿用开始时的命中结果`() = runTest {
        val h = Harness(readable = true)
        h.content = {
            if (h.reads == 3) h.readable = false
            throw IOException("断网")
        }
        assertEquals(DownloadOutcome.Skipped, h.run(task(forceRefresh = true)))
        assertEquals(3, h.reads)
        assertEquals(1, h.deletes)
    }

    @Test
    fun `空正文按失败重试到上限后出队并返回 Skipped`() = runTest {
        val h = Harness(content = { ChapterContent("章", emptyList()) })

        val outcome = h.run(task())

        assertEquals(DownloadOutcome.Skipped, outcome)
        assertEquals("重试上限 3 次", 3, h.reads)
        assertEquals("三次尝试之间等两次", 2, h.delays)
        assertEquals("失败耗尽必须出队", 1, h.deletes)
    }

    @Test
    fun `暂停中断重试时不出队并返回 Paused`() = runTest {
        var keepRunning = true
        val h = Harness(
            content = {
                keepRunning = false
                throw IOException("网络中断")
            },
            keepRunning = { keepRunning },
        )

        val outcome = h.run(task())

        assertEquals(DownloadOutcome.Paused, outcome)
        assertEquals(1, h.reads)
        assertEquals("暂停不是失败耗尽，不得出队", 0, h.deletes)
    }

    @Test
    fun `已有章仍按强刷请求取文并在成功后出队`() = runTest {
        val h = Harness(readable = true)

        val outcome = h.run(task(forceRefresh = true))

        assertEquals(DownloadOutcome.Completed, outcome)
        assertTrue(h.forced)
        assertEquals(1, h.deletes)
    }

    @Test
    fun `强刷只收到空白时保留离线副本并说明刷新失败`() = runTest {
        val h = Harness(readable = true, content = { ChapterContent("章", emptyList()) })

        assertEquals(DownloadOutcome.KeptCached, h.run(task(forceRefresh = true)))
        assertEquals(1, h.deletes)
    }

    @Test
    fun `抓取完成时已暂停不移除队列记录`() = runTest {
        var active = true
        val h = Harness(content = {
            active = false
            ChapterContent("章", listOf("正文"))
        }, keepRunning = { active })
        assertEquals(DownloadOutcome.Paused, h.run(task()))
        assertEquals(0, h.deletes)
    }

    @Test
    fun `重试前已撤销的任务不会再写文件或删除新任务`() = runTest {
        val h = Harness()
        h.content = {
            h.current = false
            throw BookSourceNotFoundException("https://source")
        }
        assertEquals(DownloadOutcome.Superseded, h.run(task()))
        assertEquals(1, h.reads)
        assertEquals(0, h.deletes)
    }

    @Test
    fun `下载中取消的任务即使拿到正文也不计为完成`() = runTest {
        val h = Harness()
        h.content = {
            h.current = false
            ChapterContent("章", listOf("正文"))
        }
        assertEquals(DownloadOutcome.Superseded, h.run(task()))
    }

    @Test
    fun `普通下载成功抓取后出队`() = runTest {
        val h = Harness()

        val outcome = h.run(task())

        assertEquals(DownloadOutcome.Completed, outcome)
        assertEquals(1, h.reads)
        assertEquals(1, h.deletes)
        assertTrue("普通抓取没有强刷语义", !h.forced)
    }

    @Test
    fun `成功抓取后出队失败停在暂停态且不重抓正文`() = runTest {
        val h = Harness(failDeletes = true)

        val outcome = h.run(task())

        assertEquals("出队失败不是「再抓一次」的信号", DownloadOutcome.Paused, outcome)
        assertEquals("正文已成功落盘，不得因出队失败重抓", 1, h.reads)
        assertEquals(1, h.deletes)
        assertEquals(0, h.delays)
    }
}
