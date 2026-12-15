package com.ebook.find.mvvm.viewmodel

import androidx.lifecycle.viewModelScope
import com.ebook.common.analyze.source.SourceResolver
import com.ebook.common.manager.BookShelfManager
import com.ebook.common.manager.applying
import com.ebook.common.repository.ShelfRepository
import com.ebook.common.util.reportFailure
import com.ebook.db.entity.SearchBookEntity
import com.ebook.db.entity.SearchHistoryEntity
import com.ebook.find.repository.SearchHistoryRepository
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
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 搜索页 MVI 状态。 */
data class SearchState(
    val list: List<SearchBookEntity> = emptyList(),
    val searchProgress: SearchProgress = SearchProgress(),
    val historyList: List<SearchHistoryEntity> = emptyList(),
    val refresh: RefreshSnapshot = RefreshSnapshot(),
    override val overlay: Overlay = Overlay.None,
) : OverlayState {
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
}

/**
 * 搜索页 VM：一次搜全站的**聚合搜索**（ADR-0016 P3-b）。
 *
 * 与改造前的差别不只是「多调几个源」，而是**结果不再是一次拿全的数组**：
 * 每个第三方站点的快慢与死活各自独立，所以本 VM 消费 [SourceResolver.searchAcross] 的事件流，
 * 边收边把结果按 `noteUrl` 并进 [SearchState.list]，进度经 [SearchState.searchProgress] 供 UI 渲染。
 *
 * 聚合的簿记（关键词、每源游标、结束集、已见条目、单轮进度与成败）归 [AggregationSession]：
 * 它只算协议、不认识列表与覆盖层；本 VM 把事件翻译成会话调用，再按会话给出的请求计划与进度渲染页面。
 * 「几时算一轮」「哪条源还能翻」这类状态因此只有一处主人。
 *
 * - "输入框是否有内容/是否已搜索"等纯 View 状态由 Activity 自持，不进 VM
 * - 书架快照与书架事件的应用收在 `BookShelfManager`，本页只把自己的结果列表按事件对齐
 *
 * ## 翻页：每源独立游标，只对未结束的源继续翻
 *
 * [AggregationSession] 记「这一源下次该请求第几页」与「哪些源已经不会再有新结果」（到底、失败、
 * 或去重后没带来新条目）。下一轮把后者经 `skipSourceUrls` 交给 `searchAcross`，
 * 于是第 N 轮只对还活着的源发请求。为什么判「到底」不能只看空页：越界页会以 HTTP 200
 * **重复返回首页书目**（软 404），那种页有结果却不新，所以 [AggregateSearchEvent.SourceResult] 去重后
 * 「零新条目」同样把该源判结束（docs/architecture.md「分页与正文跟进」那条铁律）。
 *
 * ## 全局按 noteUrl 去重，但**不按** name+author 去重
 *
 * 同名同作者、来自两个源的两条书**故意都留着**：那正是「这本读完了/这个源挂了换哪个源」的备选，
 * 阅读器内的跨源换源（P3-d）就以它为入口。按书名去重会让第二个源的条目在用户第一次搜索时就永久消失，
 * 而 `noteUrl` 全局唯一（列表以它作 item key，重复 key 会让 Compose 直接抛异常），
 * 用它去重既解决了崩溃风险又保留了换源余地。
 */
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val searchHistoryRepository: SearchHistoryRepository,
    private val sourceResolver: SourceResolver,
    private val bookShelfManager: BookShelfManager,
    bookShelfRepository: ShelfRepository
) : MviViewModel<SearchState, SearchIntent, SearchEffect>(SearchState()) {

    /**
     * 聚合搜索的全部簿记（关键词、每源游标、结束集、已见条目、单轮进度与成败）的唯一主人。
     *
     * 这些状态不再摊成多个 VM 字段：会话把「跨轮存活」与「每轮归零」两层收在值类型里，
     * 换关键词与起一轮都是整块换新，结构上不可能只清一半——漏清一处不会报编译错，
     * 只会让上一轮的进度与游标混进新一轮（事故形态见 [loadMoreInternal] 的 KDoc）。
     */
    private val aggregation = AggregationSession()

    /**
     * 当前聚合流。
     *
     * 重新搜索（换关键词或同词重搜）时必须先取消上一轮：两轮流同时在跑时，旧轮的
     * [AggregateSearchEvent.SourceResult] 会往已被清空的新列表里灌旧关键词的书，
     * 会话里的进度与结束集也会被两轮流交错改写。取消是唯一的收敛手段——
     * `searchAcross` 里的单源 catch 刻意不咽 [CancellationException]，取消才能真的落地。
     */
    private var aggregateJob: Job? = null

    /** 当前在途的一轮是否由加载更多发起（区别于首轮 [toSearchBooks]，决定如何收尾 [RefreshController]）。 */
    private var currentRoundIsLoadMore: Boolean = false

    private val refreshController = RefreshController(
        // 刷新入口走控制器，才能在换词/重搜时复位加载更多失败抑制（见 toSearchBooks）
        onRefresh = { startRound(isLoadMore = false) },
        onLoadMore = { loadMoreInternal() },
        onSnapshotChanged = { snap -> setState { copy(refresh = snap) } },
    )

    init {
        viewModelScope.launch {
            try {
                bookShelfManager.refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.e(TAG, "refresh shelves onError: ", e)
            }
        }
        // 书架事件同步：快照由 BookShelfManager 单点应用，本页只把结果列表的标记对齐
        viewModelScope.launch {
            bookShelfRepository.bookShelfEvents.collect { event ->
                bookShelfManager.applyEvent(event)
                val next = currentState.list.applying(event)
                if (next !== currentState.list) setState { copy(list = next) }
            }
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
        if (aggregation.keyword.isEmpty()) return
        if (aggregateJob?.isActive == true) {
            Logger.d(TAG, "loadMore 跳过：上一轮聚合还在途中")
            return
        }
        if (manual) {
            refreshController.retryLoadMore()
        } else {
            refreshController.requestLoadMore()
        }
    }

    /**
     * 触底加载更多：只对**未结束**的源翻下一页（[AggregationSession] 的结束集经
     * `skipSourceUrls` 排除，不再发请求），并把进度清零重走一遍。
     *
     * 所有源都已结束时不发任何请求，直接报「没有更多」——否则空转一轮，footer 会闪一下加载动画。
     */
    private fun loadMoreInternal() {
        if (aggregation.keyword.isEmpty() || aggregateJob?.isActive == true) {
            refreshController.finishLoadMoreSuccess(hasMoreData = true)
            return
        }
        if (!aggregation.hasActiveSources) {
            Logger.d(TAG, "loadMore 跳过：本轮没有还能翻页的书源")
            refreshController.finishLoadMoreSuccess(hasMoreData = false)
            return
        }
        startRound(isLoadMore = true)
    }

    /** 插入搜索历史（upsert：同一词条仅更新时间戳），插入后自动刷新历史列表。 */
    private fun insertSearchHistory(content: String) {
        viewModelScope.launch {
            try {
                searchHistoryRepository.insertSearchHistory(BOOK, content)
                // 插入后刷新全量历史（同一词条重复搜索仅更新时间戳，不影响展示集合）
                querySearchHistory()
            } catch (e: Throwable) {
                Logger.e(TAG, "onError: ", e)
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
            } catch (e: Throwable) {
                Logger.e(TAG, "onError: ", e)
            }
        }
    }

    /** 查询 BOOK 类型全部搜索历史，更新 [SearchState.historyList]。 */
    private fun querySearchHistory() {
        viewModelScope.launch {
            try {
                val entities = searchHistoryRepository.querySearchHistory(BOOK)
                setState { copy(historyList = entities) }
            } catch (e: Throwable) {
                Logger.e(TAG, "onError: ", e)
            }
        }
    }

    /**
     * 发起搜索：清空上一轮的全部聚合态、显示加载态，再从第 1 页并发搜所有启用书源。
     * 空内容直接返回（由 Activity 侧拦截并触发抖动）。
     */
    private fun toSearchBooks(content: String) {
        if (content.isEmpty()) {
            return
        }
        // 掐掉上一轮：旧流的 SourceResult 不许再往新结果里灌（理由见 aggregateJob）
        aggregateJob?.cancel()
        if (currentState.refresh.isLoadingMore) {
            refreshController.finishLoadMoreSuccess(hasMoreData = true)
        }
        // 让控制器退出在途刷新态：否则下面的 requestRefresh 会被「已在刷新」守卫吞掉，
        // 上一轮加载更多失败留下的抑制也永远复位不了（换词后 footer 仍显示「加载失败」）。
        refreshController.finishRefreshFailure()
        // 收尾时补发的待执行刷新可能已经用旧关键词起了一轮，再掐一次，保证下面从新词起。
        aggregateJob?.cancel()
        // 换关键词重搜：会话整块重置（游标、结束集与已见条目一并归零），不逐项清
        aggregation.startSearch(content)
        // 列表清空必须发生在第一轮 SourceResult 之前，否则新关键词的结果会追加在旧结果后面
        setState { copy(list = emptyList(), overlay = Overlay.Loading) }
        // 经控制器起首轮：进入 Refreshing 的同时复位加载更多失败抑制（ADR-0062）。
        refreshController.requestRefresh()
    }

    /**
     * 将搜索结果中的书籍加入书架，失败时发结论、不选文案。
     *
     * **传进去的是列表里那条书本身**：它的 `tag` 是**该书所属书源**的 URL（解析器写入），
     * 不是当前默认源——聚合结果混着多个站的条目，加错源会让这本书从此解析不出内容。
     */
    private fun addBookToShelf(searchBook: SearchBookEntity) {
        setState { copy(overlay = Overlay.Loading) }
        viewModelScope.launch {
            bookShelfManager.addFromSearch(searchBook)
                .onFailure { e -> sendEffect(SearchEffect.ShowNotice(findNoticeOf(e))) }
            setState { copy(overlay = Overlay.None) }
        }
    }

    // region 聚合搜索的一轮

    /**
     * 起一轮聚合搜索（首轮或加载更多），收集 [SourceResolver.searchAcross] 的事件。
     *
     * 请求计划由 [AggregationSession.beginRound] 从**上一轮**的观测算出（页码、排除集），
     * 同时把本轮簿记整块换新；此后到达的结束信号都记在这一轮账上。
     */
    private fun startRound(isLoadMore: Boolean) {
        currentRoundIsLoadMore = isLoadMore
        val plan = aggregation.beginRound()
        publishProgress()
        aggregateJob = viewModelScope.launch {
            try {
                sourceResolver.searchAcross(plan.keyword, plan.page, plan.skipSourceUrls).collect { event ->
                    onSearchEvent(event)
                }
            } catch (e: CancellationException) {
                // 取消来自新一轮搜索或 VM 销毁：既不是失败也不该收尾，原样上抛让本协程干净退出
                throw e
            } catch (e: Throwable) {
                // searchAcross 已把单源异常收敛成事件，走到这里说明整条流出问题（如查清单失败）。
                // 按「本轮全部源都失败」处置，不能让覆盖层永远转下去。
                Logger.e(TAG, "聚合搜索流异常终止: ", e)
                finishRound(fatal = e)
            }
        }
    }

    /**
     * 单个事件 → 会话状态与列表更新。每个分支都只动自己那一份状态，交错到达的多个源不会互相覆盖。
     */
    private fun onSearchEvent(event: AggregateSearchEvent) {
        when (event) {
            is AggregateSearchEvent.SourceStarted -> {
                aggregation.onSourceStarted(event.sourceUrl)
                publishProgress()
            }

            is AggregateSearchEvent.SourceResult ->
                mergeFresh(aggregation.onSourceResult(event.sourceUrl, event.books))

            is AggregateSearchEvent.SourceFailed -> {
                // 只记不报：进度靠结束信号收，提示只在「全部源都失败」时才给
                aggregation.onSourceFailed(event.sourceUrl)
                Logger.w(TAG, "聚合搜索某书源失败: ${event.sourceUrl}", event.error)
            }

            is AggregateSearchEvent.SourceFinished -> {
                // hasMore = 该源该页有结果 **且** 去重后确实带来新条目（软 404 会给出整页重复）
                aggregation.onSourceFinished(event.sourceUrl, event.hasMore)
                publishProgress()
            }

            AggregateSearchEvent.AllFinished -> finishRound(fatal = null)
        }
    }

    /**
     * 追加某源这一页里**全局未见过**的条目：标书架状态 → 追加。
     *
     * 去重由 [AggregationSession.onSourceResult] 完成：按 `noteUrl` 跨源去重（同一本书可能被两个站
     * 收录，noteUrl 相同才叫同一本，留一条就够）；同名不同源的 noteUrl 不同，不会被并掉。
     */
    private fun mergeFresh(fresh: List<SearchBookEntity>) {
        if (fresh.isEmpty()) return
        bookShelfManager.markShelfStatus(fresh)
        setState {
            copy(
                list = list + fresh,
                // 第一条结果到手就别再用整屏加载态盖住：让用户看着结果一条条长出来，进度由进度条表达
                overlay = if (overlay == Overlay.Loading) Overlay.None else overlay,
            )
        }
    }

    /**
     * 一轮收尾：收覆盖层、报「还有没有更多」、必要时进错误态。
     */
    private fun finishRound(fatal: Throwable?) {
        // **AllFinished 才是「本轮结束」的判据**（见旧说明）。
        val outcome = aggregation.finishRound(fatal)
        if (outcome.allFailed) {
            setState {
                copy(
                    searchProgress = outcome.progress,
                    overlay = Overlay.NetworkError,
                )
            }
            if (currentRoundIsLoadMore) {
                refreshController.finishLoadMoreFailure()
                refreshController.setHasMoreData(false)
            } else {
                // 首轮/换词失败也要结束 Refreshing，否则刷新态永远收不了尾
                refreshController.finishRefreshSuccess(hasMoreData = false)
            }
            // 整条流出问题时报它的根因；否则报「所有源都没结果」这句可行动的归因
            sendEffect(SearchEffect.ReportError(fatal ?: AllSourcesFailedException(aggregation.keyword)))
        } else {
            setState {
                copy(
                    searchProgress = outcome.progress,
                    overlay = Overlay.None,
                )
            }
            if (currentRoundIsLoadMore) {
                refreshController.finishLoadMoreSuccess(hasMoreData = outcome.hasMore)
            } else {
                // 「还有更多」= 还有没结束的源可翻；所有源都到底时置 false，footer 显示「没有更多」
                refreshController.finishRefreshSuccess(hasMoreData = outcome.hasMore)
            }
        }
    }

    /**
     * 进度 = 本轮已结束源数 / 本轮参与源数，UI 只读不猜。
     *
     * 源开始/结束与起轮走这里；收尾那一次由 [finishRound] 直接用 `outcome.progress` 落定。
     */
    private fun publishProgress() {
        val progress = aggregation.progress
        setState { copy(searchProgress = progress) }
    }

    /**
     * 「所有书源都没给出结果」的聚合异常：只在页面需要一句可行动的文案时使用。
     *
     * 消息写成可指导行动的话，因为此刻用户看到的就是「搜不出东西」，而真实原因分散在各源的日志里，
     * 页面只能给一句总的归因（单源原因见 `Logger` 的聚合搜索日志）。
     */
    private class AllSourcesFailedException(keyword: String) :
        Exception("所有书源都没有搜索到「$keyword」，可换个关键词或到书源管理页检查书源")

    // endregion

    companion object {
        /** 搜索历史类型：书籍搜索（对齐 SearchHistoryEntity.type 字段） */
        const val BOOK: Int = 2
    }
}
