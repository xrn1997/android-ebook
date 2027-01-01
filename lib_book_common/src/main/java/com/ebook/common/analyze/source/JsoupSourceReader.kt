package com.ebook.common.analyze.source

import com.ebook.common.analyze.local.BookLocation
import com.ebook.common.analyze.local.ChapterContent
import com.ebook.common.analyze.local.ChapterEntry
import com.ebook.common.analyze.local.ChapterReader
import com.ebook.common.store.BookStore
import com.ebook.common.text.TextNormalizer
import com.ebook.db.entity.BookShelfEntity
import com.ebook.source.analyze.BookContentParser
import com.ebook.source.analyze.BookParser
import com.ebook.source.analyze.BookSourceNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** 网络书跟随归属源。命中本地副本时不查源，删源后仍可离线读。 */
@Singleton
class JsoupSourceReader @Inject constructor(
    private val store: BookStore,
    private val sourceResolver: SourceResolver,
) : ChapterReader {

    override suspend fun readChapter(
        entry: ChapterEntry,
        location: BookLocation,
    ): ChapterContent = readIfCurrent(entry, location) { true }

    /** 在共享加载登记后复核任务。此后删书会使已登记的发布失效。 */
    suspend fun readIfCurrent(
        entry: ChapterEntry,
        location: BookLocation,
        isCurrent: suspend () -> Boolean,
    ): ChapterContent = withContext(Dispatchers.IO) {
        val paragraphs = store.loadNetworkChapter(location, entry.index, entry.contentRef, entry.forceRefresh) {
            if (isCurrent()) fetch(entry, location) else emptyList()
        }
        ChapterContent(entry.title, paragraphs)
    }

    /** 下载重试耗尽时只核对磁盘，无需书源仍然存在。 */
    suspend fun hasReadableCopy(entry: ChapterEntry, location: BookLocation): Boolean = withContext(Dispatchers.IO) {
        store.cachedNetworkChapter(location, entry.index, entry.contentRef) != null
    }

    internal suspend fun resolveParser(location: BookLocation): BookParser {
        // 本地书走到这里是路由错误。网络书缺归属则交给上层提示用户处理书源。
        if (location.sourceUrl == BookShelfEntity.LOCAL_TAG) {
            throw IllegalStateException(
                "网络正文读取拿到了本地书：tag=${BookShelfEntity.LOCAL_TAG}, bookId=${location.bookId}"
            )
        }
        if (location.sourceUrl.isBlank()) {
            throw BookSourceNotFoundException(location.sourceUrl, "bookId=${location.bookId}")
        }
        return sourceResolver.parserOrThrow(location.sourceUrl)
    }

    /** 书源失效、脚本错误和原生解析失败的类型必须原样保留（ADR-0046）。 */
    private suspend fun fetch(entry: ChapterEntry, location: BookLocation): List<String> {
        val parser = resolveParser(location) as? BookContentParser
            ?: throw IllegalStateException("该书源不支持抓取网络正文：${location.sourceUrl}")

        return TextNormalizer.unifyNewlines(parser.fetchChapterText(entry.contentRef)).split('\n')
    }
}
