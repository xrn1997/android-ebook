package com.ebook.common.store

import com.ebook.common.analyze.local.ChapterContent
import kotlin.coroutines.CoroutineContext

/** 缓存规范化后的当前章和相邻章。磁盘与内存都按 BookStore 生成的章路径区分书籍。 */
internal class ChapterContentCache(private val capacity: Int = 3) {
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

    /** 替换文件与淘汰旧副本之间不能挂起，替换失败时仍可读取旧副本。 */
    fun replaceFile(key: String, publisher: CoroutineContext, replace: () -> Unit) {
        synchronized(loads) {
            replace()
            entries.remove(key)
            // 发布新文件的读者还要缓存规范化正文，取消时等待者也须能接替。
            loads.invalidateOther(key, publisher)
        }
    }

    fun invalidateBook(bookId: String) = invalidate(BookStore.cacheMarker(bookId))

    suspend fun clear() = invalidate("")

    fun invalidate(marker: String) {
        synchronized(loads) {
            loads.invalidate(marker)
            entries.keys.removeAll { marker in it }
        }
    }
}
