package com.ebook.find.mvvm.viewmodel

import app.cash.turbine.test
import com.ebook.api.entity.BookSourceRule
import com.ebook.common.analyze.source.SourceBinding
import com.ebook.common.analyze.source.SourceExploreEntry
import com.ebook.common.analyze.source.SourceResolver
import com.ebook.common.testing.ViewModelRule
import com.ebook.db.dao.SearchHistoryDao
import com.ebook.db.entity.BookInfoEntity
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.db.entity.SearchHistoryEntity
import com.ebook.db.entity.WebChapterEntity
import com.ebook.find.UnexpectedParser
import com.ebook.find.repository.SearchHistoryRepository
import com.ebook.find.repository.SearchShelf
import com.ebook.find.search.SearchProgress
import com.ebook.source.analyze.AggregateSearchEvent
import com.ebook.source.analyze.BookParser
import com.xrn1997.common.mvi.Overlay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

class SearchViewModelTest {

    @get:Rule val viewModels = ViewModelRule()

    private companion object {
        const val SOURCE_A = "https://a.example"
        const val SOURCE_B = "https://b.example"

        const val KEYWORD_OLD = "旧词"
        const val KEYWORD_NEW = "都市"

        /** 假 Manager 的启用源清单（URL 字典序即断言里的排序序） */
        val SOURCES = listOf(
            BookSourceRule(name = "A 站", url = SOURCE_A),
            BookSourceRule(name = "B 站", url = SOURCE_B),
        )

        fun urlOf(source: String, index: Int) = "$source/book/$index.html"

        fun bookAt(source: String, index: Int, name: String = "书$index") = SearchBookEntity(
            noteUrl = urlOf(source, index),
            name = name,
            author = "作者甲",
        )
    }

    // region 装配

    /** 一次聚合请求：VM 侧的每源游标与「不再请求已结束源」全靠它观测 */
    private data class Request(val keyword: String, val page: Int, val skip: Set<String>)

    /** 按站点依次发送聚合事件，允许在任一站返回前挂起请求。 */
    private class FakeAggregateManager(
        private val results: Map<String, Map<Int, List<SearchBookEntity>>>,
        var failures: Map<String, Exception> = emptyMap(),
        private val parsers: Map<String, BookParser> = emptyMap(),
        /**
         * 只发 [AggregateSearchEvent.SourceStarted] 就消失的源：模拟真实现里某一路协程被取消后
         * `flatMapMerge` 丢弃整路的形态（连 SourceFinished 都不发，故进度只能靠 AllFinished 收口）。
         */
        private val vanishUrls: Set<String> = emptySet(),
    ) : SourceResolver {
        val requests = mutableListOf<Request>()
        var beforeSource: suspend (keyword: String, source: String) -> Unit = { _, _ -> }
        var onSourceEmitted: (String) -> Unit = {}

        override fun searchAcross(
            keyword: String,
            page: Int,
            skipSourceUrls: Set<String>,
        ): Flow<AggregateSearchEvent> = flow {
            requests += Request(keyword, page, skipSourceUrls)
            SOURCES.filterNot { it.url in skipSourceUrls }.forEach { rule ->
                beforeSource(keyword, rule.url)
                emit(AggregateSearchEvent.SourceStarted(rule.url, rule.name))
                if (rule.url in vanishUrls) return@forEach // 整路被丢弃：后续一个事件都不发
                val failure = failures[rule.url]
                if (failure != null) {
                    emit(AggregateSearchEvent.SourceFailed(rule.url, failure))
                    emit(AggregateSearchEvent.SourceFinished(rule.url, hasMore = false))
                } else {
                    val books = results[rule.url]?.get(page).orEmpty()
                        .map { it.copy(tag = rule.url, origin = rule.name) }
                    emit(AggregateSearchEvent.SourceResult(rule.url, books))
                    emit(AggregateSearchEvent.SourceFinished(rule.url, books.isNotEmpty()))
                }
                onSourceEmitted(rule.url)
            }
            emit(AggregateSearchEvent.AllFinished)
        }

        override suspend fun resolveSource(sourceUrl: String): SourceBinding {
            if (sourceUrl == BookShelfEntity.LOCAL_TAG) return SourceBinding.Local
            if (sourceUrl.isBlank()) return SourceBinding.Missing(sourceUrl)
            return parsers[sourceUrl]?.let { SourceBinding.Found(it) }
                ?: SourceBinding.Missing(sourceUrl)
        }

        private fun unsupported(who: String): Nothing =
            throw UnsupportedOperationException("FakeAggregateManager 未实现 $who")

        /** 分类条目不属于搜索页路径；同一面内留一条会炸的兜底 */
        override suspend fun getExploreEntries(sourceUrl: String): List<SourceExploreEntry> =
            unsupported("getExploreEntries")
    }

