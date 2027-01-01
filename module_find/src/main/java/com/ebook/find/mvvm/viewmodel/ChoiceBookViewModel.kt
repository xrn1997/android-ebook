package com.ebook.find.mvvm.viewmodel

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.ebook.db.entity.SearchBookEntity
import com.ebook.find.repository.BookSourceRepository
import com.ebook.find.repository.SearchShelf
import com.ebook.source.analyze.BookSourceNotFoundException
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.Overlay
import com.xrn1997.common.mvi.OverlayState
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.refresh.PaginationController
import com.xrn1997.common.mvi.refresh.RefreshController
import com.xrn1997.common.mvi.refresh.RefreshSnapshot
import com.xrn1997.common.util.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 分类选书页 MVI 状态。 */
data class ChoiceBookState(
    val list: List<SearchBookEntity> = emptyList(),
    val shelfUrls: Set<String> = emptySet(),
    val refresh: RefreshSnapshot = RefreshSnapshot(),
    private val listOverlay: Overlay = Overlay.None,
    private val adding: Boolean = false,
) : OverlayState {
    override val overlay: Overlay get() = if (adding) Overlay.Loading else listOverlay
}

/** 分类选书页用户意图。 */
sealed interface ChoiceBookIntent : UiIntent {
    data object Refresh : ChoiceBookIntent
    data object LoadMore : ChoiceBookIntent
    data object RetryLoadMore : ChoiceBookIntent
    data class AddBookToShelf(val searchBook: SearchBookEntity) : ChoiceBookIntent
}

/** 分类选书页一次性副作用。 */
sealed interface ChoiceBookEffect : UiEffect {
    data class ShowNotice(val notice: FindNotice) : ChoiceBookEffect
    data class ReportError(val error: Throwable) : ChoiceBookEffect
}

@HiltViewModel
class ChoiceBookViewModel @Inject constructor(
    private val bookSourceRepository: BookSourceRepository,
    private val shelf: SearchShelf,
    savedStateHandle: SavedStateHandle,
) : MviViewModel<ChoiceBookState, ChoiceBookIntent, ChoiceBookEffect>(ChoiceBookState()) {

    /** 分类列表页地址（activity-scoped VM 的 SavedStateHandle 自动含 intent extras） */
    private val url: String = savedStateHandle.get<String>("url").orEmpty()

    // 翻页始终沿用进入分类时的书源。
    private val sourceUrl: String = savedStateHandle.get<String>("source_url").orEmpty()

    /**
     * 分页与刷新控制器：起始页 1，持有游标、在途闸门与到底置位。
     * 分类页的「到底」不能只看空页：越界页会以 200 重复返回首页书目，靠「本页无新条目」才判得到底。
     */
    private val pagination = PaginationController(initialPage = 1)
    private val refreshController = RefreshController(
        onRefresh = { searchBook(pagination.beginRefresh(), fromRefresh = true) },
        onLoadMore = { loadMore() },
        onSnapshotChanged = { snap -> setState { copy(refresh = snap) } },
    )

    init {
        viewModelScope.launch {
            shelf.urls.collect { urls -> setState { copy(shelfUrls = urls) } }
        }
    }

    override fun onFirstLoad() {
        if (url.isNotEmpty()) refreshController.requestRefresh()
    }

    override fun handleIntent(intent: ChoiceBookIntent) {
        when (intent) {
            ChoiceBookIntent.Refresh -> refreshController.requestRefresh()
            ChoiceBookIntent.LoadMore -> refreshController.requestLoadMore()
            ChoiceBookIntent.RetryLoadMore -> refreshController.retryLoadMore()
            is ChoiceBookIntent.AddBookToShelf -> addBookToShelf(intent.searchBook)
        }
    }

    /**
     * 触底请求下一页；分页闸门拒绝时同步收尾刷新状态机，避免它永久停在 Loading。
     */
    private fun loadMore() {
        val page = pagination.beginLoadMore()
        if (page == null) {
            refreshController.finishLoadMoreSuccess(hasMoreData = false)
            return
        }
        searchBook(page, fromRefresh = false)
    }

    /**
     * 分页加载分类书籍：刷新页（首页）整表替换，加载更多页经 [mergeBookPage] 去重追加，
     * 本页没带来新条目即置「没有更多」。加载后标记书架状态。
     */
    private fun searchBook(page: Int, fromRefresh: Boolean) {
        if (url.isEmpty()) {
            stopAfterFailure(fromRefresh)
            return
        }
        if (fromRefresh && currentState.overlay == Overlay.NetworkError) {
            setState { copy(listOverlay = Overlay.Loading) }
        }
        viewModelScope.launch {
            try {
                val value = bookSourceRepository.getKindBook(sourceUrl, url, page)
                if (fromRefresh) {
                    setState { copy(list = value.distinctBy { it.noteUrl }, listOverlay = Overlay.None) }
                    val hasMore = value.isNotEmpty()
                    pagination.onRefreshSuccess(hasMore = hasMore, fetchedPage = page)
                    refreshController.finishRefreshSuccess(hasMoreData = hasMore)
                } else {
                    // 无新条目 = 已经到底：越界页会以 200 重复返回首页书目，只靠「空页」判不到底
                    val merged = mergeBookPage(currentState.list, value)
                    if (merged != null) setState { copy(list = merged) }
                    val hasMore = merged != null
                    pagination.onLoadMoreSuccess(fetchedPage = page, hasMore = hasMore)
                    refreshController.finishLoadMoreSuccess(hasMoreData = hasMore)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BookSourceNotFoundException) {
                // 本源在页面打开后被删掉/规则读不出：与网络故障分开说，前者要用户去重新导入。
                // 这里只发结论，文案与上报出口在页面（见 ChoiceBookActivity 与 [FindNotice]）
                Logger.e(TAG, "加载分类书目失败（${e.javaClass.simpleName}）")
                sendEffect(ChoiceBookEffect.ShowNotice(FindNotice.SourceInvalid(e)))
                if (fromRefresh) setState { copy(listOverlay = Overlay.None) }
                stopAfterFailure(fromRefresh)
            } catch (e: Exception) {
                if (fromRefresh && currentState.list.isEmpty()) {
                    setState { copy(listOverlay = Overlay.NetworkError) }
                }
                if (fromRefresh) sendEffect(ChoiceBookEffect.ReportError(e))
                stopAfterFailure(fromRefresh)
            }
        }
    }

    /**
     * 失败收口：刷新停刷新、加载更多停加载更多并释放分页闸门（游标不动、可原页重试）。
     */
    private fun stopAfterFailure(fromRefresh: Boolean) {
        if (fromRefresh) {
            pagination.onRefreshFailure()
            refreshController.finishRefreshFailure()
        } else {
            pagination.onLoadMoreFailure()
            refreshController.finishLoadMoreFailure()
        }
    }

    private fun addBookToShelf(book: SearchBookEntity) {
        if (book.noteUrl in currentState.shelfUrls || currentState.overlay == Overlay.Loading) return
        setState { copy(adding = true) }
        launchSafe(
            onError = { sendEffect(ChoiceBookEffect.ShowNotice(findNoticeOf(it))) },
            onFinally = { setState { copy(adding = false) } },
        ) { shelf.add(book) }
    }
}
