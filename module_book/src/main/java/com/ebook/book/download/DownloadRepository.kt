package com.ebook.book.download

import android.content.Context
import com.ebook.common.analyze.local.BookFormat
import com.ebook.common.analyze.local.BookLocation
import com.ebook.common.store.BookStore
import com.ebook.common.store.WriteTransactionRunner
import com.ebook.db.dao.BookShelfDao
import com.ebook.db.dao.ChapterListDao
import com.ebook.db.dao.DownloadChapterDao
import com.ebook.db.entity.BookShelfFullInfo
import com.ebook.db.entity.ChapterAddress
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.DownloadChapterEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** 队列表是未完成任务的事实源，服务状态只用于通知页面刷新。 */
@Singleton
class DownloadRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val downloadChapterDao: DownloadChapterDao,
    private val bookShelfDao: BookShelfDao,
    private val chapterListDao: ChapterListDao,
    private val bookStore: BookStore,
    transactions: WriteTransactionRunner,
) {
    // 晚打开的下载中心需要最新状态，慢订阅者不能让服务丢掉终态。
    private val _downloadState = MutableSharedFlow<DownloadState>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val downloadState: SharedFlow<DownloadState> = _downloadState.asSharedFlow()

    private val batch = DownloadBatch(downloadChapterDao, transactions)

    suspend fun getNextDownloadTask() = downloadChapterDao.nextTask()
    suspend fun isCurrent(task: DownloadChapterEntity) = downloadChapterDao.isCurrent(task.id, task.forceRefresh)

    suspend fun pauseBook(book: DownloadBook) = batch.pauseBook(book)
    suspend fun resumeBook(book: DownloadBook) = batch.resumeBook(book)
    suspend fun getPausedBooks(): Set<String> = downloadChapterDao.pausedBooks().toSet()

    suspend fun deleteTask(chapter: DownloadChapterEntity) =
        downloadChapterDao.deleteIfCurrent(chapter.id, chapter.forceRefresh) > 0

    suspend fun clearAllTasks() = batch.clearAllTasks()
    suspend fun deleteTasksForBook(book: DownloadBook) = batch.deleteTasksForBook(book)
    suspend fun deleteTasksOutsideShelf() = batch.deleteOrphans()

    suspend fun countTasks(): Int = downloadChapterDao.count()
    fun observeRemainingCount(): Flow<Int> = downloadChapterDao.observeRemainingCount()
    suspend fun summaries(activeId: Long?) = downloadChapterDao.summaries(activeId)

    /** 覆盖率按章文件统计，未完成队列不参与计算。 */
    suspend fun getCacheCoverage(noteUrl: String, sourceUrl: String): CacheCoverage {
        val addresses = chapterListDao.addresses(noteUrl)
        val cached = cachedIndices(noteUrl, sourceUrl, addresses.asSequence())
        return CacheCoverage(total = addresses.size, cached = cached.size)
    }

    suspend fun getBookFullInfo(entryId: String): BookShelfFullInfo? {
        val url = bookShelfDao.findEntryUrl(entryId) ?: return null
        return bookShelfDao.getBookFullInfoByUrl(url)?.takeIf { it.bookShelf.entryId == entryId }
    }

    /** 扫描缓存时可能发生同址重加，不能把新书的任务展示在旧目录上。 */
    suspend fun getTasksByBook(book: DownloadBook): List<DownloadChapterEntity>? {
        val tasks = downloadChapterDao.getByNoteUrl(book.noteUrl)
        val current = bookShelfDao.getBookByUrl(book.noteUrl) ?: return null
        return tasks.takeIf { current.entryId == book.entryId && current.tag == book.tag }
    }

    suspend fun getCachedIndices(
        noteUrl: String,
        tag: String,
        chapters: List<ChapterListEntity>,
    ): Set<Int> = cachedIndices(noteUrl, tag, chapters.asSequence().map {
        ChapterAddress(it.durChapterIndex, it.contentRef)
    })

    private suspend fun cachedIndices(
        noteUrl: String,
        tag: String,
        addresses: Sequence<ChapterAddress>,
    ): Set<Int> = withContext(Dispatchers.IO) {
        bookStore.cachedChapterIndices(BookLocation(noteUrl, BookFormat.NETWORK, tag), addresses)
    }

    /** 用户确认下载时才解除暂停。系统拒绝拉起服务时保留已提交的任务。 */
    suspend fun startDownload(book: DownloadBook, chapters: List<DownloadChapterEntity>): Boolean {
        if (chapters.isEmpty()) return true
        batch.addTasks(book, chapters)
        return DownloadService.start(context, DownloadService.buildStartIntent(context))
    }

    fun tryEmitState(state: DownloadState): Boolean = _downloadState.tryEmit(state)
}

/**
 * 全书缓存覆盖率快照：某书已缓存章节数与总章节数。
 */
data class CacheCoverage(
    val total: Int,
    val cached: Int,
)

/**
 * 下载状态（Service → UI）
 */
sealed class DownloadState {
    /** 下载进度更新 */
    data class Progress(val chapter: DownloadChapterEntity) : DownloadState()

    /** 下载暂停 */
    data object Paused : DownloadState()

    /** 下载完成 */
    data object Finished : DownloadState()
}
