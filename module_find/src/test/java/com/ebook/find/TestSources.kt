package com.ebook.find

import com.ebook.common.analyze.source.SourceBinding
import com.ebook.common.analyze.source.SourceExploreEntry
import com.ebook.common.analyze.source.SourceResolver
import com.ebook.db.entity.BookShelfEntity
import com.ebook.source.analyze.BookParser

/** 用例只实现允许访问的入口，误调其他接口时直接让测试失败。 */
internal object UnexpectedParser : BookParser {
    override suspend fun searchBook(content: String, page: Int) = throw AssertionError("searchBook")
    override suspend fun getBookInfo(bookShelf: BookShelfEntity) = throw AssertionError("getBookInfo")
    override suspend fun getChapterList(bookShelf: BookShelfEntity) = throw AssertionError("getChapterList")
    override suspend fun getKindBook(url: String, page: Int) = throw AssertionError("getKindBook")
    override suspend fun fetchLibraryData() = throw AssertionError("fetchLibraryData")
}

internal class TestSourceResolver(
    private val parsers: Map<String, BookParser> = emptyMap(),
    var entries: (String) -> List<SourceExploreEntry> = { emptyList() },
) : SourceResolver {
    var ruleVersion: String? = ""

    override suspend fun resolveSource(sourceUrl: String): SourceBinding {
        val parser = parsers[sourceUrl] ?: return SourceBinding.Missing(sourceUrl)
        val version = ruleVersion ?: return SourceBinding.Missing(sourceUrl)
        return SourceBinding.Found(parser, version)
    }

    override suspend fun getExploreEntries(sourceUrl: String) = entries(sourceUrl)

    override fun searchAcross(keyword: String, page: Int, skipSourceUrls: Set<String>) =
        throw AssertionError("searchAcross")
}
