package com.ebook.db.entity

data class LibraryKindBookListEntity(
    val kindName: String = "",
    val kindUrl: String = "",
    val books: List<SearchBookEntity> = emptyList(),
)
