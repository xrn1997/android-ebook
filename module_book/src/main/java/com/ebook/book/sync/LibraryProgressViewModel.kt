package com.ebook.book.sync

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.ebook.api.library.LibraryBook
import com.ebook.api.library.LibraryPosition
import com.ebook.api.library.LibrarySync
import com.ebook.api.utils.CoroutineAdapter
import com.ebook.book.reader.ReaderResume
import com.ebook.common.domain.UserSessionManager
import com.ebook.common.repository.ShelfRepository
import com.ebook.db.entity.BookShelfEntity
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ProgressReview(
    val book: LibraryBook,
    val remote: LibraryPosition?,
    val localUrl: String?,
    val localDate: Long?,
    val localPage: Int?,
    val local: ChapterPosition?,
    val target: ProgressTarget?,
    val targetRef: String?,
) {
    val saved = remote?.let { ChapterPosition.parse(book, it.locator) }
    val unsupported = remote != null && saved == null
    val canUpload = local != null && !unsupported && local != saved
    val canVerify = localUrl == null && book.format in setOf("txt", "epub")

    companion object {
        fun compare(book: LibraryBook, remote: LibraryPosition?, row: BookShelfEntity?): ProgressReview {
            val shelf = row?.takeIf(book::matches)
            val location = remote?.let { ChapterPosition.parse(book, it.locator) }
            val target = if (shelf != null) location?.resolve(shelf) else null
            return ProgressReview(
                book, remote, shelf?.noteUrl, shelf?.finalDate, shelf?.durChapterPage,
                shelf?.let(ChapterPosition::local), target,
                target?.let { shelf?.chapterList?.getOrNull(it.chapter)?.contentRef },
            )
        }
    }
}

internal data class ProgressState(
    val review: ProgressReview? = null,
    val busy: Boolean = false,
    val notice: ProgressNotice? = null,
) : UiState

internal enum class ProgressNotice { FAILED, UNAVAILABLE, CHANGED, UNMATCHED, VERIFIED, UPLOADED }

internal enum class ProgressAction { VERIFY, UPLOAD, READ }

internal sealed interface ProgressIntent : UiIntent {
    data object Refresh : ProgressIntent
    data class Confirm(val action: ProgressAction, val baseline: ProgressReview) : ProgressIntent
}

internal sealed interface ProgressEffect : UiEffect {
    data object Close : ProgressEffect
    data class Read(val resume: ReaderResume) : ProgressEffect
    data class Failure(val cause: Throwable) : ProgressEffect
}

@HiltViewModel
internal class LibraryProgressViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val sessions: UserSessionManager,
    private val api: LibrarySync,
    private val shelves: ShelfRepository,
    private val files: dagger.Lazy<LibraryFiles>,
) : MviViewModel<ProgressState, ProgressIntent, ProgressEffect>(ProgressState()) {
    private val expectedUser = savedState.get<Long>("reader_id") ?: 0L
    private val bookId = savedState.get<Long>("book_id") ?: 0L
    private var work: Job? = null
    private var closed = false

    internal fun active(): Boolean = !closed && expectedUser > 0 && bookId > 0 &&
        sessions.currentUser.value?.userId == expectedUser

    override fun onFirstLoad() {
        viewModelScope.launch {
            sessions.currentUser.map { it?.userId }.distinctUntilChanged().collect { user ->
                if (closed) return@collect
                if (user != expectedUser || !active()) {
                    closed = true
                    work?.cancel()
                    setState { ProgressState() }
                    sendEffect(ProgressEffect.Close)
                } else handleIntent(ProgressIntent.Refresh)
            }
        }
    }

    override fun handleIntent(intent: ProgressIntent) {
        if (currentState.busy || !active()) return
        val confirm = intent as? ProgressIntent.Confirm
        if (confirm != null && confirm.baseline != currentState.review) return
        setState { copy(busy = true, notice = null) }
        work = viewModelScope.launch {
            try {
                val book = api.book(bookId)
                ensureReader()
                if (!book.supportsProgress()) {
                    setState { ProgressState(notice = ProgressNotice.UNAVAILABLE) }
                    return@launch
                }
                val position = api.position(bookId)
                ensureReader()
                val row = shelfFor(book)
                val review = withContext(Dispatchers.Default) { ProgressReview.compare(book, position, row) }
                ensureReader()
                when {
                    confirm == null -> show(review)
                    confirm.baseline != review -> show(review, ProgressNotice.CHANGED)
                    else -> apply(confirm.action, review, row)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                ensureReader()
                val code = (error as? CoroutineAdapter.ApiException)?.code
                when (code) {
                    "A0409" -> setState { ProgressState(notice = ProgressNotice.CHANGED) }
                    "A0404" -> setState { ProgressState(notice = ProgressNotice.UNAVAILABLE) }
                    else -> {
                        setState { ProgressState(notice = ProgressNotice.FAILED) }
                        sendEffect(ProgressEffect.Failure(error))
                    }
                }
            } finally {
                if (active()) setState { copy(busy = false) }
            }
        }
    }

    private suspend fun apply(action: ProgressAction, review: ProgressReview, row: BookShelfEntity?) {
        when (action) {
            ProgressAction.UPLOAD -> if (review.canUpload) {
                val saved = api.savePosition(
                    bookId, review.remote?.revision ?: 0L, checkNotNull(review.local).locator(),
                )
                ensureReader()
                show(ProgressReview.compare(review.book, saved, row), ProgressNotice.UPLOADED)
            }
            ProgressAction.READ -> if (row != null && review.target != null) {
                sendEffect(ProgressEffect.Read(review.target.resume(row)))
            }
            ProgressAction.VERIFY -> if (review.canVerify) {
                val matched = files.get().verifyOriginal(review.book)
                ensureReader()
                val verified = if (matched) shelfFor(review.book) else null
                ensureReader()
                show(
                    ProgressReview.compare(review.book, review.remote, verified),
                    if (verified == null) ProgressNotice.UNMATCHED else ProgressNotice.VERIFIED,
                )
            }
        }
    }

    private fun show(review: ProgressReview, notice: ProgressNotice? = null) {
        setState { copy(review = review, notice = notice) }
    }

    private suspend fun shelfFor(book: LibraryBook): BookShelfEntity? = withContext(Dispatchers.IO) {
        val url = if (book.format == "network") book.url else {
            shelves.getAllBooks().singleOrNull(book::matches)?.noteUrl ?: return@withContext null
        }
        shelves.getBookWithDetails(url)?.takeIf(book::matches)
    }

    private suspend fun ensureReader() {
        currentCoroutineContext().ensureActive()
        if (!active()) throw CancellationException()
    }
}
