package com.ebook.find.repository

import com.ebook.common.analyze.source.SourceExploreEntry
import com.ebook.db.entity.LibraryEntity
import com.ebook.db.entity.LibraryKindBookListEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.find.TestSourceResolver
import com.ebook.find.UnexpectedParser
import com.ebook.source.analyze.BookParser
import com.ebook.source.analyze.BookSourceNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BookSourceRepositoryLibraryCacheTest {
    @get:Rule val temp = TemporaryFolder()

    private companion object {
        const val SOURCE_A = "https://a.example"
        const val SOURCE_B = "https://b.example"
    }

    private fun libraryOf(marker: String): LibraryEntity {
        val book = SearchBookEntity(noteUrl = "$marker/book/1", name = marker, tag = marker)
        return LibraryEntity(listOf(LibraryKindBookListEntity(marker, "/kind", listOf(book))))
    }

    private class FakeParser : BookParser by UnexpectedParser {
        var result = LibraryEntity()
        var nextFetch: (suspend () -> LibraryEntity)? = null
        var calls = 0
            private set

        override suspend fun fetchLibraryData(): LibraryEntity {
            calls++
            val fetch = nextFetch
            nextFetch = null
            return fetch?.invoke() ?: result
        }
    }

    private inner class Fixture(url: String = SOURCE_A) {
        val parser = FakeParser()
        val sources = TestSourceResolver(mapOf(url to parser)) { listOf(SourceExploreEntry("分类", "/kind")) }
        val cache = LibraryDiskCache(temp.newFolder())
        val repository = BookSourceRepository(sources, cache)

        suspend fun open() = repository.getLibraryData(SOURCE_A, LibraryLoadPolicy.StaleWhileRevalidate).toList()

        suspend fun refresh() = repository.getLibraryData(SOURCE_A, LibraryLoadPolicy.ForceNetwork).toList()

        fun seedStale() = libraryOf("旧").also { cache.write(SOURCE_A, it, savedAtMillis = 1) }
    }

    @Test
    fun `同源先发的刷新晚到时不覆盖新一轮结果`() = runTest {
        val f = Fixture()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<LibraryEntity>()
        val parser = f.parser
        parser.nextFetch = {
            started.complete(Unit)
            release.await()
        }
        val old = async { f.refresh() }
        started.await()
        val latest = libraryOf("新")
        parser.result = latest
        try {
            f.refresh()
        } finally {
            release.complete(libraryOf("旧"))
        }
        old.await()
        assertEquals(latest.kindBooks, f.cache.read(SOURCE_A)?.data?.kindBooks)
    }

    @Test
    fun `同一地址更换规则后不能沿用仍新鲜的旧缓存`() = runTest {
        val f = Fixture()
        f.cache.write(SOURCE_A, libraryOf("旧"))
        f.sources.ruleVersion = "新规则"
        val latest = libraryOf("新")
        f.parser.result = latest

        val pages = f.open()
        assertEquals(latest.kindBooks, pages.single().kindBooks)
        assertEquals(latest.kindBooks, f.cache.read(SOURCE_A, "新规则")?.data?.kindBooks)
    }

    @Test
    fun `刷新返回前被删除或改写的源不能回写旧规则结果`() = runTest {
        for (newVersion in listOf(null, "新规则")) {
            val f = Fixture()
            f.parser.nextFetch = {
                f.sources.ruleVersion = newVersion
                libraryOf("已失效")
            }
            f.refresh()
            assertNull(f.cache.read(SOURCE_A))
        }
    }

    @Test
    fun `两源各自首次拉取 再次打开直接命中各自的缓存`() = runTest {
        val parsers = listOf(SOURCE_A, SOURCE_B).associateWith { url ->
            FakeParser().apply { result = libraryOf(url) }
        }
        val sources = TestSourceResolver(parsers) { listOf(SourceExploreEntry("分类", "/kind")) }
        val repository = BookSourceRepository(sources, LibraryDiskCache(temp.newFolder()))
        repeat(2) {
            for ((url, parser) in parsers) {
                val pages = repository.getLibraryData(url, LibraryLoadPolicy.StaleWhileRevalidate).toList()
                assertEquals(parser.result.kindBooks, pages.single().kindBooks)
                assertEquals(1, parser.calls)
            }
        }
    }

    @Test
    fun `缓存命中后只有确认无发现入口才清掉旧屏`() = runTest {
        val f = Fixture()
        val old = libraryOf("旧")
        f.cache.write(SOURCE_A, old)
        f.sources.entries = { error("入口暂时读不出来") }
        assertEquals(old.kindBooks, f.open().single().kindBooks)
        assertEquals(old.kindBooks, f.cache.read(SOURCE_A)?.data?.kindBooks)

        f.sources.entries = { emptyList() }
        assertNull(f.open().single().kindBooks)
        assertNull(f.cache.read(SOURCE_A))
        assertEquals(0, f.parser.calls)
    }

    @Test
    fun `缓存过期先发旧屏再用新结果覆盖`() = runTest {
        val f = Fixture()
        val old = f.seedStale()
        val fresh = libraryOf("新")
        f.parser.result = fresh

        assertEquals(listOf(old.kindBooks, fresh.kindBooks), f.open().map { it.kindBooks })
        assertEquals(fresh.kindBooks, f.cache.read(SOURCE_A)?.data?.kindBooks)
    }

    @Test
    fun `重抓失败保留过期缓存 但取消必须交还调用方`() = runTest {
        val f = Fixture()
        val old = f.seedStale()
        f.parser.nextFetch = { error("重抓失败") }
        assertEquals(old.kindBooks, f.open().single().kindBooks)
        assertEquals(old.kindBooks, f.cache.read(SOURCE_A)?.data?.kindBooks)

        val cancelled = CancellationException("已切换书源")
        f.parser.nextFetch = { throw cancelled }
        val thrown = runCatching { f.open() }.exceptionOrNull()
        assertEquals(cancelled.message, (thrown as CancellationException).message)
    }

    @Test
    fun `没有缓存时上报解析器的失败`() = runTest {
        val f = Fixture()
        val failure = IllegalStateException("解析器故障")
        f.parser.nextFetch = { throw failure }
        val thrown = runCatching { f.open() }.exceptionOrNull()
        assertEquals(failure.message, (thrown as IllegalStateException).message)
        assertNull(f.cache.read(SOURCE_A))
    }

    @Test
    fun `强刷跳过新鲜缓存 只有有效结果才覆盖`() = runTest {
        val f = Fixture()
        f.cache.write(SOURCE_A, libraryOf("旧"))
        val fresh = libraryOf("新")
        f.parser.result = fresh
        assertEquals(fresh.kindBooks, f.refresh().single().kindBooks)
        assertEquals(fresh.kindBooks, f.cache.read(SOURCE_A)?.data?.kindBooks)

        f.parser.result = LibraryEntity(listOf(LibraryKindBookListEntity("空分类", "/kind")))
        assertEquals(f.parser.result.kindBooks, f.refresh().single().kindBooks)
        assertEquals(fresh.kindBooks, f.cache.read(SOURCE_A)?.data?.kindBooks)

        f.parser.result = LibraryEntity()
        assertNull(f.refresh().single().kindBooks)
        assertNull(f.cache.read(SOURCE_A))
    }

    @Test
    fun `书源被删除时直接报告失效 不发旧缓存`() = runTest {
        val f = Fixture(SOURCE_B)
        f.cache.write(SOURCE_A, libraryOf("旧"))
        val pages = mutableListOf<LibraryEntity>()
        val failure = runCatching {
            f.repository.getLibraryData(SOURCE_A, LibraryLoadPolicy.StaleWhileRevalidate).toList(pages)
        }.exceptionOrNull()
        assertEquals(SOURCE_A, (failure as BookSourceNotFoundException).sourceUrl)
        assertTrue(pages.isEmpty())
    }
}
