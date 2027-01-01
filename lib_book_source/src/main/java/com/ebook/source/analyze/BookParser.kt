package com.ebook.source.analyze

import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.LibraryEntity
import com.ebook.db.entity.LibraryKindBookListEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.db.entity.WebChapterEntity
import com.xrn1997.common.util.Logger
import kotlinx.coroutines.CancellationException

/** 每个解析器只服务一个书源，缓存由调用方管理。 */
interface BookParser {
    suspend fun searchBook(content: String, page: Int): List<SearchBookEntity>
    suspend fun getBookInfo(bookShelf: BookShelfEntity): BookShelfEntity
    suspend fun getChapterList(bookShelf: BookShelfEntity): WebChapterEntity<BookShelfEntity>

    /** 分类页成功但无书时返回空列表，加载失败抛出异常，调用方可重试当前页。 */
    suspend fun getKindBook(url: String, page: Int): List<SearchBookEntity>

    /** 无发现入口时返回空实体。部分分类失败保留其余分类，全部失败抛出首个错误。 */
    suspend fun fetchLibraryData(): LibraryEntity
}

internal suspend fun BookParser.loadLibrary(entries: List<Pair<String, String>>): LibraryEntity {
    if (entries.isEmpty()) return LibraryEntity()
    var firstFailure: Exception? = null
    var loaded = false
    val blocks = entries.map { (title, url) ->
        try {
            val books = getKindBook(url, page = 1)
            loaded = true
            LibraryKindBookListEntity(title, url, books)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (firstFailure == null) firstFailure = e
            Logger.w("BookParser", "分类加载失败（${e.javaClass.simpleName}）")
            LibraryKindBookListEntity(title, "", emptyList())
        }
    }
    if (!loaded) throw checkNotNull(firstFailure)
    return LibraryEntity(blocks)
}
