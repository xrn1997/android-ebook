package com.ebook.book.download

import com.ebook.db.entity.DownloadChapterEntity
import kotlinx.coroutines.delay

/** 只剩按书暂停的任务时可停服务，全局暂停则保留通知上的恢复入口。 */
internal enum class BatchEnd { Finished, PausedRemaining, Interrupted }

internal class DownloadBatchLoop(
    private val nextTask: suspend () -> DownloadChapterEntity?,
    private val runChapter: suspend (DownloadChapterEntity, shouldContinue: () -> Boolean) -> DownloadOutcome,
    private val deleteOrphans: suspend () -> Unit,
    private val countTasks: suspend () -> Int,
    private val chapterIntervalMs: Long,
) {
    suspend fun run(
        isRunning: () -> Boolean,
        onChapterStart: (DownloadChapterEntity) -> Unit,
        onOutcome: (DownloadOutcome) -> Unit,
    ): BatchEnd {
        while (isRunning()) {
            val task = nextTask()
            if (!isRunning()) return BatchEnd.Interrupted
            if (task == null) {
                deleteOrphans()
                return terminalState()
            }
            onChapterStart(task)
            val outcome = runChapter(task, isRunning)
            onOutcome(outcome)
            if (outcome == DownloadOutcome.Paused || !isRunning()) return BatchEnd.Interrupted
            delay(chapterIntervalMs)
        }
        return BatchEnd.Interrupted
    }

    suspend fun terminalState(): BatchEnd =
        if (countTasks() > 0) BatchEnd.PausedRemaining else BatchEnd.Finished
}
