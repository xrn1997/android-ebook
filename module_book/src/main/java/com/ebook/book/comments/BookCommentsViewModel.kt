package com.ebook.book.comments

import androidx.lifecycle.viewModelScope
import com.ebook.book.R
import com.ebook.common.domain.BookComment
import com.ebook.common.domain.CommentTime
import com.ebook.common.domain.UserSessionManager
import com.ebook.common.repository.CommentRepository
import com.ebook.common.util.reportFailure
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import com.xrn1997.common.mvi.UiText
import com.xrn1997.common.mvi.refresh.PaginationController
import com.xrn1997.common.mvi.refresh.RefreshController
import com.xrn1997.common.mvi.refresh.RefreshSnapshot
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 章节评论页 MVI 状态。 */
data class BookCommentsState(
    val list: List<BookComment> = emptyList(),
    val currentUserId: Long? = null,
    val refresh: RefreshSnapshot = RefreshSnapshot(),
) : UiState

/** 章节评论页用户意图。 */
sealed interface BookCommentsIntent : UiIntent {
    data class Init(val comment: BookComment, val commentKeys: List<String>) : BookCommentsIntent
    data object Refresh : BookCommentsIntent
    data object LoadMore : BookCommentsIntent
    data class AddComment(val content: String) : BookCommentsIntent
    data class DeleteComment(val id: Long) : BookCommentsIntent
}

/** 章节评论页一次性副作用。 */
sealed interface BookCommentsEffect : UiEffect {
    data class ShowToast(val text: UiText) : BookCommentsEffect
    data object AddCommentSucceeded : BookCommentsEffect
}

