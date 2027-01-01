package com.ebook.find.mvvm.viewmodel

import com.ebook.common.repository.BookShelfEvent
import com.ebook.common.repository.ImportMergeResult
import com.ebook.common.repository.ImportReplacement
import com.ebook.common.repository.ShelfRepository
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.BookShelfSummary
import com.ebook.db.entity.ShelfStats
import com.ebook.db.entity.SearchBookEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

internal class TestShelfRepository : ShelfRepository {
    val books = MutableStateFlow<List<BookShelfEntity>>(emptyList())

    override val bookShelfEvents: MutableSharedFlow<BookShelfEvent> =
        MutableSharedFlow(extraBufferCapacity = 1)

    override suspend fun findOriginalUrl(format: String, sha256: String): String? = unsupported("findOriginalUrl")

    override fun observeBookShelf() = books
    override fun observeShelfUrls() = books.map { rows -> rows.mapTo(mutableSetOf()) { it.noteUrl } }

    override fun observeShelfStats(): Flow<ShelfStats> = unsupported("observeShelfStats")
    override suspend fun getShelfSummaries(): List<BookShelfSummary> = unsupported("getShelfSummaries")
    override suspend fun findImportMatches(commentKey: String) = unsupported("findImportMatches")

    override suspend fun getBookByUrl(noteUrl: String) = books.value.find { it.noteUrl == noteUrl }

    override suspend fun findEntryUrl(entryId: String) = books.value.find { it.entryId == entryId }?.noteUrl

    override suspend fun getBookWithDetails(noteUrl: String): BookShelfEntity? = null

    override suspend fun saveProgress(bookShelf: BookShelfEntity): Unit =
        unsupported("saveProgress")

    override suspend fun addToShelf(bookShelf: BookShelfEntity): BookShelfEntity {
        books.value = books.value + bookShelf
        bookShelfEvents.emit(BookShelfEvent.Added(bookShelf))
        return bookShelf
    }

    override suspend fun removeFromShelf(bookShelf: BookShelfEntity, replacement: ImportReplacement?): Unit =
        unsupported("removeFromShelf")

    override suspend fun switchSource(
        oldShelf: BookShelfEntity,
        newBook: SearchBookEntity,
    ): Result<BookShelfEntity> = unsupported("switchSource")

    override suspend fun mergeTailChapters(
        source: BookShelfEntity,
        target: BookShelfEntity,
    ): ImportMergeResult = unsupported("mergeTailChapters")

    private fun unsupported(who: String): Nothing =
        throw UnsupportedOperationException("TestShelfRepository 不支持 $who")
}
