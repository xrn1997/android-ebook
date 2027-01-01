package com.ebook.find.mvvm.viewmodel

import androidx.lifecycle.viewModelScope
import com.ebook.api.entity.BookSourceRule
import com.ebook.api.entity.SourceDefinition
import com.ebook.common.analyze.source.SourceAdmin
import com.ebook.common.analyze.source.SourceCatalog
import com.ebook.db.entity.LibraryKindBookListEntity
import com.ebook.find.entity.BookType
import com.ebook.find.repository.BookSourceRepository
import com.ebook.find.repository.LibraryLoadPolicy
import com.ebook.source.analyze.BookSourceNotFoundException
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.UiEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import com.xrn1997.common.mvi.refresh.RefreshController
import com.xrn1997.common.mvi.refresh.RefreshSnapshot
import com.xrn1997.common.util.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 首帧等待默认源。无启用源时引导导入，当前源无法解析时引导换源或重新导入。 */
enum class LibrarySourceState {
    Ready,
    NoSource,
    BrokenSource,
    Unknown,
}

internal fun librarySourceStateOf(currentSource: SourceDefinition?, sourceUnusable: Boolean): LibrarySourceState = when {
    currentSource == null -> LibrarySourceState.NoSource
    sourceUnusable -> LibrarySourceState.BrokenSource
    else -> LibrarySourceState.Ready
}

/** 切换器列出启用书源，分类与书目跟随默认源的完整定义。 */
data class LibraryState(
    val list: List<LibraryKindBookListEntity> = emptyList(),
    val bookTypeList: List<BookType> = emptyList(),
    val sources: List<BookSourceRule> = emptyList(),
    val currentSource: SourceDefinition? = null,
    val sourceState: LibrarySourceState = LibrarySourceState.Unknown,
    val refresh: RefreshSnapshot = RefreshSnapshot(hasMoreData = false),
) : UiState

sealed interface LibraryIntent : UiIntent {
    data class SwitchSource(val url: String) : LibraryIntent
    data object Refresh : LibraryIntent
}

data class SourceSwitchFailed(val cause: Throwable) : UiEffect

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val bookSourceRepository: BookSourceRepository,
    private val sourceCatalog: SourceCatalog,
    private val sourceAdmin: SourceAdmin,
) : MviViewModel<LibraryState, LibraryIntent, SourceSwitchFailed>(LibraryState()) {

    private var loadJob: Job? = null

    private var bookTypeJob: Job? = null

    private val refreshController = RefreshController(
        onRefresh = { loadLibrary(currentState.currentSource?.sourceUrl, force = true) },
        onLoadMore = null,
        onSnapshotChanged = { snap -> setState { copy(refresh = snap) } },
    )

    init {
        viewModelScope.launch {
            sourceCatalog.observeSources().collect { items ->
                val enabledRules = items.filter { it.rule.enabled }.map { it.rule }
                setState { copy(sources = enabledRules) }
            }
        }
        viewModelScope.launch {
            // 其他书源的写入也会触发 Room 重发，只有默认源定义变化才重载，以免打断强制刷新。
            sourceCatalog.observeDefaultSource().distinctUntilChanged().collect { source ->
                // 原地址覆盖导入也会改变规则，旧分类和书目必须同时失效。
                setState {
                    copy(
                        currentSource = source,
                        sourceState = librarySourceStateOf(source, false),
                        list = emptyList(),
                        bookTypeList = emptyList(),
                    )
                }
                loadBookTypes(source)
                loadLibrary(source?.sourceUrl)
            }
        }
    }

    override fun handleIntent(intent: LibraryIntent) {
        when (intent) {
            is LibraryIntent.SwitchSource -> switchSource(intent.url)
            LibraryIntent.Refresh -> refreshController.requestRefresh()
        }
    }

    private fun loadBookTypes(source: SourceDefinition?) {
        bookTypeJob?.cancel()
        if (source == null) return
        bookTypeJob = viewModelScope.launch {
            val types = try {
                bookSourceRepository.getBookTypeList(source.sourceUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "分类入口加载失败（${e.javaClass.simpleName}）")
                emptyList()
            }
            ensureActive()
            setState { copy(bookTypeList = types) }
        }
    }

    private fun switchSource(url: String) {
        viewModelScope.launch {
            sourceAdmin.setDefaultSource(url).onFailure { sendEffect(SourceSwitchFailed(it)) }
        }
    }

    /** 下拉刷新保留列表并强制联网，切换定义后先显示当前版本的缓存。 */
    private fun loadLibrary(sourceUrl: String?, force: Boolean = false) {
        loadJob?.cancel()
        if (sourceUrl == null) {
            refreshController.finishRefreshSuccess(hasMoreData = false)
            return
        }
        loadJob = viewModelScope.launch {
            try {
                val policy = if (force) LibraryLoadPolicy.ForceNetwork else LibraryLoadPolicy.StaleWhileRevalidate
                bookSourceRepository.getLibraryData(sourceUrl, policy).collect { value ->
                    setState {
                        copy(
                            list = value.kindBooks.orEmpty(),
                            sourceState = librarySourceStateOf(currentSource, false),
                        )
                    }
                    refreshController.finishRefreshSuccess(hasMoreData = false)
                }
            } catch (e: CancellationException) {
                // 因换源/销毁被取消：不该再动列表，也不该收刷新（下一轮自己会收）
                throw e
            } catch (e: BookSourceNotFoundException) {
                Logger.w(TAG, "书库加载跳过：当前源取不到解析器（${e.javaClass.simpleName}）")
                setState { copy(sourceState = librarySourceStateOf(currentSource, true)) }
                refreshController.finishRefreshFailure()
            } catch (e: Exception) {
                refreshController.finishRefreshFailure()
                Logger.e(TAG, "加载分类失败（${e.javaClass.simpleName}）")
            }
        }
    }
}
