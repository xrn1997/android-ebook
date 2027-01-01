package com.ebook.find.mvvm.viewmodel

import com.ebook.api.entity.BookSourceRule
import com.ebook.api.entity.FindRule
import com.ebook.api.entity.KindItem
import com.ebook.api.entity.SourceFormat
import com.ebook.api.entity.SourceDefinition
import com.ebook.common.analyze.source.BookSourceItem
import com.ebook.common.testing.ViewModelRule
import com.ebook.find.repository.LibraryDiskCache
import com.ebook.common.analyze.source.SourceAdmin
import com.ebook.common.analyze.source.SourceBinding
import com.ebook.common.analyze.source.SourceCatalog
import com.ebook.common.analyze.source.SourceExploreEntry
import com.ebook.common.analyze.source.SourceImportCondition
import com.ebook.common.analyze.source.SourceResolver
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.LibraryEntity
import com.ebook.db.entity.LibraryKindBookListEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.find.UnexpectedParser
import com.ebook.find.entity.BookType
import com.ebook.find.repository.BookSourceRepository
import com.ebook.source.analyze.BookParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryViewModelTest {

    @get:Rule
    val temp = TemporaryFolder()

    @get:Rule(order = 1) val viewModels = ViewModelRule()

    private companion object {
        const val URL_A = "https://a.example"
        const val URL_B = "https://b.example"
        const val URL_C = "https://c.example"
        const val URL_SCRIPT = "https://script.example"

        fun ruleA(enabled: Boolean = true) = BookSourceRule(
            name = "A 站",
            url = URL_A,
            enabled = enabled,
            ruleFind = FindRule(kinds = listOf(KindItem("玄幻", "/xuanhuan"), KindItem("都市", "/dushi"))),
        )

        fun ruleB(enabled: Boolean = true) = BookSourceRule(
            name = "B 站",
            url = URL_B,
            enabled = enabled,
            ruleFind = FindRule(kinds = listOf(KindItem("科幻", "/kehuan"))),
        )

        fun ruleC(enabled: Boolean = true) = BookSourceRule(
            name = "C 站",
            url = URL_C,
            enabled = enabled,
            ruleFind = FindRule(kinds = listOf(KindItem("历史", "/lishi"))),
        )

        fun item(rule: BookSourceRule) = BookSourceItem(rule = rule)

        fun scriptItem(name: String = "脚本站", url: String = URL_SCRIPT, enabled: Boolean = true) =
            BookSourceItem(
                rule = BookSourceRule(name = name, url = url, enabled = enabled),
                format = SourceFormat.SCRIPT,
            )

        fun libraryOf(sourceUrl: String) = LibraryEntity(
            listOf(
                LibraryKindBookListEntity(
                    kindName = "分类@$sourceUrl",
                    kindUrl = "$sourceUrl/kind",
                    books = listOf(SearchBookEntity(noteUrl = "$sourceUrl/book/1", name = "书@$sourceUrl")),
                )
            )
        )
    }

    private class FakeBookSourceManager(
        private val items: List<BookSourceItem>,
        private val defaultUrl: String?,
        private val parsers: Map<String, BookParser>,
    ) : SourceResolver, SourceCatalog, SourceAdmin {
        var switchFailure: Throwable? = null
        val parserForCalls = mutableListOf<String>()
        val exploreCalls = mutableListOf<String>()

        var failExploreOnce: String? = null

        private val defaultSource = MutableSharedFlow<SourceDefinition?>(replay = 1).apply {
            tryEmit(items.defaultDefinition(defaultUrl))
        }

        private fun List<BookSourceItem>.defaultDefinition(url: String?): SourceDefinition? {
            val item = firstOrNull { it.rule.url == url } ?: return null
            return when (item.format) {
                SourceFormat.NATIVE -> SourceDefinition.Native(item.rule)
                SourceFormat.SCRIPT -> SourceDefinition.Script(
                    rawJson = "{}",
                    name = item.rule.name,
                    url = item.rule.url,
                )
            }
        }

        override fun observeSources(): Flow<List<BookSourceItem>> = flowOf(items)

        override fun observeDefaultSource(): Flow<SourceDefinition?> = defaultSource

        override suspend fun setDefaultSource(url: String): Result<Unit> {
            switchFailure?.let { return Result.failure(it) }
            defaultSource.emit(items.defaultDefinition(url))
            return Result.success(Unit)
        }

        private val versions = mutableMapOf<String, String>()

        suspend fun replaceRule(rule: BookSourceRule) {
            versions[rule.url] = rule.name
            defaultSource.emit(SourceDefinition.Native(rule))
        }

        override suspend fun resolveSource(sourceUrl: String): SourceBinding {
            parserForCalls += sourceUrl
            if (sourceUrl == BookShelfEntity.LOCAL_TAG) return SourceBinding.Local
            if (sourceUrl.isBlank()) return SourceBinding.Missing(sourceUrl)
            return parsers[sourceUrl]?.let { SourceBinding.Found(it, versions[sourceUrl].orEmpty()) }
                ?: SourceBinding.Missing(sourceUrl)
        }

        override suspend fun getExploreEntries(sourceUrl: String): List<SourceExploreEntry> {
            exploreCalls += sourceUrl
            if (sourceUrl.isNotBlank() && sourceUrl == failExploreOnce) {
                failExploreOnce = null
                throw IllegalStateException("模拟分类入口读取失败: $sourceUrl")
            }
            if (sourceUrl.isBlank()) return emptyList()
            return items.firstOrNull { it.rule.url == sourceUrl }
                ?.rule?.ruleFind?.kinds?.map { SourceExploreEntry(it.title, it.url) }
                ?: emptyList()
        }

        private fun unsupported(who: String): Nothing =
            throw UnsupportedOperationException("FakeBookSourceManager 未实现 $who")

        override suspend fun getAllSources(): List<BookSourceRule> = unsupported("getAllSources")
        override suspend fun previewImport(source: SourceDefinition) = unsupported("previewImport")
        override suspend fun addSource(rule: BookSourceRule, condition: SourceImportCondition?) = unsupported("addSource")
        override suspend fun addScriptSource(rawJson: String, condition: SourceImportCondition?) = unsupported("addScriptSource")
        override suspend fun getDefinition(url: String): SourceDefinition? = unsupported("getDefinition")
        override suspend fun removeSource(url: String): Result<Unit> = unsupported("removeSource")
        override suspend fun setEnabled(url: String, enabled: Boolean) = unsupported("setEnabled")
        override fun searchAcross(keyword: String, page: Int, skipSourceUrls: Set<String>) =
            unsupported("searchAcross")
    }

    private class FakeLibraryParser(val sourceUrl: String) : BookParser by UnexpectedParser {
        val libraryCalls = mutableListOf<String>()

        private var gate: CompletableDeferred<Unit>? = null
        private var failNext = false
        private var emptyNext = false

        fun blockNextCall() {
            gate = CompletableDeferred()
        }

        fun release() {
            gate?.complete(Unit)
        }

        fun failNextCall() {
            failNext = true
        }

        fun emptyNextCall() {
            emptyNext = true
        }

        override suspend fun fetchLibraryData(): LibraryEntity {
            libraryCalls += sourceUrl
            if (failNext) {
                failNext = false
                throw IllegalStateException("模拟网络故障: $sourceUrl")
            }
            gate?.await()
            if (emptyNext) {
                emptyNext = false
                return LibraryEntity()
            }
            return libraryOf(sourceUrl)
        }
    }

    private class Fixture(
        val manager: FakeBookSourceManager,
        val viewModel: LibraryViewModel,
        val parsers: Map<String, FakeLibraryParser>,
    )

    private fun fixture(
        items: List<BookSourceItem>,
        defaultUrl: String?,
        brokenUrls: Set<String> = emptySet(),
        failExploreOnce: String? = null,
    ): Fixture {
        val parsers = items.filter { it.rule.url !in brokenUrls }
            .associate { it.rule.url to FakeLibraryParser(it.rule.url) }
        val manager = FakeBookSourceManager(items, defaultUrl, parsers)
        manager.failExploreOnce = failExploreOnce
        val repository = BookSourceRepository(
            manager,
            LibraryDiskCache(temp.newFolder()),
            io = viewModels.dispatcher,
        )
        val viewModel = LibraryViewModel(repository, sourceCatalog = manager, sourceAdmin = manager)
            .also(viewModels::track)
        return Fixture(manager, viewModel, parsers)
    }

    @Test
    fun `初始默认源到位后分类入口与书库都按该源给出`(): Unit = runTest {
        val f = fixture(listOf(item(ruleA())), defaultUrl = URL_A)

        advanceUntilIdle()
        assertTrue("A 源的书库已到手", f.viewModel.uiState.value.list.isNotEmpty())

        assertEquals(
            "分类入口来自默认源的 ruleFind.kinds",
            listOf(BookType("玄幻", "/xuanhuan"), BookType("都市", "/dushi")),
            f.viewModel.uiState.value.bookTypeList,
        )
        assertEquals(
            listOf("分类@$URL_A"),
            f.viewModel.uiState.value.list.map { it.kindName },
        )
        assertEquals("书库由 A 源的 parser 解析", listOf(URL_A), f.parsers.getValue(URL_A).libraryCalls)
        assertEquals(URL_A, f.viewModel.uiState.value.currentSource?.sourceUrl)
    }

    @Test
    fun `切换器清单只列启用中的源且只带规则`(): Unit = runTest {
        val f = fixture(
            items = listOf(item(ruleA()), item(ruleB(enabled = false)), item(ruleC())),
            defaultUrl = URL_A,
        )

        advanceUntilIdle()

        assertEquals(
            "禁用中的 B 站不进候选：切换器回答的是「我能切到哪个源」",
            listOf(URL_A, URL_C),
            f.viewModel.uiState.value.sources.map { it.url },
        )
        assertEquals(
            "切换器拿到的是纯规则，没有 format 那类管理面元数据（接口 KDoc 的分工）",
            listOf("A 站", "C 站"),
            f.viewModel.uiState.value.sources.map { it.name },
        )
    }

    @Test
    fun `脚本书源进切换器候选且能成为当前源`(): Unit = runTest {
        val f = fixture(
            items = listOf(item(ruleA()), scriptItem(), item(ruleC())),
            defaultUrl = URL_A,
        )
        advanceUntilIdle()

        assertEquals(
            "脚本行是合法候选：enabled 即进清单",
            listOf(URL_A, URL_SCRIPT, URL_C),
            f.viewModel.uiState.value.sources.map { it.url },
        )

        f.viewModel.dispatch(LibraryIntent.SwitchSource(URL_SCRIPT))
        advanceUntilIdle()
        assertTrue("脚本源的书库已回填", f.viewModel.uiState.value.list.map { it.kindName } == listOf("分类@$URL_SCRIPT"))

        assertEquals("页面档位是 Ready：脚本源坏了才进 BrokenSource", LibrarySourceState.Ready, f.viewModel.uiState.value.sourceState)
        assertEquals("换源即重拉：脚本源的 parser 被调", listOf(URL_SCRIPT), f.parsers.getValue(URL_SCRIPT).libraryCalls)
    }

    @Test
    fun `脚本源作默认源时页面 Ready 分类入口为空`(): Unit = runTest {
        val f = fixture(items = listOf(scriptItem()), defaultUrl = URL_SCRIPT)
        advanceUntilIdle()

        assertEquals(LibrarySourceState.Ready, f.viewModel.uiState.value.sourceState)
        assertTrue("脚本壳规则没有 kinds：分类入口空（该源若配 exploreUrl 由真实现经 getExploreEntries 给出）",
            f.viewModel.uiState.value.bookTypeList.isEmpty())
    }

    @Test
    fun `切源写入失败时保留当前书库并通知页面`() = runTest {
        val f = fixture(listOf(item(ruleA()), item(ruleB())), defaultUrl = URL_A)
        advanceUntilIdle()
        val displayed = f.viewModel.uiState.value.list
        val error = IllegalStateException("保存失败")
        f.manager.switchFailure = error

        f.viewModel.dispatch(LibraryIntent.SwitchSource(URL_B))

        assertEquals(error, f.viewModel.uiEffect.first().cause)
        assertEquals(URL_A, f.viewModel.uiState.value.currentSource?.sourceUrl)
        assertEquals(displayed, f.viewModel.uiState.value.list)
    }

    @Test
    fun `切换书源即设为默认并按新源重拉书库`(): Unit = runTest {
        val f = fixture(listOf(item(ruleA()), item(ruleB())), defaultUrl = URL_A)
        advanceUntilIdle()
        assertTrue("A 源的书库已到手", f.viewModel.uiState.value.list.isNotEmpty())

        f.viewModel.dispatch(LibraryIntent.SwitchSource(URL_B))
        advanceUntilIdle()

        assertEquals(
            "换源后列表里是 B 源的书目（清空 + 重拉，不留上一源的残留）",
            listOf("分类@$URL_B"),
            f.viewModel.uiState.value.list.map { it.kindName },
        )
        assertEquals(
            "A 源的 parser 只被首屏那一次用到",
            listOf(URL_A),
            f.parsers.getValue(URL_A).libraryCalls,
        )
        assertEquals(URL_B, f.viewModel.uiState.value.currentSource?.sourceUrl)
    }

    @Test
    fun `没有任何启用中的源时进引导态且不发请求`(): Unit = runTest {
        val f = fixture(
            items = listOf(item(ruleA(enabled = false)), item(ruleB(enabled = false))),
            defaultUrl = null,
        )

        advanceUntilIdle()

        assertTrue("无源时没有书库数据", f.viewModel.uiState.value.list.isEmpty())
        assertTrue("无源时没有分类入口", f.viewModel.uiState.value.bookTypeList.isEmpty())
        assertEquals("无源不是错误：currentSource 为 null，页面据此画引导态", null, f.viewModel.uiState.value.currentSource)
        assertEquals(
            "一条源都没有 = NoSource（页面那句是「请先启用或导入书源」）",
            LibrarySourceState.NoSource,
            f.viewModel.uiState.value.sourceState,
        )
        assertTrue(
            "一条请求都不该发：没有源可解析，发出去就是拿不相干的站去填页面",
            f.manager.parserForCalls.isEmpty() && f.manager.exploreCalls.isEmpty()
        )

        f.viewModel.dispatch(LibraryIntent.Refresh)
        advanceUntilIdle()
        assertTrue(f.manager.parserForCalls.isEmpty())
        assertTrue(f.viewModel.uiState.value.list.isEmpty())
    }

    @Test
    fun `有源但当前源解析不出时报失效源而不是无源`(): Unit = runTest {
        val f = fixture(
            items = listOf(item(ruleA()), item(ruleB())),
            defaultUrl = URL_A,
            brokenUrls = setOf(URL_A),
        )

        advanceUntilIdle()

        assertEquals(
            "有源且源坏了 ≠ 没源：两句话不同，动作也不同（换源/重导 vs 启用/导入）",
            LibrarySourceState.BrokenSource,
            f.viewModel.uiState.value.sourceState,
        )
        assertNotNull("默认源依然存在，这是 BrokenSource 与 NoSource 的分界", f.viewModel.uiState.value.currentSource)
        assertEquals(URL_A, f.manager.parserForCalls.last())
        assertTrue("该源解析不出，页面自然没有书目", f.viewModel.uiState.value.list.isEmpty())

        f.viewModel.dispatch(LibraryIntent.SwitchSource(URL_B))
        advanceUntilIdle()
        assertTrue("换到健康的 B 源后回到 Ready", f.viewModel.uiState.value.sourceState == LibrarySourceState.Ready)
        advanceUntilIdle()
        assertEquals(
            "B 源的数据照常渲染：A 源「已失效」这个结论不许带进新源那一屏",
            listOf("分类@$URL_B"),
            f.viewModel.uiState.value.list.map { it.kindName },
        )
    }

    @Test
    fun `两路事实合成档位时无源优先`(): Unit {
        assertEquals(LibrarySourceState.NoSource, librarySourceStateOf(null, sourceUnusable = false))
        assertEquals(LibrarySourceState.NoSource, librarySourceStateOf(null, sourceUnusable = true))
        assertEquals(LibrarySourceState.BrokenSource, librarySourceStateOf(SourceDefinition.Native(ruleA()), sourceUnusable = true))
        assertEquals(LibrarySourceState.Ready, librarySourceStateOf(SourceDefinition.Native(ruleA()), sourceUnusable = false))
    }

    @Test
    fun `首帧档位是 Unknown 而不是无源`(): Unit = runTest {
        val f = fixture(listOf(item(ruleA())), defaultUrl = URL_A)

        assertEquals(
            "Room 还没答复，此刻只能说「还不知道」，不能说「没有源」",
            LibrarySourceState.Unknown,
            f.viewModel.uiState.value.sourceState,
        )

        advanceUntilIdle()
        assertTrue("Room 的答复已落定", f.viewModel.uiState.value.sourceState == LibrarySourceState.Ready)
    }

    @Test
    fun `换源后分类入口跟着换成新源的那一套`(): Unit = runTest {
        val f = fixture(listOf(item(ruleA()), item(ruleB())), defaultUrl = URL_A)
        advanceUntilIdle()
        assertEquals(
            listOf(BookType("玄幻", "/xuanhuan"), BookType("都市", "/dushi")),
            f.viewModel.uiState.value.bookTypeList,
        )

        f.viewModel.dispatch(LibraryIntent.SwitchSource(URL_B))
        advanceUntilIdle()

        assertEquals(
            "分类胶囊与书库同源：A 源的分类 url 交给 B 源解析会拉回不相干的书目",
            listOf(BookType("科幻", "/kehuan")),
            f.viewModel.uiState.value.bookTypeList,
        )
    }

    @Test
    fun `分类入口一次读取失败后切源仍会重新计算`(): Unit = runTest {
        val f = fixture(
            items = listOf(item(ruleA()), item(ruleB())),
            defaultUrl = URL_A,
            failExploreOnce = URL_A,
        )
        advanceUntilIdle()
        assertTrue("前置条件：A 源的分类读取确实失败过一次", URL_A in f.manager.exploreCalls)
        assertTrue("失败后列表为空", f.viewModel.uiState.value.bookTypeList.isEmpty())

        f.viewModel.dispatch(LibraryIntent.SwitchSource(URL_B))
        advanceUntilIdle()
        assertTrue("切到 B 源后分类入口仍能重算", f.viewModel.uiState.value.bookTypeList == listOf(BookType("科幻", "/kehuan")))

        f.viewModel.dispatch(LibraryIntent.SwitchSource(URL_A))
        advanceUntilIdle()
        assertTrue("再切回 A 源时重新读取", f.viewModel.uiState.value.bookTypeList == listOf(BookType("玄幻", "/xuanhuan"), BookType("都市", "/dushi")))

    }

    @Test
    fun `默认源定义重复发射不打断正在进行的强制刷新`(): Unit = runTest {
        val f = fixture(listOf(item(ruleA())), defaultUrl = URL_A)
        val parser = f.parsers.getValue(URL_A)
        advanceUntilIdle()
        assertTrue("首屏已加载", f.viewModel.uiState.value.list.isNotEmpty())
        parser.blockNextCall()
        f.viewModel.dispatch(LibraryIntent.Refresh)
        advanceUntilIdle()

        f.manager.setDefaultSource(URL_A)
        advanceUntilIdle()
        assertTrue(f.viewModel.uiState.value.refresh.isRefreshing)
        parser.release()
        advanceUntilIdle()
        assertTrue("强制刷新结束", !f.viewModel.uiState.value.refresh.isRefreshing)
        assertEquals(listOf(URL_A, URL_A), parser.libraryCalls)
        assertEquals(listOf(URL_A), f.manager.exploreCalls)
    }

    @Test
    fun `同地址换规则时立即清掉旧书目，即使新请求未完成`() = runTest {
        val f = fixture(listOf(item(ruleA())), defaultUrl = URL_A)
        advanceUntilIdle()
        assertTrue(f.viewModel.uiState.value.list.isNotEmpty())

        val parser = f.parsers.getValue(URL_A)
        parser.blockNextCall()
        f.manager.replaceRule(ruleA().copy(name = "新规则"))
        advanceUntilIdle()
        assertTrue(f.viewModel.uiState.value.list.isEmpty())
        parser.release()
        advanceUntilIdle()
        assertTrue(f.viewModel.uiState.value.list.isNotEmpty())
    }

    @Test
    fun `同源下拉刷新保留列表而换源先清空`(): Unit = runTest {
        val f = fixture(listOf(item(ruleA()), item(ruleB())), defaultUrl = URL_A)
        advanceUntilIdle()
        assertTrue("A 源的书库已到手", f.viewModel.uiState.value.list.isNotEmpty())

        f.parsers.getValue(URL_A).blockNextCall()
        f.viewModel.dispatch(LibraryIntent.Refresh)
        advanceUntilIdle()
        assertTrue("刷新确实发出了请求", f.parsers.getValue(URL_A).libraryCalls.size == 2)

        assertEquals(
            "刷新中还是 A 源那一屏：每次下拉都闪一下空页，用户会以为书源被清空了",
            listOf("分类@$URL_A"),
            f.viewModel.uiState.value.list.map { it.kindName },
        )

        f.parsers.getValue(URL_A).release()
        advanceUntilIdle()

        f.parsers.getValue(URL_B).blockNextCall()
        f.viewModel.dispatch(LibraryIntent.SwitchSource(URL_B))
        advanceUntilIdle()
        assertTrue("B 源的请求已发出", f.parsers.getValue(URL_B).libraryCalls.isNotEmpty())

        assertTrue(
            "换源时先清空：留着 A 源的书目配上顶部的 B 源名，是「新书源名 + 旧书目」的错配画面",
            f.viewModel.uiState.value.list.isEmpty(),
        )

        f.parsers.getValue(URL_B).release()
        advanceUntilIdle()

        assertEquals(
            listOf("分类@$URL_B"),
            f.viewModel.uiState.value.list.map { it.kindName },
        )
    }

    @Test
    fun `换源后再切回已缓存的书源立即显示缓存书目且不再发请求`(): Unit = runTest {
        val f = fixture(listOf(item(ruleA()), item(ruleB())), defaultUrl = URL_A)
        advanceUntilIdle()
        assertTrue("A 源的书库已到手", f.viewModel.uiState.value.list.isNotEmpty())

        f.viewModel.dispatch(LibraryIntent.SwitchSource(URL_B))
        advanceUntilIdle()

        f.viewModel.dispatch(LibraryIntent.SwitchSource(URL_A))
        advanceUntilIdle()
        assertTrue("切回 A 后缓存书目秒显", f.viewModel.uiState.value.list.map { it.kindName } == listOf("分类@$URL_A"))

        assertEquals(
            "A 源的 parser 只被首屏那一次用到：切回时命中新鲜缓存，SWR 不发网络",
            listOf(URL_A),
            f.parsers.getValue(URL_A).libraryCalls,
        )
    }

    @Test
    fun `刷新期间网络失败时列表保留旧数据且不误报源失效`(): Unit = runTest {
        val f = fixture(listOf(item(ruleA())), defaultUrl = URL_A)
        advanceUntilIdle()
        assertTrue("A 源的书库已到手", f.viewModel.uiState.value.list.isNotEmpty())

        f.parsers.getValue(URL_A).failNextCall()
        f.viewModel.dispatch(LibraryIntent.Refresh)
        advanceUntilIdle()
        assertTrue("强刷那次请求已失败", f.parsers.getValue(URL_A).libraryCalls.size == 2)

        assertEquals(
            "刷新失败不清列表：用户仍看着上一屏，而不是突然空白",
            listOf("分类@$URL_A"),
            f.viewModel.uiState.value.list.map { it.kindName },
        )
        assertEquals(
            "网络故障不是书源失效：档位仍是 Ready，不许拿「换源/重导」吓用户",
            LibrarySourceState.Ready,
            f.viewModel.uiState.value.sourceState,
        )
    }

    @Test
    fun `同源刷新得到空书库时清空列表`(): Unit = runTest {
        val f = fixture(listOf(item(ruleA())), defaultUrl = URL_A)
        advanceUntilIdle()
        assertTrue("A 源的书库已到手", f.viewModel.uiState.value.list.isNotEmpty())

        f.parsers.getValue(URL_A).emptyNextCall()
        f.viewModel.dispatch(LibraryIntent.Refresh)

        advanceUntilIdle()
        assertTrue("空书库已清空列表", f.viewModel.uiState.value.list.isEmpty())
        assertEquals(LibrarySourceState.Ready, f.viewModel.uiState.value.sourceState)
    }
}