    private class HistoryDao : SearchHistoryDao {
        private val rows = mutableListOf<SearchHistoryEntity>()

        override suspend fun getAll() = rows.toList()
        override suspend fun getByType(type: Int) = rows.filter { it.type == type }
        override suspend fun findByTypeAndContent(type: Int, content: String) =
            rows.find { it.type == type && it.content == content }

        override suspend fun insert(history: SearchHistoryEntity) {
            rows += history
        }

        override suspend fun clearByType(type: Int) {
            rows.removeAll { it.type == type }
        }

        override suspend fun clearAll() = rows.clear()
    }

    private class Parser(private val title: String?) : BookParser by UnexpectedParser {
        override suspend fun getBookInfo(bookShelf: BookShelfEntity) = bookShelf.apply {
            bookInfo = title?.let { BookInfoEntity(name = it, noteUrl = noteUrl) }
        }

        override suspend fun getChapterList(bookShelf: BookShelfEntity) =
            WebChapterEntity(data = bookShelf, next = false)
    }

    private fun viewModelWith(
        manager: FakeAggregateManager,
        shelf: TestShelfRepository = TestShelfRepository(),
    ) = SearchViewModel(
        searchHistoryRepository = SearchHistoryRepository(HistoryDao()),
        sourceResolver = manager,
        shelf = SearchShelf(manager, shelf),
    ).also(viewModels::track)

    // endregion

    @Test
    fun `两源返回同一 noteUrl 时结果只留一条`(): Unit = runTest {
        val shared = urlOf(SOURCE_A, 1)
        val manager = FakeAggregateManager(
            results = mapOf(
                SOURCE_A to mapOf(1 to listOf(bookAt(SOURCE_A, 1))),
                // B 站解出了同一个 noteUrl（站间互相抄书），去重该把它吃掉
                SOURCE_B to mapOf(1 to listOf(SearchBookEntity(noteUrl = shared, name = "同书"))),
            ),
        )
        val viewModel = viewModelWith(manager)

        viewModel.dispatch(SearchIntent.Search(KEYWORD_NEW))
        advanceUntilIdle()

        val books = viewModel.uiState.value.list
        assertEquals("同一 noteUrl 只留一条（列表以它作 item key，重复即崩）", 1, books.size)
        assertEquals(shared, books.single().noteUrl)
    }

    @Test
    fun `同名不同源的两条书都保留作为换源备选`(): Unit = runTest {
        val manager = FakeAggregateManager(
            results = mapOf(
                SOURCE_A to mapOf(1 to listOf(bookAt(SOURCE_A, 1, name = "都市之巅"))),
                SOURCE_B to mapOf(1 to listOf(bookAt(SOURCE_B, 1, name = "都市之巅"))),
            ),
        )
        val viewModel = viewModelWith(manager)

        viewModel.dispatch(SearchIntent.Search(KEYWORD_NEW))
        advanceUntilIdle()

        val books = viewModel.uiState.value.list
        assertEquals("书名作者相同但归属不同，故意不并成一条", 2, books.size)
        assertEquals(
            "两条各带自己的归属（tag=源 URL、origin=源名）",
            listOf(SOURCE_A to "A 站", SOURCE_B to "B 站"),
            books.map { it.tag to it.origin },
        )
    }

