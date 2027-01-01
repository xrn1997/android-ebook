package com.ebook.common.repository

import com.ebook.common.analyze.source.SourceResolver
import com.ebook.common.analyze.source.parserOrThrow
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.SearchBookEntity

/** 详情、加书架与换源共用一次书源解析，写入与进度映射由调用方决定。 */
class ShelfEntryFetcher(private val sources: SourceResolver) {
    suspend fun fetch(book: SearchBookEntity, openedAt: Long? = null): BookShelfEntity {
        val parser = sources.parserOrThrow(book.tag)
        val request = BookShelfEntity(noteUrl = book.noteUrl, tag = book.tag)
        if (openedAt != null) {
            request.finalDate = openedAt
            request.durChapterPage = 0
        }
        val info = parser.getBookInfo(request)
        val entry = parser.getChapterList(info).data
        check(entry.noteUrl == book.noteUrl && entry.tag == book.tag) { "解析结果与所选书籍不匹配" }
        checkNotNull(entry.bookInfo) { "书源没有返回书籍信息" }
        return entry
    }
}
