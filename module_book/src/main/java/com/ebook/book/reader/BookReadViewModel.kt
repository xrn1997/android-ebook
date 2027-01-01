package com.ebook.book.reader

import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.ebook.book.importer.BookImportRepository
import com.ebook.common.repository.ChapterTocSync
import com.ebook.common.repository.ContentReader
import com.ebook.common.repository.ShelfRepository
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.ChapterListEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.db.event.DBCode
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import com.xrn1997.common.util.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class BookReadState(
    val requestId: Long = 0,
    val importing: Boolean = false,
    val switchingTo: String? = null,
    val switchFailure: Throwable? = null,
    val shelf: BookShelfEntity? = null,
    val chapterIndex: Int = 0,
    val pageIndex: Int = DBCode.BookContentView.DUR_PAGE_INDEX_BEGIN,
    val inShelf: Boolean = false,
) : UiState {
    val chapterCount: Int get() = shelf?.chapterList?.size ?: 0
    val needsSource: Boolean get() = inShelf && shelf != null && chapterCount == 0 && shelf.tag != BookShelfEntity.LOCAL_TAG
    val chapterTitle: String? get() = shelf?.chapterList?.getOrNull(chapterIndex)?.durChapterName

    /** 滑条位置以章数封顶：越界的实时章不应把滑条拖出轨道。 */
    val sliderValue: Float
        get() = (chapterIndex + 1).coerceIn(1, chapterCount.coerceAtLeast(1)).toFloat()
}

data class ReaderPosition(
    val ref: String,
    val page: Int,
    val anchor: ReaderTextAnchor?,
)

sealed interface BookReadIntent : UiIntent {
    data class AdoptBook(val shelf: BookShelfEntity) : BookReadIntent
    data class OpenFromStore(
        val noteUrl: String?,
        val entryId: String,
        val position: ReaderPosition? = null,
        val fromShelf: Boolean = false,
    ) : BookReadIntent
    data class Import(val uri: Uri) : BookReadIntent
    data object OpenSourceSwitch : BookReadIntent
    data class SwitchSource(val requestId: Long, val target: SearchBookEntity) : BookReadIntent
    data class UpdateProgress(val chapterIndex: Int, val pageIndex: Int) : BookReadIntent
    data class PageDisplayed(val visible: ReaderPageUi.Loaded) : BookReadIntent
    data class SaveProgress(val visible: ReaderPageUi.Loaded?) : BookReadIntent
    data object AddToShelf : BookReadIntent
    data object OpenDownloads : BookReadIntent
    data object RefreshCurrentChapter : BookReadIntent
}

enum class ReaderOperation { OPEN, IMPORT, ADD, SAVE, REFRESH }

sealed interface BookReadEffect : UiEffect {
    val requestId: Long

    data class Failed(
        override val requestId: Long,
        val operation: ReaderOperation,
        val cause: Exception? = null,
    ) : BookReadEffect

    data class SourceSwitched(override val requestId: Long, val previousChapter: Int) : BookReadEffect
    data class OpenDownloads(override val requestId: Long) : BookReadEffect
    data class PageRefreshed(override val requestId: Long, val chapterIndex: Int) : BookReadEffect
}

