package com.ebook.book.download

import com.ebook.db.entity.DownloadChapterEntity
import com.xrn1997.common.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

internal enum class DownloadCommand { Start, Pause, Cancel }

internal data class DownloadResult(
    val startId: Int,
    val end: BatchEnd,
    val worked: Boolean,
    val skipped: Int,
    val retained: Int,
)

/** 服务主线程独占命令和批次。重复启动只要求重查队列，暂停或取消必须等旧批次退出再启动。 */
internal class DownloadCoordinator(
    private val scope: CoroutineScope,
    private val loop: DownloadBatchLoop,
    private val clearTasks: suspend () -> Unit,
    private val onProgress: (DownloadChapterEntity) -> Unit,
    private val onResult: (DownloadResult) -> Unit,
) {
    private var pending: DownloadCommand? = null
    private var latestId = 0
    private var draining = false
    private var batch: Deferred<BatchEnd>? = null
    private var clearing: Deferred<Unit>? = null

    fun submit(startId: Int, command: DownloadCommand) {
        latestId = startId
        pending = command
        if (command != DownloadCommand.Start) batch?.cancel()
        if (command == DownloadCommand.Cancel) {
            // 在下一次入队前进入仓库的写入队列，即使紧接着收到 Start，也不能合并掉清空操作。
            val previous = clearing
            clearing = scope.async(start = CoroutineStart.UNDISPATCHED) {
                previous?.runCatching { await() }
                clearTasks()
            }
        }
        if (draining) return
        draining = true
        scope.launch {
            try {
                drain()
            } finally {
                draining = false
            }
        }
    }

    private suspend fun drain() {
        var worked = false
        var skipped = 0
        var retained = 0
        while (true) {
            val command = pending ?: return
            pending = null
            val end = try {
                val deletion = clearing
                clearing = null
                if (deletion != null) {
                    deletion.await()
                    worked = false
                    skipped = 0
                    retained = 0
                    if (pending != null) continue
                }
                when (command) {
                    DownloadCommand.Cancel -> BatchEnd.Finished
                    DownloadCommand.Pause -> {
                        if (loop.terminalState() == BatchEnd.Finished) BatchEnd.Finished else BatchEnd.Interrupted
                    }
                    DownloadCommand.Start -> supervisorScope {
                        val running = async(start = CoroutineStart.LAZY) {
                            loop.run({ isActive }, onProgress) { outcome ->
                                when (outcome) {
                                    DownloadOutcome.Completed -> worked = true
                                    DownloadOutcome.KeptCached -> retained++
                                    DownloadOutcome.Skipped -> skipped++
                                    DownloadOutcome.Superseded, DownloadOutcome.Paused -> Unit
                                }
                            }
                        }
                        batch = running
                        running.await()
                    }
                }
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                BatchEnd.Interrupted
            } catch (e: Exception) {
                Logger.e("DownloadCoordinator", "下载中断，任务保留", e)
                BatchEnd.Interrupted
            } finally {
                batch = null
            }
            if (pending == null) onResult(DownloadResult(latestId, end, worked, skipped, retained))
        }
    }
}
