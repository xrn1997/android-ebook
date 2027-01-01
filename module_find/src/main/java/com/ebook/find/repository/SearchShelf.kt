package com.ebook.find.repository

import com.ebook.common.analyze.source.SourceResolver
import com.ebook.common.repository.ShelfEntryFetcher
import com.ebook.common.repository.ShelfRepository
import com.ebook.db.entity.SearchBookEntity
import com.xrn1997.common.util.Logger
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch

/** 搜索和分类页只观察在架地址，来源与目录由选中的书决定。 */
class SearchShelf @Inject constructor(
    resolver: SourceResolver,
    private val shelf: ShelfRepository,
) {
    private val fetcher = ShelfEntryFetcher(resolver)

    val urls = shelf.observeShelfUrls().catch { error ->
        if (error !is Exception || error is CancellationException) throw error
        Logger.e("SearchShelf", "读取书架失败（${error.javaClass.simpleName}）")
    }

    suspend fun add(book: SearchBookEntity) {
        shelf.addToShelf(fetcher.fetch(book))
    }
}
