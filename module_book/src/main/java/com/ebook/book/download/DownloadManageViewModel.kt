package com.ebook.book.download

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.ebook.db.dao.ActiveDownload
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 队列剩余量与全书缓存覆盖率分开统计，重下已缓存的章也会增加剩余量。 */
data class DownloadBookGroup(
    val entryId: String,
    val bookName: String,
    val coverUrl: String,
    val remaining: Int,
    val totalChapters: Int,
    val cachedChapters: Int,
    val activeChapter: ActiveDownload? = null,
    val paused: Boolean = false,
)

sealed interface DownloadCenterStep {
    data object Books : DownloadCenterStep

    data object PickBook : DownloadCenterStep
}

/** 不在架和加载失败分别提供返回和重试入口。 */
sealed interface BookSelectionState {
    data object Loading : BookSelectionState
    data object Absent : BookSelectionState
    data object Failed : BookSelectionState
    data class Ready(val selection: BookChapterSelection) : BookSelectionState
}

/** 阅读器传入的焦点和预勾选都是列表位置，缓存与队列使用章节的持久序号。 */
data class BookChapterSelection(
    val book: DownloadBook,
    val bookName: String,
    val coverUrl: String,
    val chapters: List<ChapterListEntity>,
    val cachedIndices: Set<Int>,
    val queuedIndices: Set<Int>,
    val activeChapterIndex: Int?,
    val initialSelected: Set<Int>,
    val focusChapter: Int = -1,
    val paused: Boolean = false,
)

sealed interface DownloadCenterNotice : UiEffect {
    /** 系统拒绝启动服务时，已入队的任务仍可续跑。 */
    data object StartRestricted : DownloadCenterNotice
    data class LoadFailed(val cause: Throwable) : DownloadCenterNotice
    data class UpdateFailed(val cause: Throwable) : DownloadCenterNotice
    data class EnqueueFailed(val cause: Throwable) : DownloadCenterNotice
}

data class DownloadManageState(
    val groups: List<DownloadBookGroup> = emptyList(),
    val step: DownloadCenterStep = DownloadCenterStep.Books,
    val bookSheet: BookSelectionState? = null,
    val remainingCount: Int = 0,
) : UiState

sealed interface DownloadManageIntent : UiIntent {
    data class OpenBook(val entryId: String, val focusChapter: Int = -1) : DownloadManageIntent
    data object BackToBooks : DownloadManageIntent
    data object RefreshSelection : DownloadManageIntent
    data class ConfirmDownload(val expected: BookChapterSelection, val selected: Set<Int>) : DownloadManageIntent
    data class PauseBook(val book: DownloadBook) : DownloadManageIntent
    data class ResumeBook(val book: DownloadBook) : DownloadManageIntent
    data class CancelBook(val book: DownloadBook) : DownloadManageIntent
}

