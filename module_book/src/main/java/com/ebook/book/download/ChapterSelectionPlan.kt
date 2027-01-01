package com.ebook.book.download

import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.DownloadChapterEntity

// 焦点与勾选用目录位置。缓存、队列和下载进度用持久序号，目录可能有缺号。
private fun eligiblePositions(
    chapters: List<ChapterListEntity>,
    positions: IntRange,
    cachedIndices: Set<Int>,
    queuedIndices: Set<Int>,
): Set<Int> = positions.filterTo(mutableSetOf()) { position ->
    val index = chapters[position].durChapterIndex
    index !in cachedIndices && index !in queuedIndices
}

internal fun initialChapterSelection(
    chapters: List<ChapterListEntity>,
    cachedIndices: Set<Int>,
    queuedIndices: Set<Int>,
    focusChapter: Int,
): Set<Int> {
    val window = defaultChapterWindow(chapters.size, focusChapter) ?: return emptySet()
    return eligiblePositions(chapters, window, cachedIndices, queuedIndices)
}

internal enum class BookDownloadAction { Download, Pause, Resume }

/** 已缓存的章可以手动重下，只有在队列中的章需要跳过。 */
internal class ChapterDownloadPlan(
    private val selection: BookChapterSelection,
    private val selected: Set<Int>,
) {
    private fun isQueued(position: Int) =
        selection.chapters[position].durChapterIndex in selection.queuedIndices

    val skippedCount = selected.count { it in selection.chapters.indices && isQueued(it) }
    val effectiveCount = selected.count { it in selection.chapters.indices } - skippedCount
    val hasQueue = selection.queuedIndices.isNotEmpty()

    // 运行中的队列优先提供暂停。已暂停时，有新勾选就一并下发，否则继续原队列。
    val bookAction = when {
        hasQueue && !selection.paused -> BookDownloadAction.Pause
        hasQueue && effectiveCount == 0 -> BookDownloadAction.Resume
        else -> BookDownloadAction.Download
    }
    val actionEnabled = bookAction != BookDownloadAction.Download || effectiveCount > 0
    val needsConfirmation = effectiveCount > 500

    val uncachedIndices: Set<Int>
        get() = with(selection) {
            eligiblePositions(chapters, chapters.indices, cachedIndices, queuedIndices)
        }

    // 预览只需要计数，确认后才排序并构造入队任务。
    fun tasks(queuedNow: Set<Int> = emptySet()): List<DownloadChapterEntity> = selected.sorted().mapNotNull { position ->
        val chapter = selection.chapters.getOrNull(position) ?: return@mapNotNull null
        if (isQueued(position) || chapter.durChapterIndex in queuedNow) return@mapNotNull null
        DownloadChapterEntity(
            noteUrl = selection.book.noteUrl,
            durChapterIndex = chapter.durChapterIndex,
            durChapterName = chapter.durChapterName,
            durChapterUrl = chapter.contentRef,
            tag = selection.book.tag,
            bookName = selection.bookName,
            coverUrl = selection.coverUrl,
            forceRefresh = true,
        )
    }
}