@HiltViewModel
class BookCommentsViewModel @Inject constructor(
    private val commentRepository: CommentRepository,
    private val userSessionManager: UserSessionManager
) : MviViewModel<BookCommentsState, BookCommentsIntent, BookCommentsEffect>(
    BookCommentsState(currentUserId = userSessionManager.currentUser.value?.userId)
) {

    @JvmField
    var comment: BookComment = BookComment(
        id = 0, userId = 0, username = "", avatar = "",
        commentKey = null,
        chapterUrl = null, chapterName = null, bookName = null,
        content = null, addTime = ""
    )

    /**
     * M2 查询用聚合键列表：阅读器传入多个章键（跨源合并）时全量查询；
     * 与 [comment] 的 `commentKey` 分离——后者用于新发评论的归属键，前者用于查询范围。
     */
    var commentKeys: List<String> = emptyList()

    private var initialized: Boolean = false

    /**
     * 分页与刷新控制器：起始页 1——首页 1 由刷新请求取回，
     * 成功后复位游标到 2 并同步「还有没有更多」。
     */
    private val pagination = PaginationController(initialPage = 1)
    private val refreshController = RefreshController(
        onRefresh = { performRefresh() },
        onLoadMore = { performLoadMore() },
        onSnapshotChanged = { snap -> setState { copy(refresh = snap) } },
    )

    /** 刷新在途时发生的增删：等本次收尾后再补一轮，避免被状态机重入守卫吞掉。 */
    private var refreshPending = false

    init {
        viewModelScope.launch {
            userSessionManager.currentUser.collect { user ->
                setState { copy(currentUserId = user?.userId) }
            }
        }
    }

    override fun handleIntent(intent: BookCommentsIntent) {
        when (intent) {
            is BookCommentsIntent.Init -> initArgs(intent.comment, intent.commentKeys)
            BookCommentsIntent.Refresh -> refreshController.requestRefresh()
            BookCommentsIntent.LoadMore -> refreshController.requestLoadMore()
            is BookCommentsIntent.AddComment -> addComment(intent.content)
            is BookCommentsIntent.DeleteComment -> deleteComment(intent.id)
        }
    }

    private fun initArgs(initialComment: BookComment, keys: List<String>) {
        if (initialized) return
        initialized = true
        comment = initialComment
        commentKeys = keys
        refreshController.requestRefresh()
    }

    private fun performRefresh() {
        pagination.beginRefresh()
        viewModelScope.launch {
            commentRepository.getComments(commentKeys, page = 1)
                .onSuccess { page ->
                    setState { copy(list = mergeCommentPage(emptyList(), page.items)) }
                    pagination.onRefreshSuccess(hasMore = page.hasMore, fetchedPage = 1)
                    refreshController.finishRefreshSuccess(hasMoreData = page.hasMore)
                    settlePendingRefresh()
                }
                .onFailure { exception ->
                    reportFailure(TAG, exception) { msg ->
                        sendEffect(BookCommentsEffect.ShowToast(UiText.Raw(msg)))
                    }
                    pagination.onRefreshFailure()
                    refreshController.finishRefreshFailure()
                    settlePendingRefresh()
                }
        }
    }

    /** 增删成功后请求刷新；刷新在途时记为待办，收尾后再补一轮，避免这次变化被丢掉。 */
    private fun requestPostMutationRefresh() {
        if (currentState.refresh.isRefreshing) {
            refreshPending = true
        } else {
            refreshController.requestRefresh()
        }
    }

    private fun settlePendingRefresh() {
        if (refreshPending) {
            refreshPending = false
            refreshController.requestRefresh()
        }
    }

    private fun performLoadMore() {
        val page = pagination.beginLoadMore()
        if (page == null) {
            // 两个状态机必须在同一点收尾：这里提前 return 会把刷新态永久留在 Loading
            refreshController.finishLoadMoreSuccess(hasMoreData = false)
            return
        }
        viewModelScope.launch {
            commentRepository.getComments(commentKeys, page = page)
                .onSuccess { newPage ->
                    setState { copy(list = mergeCommentPage(currentState.list, newPage.items)) }
                    pagination.onLoadMoreSuccess(fetchedPage = page, hasMore = newPage.hasMore)
                    refreshController.finishLoadMoreSuccess(hasMoreData = newPage.hasMore)
                }
                .onFailure { exception ->
                    reportFailure(TAG, exception) { msg ->
                        sendEffect(BookCommentsEffect.ShowToast(UiText.Raw(msg)))
                    }
                    pagination.onLoadMoreFailure()
                    refreshController.finishLoadMoreFailure()
                }
        }
    }

    private fun addComment(comments: String) {
        if (comments.isNotEmpty()) {
            // 与本人判定同源：会话里的 userId；未登录取 0，交由服务端按 token 拒绝
            val userId = userSessionManager.currentUser.value?.userId ?: 0L
            val updatedComment = comment.copy(
                userId = userId,
                content = comments
            )
            viewModelScope.launch {
                val result = commentRepository.addComment(updatedComment)
                result.onSuccess {
                    comment = updatedComment
                    sendEffect(BookCommentsEffect.AddCommentSucceeded)
                    requestPostMutationRefresh()
                }.onFailure { exception ->
                    reportFailure(TAG, exception) { msg ->
                        sendEffect(BookCommentsEffect.ShowToast(UiText.Raw(msg)))
                    }
                }
            }
        } else {
            sendEffect(BookCommentsEffect.ShowToast(UiText.Res(R.string.comment_empty)))
        }
    }

    private fun deleteComment(id: Long) {
        viewModelScope.launch {
            val result = commentRepository.deleteComment(id)
            result.onSuccess {
                sendEffect(BookCommentsEffect.ShowToast(UiText.Res(R.string.comment_delete_success)))
                requestPostMutationRefresh()
            }.onFailure { exception ->
                reportFailure(TAG, exception) { msg ->
                    sendEffect(BookCommentsEffect.ShowToast(UiText.Raw(msg)))
                }
            }
        }
    }
}

/**
 * 评论本人判定（纯函数，便于 JVM 单测）。
 *
 * 用 `userId` 而非展示名比对：展示名（昵称）可重复且仅用于展示（见 ADR-0009），
 * 且 [com.ebook.common.mapper.toBookComment] 填的是「昵称优先」的值，
 * 与登录名比对必然对设过昵称的用户失配。
 *
 * 要求 `currentUserId > 0`：路由参数组装的占位评论 `userId = 0`，未登录时若不加这道
 * 闸门会与自己比出「本人」的假阳性。
 */
fun isOwnComment(commentUserId: Long, currentUserId: Long?): Boolean =
    currentUserId != null && currentUserId > 0L && commentUserId == currentUserId

/**
 * 把一页新取的评论合并进既有列表（纯函数，便于 JVM 单测）。
 *
 * - 按 id 去重：刷新与加载更多存在并发窗口，同一页可能在重置后的游标下被再次取回；
 *   跨源聚合查询本身也可能在键变化后返回已见条目。
 * - 全量按时间倒序重排：分页按服务端序发放，只有全局重排能让任何窗口内到达的页
 *   收敛到一致的展示序。排序口径收口在 [CommentTime]：必须到秒，
 *   按分钟解析会让同分钟内的评论排成随机序。
 */
internal fun mergeCommentPage(
    existing: List<BookComment>,
    fetched: List<BookComment>,
): List<BookComment> =
    (existing + fetched)
        .distinctBy { it.id }
        .sortedByDescending { CommentTime.sortMillis(it.addTime) }
