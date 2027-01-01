package com.ebook.book.reader

import com.ebook.common.analyze.source.SourceBinding
import com.ebook.common.analyze.source.SourceExploreEntry
import com.ebook.common.analyze.source.SourceResolver
import com.ebook.common.testing.ViewModelRule
import com.ebook.db.entity.SearchBookEntity
import com.ebook.source.analyze.AggregateSearchEvent
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

class SourceSwitchViewModelTest {

    private companion object {
        const val SOURCE_A = "https://a.example"
        const val SOURCE_B = "https://b.example"
        const val SOURCE_C = "https://c.example"
        const val NAME = "斗破苍穹"
        const val AUTHOR = "天蚕土豆"
        const val NEW_URL = "https://b.example/book/99.html"
    }
    @get:Rule val viewModels = ViewModelRule()

    private fun viewModelWith(manager: ScriptedManager): SourceSwitchViewModel =
        SourceSwitchViewModel(manager).also(viewModels::track)

    @Test
    fun `未知作者不能让无关书目进入换源候选`() = runTest {
        val result = result(SOURCE_B, book("别的书", "佚名"), book(NAME, "佚名", NEW_URL))
        val vm = viewModelWith(ScriptedManager(mapOf(SOURCE_B to listOf(result))))

        vm.dispatch(SourceSwitchIntent.SearchCandidates(NAME, "佚名", SOURCE_A))
        advanceUntilIdle()

        assertEquals(listOf(NEW_URL), vm.uiState.value.candidates.map { it.book.noteUrl })
        assertEquals(CandidateMatch.SameTitle, vm.uiState.value.candidates.single().match)
    }

    @Test
    fun `缺书名时只用已知作者搜索并排除当前书源`() = runTest {
        val manager = ScriptedManager(
            scriptBySource = mapOf(
                SOURCE_A to listOf(started(SOURCE_A, "A 站")),
                SOURCE_B to listOf(started(SOURCE_B, "B 站"), result(SOURCE_B, book(NAME, AUTHOR, NEW_URL)), finished(SOURCE_B)),
            ),
        )
        val viewModel = viewModelWith(manager)

        viewModel.dispatch(SourceSwitchIntent.SearchCandidates("", AUTHOR, excludeSourceUrl = SOURCE_A))
        advanceUntilIdle()

        assertEquals(Request(AUTHOR, 1, setOf(SOURCE_A)), manager.requests.single())
        assertEquals(NEW_URL, viewModel.uiState.value.candidates.single().book.noteUrl)
    }

    @Test
    fun `候选按书名作者匹配程度排序，同档保留各站到达顺序`() = runTest {
        val exact = book("《 $NAME 　》", AUTHOR, "$SOURCE_B/1")
        val firstTitle = book(NAME, "乙", "$SOURCE_A/1")
        val secondTitle = book(NAME, "丙", "$SOURCE_C/1")
        val related = book("${NAME}全集", "甲", "$SOURCE_A/2")
        val authorOnly = book("别的书", AUTHOR, "$SOURCE_A/3")
        val manager = ScriptedManager(
            mapOf(
                SOURCE_A to listOf(result(SOURCE_A, authorOnly, related, firstTitle)),
                SOURCE_B to listOf(result(SOURCE_B, exact)),
                SOURCE_C to listOf(result(SOURCE_C, secondTitle)),
            ),
        )
        val vm = viewModelWith(manager)

        vm.dispatch(SourceSwitchIntent.SearchCandidates(NAME, AUTHOR, excludeSourceUrl = ""))
        advanceUntilIdle()

        assertEquals(
            listOf(
                SourceSwitchCandidate(exact, CandidateMatch.Exact),
                SourceSwitchCandidate(firstTitle, CandidateMatch.SameTitle),
                SourceSwitchCandidate(secondTitle, CandidateMatch.SameTitle),
                SourceSwitchCandidate(related, CandidateMatch.RelatedTitle),
                SourceSwitchCandidate(authorOnly, CandidateMatch.AuthorOnly),
            ),
            vm.uiState.value.candidates,
        )
    }

    @Test
    fun `同一地址只保留首个匹配结果，无关条目不占位`() = runTest {
        val matched = book(NAME, AUTHOR, NEW_URL)
        val manager = ScriptedManager(
            mapOf(
                SOURCE_A to listOf(result(SOURCE_A, book("无关", "乙", NEW_URL), matched)),
                SOURCE_B to listOf(result(SOURCE_B, book(NAME, "丙", NEW_URL))),
            ),
        )
        val vm = viewModelWith(manager)

        vm.dispatch(SourceSwitchIntent.SearchCandidates(NAME, AUTHOR, excludeSourceUrl = ""))
        advanceUntilIdle()

        assertEquals(matched, vm.uiState.value.candidates.single().book)
    }

