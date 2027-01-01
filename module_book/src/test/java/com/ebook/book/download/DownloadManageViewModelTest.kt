package com.ebook.book.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ebook.common.repository.DirectTransactionRunner
import com.ebook.common.repository.FakeDaos
import com.ebook.common.store.BookStore
import com.ebook.common.store.WriteTransactionRunner
import com.ebook.common.testing.ViewModelRule
import com.ebook.db.dao.ActiveDownload
import com.ebook.db.dao.ChapterListDao
import com.ebook.db.dao.DownloadChapterDao
import com.ebook.db.dao.DownloadSlot
import com.ebook.db.dao.DownloadSummary
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterAddress
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.DownloadChapterEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadManageViewModelTest {
    @get:Rule val viewModels = ViewModelRule()

    @Test
    fun `连续进度中仍显示书目和活动章且最终追上最新进度`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = FakeDaos()
        var chapterCount = 4
        val tasks = List(3) { DownloadChapterEntity(id = it + 1L, noteUrl = "book", tag = "source", durChapterIndex = it) }
        var remaining = 4
        val queue = object : DownloadChapterDao by db.download {
            override suspend fun nextTask(): DownloadChapterEntity? = null
            override suspend fun summaries(activeId: Long?): List<DownloadSummary> {
                val active = tasks.find { it.id == activeId }?.let { ActiveDownload(it, it.durChapterIndex + 1) }
                return listOf(DownloadSummary("entry", "book", "书", "", "source", remaining, false, active))
            }
        }
        val catalog = object : ChapterListDao by db.chapter {
            override suspend fun addresses(noteUrl: String): List<ChapterAddress> {
                val snapshot = List(chapterCount) { ChapterAddress(it, "chapter/$it") }
                delay(1_500)
                return snapshot
            }
        }
        val repository = DownloadRepository(
            context, queue, db.shelf, catalog, BookStore(context.cacheDir), DirectTransactionRunner
        )
        val model = DownloadManageViewModel(context, repository).also(viewModels::track)
        model.onPageAttached()
        val firstBook = async { model.uiState.first { it.groups.isNotEmpty() }.groups.single() }
        for (task in tasks) {
            advanceTimeBy(1_000)
            remaining--
            chapterCount++
            repository.tryEmitState(DownloadState.Progress(task))
        }
        val first = firstBook.await()
        assertTrue(first.activeChapter != null)
        val latest = model.uiState.first { it.groups.singleOrNull()?.totalChapters == chapterCount }.groups.single()
        assertTrue(first.totalChapters < latest.totalChapters)
        assertEquals(3, latest.activeChapter?.number)
        assertEquals(remaining, latest.remaining)
    }

    @Test
    fun `下载选章按入架身份打开长地址书籍 同址重加后旧入口失效`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = FakeDaos()
        val book = BookShelfEntity(entryId = "old", noteUrl = "书".repeat(600_000), tag = "source")
        db.shelf.insert(book)
        var replace = false
        val queue = object : DownloadChapterDao by db.download {
            override suspend fun getByNoteUrl(noteUrl: String): List<DownloadChapterEntity> {
                if (replace) db.shelf.insert(book.copy(entryId = "new"))
                return db.download.getByNoteUrl(noteUrl)
            }
        }
        val repository = DownloadRepository(
            context, queue, db.shelf, db.chapter, BookStore(context.cacheDir), DirectTransactionRunner
        )
        val model = DownloadManageViewModel(context, repository).also(viewModels::track)

        model.dispatch(DownloadManageIntent.OpenBook(book.entryId))
        val ready = model.uiState.first { it.bookSheet is BookSelectionState.Ready }.bookSheet as BookSelectionState.Ready
        assertEquals(book.noteUrl, ready.selection.book.noteUrl)

        replace = true
        model.dispatch(DownloadManageIntent.OpenBook(book.entryId))
        val after = model.uiState.first { it.bookSheet != BookSelectionState.Loading }
        assertTrue(after.bookSheet == BookSelectionState.Absent)
    }

    @Test
    fun `等待通知权限时队列变化只能缩小已确认的五百章范围`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = FakeDaos()
        db.shelf.insert(BookShelfEntity(entryId = "entry", noteUrl = "book", tag = "source"))
        db.chapter.insertAll(List(501) {
            ChapterListEntity(noteUrl = "book", durChapterIndex = it * 2, contentRef = "c$it", tag = "source")
        })
        val submitted = CompletableDeferred<List<String>>()
        val queue = object : DownloadChapterDao by db.download {
            override suspend fun slots(noteUrl: String, entryId: String, urls: List<String>): List<DownloadSlot> {
                submitted.complete(urls)
                // 只观察提交范围，阻止实际写入和启动服务。
                return emptyList()
            }
        }
        val repository = DownloadRepository(
            context, queue, db.shelf, db.chapter, BookStore(context.cacheDir), DirectTransactionRunner
        )
        val model = DownloadManageViewModel(context, repository).also(viewModels::track)
        db.download.insert(DownloadChapterEntity(noteUrl = "book", tag = "source", durChapterIndex = 4))
        model.dispatch(DownloadManageIntent.OpenBook("entry"))
        val current = model.uiState.first { it.bookSheet is BookSelectionState.Ready }
        val selection = (current.bookSheet as BookSelectionState.Ready).selection
        // 点击时第二项仍在队列中。权限返回时第二项已完成，第三项刚入队。
        val expected = selection.copy(queuedIndices = setOf(2), paused = true)
        val selected = selection.chapters.indices.toSet()
        assertEquals(500, ChapterDownloadPlan(expected, selected).effectiveCount)
        model.dispatch(DownloadManageIntent.ConfirmDownload(expected, selected))

        assertEquals(selected.minus(setOf(1, 2)).map { "c$it" }, submitted.await())
    }

    @Test
    fun `暂停写入失败时将原因交给页面`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = FakeDaos()
        val failure = IOException("写入队列失败")
        val transactions = object : WriteTransactionRunner {
            override suspend fun <R> run(block: suspend () -> R): R = throw failure
        }
        val repository = DownloadRepository(
            context, db.download, db.shelf, db.chapter, BookStore(context.cacheDir), transactions
        )
        val model = DownloadManageViewModel(context, repository).also(viewModels::track)

        model.dispatch(DownloadManageIntent.PauseBook(DownloadBook("book", "source", "entry")))

        val notice = model.uiEffect.first() as DownloadCenterNotice.UpdateFailed
        assertTrue(generateSequence(notice.cause) { it.cause }.any { it === failure })
    }
}
