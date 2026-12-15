package com.ebook.book.reader

import androidx.lifecycle.viewModelScope
import com.ebook.common.analyze.source.SourceResolver
import com.ebook.common.domain.CommentKey
import com.ebook.common.repository.ShelfRepository
import com.ebook.db.entity.BookShelfEntity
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
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 换源候选弹层 MVI 状态。 */
data class SourceSwitchState(
    val candidates: List<SearchBookEntity> = emptyList(),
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

    data class SwitchSource(
        val oldShelf: BookShelfEntity,
        val newBook: SearchBookEntity,
        val onResult: (Result<SourceSwitchOutcome>) -> Unit,
    ) : SourceSwitchIntent
}

/**
 * 阅读中换源的候选页 ViewModel（ADR-0016 决策 8，P3-d）。
 *
 * 只做两件事：**找候选**（拿当前书的书名+作者跨源聚合搜索，按匹配度排序）与**执行换源**
 * （把决定交给 [ShelfRepository.switchSource] 那条事务）。界面怎么摆、点完关不关弹层都不归它管。
 *
 * ## 失败一律经状态/回调出，不弹 Toast
 * 失败原因经 [SourceSwitchState.searchFailure] 与 `SwitchSource` 的 `Result` 交出去，
 * 由 [com.ebook.book.reader.SourceSwitchSheet] 在面板内联渲染。
 */
@HiltViewModel
class SourceSwitchViewModel @Inject constructor(
    private val sourceResolver: SourceResolver,
    private val bookShelfRepository: ShelfRepository,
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
            is SourceSwitchIntent.SwitchSource ->
                switchSource(intent.oldShelf, intent.newBook, intent.onResult)
        }
    }

    private fun searchCandidates(name: String, author: String, excludeSourceUrl: String) {
        searchJob?.cancel()
        roundSources.clear()
        doneSources.clear()
        setState {
            copy(
                candidates = emptyList(),
                progress = CandidateProgress(),
                searchFailure = null,
                isSearching = true,
            )
        }
        // 关键词空就没有可比对的对象，直接收工：省掉一轮全站请求
        if (name.isBlank() && author.isBlank()) {
            setState { copy(isSearching = false) }
            return
        }
        val skip = if (excludeSourceUrl.isBlank()) emptySet() else setOf(excludeSourceUrl)
        searchJob = viewModelScope.launch {
            try {
                sourceResolver.searchAcross(name, page = 1, skipSourceUrls = skip)
                    .collect { onEvent(it, name, author) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.e(TAG, "换源候选的聚合流异常终止: ", e)
                finishRound()
                setState { copy(searchFailure = e) }
            }
        }
    }

    private fun switchSource(
        oldShelf: BookShelfEntity,
        newBook: SearchBookEntity,
        onResult: (Result<SourceSwitchOutcome>) -> Unit,
    ) {
        viewModelScope.launch {
            val result = bookShelfRepository.switchSource(oldShelf, newBook)
            onResult(
                result.mapCatching { newShelf ->
                    SourceSwitchOutcome(newShelf = newShelf, previousChapter = oldShelf.durChapter)
                }
            )
        }
    }

    /**
     * 单个事件 → 状态更新。每个分支只动自己那一份集合，交错到达的多个源不会互相覆盖。
     */
    private fun onEvent(event: AggregateSearchEvent, name: String, author: String) {
        when (event) {
            is AggregateSearchEvent.SourceStarted -> {
                roundSources += event.sourceUrl
                publishProgress()
            }

            is AggregateSearchEvent.SourceResult -> mergeCandidates(event, name, author)

            is AggregateSearchEvent.SourceFailed ->
                // 只记日志：进度由 Finished 收，面板只在「一条候选都没有」时给空态
                Logger.w(TAG, "换源候选某书源失败: ${event.sourceUrl}", event.error)

            is AggregateSearchEvent.SourceFinished -> {
                doneSources += event.sourceUrl
                publishProgress()
            }

            AggregateSearchEvent.AllFinished -> finishRound()
        }
    }

    /**
     * 并入某源这一页的候选：滤掉不匹配的 → 按 `noteUrl` 去重 → 重排。
     *
     * 排序每次都按整份列表重算（而不是只把新到的一条插进去）：新到的高分候选必须能插到队首，
     * 否则「最像的那本」会永远沉在它所属源到达的位置上。`sortedByDescending` 是稳定排序，
     * 所以**同分者的次序就是它们的到达次序**——确定、可复现，不会每次刷新换一个排法。
     */
    private fun mergeCandidates(event: AggregateSearchEvent.SourceResult, name: String, author: String) {
        val loaded = currentState.candidates.mapTo(mutableSetOf()) { it.noteUrl }
        val fresh = event.books
            .filterNot { it.noteUrl in loaded }
            .distinctBy { it.noteUrl }
            .filter { matchScore(it, name, author) > 0 }
        if (fresh.isEmpty()) return
        setState {
            copy(candidates = (candidates + fresh).sortedByDescending { matchScore(it, name, author) })
        }
    }

    private fun finishRound() {
        doneSources += roundSources
        setState {
            copy(
                progress = CandidateProgress(finished = doneSources.size, total = roundSources.size),
                isSearching = false,
            )
        }
    }

    /** 进度 = 本轮已结束源数 / 本轮参与源数（清零与递增都只在这一处出口，UI 只读不猜） */
    private fun publishProgress() {
        val next = CandidateProgress(finished = doneSources.size, total = roundSources.size)
        setState { copy(progress = next) }
    }

    /**
     * 候选与当前书的匹配度打分（ADR-0016 决策 8 的排序依据）。
     *
     * 五档：书名+作者完全相同 **100** > 书名相同 **80** > 书名互相包含 **50** > 仅作者相同 **20** >
     * 其他 **0**（0 分不入候选）。
     *
     * 比的是 [CommentKey.normalize] 之后的形态，不是原文：第三方站点的书名常带《》、全角空格与
     * 繁简混排，逐字比会让最像的那本掉到 50 分甚至 0 分。归一化与评论键同源（同一套「是不是同一
     * 作品」的判据），不另立一套。
     * 作者一档要求两边归一化后**非空**：两本站点都把未知作者写成空串时，「作者相同」不成立——
     * 那只是「谁都不知道作者是谁」，给它 20 分会让一堆不相干的书挤进候选。
     *
     * `internal`：换源面板要按分数画「完全匹配 / 部分匹配」标签，UI 与本类同模块，不外露。
     */
    internal fun matchScore(book: SearchBookEntity, name: String, author: String): Int {
        val candidateName = CommentKey.normalize(book.name)
        val candidateAuthor = CommentKey.normalize(book.author)
        val wantedName = CommentKey.normalize(name)
        val wantedAuthor = CommentKey.normalize(author)
        val nameEquals = wantedName.isNotEmpty() && candidateName == wantedName
        val authorEquals = wantedAuthor.isNotEmpty() && candidateAuthor == wantedAuthor
        val nameContains = wantedName.isNotEmpty() && candidateName.isNotEmpty() &&
            (candidateName.contains(wantedName) || wantedName.contains(candidateName))
        return when {
            nameEquals && authorEquals -> 100
            nameEquals -> 80
            nameContains -> 50
            authorEquals -> 20
            else -> 0
        }
    }
}