@HiltViewModel
class BookReadViewModel internal constructor(
    private val gateway: ReaderSessionGateway,
    private val importBook: suspend (Uri) -> BookShelfEntity,
) : MviViewModel<BookReadState, BookReadIntent, BookReadEffect>(BookReadState()) {
    @Inject
    constructor(
        shelves: ShelfRepository,
        content: ContentReader,
        toc: ChapterTocSync,
        importer: BookImportRepository,
    ) : this(RepositoryReaderSessionGateway(shelves, content, toc), importer::import)

    private var session = ReaderSession(gateway)
    private var work = bookScope()
    private var requestId = 0L
    private var pendingOpen: Pair<String?, String>? = null
    private var adding: Job? = null
    private var refreshing: Job? = null

    private fun bookScope() = CoroutineScope(
        viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext.job)
    )

    override fun handleIntent(intent: BookReadIntent) {
        when (intent) {
            is BookReadIntent.AdoptBook -> {
                startBook()
                session.adopt(intent.shelf)
                publish()
            }
            is BookReadIntent.OpenFromStore -> {
                startBook()
                pendingOpen = intent.noteUrl to intent.entryId
                runForBook(ReaderOperation.OPEN) { id ->
                    val opened = try {
                        openFromStore(intent.noteUrl, intent.entryId, intent.position, intent.fromShelf)
                    } finally {
                        // 失败时尚无书架快照，退出页无法据此清理冷启动标记。
                        if (currentCoroutineContext().isActive && state.value.shelf == null) {
                            gateway.clearReading(intent.noteUrl, intent.entryId)
                        }
                    }
                    if (!opened) sendEffect(BookReadEffect.Failed(id, ReaderOperation.OPEN))
                }
            }
            is BookReadIntent.Import -> {
                startBook(importing = true)
                runForBook(ReaderOperation.IMPORT) { id ->
                    val shelf = importBook(intent.uri)
                    currentCoroutineContext().ensureActive()
                    if (!restore(shelf)) sendEffect(BookReadEffect.Failed(id, ReaderOperation.IMPORT))
                }
            }
            BookReadIntent.OpenSourceSwitch -> setState { copy(switchFailure = null) }
            is BookReadIntent.SwitchSource -> switchSource(intent)
            is BookReadIntent.UpdateProgress -> {
                session.updateProgress(intent.chapterIndex, intent.pageIndex)
                publish()
            }
            is BookReadIntent.PageDisplayed -> {
                session.pageDisplayed(intent.visible)
                if (session.state.value.pageIndex != uiState.value.pageIndex) publish()
            }
            is BookReadIntent.SaveProgress -> save(intent.visible)
            BookReadIntent.AddToShelf, BookReadIntent.OpenDownloads -> {
                if (adding?.isActive == true) return
                adding = runForBook(ReaderOperation.ADD) { id ->
                    if (addToShelf() && intent == BookReadIntent.OpenDownloads) {
                        currentCoroutineContext().ensureActive()
                        publish()
                        sendEffect(BookReadEffect.OpenDownloads(id))
                    }
                }
            }
            BookReadIntent.RefreshCurrentChapter -> {
                if (refreshing?.isActive == true) return
                refreshing = runForBook(ReaderOperation.REFRESH) { id ->
                    refreshCurrentChapter()?.let { chapter ->
                        sendEffect(BookReadEffect.PageRefreshed(id, chapter))
                    }
                }
            }
        }
    }

    private fun switchSource(intent: BookReadIntent.SwitchSource) {
        if (intent.requestId != requestId || currentState.switchingTo != null) return
        val old = session.shelfAtCurrentPosition() ?: return
        setState { copy(switchingTo = intent.target.noteUrl, switchFailure = null) }
        work.launch {
            val next = try {
                gateway.switchSource(old, intent.target).getOrThrow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive) setState { copy(switchingTo = null, switchFailure = e) }
                return@launch
            }
            currentCoroutineContext().ensureActive()
            val previousWork = resetBook()
            session.adoptAfterSourceSwitch(next)
            publish()
            sendEffect(BookReadEffect.SourceSwitched(requestId, old.durChapter))
            previousWork.cancel()
        }
    }

    private fun startBook(importing: Boolean = false) {
        resetBook(importing).cancel()
    }

    private fun resetBook(importing: Boolean = false): CoroutineScope {
        val previous = work
        work = bookScope()
        session = ReaderSession(gateway)
        pendingOpen = null
        requestId++
        setState { BookReadState(requestId = this@BookReadViewModel.requestId, importing = importing) }
        return previous
    }

    internal fun clearReadingMarker() {
        val shelf = uiState.value.shelf
        if (shelf != null) {
            gateway.clearReading(shelf.noteUrl, shelf.entryId)
        } else {
            val (noteUrl, entryId) = pendingOpen ?: return
            pendingOpen = null
            gateway.clearReading(noteUrl, entryId)
        }
    }

    private fun runForBook(operation: ReaderOperation, block: suspend ReaderSession.(Long) -> Unit): Job {
        val target = session
        val id = requestId
        return work.launch {
            try {
                target.block(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive) sendEffect(BookReadEffect.Failed(id, operation, e))
            } finally {
                if (target === session) publish()
            }
        }
    }

    // 在 onPause 同步取得可保存的页并进入仓库队列。退出取消页面任务时，给已提交的写入有限收尾时间。
    private fun save(visible: ReaderPageUi.Loaded?) {
        val target = session
        val id = requestId
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable) {
                    withTimeoutOrNull(SAVE_TIMEOUT_MS) { target.saveProgress(visible) }
                        ?: throw IOException("保存进度超时")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "阅读进度未保存")
                if (isActive) sendEffect(BookReadEffect.Failed(id, ReaderOperation.SAVE, e))
            }
        }
    }

    private fun publish() {
        val snapshot = session.state.value
        if (snapshot.shelf != null) pendingOpen = null
        setState {
            snapshot.copy(
                requestId = this@BookReadViewModel.requestId,
                switchingTo = switchingTo,
                switchFailure = switchFailure,
            )
        }
    }

    internal fun position() = session.position()
    internal suspend fun loadChapter(index: Int): ReaderChapterText? = session.loadChapter(index)
    internal fun chapterAt(index: Int): ChapterListEntity? = session.chapterAt(index)

    internal suspend fun appendIfAtTail(): ReaderAppendResult {
        val target = session
        val result = target.appendIfAtTail()
        if (session !== target) return ReaderAppendResult.Skipped
        publish()
        return result
    }

    companion object {
        const val TAG = "BookReadViewModel"
        private const val SAVE_TIMEOUT_MS = 5_000L
    }
}
