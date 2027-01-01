package com.ebook.book.download

import com.ebook.db.entity.DownloadChapterEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadCoordinatorTest {
    private val queue = mutableListOf(DownloadChapterEntity(id = 1, noteUrl = "book"))
    private val starts = mutableListOf<Long>()
    private val results = mutableListOf<DownloadResult>()

    private fun TestScope.coordinator(
        next: suspend () -> DownloadChapterEntity? = { queue.firstOrNull() },
        clear: suspend () -> Unit = { queue.clear() },
        run: suspend (DownloadChapterEntity) -> Unit = { queue.remove(it) },
    ): DownloadCoordinator {
        val loop = DownloadBatchLoop(
            nextTask = next,
            runChapter = { chapter, _ ->
                run(chapter)
                DownloadOutcome.Completed
             },
            deleteOrphans = {},
            countTasks = { queue.size },
            chapterIntervalMs = 0,
        )
        return DownloadCoordinator(this, loop, clear, { starts += it.id }, results::add)
    }

    @Test
    fun `取篇时重复启动且队列跑空时又来新任务只由最后一次启动收尾`() = runTest {
        val first = CompletableDeferred<Unit>()
        val last = CompletableDeferred<Unit>()
        val coordinator = coordinator(next = {
            val current = queue.firstOrNull()
            if (current == null) last.await() else first.await()
            current
        })
        coordinator.submit(1, DownloadCommand.Start)
        runCurrent()
        coordinator.submit(2, DownloadCommand.Start)
        first.complete(Unit)
        runCurrent()
        assertEquals(listOf(1L), starts)
        queue += DownloadChapterEntity(id = 2, noteUrl = "book")
        coordinator.submit(3, DownloadCommand.Start)
        last.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(1L, 2L), starts)
        assertEquals(3, results.single().startId)
        assertEquals(BatchEnd.Finished, results.single().end)
    }

    @Test
    fun `暂停时仍报告已经重试耗尽的章节且不影响待下载章`() = runTest {
        queue += DownloadChapterEntity(id = 2, noteUrl = "book")
        val loop = DownloadBatchLoop(
            nextTask = { queue.firstOrNull() },
            runChapter = { task, _ ->
                if (task.id == 2L) awaitCancellation()
                queue.remove(task)
                DownloadOutcome.KeptCached
            },
            deleteOrphans = {},
            countTasks = { queue.size },
            chapterIntervalMs = 0,
        )
        val coordinator = DownloadCoordinator(this, loop, {}, {}, results::add)
        coordinator.submit(1, DownloadCommand.Start)
        runCurrent()
        coordinator.submit(2, DownloadCommand.Pause)
        advanceUntilIdle()
        assertEquals(BatchEnd.Interrupted, results.single().end)
        assertEquals(1, results.single().retained)
        assertEquals(2L, queue.single().id)
    }

    @Test
    fun `已撤销的任务不报完成，新一批不重复统计上一批的失败`() = runTest {
        val loop = DownloadBatchLoop(
            nextTask = { queue.firstOrNull() },
            runChapter = { task, _ ->
                queue.remove(task)
                if (task.id == 1L) DownloadOutcome.Skipped else DownloadOutcome.Superseded
            },
            deleteOrphans = {},
            countTasks = { queue.size },
            chapterIntervalMs = 0,
        )
        val coordinator = DownloadCoordinator(this, loop, {}, {}, results::add)
        coordinator.submit(1, DownloadCommand.Start)
        advanceUntilIdle()
        assertEquals(1, results.single().skipped)
        queue += DownloadChapterEntity(id = 2)
        coordinator.submit(2, DownloadCommand.Start)
        advanceUntilIdle()
        assertEquals(DownloadResult(2, BatchEnd.Finished, false, 0, 0), results.last())
    }

    @Test
    fun `暂停后立即恢复等待旧下载完成清理`() = runTest {
        val released = CompletableDeferred<Unit>()
        val coordinator = coordinator { chapter ->
            if (starts.size == 1) {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { released.await() }
                }
            }
            queue.remove(chapter)
        }
        coordinator.submit(1, DownloadCommand.Start)
        runCurrent()
        coordinator.submit(2, DownloadCommand.Pause)
        coordinator.submit(3, DownloadCommand.Start)
        runCurrent()
        assertEquals(listOf(1L), starts)
        assertTrue(results.isEmpty())
        released.complete(Unit)
        advanceUntilIdle()
        assertTrue(queue.isEmpty())
        assertEquals(3, results.single().startId)
    }

    @Test
    fun `取消未收尾时再启动只处理重新入队的任务`() = runTest {
        val release = CompletableDeferred<Unit>()
        val coordinator = coordinator(clear = {
            queue.clear()
            release.await()
        })
        coordinator.submit(1, DownloadCommand.Cancel)
        queue += DownloadChapterEntity(id = 2, noteUrl = "book")
        coordinator.submit(2, DownloadCommand.Start)
        runCurrent()
        assertTrue(starts.isEmpty())
        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(2L), starts)
        assertEquals(2, results.single().startId)
    }
}
