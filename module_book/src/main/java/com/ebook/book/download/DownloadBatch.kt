package com.ebook.book.download

import com.ebook.common.store.WriteTransactionRunner
import com.ebook.db.dao.DownloadChapterDao
import com.ebook.db.entity.DownloadChapterEntity
import com.ebook.db.entity.PausedBookEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 选章、授权和确认取消都可能跨过同址书的删除与重新入架。 */
data class DownloadBook(val noteUrl: String, val tag: String, val entryId: String)

/** 先按调用顺序取锁再切 IO，避免取消全部时清掉后来加入的新任务。 */
internal class DownloadBatch(
    private val tasks: DownloadChapterDao,
    private val transactions: WriteTransactionRunner,
) {
    private val writes = Mutex()

    private suspend fun <T> write(block: suspend () -> T) = writes.withLock {
        withContext(Dispatchers.IO) { transactions.run(block) }
    }

    /** 一次确认只涉及一本书。按 SQLite 绑定参数上限分批，全部通过才解除暂停。 */
    suspend fun addTasks(book: DownloadBook, chapters: List<DownloadChapterEntity>) = write {
        if (chapters.isEmpty()) return@write
        val byUrl = chapters.groupBy { it.durChapterUrl }
        for (urls in byUrl.keys.chunked(900)) {
            val slots = tasks.slots(book.noteUrl, book.entryId, urls).associateBy { it.url }
            val rows = urls.map { url ->
                val requests = byUrl.getValue(url)
                val slot = checkNotNull(slots[url]) { "书架条目或目录已变更" }
                check(slot.tag == book.tag && requests.all {
                    it.noteUrl == book.noteUrl && it.tag == book.tag && it.durChapterIndex == slot.chapterIndex
                }) { "章节与当前书架目录不一致" }
                requests.last().copy(
                    id = slot.id ?: 0L,
                    forceRefresh = slot.forceRefresh == true || requests.any { it.forceRefresh },
                )
            }
            tasks.insertAll(rows)
        }
        tasks.resume(book.noteUrl)
    }

    private suspend fun update(book: DownloadBook, change: suspend (String) -> Unit): Boolean = write {
        if (!tasks.hasQueue(book.noteUrl, book.tag, book.entryId)) return@write false
        change(book.noteUrl)
        true
    }

    suspend fun pauseBook(book: DownloadBook) = update(book) { tasks.pause(PausedBookEntity(it)) }

    suspend fun resumeBook(book: DownloadBook) = update(book, tasks::resume)

    suspend fun deleteTasksForBook(book: DownloadBook) = update(book, tasks::deleteByNoteUrl)

    suspend fun clearAllTasks() = write {
        tasks.clearAll()
        tasks.clearPauses()
    }

    suspend fun deleteOrphans() = write {
        tasks.deleteOrphans()
        tasks.deleteOrphanPauses()
    }
}
