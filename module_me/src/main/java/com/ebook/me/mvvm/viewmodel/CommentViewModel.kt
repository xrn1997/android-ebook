package com.ebook.me.mvvm.viewmodel

import androidx.lifecycle.viewModelScope
import com.ebook.common.domain.SessionReader
import com.ebook.common.repository.CommentRepository
import com.ebook.common.ui.CommentFeed
import com.ebook.common.ui.CommentFeedState
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

sealed interface MyCommentIntent : UiIntent {
    data object Refresh : MyCommentIntent
    data object LoadMore : MyCommentIntent
    data object RetryLoadMore : MyCommentIntent
    data class DeleteComment(val id: Long) : MyCommentIntent
}

/** 我的评论页一次性副作用。 */
sealed interface MyCommentEffect : UiEffect {
    data object Close : MyCommentEffect
    data object Deleted : MyCommentEffect
    data class Failed(val cause: Throwable) : MyCommentEffect
}

@HiltViewModel
class CommentViewModel @Inject constructor(
    private val commentRepository: CommentRepository,
    sessions: SessionReader,
) : MviViewModel<CommentFeedState, MyCommentIntent, MyCommentEffect>(CommentFeedState()) {
    private val feed = CommentFeed(
        viewModelScope, sessions,
        fetch = commentRepository::getUserComments,
        publish = { state -> setState { state } },
        report = { sendEffect(MyCommentEffect.Failed(it)) },
        close = { sendEffect(MyCommentEffect.Close) },
    )

    override fun onFirstLoad() = feed.refresh()

    override fun handleIntent(intent: MyCommentIntent) {
        when (intent) {
            MyCommentIntent.Refresh -> feed.refresh()
            MyCommentIntent.LoadMore -> feed.loadMore()
            MyCommentIntent.RetryLoadMore -> feed.retryLoadMore()
            is MyCommentIntent.DeleteComment -> feed.mutate(intent.id, { commentRepository.deleteComment(intent.id) }) {
                sendEffect(MyCommentEffect.Deleted)
            }
        }
    }
}
