package com.ebook.common.ui

import com.ebook.common.domain.BookComment
import com.ebook.common.domain.BookCommentPage
import com.ebook.common.domain.SessionReader
import com.ebook.common.domain.SignedInPage
import com.ebook.common.domain.SignedInUser
import com.ebook.common.util.reportFailure
import com.xrn1997.common.mvi.Overlay
import com.xrn1997.common.mvi.OverlayState
import com.xrn1997.common.mvi.refresh.PaginationController
import com.xrn1997.common.mvi.refresh.RefreshController
import com.xrn1997.common.mvi.refresh.RefreshSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

data class CommentFeedState(
    val list: List<BookComment> = emptyList(),
    val currentUserId: Long? = null,
    val refresh: RefreshSnapshot = RefreshSnapshot(),
    val loadError: String? = null,
) : OverlayState {
    override val overlay: Overlay
        get() = if (list.isEmpty() && refresh.isRefreshing) Overlay.Loading else Overlay.None
}

/** 章节评论和我的评论共用分页、写后刷新及会话边界。 */
class CommentFeed(
    scope: CoroutineScope,
    sessions: SessionReader,
    private val fetch: suspend (Int) -> Result<BookCommentPage>,
    private val publish: (CommentFeedState) -> Unit,
    private val report: (Throwable) -> Unit,
    close: () -> Unit,
) {
    private val session = SignedInPage(scope, sessions).apply {
        closeOnChange {
            publish(CommentFeedState())
            close()
        }
    }
    private var items = emptyList<BookComment>()
    private var loadError: String? = null
    private val pagination = PaginationController(initialPage = 1)
    private val controller = RefreshController(
        onRefresh = ::firstPage,
        onLoadMore = ::nextPage,
        onSnapshotChanged = ::render,
    )
    private var mutation: Job? = null
    private var pageInvalidated = false
    private var refreshRequired = false

    private fun render(snapshot: RefreshSnapshot) {
        val user = session.currentOwner ?: return
        // 写后补刷失败时保留旧列表，页脚只允许手动重试。
        val refresh = if (refreshRequired && items.isNotEmpty() && !snapshot.isRefreshing && !snapshot.isLoadingMore) {
            snapshot.copy(hasMoreData = true, loadMoreFailed = true)
        } else snapshot
        publish(CommentFeedState(items, user.userId, refresh, loadError))
    }

    fun refresh() {
        loadError = null
        controller.requestRefresh()
    }

    fun loadMore() {
        if (!refreshRequired) controller.requestLoadMore()
    }

    fun retryLoadMore() = if (refreshRequired) refresh() else controller.retryLoadMore()

    private fun firstPage() {
        pageInvalidated = false
        val number = pagination.beginRefresh()
        session.request({ fetch(number) }) { response ->
            if (pageInvalidated) {
                pagination.onRefreshFailure()
                firstPage()
                return@request
            }
            response.onSuccess { page ->
                refreshRequired = false
                items = merge(emptyList(), page.items)
                pagination.onRefreshSuccess(hasMore = page.hasMore, fetchedPage = number)
                controller.finishRefreshSuccess(hasMoreData = page.hasMore)
            }.onFailure { error ->
                if (items.isEmpty()) {
                    reportFailure("CommentFeed", error) { loadError = it }
                } else {
                    report(error)
                }
                pagination.onRefreshFailure()
                controller.finishRefreshFailure()
            }
        }
    }

    private fun nextPage() {
        val number = pagination.beginLoadMore()
        if (number == null) {
            controller.finishLoadMoreSuccess(hasMoreData = false)
            return
        }
        session.request({ fetch(number) }) { response ->
            if (pageInvalidated) {
                // 结束追加后，控制器会执行写入时排队的刷新。
                pagination.onLoadMoreFailure()
                controller.finishLoadMoreSuccess(hasMoreData = true)
                return@request
            }
            response.onSuccess { page ->
                items = merge(items, page.items)
                pagination.onLoadMoreSuccess(fetchedPage = number, hasMore = page.hasMore)
                controller.finishLoadMoreSuccess(hasMoreData = page.hasMore)
            }.onFailure { error ->
                pagination.onLoadMoreFailure()
                controller.finishLoadMoreFailure()
                report(error)
            }
        }
    }

    fun <T> mutate(
        deletedId: Long? = null,
        call: suspend (SignedInUser) -> Result<T>,
        success: () -> Unit,
    ) {
        if (mutation?.isActive == true) return
        if (deletedId != null && items.none { it.id == deletedId }) return
        mutation = session.request(call) { result ->
            result.onSuccess {
                success()
                if (deletedId != null) items = items.filterNot { it.id == deletedId }
                refreshRequired = true
                val snapshot = controller.currentSnapshot
                pageInvalidated = snapshot.isRefreshing || snapshot.isLoadingMore
                if (pageInvalidated) render(snapshot)
                refresh()
            }.onFailure(report)
        }
    }

    private fun merge(existing: List<BookComment>, fetched: List<BookComment>): List<BookComment> =
        (existing + fetched).distinctBy { it.id }.sortedByDescending { it.postedAt }
}