    @Test
    fun `某一路中途消失时进度仍由 AllFinished 一次收满`(): Unit = runTest {
        val manager = ScriptedManager(
            scriptBySource = mapOf(
                SOURCE_A to listOf(started(SOURCE_A, "A 站"), result(SOURCE_A, book(NAME, AUTHOR, "https://a.example/1")), finished(SOURCE_A)),
                // 真实现里这一路协程被取消时（flatMapMerge 丢弃整路）连 SourceFinished 都不发
                SOURCE_B to listOf(started(SOURCE_B, "B 站")),
            ),
        )
        val viewModel = viewModelWith(manager)

        viewModel.dispatch(SourceSwitchIntent.SearchCandidates(NAME, AUTHOR, excludeSourceUrl = ""))
        advanceUntilIdle()

        val progress = viewModel.uiState.value.progress
        assertEquals("本轮参与的两条源都要登记进分母", 2, progress.total)
        assertEquals("收尾以 AllFinished 为准，不能数 Finished", 2, progress.finished)
        assertFalse("本轮已结束，进度不该还在跑", progress.isRunning)
        assertFalse("发起的搜索已结束，加载态必须收掉", viewModel.uiState.value.isSearching)
    }

    @Test
    fun `没有候选时也是正常收尾而不是错误态`(): Unit = runTest {
        val manager = ScriptedManager(
            scriptBySource = mapOf(
                SOURCE_A to listOf(started(SOURCE_A, "A 站"), result(SOURCE_A), finished(SOURCE_A)),
            ),
        )
        val viewModel = viewModelWith(manager)

        viewModel.dispatch(SourceSwitchIntent.SearchCandidates(NAME, AUTHOR, excludeSourceUrl = ""))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.candidates.isEmpty())
        assertNull(viewModel.uiState.value.searchFailure)
        assertEquals(1, viewModel.uiState.value.progress.finished)
        assertFalse(viewModel.uiState.value.isSearching)
    }

    @Test
    fun `重新找候选时旧请求关闭失败不污染本轮结果`() = runTest {
        var cancelled = false
        val manager = ScriptedManager(
            mapOf(SOURCE_B to listOf(result(SOURCE_B, book(NAME, AUTHOR, NEW_URL)))),
        ) { keyword ->
            if (keyword != NAME) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                    throw IOException("旧请求关闭失败")
                }
            }
        }
        val vm = viewModelWith(manager)
        vm.dispatch(SourceSwitchIntent.SearchCandidates("旧书", "", SOURCE_A))
        advanceUntilIdle()
        vm.dispatch(SourceSwitchIntent.SearchCandidates(NAME, AUTHOR, SOURCE_A))
        advanceUntilIdle()

        assertTrue(cancelled)
        assertEquals(NEW_URL, vm.uiState.value.candidates.single().book.noteUrl)
        assertNull(vm.uiState.value.searchFailure)
    }

    @Test
    fun `整条聚合流异常终止时收掉加载态并把失败留在状态里`(): Unit = runTest {
        val failure = IllegalStateException("书源清单查崩了")
        val manager = ScriptedManager(
            scriptBySource = mapOf(SOURCE_A to listOf(started(SOURCE_A, "A 站"))),
            beforeFinish = { throw failure },
        )
        val viewModel = viewModelWith(manager)

        viewModel.dispatch(SourceSwitchIntent.SearchCandidates(NAME, AUTHOR, excludeSourceUrl = ""))
        advanceUntilIdle()

        val progress = viewModel.uiState.value.progress
        assertFalse("流出问题也要收掉加载态，否则面板永远转圈", viewModel.uiState.value.isSearching)
        assertEquals("AllFinished 根本不会发出，进度仍要按已登记的源收满", progress.total, progress.finished)
        assertSame(
            "失败原因留在状态里供面板内联渲染",
            failure,
            viewModel.uiState.value.searchFailure,
        )
    }

    private fun book(name: String, author: String, noteUrl: String = "https://x/1", tag: String = SOURCE_B) =
        SearchBookEntity(noteUrl = noteUrl, name = name, author = author, tag = tag, origin = tag.substringAfter("//").substringBefore("/"))

    private fun started(url: String, name: String) = AggregateSearchEvent.SourceStarted(url, name)

    private fun result(url: String, vararg books: SearchBookEntity) =
        AggregateSearchEvent.SourceResult(url, books.toList())

    private fun finished(url: String) = AggregateSearchEvent.SourceFinished(url, hasMore = false)

    private data class Request(val keyword: String, val page: Int, val skip: Set<String>)

    private class ScriptedManager(
        private val scriptBySource: Map<String, List<AggregateSearchEvent>>,
        private val beforeFinish: suspend (String) -> Unit = {},
    ) : SourceResolver {
        val requests = mutableListOf<Request>()

        override fun searchAcross(
            keyword: String,
            page: Int,
            skipSourceUrls: Set<String>,
        ): Flow<AggregateSearchEvent> = flow {
            requests += Request(keyword, page, skipSourceUrls)
            scriptBySource.filterNot { it.key in skipSourceUrls }.forEach { (_, events) ->
                events.forEach { emit(it) }
            }
            beforeFinish(keyword)
            emit(AggregateSearchEvent.AllFinished)
        }

        override suspend fun resolveSource(sourceUrl: String): SourceBinding = error("只需搜索")
        override suspend fun getExploreEntries(sourceUrl: String): List<SourceExploreEntry> = error("只需搜索")
    }
}
