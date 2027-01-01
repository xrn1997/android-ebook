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
import com.xrn1997.common.util.Logger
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
    ): ChapterContent = withContext(Dispatchers.IO) {
        val paragraphs = store.loadNetworkChapter(location, entry.index, entry.contentRef, entry.forceRefresh) {
            fetch(entry, location)
        }
        ChapterContent(entry.title, paragraphs)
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

        val rawText = parser.fetchChapterText(entry.contentRef)

        // 文件保留清洗前原文。空壳页和仅含 BOM 的响应不能替换已有正文。
        val stored = TextNormalizer.unifyNewlines(rawText).split('\n')
        if (stored.none { TextNormalizer.cleanParagraph(it).isNotEmpty() }) {
            Logger.w(TAG, "正文为空，不写章文件")
            return emptyList()
        }
        return stored
    }

    private companion object {
        const val TAG = "JsoupSourceReader"
    }
}
