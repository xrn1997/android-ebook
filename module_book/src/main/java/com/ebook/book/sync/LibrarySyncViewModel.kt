package com.ebook.book.sync

import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.ebook.api.library.LibraryBook
import com.ebook.api.library.LibraryCatalog
import com.ebook.api.library.LibraryComment
import com.ebook.api.library.LibraryGrant
import com.ebook.api.library.LibrarySharing
import com.ebook.api.utils.CoroutineAdapter
import com.ebook.book.importer.DuplicateResolution
import com.ebook.book.importer.ImportDuplicateState
import com.ebook.book.importer.ImportNotice
import com.ebook.book.importer.RestoreOutcome
import com.ebook.book.validComment
import com.ebook.common.analyze.source.SourceBinding
import com.ebook.common.analyze.source.SourceResolver
import com.ebook.common.domain.SessionReader
import com.ebook.common.domain.SignedInUser
import com.ebook.common.repository.ShelfRepository
import com.ebook.db.entity.BookShelfEntity
import com.ebook.db.entity.SearchBookEntity
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import dagger.hilt.android.lifecycle.HiltViewModel
import java.net.URI
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ShelfLink(val title: String, val author: String, val tag: String, val url: String)

data class BookAccess(val readers: List<LibraryGrant> = emptyList(), val failed: Boolean = false)

/** 确认操作绑定在当前会话和书上；相同 UID 重新登录也须重新确认。 */
data class OwnedBook(val sessionId: String, val bookId: Long)

data class LibrarySyncState(
    val userId: Long = 0,
    val sessionId: String = UUID.randomUUID().toString(),
    val books: List<LibraryBook> = emptyList(),
    val links: List<ShelfLink> = emptyList(),
    val discussion: LibraryBook? = null,
    val access: BookAccess? = null,
    val comments: List<LibraryComment> = emptyList(),
    val draft: String = "",
    val busy: Boolean = false,
    val failed: Boolean = false,
    val duplicate: ImportDuplicateState.Detected? = null,
) : UiState {
    val ownedBook: OwnedBook?
        get() = discussion?.takeIf { userId > 0 && it.owned && it in books && !failed }
            ?.let { OwnedBook(sessionId, it.id) }

    fun canDeleteComment(comment: LibraryComment): Boolean =
        userId > 0 && !failed && discussion != null && discussion in books &&
            comment in comments && (comment.userId == userId || ownedBook != null)

    fun allows(change: LibraryIntent.Share): Boolean {
        val book = discussion ?: return false
        val list = access ?: return false
        if (list.failed || change.target != ownedBook || !canGrant(book, userId, change.userId)) return false
        return list.readers.any { it.userId == change.userId } != change.enabled
    }
}

sealed interface LibraryIntent : UiIntent {
    data object Refresh : LibraryIntent
    data class Upload(val sessionId: String, val uri: Uri) : LibraryIntent
    data class Save(val sessionId: String, val book: LibraryBook, val destination: Uri) : LibraryIntent
    data class Restore(val book: LibraryBook) : LibraryIntent
    data class Resolve(
        val expected: ImportDuplicateState.Detected,
        val decision: DuplicateResolution,
    ) : LibraryIntent
    data class UploadLink(val link: ShelfLink) : LibraryIntent
    data class OpenLink(val book: LibraryBook) : LibraryIntent
    data class Discuss(val book: LibraryBook) : LibraryIntent
    data object CloseDiscussion : LibraryIntent
    data class ManageAccess(val target: OwnedBook) : LibraryIntent
    data object CloseAccess : LibraryIntent
    data class Share(val target: OwnedBook, val userId: Long, val enabled: Boolean) : LibraryIntent
    data class DeleteBook(val target: OwnedBook) : LibraryIntent
    data class Edit(val draft: String) : LibraryIntent
    data object Post : LibraryIntent
    data class Delete(val comment: LibraryComment) : LibraryIntent
}

sealed interface LibraryEffect : UiEffect {
    data object Uploaded : LibraryEffect
    data object Saved : LibraryEffect
    data object Imported : LibraryEffect
    data object AlreadyPresent : LibraryEffect
    data object OriginalConflict : LibraryEffect
    data object ImportBusy : LibraryEffect
    data object SourceNeeded : LibraryEffect
    data object LinkRejected : LibraryEffect
    data object BookDeleted : LibraryEffect
    data class Open(val sessionId: String, val book: SearchBookEntity) : LibraryEffect
    data class AccessChanged(val enabled: Boolean) : LibraryEffect
    data class Merge(val notice: ImportNotice) : LibraryEffect
    data class Failure(val cause: Throwable) : LibraryEffect
}

internal fun LibraryBook.supportsProgress() = format == "txt" || format == "epub" || format == "network"

internal fun canGrant(book: LibraryBook, ownerId: Long, receiverId: Long): Boolean =
    book.owned && ownerId > 0 && receiverId > 0 && ownerId != receiverId

