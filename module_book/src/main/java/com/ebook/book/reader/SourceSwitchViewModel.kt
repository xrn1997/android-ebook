package com.ebook.book.reader

import androidx.lifecycle.viewModelScope
import com.ebook.common.analyze.source.SourceResolver
import com.ebook.common.domain.CommentKey
import com.ebook.db.entity.SearchBookEntity
import com.ebook.source.analyze.AggregateSearchEvent
import com.xrn1997.common.mvi.MviViewModel
import com.xrn1997.common.mvi.NoEffect
import com.xrn1997.common.mvi.UiIntent
import com.xrn1997.common.mvi.UiState
import com.xrn1997.common.util.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 顺序即展示优先级，同档保留各站的返回顺序。 */
enum class CandidateMatch { Exact, SameTitle, RelatedTitle, AuthorOnly }

data class SourceSwitchCandidate(val book: SearchBookEntity, val match: CandidateMatch)

data class SourceSwitchState(
    val candidates: List<SourceSwitchCandidate> = emptyList(),
    val progress: CandidateProgress = CandidateProgress(),
    val isSearching: Boolean = false,
    val searchFailure: Throwable? = null,
) : UiState

/** 换源候选弹层用户意图。 */
sealed interface SourceSwitchIntent : UiIntent {
    data class SearchCandidates(
        val name: String,
        val author: String,
        val excludeSourceUrl: String,
    ) : SourceSwitchIntent
}

/** 换源面板仅搜索候选。提交由 [BookReadViewModel] 绑定到当前书。 */
@HiltViewModel
class SourceSwitchViewModel @Inject constructor(
    private val sourceResolver: SourceResolver,
) : MviViewModel<SourceSwitchState, SourceSwitchIntent, NoEffect>(SourceSwitchState()) {

    private var searchJob: Job? = null

    /** 本轮参与聚合的源（收到过 SourceStarted）：进度分母 */
    private val roundSources = mutableSetOf<String>()

    /** 本轮已结束的源：进度分子 */
    private val doneSources = mutableSetOf<String>()

    override fun handleIntent(intent: SourceSwitchIntent) {
        when (intent) {
            is SourceSwitchIntent.SearchCandidates ->
                searchCandidates(intent.name, intent.author, intent.excludeSourceUrl)
        }
    }

    private fun searchCandidates(name: String, author: String, excludeSourceUrl: String) {
        searchJob?.cancel()
        roundSources.clear()
        doneSources.clear()
        val title = CommentKey.normalize(name)
        val writer = CommentKey.normalizeAuthor(author)
        val canSearch = title.isNotEmpty() || writer.isNotEmpty()
        setState { SourceSwitchState(isSearching = canSearch) }
        if (!canSearch) return

        val keyword = if (title.isEmpty()) author else name
        val skip = if (excludeSourceUrl.isBlank()) emptySet() else setOf(excludeSourceUrl)
        searchJob = viewModelScope.launch {
            try {
                sourceResolver.searchAcross(keyword, page = 1, skipSourceUrls = skip).collect { event ->
                    ensureActive()
                    onEvent(event, title, writer)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                Logger.e(TAG, "换源候选的聚合流异常终止（${e.javaClass.simpleName}）")
                finishRound(e)
            }
        }
    }

    private fun onEvent(event: AggregateSearchEvent, name: String, author: String) {
        when (event) {
            is AggregateSearchEvent.SourceStarted -> {
                roundSources += event.sourceUrl
                publishProgress()
            }

            is AggregateSearchEvent.SourceResult -> mergeCandidates(event, name, author)

            is AggregateSearchEvent.SourceFailed ->
                // 只记日志：进度由 Finished 收，面板只在「一条候选都没有」时给空态
                Logger.w(TAG, "换源候选请求失败")

            is AggregateSearchEvent.SourceFinished -> {
                doneSources += event.sourceUrl
                publishProgress()
            }

            AggregateSearchEvent.AllFinished -> finishRound()
        }
    }

    private fun mergeCandidates(event: AggregateSearchEvent.SourceResult, name: String, author: String) {
        val seen = currentState.candidates.mapTo(mutableSetOf()) { it.book.noteUrl }
        val fresh = event.books.mapNotNull { book ->
            if (book.noteUrl in seen) return@mapNotNull null
            val match = book.match(name, author) ?: return@mapNotNull null
            seen += book.noteUrl
            SourceSwitchCandidate(book, match)
        }
        if (fresh.isEmpty()) return
        setState { copy(candidates = (candidates + fresh).sortedBy { it.match }) }
    }

    private fun finishRound(failure: Throwable? = null) {
        doneSources += roundSources
        setState {
            copy(
                progress = CandidateProgress(finished = doneSources.size, total = roundSources.size),
                isSearching = false,
                searchFailure = failure,
            )
        }
    }

    private fun publishProgress() {
        val next = CandidateProgress(finished = doneSources.size, total = roundSources.size)
        setState { copy(progress = next) }
    }

    private fun SearchBookEntity.match(wantedName: String, wantedAuthor: String): CandidateMatch? {
        val title = CommentKey.normalize(name)
        val sameTitle = wantedName.isNotEmpty() && title == wantedName
        val sameAuthor = wantedAuthor.isNotEmpty() && CommentKey.normalizeAuthor(author) == wantedAuthor
        return when {
            sameTitle && sameAuthor -> CandidateMatch.Exact
            sameTitle -> CandidateMatch.SameTitle
            title.isNotEmpty() && wantedName.isNotEmpty() &&
                (title.contains(wantedName) || wantedName.contains(title)) -> CandidateMatch.RelatedTitle
            sameAuthor -> CandidateMatch.AuthorOnly
            else -> null
        }
    }
}

data class CandidateProgress(val finished: Int = 0, val total: Int = 0) {

    /** 是否还在跑：已开始（有源登记）且还有源没结束 */
    val isRunning: Boolean get() = total > 0 && finished < total

    /** 进度条比例。[total] 为 0 时按 0 收，避免除零 */
    val fraction: Float get() = if (total == 0) 0f else finished.toFloat() / total.toFloat()
}