    @Test
    fun `加载更多只对未结束的源翻页且各源游标独立递增`(): Unit = runTest {
        val manager = FakeAggregateManager(
            results = mapOf(
                // A 站到第 2 页就没货了；B 站一路有
                SOURCE_A to mapOf(1 to listOf(bookAt(SOURCE_A, 1)), 2 to emptyList()),
                SOURCE_B to mapOf(
                    1 to listOf(bookAt(SOURCE_B, 1)),
                    2 to listOf(bookAt(SOURCE_B, 2)),
                    3 to listOf(bookAt(SOURCE_B, 3)),
                ),
            ),
        )
        val viewModel = viewModelWith(manager)

        viewModel.dispatch(SearchIntent.Search(KEYWORD_NEW))
        advanceUntilIdle()
        viewModel.dispatch(SearchIntent.LoadMore)
        advanceUntilIdle()
        viewModel.dispatch(SearchIntent.LoadMore)
        advanceUntilIdle()

        assertEquals(
            "第 3 轮起 A 站已被判到底，不再被请求",
            listOf(
                Request(KEYWORD_NEW, 1, emptySet()),
                Request(KEYWORD_NEW, 2, emptySet()),
                Request(KEYWORD_NEW, 3, setOf(SOURCE_A)),
            ),
            manager.requests,
        )
        // 第 1 轮 2 条 + 第 2 轮 B 的第 2 页 1 条 + 第 3 轮 B 的第 3 页 1 条
        assertEquals("结果按源各自翻页累计", 4, viewModel.uiState.value.list.size)
    }

