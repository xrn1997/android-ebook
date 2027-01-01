package com.ebook.book.download

import com.ebook.common.analyze.local.BookFormat
import com.ebook.common.analyze.local.BookLocation
import com.ebook.common.analyze.local.ChapterContent
import com.ebook.common.analyze.local.ChapterEntry
import com.ebook.db.entity.DownloadChapterEntity
import com.xrn1997.common.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

/** 单章一次执行的结局；暂停与失败耗尽必须分开，前者不出队、后者出队。 */
internal enum class DownloadOutcome { Completed, Skipped, KeptCached, Superseded, Paused }

internal class DownloadRunner(
    private val hasChapter: suspend (BookLocation, Int, String) -> Boolean,
    private val readChapter: suspend (ChapterEntry, BookLocation) -> ChapterContent,
    private val isCurrent: suspend (DownloadChapterEntity) -> Boolean,
    private val deleteTask: suspend (DownloadChapterEntity) -> Boolean,
    private val invalidateBook: suspend (String) -> Unit,
    private val retryDelay: suspend (Long) -> Unit = { delay(it.milliseconds) },
    private val maxAttempts: Int = RETRY_TIMES,
) {

    suspend fun run(
        task: DownloadChapterEntity,
        shouldContinue: () -> Boolean,
    ): DownloadOutcome {
        if (!shouldContinue()) return DownloadOutcome.Paused
        // data.tag = 这本书的书源归属 URL：正文按书绑源抓取，不按「当前默认源」
        val location = BookLocation(task.noteUrl, BookFormat.NETWORK, task.tag)
        val cached = try {
            hasChapter(location, task.durChapterIndex, task.durChapterUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!shouldContinue()) return DownloadOutcome.Paused
        if (cached && !task.forceRefresh) return dequeue(task, DownloadOutcome.Completed)

        val entry = ChapterEntry(
            index = task.durChapterIndex,
            title = task.durChapterName,
            contentRef = task.durChapterUrl,
            forceRefresh = task.forceRefresh,
        )
        for (attempt in 1..maxAttempts) {
            if (!shouldContinue()) return DownloadOutcome.Paused
            if (!isCurrent(task)) return DownloadOutcome.Superseded
            val valid = try {
                // 并发强刷可能取代本次抓取。拿到段落时文件未必已发布。
                readChapter(entry, location).paragraphs.any { it.isNotBlank() } &&
                    hasChapter(location, task.durChapterIndex, task.durChapterUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (valid && task.forceRefresh) invalidateBook(task.noteUrl)
            if (!shouldContinue()) return DownloadOutcome.Paused
            if (valid) return dequeue(task, DownloadOutcome.Completed)
            if (attempt < maxAttempts) retryDelay(RETRY_DELAY_MS)
        }
        Logger.w(TAG, "下载重试耗尽，跳过任务 ${task.id}")
        return dequeue(task, if (cached) DownloadOutcome.KeptCached else DownloadOutcome.Skipped)
    }

    private suspend fun dequeue(task: DownloadChapterEntity, success: DownloadOutcome): DownloadOutcome =
        try {
            if (deleteTask(task)) success else DownloadOutcome.Superseded
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "任务出队失败，id=${task.id}", e)
            DownloadOutcome.Paused
        }

    companion object {
        private const val TAG = "DownloadRunner"

        /** 单章重试次数；与旧 Service 常量同值 */
        const val RETRY_TIMES: Int = 3

        /** 单章重试前的等待：避开瞬时限流/网络抖动 */
        private const val RETRY_DELAY_MS = 1_000L
    }
}
