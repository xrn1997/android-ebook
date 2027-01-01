package com.ebook.book.reader

import com.ebook.common.analyze.local.ChapterContent
import com.ebook.common.repository.ChapterTocSync
import com.ebook.common.repository.ContentReader
import com.ebook.common.repository.ShelfRepository
import com.ebook.common.store.ReaderResumeStore
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.SearchBookEntity

internal class RepositoryReaderSessionGateway(
    private val bookShelfRepository: ShelfRepository,
    private val contentReader: ContentReader,
    private val chapterTocSync: ChapterTocSync,
) : ReaderSessionGateway {

    override suspend fun findEntryUrl(entryId: String) = bookShelfRepository.findEntryUrl(entryId)

    override suspend fun getBookWithDetails(noteUrl: String): BookShelfEntity? =
        bookShelfRepository.getBookWithDetails(noteUrl)

    override suspend fun getBookByUrl(noteUrl: String): BookShelfEntity? =
        bookShelfRepository.getBookByUrl(noteUrl)

    override suspend fun saveProgress(shelf: BookShelfEntity) {
        bookShelfRepository.saveProgress(shelf)
    }

    override suspend fun loadChapter(
        shelf: BookShelfEntity,
        chapter: ChapterListEntity,
    ): ChapterContent? = contentReader.loadChapter(
        shelf,
        chapter.durChapterIndex,
        chapter.durChapterName,
        chapter.contentRef,
    )

    override suspend fun refreshChapter(shelf: BookShelfEntity, index: Int, contentRef: String) {
        contentReader.refreshChapter(shelf, index, contentRef)
    }

    override suspend fun syncAndReadGrowth(shelf: BookShelfEntity) = chapterTocSync.syncAndReadGrowth(shelf)

    override suspend fun switchSource(shelf: BookShelfEntity, target: SearchBookEntity) =
        bookShelfRepository.switchSource(shelf, target)

    override suspend fun addToShelf(shelf: BookShelfEntity) = bookShelfRepository.addToShelf(shelf)

    override fun markReading(noteUrl: String, entryId: String) {
        ReaderResumeStore.markReading(noteUrl, entryId)
    }

    override fun clearReading(noteUrl: String?, entryId: String) {
        val url = noteUrl ?: ReaderResumeStore.pending()?.noteUrl ?: return
        ReaderResumeStore.clear(ReaderResumeStore.Entry(url, entryId))
    }
}
