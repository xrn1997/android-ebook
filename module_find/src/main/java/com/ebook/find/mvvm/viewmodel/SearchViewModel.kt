package com.ebook.find.mvvm.viewmodel

import androidx.lifecycle.viewModelScope
import com.ebook.common.analyze.source.SourceResolver
import com.ebook.db.entity.SearchBookEntity
import com.ebook.db.entity.SearchHistoryEntity
import com.ebook.find.repository.SearchHistoryRepository
import com.ebook.find.repository.SearchShelf
import com.ebook.find.search.AggregationSession
import com.ebook.find.search.SearchProgress
import com.ebook.source.analyze.AggregateSearchEvent
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.Overlay
import com.xrn1997.common.mvi.OverlayState
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.refresh.RefreshController
import com.xrn1997.common.mvi.refresh.RefreshSnapshot
import com.xrn1997.common.util.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 搜索页 MVI 状态。 */
data class SearchState(
    val list: List<SearchBookEntity> = emptyList(),
    val shelfUrls: Set<String> = emptySet(),
    val searchProgress: SearchProgress = SearchProgress(),
    val historyList: List<SearchHistoryEntity> = emptyList(),
    val refresh: RefreshSnapshot = RefreshSnapshot(),
    private val listOverlay: Overlay = Overlay.None,
    private val adding: Boolean = false,
) : OverlayState {
    override val overlay: Overlay get() = if (adding) Overlay.Loading else listOverlay

    // 首轮可逐源上屏，等本轮结束才让列表消费触底信号。
    val canLoadMore: Boolean get() = !refresh.isRefreshing && refresh.hasMoreData
}

/** 搜索页用户意图。 */
sealed interface SearchIntent : UiIntent {
    data class Search(val keyword: String) : SearchIntent
    data object Retry : SearchIntent
    data object LoadMore : SearchIntent
    data object RetryLoadMore : SearchIntent
    data class AddBookToShelf(val searchBook: SearchBookEntity) : SearchIntent
    data class InsertHistory(val content: String) : SearchIntent
    data object CleanHistory : SearchIntent
    data object QueryHistory : SearchIntent
}

/** 搜索页一次性副作用。 */
sealed interface SearchEffect : UiEffect {
    data class ShowNotice(val notice: FindNotice) : SearchEffect
    data class ReportError(val error: Throwable) : SearchEffect
    data object AllSourcesFailed : SearchEffect
}