/** 访客不能借他人分享的地址，把本机该源的请求头发送到另一站点。 */
internal fun LibraryBook.canOpenLink(): Boolean {
    if (format != "network") return false
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    val origin = runCatching { URI(sourceTag) }.getOrNull() ?: return false
    fun URI.web() = !host.isNullOrBlank() && scheme?.lowercase() in setOf("http", "https") && userInfo == null
    fun URI.effectivePort() = if (port >= 0) port else if (scheme.equals("https", true)) 443 else 80
    return uri.web() && origin.web() && (owned || (
        uri.scheme.equals(origin.scheme, true) && uri.host.equals(origin.host, true) &&
            uri.effectivePort() == origin.effectivePort()
        ))
}

@HiltViewModel
class LibrarySyncViewModel @Inject constructor(
    private val sessions: SessionReader,
    private val catalog: LibraryCatalog,
    private val sharing: LibrarySharing,
    private val files: LibraryFiles,
    private val shelf: ShelfRepository,
    private val resolver: SourceResolver,
) : MviViewModel<LibrarySyncState, LibraryIntent, LibraryEffect>(LibrarySyncState()) {
    private var owner: SignedInUser? = null
    private var work: Job? = null
    private var choice: CompletableDeferred<DuplicateResolution>? = null

    override fun onFirstLoad() {
        viewModelScope.launch {
            sessions.currentUser.collect { user ->
                owner = user
                val userId = user?.userId ?: 0L
                work?.cancel()
                val fresh = LibrarySyncState(userId = userId)
                setState { fresh }
                if (userId > 0) handleIntent(LibraryIntent.Refresh)
            }
        }
    }

    private suspend fun chooseDuplicate(detected: ImportDuplicateState.Detected): DuplicateResolution =
        withContext(Dispatchers.Main.immediate) {
            ensureSession()
            val pending = CompletableDeferred<DuplicateResolution>()
            choice = pending
            setState { copy(duplicate = detected) }
            try {
                pending.await()
            } finally {
                if (choice === pending) {
                    choice = null
                    setState { copy(duplicate = null) }
                }
            }
        }

    override fun handleIntent(intent: LibraryIntent) {
        val state = currentState
        if (state.userId <= 0L || sessions.currentUser.value !== owner) return
        // 恢复原件会挂起等待处置。仅匹配当前待处理项的答复可以穿过忙碌状态。
        if (state.busy && intent !is LibraryIntent.Resolve) return
        val selected = state.discussion
        when (intent) {
            LibraryIntent.Refresh -> runAction(loading = true) { refresh(selected) }
            is LibraryIntent.Upload -> if (intent.sessionId == state.sessionId) {
                runAction { uploaded(files.upload(intent.uri)) }
            }
            is LibraryIntent.Save -> if (intent.sessionId == state.sessionId && intent.book in state.books) {
                runAction {
                    files.save(intent.book, intent.destination)
                    ensureSession()
                    sendEffect(LibraryEffect.Saved)
                }
            }
            is LibraryIntent.Restore -> if (intent.book in state.books) runAction { restore(intent.book) }
            is LibraryIntent.Resolve -> {
                val pending = state.duplicate ?: return
                if (pending === intent.expected && intent.decision in pending.available) choice?.complete(intent.decision)
            }
            is LibraryIntent.UploadLink -> if (intent.link in state.links) runAction { uploadLink(intent.link) }
            is LibraryIntent.OpenLink -> if (intent.book in state.books) runAction { openLink(intent.book) }
            is LibraryIntent.Discuss -> if (intent.book in state.books) runAction(loading = true) {
                setState { withoutDiscussion().copy(discussion = intent.book) }
                refresh(intent.book)
            }
            LibraryIntent.CloseDiscussion -> setState { withoutDiscussion() }
            is LibraryIntent.ManageAccess -> if (intent.target == state.ownedBook) {
                runAction { refreshAccess(intent.target.bookId) }
            }
            LibraryIntent.CloseAccess -> setState { copy(access = null) }
            is LibraryIntent.Share -> if (state.allows(intent)) runAction { share(intent) }
            is LibraryIntent.DeleteBook -> if (intent.target == state.ownedBook && state.access == null) {
                runAction(loading = true) { deleteBook(intent.target.bookId) }
            }
            is LibraryIntent.Edit -> setState { copy(draft = intent.draft) }
            LibraryIntent.Post -> {
                val text = state.draft.trim()
                if (selected != null && text.validComment()) runAction { post(selected.id, text) }
            }
            is LibraryIntent.Delete -> if (selected != null && state.canDeleteComment(intent.comment)) {
                runAction { deleteComment(selected.id, intent.comment.id) }
            }
        }
    }

    private suspend fun restore(book: LibraryBook) {
        val result = files.restore(book, ::chooseDuplicate)
        ensureSession()
        val effect = when (result) {
            RestoreOutcome.Busy -> LibraryEffect.ImportBusy
            RestoreOutcome.Imported -> LibraryEffect.Imported
            RestoreOutcome.AlreadyPresent -> LibraryEffect.AlreadyPresent
            RestoreOutcome.OriginalConflict -> LibraryEffect.OriginalConflict
            is RestoreOutcome.Merged -> LibraryEffect.Merge(result.notice)
            RestoreOutcome.Skipped -> return
        }
        sendEffect(effect)
    }

    private suspend fun uploadLink(link: ShelfLink) {
        val known = catalog.sources().any { it.tag == link.tag }
        ensureSession()
        if (!known) sendEffect(LibraryEffect.SourceNeeded)
        else uploaded(catalog.saveLink(link.title, link.author, link.tag, link.url))
    }

    private suspend fun share(change: LibraryIntent.Share) {
        sharing.share(change.target.bookId, change.userId, change.enabled)
        ensureSession()
        sendEffect(LibraryEffect.AccessChanged(change.enabled))
        refreshAccess(change.target.bookId)
    }

    private suspend fun deleteBook(bookId: Long) {
        catalog.deleteBook(bookId)
        ensureSession()
        setState { withoutDiscussion().copy(books = books.filterNot { it.id == bookId }) }
        sendEffect(LibraryEffect.BookDeleted)
        refresh(null)
    }

    private suspend fun post(bookId: Long, text: String) {
        val added = sharing.comment(bookId, text)
        ensureSession()
        setState { copy(comments = listOf(added) + comments, draft = "") }
    }

    private suspend fun deleteComment(bookId: Long, commentId: Long) {
        sharing.deleteComment(bookId, commentId)
        ensureSession()
        setState { copy(comments = comments.filterNot { it.id == commentId }) }
    }

    private fun LibrarySyncState.withoutDiscussion() = copy(
        discussion = null, access = null, comments = emptyList(), draft = "", failed = false,
    )

    private suspend fun refreshAccess(bookId: Long) {
        setState { copy(access = BookAccess()) }
        val readers = sharing.grants(bookId)
        ensureSession()
        setState { copy(access = BookAccess(readers)) }
    }

    /** 防止已取消的调用迟到，或会话流尚未投递新 UID 时续发下一个请求。 */
    private suspend fun ensureSession() {
        currentCoroutineContext().ensureActive()
        if (sessions.currentUser.value !== owner) throw CancellationException()
    }

    private fun runAction(loading: Boolean = false, action: suspend () -> Unit) {
        val sessionId = currentState.sessionId
        setState { copy(busy = true) }
        work = viewModelScope.launch(checkNotNull(owner).session) {
            try {
                ensureSession()
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (currentState.sessionId != sessionId || sessions.currentUser.value !== owner) return@launch
                when {
                    currentState.access != null -> setState { copy(access = BookAccess(failed = true)) }
                    currentState.discussion != null && e is CoroutineAdapter.ApiException && e.code == "A0404" ->
                        setState { withoutDiscussion().copy(failed = true, books = emptyList()) }
                    loading ->
                        setState { copy(failed = true, comments = emptyList()) }
                }
                sendEffect(LibraryEffect.Failure(e))
            } finally {
                if (currentState.sessionId == sessionId) {
                    setState { copy(busy = false, duplicate = null) }
                }
            }
        }
    }

    private suspend fun uploaded(book: LibraryBook) {
        ensureSession()
        setState { copy(books = listOf(book) + books.filterNot { it.id == book.id }) }
        sendEffect(LibraryEffect.Uploaded)
    }

    private suspend fun refresh(selected: LibraryBook?) {
        if (selected == null) {
            val books = catalog.books()
            val links = shelf.observeBookShelf().first().mapNotNull { row ->
                val info = row.bookInfo ?: return@mapNotNull null
                if (row.tag == BookShelfEntity.LOCAL_TAG) null
                else ShelfLink(info.name, info.author, row.tag, row.noteUrl)
            }
            ensureSession()
            setState { copy(books = books, links = links, failed = false) }
        } else {
            val comments = sharing.comments(selected.id).sortedByDescending { it.id }
            ensureSession()
            setState { copy(comments = comments, failed = false) }
        }
    }

    private suspend fun openLink(book: LibraryBook) {
        if (!book.canOpenLink() || shelf.getBookByUrl(book.url)?.let { it.tag != book.sourceTag } == true) {
            sendEffect(LibraryEffect.LinkRejected)
            return
        }
        val binding = withContext(Dispatchers.IO) { resolver.resolveSource(book.sourceTag) }
        if (binding !is SourceBinding.Found) {
            sendEffect(LibraryEffect.SourceNeeded)
            return
        }
        ensureSession()
        sendEffect(LibraryEffect.Open(currentState.sessionId, SearchBookEntity(
            noteUrl = book.url, tag = book.sourceTag, name = book.title, author = book.author,
        )))
    }
}
