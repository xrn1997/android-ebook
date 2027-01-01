package com.ebook.find.repository

import com.ebook.db.entity.LibraryEntity
import com.ebook.db.entity.LibraryKindBookListEntity
import com.ebook.db.entity.SearchBookEntity
import kotlinx.serialization.Serializable

@Serializable
internal data class LibraryCacheData(val kindBooks: List<KindBookCacheData> = emptyList()) {
    fun toLibrary() = LibraryEntity(kindBooks.map { section ->
        LibraryKindBookListEntity(section.kindName, section.kindUrl, section.books.map { it.toBook() })
    })

    companion object {
        fun fromLibrary(library: LibraryEntity) = LibraryCacheData(library.kindBooks.orEmpty().map { section ->
            KindBookCacheData(section.kindName, section.kindUrl, section.books.map(::SearchBookCacheData))
        })
    }
}

@Serializable
internal data class KindBookCacheData(
    val kindName: String = "",
    val kindUrl: String = "",
    val books: List<SearchBookCacheData> = emptyList(),
)

@Serializable
internal data class SearchBookCacheData(
    val name: String = "",
    val author: String = "",
    val noteUrl: String = "",
    val coverUrl: String = "",
    val words: Long = 0,
    val state: String = "",
    val lastChapter: String = "",
    val tag: String = "",
    val kind: String = "",
    val origin: String = "",
    val desc: String = "",
) {
    constructor(book: SearchBookEntity) : this(
        book.name, book.author, book.noteUrl, book.coverUrl, book.words, book.state,
        book.lastChapter, book.tag, book.kind, book.origin, book.desc,
    )

    fun toBook() = SearchBookEntity(
        noteUrl = noteUrl, coverUrl = coverUrl, name = name, author = author, words = words,
        state = state, lastChapter = lastChapter, tag = tag,
        kind = kind, origin = origin, desc = desc,
    )
}