/** 按源接收搜索结果，[AggregationSession] 负责跨页去重与游标，书架事件单独更新已添加标记。 */
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val searchHistoryRepository: SearchHistoryRepository,
    private val sourceResolver: SourceResolver,
    private val shelf: SearchShelf,
) : MviViewModel<SearchState, SearchIntent, SearchEffect>(SearchState()) {

    private val aggregation = AggregationSession()
    private var aggregateJob: Job? = null

    private val refreshController = RefreshController(
        onRefresh = ::startRound,
        onLoadMore = ::startRound,
        onSnapshotChanged = { snap -> setState { copy(refresh = snap) } },
    )

    init {
        viewModelScope.launch {
            shelf.urls.collect { urls -> setState { copy(shelfUrls = urls) } }
        }
    }

    override fun handleIntent(intent: SearchIntent) {
        when (intent) {
            is SearchIntent.Search -> toSearchBooks(intent.keyword)
            SearchIntent.Retry -> toSearchBooks(aggregation.keyword)
            SearchIntent.LoadMore -> requestLoadMore(manual = false)
            SearchIntent.RetryLoadMore -> requestLoadMore(manual = true)
            is SearchIntent.AddBookToShelf -> addBookToShelf(intent.searchBook)
            is SearchIntent.InsertHistory -> insertSearchHistory(intent.content)
            SearchIntent.CleanHistory -> cleanSearchHistory()
            SearchIntent.QueryHistory -> querySearchHistory()
        }
    }

    private fun requestLoadMore(manual: Boolean) {
        if (!currentState.canLoadMore || !aggregation.hasActiveSources) return
        if (manual) {
            refreshController.retryLoadMore()
        } else {
            refreshController.requestLoadMore()
        }
    }

    /** 插入搜索历史（upsert：同一词条仅更新时间戳），插入后自动刷新历史列表。 */
    private fun insertSearchHistory(content: String) {
        viewModelScope.launch {
            try {
                searchHistoryRepository.insertSearchHistory(BOOK, content)
                // 插入后刷新全量历史（同一词条重复搜索仅更新时间戳，不影响展示集合）
                querySearchHistory()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.e(TAG, "写入搜索历史失败（${e.javaClass.simpleName}）")
            }
        }
    }

    /** 清除 BOOK 类型全部搜索历史，成功后清空 [SearchState.historyList]。 */
    private fun cleanSearchHistory() {
        viewModelScope.launch {
            try {
                val value = searchHistoryRepository.cleanSearchHistory(BOOK)
                if (value > 0) {
                    setState { copy(historyList = emptyList()) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.e(TAG, "清除搜索历史失败（${e.javaClass.simpleName}）")
            }
        }
    }

    /** 查询 BOOK 类型全部搜索历史，更新 [SearchState.historyList]。 */
    private fun querySearchHistory() {
        viewModelScope.launch {
            try {
                val entities = searchHistoryRepository.querySearchHistory(BOOK)
                setState { copy(historyList = entities) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.e(TAG, "读取搜索历史失败（${e.javaClass.simpleName}）")
            }
        }
    }

    private fun toSearchBooks(content: String) {
        if (content.isEmpty()) return
        aggregateJob?.cancel()
        // 先结束在途刷新或分页，控制器才能立即接受新词的首轮刷新。
        if (currentState.refresh.isLoadingMore) {
            refreshController.finishLoadMoreSuccess(hasMoreData = true)
        } else if (currentState.refresh.isRefreshing) {
            refreshController.finishRefreshFailure()
        }
        aggregation.startSearch(content)
        setState { copy(list = emptyList(), listOverlay = Overlay.Loading) }
        refreshController.requestRefresh()
    }

    private fun addBookToShelf(book: SearchBookEntity) {
        if (book.noteUrl in currentState.shelfUrls || currentState.overlay == Overlay.Loading) return
        setState { copy(adding = true) }
        launchSafe(
            onError = { sendEffect(SearchEffect.ShowNotice(findNoticeOf(it))) },
            onFinally = { setState { copy(adding = false) } },
        ) { shelf.add(book) }
    }

    // region 聚合搜索的一轮

    private fun startRound() {
        val plan = aggregation.beginRound()
        publishProgress()
        aggregateJob = viewModelScope.launch {
            try {
                sourceResolver.searchAcross(plan.keyword, plan.page, plan.skipSourceUrls).collect { event ->
                    ensureActive()
                    onSearchEvent(event)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 取消时关闭连接也可能抛出 IO 异常，旧请求不能结束新一轮。
                ensureActive()
                Logger.e(TAG, "聚合搜索流异常终止（${e.javaClass.simpleName}）")
                finishRound(fatal = e)
            }
        }
    }

    private fun onSearchEvent(event: AggregateSearchEvent) {
        when (event) {
            is AggregateSearchEvent.SourceStarted -> {
                aggregation.onSourceStarted(event.sourceUrl)
                publishProgress()
            }

            is AggregateSearchEvent.SourceResult ->
                mergeFresh(aggregation.onSourceResult(event.sourceUrl, event.books))

            is AggregateSearchEvent.SourceFailed -> aggregation.onSourceFailed(event.sourceUrl)
            is AggregateSearchEvent.SourceFinished -> {
                // hasMore = 该源该页有结果 **且** 去重后确实带来新条目（软 404 会给出整页重复）
                aggregation.onSourceFinished(event.sourceUrl, event.hasMore)
                publishProgress()
            }

            AggregateSearchEvent.AllFinished -> finishRound(fatal = null)
        }
    }

    private fun mergeFresh(fresh: List<SearchBookEntity>) {
        if (fresh.isEmpty()) return
        setState {
            copy(
                list = list + fresh,
                // 第一条结果到手就别再用整屏加载态盖住：让用户看着结果一条条长出来，进度由进度条表达
                listOverlay = Overlay.None,
            )
        }
    }

    private fun finishRound(fatal: Throwable?) {
        val result = aggregation.finishRound(fatal)
        if (currentState.refresh.isLoadingMore) {
            setState { copy(searchProgress = result.progress) }
            if (result.retryRequired) {
                refreshController.finishLoadMoreFailure()
            } else {
                refreshController.finishLoadMoreSuccess(hasMoreData = result.hasMore)
            }
            return
        }

        setState {
            copy(
                searchProgress = result.progress,
                listOverlay = if (result.allFailed) Overlay.NetworkError else Overlay.None,
            )
        }
        refreshController.finishRefreshSuccess(hasMoreData = result.hasMore)
        if (result.allFailed) {
            sendEffect(if (fatal != null) SearchEffect.ReportError(fatal) else SearchEffect.AllSourcesFailed)
        }
    }

    private fun publishProgress() {
        val progress = aggregation.progress
        setState { copy(searchProgress = progress) }
    }

    // endregion

    companion object {
        /** 搜索历史类型：书籍搜索（对齐 SearchHistoryEntity.type 字段） */
        const val BOOK: Int = 2
    }
}
