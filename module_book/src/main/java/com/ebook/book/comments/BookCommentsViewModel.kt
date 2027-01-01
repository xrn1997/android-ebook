package com.ebook.book.comments

import androidx.lifecycle.viewModelScope
import com.ebook.book.validComment
import com.ebook.common.domain.BookComment
import com.ebook.common.domain.SessionReader
import com.ebook.common.repository.CommentRepository
import com.ebook.common.ui.CommentFeed
import com.ebook.common.ui.CommentFeedState
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.OverlayState
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

data class BookCommentsState(
    val feed: CommentFeedState = CommentFeedState(),
    // 缺少明确的主键时只展示评论。
    val draft: String? = null,
) : OverlayState by feed

sealed interface BookCommentsIntent : UiIntent {
    data class Init(val comment: BookComment, val commentKeys: List<String>) : BookCommentsIntent
    data object Refresh : BookCommentsIntent
    data object LoadMore : BookCommentsIntent
    data object RetryLoadMore : BookCommentsIntent
    data class EditDraft(val text: String) : BookCommentsIntent
    data object Send : BookCommentsIntent
    data class DeleteComment(val id: Long) : BookCommentsIntent
}

/** 章节评论页一次性副作用。 */
sealed interface BookCommentsEffect : UiEffect {
    data class ReportError(val error: Throwable) : BookCommentsEffect
    data object Close : BookCommentsEffect
    data object InvalidComment : BookCommentsEffect
    data object CommentDeleted : BookCommentsEffect
    data object AddCommentSucceeded : BookCommentsEffect
}

@HiltViewModel
class BookCommentsViewModel @Inject constructor(
    private val commentRepository: CommentRepository,
    sessions: SessionReader,
) : MviViewModel<BookCommentsState, BookCommentsIntent, BookCommentsEffect>(BookCommentsState()) {
    private var entry: BookCommentsIntent.Init? = null
    private val feed = CommentFeed(
        viewModelScope, sessions,
        fetch = { page -> commentRepository.getComments(entry?.commentKeys.orEmpty(), page) },
        publish = { state -> setState { copy(feed = state) } },
        report = { sendEffect(BookCommentsEffect.ReportError(it)) },
        close = {
            setState { BookCommentsState() }
            sendEffect(BookCommentsEffect.Close)
        },
    )

    override fun handleIntent(intent: BookCommentsIntent) {
        when (intent) {
            is BookCommentsIntent.Init -> if (entry == null) {
                entry = intent
                val primary = intent.comment.commentKey
                if (!primary.isNullOrBlank() && primary in intent.commentKeys) {
                    setState { copy(draft = "") }
                }
                feed.refresh()
            }
            BookCommentsIntent.Refresh -> feed.refresh()
            BookCommentsIntent.LoadMore -> feed.loadMore()
            BookCommentsIntent.RetryLoadMore -> feed.retryLoadMore()
            is BookCommentsIntent.EditDraft -> if (currentState.draft != null) setState { copy(draft = intent.text) }
            BookCommentsIntent.Send -> currentState.draft?.let(::addComment)
            is BookCommentsIntent.DeleteComment -> deleteComment(intent.id)
        }
    }

    private fun addComment(content: String) {
        val template = entry?.comment ?: return
        if (!content.validComment()) {
            sendEffect(BookCommentsEffect.InvalidComment)
            return
        }
        feed.mutate(call = { user ->
            commentRepository.addComment(template.copy(userId = user.userId, content = content))
        }) {
            if (currentState.draft == content) {
                setState { copy(draft = "") }
                sendEffect(BookCommentsEffect.AddCommentSucceeded)
            }
        }
    }

    private fun deleteComment(id: Long) {
        if (currentState.feed.list.none { it.id == id && isOwnComment(it.userId, currentState.feed.currentUserId) }) return
        feed.mutate(id, { commentRepository.deleteComment(id) }) {
            sendEffect(BookCommentsEffect.CommentDeleted)
        }
    }
}

/** 昵称可能重复，0 是未登录或占位值。 */
internal fun isOwnComment(commentUserId: Long, currentUserId: Long?): Boolean =
    currentUserId != null && currentUserId > 0L && commentUserId == currentUserId
