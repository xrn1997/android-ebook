package com.ebook.find.mvvm.viewmodel

import androidx.lifecycle.SavedStateHandle
import com.ebook.common.testing.ViewModelRule
import com.ebook.find.repository.LibraryDiskCache
import com.ebook.find.repository.SearchShelf
import com.ebook.db.entity.SearchBookEntity
import com.ebook.find.TestSourceResolver
import com.ebook.find.UnexpectedParser
import com.ebook.find.repository.BookSourceRepository
import com.ebook.source.analyze.BookParser
import com.xrn1997.common.mvi.Overlay
import java.io.IOException
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChoiceBookViewModelTest {
    @get:Rule val temp = TemporaryFolder()

    @get:Rule(order = 1) val viewModels = ViewModelRule()

    @Test
    fun `触底连发两下只向仓库发一笔加载更多请求`() = runTest {
        val parser = PagingKindParser()
        val viewModel = viewModelWith(parser)

        viewModel.dispatch(ChoiceBookIntent.Refresh)
        advanceUntilIdle()

        viewModel.dispatch(ChoiceBookIntent.LoadMore)
        viewModel.dispatch(ChoiceBookIntent.LoadMore)
        advanceUntilIdle()

        assertEquals(
            "第二下触底被分页闸门拦下：只该有一笔第 2 页请求在飞",
            listOf(KIND_URL to 1, KIND_URL to 2),
            parser.kindBookCalls,
        )
        assertEquals("去重后两页各 2 条、共 4 条", 4, viewModel.uiState.value.list.size)
    }

    @Test
    fun `分类页失败可重试，空页才结束分页`() = runTest {
        val parser = PagingKindParser().apply { failPage = 1 }
        val viewModel = viewModelWith(parser)
        viewModel.dispatch(ChoiceBookIntent.Refresh)
        advanceUntilIdle()
        assertEquals(Overlay.NetworkError, viewModel.uiState.value.overlay)
        parser.failPage = 2
        viewModel.dispatch(ChoiceBookIntent.Refresh)
        advanceUntilIdle()
        assertEquals(Overlay.None, viewModel.uiState.value.overlay)
        viewModel.dispatch(ChoiceBookIntent.LoadMore)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.refresh.loadMoreFailed)
        assertEquals(2, viewModel.uiState.value.list.size)

        parser.failPage = null
        viewModel.dispatch(ChoiceBookIntent.RetryLoadMore)
        advanceUntilIdle()
        assertEquals(4, viewModel.uiState.value.list.size)
        viewModel.dispatch(ChoiceBookIntent.LoadMore)
        advanceUntilIdle()
        assertEquals(listOf(1, 1, 2, 2, 3), parser.kindBookCalls.map { it.second })
        assertFalse(viewModel.uiState.value.refresh.hasMoreData)
        assertFalse(viewModel.uiState.value.refresh.loadMoreFailed)
    }

    private fun viewModelWith(parser: BookParser): ChoiceBookViewModel {
        val resolver = TestSourceResolver(mapOf(SOURCE_URL to parser))
        val repository = BookSourceRepository(
            sourceResolver = resolver,
            io = viewModels.dispatcher,
            libraryDiskCache = LibraryDiskCache(temp.newFolder()),
        )
        val shelf = TestShelfRepository()
        return ChoiceBookViewModel(
            bookSourceRepository = repository,
            shelf = SearchShelf(resolver, shelf),
            savedStateHandle = SavedStateHandle(
                mapOf("url" to KIND_URL, "source_url" to SOURCE_URL),
            ),
        ).also(viewModels::track)
    }
}

private const val SOURCE_URL = "https://source.example"
private const val KIND_URL = "/xuanhuan"

private class PagingKindParser : BookParser by UnexpectedParser {

    var failPage: Int? = null
    val kindBookCalls = mutableListOf<Pair<String, Int>>()

    override suspend fun getKindBook(url: String, page: Int): List<SearchBookEntity> {
        kindBookCalls += url to page
        if (page == failPage) throw IOException("断线")
        return when (page) {
            1 -> listOf(kindBook(1), kindBook(2))
            2 -> listOf(kindBook(3), kindBook(4))
            else -> emptyList()
        }
    }

    /** 两页书目互不重叠（noteUrl 各异），`mergeBookPage` 才不会把第 2 页判成「无新条目」 */
    private fun kindBook(index: Int) = SearchBookEntity(
        noteUrl = "https://source.example/book/$index.html",
        name = "书$index",
    )
}