/**
 * 换源候选的聚合进度：[total] 为本轮参与聚合的书源数，[finished] 为其中已结束的数量。
 *
 * 与 `module_find` 的 `SearchProgress` 同形但不复用：功能模块之间不互相依赖（docs/architecture.md「模块与依赖方向」），
 * 跨模块 import 会直接编译不过。真出现第三处需求时应把它上浮到 `lib_book_common`
 * （共享件上浮两步走的口径），而不是让某模块去依赖另一模块。
 */
data class CandidateProgress(val finished: Int = 0, val total: Int = 0) {

    /** 是否还在跑：已开始（有源登记）且还有源没结束 */
    val isRunning: Boolean get() = total > 0 && finished < total

    /** 进度条比例。[total] 为 0 时按 0 收，避免除零 */
    val fraction: Float get() = if (total == 0) 0f else finished.toFloat() / total.toFloat()
}

/**
 * 一次换源成功的现场：把 UI 要说清那两句话所需的事实一次给全。
 *
 * - 「已跳到第 [targetChapter] 章」→ [targetChapter] 是**0 基**章序号（与 `chapter_list.dur_chapter_index`
 *   同口径），上屏要 +1；
 * - 「新书源章节较少，已落到最后一章」→ [clamped] 为真时用这句替换上一句。它成立当且仅当旧进度
 *   超出了新目录长度（映射 `min(旧, 新总数-1)` 因此被截断）。
 *
 * [chapterCount] 取自新条目的内存字段：换源事务刚用它写库，仓库把同一个实例交回来，
 * 所以这里读到的是**本次新抓的目录**长度，不必也不该再查一次库（查得到的是落库后的行，
 * 而 `@Ignore chapterList` 本就不落库，重查只会拿到空表）。
 * `chapterCount == 0` 表示新源这一本的目录压根没解出来——换源在库内已经成功，但阅读器翻不出内容，
 * UI 该把它当成一次可疑的结果提示出来（用户可回到面板另选一本），而不是假装换源正常。
 *
 * @param newShelf 换好后落在 book_shelf 上的条目（`durChapter` 已是映射结果）
 * @param previousChapter 换源前正在读的章序号（旧源口径，0 基）
 */
data class SourceSwitchOutcome(
    val newShelf: BookShelfEntity,
    val previousChapter: Int,
) {

    /** 新源目录总章数 */
    val chapterCount: Int get() = newShelf.chapterList.size

    /** 映射后的目标章序号（0 基，上屏 +1） */
    val targetChapter: Int get() = newShelf.durChapter

    /** 旧进度是否被新目录截断，即本次是否落到了新源的最后一章 */
    val clamped: Boolean get() = chapterCount > 0 && previousChapter > chapterCount - 1
}
