package com.ebook.book.download

import com.ebook.db.entity.DownloadChapterEntity

internal class DownloadCenterSession {
    private var current: DownloadChapterEntity? = null

    val activeId: Long? get() = current?.id

    fun onDownloadState(state: DownloadState) {
        current = (state as? DownloadState.Progress)?.chapter
    }

    // 不同书可共享地址，删除后重新入队的同一章也有新的任务 ID。
    fun isActive(task: DownloadChapterEntity): Boolean {
        val active = current ?: return false
        return task.id == active.id && task.noteUrl == active.noteUrl &&
            task.tag == active.tag && task.durChapterUrl == active.durChapterUrl
    }

    fun activeChapter(tasks: List<DownloadChapterEntity>, paused: Boolean = false): DownloadChapterEntity? =
        if (paused || current == null) null else tasks.firstOrNull(::isActive)

    fun optimisticEnqueue(
        selection: BookChapterSelection,
        queuedIndices: Set<Int>,
    ): BookChapterSelection = selection.copy(
        paused = false,
        queuedIndices = selection.queuedIndices + queuedIndices,
    )
}