    @Test
    fun `首轮搜索在途时加载更多不并起第二轮聚合`(): Unit = runTest {
        val gate = CompletableDeferred<Unit>()
        val manager = FakeAggregateManager(
            results = mapOf(
                SOURCE_A to mapOf(1 to listOf(bookAt(SOURCE_A, 1)), 2 to listOf(bookAt(SOURCE_A, 2))),
                SOURCE_B to mapOf(1 to listOf(bookAt(SOURCE_B, 1)), 2 to listOf(bookAt(SOURCE_B, 2))),
            ),
        )
        manager.beforeSource = { _, source -> if (source == SOURCE_B) gate.await() }
        val viewModel = viewModelWith(manager)

        viewModel.dispatch(SearchIntent.Search(KEYWORD_NEW))
        advanceUntilIdle()
        assertEquals(listOf(urlOf(SOURCE_A, 1)), viewModel.uiState.value.list.map { it.noteUrl })
        assertFalse(viewModel.uiState.value.canLoadMore)
        viewModel.dispatch(SearchIntent.LoadMore)
        advanceUntilIdle()

        assertEquals(listOf(Request(KEYWORD_NEW, 1, emptySet())), manager.requests)
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.canLoadMore)
        assertEquals(
            listOf(urlOf(SOURCE_A, 1), urlOf(SOURCE_B, 1)),
            viewModel.uiState.value.list.map { it.noteUrl },
        )
        assertEquals(SearchProgress(2, 2), viewModel.uiState.value.searchProgress)
    }

    @Test
    fun `追加页失败保留列表，自动触底暂停，手动重试成功后才能判到底`() = runTest {
        val manager = FakeAggregateManager(
            results = mapOf(
                SOURCE_A to mapOf(1 to listOf(bookAt(SOURCE_A, 1)), 2 to listOf(bookAt(SOURCE_A, 2))),
            ),
        )
        val viewModel = viewModelWith(manager)
        viewModel.dispatch(SearchIntent.Search(KEYWORD_NEW))
        advanceUntilIdle()
        manager.failures = mapOf(SOURCE_A to IllegalStateException("断线"))
        viewModel.dispatch(SearchIntent.LoadMore)
        advanceUntilIdle()
        with(viewModel.uiState.value) {
            assertEquals(listOf(urlOf(SOURCE_A, 1)), list.map { it.noteUrl })
            assertEquals(Overlay.None, overlay)
            assertTrue(refresh.hasMoreData && refresh.loadMoreFailed)
        }

        manager.failures = emptyMap()
        viewModel.dispatch(SearchIntent.LoadMore)
        advanceUntilIdle()
        assertEquals(2, manager.requests.size)
        viewModel.dispatch(SearchIntent.RetryLoadMore)
        advanceUntilIdle()
        assertEquals(Request(KEYWORD_NEW, 2, setOf(SOURCE_B)), manager.requests.drop(2).single())
        assertEquals(2, viewModel.uiState.value.list.size)

        viewModel.dispatch(SearchIntent.LoadMore)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.refresh.hasMoreData)
        assertFalse(viewModel.uiState.value.refresh.loadMoreFailed)
    }

    @Test
    fun `部分源追加失败时其他源继续翻页，耗尽后只重试失败源`() = runTest {
        val manager = FakeAggregateManager(
            results = SOURCES.associate { source ->
                source.url to (1..2).associateWith { listOf(bookAt(source.url, it)) }
            },
        )
        val viewModel = viewModelWith(manager)
        viewModel.dispatch(SearchIntent.Search(KEYWORD_NEW))
        advanceUntilIdle()
        manager.failures = mapOf(SOURCE_A to IllegalStateException("断线"))
        viewModel.dispatch(SearchIntent.LoadMore)
        advanceUntilIdle()
        assertEquals(3, viewModel.uiState.value.list.size)
        assertFalse(viewModel.uiState.value.refresh.loadMoreFailed)
        viewModel.dispatch(SearchIntent.LoadMore)
        advanceUntilIdle()
        assertEquals(Request(KEYWORD_NEW, 3, setOf(SOURCE_A)), manager.requests.last())
        assertTrue(viewModel.uiState.value.refresh.loadMoreFailed)

        manager.failures = emptyMap()
        viewModel.dispatch(SearchIntent.RetryLoadMore)
        advanceUntilIdle()
        assertEquals(Request(KEYWORD_NEW, 2, setOf(SOURCE_B)), manager.requests.last())
        assertEquals(4, viewModel.uiState.value.list.size)
    }

    @Test
    fun `加载更多失败后换词重搜会复位失败抑制并可继续触底`(): Unit = runTest {
        val manager = FakeAggregateManager(
            results = mapOf(
                SOURCE_A to mapOf(1 to listOf(bookAt(SOURCE_A, 1))),
                SOURCE_B to mapOf(1 to listOf(bookAt(SOURCE_B, 1))),
            ),
        )
        val viewModel = viewModelWith(manager)

        viewModel.dispatch(SearchIntent.Search(KEYWORD_OLD))
        advanceUntilIdle()
        assertTrue("首轮结果已回填", viewModel.uiState.value.list.size == 2)

        manager.failures = mapOf(
            SOURCE_A to IllegalStateException("A 站失败"),
            SOURCE_B to IllegalStateException("B 站失败"),
        )
        viewModel.dispatch(SearchIntent.LoadMore)
        advanceUntilIdle()
        assertTrue("加载更多整轮失败已收尾", viewModel.uiState.value.refresh.loadMoreFailed)

        manager.failures = emptyMap()
        viewModel.dispatch(SearchIntent.Search(KEYWORD_NEW))
        advanceUntilIdle()
        assertTrue("换词后的首轮已回填", viewModel.uiState.value.list.size == 2)

        assertFalse(
            "换词重搜必须复位上一轮的加载更多失败抑制（否则 footer 一直显示「加载失败」）",
            viewModel.uiState.value.refresh.loadMoreFailed,
        )

        val requestsBefore = manager.requests.size
        viewModel.dispatch(SearchIntent.LoadMore)
        advanceUntilIdle()
        assertTrue("触底请求已发出", manager.requests.size > requestsBefore)
        assertEquals("触底必须为新关键词翻页", KEYWORD_NEW, manager.requests.last().keyword)
    }

    @Test
    fun `某源整页都是重复条目时被判到底`(): Unit = runTest {
        val manager = FakeAggregateManager(
            results = mapOf(
                SOURCE_A to mapOf(
                    1 to listOf(bookAt(SOURCE_A, 1)),
                    // A 站第 2 页仍有新书，故它活到第 3 轮：只有第 3 轮真的发生，
                    // 「B 站已被跳过」这件事才可断言（两条源同时结束时 loadMore 会短路不发请求）
                    2 to listOf(bookAt(SOURCE_A, 2)),
                ),
                SOURCE_B to mapOf(
                    1 to listOf(bookAt(SOURCE_B, 1)),
                    // 第 2 页原样重复第 1 页的书目：越界页会以 HTTP 200 返回首页书目（软 404）
                    2 to listOf(bookAt(SOURCE_B, 1)),
                ),
            ),
        )
        val viewModel = viewModelWith(manager)

        viewModel.dispatch(SearchIntent.Search(KEYWORD_NEW))
        advanceUntilIdle()
        viewModel.dispatch(SearchIntent.LoadMore)
        advanceUntilIdle()
        viewModel.dispatch(SearchIntent.LoadMore)
        advanceUntilIdle()

        assertEquals(
            "重复页之后该源不再被请求（判到底不能只看空页）",
            listOf(
                Request(KEYWORD_NEW, 1, emptySet()),
                Request(KEYWORD_NEW, 2, emptySet()),
                Request(KEYWORD_NEW, 3, setOf(SOURCE_B)),
            ),
            manager.requests,
        )
        assertEquals(
            "B 站第 2 页的重复条目没被追加，A 站第 2 页的新条目照常进来",
            listOf(urlOf(SOURCE_A, 1), urlOf(SOURCE_B, 1), urlOf(SOURCE_A, 2)),
            viewModel.uiState.value.list.map { it.noteUrl },
        )
    }

    @Test
    fun `换词取消旧请求，关闭失败也不能打断新一轮或报错`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val manager = FakeAggregateManager(mapOf(SOURCE_A to mapOf(1 to listOf(bookAt(SOURCE_A, 1)))))
        var cancelled = false
        manager.beforeSource = { keyword, source ->
            if (keyword == KEYWORD_OLD && source == SOURCE_B) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                    throw IOException("旧请求关闭失败")
                }
            }
            if (keyword == KEYWORD_NEW) gate.await()
        }
        val vm = viewModelWith(manager)
        vm.uiEffect.test {
            vm.dispatch(SearchIntent.Search(KEYWORD_OLD))
            advanceUntilIdle()
            assertEquals(1, vm.uiState.value.list.size)

            vm.dispatch(SearchIntent.Search(KEYWORD_NEW))
            advanceUntilIdle()
            assertTrue(cancelled)
            assertTrue(vm.uiState.value.list.isEmpty())
            assertTrue(vm.uiState.value.refresh.isRefreshing)
            assertEquals(Overlay.Loading, vm.uiState.value.overlay)

            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf(urlOf(SOURCE_A, 1)), vm.uiState.value.list.map { it.noteUrl })
            assertEquals(SearchProgress(2, 2), vm.uiState.value.searchProgress)
            expectNoEvents()
        }
    }

    @Test
    fun `进度按本轮已结束的源递增并在新一轮清零`(): Unit = runTest {
        val manager = FakeAggregateManager(
            results = mapOf(
                // A 站第 1 页就没货：它第一轮即被判结束，于是第二轮只剩 B 站参与
                SOURCE_A to mapOf(1 to emptyList()),
                SOURCE_B to mapOf(1 to listOf(bookAt(SOURCE_B, 1))),
            ),
        )
        val viewModel = viewModelWith(manager)
        val seen = mutableListOf<SearchProgress>()
        manager.onSourceEmitted = { seen += viewModel.uiState.value.searchProgress }

        assertEquals("没搜过时不该有进度", SearchProgress(0, 0), viewModel.uiState.value.searchProgress)

        viewModel.dispatch(SearchIntent.Search(KEYWORD_NEW))
        advanceUntilIdle()

        assertEquals("两条源各结束时各观测一次", 2, seen.size)
        assertEquals("第一条源结束时：本轮只登记了一条源", SearchProgress(1, 1), seen[0])
        assertEquals(SearchProgress(2, 2), seen[1])
        assertEquals(SearchProgress(2, 2), viewModel.uiState.value.searchProgress)

        // 只让 B 站还能翻页的那一轮：分母随本轮参与的源数收敛，分子从 0 重走
        viewModel.dispatch(SearchIntent.LoadMore)
        advanceUntilIdle()

        assertEquals("第二轮只有 B 站参与，进度观测也只有一次", 3, seen.size)
        assertEquals(
            "上一轮的两个结束标记不许带进新一轮（否则进度直接落成 2/2）",
            SearchProgress(1, 1),
            seen[2],
        )
        assertEquals(SearchProgress(1, 1), viewModel.uiState.value.searchProgress)
    }

    @Test
    fun `某一路中途消失时进度仍随 AllFinished 收满`(): Unit = runTest {
        val manager = FakeAggregateManager(
            results = mapOf(
                SOURCE_A to mapOf(1 to listOf(bookAt(SOURCE_A, 1))),
                SOURCE_B to mapOf(1 to listOf(bookAt(SOURCE_B, 1))),
            ),
            // B 站这一路只登记了开始就消失（真实现里是被取消后 flatMapMerge 丢弃整路，
            // 连 SourceFinished 都不会发）：只数 Finished 的话进度会永远停在 1/2
            vanishUrls = setOf(SOURCE_B),
        )
        val viewModel = viewModelWith(manager)

        viewModel.dispatch(SearchIntent.Search(KEYWORD_NEW))
        advanceUntilIdle()

        assertEquals("消失的那一路不贡献任何结果", listOf(urlOf(SOURCE_A, 1)), viewModel.uiState.value.list.map { it.noteUrl })
        assertEquals(
            "本轮已结束就该把进度落定，否则「已收到 X/Y」永远差一格",
            SearchProgress(2, 2),
            viewModel.uiState.value.searchProgress,
        )
        assertFalse("进度落定后 UI 据此让进度行消失", viewModel.uiState.value.searchProgress.isRunning)
    }

    @Test
    fun `错误页重试从最后提交的关键词第一页重新搜索`(): Unit = runTest {
        val manager = FakeAggregateManager(
            results = mapOf(SOURCE_A to mapOf(1 to listOf(bookAt(SOURCE_A, 1)))),
            failures = mapOf(SOURCE_A to IllegalStateException(), SOURCE_B to IllegalStateException()),
        )
        val viewModel = viewModelWith(manager)
        viewModel.dispatch(SearchIntent.Search(KEYWORD_NEW))
        advanceUntilIdle()
        assertEquals(Overlay.NetworkError, viewModel.uiState.value.overlay)

        manager.failures = emptyMap()
        viewModel.dispatch(SearchIntent.Retry)
        advanceUntilIdle()
        assertEquals(List(2) { Request(KEYWORD_NEW, 1, emptySet()) }, manager.requests)
        assertEquals(Overlay.None, viewModel.uiState.value.overlay)
        assertEquals(1, viewModel.uiState.value.list.size)
    }

    @Test
    fun `全部书源都失败时进入错误态而不是停在空列表`(): Unit = runTest {
        val manager = FakeAggregateManager(
            results = emptyMap(),
            failures = mapOf(
                SOURCE_A to IllegalStateException("A 站挂了"),
                SOURCE_B to IllegalStateException("B 站挂了"),
            ),
        )
        val viewModel = viewModelWith(manager)

        viewModel.dispatch(SearchIntent.Search(KEYWORD_NEW))
        advanceUntilIdle()

        assertEquals("一条源都没成功，必须给错误态", Overlay.NetworkError, viewModel.uiState.value.overlay)
        assertTrue(viewModel.uiState.value.list.isEmpty())
        assertEquals(
            "失败的源同样计入进度：进度条不能永远差一格",
            SearchProgress(2, 2),
            viewModel.uiState.value.searchProgress,
        )
    }

    @Test
    fun `部分书源失败时照常展示已收到的结果`(): Unit = runTest {
        val manager = FakeAggregateManager(
            results = mapOf(SOURCE_B to mapOf(1 to listOf(bookAt(SOURCE_B, 1)))),
            failures = mapOf(SOURCE_A to IllegalStateException("A 站挂了")),
        )
        val viewModel = viewModelWith(manager)

        viewModel.dispatch(SearchIntent.Search(KEYWORD_NEW))
        advanceUntilIdle()

        assertEquals(
            "一个站点挂了不该把整页打成错误态",
            Overlay.None,
            viewModel.uiState.value.overlay,
        )
        assertEquals(listOf(urlOf(SOURCE_B, 1)), viewModel.uiState.value.list.map { it.noteUrl })
        assertEquals(SearchProgress(2, 2), viewModel.uiState.value.searchProgress)
    }

    @Test
    fun `加入书架保存所选结果所属书源的详情`() = runTest {
        val manager = FakeAggregateManager(
            results = mapOf(SOURCE_B to mapOf(1 to listOf(bookAt(SOURCE_B, 1)))),
            parsers = mapOf(SOURCE_A to Parser("另一版本"), SOURCE_B to Parser("所选版本")),
        )
        val shelf = TestShelfRepository()
        val vm = viewModelWith(manager, shelf)
        vm.dispatch(SearchIntent.Search(KEYWORD_NEW))
        advanceUntilIdle()
        val book = vm.uiState.value.list.single()
        vm.dispatch(SearchIntent.AddBookToShelf(book))
        advanceUntilIdle()

        val stored = shelf.books.value.single()
        assertEquals(SOURCE_B, stored.tag)
        assertEquals("所选版本", stored.bookInfo?.name)
        assertEquals(setOf(book.noteUrl), vm.uiState.value.shelfUrls)
        assertEquals(Overlay.None, vm.uiState.value.overlay)
    }

    @Test
    fun `先出搜索结果也能跟上迟到的书架状态和后续移除`() = runTest {
        val manager = FakeAggregateManager(results = mapOf(
            SOURCE_A to mapOf(1 to listOf(bookAt(SOURCE_A, 1))),
            SOURCE_B to mapOf(1 to listOf(bookAt(SOURCE_B, 1))),
        ))
        val shelf = TestShelfRepository()
        val vm = viewModelWith(manager, shelf)
        vm.dispatch(SearchIntent.Search(KEYWORD_NEW))
        advanceUntilIdle()
        val results = vm.uiState.value.list
        assertEquals(2, results.size)

        val selected = results.last().noteUrl
        shelf.books.value = listOf(BookShelfEntity(noteUrl = selected))
        advanceUntilIdle()
        assertEquals(setOf(selected), vm.uiState.value.shelfUrls)
        shelf.books.value = emptyList()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.shelfUrls.isEmpty())
        assertEquals(results, vm.uiState.value.list)
    }

    @Test
    fun `加书架的解析被取消后恢复操作，不提示失败`() = runTest {
        val started = CompletableDeferred<Unit>()
        val parser = object : BookParser by UnexpectedParser {
            override suspend fun getBookInfo(bookShelf: BookShelfEntity): BookShelfEntity {
                started.complete(Unit)
                throw CancellationException("已取消加载")
            }
        }
        val shelf = TestShelfRepository()
        val vm = viewModelWith(FakeAggregateManager(emptyMap(), parsers = mapOf(SOURCE_A to parser)), shelf)
        vm.uiEffect.test {
            vm.dispatch(SearchIntent.AddBookToShelf(bookAt(SOURCE_A, 1).copy(tag = SOURCE_A)))
            advanceUntilIdle()
            assertTrue(started.isCompleted)
            assertEquals(Overlay.None, vm.uiState.value.overlay)
            assertTrue(shelf.books.value.isEmpty())
            expectNoEvents()
        }
    }

    @Test
    fun `来源失效与解析缺失分别提示且都不产生半本书`() = runTest {
        val shelf = TestShelfRepository()
        val vm = viewModelWith(FakeAggregateManager(emptyMap(), parsers = mapOf(SOURCE_B to Parser(null))), shelf)
        vm.uiEffect.test {
            suspend fun add(source: String): FindNotice {
                vm.dispatch(SearchIntent.AddBookToShelf(bookAt(source, 1).copy(tag = source)))
                return (awaitItem() as SearchEffect.ShowNotice).notice
            }
            assertTrue(add(SOURCE_A) is FindNotice.SourceInvalid)
            assertTrue(add(SOURCE_B) is FindNotice.AddBookFailed)
        }
        assertTrue(shelf.books.value.isEmpty())
        assertEquals(Overlay.None, vm.uiState.value.overlay)
    }

    @Test
    fun `插入搜索历史后向页面发出全量历史`(): Unit = runTest {
        val viewModel = viewModelWith(FakeAggregateManager(results = emptyMap()))
        viewModel.dispatch(SearchIntent.InsertHistory(KEYWORD_NEW))

        val result = viewModel.uiState.first { it.historyList.isNotEmpty() }
        assertEquals(KEYWORD_NEW, result.historyList.single().content)
    }
}
