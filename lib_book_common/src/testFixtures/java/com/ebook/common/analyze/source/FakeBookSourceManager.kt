package com.ebook.common.analyze.source

import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.LibraryEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.db.entity.WebChapterEntity
import com.ebook.source.analyze.AggregateSearchEvent
import com.ebook.source.analyze.BookParser
import kotlinx.coroutines.flow.Flow

/** 用书源 URL 选择解析器，区分本地书与缺失书源。 */
class FakeBookSourceManager(
    parsersBySourceUrl: Map<String, BookParser> = emptyMap(),
) : SourceResolver {

    private val parsers = LinkedHashMap(parsersBySourceUrl)

    /** [resolveSource] 收到过哪些 URL（按调用顺序）——断言「用的是这本书的归属」就靠它 */
    val parserForCalls = mutableListOf<String>()

    fun putParser(sourceUrl: String, parser: BookParser) {
        parsers[sourceUrl] = parser
    }

    override suspend fun resolveSource(sourceUrl: String): SourceBinding {
        parserForCalls += sourceUrl
        if (sourceUrl == BookShelfEntity.LOCAL_TAG) return SourceBinding.Local
        if (sourceUrl.isBlank()) return SourceBinding.Missing(sourceUrl)
        return parsers[sourceUrl]?.let { SourceBinding.Found(it) }
            ?: SourceBinding.Missing(sourceUrl)
    }

    /**
     * 聚合搜索的编排由 `BookSourceManagerImplTest` 锁真实现（配假 parser 工厂）。
     * 本假件的用例只关心「按 tag 能不能取到 parser」，不在此重做一份并发语义。
     */
    override fun searchAcross(
        keyword: String,
        page: Int,
        skipSourceUrls: Set<String>,
    ): Flow<AggregateSearchEvent> = unsupported("searchAcross")

    /** 分类条目由书城页的用例锁（`BookSourceRepository` 那两个测试）；本假件的用例不读它 */
    override suspend fun getExploreEntries(sourceUrl: String): List<SourceExploreEntry> =
        unsupported("getExploreEntries")

    private fun unsupported(who: String): Nothing =
        throw UnsupportedOperationException("FakeBookSourceManager 未实现 $who")
}

/**
 * [BookParser] 的记录型替身：记住自己被谁、用什么入参调过，返回构造时给的固定结果。
 *
 * 「这本书用的是它自己书源的 parser」这句断言，靠的就是不同 tag 配不同实例，
 * 然后看请求落到了哪个实例上（见 [FakeBookSourceManager.parserForCalls] 与本类的 [bookInfoCalls]）。
 *
 * @param ownedSourceUrl 这个 parser 代表的书源 URL，仅用于断言时说得清「是谁在解析」
 * @param chapterListData [getChapterList] 的返回载荷
 */
class RecordingBookParser(
    val ownedSourceUrl: String,
    private val bookInfoResult: BookShelfEntity = BookShelfEntity(tag = ownedSourceUrl),
    private val chapterListData: BookShelfEntity = bookInfoResult,
) : BookParser {

    val bookInfoCalls = mutableListOf<BookShelfEntity>()
    val chapterListCalls = mutableListOf<BookShelfEntity>()
    val searchCalls = mutableListOf<Pair<String, Int>>()

    override suspend fun getBookInfo(bookShelf: BookShelfEntity): BookShelfEntity {
        bookInfoCalls += bookShelf
        return bookInfoResult
    }

    override suspend fun getChapterList(bookShelf: BookShelfEntity): WebChapterEntity<BookShelfEntity> {
        chapterListCalls += bookShelf
        return WebChapterEntity(data = chapterListData, next = false)
    }

    override suspend fun searchBook(content: String, page: Int): List<SearchBookEntity> {
        searchCalls += content to page
        return emptyList()
    }

    override suspend fun getKindBook(url: String, page: Int): List<SearchBookEntity> =
        unsupported("getKindBook")

    override suspend fun fetchLibraryData(): LibraryEntity = unsupported("fetchLibraryData")

    private fun unsupported(who: String): Nothing =
        throw UnsupportedOperationException("RecordingBookParser 未实现 $who")
}
