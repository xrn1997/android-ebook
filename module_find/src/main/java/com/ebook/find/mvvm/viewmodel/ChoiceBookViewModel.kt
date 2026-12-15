package com.ebook.find.mvvm.viewmodel

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.ebook.common.manager.BookShelfManager
import com.ebook.common.manager.applying
import com.ebook.common.repository.ShelfRepository
import com.ebook.db.entity.SearchBookEntity
import com.ebook.find.repository.BookSourceRepository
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
    val refresh: RefreshSnapshot = RefreshSnapshot(),
    override val overlay: Overlay = Overlay.None,
) : OverlayState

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
}

/**
 * 分类选书页 VM。
 *
 * 首屏加载在 [onFirstLoad] 中自动驱动（`onPageAttached()` 触发一次，旋转重建不重复）：
 * 分类 URL 经 [SavedStateHandle] 同步读取（activity-scoped VM 的 SavedStateHandle
 * 自动以 Activity intent extras 填充），无「先赋 url 后刷新」的线程调度竞态。
 */
@HiltViewModel
class ChoiceBookViewModel @Inject constructor(
    private val bookSourceRepository: BookSourceRepository,
    private val bookShelfManager: BookShelfManager,
    savedStateHandle: SavedStateHandle,
    bookShelfRepository: ShelfRepository,
) : MviViewModel<ChoiceBookState, ChoiceBookIntent, ChoiceBookEffect>(ChoiceBookState()) {

    /** 分类列表页地址（activity-scoped VM 的 SavedStateHandle 自动含 intent extras） */
    private val url: String = savedStateHandle.get<String>("url").orEmpty()

    /**
     * 本页归属的书源 URL：**由书城页经导航参数传入**（进入分类页那一刻的默认源）。
     *
     * 分类 url 是书城页用**当时的默认源**规则渲染出来的（`ruleFind.kinds` 的 url 只对那个源有意义），
     * 所以请求必须继续由同一个源的 parser 发出——这样结果的 `tag` 天然是该源，
     * [BookShelfManager.markShelfStatus] 与后续「加入书架」按 `tag` 取源才对得上（ADR-0016 P3-a）。
     *
     * 为什么不在这里现读默认源：翻页是一整段会话，中途换源会让第 2 页用另一套规则解析
     * 同一个分类 url，`mergeBookPage` 拿到的就是两个源的混合书目，去重与「到底」判定全失效。
     * 本页整段会话锁定导航参数带进来的那一个源。
     *
     * 空串（书城页那一刻没有源、或该路由被别处调用）与既有的空 `url` 同一处置：请求发不出去，
     * 列表空着，不会退化成「拿随便一个源去解别人的分类 url」。
     */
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
        // 书架事件同步：快照由 BookShelfManager 单点应用，本页只把结果列表的标记对齐
        viewModelScope.launch {
            bookShelfRepository.bookShelfEvents.collect { event ->
                bookShelfManager.applyEvent(event)
                val next = currentState.list.applying(event)
                if (next !== currentState.list) setState { copy(list = next) }
            }
        }
    }

    override fun onFirstLoad() {
        // 首屏加载：书架快照加载完成后再触发自动刷新，保证 markShelfStatus 拿到完整书架数据。
        // 空 url（无分类参数）不触发，避免空列表空转
        if (url.isNotEmpty()) {
            viewModelScope.launch {
                try {
                    bookShelfManager.refresh()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 书架加载失败不阻断列表加载，只是"已加书架"标记可能不准
                    Logger.e(TAG, "refresh shelves onError: ", e)
                }
                refreshController.requestRefresh()
            }
        }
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
        viewModelScope.launch {
            try {
                val value = bookSourceRepository.getKindBook(sourceUrl, url, page)
                bookShelfManager.markShelfStatus(value)
                if (fromRefresh) {
                    // 首屏按 noteUrl 去重：列表以 noteUrl 作 item key，重复 key 直接抛异常。
                    // 刷新页不判「到底」：整表替换后复位 hasMore，等加载更多用无新条目去判。
                    setState { copy(list = value.distinctBy { it.noteUrl }) }
                    pagination.onRefreshSuccess(hasMore = true, fetchedPage = page)
                    refreshController.finishRefreshSuccess(hasMoreData = true)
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
                Logger.e(TAG, "getKindBook onError: ", e)
                sendEffect(ChoiceBookEffect.ShowNotice(FindNotice.SourceInvalid(e)))
                stopAfterFailure(fromRefresh)
            } catch (e: Exception) {
                Logger.e(TAG, "onError: ", e)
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

    /**
     * 将选中书籍加入书架，失败时发结论、不选文案。
     *
     * 与 `SearchViewModel` 同一口径：都经共享的 [findNoticeOf] 分类成 [FindNotice]，
     * 文案与上报出口都在页面。
     */
    private fun addBookToShelf(searchBook: SearchBookEntity) {
        setState { copy(overlay = Overlay.Loading) }
        viewModelScope.launch {
            bookShelfManager.addFromSearch(searchBook)
                .onFailure { e -> sendEffect(ChoiceBookEffect.ShowNotice(findNoticeOf(e))) }
            setState { copy(overlay = Overlay.None) }
        }
    }
}
