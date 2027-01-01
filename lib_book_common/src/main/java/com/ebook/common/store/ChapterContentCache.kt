package com.ebook.common.store

import com.ebook.common.analyze.local.ChapterContent

/** 缓存规范化后的当前章和相邻章。磁盘与内存都按 BookStore 生成的章路径区分书籍。 */
class ChapterContentCache(private val capacity: Int = 3) {
    private val loads = ChapterLoads<ChapterContent?>()
    private val entries = object : LinkedHashMap<String, ChapterContent>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ChapterContent>): Boolean =
            size > capacity
    }

    suspend fun getOrLoad(
        contentRef: String,
        forceRefresh: Boolean = false,
        loader: suspend () -> ChapterContent?,
    ): ChapterContent? {
        if (!forceRefresh) synchronized(loads) { entries[contentRef] }?.let { return it }
        return loads.load(contentRef, forceRefresh, whileRefreshing = loader) { publish ->
            if (!forceRefresh) synchronized(loads) { entries[contentRef] }?.let { return@load it }
            loader()?.also { loaded -> publish { entries[contentRef] = loaded } }
        }
    }

    suspend fun invalidateBook(bookId: String) = invalidate(BookStore.cacheMarker(bookId))

    suspend fun clear() = invalidate("")

    private fun invalidate(marker: String) {
        synchronized(loads) {
            loads.invalidate(marker)
            entries.keys.removeAll { marker in it }
        }
    }
}
