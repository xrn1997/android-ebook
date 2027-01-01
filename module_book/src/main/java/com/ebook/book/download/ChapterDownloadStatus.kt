package com.ebook.book.download

internal enum class ChapterDownloadStatus { NOT_DOWNLOADED, CACHED, QUEUED, DOWNLOADING }

internal fun BookChapterSelection.statusAt(position: Int): ChapterDownloadStatus {
    val index = chapters[position].durChapterIndex
    return when {
        index in queuedIndices && !paused && index == activeChapterIndex -> ChapterDownloadStatus.DOWNLOADING
        index in queuedIndices -> ChapterDownloadStatus.QUEUED
        index in cachedIndices -> ChapterDownloadStatus.CACHED
        else -> ChapterDownloadStatus.NOT_DOWNLOADED
    }
}
