package com.ebook.book.detail

import androidx.lifecycle.viewModelScope
import com.ebook.common.analyze.source.SourceResolver
import com.ebook.common.repository.BookShelfEvent
import com.ebook.common.repository.ChapterSyncResult
import com.ebook.common.repository.ChapterTocSync
import com.ebook.common.repository.ShelfEntryFetcher
import com.ebook.common.repository.ShelfRepository
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.SearchBookEntity
import com.ebook.source.analyze.BookSourceNotFoundException
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import com.xrn1997.common.util.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 详情页用户意图。 */
sealed interface BookDetailIntent : UiIntent {
    data class InitFromBookShelf(val entryId: String) : BookDetailIntent
    data class InitFromSearch(val searchBook: SearchBookEntity) : BookDetailIntent
    data object RetryLoad : BookDetailIntent
    data object AddToBookShelf : BookDetailIntent
    data object RemoveFromBookShelf : BookDetailIntent
}

/** 详情页一次性副作用。 */
sealed interface BookDetailEffect : UiEffect {
    data class ShowNotice(val notice: BookDetailNotice) : BookDetailEffect
    data object Finish : BookDetailEffect
}

sealed interface BookDetailNotice {
    data class ChaptersAppended(val count: Int) : BookDetailNotice
    data class AddShelfFailed(val cause: Throwable) : BookDetailNotice
    data class RemoveShelfFailed(val cause: Throwable) : BookDetailNotice
    data class SourceInvalid(val cause: Throwable) : BookDetailNotice
}

data class BookDetailUiState(
    val searchBook: SearchBookEntity? = null,
    val bookShelf: BookShelfEntity? = null,
    val loading: Boolean = true,
    val loadError: Boolean = false,
    val saving: Boolean = false,
    val tocDiverged: Boolean = false,
) : UiState {
    val inBookShelf get() = !bookShelf?.entryId.isNullOrEmpty()
    val canChangeShelf get() = !loading && !loadError && !saving && bookShelf?.bookInfo != null
    val canRead get() = canChangeShelf && !bookShelf?.chapterList.isNullOrEmpty()
    val editableBook get() = bookShelf?.takeIf { inBookShelf && canChangeShelf }
}

