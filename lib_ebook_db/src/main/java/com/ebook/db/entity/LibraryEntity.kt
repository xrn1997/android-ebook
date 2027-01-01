package com.ebook.db.entity

/** null 表示书源未提供发现入口，空列表表示已解析但没有分类。 */
data class LibraryEntity(val kindBooks: List<LibraryKindBookListEntity>? = null)
