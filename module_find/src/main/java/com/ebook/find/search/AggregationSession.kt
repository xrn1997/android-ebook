package com.ebook.find.search

import com.ebook.db.entity.SearchBookEntity

internal data class RoundPlan(
    val keyword: String,
    val page: Int,
    val skipSourceUrls: Set<String>,
)

internal data class RoundOutcome(
    val allFailed: Boolean,
    val hasMore: Boolean,
    val retryRequired: Boolean,
    val progress: SearchProgress,
)

data class SearchProgress(val finished: Int = 0, val total: Int = 0) {
    val isRunning: Boolean get() = total > 0 && finished < total
    val fraction: Float get() = if (total == 0) 0f else finished.toFloat() / total.toFloat()
}

/**
 * 同一关键词按 noteUrl 去重，每源独立翻页。追加失败保留原页，先让正常源继续，
 * 只剩失败源时再由用户手动重试。首页全失败由页面重新发起搜索。
 */
internal class AggregationSession {
    var keyword: String = ""
        private set

    private val cursors = mutableMapOf<String, Cursor>()
    private val knownSources = mutableSetOf<String>()
    private val seenNoteUrls = mutableSetOf<String>()
    private var round = Round()

    val progress: SearchProgress
        get() = SearchProgress(finished = round.done.size, total = round.sources.size)

    val hasActiveSources: Boolean get() = cursors.isNotEmpty()

    fun startSearch(keyword: String) {
        this.keyword = keyword
        cursors.clear()
        knownSources.clear()
        seenNoteUrls.clear()
        round = Round()
    }

    fun beginRound(): RoundPlan {
        val ready = cursors.filterValues { !it.retry }.ifEmpty { cursors }
        val page = ready.values.minOfOrNull { it.page } ?: FIRST_PAGE
        val targets = ready.filterValues { it.page == page }.keys
        round = Round(page, targets)
        return RoundPlan(keyword, page, knownSources - targets)
    }

    fun onSourceStarted(sourceUrl: String) {
        round.sources += sourceUrl
        knownSources += sourceUrl
        cursors.putIfAbsent(sourceUrl, Cursor(round.page))
    }

    fun onSourceResult(sourceUrl: String, books: List<SearchBookEntity>): List<SearchBookEntity> {
        val fresh = books.filter { seenNoteUrls.add(it.noteUrl) }
        if (fresh.isNotEmpty()) round.fresh += sourceUrl
        return fresh
    }

    fun onSourceFailed(sourceUrl: String) {
        round.failed += sourceUrl
    }

    fun onSourceFinished(sourceUrl: String, hasMore: Boolean) {
        round.done += sourceUrl
        when {
            sourceUrl in round.failed && round.page > FIRST_PAGE ->
                cursors[sourceUrl] = Cursor(round.page, retry = true)
            // 部分站点越界后会重复返回首页，整页去重后没有新增也算到底。
            hasMore && sourceUrl in round.fresh -> cursors[sourceUrl] = Cursor(round.page + 1)
            else -> cursors.remove(sourceUrl)
        }
    }

    fun finishRound(fatal: Throwable?): RoundOutcome {
        // 清单变更时有些源不会再发事件。整条流失败时，未完成的追加页仍可重试。
        for (url in (round.targets + round.sources) - round.done) {
            if (fatal != null && round.page > FIRST_PAGE) {
                cursors[url] = Cursor(round.page, retry = true)
            } else {
                cursors.remove(url)
            }
        }
        round.done += round.sources
        val allFailed = fatal != null ||
            (round.sources.isNotEmpty() && round.failed.size == round.sources.size)
        return RoundOutcome(
            allFailed = allFailed,
            hasMore = hasActiveSources && !(round.page == FIRST_PAGE && allFailed),
            retryRequired = hasActiveSources && cursors.values.all { it.retry },
            progress = progress,
        )
    }

    private data class Cursor(val page: Int, val retry: Boolean = false)

    private class Round(
        val page: Int = FIRST_PAGE,
        val targets: Set<String> = emptySet(),
    ) {
        val sources = mutableSetOf<String>()
        val done = mutableSetOf<String>()
        val failed = mutableSetOf<String>()
        val fresh = mutableSetOf<String>()
    }

    private companion object {
        const val FIRST_PAGE = 1
    }
}