@HiltViewModel
class BookDetailViewModel @Inject constructor(
    private val bookShelfRepository: ShelfRepository,
    sourceResolver: SourceResolver,
    private val chapterTocSync: ChapterTocSync,
) : MviViewModel<BookDetailUiState, BookDetailIntent, BookDetailEffect>(BookDetailUiState()) {
    private val fetcher = ShelfEntryFetcher(sourceResolver)
    private var shelfEntryId: String? = null
    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            bookShelfRepository.bookShelfEvents.collect { event ->
                when (event) {
                    is BookShelfEvent.Added -> if (event.bookShelf.noteUrl == currentState.searchBook?.noteUrl) {
                        // 初读或网络请求仍可能在途，不能让旧版本覆盖刚入架的条目。
                        loadJob?.cancel()
                        shelfEntryId = event.bookShelf.entryId
                        setState { BookDetailUiState(bookShelf = event.bookShelf, loading = false) }
                    }
                    is BookShelfEvent.Removed -> if (event.bookShelf.entryId == (shelfEntryId ?: currentState.bookShelf?.entryId)) {
                        loadJob?.cancel()
                        sendEffect(BookDetailEffect.Finish)
                    }
                    is BookShelfEvent.MatchMetaUpdated,
                    is BookShelfEvent.ProgressUpdated,
                    is BookShelfEvent.ChaptersUpdated -> Unit
                }
            }
        }
    }

    override fun handleIntent(intent: BookDetailIntent) {
        when (intent) {
            is BookDetailIntent.InitFromBookShelf -> open(entryId = intent.entryId)
            is BookDetailIntent.InitFromSearch -> open(search = intent.searchBook)
            BookDetailIntent.RetryLoad -> if (currentState.loadError) load()
            BookDetailIntent.AddToBookShelf -> changeShelf(add = true)
            BookDetailIntent.RemoveFromBookShelf -> changeShelf(add = false)
        }
    }

    private fun open(entryId: String? = null, search: SearchBookEntity? = null) {
        if (shelfEntryId != null || currentState.searchBook != null) return
        shelfEntryId = entryId
        setState { copy(searchBook = search) }
        load()
    }

    private fun load() {
        val entryId = shelfEntryId
        val search = currentState.searchBook
        setState { copy(loading = true, loadError = false, tocDiverged = false) }
        loadJob = viewModelScope.launch {
            try {
                val url = search?.noteUrl ?: bookShelfRepository.findEntryUrl(checkNotNull(entryId))
                val stored = url?.let { bookShelfRepository.getBookWithDetails(it) }
                    ?.takeIf { entryId == null || it.entryId == entryId }
                ensureActive()
                when {
                    stored != null -> {
                        checkNotNull(stored.bookInfo)
                        setState { copy(bookShelf = stored, loading = false) }
                        if (search == null || stored.tag == search.tag) refresh(stored, force = search != null)
                    }
                    search != null -> {
                        val entry = fetch(search)
                        ensureActive()
                        setState { copy(bookShelf = entry, loading = false) }
                    }
                    else -> sendEffect(BookDetailEffect.Finish)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                Logger.e(TAG, "读取书籍详情失败（${e.javaClass.simpleName}）")
                setState { copy(loading = false, loadError = bookShelf == null) }
                if (e is BookSourceNotFoundException) {
                    sendEffect(BookDetailEffect.ShowNotice(BookDetailNotice.SourceInvalid(e)))
                }
            }
        }
    }

    private suspend fun fetch(search: SearchBookEntity): BookShelfEntity {
        val parsed = fetcher.fetch(search, openedAt = System.currentTimeMillis())
        // 网络请求期间可能已从其他入口入架。
        val entry = bookShelfRepository.getBookWithDetails(search.noteUrl) ?: parsed
        checkNotNull(entry.bookInfo)
        return entry
    }

    private suspend fun refresh(shelf: BookShelfEntity, force: Boolean) {
        val result = chapterTocSync.syncChaptersFromSource(shelf, force)
        currentCoroutineContext().ensureActive()
        when (result) {
            is ChapterSyncResult.Appended -> {
                val current = bookShelfRepository.getBookWithDetails(shelf.noteUrl) ?: return
                currentCoroutineContext().ensureActive()
                if (current.entryId != shelf.entryId) return
                setState { copy(bookShelf = current) }
                sendEffect(BookDetailEffect.ShowNotice(BookDetailNotice.ChaptersAppended(result.appended.size)))
            }
            ChapterSyncResult.Diverged -> setState { copy(tocDiverged = true) }
            is ChapterSyncResult.Failed -> Logger.e(TAG, "更新目录失败（${result.cause.javaClass.simpleName}），保留已加载的目录")
            ChapterSyncResult.StaleEntry,
            ChapterSyncResult.UpToDate,
            ChapterSyncResult.Throttled,
            ChapterSyncResult.NotNetworkBook -> Unit
        }
    }

    private fun changeShelf(add: Boolean) {
        val state = currentState
        val shelf = state.bookShelf ?: return
        if (!state.canChangeShelf || state.inBookShelf == add) return
        setState { copy(saving = true) }
        viewModelScope.launch {
            try {
                if (add) {
                    val stored = bookShelfRepository.addToShelf(shelf)
                    setState { if (saving) copy(bookShelf = stored, saving = false) else this }
                } else {
                    bookShelfRepository.removeFromShelf(shelf)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!currentState.saving) return@launch
                setState { copy(saving = false) }
                val notice = if (add) BookDetailNotice.AddShelfFailed(e) else BookDetailNotice.RemoveShelfFailed(e)
                sendEffect(BookDetailEffect.ShowNotice(notice))
            }
        }
    }
}
