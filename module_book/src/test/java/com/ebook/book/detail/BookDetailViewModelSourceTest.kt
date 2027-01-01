package com.ebook.book.detail

import app.cash.turbine.test
import com.ebook.common.analyze.source.FakeBookSourceManager
import com.ebook.common.analyze.source.RecordingBookParser
import com.ebook.common.repository.BookRepository
import com.ebook.common.repository.ChapterSyncResult
import com.ebook.common.repository.ChapterTocSync
import com.ebook.common.repository.DirectTransactionRunner
import com.ebook.common.repository.FakeDaos
import com.ebook.common.repository.ShelfRepository
import com.ebook.common.store.BookStore
import com.ebook.common.store.ChapterContentCache
import com.ebook.common.testing.ViewModelRule
import com.ebook.db.entity.BookInfoEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.source.analyze.BookSourceNotFoundException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class BookDetailViewModelSourceTest {
    @get:Rule val root = TemporaryFolder()
    @get:Rule(order = 1) val viewModels = ViewModelRule()
    private val sources = FakeBookSourceManager()
    private lateinit var repository: BookRepository
    private val model by lazy { BookDetailViewModel(repository, sources, repository).also(viewModels::track) }

    @Before
    fun setUp() {
        val db = FakeDaos()
        repository = BookRepository(
            db.shelf, db.info, db.chapter, db.group, db.download, emptyMap(),
            sources, BookStore(root.root), ChapterContentCache(), DirectTransactionRunner,
        )
    }

    private fun book(tag: String, count: Int) = BookShelfEntity(
        noteUrl = "book", tag = tag,
        bookInfo = BookInfoEntity(name = "书名", author = "作者", tag = tag),
        chapterList = List(count) { i ->
            ChapterListEntity("book", i, "chapter/$i", "$tag 第$i 章", tag)
        },
    )

    private suspend fun search(tag: String): BookDetailUiState {
        model.dispatch(BookDetailIntent.InitFromSearch(SearchBookEntity(noteUrl = "book", tag = tag)))
        return model.uiState.first { !it.loading && (it.loadError || it.bookShelf != null) }
    }

    @Test
    fun `书架首读失败后可重试打开`() = runTest {
        val stored = repository.addToShelf(book("A", 2))
        var fail = true
        val model = BookDetailViewModel(object : ShelfRepository by repository {
            override suspend fun getBookWithDetails(noteUrl: String): BookShelfEntity {
                if (fail) throw IOException("首次读取失败")
                return stored
            }
        }, sources, repository).also(viewModels::track)
        model.dispatch(BookDetailIntent.InitFromBookShelf(stored.entryId))
        val error = model.uiState.first { it.loadError }
        assertTrue(!error.loading)

        fail = false
        model.dispatch(BookDetailIntent.RetryLoad)
        assertEquals(stored, model.uiState.first { !it.loading && !it.loadError }.bookShelf)
    }

    @Test
    fun `追更尚未返回时已有本地目录可以继续阅读和管理`() = runTest {
        val stored = repository.addToShelf(book("A", 2))
        val started = CompletableDeferred<Unit>()
        val model = BookDetailViewModel(repository, sources, object : ChapterTocSync by repository {
            override suspend fun syncChaptersFromSource(bookShelf: BookShelfEntity, force: Boolean): ChapterSyncResult {
                started.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
        }).also(viewModels::track)
        model.dispatch(BookDetailIntent.InitFromBookShelf(stored.entryId))
        started.await()
        val state = model.uiState.value
        assertEquals(stored, state.bookShelf)
        assertTrue(state.canRead)
        assertEquals(stored, state.editableBook)
    }

    @Test
    fun `详情读取期间同址重新入架时关闭旧入口`() = runTest {
        val old = repository.addToShelf(book("A", 1))
        val model = BookDetailViewModel(object : ShelfRepository by repository {
            override suspend fun getBookWithDetails(noteUrl: String) = book("A", 2).copy(entryId = "new")
        }, sources, repository).also(viewModels::track)

        model.dispatch(BookDetailIntent.InitFromBookShelf(old.entryId))
        assertEquals(BookDetailEffect.Finish, model.uiEffect.first())
    }

    @Test
    fun `搜索详情在同地址新版本入架时忽略迟到的初读结果`() = runTest {
        val pending = CompletableDeferred<BookShelfEntity>()
        val model = BookDetailViewModel(object : ShelfRepository by repository {
            override suspend fun getBookWithDetails(noteUrl: String) = pending.await()
        }, sources, repository).also(viewModels::track)
        val entry = BookDetailIntent.InitFromSearch(SearchBookEntity(noteUrl = "book", tag = "A"))
        model.dispatch(entry)
        runCurrent()
        val current = repository.addToShelf(book("B", 2))
        model.uiState.first { it.bookShelf == current }
        pending.complete(book("A", 1).copy(entryId = "old"))
        runCurrent()
        assertEquals(current, model.uiState.value.bookShelf)
        model.dispatch(entry)
        runCurrent()
        assertEquals(current, model.uiState.value.bookShelf)
    }

    @Test
    fun `同源重开仅追加新章并保留校准和阅读锚点`() = runTest {
        repository.addToShelf(book("A", 2).copy(durChapter = 1, progressRef = "chapter/1", progressOffset = 8))
        repository.updateMatchMeta(repository.getBookMatch("book"), "校准名", "校准作者")
        val remote = book("A", 3)
        remote.chapterList.first().durChapterName = "远端改名"
        sources.putParser("A", RecordingBookParser("A", remote))

        model.uiEffect.test {
            search("A")
            assertEquals(BookDetailEffect.ShowNotice(BookDetailNotice.ChaptersAppended(1)), awaitItem())
            val state = model.uiState.value
            assertTrue(state.inBookShelf)
            val stored = checkNotNull(state.bookShelf)
            assertEquals("校准名", stored.matchName)
            assertEquals("校准作者", stored.matchAuthor)
            assertEquals("chapter/1" to 8, stored.progressRef to stored.progressOffset)
            assertEquals(listOf("A 第0 章", "A 第1 章", "A 第2 章"), stored.chapterList.map { it.durChapterName })
        }
    }

    @Test
    fun `异源同地址按在架版本打开不拼接他源元数据与本地目录`() = runTest {
        val original = repository.addToShelf(book("A", 2))
        sources.putParser("B", RecordingBookParser("B", book("B", 4)))
        val state = search("B")
        assertTrue(state.inBookShelf)
        assertEquals(original, state.bookShelf)
        assertTrue(sources.parserForCalls.isEmpty())
    }

    @Test
    fun `未入架时按搜索结果绑定的书源打开`() = runTest {
        sources.putParser("A", RecordingBookParser("A", book("A", 1)))
        sources.putParser("B", RecordingBookParser("B", book("B", 2)))
        assertEquals(book("B", 2), search("B").bookShelf)
    }

    @Test
    fun `来源失效时停止加载并保留失败来源`() = runTest {
        model.uiEffect.test {
            assertTrue(search("B").loadError)
            val notice = (awaitItem() as BookDetailEffect.ShowNotice).notice
            val cause = (notice as BookDetailNotice.SourceInvalid).cause
            assertEquals("B", (cause as BookSourceNotFoundException).sourceUrl)
        }
    }
}
