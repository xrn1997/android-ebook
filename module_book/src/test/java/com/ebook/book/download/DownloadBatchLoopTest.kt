package com.ebook.book.download

import com.ebook.db.entity.DownloadChapterEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadBatchLoopTest {
    @Test
    fun `取不到下一章时清掉孤儿，保留暂停的书`() = runTest {
        var orphans = 2
        var paused = 1
        val loop = DownloadBatchLoop(
            nextTask = { null },
            runChapter = { _, _ -> error("没有待下载章") },
            deleteOrphans = { orphans = 0 },
            countTasks = { orphans + paused },
            chapterIntervalMs = 0,
        )
        assertEquals(BatchEnd.PausedRemaining, loop.run({ true }, {}, {}))
        assertEquals(0, orphans)
        paused = 0
        orphans = 2
        assertEquals(BatchEnd.Finished, loop.run({ true }, {}, {}))
    }

    @Test
    fun `失败耗尽后继续下载，暂停后不再取下一章`() = runTest {
        val tasks = ArrayDeque((1L..3L).map { DownloadChapterEntity(id = it) })
        val loop = DownloadBatchLoop(
            nextTask = { tasks.removeFirst() },
            runChapter = { task, _ -> if (task.id == 1L) DownloadOutcome.Skipped else DownloadOutcome.Paused },
            deleteOrphans = {},
            countTasks = { tasks.size },
            chapterIntervalMs = 0,
        )
        val outcomes = mutableListOf<DownloadOutcome>()
        assertEquals(BatchEnd.Interrupted, loop.run({ true }, {}, outcomes::add))
        assertEquals(listOf(DownloadOutcome.Skipped, DownloadOutcome.Paused), outcomes)
        assertEquals(3L, tasks.single().id)
    }
}
