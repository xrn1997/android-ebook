package com.ebook.book.shelf

import androidx.lifecycle.viewModelScope
import com.ebook.book.importer.LocalImportCoordinator
import com.ebook.book.importer.ParsingBook
import com.ebook.common.repository.BookShelfEvent
import com.ebook.common.repository.ShelfRepository
import com.ebook.db.entity.BookShelfEntity
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.NoEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import com.xrn1997.common.mvi.refresh.RefreshController
import com.xrn1997.common.mvi.refresh.RefreshSnapshot
import com.xrn1997.common.util.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 书架页 MVI 状态。 */
data class BookShelfState(
    val list: List<BookShelfEntity> = emptyList(),
    val parsingBooks: List<ParsingBook> = emptyList(),
    val initialLoadDone: Boolean = false,
    val refresh: RefreshSnapshot = RefreshSnapshot(hasMoreData = false),
) : UiState

/** 书架页用户意图。 */
sealed interface BookShelfIntent : UiIntent {
    data object Refresh : BookShelfIntent
}

/**
 * 书架页 ViewModel。
 *
 * 职责：
 * - 刷新书架列表（下拉刷新 + 首帧加载 + 事件驱动刷新，统一走 [RefreshController]）
 * - 收集 [ShelfRepository.bookShelfEvents]（Added/Removed/ProgressUpdated/ChaptersUpdated → 自动刷新）
 * - 转发 [LocalImportCoordinator.parsingBooks]（正在解析中的导入，供"解析中"占位行）
 *
 * 曾经还有「书架加载后扫重复对 + 推合并建议 + 执行合并」三项职责，已随 ADR-0023 移除：
 * 重复处置前移到导入时点拦截（见导入协调器），书架侧不再事后 nag。
 */
@HiltViewModel
class BookListViewModel @Inject constructor(
    private val bookShelfRepository: ShelfRepository,
    importCoordinator: LocalImportCoordinator,
) : MviViewModel<BookShelfState, BookShelfIntent, NoEffect>(BookShelfState()) {

    private val refreshController = RefreshController(
        onRefresh = { performRefresh() },
        onLoadMore = null,
        onSnapshotChanged = { snap -> setState { copy(refresh = snap) } },
    )

    /** 刷新在途时又到达的书架事件：等本次收尾后再补一轮，避免被状态机重入守卫吞掉。 */
    private var eventRefreshPending = false

    init {
        viewModelScope.launch {
            importCoordinator.parsingBooks.collect { parsing ->
                setState { copy(parsingBooks = parsing) }
            }
        }
        // 书架变化事件收集：移入 ViewModel，不依赖页面组合/生命周期，切 Tab 或重组期间事件不丢失
        viewModelScope.launch {
            bookShelfRepository.bookShelfEvents.collect { event ->
                when (event) {
                    is BookShelfEvent.Added,
                    is BookShelfEvent.Removed,
                    is BookShelfEvent.ProgressUpdated,
                    is BookShelfEvent.MatchMetaUpdated,
                    is BookShelfEvent.ChaptersUpdated -> requestEventRefresh()
                }
            }
        }
    }

    override fun onFirstLoad() {
        refreshController.requestRefresh()
    }

    override fun handleIntent(intent: BookShelfIntent) {
        when (intent) {
            BookShelfIntent.Refresh -> refreshController.requestRefresh()
        }
    }

    /**
     * 事件驱动刷新：刷新在途时只记一笔待办，等本次收尾后再补一轮。
     *
     * 状态机对「已在 Refreshing」的重入直接返回、不排队；若事件也走同一条守卫，
     * 刷新期间到达的书架事件 会被静默丢弃，书架就停在旧快照。
     */
    private fun requestEventRefresh() {
        if (currentState.refresh.isRefreshing) {
            eventRefreshPending = true
        } else {
            refreshController.requestRefresh()
        }
    }

    private fun performRefresh() {
        viewModelScope.launch {
            var succeeded = false
            try {
                val value = bookShelfRepository.getAllBooksWithDetails()
                setState { copy(list = value) }
                succeeded = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "refreshData 失败", e)
            } finally {
                setState { copy(initialLoadDone = true) }
                if (succeeded) {
                    refreshController.finishRefreshSuccess(hasMoreData = false)
                } else {
                    refreshController.finishRefreshFailure()
                }
                // 收尾后补发被并掉的事件刷新：一轮覆盖刷新窗口内的所有变化
                if (eventRefreshPending) {
                    eventRefreshPending = false
                    refreshController.requestRefresh()
                }
            }
        }
    }
}