@HiltViewModel
class DownloadManageViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val downloadRepository: DownloadRepository,
) : MviViewModel<DownloadManageState, DownloadManageIntent, DownloadCenterNotice>(DownloadManageState()) {

    // 两级页面各自串行查询。进度再快也让本轮完成，期间的刷新合并为下一轮。
    private val refreshes = MutableSharedFlow<Unit>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    ).apply { tryEmit(Unit) }
    private var selectionJob: Job? = null
    private val session = DownloadCenterSession()

    init {
        launchQueue {
            downloadRepository.observeRemainingCount().collect { count ->
                setState { copy(remainingCount = count) }
            }
        }
    }

    override fun onFirstLoad() {
        observeGroups()
        launchQueue {
            if (downloadRepository.getNextDownloadTask() != null) resumeService()
        }
        viewModelScope.launch {
            downloadRepository.downloadState.collect(::onDownloadState)
        }
    }

    override fun handleIntent(intent: DownloadManageIntent) {
        when (intent) {
            is DownloadManageIntent.OpenBook -> openBook(intent.entryId, intent.focusChapter)
            DownloadManageIntent.BackToBooks -> backToBooks()
            DownloadManageIntent.RefreshSelection -> refreshes.tryEmit(Unit)
            is DownloadManageIntent.ConfirmDownload -> confirmDownload(intent)
            is DownloadManageIntent.PauseBook -> updateQueue { downloadRepository.pauseBook(intent.book) }
            is DownloadManageIntent.ResumeBook -> updateQueue {
                if (downloadRepository.resumeBook(intent.book)) resumeService()
            }
            is DownloadManageIntent.CancelBook -> updateQueue { downloadRepository.deleteTasksForBook(intent.book) }
        }
    }

    private fun observeGroups() {
        launchQueue(refreshes) {
            val activeId = session.activeId
            val initial = downloadRepository.summaries(activeId)
            val counts = initial.associate { book ->
                book.entryId to downloadRepository.getCacheCoverage(book.noteUrl, book.sourceTag)
            }
            // 扫描文件期间可能已换章。只更新队列摘要，避免重新扫描整本书。
            val books = if (activeId == session.activeId) initial else downloadRepository.summaries(session.activeId)
            val grouped = books.map { book ->
                val coverage = counts[book.entryId]
                    ?: downloadRepository.getCacheCoverage(book.noteUrl, book.sourceTag)
                DownloadBookGroup(
                    entryId = book.entryId,
                    bookName = book.bookName,
                    coverUrl = book.coverUrl,
                    remaining = book.remaining,
                    totalChapters = coverage.total,
                    cachedChapters = coverage.cached,
                    activeChapter = book.active?.takeIf { !book.paused && session.isActive(it.task) },
                    paused = book.paused,
                )
            }
            setState { copy(groups = grouped) }
        }
    }

    private fun onDownloadState(state: DownloadState) {
        session.onDownloadState(state)
        refreshes.tryEmit(Unit)
    }

    private fun resumeService() {
        if (!DownloadService.start(context, DownloadService.buildActionIntent(context, DownloadService.ACTION_RESUME))) {
            sendEffect(DownloadCenterNotice.StartRestricted)
        }
    }

    private fun launchQueue(
        triggers: Flow<Unit> = flowOf(Unit),
        onFailure: (Exception) -> Unit = { sendEffect(DownloadCenterNotice.LoadFailed(it)) },
        action: suspend () -> Unit,
    ): Job = viewModelScope.launch {
        triggers.collect {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                onFailure(e)
            }
        }
    }

    private fun updateQueue(change: suspend () -> Unit) {
        launchQueue(onFailure = { sendEffect(DownloadCenterNotice.UpdateFailed(it)) }) {
            change()
            refreshes.tryEmit(Unit)
        }
    }

    private fun openBook(entryId: String, focusChapter: Int) {
        selectionJob?.cancel()
        setState { copy(step = DownloadCenterStep.PickBook, bookSheet = BookSelectionState.Loading) }
        selectionJob = launchQueue(refreshes, onFailure = {
            setState { copy(bookSheet = BookSelectionState.Failed) }
            sendEffect(DownloadCenterNotice.LoadFailed(it))
        }) {
            val selection = loadSelection(entryId, focusChapter)
            currentCoroutineContext().ensureActive()
            setState { copy(bookSheet = selection) }
        }
    }

    private suspend fun loadSelection(entryId: String, focusChapter: Int): BookSelectionState {
        val full = downloadRepository.getBookFullInfo(entryId) ?: return BookSelectionState.Absent
        val noteUrl = full.bookShelf.noteUrl
        val tag = full.bookShelf.tag
        if (tag == BookShelfEntity.LOCAL_TAG) return BookSelectionState.Absent
        val chapters = full.chapters.sortedBy { it.durChapterIndex }
        val cached = downloadRepository.getCachedIndices(noteUrl, tag, chapters)
        val paused = noteUrl in downloadRepository.getPausedBooks()
        val book = DownloadBook(noteUrl, tag, entryId)
        val tasks = downloadRepository.getTasksByBook(book) ?: return BookSelectionState.Absent
        val queued = tasks.mapTo(mutableSetOf()) { it.durChapterIndex }
        return BookSelectionState.Ready(
            BookChapterSelection(
                book = book,
                bookName = full.info?.name.orEmpty(),
                coverUrl = full.info?.coverUrl.orEmpty(),
                chapters = chapters,
                cachedIndices = cached,
                queuedIndices = queued,
                activeChapterIndex = session.activeChapter(tasks, paused)?.durChapterIndex,
                initialSelected = initialChapterSelection(chapters, cached, queued, focusChapter),
                focusChapter = focusChapter,
                paused = paused,
            )
        )
    }

    private fun backToBooks() {
        selectionJob?.cancel()
        setState { copy(step = DownloadCenterStep.Books, bookSheet = null) }
    }

    private fun confirmDownload(intent: DownloadManageIntent.ConfirmDownload) {
        val selection = (currentState.bookSheet as? BookSelectionState.Ready)?.selection ?: return
        val expected = intent.expected
        // 权限对话框返回期间，选章页可能已经换书或换了目录。
        if (expected.book != selection.book || expected.chapters != selection.chapters) return
        // 授权期间已完成的任务仍按点击时的预览跳过，新入队的也不能重复下发。
        val tasks = ChapterDownloadPlan(expected, intent.selected).tasks(selection.queuedIndices)
        if (tasks.isEmpty()) return
        setState {
            copy(
                bookSheet = BookSelectionState.Ready(
                    session.optimisticEnqueue(
                        selection,
                        queuedIndices = tasks.mapTo(mutableSetOf()) { it.durChapterIndex },
                    )
                )
            )
        }
        launchQueue(onFailure = {
            refreshes.tryEmit(Unit)
            sendEffect(DownloadCenterNotice.EnqueueFailed(it))
        }) {
            if (!downloadRepository.startDownload(selection.book, tasks)) {
                sendEffect(DownloadCenterNotice.StartRestricted)
            }
            refreshes.tryEmit(Unit)
        }
    }
}
